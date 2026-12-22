package app.marmalade.stt.ime

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.marmalade.stt.MainActivity
import app.marmalade.stt.data.AppearanceSettings
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TextProcSettings
import app.marmalade.stt.speech.EngineHold
import app.marmalade.stt.speech.HeadsetMic
import app.marmalade.stt.speech.ListenRequest
import app.marmalade.stt.speech.ListenSurface
import app.marmalade.stt.speech.ListenTiming
import app.marmalade.stt.speech.LivePipeline
import app.marmalade.stt.speech.Quiet
import app.marmalade.stt.speech.SessionStop
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.speech.SttErrorKind
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.speech.openMicCapture
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.system.awaitScreenOff
import app.marmalade.stt.system.isScreenOn
import app.marmalade.stt.ui.components.KeepScreenOn
import app.marmalade.stt.ui.theme.Appearance
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// -----------------------------------------------------------------------------
// Data flow
// -----------------------------------------------------------------------------
//   FUTO Keyboard (or any keyboard's mic key) switches to our voice subtype
//     │
//     ▼
//   onStartInputView ── mic permission? model installed? ──no──► blocker
//     │                  (Allow → MicPermissionActivity, Open app → MainActivity;
//     │                   re-checked the next time the panel is shown)
//     yes → startListening(): SpeechEngineManager.listen(KEYBOARD) in the service scope
//     │   (Settings → End of speech → Voice keyboard, #43: VoiceIme.configured)
//     │   (KeyboardText: TakenWords cuts what the app took, #161, then:)
//     │   Partial → LivePipeline cleanPartial → panel; ImeTextWriter.showPartial: the partial as the
//     │             Final would write it, in the composing region (a keyboard switch commits it, #223)
//     │   Final   → ImeTextWriter.commitFinal: LivePipeline → TextEdit
//     │             → deleteSurroundingText + commitText
//     │   other   → VoiceIme.reduce → panel
//     │
//     ├── mic tap: running → the session's stop (Final lands, stay here; unlocks);
//     │            idle → start (a finger starts it as it touches down)
//     ├── mic held past the hold threshold (push to talk, #132): idle → started at
//     │            touch-down; held (VoiceIme.holding) → no auto end but an end word,
//     │            no idle pause; let go → the session's stop, as the mic tap
//     ├── mic long-press accessibility action (#43): idle → start locked; running in
//     │            an auto mode → lock (VoiceIme.locking); not offered in Tap to stop
//     ├── Done:    running → the session's stop, switch back once the flow ends
//     │            (every switch back waits for the editor's edits: KeyboardText.handBack, #161);
//     │            idle → switch back now
//     ├── a Final that added words in an auto mode (Smart Turn, Pause, End word),
//     │            unlocked → the session's stop (VoiceIme.autoEnds; commands only, #163, don't):
//     │            Smart Turn stays here, as the mic tap (#260); Pause and End word as Done
//     ├── Cancel:  abort (no Final), drop the partial, switch back
//     ├── Bluetooth key (#246; only while a connected device offers a mic): flips the
//     │            remembered headset mic (HeadsetMic.tap → SpeechSettings.headsetMic), at once
//     │            for a running session; HeadsetMic.around routes each session's mic to the
//     │            headset while wanted, gives it back as the mic closes, and falls back to the
//     │            phone's mic ("Switched to the phone mic") if the headset goes or fails
//     ├── delete (#168, #228): ImeTextWriter.deleteWord, the selection or the word before the
//     │            cursor; listening goes on. Disabled while a partial shows. onUpdateSelection
//     │            feeds the writer the selection (selectionChanged) between onStartInputView
//     │            and onFinishInputView (inputStarted, inputFinished)
//     ├── 30 s without speech (IdleTimeout) → the session's stop: pause, stay here
//     │            (auto modes, unlocked: VoiceIme.idlePauses)
//     ├── the app restarts input on the same field and the field is empty (a messenger's
//     │            Send took the text): KeyboardText leaves those words out from then on (#161);
//     │            the field still holds the partial: it goes back under composing (#130 F7, #238)
//     ├── onUpdateSelection with no composing region while a partial shows (the editor
//     │            finished composing it itself, #238): the next edit takes it back first; when the
//     │            field reads empty then (a web page's Send cleared its box by script, no
//     │            restart), KeyboardText counts the partial as taken, as above (#258)
//     ├── a rotation or theme change (#290): the panel is rebuilt over the same field; a session
//     │            goes on, a paused panel stays paused. When the app then attaches the field again
//     │            (within 3 s), the session's text waits for it (#306); so does a hide of
//     │            Android's own meanwhile, for 0.5 s (Android 16, #324)
//     ├── the system Back during a session (#271) → as Done: the Final lands, then switch back
//     ├── panel hidden / input finished (but see the rotation above) / service destroyed → abort
//     ├── the screen goes off → as panel hidden, whether or not Android hides it (#325)
//     └── panel hidden without Done or Cancel (Back while idle, Home) → also switch back
//
//   While the panel is shown (no blocker) it holds the engine
//   (SpeechEngineManager.hold, #78): a second mic tap doesn't reload the model.
//   Input finished / panel hidden / service destroyed closes the hold.
//   While a session runs the input view keeps the screen on (KeepScreenOn, #248).
//
//   The keyboard never holds the mic while it isn't shown, but for that half second. Audio and text stay
//   in memory (ARCHITECTURE.md D10).
// -----------------------------------------------------------------------------

/**
 * The voice keyboard (ARCHITECTURE.md D6). Listens while its panel is shown
 * and writes what it hears into the focused editor, then hands the user back
 * to their keyboard with `switchToPreviousInputMethod()`.
 *
 * An input method isn't an activity, so to host Compose it is its own
 * [LifecycleOwner] (RESUMED while the panel is shown), [SavedStateRegistryOwner]
 * and [ViewModelStoreOwner].
 */
@AndroidEntryPoint
class VoiceInputService :
    InputMethodService(),
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner {

    @Inject lateinit var engines: SpeechEngineManager

    @Inject lateinit var textProcSettings: TextProcSettings

    @Inject lateinit var speechSettings: SpeechSettings

    @Inject lateinit var appearanceSettings: AppearanceSettings

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var pipeline: LivePipeline

    /**
     * Settings → Appearance, read from onCreate so the panel opens in it;
     * null until the read returns, and the panel draws nothing until then.
     */
    private lateinit var appearance: StateFlow<Appearance?>

    private val writer = ImeTextWriter(HeldStops.PROCESS) { currentInputConnection?.asEditorConnection() }

    /** The session's text into the editor, less what the app took (#161). */
    private val text = KeyboardText(writer)

    private val _state = MutableStateFlow(VoiceImeState())

    /** The panel state without the level, so level updates don't recompose the text. */
    private val panelState: StateFlow<VoiceImeState> = _state
        .map { it.copy(level = 0f) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, _state.value)

    private val level: StateFlow<Float> = _state
        .map { it.level }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, 0f)

    private var listenJob: Job? = null

    /** The mic's touch-down started the session ([onMicDown]), so its tap must not stop it. */
    private var micDownStarted = false

    /** [listenJob]'s session's stop, there from the tap on (#140: a Done before the engine listens still counts). */
    private var sessionStop: SessionStop? = null

    /** Keeps the model loaded between this panel's sessions while it is shown (#78). */
    private var engineHold: EngineHold? = null

    /** The headset mic (#246): the Bluetooth key's state, and the route around each session's mic. */
    private lateinit var headset: HeadsetMic

    /** Keeps the Bluetooth key's device list live while the panel is shown. */
    private var headsetWatch: AutoCloseable? = null

    /**
     * The panel is about to hide for a reason that must not hand the keyboard
     * back: switchBack() already did, or we opened our own activity (the mic
     * prompt, the app), after which the user returns to this panel.
     */
    private var keepOnHide = false

    /** Inside [onConfigurationChanged]: the panel is being rebuilt over the same field. */
    private var reconfiguring = false

    /** The field the panel was up on at the last configuration change, for a moment ([SETTLE_MS]); null once the panel hides (#290). */
    private var turnedField: TurnedField? = null

    /** The field input last started on, as far as its app describes it (#164). */
    private var fieldKind: FieldKind? = null

    /**
     * False while the running session waits for its field to come back after a configuration change
     * (#306): its events wait too ([onEvent]), and are written once it is there ([fieldIsBack]).
     */
    private val fieldThere = MutableStateFlow(true)

    /** Bumped when that field is back: its app may have a new window, which doesn't know our Back callback ([takeBackDuringSessions]). */
    private val fieldReturns = MutableStateFlow(0)

    /** Ends that wait when the field doesn't come back in time. */
    private var fieldWait: Job? = null

    /** The panel hid right after a configuration change: ends everything unless Android shows it again soon (#324). */
    private var hideWait: Job? = null

    /** The field's connection as it hid: the same one when it shows again means nothing else has changed. */
    private var hiddenOn: InputConnection? = null

    /** Bumped by every start and abort, so a dropped session's cleanup can't touch its successor. */
    private var sessionId = 0

    override fun onCreate() {
        super.onCreate() // Hilt injects here
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        pipeline = LivePipeline(scope, textProcSettings)
        appearance = appearanceSettings.appearance.stateIn(scope, SharingStarted.Eagerly, null)
        headset = HeadsetMic.get(this)
        if (Build.VERSION.SDK_INT >= 33) takeBackDuringSessions()
        // The stored choice, read once per process (the route outlives this service): after that the
        // key's taps are the only source, so neither a write in flight nor a later service's read
        // undoes a tap (HeadsetMic.restore).
        scope.launch { headset.restore(speechSettings.headsetMic.first()) }
        scope.launch {
            headset.state.collect { h -> _state.update { it.copy(headset = h.key, micFellBack = h.fellBack) } }
        }
    }

    override fun onCreateInputView(): View {
        // Compose finds its owners on the window's root view.
        window.window!!.decorView.setViewTreeOwners()
        return ComposeView(this).apply {
            setViewTreeOwners()
            setContent {
                val state by panelState.collectAsStateWithLifecycle()
                // Compose State, not the StateFlow's value: the ring's
                // snapshotFlow only sees changes to snapshot state.
                val levelState = level.collectAsStateWithLifecycle()
                // A long dictation must not end because the screen timed out (#248): the
                // input view holds it on while a session runs, through its Final.
                KeepScreenOn(state.phase.isActive)
                // Nothing until Settings → Appearance is read (milliseconds), so a cold start never flashes the default theme.
                val panelAppearance = appearance.collectAsStateWithLifecycle().value ?: return@setContent
                InAppLanguage {
                    VoiceImePanel(
                        state = state,
                        appearance = panelAppearance,
                        level = { levelState.value },
                        onCancel = ::onCancel,
                        onMic = ::onMic,
                        onMicDown = ::onMicDown,
                        onMicTapUp = ::onMicTapUp,
                        onMicHold = ::onMicHold,
                        onMicRelease = ::onMicRelease,
                        onMicLock = ::onMicLock,
                        onDone = ::onDone,
                        onDelete = writer::deleteWord,
                        onHeadset = ::onHeadset,
                        onAllowMic = { startActivityInNewTask(Intent(this@VoiceInputService, MicPermissionActivity::class.java)) },
                        onOpenApp = { startActivityInNewTask(MainActivity.openIntent(this@VoiceInputService)) },
                    )
                }
            }
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /**
     * A rotation or a theme change (#290): Android rebuilds the shown panel and, inside this call,
     * starts the same field again as if it were new ([onStartInputView] with `restarting` false). After a
     * rotation the app's field may also come back over a new connection (0.3 s later on Android 15, or
     * once the app has rebuilt its screen), which looks like a new field too: [turnedField] tells, and a
     * running session waits for it ([waitForField], #306). Android 16 also hides the panel while the app
     * rebuilds its screen, and shows it again within 0.2 s ([hideMayPass], #324).
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        if (isInputViewShown) turnedField = currentInputEditorInfo?.let { TurnedField(it) }
        reconfiguring = true
        try {
            super.onConfigurationChanged(newConfig)
        } finally {
            reconfiguring = false
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        keepOnHide = false
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        // Back from a hide of Android's own, over the very same connection (#324).
        val onlyHid = hideWait != null && hiddenOn != null && hiddenOn === currentInputConnection
        forgetHide()
        val sameField = onlyHid || turnedField?.isBack(info) == true
        if (!fieldThere.value && !sameField) dropSession() // it waited for another field: before this one is the writer's
        val onlyThePanel = reconfiguring || onlyHid
        if (!onlyThePanel && !sameField) turnedField?.hideMayPass = false // Home right after a turn: the launcher has it
        if (!onlyThePanel) { // else the field and its text go on, and info's selection is from when it was focused
            // Compose and web pages restart input when the focus moves between their fields too.
            val kind = FieldKind(info)
            writer.inputStarted(
                info.inputType, info.initialSelStart, info.initialSelEnd,
                sameField = (restarting || sameField) && kind == fieldKind,
            )
            fieldKind = kind
            writer.editorField = HeldStops.fieldOf(info) // #249: where a held full stop is kept
        }
        // Either may have changed while the panel was away (permission
        // granted, model downloaded or removed).
        val blocker = when {
            !hasMicPermission() -> VoiceImeBlocker.NO_MIC_PERMISSION
            !engines.isReady() -> VoiceImeBlocker.NO_MODEL
            else -> null
        }
        _state.update { VoiceIme.blocked(it, blocker) }
        if (blocker != null) {
            abort()
            closeHolds()
            return
        }
        if (engineHold == null) engineHold = engines.hold(preload = false) // the listen below loads
        if (headsetWatch == null) headsetWatch = headset.watching()
        if (onlyHid) {
            fieldReturns.update { it + 1 }
            fieldIsBack()
        }
        if (onlyThePanel) return // what runs keeps going, paused stays paused
        if (!fieldThere.value) {
            // The session's own field, over its new connection: go on writing there (#306).
            text.inputReattached(info.initialSelStart, info.initialSelEnd)
            fieldReturns.update { it + 1 }
            fieldIsBack()
            return
        }
        if (!restarting && sameField) return // paused before the rotation: a tap goes on
        if (!restarting) {
            // The user switched to us to talk.
            startListening()
        } else {
            // The app reset the same field: whatever is running keeps going, or
            // stays paused, without what the app took (a messenger's Send). A
            // partial the old connection committed goes back under composing (F7).
            text.inputRestarted(info.initialSelStart, info.initialSelEnd)
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        writer.selectionChanged(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (!finishingInput && hideMayPass) {
            fieldThere.value = false // nothing is written unseen; [onWindowHidden] follows and sets the end
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            return // without super, which only finishes composing: the partial would stay behind as text
        }
        // Right after a rotation the same field may be on its way back (#306); hiding the panel is an end.
        // As the screen goes off Android finishes the input but may never hide the panel, and starts it again
        // when the screen is back on: hand the keyboard back now, or it would listen by itself then (#325).
        val screenOff = !isScreenOn
        val waits = !screenOff && finishingInput && listenJob?.isActive == true && turnedField?.isSettling == true
        if (waits) waitForField(inputFinished = true) else abort()
        writer.inputFinished(mayReturn = turnedField?.isSettling == true)
        if (!waits) closeHolds()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onFinishInputView(finishingInput)
        if (screenOff) panelGone()
    }

    /**
     * The system Back during a session finishes as Done (#271) rather than hiding the panel,
     * which drops what was said ([onWindowHidden]). Idle, Back is the system's. Android 12
     * and older send the gesture and the button here as KEYCODE_BACK; on 13+ the Back key
     * still comes here in an app without predictive back, and [takeBackDuringSessions]
     * takes the rest.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && VoiceIme.backFinishes(_state.value)) {
            event.startTracking()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.isTracking && !event.isCanceled && VoiceIme.backFinishes(_state.value)) {
            Log.i(TAG, "Back during a session: finishing as Done")
            onDone()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /**
     * Android 13+ (#271): while a session runs, the panel takes the system Back as its own
     * callback. Without it, the app's keyboard back animation closes the panel and the gesture
     * never reaches [onKeyDown] (seen on Android 16, in apps with and without predictive back;
     * in one with it, the Back key doesn't either). Idle, the callback is gone and Back is the
     * system's again. The callback lives in the app's window, so when a rotation made that anew
     * under the session (#306) it is registered again.
     */
    @RequiresApi(33)
    private fun takeBackDuringSessions() {
        val callback = OnBackInvokedCallback {
            Log.i(TAG, "Back during a session (callback): finishing as Done")
            onDone()
        }
        scope.launch {
            var registered = false
            val sessionRuns = _state.map { VoiceIme.backFinishes(it) }.distinctUntilChanged()
            combine(sessionRuns, fieldReturns) { on, _ -> on }.collect { on ->
                val dispatcher = window.window?.onBackInvokedDispatcher ?: return@collect
                if (registered) dispatcher.unregisterOnBackInvokedCallback(callback)
                if (on) dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
                registered = on
            }
        }
    }

    override fun onWindowHidden() {
        if (hideMayPass) {
            turnedField?.hideMayPass = false
            hiddenOn = currentInputConnection
            hideWait = scope.launch {
                val until = SystemClock.elapsedRealtime() + HIDE_PASSES_MS
                while (SystemClock.elapsedRealtime() < until && isScreenOn) delay(HIDE_CHECK_MS)
                endAsHidden()
            }
        } else {
            panelGone()
        }
        super.onWindowHidden()
    }

    /**
     * Right after a configuration change a hide may be Android's own (#324): Android 16 hides the
     * keyboard while the app rebuilds its screen and asks for it again 0.01-0.17 s later (measured).
     * Once per change, and not when the screen went off, or once another field has the panel, or once we
     * have handed the keyboard back or opened our own activity ([keepOnHide]).
     */
    private val hideMayPass get() = !keepOnHide && isScreenOn && turnedField?.let { it.isSettling && it.hideMayPass } == true

    /** End as any hide does ([onFinishInputView], then [onWindowHidden]), whether or not Android hides the panel. */
    private fun endAsHidden() {
        val sameField = if (hideWait != null) hiddenOn === currentInputConnection else fieldThere.value
        if (!sameField) writer.forgetPartial() // it went with its field
        abort()
        writer.inputFinished()
        panelGone()
    }

    /** Another app or another keyboard takes over: no use waiting for the panel ([hideMayPass]). */
    override fun onUnbindInput() {
        if (hideWait != null) endAsHidden()
        super.onUnbindInput()
    }

    private fun panelGone() {
        forgetHide()
        abort()
        turnedField = null
        writer.forgetWrote() // a field that never came back after a rotation
        closeHolds()
        // Hidden without Done or Cancel (Back while idle, Home, the app closed the
        // keyboard): hand the user's keyboard back too, or the next text
        // field would open this panel and the mic instead of their keyboard.
        if (!keepOnHide) switchBack()
    }

    private fun forgetHide() {
        hideWait?.cancel()
        hideWait = null
        hiddenOn = null
    }

    override fun onDestroy() {
        abort()
        closeHolds()
        scope.cancel()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        viewModelStore.clear()
        super.onDestroy()
    }

    private fun onCancel() {
        abort()
        switchBack()
    }

    private fun onMic() = run(VoiceIme.tapCommand(_state.value))

    /**
     * A finger touched the mic (#132). Idle, listening starts now rather than
     * when it lifts, so a hold's first words are heard; [onMicTapUp] then
     * leaves it running.
     */
    private fun onMicDown() {
        val command = VoiceIme.downCommand(_state.value)
        micDownStarted = command == MicCommand.START
        run(command)
    }

    /** The finger lifted before the hold threshold: a tap, unless its touch-down already started listening. */
    private fun onMicTapUp() {
        if (!micDownStarted) onMic()
    }

    /** The finger is still down at the hold threshold: push to talk (#132). */
    private fun onMicHold() {
        _state.update { VoiceIme.holding(it) }
    }

    /** The finger let go after the hold threshold, or the gesture was cancelled then: stop, as the mic tap. */
    private fun onMicRelease() {
        val (next, stopNow) = VoiceIme.released(_state.value)
        _state.value = next
        if (stopNow) stop(exitAfter = false)
    }

    private fun run(command: MicCommand) {
        when (command) {
            MicCommand.NOTHING -> Unit
            MicCommand.START -> startListening()
            MicCommand.STOP -> stop(exitAfter = false)
        }
    }

    /** The mic's long-press accessibility action (#43); the panel offers it only while [VoiceImeState.canLock]. */
    private fun onMicLock() {
        val state = _state.value
        when {
            !state.canLock -> onMic()
            state.phase.isActive -> _state.update { VoiceIme.locking(it) }
            else -> startListening(locked = true)
        }
    }

    private fun onDone() {
        if (listenJob?.isActive == true) stop(exitAfter = true) else switchBack()
    }

    /** [locked]: started by the mic's long-press action (#43). */
    private fun startListening(locked: Boolean = false) {
        if (listenJob?.isActive == true) return
        val requestedAt = SystemClock.elapsedRealtime()
        val session = ++sessionId
        val stop = SessionStop().also { sessionStop = it }
        text.started()
        // An aborted session may still be closing the mic (or finishing its model load): start after it.
        val previous = listenJob
        val modelLoaded = engines.isModelLoaded()
        _state.update { VoiceIme.started(it, modelLoaded, locked) }
        listenJob = scope.launch {
            // Dispatched, so listenJob is this session by the time it can end it.
            val screen = launch(Dispatchers.Main) {
                awaitScreenOff()
                endAsHidden()
            }
            previous?.join()
            // The engine reads the same setting for this session (SpeechEngineManager.listen).
            val end = speechSettings.current().endFor(ListenSurface.KEYBOARD)
            _state.update { VoiceIme.configured(it, end) }
            // Nobody speaking for a while, in an auto mode and unlocked: pause (graceful, the panel stays up).
            val idle = IdleTimeout(this) { if (VoiceIme.idlePauses(_state.value)) stop(exitAfter = false) }
            // Tap stop and End word drop a phantom before joining it to speech (#158). Read by the
            // time an utterance ends; until then nothing is dropped.
            val cleanup = AtomicReference<TextPipeline?>()
            val reading = launch { cleanup.set(pipeline.get()) }
            val isPhantom = { t: String, quiet: Quiet -> cleanup.get()?.isPhantom(t, quiet.nearSilent, quiet.silent) == true }
            try {
                // The engine's own mic, routed to a headset while the Bluetooth key says so (#246).
                val mic = { hop: Int, platformNs: Boolean -> headset.around { openMicCapture(hop, platformNs) } }
                engines.listen(
                    ListenRequest(ListenSurface.KEYBOARD, stop = stop, requestedAt = requestedAt, audioInput = mic, isPhantom = isPhantom),
                )
                    // Settings read, file probe and releasing the model all stay off the main thread.
                    .flowOn(Dispatchers.Default)
                    .collect { event ->
                        idle.onEvent(event)
                        val addedWords = onEvent(event)
                        // The first end in an auto mode, once its words are in: as if the user tapped
                        // the mic (Smart Turn, #260) or Done (Pause, End word).
                        if (VoiceIme.autoEnds(_state.value, event, addedWords)) {
                            _state.update { VoiceIme.autoEnded(it) }
                            sessionStop?.stop()
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The engine reports its own failures as Error events; this is anything else.
                Log.e(TAG, "Listening failed", e)
                onEvent(SttEvent.Error(SttErrorKind.RECOGNITION, e.message ?: "Listening failed"))
            } finally {
                idle.cancel()
                reading.cancel()
                screen.cancel()
                if (session == sessionId) {
                    writer.clearPartial()
                    writer.endSession()
                    val (next, switchBack) = VoiceIme.ended(_state.value)
                    _state.value = next
                    if (switchBack) switchBack()
                }
            }
        }
    }

    /**
     * Returns whether a Final added words to the editor ([ImeTextWriter.commitFinal]),
     * or ended an utterance whose start the app took (#161).
     */
    private suspend fun onEvent(sent: SttEvent): Boolean {
        val cleanup = pipeline.get()
        // The app may have closed the field already without the keyboard having heard (about 0.2 s, #306).
        val writes = sent is SttEvent.Partial || sent is SttEvent.Final
        if (writes && fieldThere.value && turnedField?.isSettling == true && !writer.fieldAnswers()) waitForField(inputFinished = false)
        fieldThere.first { it }
        val startedAt = SystemClock.elapsedRealtime()
        val (event, addedWords) = text.onEvent(sent, cleanup)
        if (event is SttEvent.Final) ListenTiming.delivered("keyboard", startedAt)
        _state.update { VoiceIme.reduce(it, event) }
        return addedWords
    }

    /** Finish gracefully: the Final still lands. [exitAfter]: then switch back (Done). */
    private fun stop(exitAfter: Boolean) {
        _state.update { VoiceIme.stopping(it, exitAfter) }
        sessionStop?.stop()
    }

    /** Drop the session at once, without a Final, and take its partial out of the editor. */
    private fun abort() {
        sessionId++
        listenJob?.cancel()
        writer.clearPartial()
        writer.endSession()
        fieldIsBack()
        _state.update { VoiceIme.cancelled(it) }
    }

    /**
     * After a rotation the running session's field is gone, maybe for a moment (#306): the session
     * listens on and its text waits, until the field is back ([onStartInputView]) or [SETTLE_MS]
     * after the change. Then the session is dropped if the input has finished ([inputFinished]);
     * if not, the field was there all along and only can't be read.
     */
    private fun waitForField(inputFinished: Boolean) {
        fieldThere.value = false
        fieldWait?.cancel()
        fieldWait = scope.launch {
            while (true) delay(turnedField?.msLeft?.takeIf { it > 0 } ?: break) // another rotation adds time
            if (inputFinished) {
                dropSession()
                closeHolds()
            } else {
                fieldIsBack()
            }
        }
    }

    /** The wait for the field is over: what the session said meanwhile goes on to it. */
    private fun fieldIsBack() {
        fieldWait?.cancel()
        fieldWait = null
        fieldThere.value = true
    }

    /** [abort] once the session's field is gone: its partial went with it, and the editor may be another field's by now. */
    private fun dropSession() {
        writer.forgetPartial()
        abort()
    }

    /** The panel went away (or is blocked): the model may be freed (after the aborted session ends), and no Bluetooth key. */
    private fun closeHolds() {
        engineHold?.close()
        engineHold = null
        headsetWatch?.close()
        headsetWatch = null
    }

    /**
     * The Bluetooth key (#246): flip what it shows, at once for a running
     * session, and remember it ([HeadsetMic.tap] decides on the route's own
     * thread, so quick taps don't read a stale key).
     */
    private fun onHeadset() {
        val settings = speechSettings
        headset.tap { on -> SAVES.launch { settings.setHeadsetMic(on) } }
    }

    private fun switchBack() {
        keepOnHide = true
        if (!text.handBack(::switchToPreviousInputMethod)) requestHideSelf(0)
    }

    /** An input method has no activity task of its own. */
    private fun startActivityInNewTask(intent: Intent) {
        keepOnHide = true
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun View.setViewTreeOwners() {
        setViewTreeLifecycleOwner(this@VoiceInputService)
        setViewTreeSavedStateRegistryOwner(this@VoiceInputService)
        setViewTreeViewModelStoreOwner(this@VoiceInputService)
    }

    /** A field at a configuration change: when it comes back soon after, that isn't the user asking to talk. */
    private class TurnedField(info: EditorInfo) {
        private val packageName = info.packageName
        private val fieldId = info.fieldId
        private val until = SystemClock.elapsedRealtime() + SETTLE_MS

        /** How long the field may still come back. */
        val msLeft get() = until - SystemClock.elapsedRealtime()
        val isSettling get() = msLeft > 0

        /** The panel hasn't hidden since the change, nor has another field taken it (#324). */
        var hideMayPass = true

        fun isBack(info: EditorInfo) = isSettling && info.packageName == packageName && info.fieldId == fieldId
    }

    /** What tells one field from another when input restarts: a WebView's or a Compose screen's fields share one id. */
    private data class FieldKind(val packageName: String?, val fieldId: Int, val inputType: Int, val hint: String?, val label: String?) {
        constructor(info: EditorInfo) :
            this(info.packageName, info.fieldId, info.inputType, info.hintText?.toString(), info.label?.toString())
    }

    private companion object {
        const val TAG = "VoiceInputService"

        /** Time for an app to rebuild its screen after a rotation, on a slow phone too. */
        const val SETTLE_MS = 3_000L

        /** Time for Android to show the panel again after its own hide. The mic may stay on for it. */
        const val HIDE_PASSES_MS = 500L
        const val HIDE_CHECK_MS = 50L

        /** The headset choice's writes (#246): the process's, so a service going away doesn't cancel one. */
        val SAVES = OrderedSaves()
    }
}
