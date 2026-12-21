package app.marmalade.stt.ui.screen

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.marmalade.stt.BuildConfig
import app.marmalade.stt.R
import app.marmalade.stt.system.SettingsLink
import app.marmalade.stt.system.SystemSettings
import app.marmalade.stt.ui.MarmaladeIcons
import app.marmalade.stt.ui.components.JarMascot
import app.marmalade.stt.ui.components.JarMascotState
import app.marmalade.stt.ui.components.KeepScreenOn
import app.marmalade.stt.ui.components.MarmaladeTextButton
import app.marmalade.stt.ui.components.MicDisc
import app.marmalade.stt.ui.components.MicLook
import app.marmalade.stt.ui.contentDirection
import app.marmalade.stt.ui.theme.Wordmark
import app.marmalade.stt.ui.theme.accent
import app.marmalade.stt.ui.theme.isDark
import app.marmalade.ui.components.MarmaladeCard
import app.marmalade.ui.theme.LocalWordmarkColor
import app.marmalade.ui.theme.MarmaladeMotion
import app.marmalade.ui.theme.depth
import app.marmalade.ui.theme.riseIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// -----------------------------------------------------------------------------
// Data flow
// -----------------------------------------------------------------------------
//   Bottom-nav "Dictate" tab → DictateScreen(onOpenEngines)
//     │
//     ├── modelReady ◄── installer.state(SpeechEngineManager.activeEngine) == Installed
//     │     (live; follows the engine picked on the Engines tab)
//     │     false → NoModelCard → onOpenEngines → AppRoot navigateToTab(Engines)
//     │     false → true, or a switch to another installed engine, while open
//     │       → vm warms the model up in the background
//     │
//     ├── screen ON_START → vm.onVisible(): SpeechEngineManager.hold(preload)
//     │     loads the model now and keeps it between taps (#78); ON_STOP (not
//     │     a rotation) → vm.onBackground() closes the hold
//     │
//     ├── mic tap ──► RECORD_AUDIO granted? ──no──► permission launcher
//     │     │                                        denied → MicPermissionCard
//     │     │                                        (blocked → app settings page)
//     │     yes
//     │     ▼
//     │   vm.start() → viewModelScope job: SpeechEngineManager.listen()
//     │     SttEvents → Dictation.reduce(state, event)
//     │       Level          → level (0..1) → LevelRing (draw phase only)
//     │       Ready / SpeechStarted → phase → StatusLine (polite live region)
//     │       Partial        → partial (muted italic after the transcript)
//     │       CatchingUp     → catchingUp → StatusLine "Catching up…"
//     │       Final          → TextPipeline.process(text, before = transcript,
//     │                          nearSilent) → transcript = edit.applyTo(transcript)
//     │       NoSpeech/Error/TooSlow → notice → snackbar
//     │     flow ends → phase IDLE
//     │   mic tap again → vm.stop() → the session's SessionStop: graceful flush (FINISHING)
//     │   screen ON_STOP while listening (not a rotation) → vm.onBackground()
//     │     → same graceful stop
//     │
//     ├── Copy → ClipboardManager (+ "Copied" snackbar below Android 13)
//     │   Clear → vm.clear() + "Cleared" snackbar; Undo → vm.undoClear(text, done card)
//     │
//     └── upload icon → ACTION_OPEN_DOCUMENT (audio/*), or a share (ACTION_SEND,
//           MainActivity → AppRoot → sharedAudio) → vm.transcribeFile(uri)
//           → FileTranscription (outlives the screen; FileTranscriptionService)
//           its Finals → Dictation.fileFinal → transcript; progress → FileCard
//           (Cancel → vm.cancelFile()); notices → snackbar (#137); the first
//           run → vm.askNotifications → Android's notification dialog (#232)
//           its end → FileDoneCard (#222): Save as file → vm.savePickerOpening()
//           (the box's kept copy, #254) → Android's "Save to" picker
//           (ACTION_CREATE_DOCUMENT, text/plain) → saveBoxText(vm.boxForSave())
//           → vm.savePickerClosed() (the copy goes, whatever the result); ✕ → vm.dismissDone()
//           seen = resumed (ON_RESUME/ON_PAUSE, the tab's own lifecycle) for SEEN_AFTER_MS → delivered
//
//   The transcript lives only in DictateViewModel's memory; nothing is written
//   to disk (ARCHITECTURE.md D10), except FileTranscription's copy of a file's
//   text nobody has seen yet (#222) and the box's copy while the Save picker
//   is open (#254, KeptBoxText).
// -----------------------------------------------------------------------------

/** An audio file another app shared (#137); [id] tells one share from the next, even of the same file. */
@Immutable
data class SharedAudio(val uri: Uri, val id: Long = System.nanoTime())

/** The mic button; 96 dp until Max's v1 review (#67) asked for it a little smaller. */
private val MIC_SIZE = 80.dp

/** Extra ring radius at full input level, beyond the mic button's edge. */
private val RING_REACH = 24.dp

/** The transcript's least height when the controls below it need to scroll. */
private val TRANSCRIPT_MIN_HEIGHT = 96.dp

/**
 * Dictate tab: the home tab, branded with the wordmark.
 *
 * @param sharedAudio an audio file another app shared (#137), transcribed
 *   once ([SharedAudio.id], kept across a rotation).
 * @param showNotices false in screen tests without Hilt: the notices card
 *   (#190) gets its own ViewModel from Hilt.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DictateScreen(
    onOpenEngines: () -> Unit,
    sharedAudio: SharedAudio? = null,
    viewModel: DictateViewModel = hiltViewModel(),
    showNotices: Boolean = true,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val levelState = viewModel.level.collectAsStateWithLifecycle()
    val modelReady by viewModel.modelReady.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    // A long dictation must not end because the screen timed out (#248).
    KeepScreenOn(state.phase.isActive)

    // --- Mic permission -------------------------------------------------------
    var micGranted by remember { mutableStateOf(context.hasMicPermission()) }
    var micDenied by rememberSaveable { mutableStateOf(false) }
    // Denied with "don't ask again" (or twice): the system won't show the
    // dialog any more, so the card sends the user to the app's settings page.
    var micBlocked by rememberSaveable { mutableStateOf(false) }
    var startWhenGranted by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        micGranted = granted
        if (granted) {
            micDenied = false
            micBlocked = false
            if (startWhenGranted) viewModel.start()
        } else {
            micDenied = true
            micBlocked = context.findActivity()?.let {
                !ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.RECORD_AUDIO)
            } ?: false
        }
        startWhenGranted = false
    }
    // The user may have granted (or revoked) it in system settings meanwhile.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        micGranted = context.hasMicPermission()
        if (micGranted) {
            micDenied = false
            micBlocked = false
        }
    }
    // On show: the engine loads now and stays loaded between taps (#78).
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onVisible() }
    // Leaving the screen (another tab, or the app in the background) never
    // keeps the mic open: finish gracefully, the Final still lands, and the
    // model may go. A rotation stops the activity too, but the ViewModel, its
    // session and its hold survive it, so that one keeps listening.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (context.findActivity()?.isChangingConfigurations != true) viewModel.onBackground()
    }
    // A file's text counts as seen only while Dictate is resumed and the current tab (#222: this lifecycle is the
    // tab's own, so another tab pauses it). A rotation pauses the activity but not the ViewModel: not a leaving.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResumed() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        if (context.findActivity()?.isChangingConfigurations != true) viewModel.onPaused()
    }

    // --- Audio files (#137) -----------------------------------------------------
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.transcribeFile(uri)
    }
    val askNotifications by viewModel.askNotifications.collectAsStateWithLifecycle()
    AskNotificationsEffect(ask = askNotifications, claim = viewModel::notificationsAsked)
    // Save as file (#222): the picker asks where; the text is what the box holds when it returns. While it is
    // open the box is in a private kept copy (#254): Android may close the app behind the picker, and the next
    // process's view model has the box back before this result saves it. The copy goes at any result.
    val savedText = stringResource(R.string.file_saved)
    val saveFailedText = stringResource(R.string.file_save_failed)
    val saveLostText = stringResource(R.string.file_save_lost)
    val defaultName = stringResource(R.string.file_default_name)
    val saveFile = rememberLauncherForActivityResult(saveTextFileContract()) { uri ->
        if (uri == null) {
            viewModel.savePickerClosed()
            return@rememberLauncherForActivityResult
        }
        val resolver = context.contentResolver
        // In the ViewModel's scope: the save and the copy's deletion happen even if this screen goes first.
        val saving = viewModel.savePicked { text -> withContext(Dispatchers.IO) { saveBoxText(resolver, uri, text) } }
        scope.launch {
            val (result, done) = saving.await()
            // Recomputed, not kept in the saved state: the file's name stays out of the Bundle.
            val offered = textFileName(done?.name, defaultName)
            snackbarHostState.showSnackbar(
                when (result) {
                    is SaveResult.Saved -> savedText.format(result.name ?: offered)
                    SaveResult.Failed -> saveFailedText
                    // Android closed the app while the picker was open and the box's copy couldn't be kept.
                    SaveResult.Lost -> saveLostText
                },
            )
        }
    }
    var sharedHandled by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(sharedAudio) {
        if (sharedAudio != null && sharedAudio.id != sharedHandled) {
            sharedHandled = sharedAudio.id
            viewModel.transcribeFile(sharedAudio.uri)
        }
    }

    // --- One-off messages -----------------------------------------------------
    val noticeText = state.notice?.let { stringResource(it.messageRes()) }
    LaunchedEffect(noticeText) {
        if (noticeText != null) {
            snackbarHostState.showSnackbar(noticeText)
            viewModel.noticeShown()
        }
    }
    val copiedText = stringResource(R.string.dictate_copied)
    val clearedText = stringResource(R.string.dictate_cleared)
    val undoText = stringResource(R.string.dictate_undo)
    val settingsFailedText = stringResource(R.string.dictate_mic_settings_failed)
    val screenTitle = stringResource(R.string.nav_dictate)

    Scaffold(
        // Nested-Scaffold inset handoff — see DetailTopBar.
        contentWindowInsets = WindowInsets(0),
        topBar = {
            CenterAlignedTopAppBar(
                // Brand wordmark per marmalade-design: always lowercase,
                // Momo Trust Display 600, orange in light / cream in dark
                // (LocalWordmarkColor carries the mode-aware swap).
                title = {
                    Text(
                        text = stringResource(R.string.wordmark),
                        fontFamily = Wordmark,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 22.sp,
                        color = LocalWordmarkColor.current,
                        // The brand wordmark stands in for the screen title:
                        // TalkBack hears "Dictate" as a heading, not the brand
                        // name, so heading navigation finds the screen (#68).
                        modifier = Modifier.clearAndSetSemantics {
                            heading()
                            contentDescription = screenTitle
                        },
                    )
                },
                windowInsets = WindowInsets(0),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        ) {
            val controlsMaxHeight = (maxHeight - TRANSCRIPT_MIN_HEIGHT).coerceAtLeast(0.dp)
            Column(modifier = Modifier.fillMaxSize()) {
                TranscriptPanel(
                    transcript = state.shownTranscript,
                    partial = state.partial,
                    phase = state.phase,
                    transcribingFile = state.file != null,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
                // Everything below the transcript. It fits in portrait at normal
                // font sizes; in landscape, split screen or at large font scales
                // it scrolls instead of pushing the mic (or a card's button) off
                // the bottom, and the transcript keeps TRANSCRIPT_MIN_HEIGHT (#68).
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = controlsMaxHeight)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    TranscriptActions(
                        onPickFile = { pickAudio.launch(arrayOf("audio/*")) },
                        canCopy = state.transcript.isNotEmpty(),
                        canClear = state.transcript.isNotEmpty() || state.partial.isNotEmpty(),
                        onCopy = {
                            clipboard.setText(AnnotatedString(state.transcript))
                            // Android 13+ confirms every copy itself; a snackbar on
                            // top would say it twice.
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                scope.launch { snackbarHostState.showSnackbar(copiedText) }
                            }
                        },
                        onClear = {
                            val cleared = state.transcript
                            val clearedDone = state.done
                            viewModel.clear()
                            if (cleared.isNotEmpty()) {
                                scope.launch {
                                    val result = snackbarHostState.showSnackbar(
                                        clearedText,
                                        actionLabel = undoText,
                                        duration = SnackbarDuration.Long,
                                    )
                                    if (result == SnackbarResult.ActionPerformed) viewModel.undoClear(cleared, clearedDone)
                                }
                            }
                        },
                    )
                    Spacer(Modifier.height(8.dp))

                    state.file?.let { file ->
                        FileCard(file = file, onCancel = viewModel::cancelFile)
                        Spacer(Modifier.height(16.dp))
                    }
                    // The finished file's card, where the progress card was (#222).
                    state.done?.takeIf { state.file == null }?.let { done ->
                        FileDoneCard(
                            done = done,
                            onSave = {
                                scope.launch {
                                    try {
                                        // On disk before the picker opens (#254); a second tap opens no second picker.
                                        if (!viewModel.savePickerOpening()) return@launch
                                        saveFile.launch(textFileName(done.name, defaultName))
                                    } catch (e: Throwable) {
                                        // No picker opened (the screen went first, or no picker at all): no copy stays.
                                        viewModel.savePickerClosed()
                                        if (e !is ActivityNotFoundException) throw e
                                        // A phone without Android's document picker.
                                        snackbarHostState.showSnackbar(saveFailedText)
                                    }
                                }
                            },
                            onDismiss = viewModel::dismissDone,
                        )
                        Spacer(Modifier.height(16.dp))
                    }

                    // The notices opt-in or a notice (#190), never while dictating, transcribing a file or showing its done card.
                    if (BuildConfig.NOTICES_UI && showNotices && !state.phase.isActive && state.file == null && state.done == null) NoticesSlot()

                    if (!modelReady) {
                        NoModelCard(onOpenEngines = onOpenEngines)
                    } else {
                        if (micDenied && !micGranted) {
                            MicPermissionCard(
                                blocked = micBlocked,
                                onAllow = {
                                    if (micBlocked) {
                                        if (SystemSettings.open(context, SettingsLink.APP_DETAILS) == null) {
                                            scope.launch { snackbarHostState.showSnackbar(settingsFailedText) }
                                        }
                                    } else {
                                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                            )
                            Spacer(Modifier.height(16.dp))
                        }
                        StatusLine(phase = state.phase, catchingUp = state.catchingUp)
                        Spacer(Modifier.height(8.dp))
                        MicButton(
                            phase = state.phase,
                            level = { levelState.value },
                            onClick = {
                                when {
                                    state.phase.isActive -> viewModel.stop()
                                    // Asked now, not from micGranted: a file run's end may have come between.
                                    context.hasMicPermission() -> viewModel.start()
                                    // A file is being transcribed: say so, rather than ask for the mic first.
                                    viewModel.answerTapWithoutMic() -> Unit
                                    else -> {
                                        startWhenGranted = true
                                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * The transcript's frame. Light mode: the library's [MarmaladeCard] (#84),
 * the card step, a hairline and the soft shadow. Dark mode: the page's own
 * colour inside a hairline, as before the library (Max, #87 round 3: "the
 * background of the transcription screen should keep its current color").
 */
@Composable
private fun TranscriptFrame(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (MaterialTheme.depth.isDark) {
        OutlinedCard(shape = MaterialTheme.shapes.large, modifier = modifier, content = content)
    } else {
        MarmaladeCard(shape = MaterialTheme.shapes.large, modifier = modifier, content = content)
    }
}

/**
 * The transcript, then the partial in muted italics. Selectable, and it
 * follows the end of the text as it grows. Empty: the mascot, reacting to
 * the session. In a [TranscriptFrame].
 */
@Composable
private fun TranscriptPanel(
    transcript: String,
    partial: String,
    phase: DictationPhase,
    transcribingFile: Boolean,
    modifier: Modifier = Modifier,
) {
    TranscriptFrame(modifier = modifier) {
        if (transcript.isEmpty() && partial.isEmpty()) {
            EmptyTranscript(mascot = if (transcribingFile) JarMascotState.THINKING else phase.mascotState())
            return@TranscriptFrame
        }
        val scroll = rememberScrollState()
        // Content grew (a partial or a Final arrived): show its end. Scrolling
        // up to reread is left alone until the next text arrives.
        LaunchedEffect(scroll) {
            snapshotFlow { scroll.maxValue }
                .filter { it != Int.MAX_VALUE } // not measured yet
                .collectLatest { scroll.animateScrollTo(it) }
        }
        val partialColor = MaterialTheme.colorScheme.onSurfaceVariant
        val text = remember(transcript, partial, partialColor) {
            buildAnnotatedString {
                append(transcript)
                if (partial.isNotEmpty()) {
                    append(Dictation.partialSeparator(transcript))
                    withStyle(SpanStyle(color = partialColor, fontStyle = FontStyle.Italic)) { append(partial) }
                }
            }
        }
        SelectionContainer {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge.contentDirection(),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(16.dp),
            )
        }
    }
}

@Composable
private fun EmptyTranscript(mascot: JarMascotState) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // heightIn(min = viewport) after verticalScroll: centred when it
        // fits, scrollable in landscape or at large font scales.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            JarMascot(state = mascot, size = 120.dp)
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.dictate_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Clear at the start, Transcribe and Copy at the end where the thumb lands,
 * far apart: next to each other, people hit Clear when they meant Copy (#126,
 * GitHub #9). Transcribe (#137, Max's design) opens the picker for an audio
 * file. Icon-only (#276): three labelled buttons don't fit one row in German,
 * Dutch, Polish, Russian and Ukrainian at 360 dp, so the names are the
 * buttons' descriptions for TalkBack. All three take the wordmark's colour,
 * which carries the light/dark swap; disabled is that colour at the usual
 * alpha.
 */
@Composable
internal fun TranscriptActions(
    onPickFile: () -> Unit,
    canCopy: Boolean,
    canClear: Boolean,
    onCopy: () -> Unit,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val ink = LocalWordmarkColor.current
        val colors = IconButtonDefaults.iconButtonColors(contentColor = ink, disabledContentColor = ink.copy(alpha = DISABLED_INK_ALPHA))
        IconButton(onClick = onClear, enabled = canClear, colors = colors) {
            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.dictate_clear), modifier = Modifier.size(20.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPickFile, colors = colors) {
                Icon(MarmaladeIcons.AudioFile, contentDescription = stringResource(R.string.dictate_transcribe_file), modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = onCopy, enabled = canCopy, colors = colors) {
                Icon(MarmaladeIcons.Copy, contentDescription = stringResource(R.string.dictate_copy), modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** Material's disabled-content alpha. */
private const val DISABLED_INK_ALPHA = 0.38f

/**
 * Android 13+'s notification-permission dialog, once, when the first file
 * run starts (#232): [ask] goes true then, and [claim] says whether this
 * screen is the one to show it. The answer changes nothing here: with no,
 * the run goes on and this screen's card shows its progress and Cancel.
 */
@Composable
internal fun AskNotificationsEffect(ask: Boolean, claim: () -> Boolean) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(ask) {
        if (ask && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && claim()) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/**
 * An audio file being transcribed (#137): its name, a bar (determinate once
 * the length is known) and Cancel. TalkBack announces the card when it
 * appears and reads the bar's percentage when it is focused.
 */
@Composable
internal fun FileCard(file: FileProgress, onCancel: () -> Unit) {
    MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            val title = stringResource(R.string.dictate_file_transcribing)
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            file.name?.let { name ->
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium.contentDirection(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(10.dp))
            val fraction = file.fraction
            // The download bar's colours (EngineParts).
            val colors = MaterialTheme.colorScheme
            val barColor = if (colors.isDark) MaterialTheme.accent.progress else MaterialTheme.accent.ink
            val trackColor = if (colors.isDark) colors.outlineVariant else colors.primaryContainer
            val barModifier = Modifier.fillMaxWidth().padding(end = 8.dp)
            if (fraction != null) {
                LinearProgressIndicator(progress = { fraction }, modifier = barModifier, color = barColor, trackColor = trackColor)
            } else {
                LinearProgressIndicator(modifier = barModifier, color = barColor, trackColor = trackColor)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = fraction?.let { stringResource(R.string.file_progress_percent, (it * 100).toInt()) }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // The bar already says it to TalkBack.
                    modifier = Modifier.clearAndSetSemantics {},
                )
                MarmaladeTextButton(onClick = onCancel, contentColor = MaterialTheme.accent.ink) {
                    Text(stringResource(R.string.file_cancel))
                }
            }
        }
    }
}

/**
 * What the session is doing, announced politely by TalkBack. Empty while
 * idle (#67: the mic says "Start dictation"), but still one line tall, so
 * the mic doesn't move when "Loading model…" appears.
 *
 * A new status rises in over the old one (#84). The live region and the
 * words TalkBack reads sit on the outer Box, which stays put; the animated
 * lines inside are hidden from it, so the line on its way out is never read.
 */
@Composable
private fun StatusLine(phase: DictationPhase, catchingUp: Boolean) {
    val res = if (catchingUp && phase.isActive) R.string.dictate_status_catching_up else phase.statusRes()
    val spoken = res?.let { stringResource(it) }.orEmpty()
    val enter = riseIn(MarmaladeMotion.BASE_MS)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                liveRegion = LiveRegionMode.Polite
                text = AnnotatedString(spoken)
            },
    ) {
        AnimatedContent(
            targetState = res,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { (enter togetherWith MarmaladeMotion.fadeExit) using null },
            label = "dictateStatus",
        ) { shown ->
            Text(
                text = shown?.let { stringResource(it) }.orEmpty(),
                minLines = 1,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * The start/stop toggle ([MicDisc], shared with the voice keyboard and the
 * speech sheet): idle, a neutral disc; listening, the accent ring and a halo
 * that grows with the input level; loading and finishing, the busy ring.
 * Disabled (finishing) uses the neutral M3 treatment.
 */
@Composable
private fun MicButton(
    phase: DictationPhase,
    level: () -> Float,
    onClick: () -> Unit,
) {
    val enabled = phase != DictationPhase.FINISHING
    val active = phase.isActive
    val description = stringResource(if (active) R.string.dictate_stop else R.string.dictate_start)
    val stateText = stringResource(phase.buttonStateRes())
    MicDisc(
        look = if (phase == DictationPhase.LISTENING || phase == DictationPhase.HEARING) MicLook.LIVE else MicLook.IDLE,
        enabled = enabled,
        icon = if (active) MarmaladeIcons.Stop else MarmaladeIcons.Mic,
        size = MIC_SIZE,
        reach = RING_REACH,
        level = level,
        busy = phase == DictationPhase.LOADING || phase == DictationPhase.FINISHING,
        iconSize = 34.dp,
        discModifier = Modifier
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                stateDescription = stateText
            },
    )
}

/** Shown instead of the mic until a speech model is installed. */
@Composable
private fun NoModelCard(onOpenEngines: () -> Unit) {
    MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.dictate_no_model_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.dictate_no_model_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            // The screen's one accent CTA while there's no mic to press.
            // primaryContainer, like the Engines screen's main action: the
            // theme's dark primary is orange, which marmalade-design keeps
            // off dark surfaces.
            Button(
                onClick = onOpenEngines,
                modifier = Modifier.align(Alignment.End),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Text(stringResource(R.string.dictate_no_model_action))
            }
        }
    }
}

/** Why the app needs the mic, after the user said no. */
@Composable
private fun MicPermissionCard(blocked: Boolean, onAllow: () -> Unit) {
    MarmaladeCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.dictate_mic_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(if (blocked) R.string.dictate_mic_body_blocked else R.string.dictate_mic_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onAllow,
                modifier = Modifier.align(Alignment.End),
                // Toast default button: the mic below stays the accent.
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Text(stringResource(if (blocked) R.string.dictate_mic_open_settings else R.string.dictate_mic_allow))
            }
        }
    }
}

private fun DictationPhase.mascotState(): JarMascotState = when (this) {
    DictationPhase.IDLE -> JarMascotState.IDLE
    DictationPhase.LOADING, DictationPhase.FINISHING -> JarMascotState.THINKING
    DictationPhase.LISTENING, DictationPhase.HEARING -> JarMascotState.LISTENING
}

/** The status line's text; none while idle. */
@StringRes
private fun DictationPhase.statusRes(): Int? = when (this) {
    DictationPhase.IDLE -> null
    DictationPhase.LOADING -> R.string.dictate_status_loading
    DictationPhase.LISTENING -> R.string.dictate_status_listening
    DictationPhase.HEARING -> R.string.dictate_status_hearing
    DictationPhase.FINISHING -> R.string.dictate_status_finishing
}

@StringRes
private fun DictationPhase.buttonStateRes(): Int = when (this) {
    DictationPhase.IDLE -> R.string.dictate_state_idle
    DictationPhase.LOADING -> R.string.dictate_state_loading
    DictationPhase.LISTENING, DictationPhase.HEARING -> R.string.dictate_state_listening
    DictationPhase.FINISHING -> R.string.dictate_state_finishing
}

@StringRes
private fun DictationNotice.messageRes(): Int = when (this) {
    DictationNotice.NO_SPEECH -> R.string.dictate_no_speech
    DictationNotice.MIC_ERROR -> R.string.dictate_error_mic
    DictationNotice.MODEL_ERROR -> R.string.dictate_error_model
    DictationNotice.RECOGNITION_ERROR -> R.string.dictate_error_recognition
    DictationNotice.BUSY -> R.string.dictate_error_busy
    DictationNotice.TOO_SLOW -> R.string.dictate_too_slow
    DictationNotice.FILE_UNREADABLE -> R.string.dictate_file_unreadable
    DictationNotice.FILE_NO_AUDIO -> R.string.dictate_file_no_audio
    DictationNotice.FILE_NO_MODEL -> R.string.dictate_file_no_model
    DictationNotice.FILE_WHILE_DICTATING -> R.string.dictate_file_while_dictating
    DictationNotice.FILE_RUNNING -> R.string.dictate_file_running
    DictationNotice.FILE_TIME_LIMIT -> R.string.dictate_file_time_limit
    DictationNotice.FILE_CUT_SHORT -> R.string.dictate_file_cut_short
}

private fun Context.hasMicPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
