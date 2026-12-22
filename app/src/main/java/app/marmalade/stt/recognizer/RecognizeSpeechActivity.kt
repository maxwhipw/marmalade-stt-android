package app.marmalade.stt.recognizer

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.marmalade.stt.MainActivity
import app.marmalade.stt.data.AppearanceSettings
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.TextProcSettings
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.readSent
import app.marmalade.stt.speech.EngineHold
import app.marmalade.stt.speech.ListenRequest
import app.marmalade.stt.speech.ListenSurface
import app.marmalade.stt.speech.LivePipeline
import app.marmalade.stt.speech.SessionStop
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.system.SettingsLink
import app.marmalade.stt.system.SystemSettings
import app.marmalade.stt.ui.components.KeepScreenOn
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * `ACTION_RECOGNIZE_SPEECH` (ARCHITECTURE.md D6): the "speak now" sheet that
 * mic buttons in other apps open. It listens for one request
 * ([OneShotSession]) and returns the text in `EXTRA_RESULTS`, or through
 * `EXTRA_RESULTS_PENDINGINTENT` when the caller passed one
 * ([recognizerResults]).
 *
 * The caller's extras shape the request as they do the RecognitionService's
 * ([RecognitionRequest], #90): its language picks the engine
 * ([routeLanguage]; a language no installed engine transcribes is a problem
 * shown on the sheet, without listening), and it may ask for a pause, a
 * minimum length, a number of results and formatting. Segmented sessions
 * and `EXTRA_AUDIO_SOURCE` are the service's only ([RecognitionRequest.forSheet]).
 * Like a service request from the mic, it listens at most
 * [RecognitionRequest.MAX_MIC_LENGTH_MS], locked or not (#257).
 *
 * Result codes: `RESULT_OK` with text; `RESULT_CANCELED` when the user closes
 * the sheet while it listens (✕, the scrim or Back); after a problem is
 * shown, the matching `RecognizerIntent.RESULT_*` error code.
 *
 * Back closes the sheet at once, mic included, with the same result as ✕
 * (#242): left to the default, the activity finished without [close] (onPause
 * and onStop skip it when finishing), so the session ended only when Android
 * destroyed the activity, and the result was always `RESULT_CANCELED`.
 *
 * The mic is never held in the background: leaving the sheet (home, another
 * app) aborts the session and closes it, and so does anything covering it
 * outside split screen (#139: an app's activity over the sheet, which pauses
 * it without stopping it; on Android 9 not in split screen).
 *
 * From its first listen until it closes, the sheet holds the engine
 * ([SpeechEngineManager.hold], #78), so Retry doesn't reload the model.
 */
@AndroidEntryPoint
class RecognizeSpeechActivity : ComponentActivity() {

    @Inject lateinit var engines: SpeechEngineManager
    @Inject lateinit var speechSettings: SpeechSettings
    @Inject lateinit var textProcSettings: TextProcSettings
    @Inject lateinit var appearanceSettings: AppearanceSettings
    @Inject lateinit var installer: ModelInstaller

    /** The caller's request, read in [onCreate]. */
    private lateinit var request: RecognitionRequest

    private val pipeline by lazy { LivePipeline(lifecycleScope, textProcSettings) }
    private var sheet by mutableStateOf(SheetState())
    private val level = mutableFloatStateOf(0f)
    private val sheetListen = SheetListen(update = { sheet = it(sheet) }, level = { level.floatValue = it })
    private var session: Job? = null
    private var sessionStop: SessionStop? = null
    private var oneShot: OneShotSession? = null

    /** Keeps the model loaded between this sheet's listens (Retry), until it closes. */
    private var engineHold: EngineHold? = null

    /** The permission dialog is up; the pause it causes is not the user leaving. */
    private var askingForMic = false

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        askingForMic = false
        if (granted) start() else sheet = SpeechSheet.micDenied()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sent = readSent { RecognitionRequest.from(intent).forSheet() }
        if (sent == null) {
            setResult(RecognizerIntent.RESULT_CLIENT_ERROR)
            finish()
            return
        }
        request = sent
        enableEdgeToEdge()
        onBackPressedDispatcher.addCallback(this) { close() }
        // A blank prompt is none: the sheet says "Speak now" (#242).
        val prompt = intent.getStringExtra(RecognizerIntent.EXTRA_PROMPT)?.takeIf { it.isNotBlank() }
        setContent {
            // Nothing until Settings → Appearance is read (milliseconds), so the sheet never opens in the wrong theme.
            val appearance = appearanceSettings.appearance.collectAsStateWithLifecycle(initialValue = null).value
                ?: return@setContent
            val darkTheme = appearance.mode.isDark(isSystemInDarkTheme())
            // The bars' icons follow the chosen mode, not the system's (as in MainActivity).
            LaunchedEffect(darkTheme) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            // A long request must not end because the screen timed out (#248).
            KeepScreenOn(sheet.listening)
            MarmaladeSttTheme(darkTheme = darkTheme, themePreset = appearance.preset) {
                RecognizeSpeechSheet(
                    state = sheet,
                    prompt = prompt,
                    level = { level.floatValue },
                    onCancel = ::close,
                    onDone = ::finishListening,
                    onLock = ::lock,
                    onRetry = ::begin,
                    onOpenApp = ::openApp,
                    onOpenSettings = ::openAppSettings,
                )
            }
        }
        begin()
    }

    override fun onPause() {
        super.onPause()
        // Covered (#139): another activity over the sheet pauses it without stopping it, even one
        // that only looks see-through, and the sheet would go on listening behind it. Abort, so
        // nothing heard is returned. Not for our own permission dialog, nor in split screen on
        // Android 9, where the other app having focus pauses the sheet while it stays in view
        // (from Android 10 every visible activity stays resumed, so a pause means covered there too).
        val splitScreenFocus = isInMultiWindowMode && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        if (!isChangingConfigurations && !askingForMic && !isFinishing && !splitScreenFocus) close()
    }

    override fun onStop() {
        super.onStop()
        // The user left (home, recents, another app): never keep the mic.
        if (!isChangingConfigurations && !askingForMic && !isFinishing) close()
    }

    override fun onDestroy() {
        // Finished, or recreated (the new sheet takes its own hold).
        closeEngineHold()
        super.onDestroy()
    }

    private fun begin() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            start()
        } else {
            askingForMic = true
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun start() {
        if (session?.isActive == true) return
        val requestedAt = SystemClock.elapsedRealtime()
        if (engineHold == null) engineHold = engines.hold(preload = false) // the listen below loads
        sheet = SpeechSheet.started(modelLoaded = engines.isModelLoaded())
        level.floatValue = 0f
        val stop = SessionStop().also { sessionStop = it }
        session = lifecycleScope.launch {
            val prefs = speechSettings.current()
            val route = withContext(Dispatchers.IO) { routeLanguage(prefs, request.language) { installer.installedModel(it) != null } }
            if (route is LanguageRoute.Unavailable) {
                sheet = SpeechSheet.languageUnavailable(route, request.language.orEmpty())
                return@launch
            }
            val engine = (route as? LanguageRoute.Engine)?.engine
            // A caller's language applies to this request only (engine, hint and cleanup).
            val cleanup = request.cleanup(prefs, engine)
            val listening = sheetListen.session(
                request,
                listen = { isPhantom ->
                    engines.listen(
                        ListenRequest(
                            ListenSurface.APPS,
                            stop = stop,
                            language = request.language,
                            requestedAt = requestedAt,
                            engine = engine,
                            pauseSeconds = request.enginePauseSeconds(),
                            shortCommand = request.shortCommand(),
                            isPhantom = isPhantom,
                        ),
                    ).flowOn(Dispatchers.Default)
                },
                stop = stop::stop,
                pipeline = { pipeline.get(cleanup.engine, cleanup.language, cleanup.personal, cleanup.otherLanguages) },
            )
            oneShot = listening
            // Pressed and held before this request existed: lock it too.
            val outcome = sheetListen.run(listening, locked = sheet.locked)
            if (outcome is OneShotOutcome.Text) deliver(outcome) else sheet = SpeechSheet.ended(outcome)
        }
    }

    /** Press-and-hold on the mic (#43): nothing ends the request on its own until a tap. */
    private fun lock() {
        if (!sheet.canLock) return
        sheet = SpeechSheet.locking(sheet)
        oneShot?.lock()
    }

    /** Done, or a tap on the mic (which also releases a lock): transcribe what was heard, then return it. */
    private fun finishListening() {
        if (session?.isActive != true) return
        sheet = SpeechSheet.stopping(sheet)
        sessionStop?.stop()
    }

    private fun deliver(outcome: OneShotOutcome.Text) {
        val results = request.hypotheses(outcome.text, outcome.raw)
        val pending = resultPendingIntent(intent)
        if (pending != null) {
            val extras = readSent { intent.getBundleExtra(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT_BUNDLE) }
            val fillIn = recognizerResults(results, extras)
            try {
                sendResults(this, pending, fillIn)
            } catch (e: PendingIntent.CanceledException) {
                Log.w(TAG, "The caller's result PendingIntent was cancelled", e)
            }
            setResult(RESULT_OK)
        } else {
            setResult(RESULT_OK, recognizerResults(results))
        }
        closeEngineHold()
        finish()
    }

    /** Close the sheet: abort any session and return the current result code. */
    private fun close() {
        if (isFinishing) return
        session?.cancel()
        closeEngineHold()
        setResult(sheet.resultCode)
        finish()
    }

    /** The model may be freed now (after the running session, if any). */
    private fun closeEngineHold() {
        engineHold?.close()
        engineHold = null
    }

    private fun openApp() {
        close()
        startActivity(MainActivity.openIntent(this))
    }

    private fun openAppSettings() {
        close()
        SystemSettings.open(this, SettingsLink.APP_DETAILS)
    }

    private companion object {
        const val TAG = "RecognizeSpeech"
    }
}

/** The caller's `EXTRA_RESULTS_PENDINGINTENT`, if [intent] has one that can be read. */
@Suppress("DEPRECATION")
internal fun resultPendingIntent(intent: Intent): PendingIntent? = readSent {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        intent.getParcelableExtra(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT, PendingIntent::class.java)
    } else {
        intent.getParcelableExtra(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT)
    }
}

/**
 * Sends [fillIn] through the caller's `EXTRA_RESULTS_PENDINGINTENT`, while the sheet is still on
 * screen. A home-screen widget's opens an activity of an app that has none on screen (#289): from
 * Android 14 on such a start is allowed only when the sender lends its own right to one, as the sheet,
 * being visible, may; without it the start is blocked, [PendingIntent.send] says nothing and the words
 * are lost.
 *
 * @throws PendingIntent.CanceledException the caller has cancelled it.
 */
internal fun sendResults(context: Context, pending: PendingIntent, fillIn: Intent) {
    val options = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
        } else {
            @Suppress("DEPRECATION") // its successors are Android 16's
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        }
        ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle()
    } else {
        null
    }
    pending.send(context, Activity.RESULT_OK, fillIn, null, null, null, options)
}

/**
 * The `ACTION_RECOGNIZE_SPEECH` result, or the fill-in for the caller's
 * `EXTRA_RESULTS_PENDINGINTENT` with its [extras]
 * (`EXTRA_RESULTS_PENDINGINTENT_BUNDLE`): [hypotheses] in `EXTRA_RESULTS`,
 * and an `EXTRA_CONFIDENCE_SCORES` of
 * [RecognitionRequest.CONFIDENCE_UNAVAILABLE] for each. [extras] that can't
 * be read here (the caller's own classes, on Android 12 and older) are left
 * out: the words still arrive (#300).
 */
internal fun recognizerResults(hypotheses: ArrayList<String>, extras: Bundle? = null): Intent =
    Intent()
        .apply { if (extras != null) readSent { putExtras(extras) } }
        .putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, hypotheses)
        .putExtra(
            RecognizerIntent.EXTRA_CONFIDENCE_SCORES,
            FloatArray(hypotheses.size) { RecognitionRequest.CONFIDENCE_UNAVAILABLE },
        )
