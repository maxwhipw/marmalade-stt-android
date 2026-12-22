package app.marmalade.stt.transcribe

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.speech.AudioFile
import app.marmalade.stt.speech.FakeMic
import app.marmalade.stt.speech.FakeTranscriber
import app.marmalade.stt.speech.FakeVad
import app.marmalade.stt.speech.FileAudioException
import app.marmalade.stt.speech.HOP
import app.marmalade.stt.speech.ListenRequest
import app.marmalade.stt.speech.ListenSurface
import app.marmalade.stt.speech.MicCapture
import app.marmalade.stt.speech.PhoneHardware
import app.marmalade.stt.speech.SherpaSttEngine
import app.marmalade.stt.speech.SmartTurnModel
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.speech.StreamingSession
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.speech.TEST_TIMEOUT
import app.marmalade.stt.speech.loudHop
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/**
 * [FileTranscription] (#137) over a real [SpeechEngineManager] and
 * [SherpaSttEngine], with a fake model, VAD and file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FileTranscriptionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val ultra = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
    private val filesDir by lazy { tmp.newFolder("files") }
    private val models = CopyOnWriteArrayList<FakeTranscriber>()
    private val uri = Uri.parse("content://test/recording.m4a")

    @After
    fun close() = scope.cancel()

    private fun install() {
        val dir = File(filesDir, "${ModelInstaller.MODELS_DIR}/${ultra.id}")
        dir.mkdirs()
        for (f in ultra.files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
        File(dir, ModelInstaller.RECORD_FILE).writeText(
            ultra.files.joinToString(",\n", "{\n  \"files\": {\n", "\n  }\n}\n") { "    \"${it.name}\": \"${it.sha256}\"" },
        )
    }

    /** The VAD hears speech in every window and closes a segment every 2 s; the model writes "words". */
    private fun manager(): SpeechEngineManager {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val installer = ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), EngineRelease {})
        val hardware = object : PhoneHardware {
            override fun totalMemBytes() = 4L shl 30 // no warm hold: a session's end frees the model at once
            override fun probeMs() = error("not measured here")
        }
        val settings = SpeechSettings(stores.open(File(tmp.root, "s.preferences_pb")))
        return SpeechEngineManager(context, installer, settings, SmartTurnModel(context), hardware).also {
            it.createEngine = { installed, _, _, _, _, _, _ ->
                SherpaSttEngine(
                    descriptor = installed.descriptor,
                    loadModel = { FakeTranscriber { "words" }.also { m -> models += m } },
                    createVad = { FakeVad(speechFromSample = 1, segmentsAt = List(50) { n -> (n + 1) * 20 * HOP }) },
                    openMic = { _, _ -> FakeMic() },
                    newSession = { model, vad, options, openMic, _ -> StreamingSession(model, vad, options, openMic) },
                    usesEarlyVad = false,
                )
            }
        }
    }

    private class FakeFile(
        mic: FakeMic,
        override val durationMs: Long? = 10_000,
        override val cutShort: Boolean = false,
    ) : AudioFile, MicCapture by mic {
        override val decodedMs: Long get() = 0
    }

    /** The "done" notifications posted, how often they were taken back, and both in order ("notify", "clear"). */
    private val doneNotices = CopyOnWriteArrayList<FileRun>()
    private var doneCleared = 0
    private val doneEvents = CopyOnWriteArrayList<String>()

    /** Runs inside the fake notifyDone, before the notification counts as posted. */
    private var whileNotifying: () -> Unit = {}

    /** Android 13+, permission not granted: the first run that starts asks (#232). */
    private val notificationAsk by lazy {
        NotificationAsk(
            ApplicationProvider.getApplicationContext(),
            stores.open(File(tmp.root, "n.preferences_pb")),
        ).also {
            it.sdk = 33
            it.granted = { false }
        }
    }

    /** Where an unseen run's text is kept (#222): one file for every instance in a test, as one app has. */
    private val keptFile by lazy { File(tmp.root, "kept-file-text.json") }

    private fun files(m: SpeechEngineManager, open: (Uri) -> AudioFile) =
        FileTranscription(ApplicationProvider.getApplicationContext(), m, notificationAsk).also {
            it.kept = KeptFileText(keptFile)
            it.openAudio = { uri, _ -> open(uri) }
            it.keepAlive = {}
            it.notifyDone = { run ->
                whileNotifying()
                doneNotices += run
                doneEvents += "notify"
            }
            it.clearDone = {
                doneCleared++
                doneEvents += "clear"
            }
        }

    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(TEST_TIMEOUT) { body() } }

    /** As a Dictate screen on show starts a run: it says it's on show ([FileTranscription.shown]) first. */
    private fun FileTranscription.startOnShow(owner: Any): FileNotice? {
        shown(owner)
        return start(uri, owner)
    }

    private suspend fun FileTranscription.ended(): FileRun = run.first { it != null && !it.running }!!

    /**
     * Until the run's coroutine has begun: it has opened the file ([FakeFile]'s duration is in).
     * A cancel before that cancels the coroutine before its body runs, so the run never ends
     * and [ended] times out (2 in 260 on a pinned, niced test JVM, #220).
     */
    private suspend fun FileTranscription.begun() {
        run.first { it != null && it.durationMs != null }
    }

    /**
     * The done notifications, once [count] are posted or a deadline passed. A run publishes its end
     * (`running = false`, what [ended] waits for) and then posts its notification, on the run's own
     * thread, so right after [ended] it may not be there yet: on a pinned, niced test JVM it wasn't,
     * 3 times out of 3 (#220). A check that none was posted needs no wait: this race only hides one.
     */
    private suspend fun postedNotices(count: Int): List<FileRun> {
        withTimeoutOrNull(5_000) { while (doneNotices.size < count) delay(10) }
        return doneNotices.toList()
    }

    @Test
    fun `a file's utterances come as Finals, and the run ends at the file's end`() = test {
        install()
        val owner = Any()
        val file = FakeMic(List(60) { loudHop }, endAfterScript = true, hasPlatformAgc = false, live = false)
        val files = files(manager()) { FakeFile(file) }

        assertNull(files.startOnShow(owner))
        val run = files.ended()

        assertEquals(listOf("words", "words", "words"), run.finals.map { it.text })
        assertNull(run.notice)
        assertFalse(run.cancelled)
        assertEquals(10_000L, run.durationMs)
        assertTrue(files.owns(run.id, owner))
        assertTrue("its screen was on show: no notification", doneNotices.isEmpty())
        files.delivered(run.id, owner)
        assertNull("delivered: forgotten", files.run.value)
    }

    @Test
    fun `a file whose reading stopped early ends with what it had, saying so`() = test {
        install()
        val file = FakeMic(List(30) { loudHop }, endAfterScript = true, hasPlatformAgc = false, live = false)
        val files = files(manager()) { FakeFile(file, cutShort = true) }

        assertNull(files.start(uri, Any()))
        val run = files.ended()

        assertEquals(FileNotice.CUT_SHORT, run.notice)
        assertTrue("the text before the cut is kept", run.finals.isNotEmpty())
    }

    @Test
    fun `cancel ends the run, keeps what it had, and frees the engine for dictation`() = test {
        install()
        val m = manager()
        val file = FakeMic(live = false) // silence until closed
        val files = files(m) { FakeFile(file) }

        assertNull(files.start(uri, Any()))
        assertEquals("one file at a time", FileNotice.FILE_RUNNING, files.start(uri, Any()))
        withTimeoutOrNull(2_000) { while (models.isEmpty()) delay(10) }
        files.cancel()
        val run = files.ended()

        assertTrue(run.cancelled)
        assertTrue("the file's capture closed", file.closed)
        withTimeoutOrNull(1_000) { while (models.single().releaseCalls == 0) delay(10) }
        assertEquals("the engine let go of the model", 1, models.single().releaseCalls)
        val dictation = CopyOnWriteArrayList<SttEvent>() // appended on IO, read here
        val job = scope.launch { m.listen(ListenRequest(ListenSurface.DICTATE)).collect { dictation += it } }
        withTimeoutOrNull(2_000) { while (SttEvent.Ready !in dictation) delay(10) }
        assertTrue("dictation runs again: $dictation", SttEvent.Ready in dictation)
        job.cancel()
    }

    /**
     * Ends a run with [end] before its coroutine is dispatched (#220): the run's thread is held by a
     * blocked task until then. The run must still end, without opening the file or loading the engine,
     * and dictation must run afterwards: a run left "running" turns Dictate's dictation away for good.
     */
    private fun endedBeforeDispatch(end: (FileTranscription) -> Unit, check: suspend (FileRun) -> Unit) = test {
        install()
        val m = manager()
        val opened = AtomicBoolean(false)
        val files = files(m) { opened.set(true); FakeFile(FakeMic(live = false)) }
        val held = Executors.newSingleThreadExecutor()
        val release = CountDownLatch(1)
        try {
            try {
                held.execute { release.await(5, TimeUnit.SECONDS) }
                files.dispatcher = held.asCoroutineDispatcher()
                val owner = Any()
                assertNull(files.start(uri, owner))
                files.hidden(owner)
                end(files)
                assertTrue("not dispatched yet", files.isRunning)
            } finally {
                release.countDown()
            }
            val run = files.ended()
            assertFalse(files.isRunning)
            assertTrue(run.cancelled)
            assertFalse("the file wasn't opened", opened.get())
            assertTrue("the engine wasn't loaded", models.isEmpty())
            check(run)

            val dictation = CopyOnWriteArrayList<SttEvent>() // appended on IO, read here
            val job = scope.launch { m.listen(ListenRequest(ListenSurface.DICTATE)).collect { dictation += it } }
            withTimeoutOrNull(2_000) { while (SttEvent.Ready !in dictation) delay(10) }
            assertTrue("dictation runs: $dictation", SttEvent.Ready in dictation)
            job.cancel()
        } finally {
            held.shutdownNow()
        }
    }

    @Test
    fun `a run cancelled before it was dispatched still ends, and dictation runs`() = endedBeforeDispatch(
        end = { it.cancel() },
        check = { assertTrue("the user's own cancel: no notification", doneNotices.isEmpty()) },
    )

    @Test
    fun `a run timed out before it was dispatched still ends with its notice, and dictation runs`() = endedBeforeDispatch(
        end = { it.timedOut() },
        check = { run ->
            assertEquals(FileNotice.TIME_LIMIT, run.notice)
            assertEquals(listOf(FileNotice.TIME_LIMIT), postedNotices(1).map { it.notice })
        },
    )

    /**
     * A documents provider that blocks in openDocument, as one downloading the file does (#285): until its
     * CancellationSignal is cancelled, or, one that ignores the signal, until [release].
     */
    class BlockingProvider : ContentProvider() {
        val opening = CountDownLatch(1)
        val release = CountDownLatch(1)
        val signalled = CountDownLatch(1)
        val returned = CountDownLatch(1)
        @Volatile var heedsSignal = true

        // Reading ("r") asks for a typed asset file; DocumentsProvider passes the signal on to openDocument.
        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?, signal: CancellationSignal?): AssetFileDescriptor? {
            signal?.setOnCancelListener {
                signalled.countDown()
                if (heedsSignal) release.countDown()
            }
            opening.countDown()
            try {
                release.await(TEST_TIMEOUT.inWholeMilliseconds, TimeUnit.MILLISECONDS)
                if (heedsSignal) signal?.throwIfCanceled()
                throw FileNotFoundException("offline")
            } finally {
                returned.countDown()
            }
        }

        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    /** Cancels a run while [provider] blocks its open: the run must end at once, and dictation run. */
    private fun cancelWhileOpening(provider: BlockingProvider, check: () -> Unit) = test {
        install()
        provider.attachInfo(
            ApplicationProvider.getApplicationContext(),
            ProviderInfo().apply { authority = "blocking"; exported = true },
        )
        ShadowContentResolver.registerProviderInternal("blocking", provider)
        val m = manager()
        val files = FileTranscription(ApplicationProvider.getApplicationContext(), m, notificationAsk).also {
            it.kept = KeptFileText(keptFile)
            it.keepAlive = {}
            it.notifyDone = {}
            it.clearDone = {}
        }
        try {
            assertNull(files.start(Uri.parse("content://blocking/cloud.m4a"), Any()))
            assertTrue("the provider is asked", provider.opening.await(5, TimeUnit.SECONDS))
            files.cancel()

            val run = withTimeoutOrNull(3_000) { files.ended() }
            assertTrue("still running after Cancel: ${files.run.value}", run != null)
            assertTrue(run!!.cancelled)
            assertNull("a cancelled run has no error to show", run.notice)
            assertTrue("the provider is told to stop", provider.signalled.await(5, TimeUnit.SECONDS))
            check()

            val dictation = CopyOnWriteArrayList<SttEvent>() // appended on IO, read here
            val job = scope.launch { m.listen(ListenRequest(ListenSurface.DICTATE)).collect { dictation += it } }
            withTimeoutOrNull(2_000) { while (SttEvent.Ready !in dictation) delay(10) }
            assertTrue("dictation runs: $dictation", SttEvent.Ready in dictation)
            job.cancel()
        } finally {
            provider.release.countDown()
        }
        assertTrue("the open came back", provider.returned.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `cancel ends a run whose provider is still opening the file (#285)`() = cancelWhileOpening(BlockingProvider()) {}

    @Test
    fun `cancel ends a run whose provider ignores the cancellation (#285)`() {
        val provider = BlockingProvider().apply { heedsSignal = false }
        cancelWhileOpening(provider) { assertEquals("the provider still blocks", 1L, provider.returned.count) }
    }

    @Test
    fun `a file opened after its run was cancelled is closed (#285)`() = test {
        install()
        val opening = CountDownLatch(1)
        val release = CountDownLatch(1)
        val file = FakeMic(live = false)
        val files = files(manager()) {
            opening.countDown()
            release.await(5, TimeUnit.SECONDS)
            FakeFile(file)
        }
        try {
            assertNull(files.start(uri, Any()))
            assertTrue(opening.await(5, TimeUnit.SECONDS))
            files.cancel()
            assertTrue(files.ended().cancelled)
            assertFalse(file.closed)
        } finally {
            release.countDown()
        }
        withTimeoutOrNull(5_000) { while (!file.closed) delay(10) }
        assertTrue("the late file is closed", file.closed)
    }

    @Test
    fun `cancel ends a run whose provider hangs in a read (#309)`() = test {
        install()
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Two hops, then a read that doesn't return: a cloud provider streaming the file, offline.
        val file = FakeMic(
            script = List(2) { loudHop },
            afterScript = {
                reading.countDown()
                release.await(TEST_TIMEOUT.inWholeMilliseconds, TimeUnit.MILLISECONDS)
            },
            live = false,
        )
        val m = manager()
        val files = files(m) { FakeFile(file) }
        try {
            assertNull(files.start(uri, Any()))
            assertTrue("the read hangs", reading.await(5, TimeUnit.SECONDS))
            files.cancel()

            val run = withTimeoutOrNull(3_000) { files.ended() }
            assertTrue("still running after Cancel: ${files.run.value}", run != null)
            assertTrue(run!!.cancelled)
            assertNull("a cancelled run has no error to show", run.notice)
            assertTrue("the file is closed", file.closed)

            val dictation = CopyOnWriteArrayList<SttEvent>() // appended on IO, read here
            val job = scope.launch { m.listen(ListenRequest(ListenSurface.DICTATE)).collect { dictation += it } }
            withTimeoutOrNull(2_000) { while (SttEvent.Ready !in dictation) delay(10) }
            assertTrue("dictation runs: $dictation", SttEvent.Ready in dictation)
            job.cancel()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a file during dictation ends at once, saying dictation is running`() = test {
        install()
        val m = manager()
        val dictation = CopyOnWriteArrayList<SttEvent>() // appended on IO, read here
        val job = scope.launch { m.listen(ListenRequest(ListenSurface.KEYBOARD)).collect { dictation += it } }
        withTimeoutOrNull(2_000) { while (SttEvent.Ready !in dictation) delay(10) }
        val file = FakeMic(live = false)
        val files = files(m) { FakeFile(file) }

        assertNull(files.start(uri, Any()))
        val run = files.ended()

        assertEquals(FileNotice.DICTATION_RUNNING, run.notice)
        assertTrue(run.finals.isEmpty())
        // Given time to fail: an error or end would come within moments of the refusal.
        delay(1_000)
        assertTrue("the keyboard's session goes on", job.isActive)
        assertFalse("the keyboard's session goes on: $dictation", SttEvent.NoSpeech in dictation || dictation.any { it is SttEvent.Error })
        job.cancel()
    }

    @Test
    fun `no model, an unreadable file and a file without audio say so`() = test {
        val m = manager()
        assertEquals(FileNotice.NO_MODEL, files(m) { error("not opened") }.start(uri, Any()))

        install()
        for ((reason, notice) in listOf(
            FileAudioException.Reason.UNREADABLE to FileNotice.UNREADABLE,
            FileAudioException.Reason.NO_AUDIO to FileNotice.NO_AUDIO,
        )) {
            val files = files(m) { throw FileAudioException(reason, "test") }
            // On show: the last iteration's unseen end, kept, reaches this screen first.
            assertNull(files.startOnShow(Any()))
            assertEquals(notice, files.ended().notice)
        }
    }

    @Test
    fun `a run whose screen closed goes to the next screen on show, with all its text`() = test {
        install()
        val first = Any()
        val second = Any()
        val mic = FakeMic(live = false)
        val files = files(manager()) { FakeFile(mic) }
        assertNull(files.start(uri, first))
        val id = files.run.value!!.id

        files.disown(first)
        assertFalse(files.owns(id, first))
        assertTrue("the next screen to come on show takes it", files.shown(second))
        assertTrue(files.owns(id, second))
        files.delivered(id, second)
        assertTrue("still running: not forgotten", files.run.value?.id == id)

        files.begun()
        files.cancel()
        files.ended()
        files.delivered(id, second)
        assertNull(files.run.value)
    }

    @Test
    fun `a second screen takes the run over even when it comes on show before the first goes`() = test {
        install()
        val share = Any() // a Dictate screen another app started in its own task
        val app = Any() // the app's own task, opened from the notification
        val files = files(manager()) { FakeFile(FakeMic(live = false)) }
        assertFalse("no run, nothing to take", files.shown(app))
        files.hidden(app)
        files.shown(share)
        assertNull(files.start(uri, share))
        val id = files.run.value!!.id
        val changes = files.ownerChanges.value

        // Android starts the new activity before it stops the old one.
        assertFalse("the share's screen is still on show", files.shown(app))
        files.hidden(share)
        assertTrue("handed over as the share's screen went", files.owns(id, app))
        assertTrue("the screens hear of it", files.ownerChanges.value > changes)
        files.hidden(share) // a repeat: no effect
        assertTrue(files.owns(id, app))

        files.begun()
        files.cancel()
        files.ended()
        files.delivered(id, app)
        assertNull(files.run.value)
    }

    @Test
    fun `a run that ends with its screen hidden notifies, and stays for the screen that shows it`() = test {
        install()
        val owner = Any()
        val other = Any()
        val gate = CountDownLatch(1) // the file ends only after the screen has gone
        val file = FakeMic(List(30) { loudHop }, afterScript = { gate.await(5, TimeUnit.SECONDS) }, endAfterScript = true, hasPlatformAgc = false, live = false)
        val files = files(manager()) { FakeFile(file) }
        assertNull(files.start(uri, owner))
        assertEquals("a new run takes an earlier one's notification back", 1, doneCleared)
        val id = files.run.value!!.id
        files.hidden(owner) // Home, or the screen off
        gate.countDown()

        val run = files.ended()
        assertEquals("one notification, posted by the run's end itself", listOf(id), postedNotices(1).map { it.id })
        assertNull(run.notice)
        assertFalse("it finished", run.stoppedEarly)
        assertTrue("the hidden owner still fills its box", files.owns(id, owner))
        files.delivered(id, owner)
        assertEquals("not on show: kept for the next screen", id, files.run.value?.id)

        assertTrue("the next screen on show takes the finished run", files.shown(other))
        files.delivered(id, other)
        assertNull(files.run.value)
        assertEquals("the notification is taken back", 2, doneCleared)
    }

    @Test
    fun `an unseen run that failed notifies that it stopped, not that it finished`() = test {
        install()
        val owner = Any()
        val gate = CountDownLatch(1) // the file fails only after the screen has gone
        val files = files(manager()) {
            gate.await(5, TimeUnit.SECONDS)
            throw FileAudioException(FileAudioException.Reason.UNREADABLE, "test")
        }
        try {
            assertNull(files.start(uri, owner))
            files.hidden(owner)
        } finally {
            gate.countDown()
        }
        val run = files.ended()
        assertEquals(FileNotice.UNREADABLE, run.notice)
        assertEquals(listOf(true), postedNotices(1).map { it.stoppedEarly })
    }

    @Test
    fun `a run stopped early is every notice but no speech`() {
        val run = FileRun(id = 1, name = null, running = false)
        assertFalse("finished", run.stoppedEarly)
        for (notice in FileNotice.entries) {
            assertEquals("$notice", notice != FileNotice.NO_SPEECH, run.copy(notice = notice).stoppedEarly)
        }
    }

    @Test
    fun `a screen coming on show as the done notification is posted takes it back`() = test {
        install()
        val owner = Any()
        val other = Any()
        val gate = CountDownLatch(1)
        val file = FakeMic(List(30) { loudHop }, afterScript = { gate.await(5, TimeUnit.SECONDS) }, endAfterScript = true, hasPlatformAgc = false, live = false)
        val files = files(manager()) { FakeFile(file) }
        val screen = AtomicReference<Thread?>()
        val shownWhilePosting = AtomicBoolean(false)
        // The user opens the app just as the run ends: that screen comes on show and applies the run.
        whileNotifying = {
            val t = thread {
                if (files.shown(other)) files.run.value?.let { files.delivered(it.id, other) }
            }
            screen.set(t)
            t.join(300)
            shownWhilePosting.set(!t.isAlive)
        }
        try {
            assertNull(files.start(uri, owner))
            files.hidden(owner)
            doneEvents.clear()
        } finally {
            gate.countDown()
        }
        // Not files.ended(): the screen may have forgotten the run by then.
        withTimeoutOrNull(5_000) { while (screen.get()?.isAlive != false) delay(10) }
        assertFalse("the screen waited for the notification to be posted", shownWhilePosting.get())
        assertEquals("posted, then taken back: none left", listOf("notify", "clear"), doneEvents)
        assertNull(files.run.value)
    }

    @Test
    fun `the time limit notifies with its notice, the user's cancel doesn't`() = test {
        install()
        val owner = Any()
        val files = files(manager()) { FakeFile(FakeMic(live = false)) }

        assertNull(files.start(uri, owner))
        files.hidden(owner)
        withTimeoutOrNull(2_000) { while (models.isEmpty()) delay(10) }
        files.cancel()
        assertTrue(files.ended().cancelled)
        assertTrue("cancelled by the user: no notification", doneNotices.isEmpty())

        files.shown(owner)
        files.delivered(files.run.value!!.id, owner)
        assertNull(files.start(uri, owner))
        files.hidden(owner)
        files.begun()
        files.timedOut()
        val run = files.ended()
        assertEquals(FileNotice.TIME_LIMIT, run.notice)
        assertEquals(listOf(FileNotice.TIME_LIMIT), postedNotices(1).map { it.notice })
    }

    @Test
    fun `a run with no screen at all notifies at its end, and the first screen on show gets it`() = test {
        install()
        val owner = Any()
        val gate = CountDownLatch(1) // the file ends only after the screen has gone
        val file = FakeMic(List(30) { loudHop }, afterScript = { gate.await(5, TimeUnit.SECONDS) }, endAfterScript = true, hasPlatformAgc = false, live = false)
        val files = files(manager()) { FakeFile(file) }
        assertNull(files.start(uri, owner))
        files.disown(owner) // backed out of the share's screen
        gate.countDown()

        val run = files.ended()
        assertEquals(1, postedNotices(1).size)
        val next = Any()
        assertTrue(files.shown(next))
        assertTrue(files.owns(run.id, next))
    }

    @Test
    fun `the first run that starts asks for notifications, once, and a refused start doesn't use the chance`() = test {
        val m = manager()
        val refused = files(m) { error("not opened") }
        assertEquals(FileNotice.NO_MODEL, refused.start(uri, Any()))
        assertFalse(refused.askNotifications.value)

        install()
        val files = files(m) { FakeFile(FakeMic(List(30) { loudHop }, endAfterScript = true, hasPlatformAgc = false, live = false)) }
        assertNull(files.start(uri, Any()))
        files.askNotifications.first { it }
        assertTrue("the first screen to ask shows the dialog", files.notificationsAsked())
        assertFalse("a second screen doesn't", files.notificationsAsked())
        assertFalse(files.askNotifications.value)
        files.ended()

        // A later run (a new instance: the chance is kept in the settings, not in memory). The first
        // run ended unwatched, so its text is kept (#222): a screen on show takes that first, as Dictate's does.
        val later = files(m) { FakeFile(FakeMic(List(30) { loudHop }, endAfterScript = true, hasPlatformAgc = false, live = false)) }
        assertNull(later.startOnShow(Any()))
        later.ended()
        assertFalse("the chance is spent", notificationAsk.shouldAsk())
        delay(200) // the later run's claim, launched beside it, had its chance to (wrongly) ask
        assertFalse("a later run never asks", later.askNotifications.value)
    }

    // --- Kept text (#222) -----------------------------------------------------

    /** A run that ends after its screen went to the background (Home, the screen off): its text is kept. */
    private suspend fun unseenRun(files: FileTranscription, owner: Any): FileRun {
        val gate = CountDownLatch(1) // the file ends only after the screen has gone
        val file = FakeMic(List(30) { loudHop }, afterScript = { gate.await(5, TimeUnit.SECONDS) }, endAfterScript = true, hasPlatformAgc = false, live = false)
        files.openAudio = { _, _ -> FakeFile(file) }
        assertNull(files.start(uri, owner))
        files.hidden(owner)
        assertFalse("nothing is written while the run goes on", keptFile.exists())
        gate.countDown()
        val run = files.ended()
        postedNotices(doneNotices.size + 1)
        return run
    }

    @Test
    fun `an unseen run's text survives the process, and is deleted once a screen shows it`() = test {
        install()
        val m = manager()
        val run = unseenRun(files(m) { error("set by unseenRun") }, owner = Any())
        assertTrue("kept for after the process's end", keptFile.exists())

        // Android ends the process (a swipe from Recents); the user taps the notification.
        val next = files(m) { error("no file in this process") }
        assertNull("nothing until a screen comes on show", next.run.value)
        val screen = Any()
        assertTrue("the first screen on show takes the kept run over", next.shown(screen))
        val back = next.run.value!!
        assertFalse(back.running)
        assertEquals(run.finals, back.finals)
        assertTrue(next.owns(back.id, screen))
        assertTrue("not deleted before the screen has it", keptFile.exists())

        next.delivered(back.id, screen)
        assertFalse("seen: the stored copy is deleted", keptFile.exists())
        assertNull(next.run.value)
        assertTrue("and the notification is taken back", doneCleared >= 2)

        val later = files(m) { error("no file in this process") }
        assertFalse("nothing comes back a second time", later.shown(Any()))
    }

    @Test
    fun `a run its screen watches to the end writes nothing`() = test {
        install()
        val owner = Any()
        val file = FakeMic(List(30) { loudHop }, endAfterScript = true, hasPlatformAgc = false, live = false)
        val files = files(manager()) { FakeFile(file) }
        assertNull(files.startOnShow(owner))
        val run = files.ended()
        assertTrue(run.finals.isNotEmpty())
        // Takes the lock: the run's end block, which would have written it, is over.
        assertTrue(files.owns(run.id, owner))
        assertFalse(keptFile.exists())
        assertTrue("its screen was on show: no notification", doneNotices.isEmpty())
    }

    @Test
    fun `a run that ended on show but went to the background before its screen had it is kept and notified`() = test {
        install()
        val owner = Any()
        val file = FakeMic(List(30) { loudHop }, endAfterScript = true, hasPlatformAgc = false, live = false)
        val files = files(manager()) { FakeFile(file) }
        assertNull(files.startOnShow(owner))
        val run = files.ended()
        assertTrue(files.owns(run.id, owner))
        assertFalse(keptFile.exists())

        files.hidden(owner) // Home, before the screen applied the end
        assertEquals(run.finals, KeptFileText(keptFile).read()?.finals)
        assertEquals(listOf(run.id), doneNotices.map { it.id })
        files.disown(owner)
        assertEquals("once per run", 1, doneNotices.size)

        val next = Any()
        assertTrue(files.shown(next))
        files.delivered(run.id, next)
        assertFalse(keptFile.exists())
    }

    @Test
    fun `starting a run doesn't put its screen on show, so one the user already left leaves it unwatched`() = test {
        install()
        val owner = Any() // a share's screen, left before its delayed start
        val file = FakeMic(List(30) { loudHop }, endAfterScript = true, hasPlatformAgc = false, live = false)
        val files = files(manager()) { FakeFile(file) }
        assertNull(files.start(uri, owner))
        val run = files.ended()
        assertEquals("nobody watched: notified", listOf(run.id), postedNotices(1).map { it.id })
        withTimeoutOrNull(5_000) { while (!keptFile.exists()) delay(10) }
        assertEquals("and kept", run.finals, KeptFileText(keptFile).read()?.finals)

        assertTrue("the screen back on show has it", files.shown(owner))
        files.delivered(run.id, owner)
        assertFalse(keptFile.exists())
    }

    @Test
    fun `a new run is refused while a kept run hasn't reached a screen on show, and the text stays`() = test {
        install()
        val m = manager()
        unseenRun(files(m) { error("set by unseenRun") }, owner = Any())

        val next = files(m) { FakeFile(FakeMic(live = false)) }
        assertEquals("a screen not on show", FileNotice.FILE_RUNNING, next.start(uri, Any()))
        assertTrue("the kept text stays", keptFile.exists())
        assertNull("nothing started", next.run.value?.takeIf { it.running })

        val screen = Any()
        assertTrue(next.shown(screen))
        assertNull("once on show, the screen has it and may start", next.start(uri, screen))
        assertFalse(keptFile.exists())
        next.cancel()
        next.ended()
    }

    @Test
    fun `a new run replaces the kept text`() = test {
        install()
        val m = manager()
        unseenRun(files(m) { error("set by unseenRun") }, owner = Any())
        assertTrue(keptFile.exists())

        // As DictateViewModel.transcribeFile: the screen asking takes the kept run over first, then starts.
        val next = files(m) { FakeFile(FakeMic(live = false)) }
        val screen = Any()
        assertTrue(next.shown(screen))
        val kept = next.run.value!!
        assertTrue(kept.finals.isNotEmpty())
        assertNull(next.start(uri, screen))
        assertFalse("replaced as the new run starts", keptFile.exists())
        next.cancel()
        next.ended()
    }

    @Test
    fun `a run the user cancels from the notification keeps what it had, without a notification`() = test {
        install()
        val m = manager()
        val owner = Any()
        val files = files(m) { FakeFile(FakeMic(List(30) { loudHop }, hasPlatformAgc = false, live = false)) }
        assertNull(files.start(uri, owner))
        files.hidden(owner)
        withTimeoutOrNull(5_000) { while (files.run.value?.finals.isNullOrEmpty()) delay(10) }
        files.cancel()
        val run = files.ended()
        assertTrue(run.cancelled)
        assertTrue("the user's Cancel needs no word", doneNotices.isEmpty())
        // Written just after the run publishes its end, on the run's thread.
        withTimeoutOrNull(5_000) { while (!keptFile.exists()) delay(10) }
        assertEquals(run.finals, KeptFileText(keptFile).read()?.finals)
    }
}
