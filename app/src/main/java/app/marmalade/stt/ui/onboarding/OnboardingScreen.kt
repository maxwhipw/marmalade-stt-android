package app.marmalade.stt.ui.onboarding

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.marmalade.stt.BuildConfig
import app.marmalade.stt.R
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SetupChoices
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.recognizer.MarmaladeRecognitionService
import app.marmalade.stt.system.DeviceMaker
import app.marmalade.stt.system.SettingsLink
import app.marmalade.stt.system.SettingsLinks
import app.marmalade.stt.system.SystemSettings
import app.marmalade.stt.system.VoiceInputPath
import app.marmalade.stt.ui.components.JarMascot
import app.marmalade.stt.ui.rememberUiLocale
import app.marmalade.stt.ui.components.JarMascotState
import app.marmalade.stt.ui.components.MarmaladeOutlinedButton
import app.marmalade.stt.ui.components.MarmaladeTextButton
import app.marmalade.stt.ui.components.rememberAnnouncer
import app.marmalade.stt.ui.contentDirection
import app.marmalade.stt.ui.screen.EngineAction
import app.marmalade.stt.ui.screen.ImportFilesButton
import app.marmalade.stt.ui.screen.LanguagesLine
import app.marmalade.stt.ui.screen.ModelFileActions
import app.marmalade.stt.ui.screen.OtherEnginesButton
import app.marmalade.stt.ui.screen.TransferOutcomeDialog
import app.marmalade.stt.ui.screen.downloadOutcomes
import app.marmalade.stt.ui.screen.languageNameInText
import app.marmalade.stt.ui.screen.slowOnlyLabel
import app.marmalade.stt.ui.theme.accent
import app.marmalade.ui.components.MarmaladeCard
import app.marmalade.ui.components.WorkingDots
import app.marmalade.ui.theme.MarmaladeMotion
import app.marmalade.ui.theme.riseIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// -----------------------------------------------------------------------------
// Data flow
// -----------------------------------------------------------------------------
//   AppRoot: Routes.Onboarding (first launch, or Settings → "Setup guide")
//     → OnboardingScreen(onFinished, onClose)
//     │
//     ├── state ◄── OnboardingViewModel.state (OnboardingState, pure step logic
//     │               in OnboardingFlow.kt)
//     │     step, steps (speech service step only where Android has the
//     │     setting), per-step status, advance label / accent
//     │     ON_RESUME → vm.refreshSystemState(): mic permission, enabled
//     │                 keyboards, installed FUTO packages, speech service
//     │
//     ├── Welcome     → what the app is + the PRIVACY.md promise
//     ├── Microphone  → permission launcher → vm.refreshSystemState()
//     │                 denied → rationale; blocked → app settings page
//     ├── Model       → "Languages you speak" (#244): LanguagesLine, the ticked
//     │                   languages as text ◄── vm.setupLanguages ◄── UserLanguageStore
//     │                   (the phone's languages + the user's changes, card R);
//     │                   Change → onChangeLanguages → Routes.Languages, the one
//     │                   place they change; back with another list → engines
//     │                   again for the ticked ones
//     │                 → vm.choices ◄── SetupEngines ◄── SpeedCalibrator.recommend()
//     │                   (CPU probe the first time: "Checking your phone…"
//     │                   meanwhile) + SpeechPrefs.setupChoices (SetupEngineChoices)
//     │                 → SetupEngineCard per engine: the recommended one (why:
//     │                   recommendationText), the lighter one, the others
//     │                   behind "Other engines (N)"; Speed / Quality / Languages
//     │                   tiles (Speed ◄── vm.speechPrefs.speedTier); tap = pick
//     │                   (vm.choose), the picked card has the accent Download
//     │                 EngineStatus ◄── vm.installState(engine) ◄── ModelInstaller.state
//     │                 Download → vm.download(engine), no confirm
//     │                 → ModelDownloads (app-wide scope: keeps going after
//     │                   the guide closes); Installed while the guide is
//     │                   open → SpeechSettings.setSelectedEngine
//     │                 Import files (ImportFilesButton) under the engines, for the
//     │                   picked one until installed (#211) →
//     │                   ModelFileTransfers; TransferOutcomeDialog says how it went
//     │                 Required (#74): Next only once an engine is installed.
//     ├── Keyboard    → SystemSettings KEYBOARDS (the keyboard list); enabled state
//     │                 re-read on resume (InputMethodManager)
//     ├── Mic key     → other voice keyboards on → turn them off (keyboard settings)
//     │                 one card per enabled keyboard (Keyboards.toGuide): its
//     │                 KeyboardKind's advice; a "Try it here" text field
//     │                 FUTO's card (when installed):
//     │                 on entering: VoiceInputSwitch mode=check ─┐
//     │                 "Use in FUTO": mode=popup → then check  ──┤ result code
//     │                 → vm.onFutoResult → FutoVoiceInput.resultFromCode
//     │                 ActivityNotFoundException → UNKNOWN → manual steps only
//     ├── Speech      → SystemSettings VOICE_INPUT: the page nearest the Voice
//     │   service       input picker (SettingsLinks); directions per landed page;
//     │                 selected state re-read on resume
//     └── Done        → "Try it" → vm.finish() (done flag on disk) → onFinished
//                       → AppRoot → Dictate, guide dropped from the back stack
//
//   Next / Skip → vm.next(); Back (button or system back) → vm.back(); on the
//   first step system back is left to the NavHost: it leaves the app on first
//   run and returns to Settings when opened from there. The model step has no
//   Skip: its Next is greyed out until an engine is installed (#74). Reaching
//   Done writes OnboardingSettings.done.
// -----------------------------------------------------------------------------

private const val TAG = "OnboardingScreen"

/** How long the jar listens after the mic is allowed before it settles. */
private const val MIC_PERK_MS = 4_000L

/**
 * The setup guide: microphone, speech model, voice keyboard, the keyboards'
 * mic keys, Android's speech recognition service. Every step but the speech
 * model can be skipped (#74).
 *
 * @param onFinished "Try it" on the last step: open Dictate.
 * @param onClose shown as a close button when there is somewhere to go back
 *   to (opened from Settings); null on first launch.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    onFinished: () -> Unit,
    onClose: (() -> Unit)?,
    onChangeLanguages: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val ready by viewModel.ready.collectAsStateWithLifecycle()
    if (!ready) {
        // A few milliseconds while the saved step is read: the background
        // only, so an interrupted first run never flashes Welcome first.
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }
    val modelState by viewModel.modelState.collectAsStateWithLifecycle()
    val choices by viewModel.choices.collectAsStateWithLifecycle()
    val chosen by viewModel.chosen.collectAsStateWithLifecycle()
    val setupLanguages by viewModel.setupLanguages.collectAsStateWithLifecycle()
    val allLanguageCodes by viewModel.allLanguageCodes.collectAsStateWithLifecycle()
    val languagesHeld by viewModel.languagesHeld.collectAsStateWithLifecycle()
    val enginesFailed by viewModel.enginesFailed.collectAsStateWithLifecycle()
    val speechPrefs by viewModel.speechPrefs.collectAsStateWithLifecycle()
    val futoPackage by viewModel.futoPackage.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val transfers by viewModel.transfers.collectAsStateWithLifecycle()
    val transferOutcomes by viewModel.transferOutcomes.collectAsStateWithLifecycle()
    val highContrast by viewModel.highContrast.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshSystemState() }
    ResizeForKeyboard()

    val messageText = message?.let { stringResource(it) }
    LaunchedEffect(messageText) {
        if (messageText != null) {
            snackbarHostState.showSnackbar(messageText)
            viewModel.messageShown()
        }
    }

    // On the first step, back is the NavHost's: out of the app on first
    // launch, back to Settings otherwise.
    BackHandler(enabled = !state.isFirst) { viewModel.back() }

    // --- Microphone -----------------------------------------------------------
    var micDenied by rememberSaveable { mutableStateOf(false) }
    // Denied with "don't ask again" (or twice): the system won't show the
    // dialog any more, so the step sends the user to the app's settings page.
    var micBlocked by rememberSaveable { mutableStateOf(false) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.refreshSystemState()
        micDenied = !granted
        micBlocked = !granted && context.findActivity()?.let {
            !ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.RECORD_AUDIO)
        } ?: false
    }

    // --- FUTO Keyboard --------------------------------------------------------
    val futoCheck = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.onFutoResult(FutoMode.CHECK, result.resultCode)
    }
    val futoPopup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.onFutoResult(FutoMode.POPUP, result.resultCode)
        // Confirm with FUTO what it ended up using.
        futoPackage?.let { launchFuto(context, futoCheck, it, FutoMode.CHECK, viewModel::onFutoUnavailable) }
    }
    // Ask FUTO each time its step opens: the user may have changed it meanwhile.
    val onFutoStep = state.step == OnboardingStep.MIC_KEY
    LaunchedEffect(onFutoStep, futoPackage) {
        val pkg = futoPackage
        if (onFutoStep && pkg != null) launchFuto(context, futoCheck, pkg, FutoMode.CHECK, viewModel::onFutoUnavailable)
    }

    // "Try it" writes the done flag first; a second tap meanwhile must not navigate twice.
    var finishing by remember { mutableStateOf(false) }

    val stepOf = stringResource(R.string.onboarding_step_of, state.index + 1, state.steps.size)
    val largeFont = LocalDensity.current.fontScale >= LARGE_FONT_SCALE

    Scaffold(
        // Nested-Scaffold inset handoff — see DetailTopBar.
        contentWindowInsets = WindowInsets(0),
        topBar = {
            CenterAlignedTopAppBar(
                // One line: the bar is a fixed 64 dp, so a wrapped title is
                // clipped. At large font sizes the centred title ("Step …")
                // gets little room beside Close, so it moves out of the bar,
                // above the progress bar (#68).
                title = {
                    if (!largeFont) {
                        Text(
                            text = stepOf,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                },
                navigationIcon = {
                    if (onClose != null) {
                        IconButton(onClick = onClose) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.onboarding_close),
                            )
                        }
                    }
                },
                windowInsets = WindowInsets(0),
            )
        },
        bottomBar = {
            StepNavBar(
                state = state,
                onBack = { viewModel.back() },
                onAdvance = {
                    if (state.step == OnboardingStep.DONE) {
                        if (!finishing) {
                            finishing = true
                            scope.launch {
                                viewModel.finish()
                                onFinished()
                            }
                        }
                    } else {
                        viewModel.next()
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        // Edge-to-edge: the window doesn't resize for the keyboard
        // (ResizeForKeyboard only stops Android panning it), so the page
        // shrinks itself and its scroll keeps the focused "Try it here" box
        // above it (#68). AppRoot's Scaffold pads the system bars without
        // consuming them, and this bottom bar sits under the keyboard too:
        // both are subtracted from the keyboard's height.
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(WindowInsets.systemBars)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
        ) {
            if (largeFont) {
                Text(
                    text = stepOf,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .padding(start = 24.dp, end = 24.dp, bottom = 8.dp)
                        .semantics { heading() },
                )
            }
            // The title says "Step 2 of 6" in words; the bar just shows it,
            // gliding to each new step (#84).
            val progress by animateFloatAsState(
                targetValue = (state.index + 1f) / state.steps.size,
                animationSpec = MarmaladeMotion.slow(),
                label = "stepProgress",
            )
            LinearProgressIndicator(
                progress = { progress },
                // Toast in Marmalade's dark mode, as before the library (Max, #87).
                color = MaterialTheme.accent.progress,
                // The hairline ink: the default track (secondaryContainer) is
                // the page's own cream in light mode.
                trackColor = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .clearAndSetSemantics {},
            )
            // Outside the page's scroll, so scrolled text is cut off here and
            // not flush under the bar (#123). Taken from StepPage's top padding.
            Spacer(Modifier.height(STEP_PAGE_GAP))
            // Each step rises in (8 dp up and a fade) while the last one fades
            // out, the same either way (#84, TTS's #83).
            val stepEnter = riseIn()
            AnimatedContent(
                targetState = state.step,
                transitionSpec = { (stepEnter togetherWith MarmaladeMotion.fadeExit).using(null) },
                label = "onboarding_step",
                modifier = Modifier.weight(1f),
            ) { step ->
                // This page's own position: while pages swap, the leaving one keeps its number.
                val stepOf = stringResource(R.string.onboarding_step_of, state.steps.indexOf(step) + 1, state.steps.size)
                // The leaving page lies over or under the new one while it
                // fades; a quick tap meant for the new page must not land on
                // the old one's Download or Allow (#84).
                val leaving = transition.targetState == EnterExitState.PostExit
                CompositionLocalProvider(LocalStepOf provides stepOf) {
                    Box(if (leaving) Modifier.fillMaxSize().blockTouches() else Modifier.fillMaxSize()) {
                        when (step) {
                            OnboardingStep.WELCOME -> WelcomeStep(highContrast == true, viewModel::setHighContrast)
                            OnboardingStep.MICROPHONE -> MicrophoneStep(
                                granted = state.micGranted,
                                denied = micDenied,
                                blocked = micBlocked,
                                onAllow = {
                                    if (micBlocked) {
                                        if (SystemSettings.open(context, SettingsLink.APP_DETAILS) == null) viewModel.show(R.string.onboarding_settings_failed)
                                    } else {
                                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                            )
                            OnboardingStep.MODEL -> ModelStep(
                                choices = choices,
                                chosen = chosen,
                                chosenState = modelState,
                                languages = setupLanguages,
                                allLanguages = allLanguageCodes,
                                languagesHeld = languagesHeld,
                                loadFailed = enginesFailed,
                                onRetry = viewModel::retryEngines,
                                onChangeLanguages = onChangeLanguages,
                                importFiles = chosen?.takeIf { BuildConfig.MODEL_IMPORT_EXPORT }
                                    ?.let { viewModel.fileActions(it, transfers[it]) },
                            ) { engine, kind, why ->
                                val engineState by viewModel.installState(engine.id).collectAsStateWithLifecycle()
                                val picked = engine.id == chosen
                                SetupEngineCard(
                                    engine = engine,
                                    kind = kind,
                                    why = why,
                                    alsoWrites = choices?.let { c ->
                                        SetupLanguage.alsoWrites(engine, setupLanguages.orEmpty(), c.languages)
                                    }.orEmpty(),
                                    slowOnlyFor = choices?.slowOnlyFor.orEmpty(),
                                    // #227: the meters rate every ticked language (Max, 7:47 PM), else the engines' own.
                                    languages = setupLanguages.orEmpty().map(EngineLanguages::normalize).distinct()
                                        .ifEmpty { choices?.languages ?: listOf("en") },
                                    selected = picked,
                                    installState = engineState,
                                    speedTier = speechPrefs?.speedTier(engine),
                                    onSelect = { viewModel.choose(engine.id) },
                                    importBelow = picked && BuildConfig.MODEL_IMPORT_EXPORT,
                                    onAction = { action ->
                                        when (action) {
                                            // No confirm: the button says the size (Max, 2026-12-20).
                                            EngineAction.DOWNLOAD,
                                            EngineAction.RESUME,
                                            EngineAction.RETRY,
                                            EngineAction.DOWNLOAD_AGAIN,
                                            -> viewModel.download(engine.id)
                                            EngineAction.CANCEL -> viewModel.cancelDownload(engine.id)
                                            EngineAction.REMOVE_DOWNLOAD -> viewModel.removeDownload(engine.id)
                                            // Engines-tab actions; engineActions(onDetail = false) without an update never offers them.
                                            EngineAction.CHECK_FILES, EngineAction.REMOVE, EngineAction.UPDATE -> Unit
                                        }
                                    },
                                )
                            }
                            OnboardingStep.KEYBOARD -> KeyboardStep(
                                enabled = state.keyboardEnabled,
                                onOpenSettings = {
                                    if (SystemSettings.open(context, SettingsLink.KEYBOARDS) == null) viewModel.show(R.string.onboarding_settings_failed)
                                },
                            )
                            OnboardingStep.MIC_KEY -> MicKeyStep(
                                state = state,
                                onOpenKeyboardSettings = {
                                    if (SystemSettings.open(context, SettingsLink.KEYBOARDS) == null) viewModel.show(R.string.onboarding_settings_failed)
                                },
                                onOpenKeyboardsOwnSettings = { component ->
                                    if (!openKeyboardsOwnSettings(context, component)) viewModel.show(R.string.onboarding_kb_settings_failed)
                                },
                                onUseMarmaladeInFuto = {
                                    futoPackage?.let {
                                        launchFuto(context, futoPopup, it, FutoMode.POPUP, viewModel::onFutoUnavailable)
                                    }
                                },
                                onCheckFutoAgain = {
                                    futoPackage?.let {
                                        launchFuto(context, futoCheck, it, FutoMode.CHECK, viewModel::onFutoUnavailable)
                                    }
                                },
                            )
                            OnboardingStep.SPEECH_SERVICE -> SpeechServiceStep(
                                selected = state.speechServiceSelected,
                                onOpenSettings = { link ->
                                    if (SystemSettings.open(context, link) == null) viewModel.show(R.string.onboarding_settings_failed)
                                },
                                onCopyCommand = { command ->
                                    clipboard.setText(AnnotatedString(command))
                                    // Android 13+ confirms every copy itself.
                                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) viewModel.show(R.string.dictate_copied)
                                },
                            )
                            OnboardingStep.DONE -> DoneStep(state = state)
                        }
                    }
                }
            }
        }
    }

    // One at a time; another engine's waits for this one's Close.
    transferOutcomes.values.firstOrNull()?.let { TransferOutcomeDialog(it, onDismiss = { viewModel.transferOutcomeShown(it.engineId) }) }
}

// --- Frame ---------------------------------------------------------------------

/**
 * Keeps Android from panning the window for the keyboard while the guide is
 * shown. MainActivity sets no soft input mode, and Android picks "pan" for
 * it (`dumpsys window`: `sim={adjust=pan}`): a tall keyboard such as FUTO's
 * then slid the whole window up, the top bar under the status bar (#73,
 * #74). "Resize" stops the pan; edge-to-edge, the window itself still
 * doesn't resize, and the page's imePadding does the rest. Leaving the
 * guide sets "pan" back, the mode Android had picked; not a saved earlier
 * value, which a second guide on the back stack would have read as "resize"
 * (#74 review). Once a window has a mode, Android keeps it when handed
 * "unspecified", so it has to be set explicitly (checked on the emulator).
 */
@Suppress("DEPRECATION") // SOFT_INPUT_ADJUST_RESIZE still decides pan or not; insets do the rest
@Composable
private fun ResizeForKeyboard() {
    val window = LocalContext.current.findActivity()?.window ?: return
    DisposableEffect(window) {
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose { window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN) }
    }
}

/** Swallows every touch before the content under it sees one. */
private fun Modifier.blockTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}

/** Back on the left; Next / Skip / Get started / Try it on the right. */
@Composable
private fun StepNavBar(state: OnboardingState, onBack: () -> Unit, onAdvance: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Back stays in the bar on the first step, hidden, disabled and out of
        // the accessibility tree, rather than leaving and coming back as a new
        // node (#68). The page's pane title says where Back landed.
        MarmaladeTextButton(
            onClick = onBack,
            enabled = !state.isFirst,
            modifier = if (state.isFirst) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier,
        ) {
            Text(stringResource(R.string.onboarding_back))
        }
        Spacer(Modifier.weight(1f))
        // One button whose look switches between the accent and a quiet text
        // button (#68). Two buttons in an if/else are two nodes: TalkBack
        // focus fell off whenever the accent flipped (Get started → Skip,
        // Skip → Next on coming back from Settings).
        val primary = state.advanceIsPrimary
        Button(
            onClick = onAdvance,
            // Only the model step's Next waits, until an engine is installed (#74).
            enabled = state.canAdvance,
            colors = if (primary) accentButtonColors() else ButtonDefaults.textButtonColors(contentColor = MaterialTheme.accent.text),
            shape = if (primary) ButtonDefaults.shape else ButtonDefaults.textShape,
            elevation = if (primary) ButtonDefaults.buttonElevation() else null,
            contentPadding = if (primary) ButtonDefaults.ContentPadding else ButtonDefaults.TextButtonContentPadding,
        ) {
            Text(stringResource(state.advanceLabel.labelRes()))
        }
    }
}

/**
 * "Step 2 of 6" for the page being composed. [StepPage] puts it in the page's
 * pane title, so TalkBack says where the user is on every page change (#68).
 */
private val LocalStepOf = staticCompositionLocalOf { "" }

/** Fixed space between the progress bar and the scrolling step page (#123). */
private val STEP_PAGE_GAP = 12.dp

/** The mascot on a [StepPage] with `compact`. */
private val COMPACT_MASCOT = 72.dp

/**
 * One step's page: mascot, title, explanation (if any), then the step's own
 * content. Scrolls at large font sizes and in landscape. [compact] (the
 * setting-up steps, Max's 8a walkthrough, 2026-12-20): a smaller mascot and
 * less space between the parts.
 */
@Composable
private fun StepPage(
    mascot: JarMascotState,
    title: String,
    body: String?,
    mascotSize: Dp = 96.dp,
    compact: Boolean = false,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val pane = stringResource(R.string.a11y_onboarding_step_pane, LocalStepOf.current, title)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .semantics { paneTitle = pane }
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 24.dp - STEP_PAGE_GAP, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Decorative, like everywhere else: the text carries the meaning.
        JarMascot(state = mascot, size = if (compact) COMPACT_MASCOT else mascotSize)
        Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (body != null) {
            Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(if (compact) 16.dp else 24.dp))
        content()
    }
}

/**
 * Where a step stands, in words (a check icon adds to it, never replaces it).
 * Announced politely when it changes, e.g. on coming back from settings.
 */
@Composable
private fun StatusLine(text: String, done: Boolean) {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (done) Icons.Filled.CheckCircle else Icons.Outlined.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * Speaks [message] through TalkBack when it changes to a new non-null text
 * while the page is open; not on first composition, so entering a step
 * already done stays quiet (#68). Progress ticks repeat the same text and
 * aren't spoken again.
 */
@Composable
private fun AnnounceChange(message: String?) {
    val announce = rememberAnnouncer()
    var last by remember { mutableStateOf(message) }
    LaunchedEffect(message) {
        if (message != null && message != last) announce(message)
        last = message
    }
}

/**
 * Speaks the download of engine [name] starting, then stopping: ready, paused
 * or failed (#68). The Download button gives way to a status line that isn't
 * live, so the start would be silent, and the card's status line has no live
 * region so the end isn't said twice. The end follows the Engines tab's rules
 * ([downloadOutcomes]).
 */
@Composable
private fun AnnounceDownload(name: String, installState: InstallState) {
    val announce = rememberAnnouncer()
    val resources = LocalContext.current.resources
    var previous by remember { mutableStateOf(installState) }
    LaunchedEffect(installState) {
        val before = previous
        previous = installState
        val text = when {
            installState is InstallState.Downloading && before !is InstallState.Downloading -> R.string.a11y_download_started
            else -> downloadOutcomes(mapOf(name to before), mapOf(name to installState)).firstOrNull()?.second?.announcement
                ?: return@LaunchedEffect
        }
        announce(resources.getString(text, name))
    }
}

/**
 * The accent button, the one per screen: orange in light mode, the
 * library's dark primaryContainer in dark mode (Orange 800 with light ink
 * in Marmalade, a step quieter than the orange 400 primary).
 */
@Composable
internal fun accentButtonColors(): ButtonColors {
    val colors = MaterialTheme.colorScheme
    return if (colors.surface.luminance() < 0.5f) {
        ButtonDefaults.buttonColors(containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer)
    } else {
        ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary)
    }
}

// --- Steps ---------------------------------------------------------------------

@Composable
private fun WelcomeStep(highContrast: Boolean, onHighContrastChange: (Boolean) -> Unit) {
    StepPage(
        mascot = JarMascotState.IDLE,
        title = stringResource(R.string.onboarding_welcome_title),
        body = stringResource(R.string.onboarding_welcome_body),
        mascotSize = 144.dp,
    ) {
        MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.onboarding_privacy_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.onboarding_privacy_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        // The High contrast preset in one tap, before the orange screens that
        // follow (#68). TalkBack says the switch's own "On" / "Off"; its label
        // already says what it is, so there is no announcement of our own.
        MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(value = highContrast, role = Role.Switch, onValueChange = onHighContrastChange)
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_accessibility),
                    contentDescription = null,
                    tint = MaterialTheme.accent.ink,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.onboarding_high_contrast),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.onboarding_high_contrast_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(16.dp))
                Switch(checked = highContrast, onCheckedChange = null)
            }
        }
    }
}

@Composable
private fun MicrophoneStep(granted: Boolean, denied: Boolean, blocked: Boolean, onAllow: () -> Unit) {
    // The jar perks up when the mic is allowed, then settles: a listening jar
    // animates every frame, and the step may stay open for minutes (#63).
    var perked by remember { mutableStateOf(false) }
    // The result of the system dialog lands in nodes that weren't there
    // before (the status line, the denied note), which live regions miss.
    AnnounceChange(
        when {
            granted -> stringResource(R.string.onboarding_mic_granted)
            denied -> stringResource(if (blocked) R.string.onboarding_mic_blocked else R.string.onboarding_mic_denied)
            else -> null
        },
    )
    LaunchedEffect(granted) {
        if (granted) {
            perked = true
            delay(MIC_PERK_MS)
            perked = false
        }
    }
    StepPage(
        mascot = if (perked) JarMascotState.LISTENING else JarMascotState.IDLE,
        title = stringResource(R.string.onboarding_mic_title),
        body = stringResource(R.string.onboarding_mic_body),
    ) {
        if (granted) {
            StatusLine(text = stringResource(R.string.onboarding_mic_granted), done = true)
            return@StepPage
        }
        if (denied) {
            Text(
                text = stringResource(if (blocked) R.string.onboarding_mic_blocked else R.string.onboarding_mic_denied),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
        }
        Button(onClick = onAllow, colors = accentButtonColors()) {
            Text(stringResource(if (blocked) R.string.onboarding_mic_open_settings else R.string.onboarding_mic_allow))
        }
    }
}

/**
 * The model step (#244): "Languages you speak" ([LanguagesLine], the
 * ticked languages an engine is for as text, Max's card R and walkthrough:
 * the engines are for them together, [SetupChoices.languages]; Change opens
 * the languages screen, the one place they change), then
 * "Checking your phone…" while [choices] is null, then the recommended
 * engine's card, the lighter one's and the others behind "Other engines
 * (N)", each drawn by [card] with its kind and line of why. [chosen] is the
 * picked engine, [chosenState] its install state. [languagesHeld]: an
 * offered engine downloads, so Change waits. With no language an engine is
 * for, the line names [allLanguages]; the
 * recommended card says no engine is for it yet. [loadFailed]: the first
 * load couldn't save, so Try again ([onRetry]) instead of "Checking…".
 */
@Composable
internal fun ModelStep(
    choices: SetupChoices?,
    chosen: String?,
    chosenState: InstallState,
    languages: List<String>?,
    allLanguages: List<String>?,
    languagesHeld: Boolean,
    loadFailed: Boolean,
    onRetry: () -> Unit,
    onChangeLanguages: () -> Unit,
    importFiles: ModelFileActions? = null,
    card: @Composable (engine: SttEngineDescriptor, kind: SetupCardKind, why: String?) -> Unit,
) {
    val picked = choices?.all?.firstOrNull { it.id == chosen }
    // Here, not inside the cards' block: a reload shows "Checking…" in between, which would drop it.
    var othersExpanded by rememberSaveable { mutableStateOf(false) }
    // "Checking your phone…" gives way to new cards: say what it found.
    // Turbo leading (#264) is no recommendation: say what it is instead, "The only engine for Hebrew".
    AnnounceChange(
        choices?.let {
            when {
                !it.slowOnlyLeads -> stringResource(R.string.a11y_onboarding_recommended, it.recommended.engine.displayName)
                it.slowOnlyFor.isNotEmpty() -> slowOnlyLabel(it.slowOnlyFor)
                else -> null
            }
        },
    )
    picked?.let { AnnounceDownload(name = it.displayName, installState = chosenState) }
    StepPage(
        mascot = if (chosenState is InstallState.Downloading) JarMascotState.THINKING else JarMascotState.IDLE,
        title = stringResource(R.string.onboarding_model_title),
        body = stringResource(R.string.onboarding_model_body),
    ) {
        if (languages != null) {
            LanguagesLine(
                languages = languages.ifEmpty { allLanguages.orEmpty() },
                onChange = onChangeLanguages,
                // A downloading engine stays on screen: the languages wait until it's done, paused or cancelled.
                held = languagesHeld,
            )
            Spacer(Modifier.height(16.dp))
        }
        if (choices == null && loadFailed) {
            Text(
                text = stringResource(R.string.setup_check_failed),
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(8.dp))
            MarmaladeTextButton(onClick = onRetry) { Text(stringResource(R.string.recognizer_try_again)) }
            return@StepPage
        }
        if (choices == null) {
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Working dots, not a spinning ring (#84); "in progress" for
                // TalkBack as the ring was.
                WorkingDots()
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.onboarding_recommend_checking),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            return@StepPage
        }
        // #264 (Max 9:07 PM): a ticked language whose only engine is too big for this phone, said plainly.
        // One line per language: the frames name one language ("for the language: Hebrew") in several locales.
        // Not the one the recommended card already names ("…, so this one is for English").
        val noneFitHeadings = noneFitHeadings(choices)
        if (noneFitHeadings.isNotEmpty()) {
            val locale = rememberUiLocale()
            for (code in noneFitHeadings) {
                Text(text = stringResource(R.string.setup_no_engine_fits, languageNameInText(code, locale)), style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(12.dp))
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val recommended = choices.recommended
            // #264: Whisper turbo for a language with no recommendation of its own: first where that's the main one.
            if (!choices.slowOnlyLeads) {
                key(recommended.engine.id) { card(recommended.engine, SetupCardKind.RECOMMENDED, setupRecommendationWhy(choices)) }
                choices.lighter?.let { key(it.id) { card(it, SetupCardKind.LIGHTER, lighterWhy(it, recommended.engine)) } }
            }
            choices.slowOnly?.let { key(it.id) { card(it, SetupCardKind.SLOW_ONLY, null) } }
            if (choices.others.isNotEmpty()) {
                // Folded (Max: 1–2 choices, no decision paralysis); open while one of them is picked.
                val pickedOther = choices.others.any { it.id == chosen }
                val showOthers = othersExpanded || pickedOther
                // While one of them is picked they stay open: folding would hide the picked card.
                OtherEnginesButton(
                    count = choices.others.size,
                    expanded = showOthers,
                    onToggle = { othersExpanded = !othersExpanded },
                    enabled = !pickedOther,
                )
                if (showOthers) choices.others.forEach { key(it.id) { card(it, SetupCardKind.OTHER, null) } }
            }
        }
        // For a phone that can't download (#211), under the engines (Max, 2026-12-20).
        if (importFiles != null && chosenState != InstallState.Installed) {
            Spacer(Modifier.height(12.dp))
            ImportFilesButton(importFiles)
        }
        if (chosenState is InstallState.Downloading) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.onboarding_model_downloading_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun KeyboardStep(enabled: Boolean, onOpenSettings: () -> Unit) {
    // The status, the button and one note, nothing else (Max, 2026-12-21).
    StepPage(
        mascot = JarMascotState.IDLE,
        title = stringResource(R.string.onboarding_keyboard_title),
        body = null,
        compact = true,
    ) {
        StatusLine(
            text = stringResource(if (enabled) R.string.onboarding_keyboard_on else R.string.onboarding_keyboard_off),
            done = enabled,
        )
        Spacer(Modifier.height(12.dp))
        if (enabled) {
            // Still reachable, to turn it off again or check.
            MarmaladeTextButton(onClick = onOpenSettings) { Text(stringResource(R.string.onboarding_keyboard_open)) }
        } else {
            Button(onClick = onOpenSettings, colors = accentButtonColors()) {
                Text(stringResource(R.string.onboarding_keyboard_open))
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.onboarding_keyboard_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * How the user's keyboards reach Marmalade (#61): other voice keyboards to
 * turn off, one card per enabled keyboard (the one in use first) with its
 * kind's numbered steps, FUTO's own card, and a box to try the mic
 * key in (typing in it also lets keyboards without package visibility see
 * Marmalade, until the next restart). A card whose steps change the
 * keyboard's own setting opens its settings screen ([onOpenKeyboardsOwnSettings]).
 */
@Composable
private fun MicKeyStep(
    state: OnboardingState,
    onOpenKeyboardSettings: () -> Unit,
    onOpenKeyboardsOwnSettings: (String) -> Unit,
    onUseMarmaladeInFuto: () -> Unit,
    onCheckFutoAgain: () -> Unit,
) {
    StepPage(
        mascot = JarMascotState.IDLE,
        title = stringResource(R.string.onboarding_mic_key_title),
        body = null,
        compact = true,
    ) {
        if (!state.keyboardEnabled) {
            StatusLine(text = stringResource(R.string.onboarding_mic_key_needs_voice_keyboard), done = false)
            Spacer(Modifier.height(16.dp))
        }
        if (state.otherVoiceKeyboards.isNotEmpty()) {
            val separator = stringResource(R.string.list_separator)
            val quoted = stringResource(R.string.quoted_name)
            InfoCard(
                title = stringResource(R.string.onboarding_mic_key_other_voice_title),
                body = stringResource(
                    R.string.onboarding_mic_key_other_voice,
                    state.otherVoiceKeyboards.joinToString(separator) { String.format(quoted, it) },
                ),
            ) {
                Spacer(Modifier.height(8.dp))
                Button(onClick = onOpenKeyboardSettings, colors = accentButtonColors()) {
                    Text(stringResource(R.string.onboarding_keyboard_open))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        val futoLabel = stringResource(R.string.onboarding_kb_futo)
        // FUTO's card shows whenever FUTO Keyboard is installed, enabled or not.
        val cards = if (state.futoInstalled && state.keyboards.none { it.kind == KeyboardKind.FUTO }) {
            state.keyboards + GuidedKeyboard(futoLabel, KeyboardKind.FUTO, settingsActivity = state.futoSettings)
        } else {
            state.keyboards
        }
        cards.forEach { keyboard ->
            val openSettings = keyboard.settingsActivity
                ?.takeIf { keyboard.kind.needsItsSettings }
                ?.let { component -> { onOpenKeyboardsOwnSettings(component) } }
            if (keyboard.kind == KeyboardKind.FUTO) {
                FutoCard(
                    title = keyboard.label,
                    status = state.futo,
                    // One accent per screen: turning other voice keyboards off comes first.
                    accent = state.otherVoiceKeyboards.isEmpty(),
                    onUseMarmalade = onUseMarmaladeInFuto,
                    onCheckAgain = onCheckFutoAgain,
                    onOpenSettings = openSettings,
                )
            } else {
                KeyboardCard(
                    title = keyboard.label,
                    steps = keyboard.kind.stepsRes().map { stringResource(it) },
                    settingsLabel = keyboard.label,
                    onOpenSettings = openSettings,
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        var tryText by rememberSaveable { mutableStateOf("") }
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = tryText,
            onValueChange = { tryText = it },
            label = { Text(stringResource(R.string.onboarding_try_label)) },
            textStyle = LocalTextStyle.current.contentDirection(),
            supportingText = { Text(stringResource(R.string.onboarding_try_hint)) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** A keyboard's card: its name, numbered [steps], and its settings ([onOpenSettings], if they're needed and it has them). */
@Composable
private fun KeyboardCard(title: String, steps: List<String>, settingsLabel: String, onOpenSettings: (() -> Unit)?) {
    MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            CardTitle(title)
            Spacer(Modifier.height(8.dp))
            NumberedSteps(steps)
            onOpenSettings?.let { KeyboardSettingsButton(settingsLabel, it) }
        }
    }
}

@Composable
private fun KeyboardSettingsButton(keyboard: String, onClick: () -> Unit) {
    Spacer(Modifier.height(12.dp))
    MarmaladeOutlinedButton(onClick = onClick) { Text(stringResource(R.string.onboarding_kb_open_settings, keyboard)) }
}

/** Steps to follow, numbered, each its own paragraph for TalkBack. */
@Composable
private fun NumberedSteps(steps: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        steps.forEachIndexed { i, step ->
            Row(Modifier.semantics(mergeDescendants = true) {}) {
                Text(
                    text = stringResource(R.string.onboarding_step_number, i + 1),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.width(24.dp),
                )
                Text(text = step, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** FUTO Keyboard: what it uses for voice input, the one-tap switch, and the steps to do it by hand. */
@Composable
private fun FutoCard(
    title: String,
    status: FutoStatus?,
    accent: Boolean,
    onUseMarmalade: () -> Unit,
    onCheckAgain: () -> Unit,
    onOpenSettings: (() -> Unit)?,
) {
    MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            CardTitle(title)
            Spacer(Modifier.height(8.dp))
            if (status == null) {
                // One stop, like the model step's checking row (#68).
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WorkingDots()
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.onboarding_futo_checking),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            } else if (status != FutoStatus.UNKNOWN) {
                // A FUTO that can't be asked gets just the steps below, no status line (Max, 2026-10-10).
                StatusLine(text = stringResource(status.summaryRes()), done = status == FutoStatus.SELECTED)
            }
            if (status == FutoStatus.NOT_SELECTED) {
                Spacer(Modifier.height(8.dp))
                if (accent) {
                    Button(onClick = onUseMarmalade, colors = accentButtonColors()) {
                        Text(stringResource(R.string.onboarding_futo_use))
                    }
                } else {
                    MarmaladeOutlinedButton(onClick = onUseMarmalade) { Text(stringResource(R.string.onboarding_futo_use)) }
                }
                MarmaladeTextButton(onClick = onCheckAgain) { Text(stringResource(R.string.onboarding_futo_check_again)) }
            }
            if (status != FutoStatus.SELECTED) {
                Spacer(Modifier.height(8.dp))
                NumberedSteps(KeyboardKind.FUTO.stepsRes().map { stringResource(it) })
                onOpenSettings?.let { KeyboardSettingsButton(title, it) }
            }
        }
    }
}

/**
 * Android's speech recognition service: whether it is ours, and where to pick
 * it, as numbered steps shown directly under the title (Max, 2026-12-21).
 * Samsung has no picker (#97): the step offers the voice keyboard and the adb
 * command instead, and its button opens the keyboard list.
 */
@Composable
internal fun SpeechServiceStep(
    selected: Boolean,
    onOpenSettings: (SettingsLink) -> Unit,
    onCopyCommand: (String) -> Unit,
) {
    StepPage(
        mascot = JarMascotState.IDLE,
        title = stringResource(R.string.onboarding_speech_title),
        body = null,
        compact = true,
    ) {
        StatusLine(
            text = stringResource(if (selected) R.string.onboarding_speech_on else R.string.onboarding_speech_off),
            done = selected,
        )
        Spacer(Modifier.height(12.dp))
        // The directions follow the page "Open settings" will land on (#79).
        val context = LocalContext.current
        val path = remember {
            SettingsLinks.voiceInputPath(
                SystemSettings.resolve(context, SettingsLink.VOICE_INPUT)?.page,
                Build.VERSION.SDK_INT,
                DeviceMaker.manufacturer(),
            )
        }
        val samsung = path.isSamsung
        val label = stringResource(if (samsung) R.string.onboarding_keyboard_open else R.string.onboarding_speech_open)
        val open = { onOpenSettings(SettingsLinks.speechStepLink(path)) }
        if (selected) {
            MarmaladeOutlinedButton(onClick = open) { Text(label) }
        } else {
            Button(onClick = open, colors = accentButtonColors()) { Text(label) }
        }
        Spacer(Modifier.height(16.dp))
        if (samsung) {
            SamsungSpeechDirections(path, onCopyCommand)
        } else {
            // Where Voice input hides, or else where to look for it, is the last step (Max, 2026-12-20: tips are steps).
            val last = path.caveatRes() ?: R.string.onboarding_speech_step_search.takeIf { path != VoiceInputPath.SEARCH }
            NumberedSteps(
                listOfNotNull(stringResource(path.textRes()), stringResource(R.string.onboarding_speech_step_pick), last?.let { stringResource(it) }),
            )
        }
    }
}

/**
 * Samsung's two routes (#97): the voice keyboard, as numbered steps with the
 * labels of [path]'s One UI release, and the one-time adb command with a
 * Copy button.
 */
@Composable
private fun SamsungSpeechDirections(path: VoiceInputPath, onCopyCommand: (String) -> Unit) {
    val context = LocalContext.current
    val command = remember {
        SpeechService.adbCommand(context.packageName, MarmaladeRecognitionService::class.java.name)
    }
    Column(Modifier.fillMaxWidth()) {
        Text(text = stringResource(R.string.onboarding_speech_samsung_intro), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        NumberedSteps(
            listOf(
                stringResource(
                    R.string.onboarding_speech_samsung_step_page,
                    stringResource(if (path == VoiceInputPath.SAMSUNG_KEYBOARD_LIST) R.string.samsung_keyboard_list else R.string.samsung_keyboard),
                ),
                stringResource(
                    R.string.onboarding_speech_samsung_step_switch,
                    stringResource(
                        if (path == VoiceInputPath.SAMSUNG_INPUT_METHOD) R.string.samsung_input_method_button else R.string.samsung_keyboard_button,
                    ),
                ),
                stringResource(R.string.onboarding_speech_samsung_step_use),
            ),
        )
        Spacer(Modifier.height(16.dp))
        Text(text = stringResource(R.string.onboarding_speech_samsung_adb), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
            // A command reads left to right in every locale.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                SelectionContainer {
                    Text(
                        text = command,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
        MarmaladeTextButton(onClick = { onCopyCommand(command) }) { Text(stringResource(R.string.dictate_copy)) }
    }
}

/** A titled card of advice, with optional content under the text. */
@Composable
private fun InfoCard(title: String, body: String, content: @Composable ColumnScope.() -> Unit = {}) {
    MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            CardTitle(title)
            Spacer(Modifier.height(4.dp))
            Text(text = body, style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}

@Composable
private fun CardTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { heading() },
    )
}

/** All set, plus what was skipped, so nothing left undone is a surprise later. */
@Composable
internal fun DoneStep(state: OnboardingState) {
    StepPage(
        mascot = JarMascotState.IDLE,
        title = stringResource(if (state.allDone) R.string.onboarding_done_title else R.string.onboarding_done_title_partial),
        body = stringResource(if (state.allDone) R.string.onboarding_done_body else R.string.onboarding_done_body_partial),
        mascotSize = 144.dp,
    ) {
        MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SummaryRow(
                    label = stringResource(R.string.onboarding_summary_mic),
                    value = stringResource(
                        if (state.micGranted) R.string.onboarding_summary_mic_on else R.string.onboarding_summary_mic_off,
                    ),
                    done = state.micGranted,
                )
                SummaryRow(
                    label = stringResource(R.string.onboarding_summary_model),
                    value = stringResource(if (state.modelReady) R.string.onboarding_summary_model_ready else state.model.summaryRes()),
                    done = state.modelReady,
                )
                SummaryRow(
                    label = stringResource(R.string.onboarding_summary_keyboard),
                    value = stringResource(
                        if (state.keyboardEnabled) R.string.onboarding_summary_keyboard_on else R.string.onboarding_summary_keyboard_off,
                    ),
                    done = state.keyboardEnabled,
                )
                if (state.otherVoiceKeyboards.isNotEmpty()) {
                    val separator = stringResource(R.string.list_separator)
                    val quoted = stringResource(R.string.quoted_name)
                    SummaryRow(
                        label = stringResource(R.string.onboarding_summary_other_voice),
                        value = stringResource(
                            R.string.onboarding_summary_other_voice_on,
                            state.otherVoiceKeyboards.joinToString(separator) { String.format(quoted, it) },
                        ),
                        done = false,
                    )
                }
                // A FUTO that can't be asked has no row (Max, 2026-10-10); one still being asked shows it's checking.
                if (state.futoInstalled && state.futo != FutoStatus.UNKNOWN) {
                    SummaryRow(
                        label = stringResource(R.string.onboarding_summary_futo),
                        value = stringResource(state.futo?.summaryRes() ?: R.string.onboarding_futo_checking),
                        done = state.futo == FutoStatus.SELECTED,
                    )
                }
                if (state.speechServiceSupported) {
                    SummaryRow(
                        label = stringResource(R.string.onboarding_summary_speech),
                        value = stringResource(
                            if (state.speechServiceSelected) {
                                R.string.onboarding_summary_speech_on
                            } else {
                                R.string.onboarding_summary_speech_off
                            },
                        ),
                        done = state.speechServiceSelected,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.onboarding_done_reopen),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SummaryRow(label: String, value: String, done: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (done) Icons.Filled.CheckCircle else Icons.Outlined.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// --- Labels --------------------------------------------------------------------

@StringRes
private fun AdvanceLabel.labelRes(): Int = when (this) {
    AdvanceLabel.GET_STARTED -> R.string.onboarding_get_started
    AdvanceLabel.NEXT -> R.string.onboarding_next
    AdvanceLabel.SKIP -> R.string.onboarding_skip
    AdvanceLabel.TRY_IT -> R.string.onboarding_try_it
}

/** A keyboard's steps to its mic key reaching Marmalade, in its own labels (FUTO's checked on 0.1.30, #244). */
private fun KeyboardKind.stepsRes(): List<Int> = when (this) {
    // FUTO's crash comes after the other voice keyboard is off, so its step stays.
    KeyboardKind.FUTO -> listOf(R.string.onboarding_kb_step_futo_open, R.string.onboarding_kb_step_futo_switch, R.string.onboarding_futo_crash_once)
    KeyboardKind.FIRST_VOICE_KEYBOARD, KeyboardKind.UNKNOWN -> listOf(R.string.onboarding_kb_step_only_voice, R.string.onboarding_kb_step_mic)
    // These see Marmalade only after typing in it (package visibility, #61).
    KeyboardKind.FIRST_VOICE_KEYBOARD_HIDDEN ->
        listOf(R.string.onboarding_kb_step_only_voice, R.string.onboarding_kb_step_mic, R.string.onboarding_kb_step_type_first)
    KeyboardKind.CHOOSER -> listOf(R.string.onboarding_kb_step_voice_key, R.string.onboarding_kb_step_pick)
    KeyboardKind.FOSSIFY ->
        listOf(R.string.onboarding_kb_step_fossify_method, R.string.onboarding_kb_step_toolbar_mic, R.string.onboarding_kb_step_type_first)
    KeyboardKind.SWIFTKEY -> listOf(R.string.onboarding_kb_step_swiftkey_open, R.string.onboarding_kb_step_swiftkey_off, R.string.onboarding_kb_step_mic)
    KeyboardKind.OWN_ENGINE, KeyboardKind.GOOGLE_ONLY, KeyboardKind.NO_MIC_KEY ->
        listOf(R.string.onboarding_kb_step_navbar, R.string.onboarding_kb_step_pick)
}

@StringRes
private fun VoiceInputPath.textRes(): Int = when (this) {
    VoiceInputPath.ASSIST_9 -> R.string.onboarding_speech_path_assist_9
    VoiceInputPath.ASSIST_10 -> R.string.onboarding_speech_path_assist_10
    VoiceInputPath.ASSIST_11 -> R.string.onboarding_speech_path_assist_11
    VoiceInputPath.ASSIST_12 -> R.string.onboarding_speech_path_assist
    VoiceInputPath.LANGUAGES_AND_INPUT -> R.string.onboarding_speech_path_languages_input
    VoiceInputPath.LANGUAGES -> R.string.onboarding_speech_path_languages
    VoiceInputPath.LANGUAGE_AND_REGION -> R.string.onboarding_speech_path_language_region
    VoiceInputPath.SEARCH -> R.string.onboarding_speech_path_search
    // SamsungSpeechDirections shows Samsung's; this text is never shown.
    VoiceInputPath.SAMSUNG_KEYBOARD_LIST, VoiceInputPath.SAMSUNG_KEYBOARD, VoiceInputPath.SAMSUNG_INPUT_METHOD ->
        R.string.onboarding_speech_path_search
}

/** What to do first on releases that hide Voice input behind the assistant (#79), else null. */
@StringRes
private fun VoiceInputPath.caveatRes(): Int? = when (this) {
    VoiceInputPath.ASSIST_9 -> R.string.onboarding_speech_tip_assist_9
    VoiceInputPath.ASSIST_10 -> R.string.onboarding_speech_tip_assist_10
    VoiceInputPath.ASSIST_11 -> R.string.onboarding_speech_tip_assist_11
    else -> null
}

@StringRes
private fun ModelStatus.summaryRes(): Int = when (this) {
    ModelStatus.INSTALLED -> R.string.onboarding_summary_model_ready
    ModelStatus.DOWNLOADING -> R.string.onboarding_summary_model_downloading
    ModelStatus.NOT_INSTALLED -> R.string.onboarding_summary_model_missing
    ModelStatus.NEEDS_ATTENTION -> R.string.onboarding_summary_model_attention
}

/** FUTO's status, on its card and in the summary: only SELECTED uses Marmalade. */
@StringRes
private fun FutoStatus?.summaryRes(): Int =
    if (this == FutoStatus.SELECTED) R.string.onboarding_summary_futo_on else R.string.onboarding_summary_futo_off

// --- System ----------------------------------------------------------------------

/**
 * Start FUTO's switch activity in [mode]. An older FUTO without it throws
 * ActivityNotFoundException; that is reported through [onUnavailable]
 * (status UNKNOWN: only the manual steps apply).
 */
private fun launchFuto(
    context: Context,
    launcher: ActivityResultLauncher<Intent>,
    futoPackage: String,
    mode: FutoMode,
    onUnavailable: () -> Unit,
) {
    try {
        launcher.launch(FutoVoiceInput.switchIntent(futoPackage, context.packageName, mode))
    } catch (e: ActivityNotFoundException) {
        Log.i(TAG, "$futoPackage has no voice input switch activity", e)
        onUnavailable()
    }
}

/**
 * Opens a keyboard's own settings screen, as Android's keyboard list does
 * ([GuidedKeyboard.settingsActivity], `InputMethodInfo.getSettingsActivity()`).
 * False if it can't be started (not exported, or gone).
 */
private fun openKeyboardsOwnSettings(context: Context, component: String): Boolean {
    val name = ComponentName.unflattenFromString(component) ?: return false
    return try {
        context.startActivity(Intent(Intent.ACTION_MAIN).setComponent(name))
        true
    } catch (e: ActivityNotFoundException) {
        Log.i(TAG, "Couldn't open $component", e)
        false
    } catch (e: SecurityException) {
        Log.i(TAG, "Couldn't open $component", e)
        false
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** From this font scale the step count leaves the top bar (see [OnboardingScreen]). */
private const val LARGE_FONT_SCALE = 1.5f
