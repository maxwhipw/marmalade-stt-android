package app.marmalade.stt.ui.screen

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.R
import app.marmalade.stt.data.DataStoreTextProcSettings
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.speech.AudioFile
import app.marmalade.stt.speech.FakeMic
import app.marmalade.stt.speech.FakeTranscriber
import app.marmalade.stt.speech.FakeVad
import app.marmalade.stt.speech.HOP
import app.marmalade.stt.speech.MicCapture
import app.marmalade.stt.speech.PhoneHardware
import app.marmalade.stt.speech.SherpaSttEngine
import app.marmalade.stt.speech.SmartTurnModel
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.speech.StreamingSession
import app.marmalade.stt.transcribe.FileTranscription
import app.marmalade.stt.transcribe.NotificationAsk
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.setThemedContent
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * The real Dictate screen and its ViewModel (#232), over a real [FileTranscription] and
 * [SpeechEngineManager] with a fake model and file: a shared audio file's run shows its card
 * with Cancel, which ends it, and the run asks for the notification permission once; Save as file keeps
 * the box in a private copy while its picker is open, deleted at the picker's result (#254).
 * ([FileRunUiTest] covers the card and the dialog effect on their own.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class DictateFileRunScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val ultra = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!

    @After
    fun close() = scope.cancel()

    private fun string(id: Int) = rule.activity.getString(id)

    /** Silence for as long as the run goes on: it ends only by Cancel. */
    private class EndlessFile(mic: FakeMic = FakeMic()) : AudioFile, MicCapture by mic {
        override val durationMs: Long = 600_000
        override val decodedMs: Long get() = 0
    }

    private fun viewModel(keptBox: KeptBoxText = KeptBoxText(File(tmp.root, "kept-box-text.json"))): DictateViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val filesDir = tmp.newFolder("files")
        val dir = File(filesDir, "${ModelInstaller.MODELS_DIR}/${ultra.id}").apply { mkdirs() }
        for (f in ultra.files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
        File(dir, ModelInstaller.RECORD_FILE).writeText(
            ultra.files.joinToString(",\n", "{\n  \"files\": {\n", "\n  }\n}\n") { "    \"${it.name}\": \"${it.sha256}\"" },
        )
        val installer = ModelInstaller(ModelFilesDir { filesDir }, FakeFetcher(), EngineRelease {})
        val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(tmp.root, "s.preferences_pb") })
        val settings = SpeechSettings(store)
        val hardware = object : PhoneHardware {
            override fun totalMemBytes() = 4L shl 30
            override fun probeMs() = error("not measured here")
        }
        val engines = SpeechEngineManager(context, installer, settings, SmartTurnModel(context), hardware).also {
            it.createEngine = { installed, _, _, _, _, _, _ ->
                SherpaSttEngine(
                    descriptor = installed.descriptor,
                    loadModel = { FakeTranscriber { "words" } },
                    createVad = { FakeVad(speechFromSample = Int.MAX_VALUE, segmentsAt = List(50) { n -> (n + 1) * 20 * HOP }) },
                    openMic = { _, _ -> FakeMic() },
                    newSession = { model, vad, options, openMic, _ -> StreamingSession(model, vad, options, openMic) },
                    usesEarlyVad = false,
                )
            }
        }
        // Android 13+, not granted: this run is the one that asks.
        val ask = NotificationAsk(
            context,
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(tmp.root, "n.preferences_pb") }),
        ).apply {
            sdk = 33
            granted = { false }
        }
        val files = FileTranscription(context, engines, ask).apply {
            openAudio = { _, _ -> EndlessFile() }
            keepAlive = {}
            notifyDone = {}
            clearDone = {}
        }
        return DictateViewModel(context, engines, installer, DataStoreTextProcSettings(store, settings), files, keptBox)
    }

    @Test
    fun `a shared file's run shows its card with Cancel, and asks for notifications once`() {
        val vm = viewModel()
        val shared = SharedAudio(Uri.parse("content://test/interview.m4a"), id = 1L)
        rule.setThemedContent { DictateScreen(onOpenEngines = {}, sharedAudio = shared, viewModel = vm, showNotices = false) }

        val card = hasText(string(R.string.dictate_file_transcribing))
        rule.waitUntil(10_000) { rule.onAllNodes(card).fetchSemanticsNodes().isNotEmpty() }

        // The real screen composes the notification ask (#232 item 1).
        rule.waitUntil(10_000) { shadowOf(rule.activity).lastRequestedPermission != null }
        val request = shadowOf(rule.activity).lastRequestedPermission!!
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), request.requestedPermissions.toList())

        // Cancel on the card ends the run, and the card goes (#232 item 2).
        rule.onNode(hasText(string(R.string.file_cancel)) and hasClickAction()).performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(card).fetchSemanticsNodes().isEmpty() }
        assertEquals("one dialog", request, shadowOf(rule.activity).lastRequestedPermission)
    }

    @Test
    fun `Save as file keeps the box while the picker is open, and the copy goes at its result, saved or cancelled`() {
        // Android closed the app behind the picker last time: its box is kept, and comes back with its card.
        val boxFile = File(tmp.root, "kept-box-text.json")
        runBlocking { KeptBoxText(boxFile).keep("Hello from before.", FileDone("interview.m4a", stopped = false)) }
        val vm = viewModel(KeptBoxText(boxFile))
        rule.setThemedContent { DictateScreen(onOpenEngines = {}, viewModel = vm, showNotices = false) }
        val save = hasText(string(R.string.file_save)) and hasClickAction()
        rule.waitUntil(10_000) { rule.onAllNodes(save).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasText("Hello from before.", substring = true)).assertExists()

        // Saved: the picker opens with the copy on disk, and its result writes the box and deletes the copy.
        // The seeded copy goes first, so the one found below is the one Save wrote.
        rule.waitUntil(10_000) { mainIdle(); vm.boxReadBack }
        boxFile.delete()
        rule.onNode(save).performClick()
        val picker = rule.waitForPicker()
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
        assertEquals("interview.txt", picker.getStringExtra(Intent.EXTRA_TITLE))
        assertTrue("written for the open picker", boxFile.exists())
        assertTrue(boxFile.readText().contains("Hello from before."))
        val saved = File(tmp.root, "interview.txt").apply { createNewFile() }
        shadowOf(rule.activity).receiveResult(picker, Activity.RESULT_OK, Intent().setData(Uri.fromFile(saved)))
        rule.waitUntil(10_000) { mainIdle(); !boxFile.exists() }
        rule.waitUntil(10_000) { saved.readText() == "Hello from before." }

        // Cancelled: the same.
        rule.onNode(save).performClick()
        val again = rule.waitForPicker()
        assertTrue(boxFile.exists())
        shadowOf(rule.activity).receiveResult(again, Activity.RESULT_CANCELED, null)
        rule.waitUntil(10_000) { mainIdle(); !boxFile.exists() }
        rule.onNode(hasText("Hello from before.", substring = true)).assertExists()
    }

    /** #301: it used to close the app, and the box's text with it. */
    @Test
    fun `Transcribe on a phone with no document picker says so`() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).checkActivities(true)
        val vm = viewModel()
        rule.setThemedContent { DictateScreen(onOpenEngines = {}, viewModel = vm, showNotices = false) }
        rule.onNode(hasContentDescription(string(R.string.dictate_transcribe_file)) and hasClickAction()).performClick()
        assertEquals(string(R.string.file_no_picker), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `a phone with no document picker keeps no copy, and says the text wasn't saved`() {
        val boxFile = File(tmp.root, "kept-box-text.json")
        runBlocking { KeptBoxText(boxFile).keep("Hello from before.", FileDone("interview.m4a", stopped = false)) }
        val vm = viewModel(KeptBoxText(boxFile))
        // Nothing answers ACTION_CREATE_DOCUMENT: starting it throws ActivityNotFoundException.
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).checkActivities(true)
        rule.setThemedContent { DictateScreen(onOpenEngines = {}, viewModel = vm, showNotices = false) }
        val save = hasText(string(R.string.file_save)) and hasClickAction()
        rule.waitUntil(10_000) { rule.onAllNodes(save).fetchSemanticsNodes().isNotEmpty() }

        rule.onNode(save).performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasText(string(R.string.file_save_failed))).fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(10_000) { mainIdle(); !boxFile.exists() }
        rule.onNode(hasText("Hello from before.", substring = true)).assertExists()
    }

    /**
     * Runs the main looper's due messages: the ViewModel's save resumes there (Dispatchers.Main) after its IO,
     * which the Compose rule's waits don't run by themselves.
     */
    private fun mainIdle() = shadowOf(Looper.getMainLooper()).idle()

    /** Waits for the next activity the screen starts (Save as file's picker, once its copy is written). */
    private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, ComponentActivity>.waitForPicker(): Intent {
        var next: Intent? = null
        waitUntil(10_000) {
            next = shadowOf(activity).nextStartedActivityForResult?.intent
            next != null
        }
        return next!!
    }
}
