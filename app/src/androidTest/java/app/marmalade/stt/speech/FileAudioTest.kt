package app.marmalade.stt.speech

import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.media.AudioFormat
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #137 on a device: Android's own decoders through [FileAudio] give the
 * samples the session expects. The fixtures in `androidTest/assets/audio`
 * are one synthetic second (tone bursts and gaps, no voice), stereo 44.1 kHz,
 * made with ffmpeg:
 *
 * ```
 * ffmpeg -f lavfi -i "aevalsrc='if(lt(t,0.25),0.5*sin(2*PI*440*t),if(lt(t,0.4),0,if(lt(t,0.7),0.4*sin(2*PI*1000*t),0)))|if(lt(t,0.25),0.3*sin(2*PI*660*t),if(lt(t,0.4),0,if(lt(t,0.7),0.2*sin(2*PI*1500*t),0)))':s=44100:d=1" \
 *   -c:a pcm_s16le -map_metadata -1 -fflags +bitexact tone.wav
 * ffmpeg -i tone.wav -c:a flac -map_metadata -1 -fflags +bitexact tone.flac
 * ffmpeg -i tone.wav -c:a aac -b:a 96k -map_metadata -1 -fflags +bitexact tone.m4a
 * ffmpeg -f lavfi -i color=c=black:s=64x64:d=1:r=10 -c:v mpeg4 -an -map_metadata -1 -fflags +bitexact video.mp4
 * ```
 *
 * And `vbr-no-xing.mp3` (#218): 0.5 s of silence, then 3 s of white noise,
 * 16 kHz mono VBR MP3 with no Xing or VBRI header, so Android estimates its
 * length from the first (8 kbit/s, silent) frame's bitrate and the file's
 * size, far past its 3.5 s:
 *
 * ```
 * ffmpeg -f lavfi -i "anullsrc=r=16000:cl=mono:d=0.5" -f lavfi -i "anoisesrc=r=16000:c=white:a=0.5:seed=7:d=3" \
 *   -filter_complex "[0][1]concat=n=2:v=0:a=1" -c:a libmp3lame -q:a 0 -write_xing 0 -id3v2_version 0 -write_id3v1 0 \
 *   -map_metadata -1 -fflags +bitexact vbr-no-xing.mp3
 * ```
 *
 * WAV and FLAC (lossless) must give exactly the WAV's samples, downmixed and
 * resampled as [PcmHopper] does; AAC (lossy, with its encoder delay) the same
 * loudness over time, a little shifted.
 */
@RunWith(AndroidJUnit4::class)
class FileAudioTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    /** The fixtures copied out (synthetic tones, no voice), deleted after each test. */
    private val copies = mutableListOf<File>()

    /** MediaStore entries a test made, deleted after it. */
    private val entries = mutableListOf<Uri>()

    /** The failing providers' threads, quit after each test. */
    private val threads = mutableListOf<HandlerThread>()

    @After
    fun deleteCopies() {
        copies.forEach { it.delete() }
        entries.forEach { target.contentResolver.delete(it, null, null) }
        threads.forEach { it.quitSafely() }
    }

    /**
     * [bytes] behind a descriptor whose reads fail (EIO) from byte [failFrom]
     * on (up to [failUntil]), as a provider's do when it loses its file partway (a cloud file
     * whose connection drops, a card taken out): Android's proxy file
     * descriptor, which such providers use.
     */
    private fun failingFile(bytes: ByteArray, failFrom: Long, failUntil: Long = Long.MAX_VALUE): AssetFileDescriptor {
        val thread = HandlerThread("c218-failing-provider").apply { start() }.also { threads += it }
        val storage = target.getSystemService(StorageManager::class.java)
        val pfd = storage.openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY,
            object : ProxyFileDescriptorCallback() {
                override fun onGetSize(): Long = bytes.size.toLong()

                override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                    if (offset >= failFrom && offset < failUntil) throw ErrnoException("read", OsConstants.EIO)
                    val stop = if (offset < failFrom) failFrom else bytes.size.toLong()
                    val n = minOf(size.toLong(), stop - offset, bytes.size - offset).toInt()
                    bytes.copyInto(data, 0, offset.toInt(), offset.toInt() + n)
                    return n
                }

                override fun onRelease() = Unit
            },
            Handler(thread.looper),
        )
        return AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    /** [bytes] as an audio file in MediaStore (the app's own, so no permission): a content:// URI, as a share gives. */
    private fun mediaStoreAudio(name: String, bytes: ByteArray): Uri {
        val resolver = target.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
        entries += uri
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    /** A 16 kHz mono 16-bit WAV of [seconds] of a quiet tone, whose header says [claimedSeconds]. */
    private fun wav(seconds: Int, claimedSeconds: Int = seconds): ByteArray {
        val rate = 16_000
        val data = ByteBuffer.allocate(rate * seconds * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until rate * seconds) data.putShort((3000 * sin(2 * PI * 440 * i / rate)).toInt().toShort())
        val claimed = rate * claimedSeconds * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + claimed)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16) // the fmt chunk's size
            putShort(1) // PCM
            putShort(1) // mono
            putInt(rate)
            putInt(rate * 2) // bytes per second
            putShort(2) // bytes per frame
            putShort(16) // bits per sample
            put("data".toByteArray())
            putInt(claimed)
        }
        return header.array() + data.array()
    }

    /** The fixture copied out of the test APK's assets, as a file: URI. */
    private fun fixture(name: String): Uri {
        val out = File(target.cacheDir, "fixture-$name").also { copies += it }
        instrumentation.context.assets.open("audio/$name").use { input -> out.outputStream().use { input.copyTo(it) } }
        return Uri.fromFile(out)
    }

    private fun decode(name: String): Pair<FileAudio, FloatArray> {
        val audio = FileAudio.open(target.contentResolver, fixture(name))
        val hops = runBlocking { audio.hops.toList() }
        assertTrue("100 ms hops, the last one shorter", hops.dropLast(1).all { it.size == StreamingSession.MIC_HOP_SAMPLES })
        return audio to hops.fold(FloatArray(0)) { a, b -> a + b }
    }

    /** tone.wav's samples as the session should get them: the channels' mean, resampled to 16 kHz. */
    private fun expected(): FloatArray {
        val bytes = instrumentation.context.assets.open("audio/tone.wav").use { it.readBytes() }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var at = 12
        while (String(bytes, at, 4, Charsets.US_ASCII) != "data") at += 8 + b.getInt(at + 4)
        val size = b.getInt(at + 4)
        val data = bytes.copyOfRange(at + 8, at + 8 + size)
        val mono = pcmToMono(data, size / 4, 2, AudioFormat.ENCODING_PCM_16BIT)
        val resampler = Resampler(44_100, MIC_SAMPLE_RATE)
        return resampler.process(mono) + resampler.flush()
    }

    @Test
    fun wavDecodesToTheExactSamples() {
        val (audio, samples) = decode("tone.wav")
        assertArrayEquals(expected(), samples, 0f)
        assertEquals(1_000L, audio.decodedMs)
        assertTrue("duration ${audio.durationMs}", abs((audio.durationMs ?: 0) - 1_000) <= 10)
    }

    @Test
    fun flacDecodesToTheExactSamples() {
        val (audio, samples) = decode("tone.flac")
        assertArrayEquals(expected(), samples, 0f)
        assertTrue("duration ${audio.durationMs}", abs((audio.durationMs ?: 0) - 1_000) <= 10)
    }

    @Test
    fun aacDecodesToTheSameLoudnessOverTime() {
        val (audio, samples) = decode("tone.m4a")
        val want = expected()
        assertTrue("${samples.size} samples for ${want.size}", abs(samples.size - want.size) <= 0.15 * MIC_SAMPLE_RATE)
        assertTrue("duration ${audio.durationMs}", abs((audio.durationMs ?: 0) - 1_000) <= 60)
        // 10 ms RMS envelopes, best aligned within ±100 ms (the encoder's priming).
        val block = MIC_SAMPLE_RATE / 100
        fun envelope(x: FloatArray) = FloatArray(x.size / block) { i ->
            sqrt((0 until block).sumOf { (x[i * block + it] * x[i * block + it]).toDouble() } / block).toFloat()
        }
        val a = envelope(want)
        val b = envelope(samples)
        val best = (-10..10).maxOf { lag -> correlation(a, b, lag) }
        assertTrue("envelope correlation $best", best > 0.95)
    }

    @Test
    fun aContentUriDecodesAsAFileDoes() {
        val (fromFile, samples) = decode("tone.m4a")
        val bytes = instrumentation.context.assets.open("audio/tone.m4a").use { it.readBytes() }
        val audio = FileAudio.open(target.contentResolver, mediaStoreAudio("c137-test-tone.m4a", bytes))
        val viaProvider = runBlocking { audio.hops.toList() }.fold(FloatArray(0)) { a, b -> a + b }
        assertArrayEquals("the same decoder on the same bytes", samples, viaProvider, 0f)
        assertEquals(fromFile.durationMs, audio.durationMs)
        assertFalse(audio.cutShort)
    }

    @Test
    fun aWholeFileIsNotCutShort() {
        val audio = FileAudio.open(target.contentResolver, mediaStoreAudio("c137-test-whole.wav", wav(10)))
        val hops = runBlocking { audio.hops.toList() }
        assertEquals(100, hops.size)
        assertFalse(audio.cutShort)
    }

    @Test
    fun aFileWhoseReadingFailsPartwayIsCutShort() {
        // A whole 10 s WAV whose provider fails 3 s in: the extractor says "end" there.
        val bytes = wav(10)
        val audio = FileAudio.open(failingFile(bytes, failFrom = 44L + 16_000 * 2 * 3))
        assertEquals(10_000L, audio.durationMs)
        val hops = runBlocking { audio.hops.toList() }
        assertTrue("${hops.size} hops: at most the 3 s before the failure", hops.size in 1..31)
        assertTrue(audio.cutShort)
    }

    @Test
    fun aFileWhoseMiddleFailsIsCutShortThoughItsEndReads() {
        // Reads fail from 3 s to 8 s only: the last byte still reads (as a tail read at open, from a cache, would).
        val bytes = wav(10)
        val second = 16_000L * 2
        val audio = FileAudio.open(failingFile(bytes, failFrom = 44 + 3 * second, failUntil = 44 + 8 * second))
        val hops = runBlocking { audio.hops.toList() }
        assertTrue("${hops.size} hops: at most the 3 s before the failure", hops.size in 1..31)
        assertTrue(audio.cutShort)
    }

    @Test
    fun aWholeFileBehindAProxyDescriptorIsNotCutShort() {
        // Its header claims 10 s of its 3 s, so the extractor's end is early; but every byte reads: whole.
        val bytes = wav(3, claimedSeconds = 10)
        val audio = FileAudio.open(failingFile(bytes, failFrom = bytes.size.toLong()))
        val hops = runBlocking { audio.hops.toList() }
        assertTrue("${hops.size} hops: the 3 s that are there", hops.size in 29..31)
        assertFalse(audio.cutShort)
    }

    @Test
    fun aHeaderClaimingMoreThanTheFileHasIsNotCutShort() {
        // The header promises 10 s; 3 s are there, all readable: the file is whole, its header wrong (#218).
        val audio = FileAudio.open(target.contentResolver, mediaStoreAudio("c218-test-long-header.wav", wav(3, claimedSeconds = 10)))
        assertEquals(10_000L, audio.durationMs)
        val hops = runBlocking { audio.hops.toList() }
        assertTrue("${hops.size} hops: the 3 s that are there", hops.size in 29..31)
        assertFalse(audio.cutShort)
    }

    @Test
    fun aVbrMp3WhoseLengthIsAnEstimateIsNotCutShort() {
        val (audio, samples) = decode("vbr-no-xing.mp3")
        // The fixture only tests something if Android's estimate is well past its 3.5 s.
        assertTrue("stated ${audio.durationMs} ms for 3.5 s", (audio.durationMs ?: 0) > 3_500 + FileReadChecks.EARLY_MIN_MS)
        assertTrue("${samples.size} samples for 3.5 s", abs(samples.size - 3.5 * MIC_SAMPLE_RATE) <= 0.1 * MIC_SAMPLE_RATE)
        assertFalse(audio.cutShort)
    }

    @Test
    fun aFileWithoutAudioSaysSo() {
        try {
            FileAudio.open(target.contentResolver, fixture("video.mp4")).close()
            fail("opened a file with no audio track")
        } catch (e: FileAudioException) {
            assertEquals(FileAudioException.Reason.NO_AUDIO, e.reason)
        }
    }

    @Test
    fun aFileThatIsntAudioIsUnreadable() {
        val text = File(target.cacheDir, "fixture-notes.mp3").apply { writeText("not audio at all ".repeat(200)) }.also { copies += it }
        for (uri in listOf(Uri.fromFile(text), Uri.fromFile(File(target.cacheDir, "missing.wav")))) {
            try {
                FileAudio.open(target.contentResolver, uri).close()
                fail("opened $uri")
            } catch (e: FileAudioException) {
                assertEquals("$uri", FileAudioException.Reason.UNREADABLE, e.reason)
            }
        }
    }

    @Test
    fun closeBeforeDecodingReleasesAndEndsTheHops() {
        val audio = FileAudio.open(target.contentResolver, fixture("tone.m4a"))
        audio.close()
        assertTrue(runBlocking { audio.hops.toList() }.isEmpty())
    }

    @Test
    fun closeFromAnotherThreadMidDecodeEndsTheHops() {
        val audio = FileAudio.open(target.contentResolver, fixture("tone.wav"))
        var seen = 0
        val hops = runBlocking {
            audio.hops.onEach { if (seen++ == 2) thread { audio.close() }.join() }.toList()
        }
        assertTrue("${hops.size} hops after a close at the third of 10", hops.size in 3..9)
        assertTrue("collecting again gives nothing", runBlocking { audio.hops.toList() }.isEmpty())
    }

    /** Pearson correlation of [a] with [b] shifted by [lag] blocks, over their overlap. */
    private fun correlation(a: FloatArray, b: FloatArray, lag: Int): Double {
        val pairs = a.indices.mapNotNull { i -> b.getOrNull(i + lag)?.let { a[i].toDouble() to it.toDouble() } }
        val ma = pairs.sumOf { it.first } / pairs.size
        val mb = pairs.sumOf { it.second } / pairs.size
        var num = 0.0
        var da = 0.0
        var db = 0.0
        for ((x, y) in pairs) {
            num += (x - ma) * (y - mb)
            da += (x - ma) * (x - ma)
            db += (y - mb) * (y - mb)
        }
        return num / sqrt(da * db)
    }
}
