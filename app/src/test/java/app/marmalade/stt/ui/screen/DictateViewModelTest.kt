package app.marmalade.stt.ui.screen

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.PowerManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.data.TextProcSettings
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
import app.marmalade.stt.speech.MicCapture
import app.marmalade.stt.speech.PhoneHardware
import app.marmalade.stt.speech.SherpaSttEngine
import app.marmalade.stt.speech.SmartTurnModel
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.speech.StreamingSession
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.speech.loudHop
import app.marmalade.stt.textproc.Replacement
import app.marmalade.stt.textproc.Snippet
import app.marmalade.stt.textproc.TextProcConfig
import app.marmalade.stt.transcribe.FileRun
import app.marmalade.stt.transcribe.FileTranscription
import app.marmalade.stt.transcribe.KeptFileText
import app.marmalade.stt.transcribe.NotificationAsk
import java.io.File
import java.io.RandomAccessFile
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * [DictateViewModel]'s glue with [FileTranscription] (#222): a run kept from
 * an earlier process waits for the user's cleanup, shows with its done card,
 * and is deleted only once it has been on show for a moment; a share takes a
 * kept run over before its own run starts; a new run takes the done card away.
 * A real [SpeechEngineManager] and engine with a fake model ("words").
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DictateViewModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val ultra = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
    private val filesDir by lazy { tmp.newFolder("files") }
    private val keptFile by lazy { File(tmp.root, "kept-file-text.json") }
    private val boxFile by lazy { File(tmp.root, "kept-box-text.json") }

    /** Every KeptBoxText of the test (one per process), to wait for their file steps. */
    private val boxes = mutableListOf<KeptBoxText>()

    /** Whether the box's copy is on disk, once every file step asked so far has run. */
    private fun boxKept(): Boolean {
        boxes.forEach { it.flush() }
        return boxFile.exists()
    }

    /** A screen's ViewModelStore holding [vm]: clear it and the screen is gone ([DictateViewModel.onCleared]). */
    private fun storeOf(vm: DictateViewModel): ViewModelStore {
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = vm as T
        }
        ViewModelProvider(store, factory)[DictateViewModel::class.java]
        return store
    }
    private val uri = Uri.parse("content://test/second.m4a")
    private val textProc = FakeTextProc()
    private val notified = mutableListOf<FileRun>()

    /** The mics dictation opened. */
    private val mics = CopyOnWriteArrayList<FakeMic>()

    private class FakeTextProc : TextProcSettings {
        override val config = MutableSharedFlow<TextProcConfig>(replay = 1)
        override suspend fun setRemoveFillers(on: Boolean) = Unit
        override suspend fun setSpokenCommands(on: Boolean) = Unit
        override suspend fun setSpokenPunctuation(on: Boolean) = Unit
        override suspend fun setNumbersAsDigits(on: Boolean) = Unit
        override suspend fun setCapitalizeSentences(on: Boolean) = Unit
        override suspend fun setRemoveTrailingPeriod(on: Boolean) = Unit
        override suspend fun setReplacements(rules: List<Replacement>) = Unit
        override suspend fun setSnippets(snippets: List<Snippet>) = Unit
    }

    private class FakeFile(mic: FakeMic) : AudioFile, MicCapture by mic {
        override val durationMs: Long? = 10_000
        override val cutShort: Boolean = false
        override val decodedMs: Long get() = 0
    }

    /** The user's own cleanup: no capitals, which the stock config would add. */
    private val usersConfig = TextProcConfig(capitalizeSentences = false)

    private fun installer(): ModelInstaller {
        val dir = File(filesDir, "${ModelInstaller.MODELS_DIR}/${ultra.id}")
        dir.mkdirs()
        for (f in ultra.files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
        File(dir, ModelInstaller.RECORD_FILE).writeText(
            ultra.files.joinToString(",\n", "{\n  \"files\": {\n", "\n  }\n}\n") { "    \"${it.name}\": \"${it.sha256}\"" },
        )
        return ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), EngineRelease {})
    }

    /** A view model over a fresh FileTranscription: a new process, with what an earlier one kept. */
    private fun viewModel(keptBox: KeptBoxText = KeptBoxText(boxFile).also { boxes += it }, open: (Uri) -> AudioFile = { FakeFile(FakeMic(List(30) { loudHop }, endAfterScript = true, hasPlatformAgc = false, live = false)) }): Pair<DictateViewModel, FileTranscription> {
        val installer = installer()
        val hardware = object : PhoneHardware {
            override fun totalMemBytes() = 4L shl 30
            override fun probeMs() = error("not measured here")
        }
        val settings = SpeechSettings(stores.open(File(tmp.root, "s.preferences_pb")))
        val manager = SpeechEngineManager(context, installer, settings, SmartTurnModel(context), hardware).also {
            it.createEngine = { installed, _, _, _, _, _, _ ->
                SherpaSttEngine(
                    descriptor = installed.descriptor,
                    loadModel = { FakeTranscriber { "words" } },
                    createVad = { FakeVad(speechFromSample = 1, segmentsAt = List(50) { n -> (n + 1) * 20 * HOP }) },
                    openMic = { _, _ -> FakeMic(List(5) { loudHop }).also { mics += it } },
                    newSession = { model, vad, options, openMic, _ -> StreamingSession(model, vad, options, openMic) },
                    usesEarlyVad = false,
                )
            }
        }
        // Notifications already allowed: the one-time ask (#232, DictateFileRunScreenTest) stays out of these runs.
        val ask = NotificationAsk(context, stores.open(File(tmp.root, "n.preferences_pb")))
            .also { it.granted = { true } }
        val files = FileTranscription(context, manager, ask).also {
            it.kept = KeptFileText(keptFile)
            it.openAudio = { uri, _ -> open(uri) }
            it.keepAlive = {}
            it.notifyDone = { run -> notified += run }
            it.clearDone = {}
        }
        return DictateViewModel(context, manager, installer, textProc, files, keptBox) to files
    }

    private fun keep(vararg texts: String, name: String = "interview.m4a") =
        keepFinals(texts.map { SttEvent.Final(it, nearSilent = false) }, name)

    private fun keepFinals(finals: List<SttEvent.Final>, name: String = "interview.m4a") =
        KeptFileText(keptFile).write(FileRun(id = 9, name = name, running = false, finals = finals))

    /** Runs the main looper (where the view model lives) until [done], or fails after a while. */
    private fun until(what: String, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!done()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > deadline) throw AssertionError("timed out waiting: $what")
            Thread.sleep(10)
        }
    }

    /** Until the user's cleanup is in, then runs what was waiting for it on the main looper. */
    private fun cleanupIn(vm: DictateViewModel) {
        until("the user's cleanup") { vm.cleanupLoaded.value }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Lets [ms] of the main looper's time pass (the "seen" wait). */
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun `a kept run waits for the user's cleanup, shows with its done card, and goes once it has been on show`() {
        keep("hello there")
        val (vm, _) = viewModel()
        vm.onResumed()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("held until the user's cleanup is in", "", vm.state.value.transcript)
        assertTrue(keptFile.exists())

        textProc.config.tryEmit(usersConfig)
        until("the kept text") { vm.state.value.transcript.isNotEmpty() }
        assertTrue("through the user's cleanup, not the stock one: ${vm.state.value.transcript}", vm.state.value.transcript.startsWith("hello there"))
        assertEquals(FileDone("interview.m4a", stopped = false), vm.state.value.done)
        assertTrue("not yet seen", keptFile.exists())

        pass(DictateViewModel.SEEN_AFTER_MS + 100)
        assertFalse("seen: deleted", keptFile.exists())
        assertEquals("the card stays for Save as file", "interview.m4a", vm.state.value.done?.name)
    }

    @Test
    fun `leaving before the text has been on show for a moment keeps the copy (the Settings gear's way in)`() {
        keep("hello there")
        textProc.config.tryEmit(usersConfig)
        val (vm, _) = viewModel()
        vm.onResumed()
        until("the kept text") { vm.state.value.transcript.isNotEmpty() }
        vm.onPaused() // Dictate composed first, then the Settings tab
        pass(3 * DictateViewModel.SEEN_AFTER_MS)
        assertTrue("not seen: kept", keptFile.exists())
        assertEquals("still unseen: notified again", 1, notified.size)

        vm.onResumed() // the user opens the Dictate tab
        pass(DictateViewModel.SEEN_AFTER_MS + 100)
        assertFalse(keptFile.exists())
    }

    @Test
    fun `a cold-start share waits for the cleanup and the screen, and shows the kept text before its own`() {
        keep("hello there")
        val (vm, files) = viewModel()
        vm.transcribeFile(uri) // the share, before the screen is resumed
        textProc.config.tryEmit(usersConfig) // the cleanup already cached: in before the resume
        cleanupIn(vm)
        assertNull("not started before the screen is on show", files.run.value)
        assertTrue("the kept text is untouched", keptFile.exists())

        vm.onResumed()
        until("the share's text") { vm.state.value.transcript.contains("words") }
        val text = vm.state.value.transcript
        assertTrue("the kept text first: $text", text.startsWith("hello there"))
        assertTrue(text.indexOf("words") > text.indexOf("hello there"))
        assertFalse("replaced as the share's run started", keptFile.exists())
    }

    @Test
    fun `a share while the screen is hidden waits for it to come back, after the kept text`() {
        keep("hello there")
        textProc.config.tryEmit(usersConfig)
        val (vm, files) = viewModel()
        vm.onResumed()
        until("the kept text") { vm.state.value.transcript.isNotEmpty() }
        vm.onPaused() // another tab, within the moment: still unseen
        vm.transcribeFile(uri) // a share from another app while Dictate is behind
        cleanupIn(vm)
        assertFalse("not started while hidden", files.isRunning)
        assertTrue("the kept copy stays", keptFile.exists())

        vm.onResumed()
        until("the share's text") { vm.state.value.transcript.contains("words") }
        assertTrue(vm.state.value.transcript.startsWith("hello there"))
    }

    @Test
    fun `a new run that fails at once takes the done card away, and the text stays`() {
        keep("hello there")
        textProc.config.tryEmit(usersConfig)
        val (vm, files) = viewModel { throw FileAudioException(FileAudioException.Reason.UNREADABLE, "test") }
        vm.onResumed()
        until("the done card") { vm.state.value.done != null }

        vm.transcribeFile(uri)
        until("the failed run's end") { files.run.value?.let { !it.running && it.notice != null } == true }
        until("its notice") { vm.state.value.notice == DictationNotice.FILE_UNREADABLE }
        assertNull(vm.state.value.done)
        assertTrue(vm.state.value.transcript.startsWith("hello there"))
    }

    @Test
    fun `a share whose screen was left before the cleanup loaded starts only when the user is back`() {
        val (vm, files) = viewModel()
        vm.onResumed()
        vm.transcribeFile(uri) // a cold-start share
        vm.onPaused() // Home, before the user's cleanup is in
        textProc.config.tryEmit(usersConfig)
        cleanupIn(vm)
        assertNull("waits for the screen", files.run.value)

        vm.onResumed()
        until("the share's text") { vm.state.value.transcript.contains("words") }
        until("the run's end") { files.run.value?.running != true }
        assertTrue("watched to its end: nothing notified", notified.isEmpty())
    }

    @Test
    fun `Clear before the text has been on show for a moment counts it seen, so it doesn't come back`() {
        keep("hello there")
        textProc.config.tryEmit(usersConfig)
        val (vm, _) = viewModel()
        vm.onResumed()
        until("the kept text") { vm.state.value.transcript.isNotEmpty() }
        assertTrue(keptFile.exists())
        vm.clear()
        assertFalse("cleared: seen, deleted", keptFile.exists())
        vm.onPaused()
        assertFalse("not kept again on the way out", keptFile.exists())
    }

    @Test
    fun `a run whose Finals the cleanup drops leaves no done card on earlier text`() {
        // A phantom "Thank you." over silence: the cleanup drops it.
        keepFinals(listOf(SttEvent.Final("Thank you.", nearSilent = true, silent = true)))
        textProc.config.tryEmit(usersConfig)
        val (vm, files) = viewModel()
        vm.undoClear("Earlier dictation.", null)
        vm.onResumed()
        until("the kept run applied and seen") { pass(100); files.run.value == null }
        assertFalse(keptFile.exists())
        assertEquals("Earlier dictation.", vm.state.value.transcript)
        assertNull(vm.state.value.done)
    }

    // --- The phone's screen goes off, and Android stops our screen late or not at all (#326) -------

    private fun screenOff() {
        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
    }

    private val screenReceivers: Int
        get() = shadowOf(context).registeredReceivers.count { it.intentFilter.hasAction(Intent.ACTION_SCREEN_OFF) }

    private fun listening(): DictateViewModel {
        textProc.config.tryEmit(usersConfig)
        val (vm, _) = viewModel()
        vm.onVisible()
        vm.onResumed()
        cleanupIn(vm)
        assertEquals("not watched before a session", 0, screenReceivers)
        vm.start()
        until("listening") { mics.size == 1 && mics[0].emitted.get() > 10 }
        return vm
    }

    @Test
    fun `the screen going off closes the mic and keeps the text, though the screen is never stopped (326)`() {
        val vm = listening()

        screenOff()

        until("the mic closed") { mics.single().closed }
        until("the session's end") { vm.state.value.phase == DictationPhase.IDLE }
        assertTrue("what was heard is kept: ${vm.state.value.transcript}", vm.state.value.transcript.startsWith("words"))
    }

    @Test
    fun `the screen is watched only while a session runs (326)`() {
        val vm = listening()
        until("the screen watched") { screenReceivers == 1 }
        vm.stop()
        until("the session's end") { vm.state.value.phase == DictationPhase.IDLE }
        until("no longer watched") { screenReceivers == 0 }
    }

    /** Right after a turn the main thread is busy rebuilding the screen, over a second on a Pixel 6a (debug build). */
    @Test
    fun `the mic closes while the main thread is busy (326)`() {
        val vm = listening()
        until("the screen watched") { screenReceivers == 1 }

        val mic = mics.single()
        val before = mic.emitted.get()

        screenOff()

        // The main looper is paused here: nothing runs on it until the next `until`. The session itself gives up
        // 30 s (300 hops) behind, which this fast mic reaches in 2 s: that close doesn't count.
        val deadline = System.currentTimeMillis() + 5_000
        while (!mic.closed && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertTrue("the mic closed", mic.closed)
        val hops = mic.emitted.get() - before
        assertTrue("without waiting for the main thread: $hops hops later", hops < 150)

        until("the session's end") { vm.state.value.phase == DictationPhase.IDLE }
        assertTrue(vm.state.value.transcript.startsWith("words"))
    }

    @Test
    fun `a file run goes on with the screen off (326)`() {
        textProc.config.tryEmit(usersConfig)
        val gate = CountDownLatch(1)
        val (vm, files) = viewModel {
            assertTrue(gate.await(10, TimeUnit.SECONDS))
            FakeFile(FakeMic(List(30) { loudHop }, endAfterScript = true, hasPlatformAgc = false, live = false))
        }
        vm.onResumed()
        try {
            vm.transcribeFile(uri)
            until("the run") { files.isRunning }
            screenOff()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(files.isRunning)
        } finally {
            gate.countDown()
        }
        until("the file's text") { vm.state.value.transcript.contains("words") }
        until("the run's end") { files.run.value?.running != true }
        assertNull(vm.state.value.notice)
    }

    // --- The box while the Save picker is open (#254) ----------------------------------------------

    /** The box with a file's text and its done card, on show (the user's cleanup in): where Save as file is tapped. */
    private fun boxOnShow(): DictateViewModel {
        keep("hello there")
        textProc.config.tryEmit(usersConfig)
        val (vm, _) = viewModel()
        vm.onResumed()
        until("the done card") { vm.state.value.done != null }
        // Nothing to read back here, but the read's end must be in: else a close waits for it (as a Cancel in a new process does).
        until("the read-back") { vm.boxReadBack }
        return vm
    }

    /**
     * A new process's screen whose box got "Typed meanwhile." before the read-back landed. The read is held until the
     * text is in: a fast read otherwise ends inside the view model's constructor (withContext returns without
     * suspending), the box is back first and [DictateViewModel.undoClear] rightly leaves it alone (#280).
     */
    private fun typedBeforeReadBack(): DictateViewModel {
        val process = KeptBoxText(boxFile).also { boxes += it }
        val gate = CountDownLatch(1)
        try {
            process.hold(gate)
            val (vm, _) = viewModel(process)
            vm.undoClear("Typed meanwhile.", null)
            return vm
        } finally {
            gate.countDown()
        }
    }

    /** No log line, at any level, carries [text] (Max's #254 condition: never in logs). */
    private fun assertNotLogged(text: String) {
        val leaks = ShadowLog.getLogs().filter { text in it.msg.orEmpty() || text in it.throwable?.toString().orEmpty() }
        assertTrue("logged: ${leaks.map { it.tag }}", leaks.isEmpty())
    }

    @Test
    fun `the box is kept while the Save picker is open and goes when it returns, and saving it is seeing it`() {
        val vm = boxOnShow()
        val text = vm.state.value.transcript
        assertTrue("#222's copy, not yet seen", keptFile.exists())
        assertFalse(boxKept())

        assertTrue(runBlocking { vm.savePickerOpening() })
        assertTrue("kept while the picker is open", boxKept())
        assertFalse("a second tap opens no second picker", runBlocking { vm.savePickerOpening() })
        assertFalse("tapping Save is seeing the text: #222's copy goes, so it can't come back twice", keptFile.exists())
        assertEquals(KeptBoxText.Box(text, FileDone("interview.m4a", stopped = false)), runBlocking { KeptBoxText(boxFile).takeOnce() })

        vm.savePickerClosed() // saved, failed or cancelled: the same
        assertFalse("gone at the picker's result", boxKept())
        assertEquals("the box keeps its text", text, vm.state.value.transcript)
        assertNotLogged("hello there")
    }

    @Test
    fun `Android closing the app behind the picker brings the box back, and the result saves it, then the copy goes`() {
        val before = boxOnShow()
        runBlocking { before.savePickerOpening() }
        val text = before.state.value.transcript

        // Android ends the process with the picker open; the activity comes back with the picker's result.
        val (vm, _) = viewModel()
        until("the box back") { vm.state.value.transcript.isNotEmpty() }
        assertEquals(text, vm.state.value.transcript)
        assertEquals("with its card", FileDone("interview.m4a", stopped = false), vm.state.value.done)
        assertTrue("until the result", boxKept())

        assertEquals("the result saves the restored box", text, runBlocking { vm.boxForSave() }.transcript)
        vm.savePickerClosed()
        assertFalse(boxKept())
        vm.onResumed()
        pass(3 * DictateViewModel.SEEN_AFTER_MS)
        assertEquals("the text stays in the box", text, vm.state.value.transcript)
        assertNotLogged("hello there")
    }

    @Test
    fun `a picker that never returns (the app swiped away) leaves the box for the next start, gone once on show`() {
        val before = boxOnShow()
        runBlocking { before.savePickerOpening() }
        val text = before.state.value.transcript

        val (vm, _) = viewModel() // the next start: no picker result comes
        until("the box back") { vm.state.value.transcript.isNotEmpty() }
        pass(3 * DictateViewModel.SEEN_AFTER_MS)
        assertTrue("not on show yet: kept", boxKept())

        vm.onResumed()
        pass(DictateViewModel.SEEN_AFTER_MS / 2)
        vm.onPaused() // left within the moment
        pass(3 * DictateViewModel.SEEN_AFTER_MS)
        assertTrue("not seen: kept", boxKept())

        vm.onResumed()
        pass(DictateViewModel.SEEN_AFTER_MS + 100)
        assertFalse("seen: deleted", boxKept())
        assertEquals(text, vm.state.value.transcript)
    }

    @Test
    fun `Save tapped again on a restored box keeps the copy for the open picker past the seen moment`() {
        val before = boxOnShow()
        runBlocking { before.savePickerOpening() }

        val (vm, _) = viewModel()
        until("the box back") { vm.state.value.transcript.isNotEmpty() }
        vm.onResumed()
        pass(DictateViewModel.SEEN_AFTER_MS / 2)
        runBlocking { vm.savePickerOpening() } // the user saves at once
        pass(3 * DictateViewModel.SEEN_AFTER_MS) // the picker opening pauses the screen only a little later
        assertTrue("the open picker's copy stays until its result", boxKept())
        vm.savePickerClosed()
        assertFalse(boxKept())
    }

    @Test
    fun `Clear on a restored box deletes its copy at once`() {
        val before = boxOnShow()
        runBlocking { before.savePickerOpening() }
        val (vm, _) = viewModel()
        until("the box back") { vm.state.value.transcript.isNotEmpty() }
        vm.clear()
        assertFalse(boxKept())
    }

    @Test
    fun `a Cancel delivered as the new process's screen comes back deletes the copy only once the box is back`() {
        val before = boxOnShow()
        runBlocking { before.savePickerOpening() }
        val text = before.state.value.transcript

        val (vm, _) = viewModel()
        vm.savePickerClosed() // the pending Cancel, delivered in the screen's first composition, before the read
        until("the box back") { vm.state.value.transcript.isNotEmpty() }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("read back, not deleted unread", text, vm.state.value.transcript)
        assertFalse("then deleted", boxKept())
    }

    @Test
    fun `a screen that goes with its picker open hands the copy to the next screen of the same process`() {
        keep("hello there")
        textProc.config.tryEmit(usersConfig)
        val process = KeptBoxText(boxFile).also { boxes += it }
        val (first, _) = viewModel(process)
        val store = storeOf(first)
        first.onResumed()
        until("the done card") { first.state.value.done != null }
        val text = first.state.value.transcript
        runBlocking { first.savePickerOpening() }
        first.onPaused()

        store.clear() // "Don't keep activities": the screen goes behind the picker, the process stays
        val (next, _) = viewModel(process) // the screen the picker's result comes back to
        until("the box back") { next.state.value.transcript.isNotEmpty() }
        assertEquals(text, runBlocking { next.boxForSave() }.transcript)
        next.savePickerClosed()
        assertFalse(boxKept())
    }

    @Test
    fun `a read-back box left within the moment (Back) hands its copy to the next screen of the process`() {
        val before = boxOnShow()
        runBlocking { before.savePickerOpening() }
        val text = before.state.value.transcript

        // The next start, with no picker result coming (swiped away): the box is back.
        val process = KeptBoxText(boxFile).also { boxes += it }
        val (vm, _) = viewModel(process)
        val store = storeOf(vm)
        until("the box back") { vm.state.value.transcript.isNotEmpty() }
        vm.onResumed()
        pass(DictateViewModel.SEEN_AFTER_MS / 2)
        vm.onPaused()
        store.clear() // Back within the moment: the screen goes, the process stays
        assertTrue("not seen: kept", boxKept())

        val (next, _) = viewModel(process)
        until("the box back again") { next.state.value.transcript == text }
        next.onResumed()
        pass(DictateViewModel.SEEN_AFTER_MS + 100)
        assertFalse("seen: deleted", boxKept())
    }

    @Test
    fun `a box that already has text isn't replaced by the read-back, and the copy is left alone`() {
        val before = boxOnShow()
        runBlocking { before.savePickerOpening() }

        val vm = typedBeforeReadBack()
        until("the read-back") { vm.boxReadBack }
        assertEquals("Typed meanwhile.", vm.state.value.transcript)
        vm.onResumed()
        pass(3 * DictateViewModel.SEEN_AFTER_MS)
        assertTrue("not this screen's: not deleted as seen", boxKept())
    }

    @Test
    fun `a Clear while the copy is being written deletes it after the write`() {
        val vm = boxOnShow()
        val steps = Collections.synchronizedList(mutableListOf<String>())
        boxes.last().steps = steps
        vm.viewModelScope.launch { vm.savePickerOpening() } // runs to the write's start, then waits for it
        vm.clear()
        assertFalse(boxKept())
        assertEquals("the write ran, then the Clear's delete", listOf("write", "delete"), steps.toList())
    }

    @Test
    fun `a screen that goes while a result's delete waits for the read-back still deletes the copy`() {
        val before = boxOnShow()
        runBlocking { before.savePickerOpening() }

        val process = KeptBoxText(boxFile).also { boxes += it }
        val (vm, _) = viewModel(process)
        val store = storeOf(vm)
        vm.savePickerClosed() // the result, before the read-back
        store.clear() // and the screen goes at once
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(boxKept())
    }

    @Test
    fun `a copy that fails to write leaves nothing, the picker still opens, and the text isn't logged`() {
        keep("hello there")
        textProc.config.tryEmit(usersConfig)
        val blocker = tmp.newFile("blocker") // a file where the directory should be
        val (vm, _) = viewModel(KeptBoxText(File(blocker, "kept-box-text.json")).also { boxes += it })
        vm.onResumed()
        until("the done card") { vm.state.value.done != null }
        until("the read-back") { vm.boxReadBack }
        assertTrue("the picker opens anyway", runBlocking { vm.savePickerOpening() })
        assertFalse(File(blocker, "kept-box-text.json").exists())
        vm.savePickerClosed()
        assertNotLogged("hello there")
    }

    @Test
    fun `an unreadable copy at the result is deleted, and the save says the text is gone`() {
        boxFile.writeText("{\"version\": 1, \"text\": \"hello the")
        val (vm, _) = viewModel()
        until("the read-back") { vm.boxReadBack }
        val saving = vm.savePicked { text -> saveBoxText(context.contentResolver, uri, text, size = { 0L }, write = { true }, delete = {}) }
        shadowOf(Looper.getMainLooper()).idle()
        val (result, done) = runBlocking { saving.await() }
        assertEquals(SaveResult.Lost, result)
        assertNull(done)
        assertFalse(boxKept())
        assertNotLogged("hello the")
    }

    @Test
    fun `a picker result deletes a copy the read-back left alone because the box had text`() {
        for (result in listOf("Cancel", "Save")) {
            val before = boxOnShow()
            runBlocking { before.savePickerOpening() }

            val vm = typedBeforeReadBack() // the new process
            until("the read-back") { vm.boxReadBack }
            assertTrue("$result: left alone", boxKept())
            if (result == "Cancel") {
                vm.savePickerClosed()
            } else {
                var written: String? = null
                val saving = vm.savePicked { text -> written = text; SaveResult.Saved(null) }
                shadowOf(Looper.getMainLooper()).idle()
                runBlocking { saving.await() }
                assertEquals("the box as it is", "Typed meanwhile.", written)
            }
            assertFalse("$result: the result deletes it all the same", boxKept())
            KeptFileText(keptFile).delete()
        }
    }

    @Test
    fun `a screen that goes before its read-back comes back hands the copy to the next screen`() {
        val before = boxOnShow()
        runBlocking { before.savePickerOpening() }
        val text = before.state.value.transcript

        val process = KeptBoxText(boxFile).also { boxes += it }
        val (vm, _) = viewModel(process)
        storeOf(vm).clear() // gone before the read-back's result reached it
        shadowOf(Looper.getMainLooper()).idle()

        val (next, _) = viewModel(process)
        until("the box back in the next screen") { next.state.value.transcript == text }
        assertTrue(boxKept())
    }

    @Test
    fun `after a process death the seen moment doesn't delete the copy while the result's save writes`() {
        val before = boxOnShow()
        runBlocking { before.savePickerOpening() }

        val (vm, _) = viewModel()
        until("the box back") { vm.state.value.transcript.isNotEmpty() }
        vm.onResumed() // on show: the seen moment would start
        val writing = CompletableDeferred<Unit>()
        val saving = vm.savePicked { writing.await(); SaveResult.Saved(null) }
        pass(3 * DictateViewModel.SEEN_AFTER_MS)
        assertTrue("kept while the save writes: a death now still has it", boxKept())

        writing.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        runBlocking { saving.await() }
        assertFalse("the save's end deletes it", boxKept())
    }
}
