package app.marmalade.stt.ime

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.text.Editable
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.data.AppearanceSettings
import app.marmalade.stt.data.DataStoreTextProcSettings
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TestDataStores
import app.marmalade.stt.install.EngineRelease
import app.marmalade.stt.install.FakeFetcher
import app.marmalade.stt.install.ModelFilesDir
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.speech.FakeMic
import app.marmalade.stt.speech.FakeTranscriber
import app.marmalade.stt.speech.FakeVad
import app.marmalade.stt.speech.MicOverride
import app.marmalade.stt.speech.PhoneHardware
import app.marmalade.stt.speech.SherpaSttEngine
import app.marmalade.stt.speech.SmartTurnModel
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.speech.StreamingSession
import app.marmalade.stt.speech.loudHop
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * #290: a configuration change (rotation, dark theme) makes Android rebuild
 * the shown panel and start the same field again as if it were new. The real
 * [VoiceInputService] and the framework's own `InputMethodService` code run
 * here, over a fake engine and mic; Hilt is skipped and its fields set by hand.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VoiceInputServiceConfigChangeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val mics = CopyOnWriteArrayList<FakeMic>()
    private lateinit var controller: ServiceController<VoiceInputService>
    private lateinit var service: VoiceInputService
    private lateinit var inputMethod: InputMethodService.InputMethodImpl
    private lateinit var connection: EditableConnection

    /** The mic ends as a pause ends it: the session is over, the panel stays. */
    private var micEnds = false

    /** What the engine hears from the first sample on; null: nobody speaks. */
    private var heard: String? = null

    @Before
    fun start() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        MicOverride.factory = { _, _ -> FakeMic(if (heard == null) emptyList() else List(20) { loudHop }, endAfterScript = micEnds).also { mics += it } }
        val store = stores.open(File(tmp.root, "s.preferences_pb"))
        val settings = SpeechSettings(store)
        // Not Smart Turn: its detector would load ONNX Runtime.
        runBlocking { settings.setKeyboardEnd(EndOfDictation.TAP_STOP) }

        controller = Robolectric.buildService(VoiceInputService::class.java)
        service = controller.get()
        ReflectionHelpers.setField(Class.forName("app.marmalade.stt.ime.Hilt_VoiceInputService"), service, "injected", true)
        service.engines = engines(settings)
        service.textProcSettings = DataStoreTextProcSettings(store, settings)
        service.speechSettings = settings
        service.appearanceSettings = AppearanceSettings(store)
        controller.create()
        ReflectionHelpers.callInstanceMethod<Any?>(
            service.window, "setToken", ReflectionHelpers.ClassParameter.from(IBinder::class.java, Binder()),
        )
    }

    @After
    fun stop() {
        controller.destroy()
        MicOverride.factory = null
        idleUntil("every mic closed") { mics.all { it.closed } }
    }

    private fun engines(settings: SpeechSettings): SpeechEngineManager {
        val files = tmp.newFolder("files")
        val engine = SttEngineCatalog.default
        val dir = File(files, "${ModelInstaller.MODELS_DIR}/${engine.id}").apply { mkdirs() }
        for (f in engine.files) RandomAccessFile(File(dir, f.name), "rw").use { it.setLength(f.sizeBytes) }
        File(dir, ModelInstaller.RECORD_FILE).writeText(
            engine.files.joinToString(",\n", "{\n  \"files\": {\n", "\n  }\n}\n") { "    \"${it.name}\": \"${it.sha256}\"" },
        )
        runBlocking { settings.setSelectedEngine(engine.id) }
        val hardware = object : PhoneHardware {
            override fun totalMemBytes() = 4L shl 30
            override fun probeMs() = error("not measured here")
        }
        val installer = ModelInstaller(ModelFilesDir { files }, FakeFetcher(), EngineRelease {})
        return SpeechEngineManager(app, installer, settings, SmartTurnModel(app), hardware).also {
            it.createEngine = { installed, _, _, _, _, _, _ ->
                SherpaSttEngine(
                    descriptor = installed.descriptor,
                    loadModel = { FakeTranscriber { heard.orEmpty() } },
                    createVad = { FakeVad(speechFromSample = if (heard == null) Int.MAX_VALUE else 0) },
                    openMic = { _, _ -> error("the keyboard gives its own mic") },
                    newSession = { model, vad, options, openMic, _ -> StreamingSession(model, vad, options, openMic) },
                    usesEarlyVad = false,
                )
            }
        }
    }

    /** The app connects [field] as a new input: a tap on another field, or the same one attached again. */
    private fun connect(field: EditText, id: Int = 1) {
        val info = EditorInfo().apply {
            packageName = "com.example"
            fieldId = id
            inputType = EditorInfo.TYPE_CLASS_TEXT
            initialSelStart = field.selectionStart
            initialSelEnd = field.selectionEnd
        }
        connection = EditableConnection(field)
        inputMethod.startInput(connection, info)
        idle()
    }

    /** The user's keyboard hands over to ours in a text field: the panel shows. */
    private fun showPanel(field: EditText = EditText(app)) {
        inputMethod = service.onCreateInputMethodInterface() as InputMethodService.InputMethodImpl
        connect(field)
        systemShows()
        assertTrue("the panel is up", service.isInputViewShown)
    }

    private fun systemShows() = asSystem("mSystemCallingShowSoftInput") { inputMethod.showSoftInput(0, null) }

    private fun systemHides() {
        asSystem("mSystemCallingHideSoftInput") { inputMethod.hideSoftInput(0, null) }
        assertFalse("the panel is hidden", service.isInputViewShown)
    }

    /** The framework turns away an app that calls this itself: here we are the system. */
    private fun asSystem(flag: String, call: () -> Unit) {
        ReflectionHelpers.setField(InputMethodService.InputMethodImpl::class.java, inputMethod, flag, true)
        call()
        ReflectionHelpers.setField(InputMethodService.InputMethodImpl::class.java, inputMethod, flag, false)
        idle()
    }

    /** The service gave the keyboard back to the user's own. */
    private val handedBack: Boolean get() = ReflectionHelpers.getField(service, "keepOnHide")

    /** [field]'s text as its editor; [dead]: the app has closed it, so reads fail and edits go nowhere. */
    private class EditableConnection(private val field: EditText) : BaseInputConnection(field, true) {
        var dead = false
        override fun getEditable(): Editable = field.text
        override fun getTextBeforeCursor(length: Int, flags: Int) = if (dead) null else super.getTextBeforeCursor(length, flags)
        override fun setComposingText(text: CharSequence, newCursorPosition: Int) = dead || super.setComposingText(text, newCursorPosition)
        override fun commitText(text: CharSequence, newCursorPosition: Int) = dead || super.commitText(text, newCursorPosition)
    }

    private fun darkTheme() {
        val config = Configuration(service.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        val before = ReflectionHelpers.getField<Any?>(service, "mInputView")
        service.onConfigurationChanged(config)
        idle()
        assertTrue("Android rebuilt the panel", ReflectionHelpers.getField<Any?>(service, "mInputView") !== before)
        assertTrue("and shows it again", service.isInputViewShown)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun idleUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            assertTrue("timed out: $what", System.nanoTime() < deadline)
            Thread.sleep(5)
            idle()
        }
    }

    private val listening: Boolean
        get() = ReflectionHelpers.getField<kotlinx.coroutines.Job?>(service, "listenJob")?.isActive == true

    @Test
    fun `a paused panel stays paused through a configuration change (290)`() {
        micEnds = true
        showPanel()
        idleUntil("the first session paused") { mics.size == 1 && !listening }

        micEnds = false
        darkTheme()

        repeat(20) { Thread.sleep(10); idle() }
        assertEquals("the mic opened without a tap", 1, mics.size)
        assertFalse(listening)
    }

    @Test
    fun `a running session goes on through a configuration change (290)`() {
        showPanel()
        idleUntil("listening") { mics.size == 1 && mics[0].emitted.get() > 2 }

        darkTheme()

        repeat(20) { Thread.sleep(10); idle() }
        assertEquals(1, mics.size)
        assertFalse("the same mic is still open", mics[0].closed)
        assertTrue(listening)
    }

    /** What a rotation does on Android 15, 0.3 s after the configuration change (seen on the emulator). */
    @Test
    fun `a paused panel stays paused when the field is attached again after a rotation (290)`() {
        micEnds = true
        showPanel()
        idleUntil("the first session paused") { mics.size == 1 && !listening }
        darkTheme()

        connect(EditText(app))

        repeat(20) { Thread.sleep(10); idle() }
        assertEquals("the mic opened without a tap", 1, mics.size)
    }

    @Test
    fun `another field listens as usual, right after a configuration change too (290)`() {
        micEnds = true
        showPanel()
        idleUntil("the first session paused") { mics.size == 1 && !listening }
        darkTheme()

        connect(EditText(app), id = 2)
        idleUntil("a new session") { mics.size == 2 }
    }

    @Test
    fun `the same field listens again once the change is over (290)`() {
        micEnds = true
        showPanel()
        idleUntil("the first session paused") { mics.size == 1 && !listening }
        darkTheme()

        shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
        connect(EditText(app))
        idleUntil("a new session") { mics.size == 2 }
    }

    /** Speak [text] into [field] until its partial shows there, then turn the phone. */
    private fun speakAndRotate(field: EditText, text: String = "hello brave world") {
        heard = text
        showPanel(field)
        idleUntil("the partial shows") { field.text.toString().endsWith(text, ignoreCase = true) }
        darkTheme()
    }

    /** The app closes the field's connection: an `EditText` keeps the partial, as ordinary text. */
    private fun close(field: EditText) = BaseInputConnection.removeComposingSpans(field.text)

    private fun tapMic() = ReflectionHelpers.callInstanceMethod<Any?>(service, "onMic")

    @Test
    fun `a running session goes on when the field is attached again after a rotation, its words written once (306)`() {
        val field = EditText(app).apply { setText("Note: "); setSelection(6) }
        speakAndRotate(field)

        close(field)
        connect(field)

        repeat(20) { Thread.sleep(10); idle() }
        assertEquals("no new session", 1, mics.size)
        assertFalse("the same mic is still open", mics[0].closed)

        tapMic()
        idleUntil("the session ended") { !listening }
        assertEquals("Note: hello brave world", field.text.toString())
    }

    /** An activity made anew by the rotation: another view with the field's id and, restored, its text. */
    @Test
    fun `a running session goes on in the field an app made anew after a rotation (306)`() {
        val field = EditText(app)
        speakAndRotate(field)

        val restored = EditText(app).apply { setText(field.text.toString()); setSelection(field.length()) }
        connect(restored)
        tapMic()
        idleUntil("the session ended") { !listening }

        assertEquals(1, mics.size)
        assertEquals("Hello brave world", restored.text.toString())
    }

    /** The app closes the old field about 0.2 s before the keyboard hears of it (seen on the emulator). */
    @Test
    fun `words heard when the app has closed the old field wait for the new one (306)`() {
        val field = EditText(app)
        speakAndRotate(field)
        val restored = EditText(app).apply { setText(field.text.toString()); setSelection(field.length()) }
        connection.dead = true

        heard = "hello brave new world"
        idleUntil("the next partial waits") { !ReflectionHelpers.getField<StateFlow<Boolean>>(service, "fieldThere").value }
        connect(restored)
        tapMic()
        idleUntil("the session ended") { !listening }

        assertEquals(1, mics.size)
        assertEquals("Hello brave new world", restored.text.toString())
    }

    /** Unlike a messenger's Send, which empties the field on purpose (#161): here nothing was sent. */
    @Test
    fun `a field that lost its text in the rotation gets all the words (306)`() {
        speakAndRotate(EditText(app))

        val empty = EditText(app)
        connect(empty)
        tapMic()
        idleUntil("the session ended") { !listening }

        assertEquals("no new session", 1, mics.size)
        assertEquals("Hello brave world", empty.text.toString())
    }

    @Test
    fun `another field after a rotation gets nothing of the running session, and a new one starts (306)`() {
        speakAndRotate(EditText(app))

        val other = EditText(app).apply { setText("mine"); setSelection(0, 4) }
        heard = null
        connect(other, id = 2)
        idleUntil("a new session") { mics.size == 2 }

        assertTrue("the old session's mic closed", mics[0].closed)
        assertEquals("mine", other.text.toString())
    }

    @Test
    fun `a running session is dropped when no field comes back after the rotation (306)`() {
        speakAndRotate(EditText(app))

        ReflectionHelpers.callInstanceMethod<Any?>(service, "doFinishInput")
        idle()
        assertFalse("still waiting for the field", mics[0].closed)

        shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
        idleUntil("the mic closed") { mics[0].closed }
        assertFalse(listening)
    }

    @Test
    fun `without a rotation, a field attached again starts a new session, as before (306)`() {
        val field = EditText(app)
        heard = "hello brave world"
        showPanel(field)
        idleUntil("the partial shows") { field.text.isNotEmpty() }

        connect(field)

        idleUntil("a new session") { mics.size == 2 }
        assertTrue(mics[0].closed)
    }

    /** The panel is started again with the field's selection from when it was focused: long out of date. */
    @Test
    fun `delete after a configuration change takes the word before the cursor, not a selection long gone (290)`() {
        micEnds = true
        val field = EditText(app).apply { setText("hello brave world"); setSelection(0, 5) }
        showPanel(field)
        idleUntil("the first session paused") { mics.size == 1 && !listening }
        field.setSelection(17)
        service.onUpdateSelection(0, 5, 17, 17, -1, -1)

        darkTheme()
        ReflectionHelpers.getField<ImeTextWriter>(service, "writer").deleteWord()

        assertEquals("hello brave", field.text.toString())
    }

    // ---- Android 16 hides the panel itself while the app rebuilds its screen (#324) ------------

    @Test
    fun `a running session goes on through Android's own hide after a rotation, its words written once (324)`() {
        val field = EditText(app).apply { setText("Note: "); setSelection(6) }
        speakAndRotate(field)
        close(field)
        connect(field)

        systemHides()
        heard = "hello brave new world"
        repeat(10) { Thread.sleep(10); idle() }
        systemShows()

        assertFalse("the keyboard stays ours", handedBack)
        assertEquals("no new session", 1, mics.size)
        assertFalse("the same mic is still open", mics[0].closed)
        tapMic()
        idleUntil("the session ended") { !listening }
        assertEquals("Note: hello brave new world", field.text.toString())
    }

    @Test
    fun `the field may be attached again while the panel is hidden (324)`() {
        val field = EditText(app)
        speakAndRotate(field)

        systemHides()
        close(field)
        connect(field)
        systemShows()

        assertEquals("no new session", 1, mics.size)
        tapMic()
        idleUntil("the session ended") { !listening }
        assertEquals("Hello brave world", field.text.toString())
    }

    @Test
    fun `a paused panel stays paused and ours through that hide (324)`() {
        micEnds = true
        showPanel()
        idleUntil("the first session paused") { mics.size == 1 && !listening }
        darkTheme()

        systemHides()
        systemShows()

        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        assertEquals("the mic opened without a tap", 1, mics.size)
        assertFalse("the keyboard stays ours", handedBack)
    }

    @Test
    fun `a panel that stays hidden after a rotation ends the session and hands the keyboard back (324)`() {
        val field = EditText(app).apply { setText("Note: "); setSelection(6) }
        speakAndRotate(field)

        systemHides()
        assertFalse("Android may show it again", mics[0].closed)

        shadowOf(Looper.getMainLooper()).idleFor(550, TimeUnit.MILLISECONDS)
        idleUntil("the mic closed") { mics[0].closed }
        assertTrue(handedBack)
        assertEquals("the partial went, as with any hide", "Note: ", field.text.toString())
    }

    @Test
    fun `another field after that hide gets nothing of the session (324)`() {
        speakAndRotate(EditText(app))
        systemHides()

        val other = EditText(app).apply { setText("mine"); setSelection(4) }
        heard = null
        connect(other, id = 2)
        systemShows()

        idleUntil("a new session") { mics.size == 2 }
        assertTrue("the old session's mic closed", mics[0].closed)
        assertEquals("mine", other.text.toString())
    }

    /** Hides [end] cuts short: the session is over with no time passing. */
    private fun assertEndsAtOnce(end: () -> Unit) {
        val field = EditText(app)
        speakAndRotate(field)
        end()
        assertTrue(handedBack)
        assertFalse(listening)
        idleUntil("the mic closed") { mics[0].closed }
    }

    @Test
    fun `a second hide after the same rotation ends the session at once (324)`() = assertEndsAtOnce {
        systemHides()
        systemShows()
        assertTrue("the first one passes", listening)
        systemHides()
    }

    @Test
    fun `the screen going off after a rotation ends the session at once (324)`() = assertEndsAtOnce {
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        systemHides()
    }

    /** Home right after a turn: Android gives the shown panel to the launcher, then hides it (seen on Android 16). */
    @Test
    fun `a hide after another field took the panel ends the session at once (324)`() = assertEndsAtOnce {
        connect(EditText(app), id = 2)
        systemHides()
    }

    @Test
    fun `another app or keyboard taking over while hidden ends the session at once (324)`() = assertEndsAtOnce {
        systemHides()
        assertTrue("Android may show it again", listening)
        inputMethod.unbindInput()
        idle()
    }

    @Test
    fun `without a rotation a hide ends the session at once, as before (324)`() {
        heard = "hello brave world"
        val field = EditText(app)
        showPanel(field)
        idleUntil("the partial shows") { field.text.isNotEmpty() }

        systemHides()

        assertTrue(handedBack)
        assertFalse(listening)
        idleUntil("the mic closed") { mics[0].closed }
    }

    // ---- The screen goes off and Android doesn't hide the panel (#325) ------------------------

    private fun screen(on: Boolean) {
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(on)
        app.sendBroadcast(Intent(if (on) Intent.ACTION_SCREEN_ON else Intent.ACTION_SCREEN_OFF))
        idle()
    }

    private val screenReceivers: Int
        get() = shadowOf(app).registeredReceivers.count { it.intentFilter.hasAction(Intent.ACTION_SCREEN_OFF) }

    @Test
    fun `the screen going off closes the mic though the panel never hides (325)`() {
        heard = "hello brave world"
        val field = EditText(app).apply { setText("Note: "); setSelection(6) }
        showPanel(field)
        idleUntil("the partial shows") { field.text.endsWith("world") }

        screen(on = false)

        idleUntil("the session ended") { !listening }
        idleUntil("the mic closed") { mics.single().closed }
        assertTrue("the user's keyboard is back", handedBack)
        assertEquals("the partial went, as with any hide", "Note: ", field.text.toString())

        screen(on = true)
        repeat(20) { Thread.sleep(10); idle() }
        assertEquals("nothing listens by itself", 1, mics.size)
    }

    @Test
    fun `also right after a turn, with the field attached again (325)`() {
        val field = EditText(app)
        speakAndRotate(field)
        close(field)
        connect(field)

        screen(on = false)

        idleUntil("the session ended") { !listening }
        idleUntil("the mic closed") { mics.single().closed }
        assertTrue(handedBack)
    }

    @Test
    fun `also while the field is away after a turn, whose new field stays as it is (325)`() {
        speakAndRotate(EditText(app))
        ReflectionHelpers.callInstanceMethod<Any?>(service, "doFinishInput")
        idle()

        screen(on = false)

        idleUntil("the session ended") { !listening }
        idleUntil("the mic closed") { mics.single().closed }
        assertTrue(handedBack)
    }

    /** What Android does without a turn: the input finishes before the screen counts as off, and the panel isn't hidden. */
    @Test
    fun `input that finishes as the screen goes off hands the keyboard back, also from a paused panel (325)`() {
        micEnds = true
        showPanel()
        idleUntil("the session paused") { mics.size == 1 && !listening }

        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        ReflectionHelpers.callInstanceMethod<Any?>(service, "doFinishInput")
        idle()

        assertTrue("or the panel would listen when the screen is back on", handedBack)
    }

    @Test
    fun `a session started with the screen already off ends (325)`() {
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        inputMethod = service.onCreateInputMethodInterface() as InputMethodService.InputMethodImpl
        connect(EditText(app))
        systemShows()

        idleUntil("the session ended") { !listening }
        idleUntil("the mic closed, if it opened") { mics.all { it.closed } }
        assertTrue(handedBack)
    }

    @Test
    fun `the screen is watched only while a session runs (325)`() {
        assertEquals(0, screenReceivers)
        showPanel()
        idleUntil("listening") { mics.size == 1 && mics[0].emitted.get() > 2 }
        assertEquals(1, screenReceivers)

        tapMic()
        idleUntil("the session ended") { !listening }
        idleUntil("the screen no longer watched") { screenReceivers == 0 }
    }

    // ---- "Scratch that" across sessions (#164): what counts as the same field -----------------

    /** Dictates "Hello brave world" into [field] (Tap to stop) and stops. */
    private fun dictate(field: EditText) {
        heard = "hello brave world"
        showPanel(field)
        idleUntil("the partial shows") { field.text.toString().endsWith("world") }
        tapMic()
        idleUntil("the session ended") { !listening }
    }

    /**
     * Taps the mic, says "scratch that" and stops. The words go straight to the service's writer: the fake
     * VAD hears speech in an engine's first session only.
     */
    private fun tapAndScratch() {
        val sessions = mics.size
        heard = null
        tapMic()
        idleUntil("a new session") { mics.size > sessions }
        ReflectionHelpers.getField<ImeTextWriter>(service, "writer")
            .commitFinal("Scratch that.", nearSilent = false, pipeline = TextPipeline(TextProcConfig()))
        tapMic()
        idleUntil("the session ended") { !listening }
    }

    @Test
    fun `stop, tap and scratch that takes the dictated text only (164)`() {
        val field = EditText(app).apply { setText("Note:"); setSelection(5) }
        dictate(field)
        assertEquals("Note: hello brave world", field.text.toString())
        tapAndScratch()
        assertEquals("Note:", field.text.toString())
    }

    @Test
    fun `also after a rotation in between, in the field attached again (164)`() {
        val field = EditText(app).apply { setText("Note:"); setSelection(5) }
        dictate(field)
        darkTheme()
        connect(field)
        tapAndScratch()
        assertEquals("Note:", field.text.toString())
    }

    /** The app moves input to a field that holds the same words: a new start, or a restart as Compose and web pages do. */
    private fun moveTo(info: EditorInfo.() -> Unit, restarting: Boolean): EditText {
        val other = EditText(app).apply { setText("Hello brave world"); setSelection(length()) }
        connection = EditableConnection(other)
        val editor = EditorInfo().apply {
            packageName = "com.example"
            fieldId = 1
            inputType = EditorInfo.TYPE_CLASS_TEXT
            initialSelStart = other.length()
            initialSelEnd = other.length()
            info()
        }
        if (restarting) inputMethod.restartInput(connection, editor) else inputMethod.startInput(connection, editor)
        idle()
        return other
    }

    @Test
    fun `a restart on the same field keeps what was dictated (164)`() {
        dictate(EditText(app))
        val field = moveTo({}, restarting = true)
        tapAndScratch()
        assertEquals("", field.text.toString())
    }

    @Test
    fun `a restart on a field its app describes otherwise is another field (164)`() {
        dictate(EditText(app))
        val other = moveTo({ hintText = "Comment" }, restarting = true)
        tapAndScratch()
        assertEquals("Hello brave world", other.text.toString())
    }

    @Test
    fun `a field newly started with the same words has nothing dictated (164)`() {
        dictate(EditText(app))
        heard = null
        val other = moveTo({ fieldId = 2 }, restarting = false)
        idleUntil("a new session") { mics.size == 2 }
        tapMic()
        idleUntil("the session ended") { !listening }
        tapAndScratch()
        assertEquals("Hello brave world", other.text.toString())
    }
}
