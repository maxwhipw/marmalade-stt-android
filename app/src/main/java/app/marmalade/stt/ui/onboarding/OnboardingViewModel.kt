package app.marmalade.stt.ui.onboarding

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.marmalade.stt.R
import app.marmalade.stt.data.AppearanceSettings
import app.marmalade.stt.data.OnboardingSettings
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.UserLanguageStore
import app.marmalade.stt.ime.VoiceInputService
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.ModelDownloads
import app.marmalade.stt.install.ModelFileTransfers
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SetupChoices
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.Transfer
import app.marmalade.stt.install.TransferOutcome
import app.marmalade.stt.recognizer.MarmaladeRecognitionService
import app.marmalade.stt.speech.SpeedCalibrator
import app.marmalade.stt.ui.screen.ModelFileActions
import app.marmalade.stt.ui.theme.ThemePreset
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How long the model step shows a finished download before moving on by itself. */
internal const val SETUP_AUTO_ADVANCE_MS = 1_500L

/**
 * State and actions for [OnboardingScreen]. The step logic is
 * [OnboardingState] (pure); this class feeds it what the system says (mic
 * permission, enabled keyboards, installed FUTO packages, Android's speech
 * recognition service, the recommended
 * engine's install state and whether any engine is installed), keeps the
 * current step across process death (the saved instance state, and
 * [OnboardingSettings.resumeStep] for a first run killed in the foreground
 * or swiped away), and writes the "onboarding done" flag the first time the
 * guide reaches its end.
 *
 * System state is re-read by [refreshSystemState] on every ON_RESUME: every
 * step that changes it (permission dialog, app settings, keyboard settings,
 * FUTO's dialog, the Voice input picker) happens in another activity.
 *
 * The model step's engines are [SetupEngines] (#244): "Languages you speak"
 * ([UserLanguageStore], the phone's languages and the user's changes on the
 * languages screen; what Auto stands for follows, [UserLanguageStore.syncAuto]),
 * [SpeedCalibrator.recommend] (the CPU probe the first time, about a second),
 * the lighter and other engines around it ([SpeechPrefs.setupChoices]), then
 * the picked engine's install state. The one whose download or import was
 * started here last is selected in [SpeechSettings] when it finishes; any
 * of them when the engine that would run isn't installed.
 */
@HiltViewModel
class OnboardingViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val installer: ModelInstaller,
    private val downloads: ModelDownloads,
    private val settings: OnboardingSettings,
    calibrator: SpeedCalibrator,
    private val speechSettings: SpeechSettings,
    private val appearance: AppearanceSettings,
    private val savedState: SavedStateHandle,
    private val fileTransfers: ModelFileTransfers,
    private val languages: UserLanguageStore,
) : ViewModel() {

    private val engineIds = SttEngineCatalog.engines.map { it.id }

    /**
     * Probes every engine's install state off the main thread (#142); the
     * guide reads them only after it.
     */
    private val installsRead: Job = viewModelScope.launch { installer.warmUp(engineIds) }

    /**
     * The model step's languages ([SetupLanguage.ticked], #244, Max's card R):
     * the list's ticked languages an engine is for, shown as text; null until
     * the phone has been read. The engines below are for them.
     */
    val setupLanguages: StateFlow<List<String>?> = languages.choices(emptyList())
        .map { rows -> rows?.let { SetupLanguage.ticked(it, EngineLanguages.userChoices()) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val engines: SetupEngines = SetupEngines(
        scope = viewModelScope,
        load = {
            installsRead.join()
            // What Auto stands for, after any change still being saved: the engines are for those languages.
            languages.syncAuto()
            val recommendation = calibrator.recommend()
            val prefs = speechSettings.current()
            prefs.setupChoices(recommendation, prefs.deviceTotalMemBytes ?: 0L, calibrator.recommendationTag(prefs))
        },
        installState = installer::state,
        select = { id ->
            try {
                speechSettings.setSelectedEngine(id)
            } catch (e: IOException) {
                // Not fatal: the Engines tab can still pick it.
                Log.w(TAG, "Couldn't select $id", e)
            }
        },
        activeInstalled = { installer.state(speechSettings.current().activeEngine.id).value == InstallState.Installed },
        initialPick = savedState.get<String>(KEY_PICKED),
        onPick = { savedState[KEY_PICKED] = it },
        onLoadFailed = { e ->
            Log.w(TAG, "Couldn't save the language", e)
            show(R.string.setup_language_failed)
        },
        initialStarted = savedState.get<String>(KEY_STARTED),
        onStarted = { savedState[KEY_STARTED] = it },
        // The engine the user started here finished installing: the guide moves on after a moment
        // showing it ready (the card's "ready" is announced meanwhile; the next page's pane title
        // after it). Not after a failure or a cancel (abandoned), nor once the user has moved on.
        onStartedInstalled = { id ->
            viewModelScope.launch {
                delay(SETUP_AUTO_ADVANCE_MS)
                if (_state.value.step == OnboardingStep.MODEL && engines.chosen.value == id) next()
            }
        },
    )

    /** The engines the model step offers; null while the phone is checked or a new language loads. */
    val choices: StateFlow<SetupChoices?> = engines.choices

    /** The engine the model step's Download is for. */
    val chosen: StateFlow<String?> = engines.chosen

    /** The picked engine's live install state. */
    val modelState: StateFlow<InstallState> = engines.state

    /**
     * True while an engine this step offered downloads: Change holds, so the
     * download never drops off the screen (#244 review).
     */
    val languagesHeld: StateFlow<Boolean> = engines.downloading

    /** The step's first load failed (it couldn't save): the step offers Try again ([retryEngines]). */
    val enginesFailed: StateFlow<Boolean> = engines.loadFailed

    fun retryEngines() = engines.reload()

    /** Every language on the list, in order, an engine is for or not: the step's line when none is. */
    val allLanguageCodes: StateFlow<List<String>?> = languages.inOrder
        .map { list -> list?.map { it.code } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** [engineId]'s live install state, for each card. */
    fun installState(engineId: String): StateFlow<InstallState> = installer.state(engineId)

    /** The user picked another card. */
    fun choose(engineId: String) = engines.choose(engineId)

    /**
     * The speech settings, for each engine's speed on this phone (the cards'
     * Speed tiles) and the language picked; null until read.
     */
    val speechPrefs: StateFlow<SpeechPrefs?> = speechSettings.prefs
        .catch { e ->
            Log.w(TAG, "Couldn't read the speech settings", e)
            emit(SpeechPrefs())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Whether the High contrast colours are on (the welcome step's switch, #68); null until read. */
    val highContrast: StateFlow<Boolean?> = appearance.appearance
        .map { it.preset == ThemePreset.HIGH_CONTRAST }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Serialises the switch's saves, so they land in tap order. */
    private val highContrastLock = Mutex()

    /**
     * Turns the High contrast preset on, or off again: back to the preset in
     * use before ([AppearanceSettings.setHighContrast]). Settings → Appearance
     * changes it too.
     */
    fun setHighContrast(on: Boolean) {
        viewModelScope.launch {
            highContrastLock.withLock {
                try {
                    appearance.setHighContrast(on)
                } catch (e: IOException) {
                    Log.w(TAG, "Couldn't save the colours", e)
                }
            }
        }
    }

    private val _futoPackage = MutableStateFlow(findFutoPackage())

    /** The FUTO Keyboard package to talk to, or null when none is installed. */
    val futoPackage: StateFlow<String?> = _futoPackage.asStateFlow()

    /**
     * Whether the saved instance state had a step, and which. Read before
     * anything calls [update], which writes it.
     */
    private val restoredFromInstanceState = savedState.contains(KEY_STEP)
    private val restoredStep = OnboardingState.stepNamed(savedState.get<String>(KEY_STEP))

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<OnboardingState> = _state.asStateFlow()

    private val _ready = MutableStateFlow(false)

    /** False until the saved step is restored; the screen draws only its background until then. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _message = MutableStateFlow<Int?>(null)

    /** A one-off snackbar message (a string resource), cleared by [messageShown]. */
    val message: StateFlow<Int?> = _message.asStateFlow()

    private var doneWritten = false
    private var doneJob: Job? = null

    init {
        viewModelScope.launch {
            installsRead.join()
            // A saved step past the model step needs an engine (resumedAt), so restore after the probes.
            val anyInstalled = engineIds.any { installer.state(it).value == InstallState.Installed }
            val step = if (restoredFromInstanceState) {
                // Restored straight onto the last step (process death after reaching it).
                restoredStep
            } else {
                // The Preferences are already in memory (MainActivity read
                // them to pick the start destination), so this is quick.
                OnboardingState.stepNamed(settings.resumeStep.first())
            }
            update { s -> s.copy(anyEngineInstalled = anyInstalled).let { if (step != null) it.resumedAt(step) else it } }
            _ready.value = true
            launch { engines.state.collect { s -> update { it.copy(model = modelStatusOf(s)) } } }
            combine(engineIds.map { installer.state(it) }) { states ->
                states.any { it == InstallState.Installed }
            }.collect { any -> update { it.copy(anyEngineInstalled = any) } }
        }
        // Back from the languages screen with another list: the engines for the ticked languages.
        viewModelScope.launch {
            setupLanguages.filterNotNull()
                .distinctUntilChanged()
                .drop(1)
                .collect { engines.reload() }
        }
        // Cheap disk probes, so a model deleted behind the app's back reads right.
        viewModelScope.launch { for (engine in SttEngineCatalog.engines) installer.verify(engine.id) }
    }

    // --- Navigation ------------------------------------------------------------

    fun next() = update { it.next() }

    /** @return false on the first step: the caller leaves the guide. */
    fun back(): Boolean {
        val previous = _state.value.back() ?: return false
        update { previous }
        return true
    }

    /** "Try it": make sure the done flag is on disk before the guide goes away. */
    suspend fun finish() {
        doneJob?.join()
        writeDone()
    }

    // --- System state ----------------------------------------------------------

    /** Re-read the mic permission, enabled keyboards, installed FUTO packages and the speech service. */
    fun refreshSystemState() {
        viewModelScope.launch { languages.refresh() }
        val futo = findFutoPackage()
        _futoPackage.value = futo
        update { it.withSystemState().withFutoInstalled(futo != null) }
    }

    /** A FUTO switch round trip came back with [resultCode]. */
    fun onFutoResult(mode: FutoMode, resultCode: Int) {
        val status = FutoVoiceInput.resultFromCode(mode, resultCode)
        update { it.copy(futo = status) }
    }

    /** FUTO's switch activity couldn't be started: this version can't be asked. */
    fun onFutoUnavailable() = update { it.copy(futo = FutoStatus.UNKNOWN) }

    // --- Model -----------------------------------------------------------------

    /** Start, resume or retry [engineId]'s download. It outlives this screen (ModelDownloads). */
    fun download(engineId: String) {
        engines.started(engineId)
        downloads.start(engineId)
    }

    fun cancelDownload(engineId: String) {
        downloads.cancel(engineId)
        engines.abandoned(engineId)
    }

    /**
     * An import of [engineId] was asked for from a card: it counts as started
     * here once its transfer runs ([ModelFileTransfers] marks it busy before
     * returning; a refused one isn't), and gives way when it ends without
     * installing the engine (failed, cancelled, or only part of the files).
     */
    private fun importStarted(engineId: String) {
        if (fileTransfers.busy.value[engineId] != Transfer.IMPORT) return
        engines.started(engineId)
        viewModelScope.launch {
            fileTransfers.busy.first { it[engineId] != Transfer.IMPORT }
            // An import that brought nothing gives back the download it stopped: that one is still on its way.
            val onItsWay = installer.state(engineId).value == InstallState.Installed || engineId in downloads.running.value
            if (!onItsWay) engines.abandoned(engineId)
        }
    }

    fun removeDownload(engineId: String) {
        viewModelScope.launch {
            installer.discardDownload(engineId).onFailure { e ->
                Log.w(TAG, "Couldn't remove the download of $engineId", e)
                show(R.string.engine_remove_download_failed)
            }
        }
    }

    /** The import running for each engine id (#211). */
    val transfers: StateFlow<Map<String, Transfer>> = fileTransfers.busy

    /** Each engine's last import (or export elsewhere) outcome, until [transferOutcomeShown]. */
    val transferOutcomes: StateFlow<Map<String, TransferOutcome>> = fileTransfers.outcomes

    fun transferOutcomeShown(engineId: String) = fileTransfers.outcomeShown(engineId)

    /** The picked card's Import buttons for [engineId] (#211); [busy] is its running transfer. */
    fun fileActions(engineId: String, busy: Transfer?) = ModelFileActions(
        busy = busy,
        onImportFiles = { uris ->
            fileTransfers.importDocuments(engineId, uris.map { u -> u.toString() })
            importStarted(engineId)
        },
        onImportFolder = { tree ->
            fileTransfers.importFolder(engineId, tree.toString())
            importStarted(engineId)
        },
        onExport = { tree -> fileTransfers.export(engineId, tree.toString()) },
        onCancel = { fileTransfers.cancel(engineId) },
    )

    fun show(@StringRes message: Int) {
        _message.value = message
    }

    fun messageShown() {
        _message.value = null
    }

    // --- Internals -------------------------------------------------------------

    private fun update(transform: (OnboardingState) -> OnboardingState) {
        val old = _state.value
        val new = transform(old)
        _state.value = new
        savedState[KEY_STEP] = new.step.name
        if (new.step != old.step) saveStep(new.step)
        if (new.step == OnboardingStep.DONE) markDone()
    }

    private fun saveStep(step: OnboardingStep) {
        viewModelScope.launch {
            try {
                settings.setStep(step.name)
            } catch (e: IOException) {
                // Not fatal: an interrupted first run just starts over.
                Log.w(TAG, "Couldn't save the setup step", e)
            }
        }
    }

    /** The first step, with no engine known yet: init restores the step once the install states are read (#142). */
    private fun initialState(): OnboardingState = OnboardingState(
        futoInstalled = _futoPackage.value != null,
        speechServiceSupported = context.packageManager.hasSystemFeature(SpeechService.FEATURE_VOICE_RECOGNIZERS),
    ).withSystemState()

    /** Reaching the last step counts as finishing, even if the user never taps "Try it". */
    private fun markDone() {
        if (doneWritten || doneJob?.isActive == true) return
        doneJob = viewModelScope.launch { writeDone() }
    }

    private suspend fun writeDone() {
        if (doneWritten) return
        try {
            settings.setDone()
            doneWritten = true
        } catch (e: IOException) {
            // Not fatal: the guide just shows again on the next launch.
            Log.w(TAG, "Couldn't save that setup is done", e)
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** The mic permission, the keyboards and the speech service setting, as Android has them now. */
    private fun OnboardingState.withSystemState(): OnboardingState {
        val enabled = enabledKeyboards()
        val ourId = ComponentName(context.packageName, VOICE_IME_CLASS).flattenToString()
        val defaultId = defaultImeId()
        return copy(
            micGranted = hasMicPermission(),
            keyboardEnabled = enabled.any { it.id == ourId },
            otherVoiceKeyboards = Keyboards.otherVoiceKeyboards(enabled, ourId, defaultId),
            keyboards = Keyboards.toGuide(enabled, defaultId),
            futoSettings = _futoPackage.value?.let { futo ->
                context.getSystemService(InputMethodManager::class.java)?.inputMethodList?.firstOrNull { it.packageName == futo }?.settingsComponent()
            },
            speechServiceSelected = isOurSpeechService(),
        )
    }

    /**
     * Android's enabled keyboards. Other apps' keyboards are visible thanks
     * to the manifest's `<queries>` entry for input methods; without it
     * Android leaves them out of this list.
     */
    private fun enabledKeyboards(): List<EnabledKeyboard> {
        val imm = context.getSystemService(InputMethodManager::class.java) ?: return emptyList()
        return imm.enabledInputMethodList.map { imi ->
            EnabledKeyboard(
                id = imi.component.flattenToString(),
                label = imi.loadLabel(context.packageManager).toString(),
                subtypeModes = (0 until imi.subtypeCount).map { imi.getSubtypeAt(it).mode },
                settingsActivity = imi.settingsComponent(),
            )
        }
    }

    /** The keyboard's own settings screen, the one Android's keyboard list opens. */
    private fun InputMethodInfo.settingsComponent(): String? =
        settingsActivity?.let { ComponentName(packageName, it).flattenToString() }

    private fun defaultImeId(): String? =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.let(ComponentName::unflattenFromString)
            ?.flattenToString()

    /** Whether Android's speech recognition service setting names ours. */
    private fun isOurSpeechService(): Boolean {
        val value = try {
            Settings.Secure.getString(context.contentResolver, VOICE_RECOGNITION_SERVICE)
        } catch (e: SecurityException) {
            Log.w(TAG, "Can't read $VOICE_RECOGNITION_SERVICE", e)
            null
        }
        return SpeechService.isOurs(value, context.packageName, RECOGNITION_SERVICE_CLASS)
    }

    private fun findFutoPackage(): String? {
        val installed = FutoVoiceInput.PACKAGES.filter(::isInstalled).toSet()
        if (installed.isEmpty()) return null
        val defaultIme = defaultImeId()?.substringBefore('/')
        return FutoVoiceInput.pickPackage(installed, defaultIme)
    }

    /** Visible thanks to the manifest's `<queries>` entries for FUTO's packages. */
    private fun isInstalled(packageName: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
        }
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private companion object {
        const val TAG = "OnboardingViewModel"
        const val KEY_STEP = "onboarding_step"

        /** The engine card the user picked, across the activity being recreated. */
        private const val KEY_PICKED = "setup_picked_engine"

        /** The engine whose download or import the guide started last: selected when it finishes. */
        private const val KEY_STARTED = "setup_started_engine"

        /** The voice keyboard service (ARCHITECTURE.md D6). */
        val VOICE_IME_CLASS: String = VoiceInputService::class.java.name

        /** Our RecognitionService (D6), as the speech recognition service setting names it. */
        val RECOGNITION_SERVICE_CLASS: String = MarmaladeRecognitionService::class.java.name

        /** Settings.Secure.VOICE_RECOGNITION_SERVICE, which is hidden from the SDK but readable. */
        const val VOICE_RECOGNITION_SERVICE = "voice_recognition_service"
    }
}
