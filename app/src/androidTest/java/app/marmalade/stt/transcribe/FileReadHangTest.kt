package app.marmalade.stt.transcribe

import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.UrlHttpFetcher
import app.marmalade.stt.speech.FileAudio
import app.marmalade.stt.speech.ListenRequest
import app.marmalade.stt.speech.ListenSurface
import app.marmalade.stt.speech.MicCapture
import app.marmalade.stt.speech.OfflineTranscriber
import app.marmalade.stt.speech.PhoneHardware
import app.marmalade.stt.speech.SherpaSttEngine
import app.marmalade.stt.speech.SmartTurnModel
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.speech.SpeechVad
import app.marmalade.stt.speech.StreamingSession
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.speech.VadSegment
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #309 on a device: Cancel while Android's extractor waits in a read the file's provider doesn't answer, as a cloud
 * provider's that lost its connection. The whole path but the speech model and the VAD, which are fakes. The JVM's
 * half is in `FileTranscriptionTest`.
 */
@RunWith(AndroidJUnit4::class)
class FileReadHangTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "c309").apply { deleteRecursively(); mkdirs() }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val provider = HandlerThread("c309-hanging-provider").apply { start() }
    private val hanging = CountDownLatch(1)
    private val release = CountDownLatch(1)

    @After
    fun cleanUp() {
        release.countDown()
        provider.quitSafely()
        scope.cancel()
        dir.deleteRecursively()
    }

    /** [seconds] of a 16 kHz mono WAV of silence whose reads hang from the middle on, until [release]. */
    private fun hangingWav(seconds: Int): AssetFileDescriptor {
        val data = 16_000 * 2 * seconds
        val bytes = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(data)
        }.array()
        val callback = object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = bytes.size.toLong()

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                if (offset >= bytes.size / 2) {
                    hanging.countDown()
                    release.await(60, TimeUnit.SECONDS)
                }
                val n = minOf(size.toLong(), bytes.size - offset).toInt()
                bytes.copyInto(data, 0, offset.toInt(), offset.toInt() + n)
                return n
            }

            override fun onRelease() = Unit
        }
        val pfd = context.getSystemService(StorageManager::class.java)
            .openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(provider.looper))
        return AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    private class NoSpeechVad : SpeechVad {
        override fun acceptWaveform(samples: FloatArray) = Unit
        override fun isSpeechDetected() = false
        override fun empty() = true
        override fun front(): VadSegment = error("no segments")
        override fun pop() = Unit
        override fun flush() = Unit
        override fun reset() = Unit
        override fun resetModel() = Unit
        override fun release() = Unit
    }

    private class NoModel : OfflineTranscriber {
        override fun transcribe(samples: FloatArray, sampleRate: Int, isCancelled: () -> Boolean) = ""
        override fun release() = Unit
    }

    private class SilentMic : MicCapture {
        @Volatile private var closed = false
        override val hops = flow {
            while (!closed) {
                delay(100)
                emit(FloatArray(StreamingSession.MIC_HOP_SAMPLES))
            }
        }

        override fun close() {
            closed = true
        }
    }

    private fun manager(): SpeechEngineManager {
        val engine = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
        val files = File(dir, "${ModelInstaller.MODELS_DIR}/${engine.id}").apply { mkdirs() }
        for (f in engine.files) RandomAccessFile(File(files, f.name), "rw").use { it.setLength(f.sizeBytes) } // sparse
        File(files, ModelInstaller.RECORD_FILE).writeText(
            engine.files.joinToString(",\n", "{\n  \"files\": {\n", "\n  }\n}\n") { "    \"${it.name}\": \"${it.sha256}\"" },
        )
        val hardware = object : PhoneHardware {
            override fun totalMemBytes() = 4L shl 30
            override fun probeMs() = error("not measured here")
        }
        val settings = SpeechSettings(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "s.preferences_pb") })
        val installer = ModelInstaller(ModelFilesDir { dir }, UrlHttpFetcher(), EngineRelease {})
        return SpeechEngineManager(context, installer, settings, SmartTurnModel(context), hardware).also {
            it.createEngine = { installed, _, _, _, _, _, _ ->
                SherpaSttEngine(
                    descriptor = installed.descriptor,
                    loadModel = { NoModel() },
                    createVad = { NoSpeechVad() },
                    openMic = { _, _ -> SilentMic() },
                    newSession = { model, vad, options, openMic, _ -> StreamingSession(model, vad, options, openMic) },
                    usesEarlyVad = false,
                )
            }
        }
    }

    @Test
    fun cancelEndsARunWhoseReadHangs() = runBlocking {
        val engines = manager()
        val ask = NotificationAsk(context, PreferenceDataStoreFactory.create(scope = scope) { File(dir, "n.preferences_pb") })
        val files = FileTranscription(context, engines, ask).also {
            it.kept = KeptFileText(File(dir, "kept.json"))
            it.openAudio = { _, _ -> FileAudio.open(hangingWav(20)) }
            it.keepAlive = {}
            it.notifyDone = {}
            it.clearDone = {}
        }
        assertNull(files.start(Uri.parse("content://c309/cloud.wav"), Any()))
        assertTrue("the extractor reads into the hang: ${files.run.value}", hanging.await(10, TimeUnit.SECONDS))
        delay(1_000) // the decoder and the session take what came before it
        files.cancel()

        val run = withTimeoutOrNull(5_000) { files.run.first { it != null && !it.running } }
        assertNotNull("still running 5 s after Cancel: ${files.run.value}", run)
        assertTrue(run!!.cancelled)
        assertEquals("the read still hangs", 1L, release.count)
        // Dictation is offered again: it starts, rather than answering busy.
        val first = withTimeoutOrNull(5_000) {
            engines.listen(ListenRequest(ListenSurface.DICTATE)).first { it == SttEvent.Ready || it is SttEvent.Error }
        }
        assertEquals(SttEvent.Ready, first)
    }
}
