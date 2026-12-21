package app.marmalade.stt.recognizer

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.marmalade.stt.R
import app.marmalade.stt.textproc.spaceBetween
import app.marmalade.stt.ui.MarmaladeIcons
import app.marmalade.stt.ui.components.MarmaladeTextButton
import app.marmalade.stt.ui.components.MicDisc
import app.marmalade.stt.ui.components.MicLook
import app.marmalade.stt.ui.components.Talk
import app.marmalade.stt.ui.components.TalkLine
import app.marmalade.stt.ui.components.previewHeight
import app.marmalade.stt.ui.components.previewTextStyle
import app.marmalade.stt.ui.components.rememberAnnouncer
import app.marmalade.stt.ui.contentDirection
import app.marmalade.stt.ui.screen.languageNameInText
import app.marmalade.ui.theme.depth

/** The voice keyboard's mic size: the sheet is its twin (#242). */
private val MIC_SIZE = 72.dp
private val RING_REACH = 20.dp
private val SHEET_CORNER = 28.dp

/** The text area's height before any words: one line and a little air. */
private val TEXT_MIN_HEIGHT = 48.dp

/** The text area, for tests that measure it. */
internal const val SPOKEN_TEXT_TAG = "spokenText"

/**
 * The speech-input sheet: a card at the bottom of the screen over a scrim.
 * Tapping the scrim closes it, like any dialog.
 *
 * Laid out as the voice keyboard's twin (#242, Max's pick R1 after the K4
 * keyboard, #228): the words on top, then ✕ · mic · ✓, then the talk line
 * under the mic. No heading or status above the words: "Speak now" (or the
 * caller's prompt) is the empty text area's hint. A caller's prompt ("Which
 * contact?") stays in view once words come, on its own line above them.
 *
 * @param prompt the caller's `EXTRA_PROMPT`, not blank, shown instead of
 *   "Speak now"; null for none.
 * @param level mic level 0..1, read only in the draw phase.
 */
@Composable
fun RecognizeSpeechSheet(
    state: SheetState,
    prompt: String?,
    level: () -> Float,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    onLock: () -> Unit,
    onRetry: () -> Unit,
    onOpenApp: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val depth = MaterialTheme.depth
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(depth.scrim)
            // The scrim closes the sheet; TalkBack users have the Cancel button.
            // Hidden from TalkBack before the click, which would otherwise stay
            // an unlabelled full-screen button (semantics clear only what comes
            // after them, #242). Not focusable either: a keyboard user would Tab
            // onto an invisible stop whose Enter cancels the request (#68).
            .clearAndSetSemantics {}
            .focusProperties { canFocus = false }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onCancel,
            ),
    )
    // Drawn over the scrim. Only the card handles touches (a Surface swallows
    // them); taps elsewhere fall through to the scrim. Below the status bar,
    // for when the card fills the window.
    val paneTitle = prompt ?: stringResource(R.string.recognizer_speak_now)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars),
        contentAlignment = Alignment.BottomCenter,
    ) {
        // The library's sheet step over its scrim, as TTS's MarmaladeSheet
        // (#84), plus a hairline along the top edge: this popup floats over
        // other apps, and in dark mode its edge vanished over a dark app
        // dimmed to the same tone. The hairline follows the corners and fades
        // out where they turn down.
        val shape = RoundedCornerShape(topStart = SHEET_CORNER, topEnd = SHEET_CORNER)
        val corner = with(LocalDensity.current) { SHEET_CORNER.toPx() }
        val edge = Brush.verticalGradient(
            0f to depth.line2,
            1f to depth.line2.copy(alpha = 0f),
            startY = corner / 2,
            endY = corner,
        )
        Surface(
            shape = shape,
            color = depth.sheet,
            border = BorderStroke(1.dp, edge),
            // A pane title tells TalkBack what this dialog-like card is (#68).
            modifier = Modifier
                .fillMaxWidth()
                .semantics { this.paneTitle = paneTitle },
        ) {
            // Scrolls when it doesn't fit (landscape, 200 % font, a long
            // prompt), so the keys can't end up off the screen (#68).
            Column(
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.phase == SheetPhase.PROBLEM) {
                    ProblemBody(state, onCancel, onRetry, onOpenApp, onOpenSettings)
                } else {
                    ListeningBody(state, prompt, level, onCancel, onDone, onLock)
                }
            }
        }
    }
}

@Composable
private fun ListeningBody(
    state: SheetState,
    prompt: String?,
    level: () -> Float,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    onLock: () -> Unit,
) {
    val empty = state.settled.isEmpty() && state.partial.isEmpty()
    // The caller's prompt is the empty text area's hint. Once words come (or
    // locked, or finishing) it moves above them, so the question stays in view.
    val promptAbove = prompt != null && (!empty || state.locked || state.phase == SheetPhase.FINISHING)
    if (prompt != null && promptAbove) PromptLine(prompt)
    val hint = when {
        promptAbove -> ""
        // Done was pressed (or the request ended) before any words: nothing more will be heard.
        state.phase == SheetPhase.FINISHING -> ""
        else -> prompt ?: stringResource(R.string.recognizer_speak_now)
    }
    SpokenText(state, hint, hintIsPrompt = prompt != null)
    Spacer(Modifier.height(8.dp))
    // A Box, not a weighted Row, as on the keyboard: the mic stays centred
    // and the side keys sit at the edges over its decorative halo. Declared
    // ✕, mic, ✓ for the Tab order; the side keys' zIndex keeps them drawn
    // over the halo.
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.align(Alignment.CenterStart).zIndex(1f)) {
            SideKey(Icons.Filled.Close, stringResource(R.string.recognizer_cancel), onClick = onCancel)
        }
        MicButton(state, level, onTap = onDone, onLongPress = onLock)
        Box(Modifier.align(Alignment.CenterEnd).zIndex(1f)) {
            SideKey(
                Icons.Filled.Check,
                stringResource(R.string.recognizer_done),
                onClick = onDone,
                enabled = state.phase != SheetPhase.FINISHING,
            )
        }
    }
    TalkLine(state.talk(), Modifier.padding(top = 2.dp, bottom = 4.dp))
}

/**
 * The caller's prompt once words have come: a small line of its own above
 * them, wrapped in full (never capped or scrolled), in its own language.
 */
@Composable
private fun PromptLine(prompt: String) {
    Text(
        text = prompt,
        style = MaterialTheme.typography.bodyMedium.contentDirection(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, bottom = 4.dp),
    )
}

/**
 * The words so far, in the keyboard preview's text: the finished ones
 * ([SheetState.settled], kept while locked) upright in the ink, the
 * utterance still being heard in muted italics, spaced as the text
 * pipeline joins utterances (none between Chinese or Japanese ones). Before
 * any words, the [hint] ("" for none); [hintIsPrompt]: it is the caller's
 * prompt, in its own language. Grows from one line to five (three in
 * landscape, [previewHeight]), then scrolls: reverse scrolling keeps the
 * newest words in view, where an ellipsis would freeze it at the start
 * (#68). A long hint shows from its start instead, wrapped in full, and
 * scrolls from the top. The sheet sits over a dimmed app, so growing moves
 * nothing else.
 */
@Composable
private fun SpokenText(state: SheetState, hint: String, hintIsPrompt: Boolean) {
    val style = previewTextStyle()
    val colors = MaterialTheme.colorScheme
    val settled = state.settled
    val partial = state.partial
    val empty = settled.isEmpty() && partial.isEmpty()
    val text: AnnotatedString = if (empty) {
        AnnotatedString(hint)
    } else {
        buildAnnotatedString {
            if (settled.isNotEmpty()) withStyle(SpanStyle(color = colors.onSurface)) { append(settled) }
            if (partial.isNotEmpty()) {
                if (spaceBetween(settled, partial)) append(" ")
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(partial) }
            }
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .heightIn(min = TEXT_MIN_HEIGHT)
            .testTag(SPOKEN_TEXT_TAG),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            // The words, and a caller's prompt, are in whatever language they are in.
            style = if (empty && !hintIsPrompt) style else style.contentDirection(),
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            // The words scroll from the end, so the newest stay in view; the
            // hint (a caller's prompt may be long) from its start, where it is read.
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = previewHeight(style))
                .verticalScroll(rememberScrollState(), reverseScrolling = !empty),
        )
    }
}

@Composable
private fun ProblemBody(
    state: SheetState,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onOpenApp: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val problem = state.problem
    // The message replaces the listening body, so it is a new node, which a
    // live region wouldn't announce: it is spoken once when it appears (#68).
    val message = when (problem) {
        // The caller's language, named in the UI's language (#90).
        SheetProblem.LANGUAGE_UNAVAILABLE, SheetProblem.LANGUAGE_NOT_SUPPORTED ->
            stringResource(problem.messageRes(), languageNameInText(state.language.orEmpty()))
        else -> stringResource(problem.messageRes())
    }
    val announce = rememberAnnouncer()
    LaunchedEffect(message) { announce(message) }
    Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp)) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(20.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            MarmaladeTextButton(onClick = onCancel) { Text(stringResource(R.string.recognizer_cancel)) }
            when {
                problem == SheetProblem.NO_MODEL || problem == SheetProblem.LANGUAGE_UNAVAILABLE ->
                    AccentButton(onClick = onOpenApp, textRes = R.string.recognizer_open_app)
                problem == SheetProblem.MIC_BLOCKED ->
                    AccentButton(onClick = onOpenSettings, textRes = R.string.recognizer_open_settings)
                problem?.canRetry == true ->
                    AccentButton(onClick = onRetry, textRes = R.string.recognizer_try_again)
            }
        }
    }
}

/**
 * A problem's main action. primaryContainer, like the Dictate screen's CTA:
 * the theme's dark primary is orange, which marmalade-design keeps off dark
 * surfaces, and the tonal default (secondaryContainer) vanishes on the cream
 * light surface.
 */
@Composable
private fun AccentButton(onClick: () -> Unit, @StringRes textRes: Int) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Text(stringResource(textRes))
    }
}

/**
 * ✕ (Cancel) or ✓ (Done): a bare 48 dp glyph in the quiet ink, as the voice
 * keyboard's side keys (#228). [enabled] false is Material's disabled look.
 */
@Composable
private fun SideKey(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
    ) {
        Icon(icon, contentDescription = label)
    }
}

/**
 * The mic ([MicDisc], shared with the Dictate screen's and the voice
 * keyboard's): the accent ring and a halo that grows with the input level
 * while it listens; the busy ring while loading or finishing. While a
 * request runs it shows the stop square, as the keyboard's: a tap does what
 * Done does. Pressing and holding locks listening (#43,
 * [SheetState.canLock]), so the request doesn't end at the first pause;
 * locked, it shows the lock. Disabled (the neutral pair) while finishing.
 */
@OptIn(ExperimentalFoundationApi::class) // combinedClickable (press-and-hold)
@Composable
private fun MicButton(state: SheetState, level: () -> Float, onTap: () -> Unit, onLongPress: () -> Unit) {
    val phase = state.phase
    val enabled = phase != SheetPhase.FINISHING
    val description = stringResource(R.string.recognizer_mic_stop)
    // A state per phase, as the Dictate mic: "Stop listening" alone is
    // misleading while the model is still loading (#68).
    val stateText = stringResource(if (state.locked) R.string.lock_state else phase.buttonStateRes())
    val lockLabel = if (state.canLock) stringResource(R.string.lock_action) else null
    MicDisc(
        look = if (phase == SheetPhase.LISTENING || phase == SheetPhase.HEARING) MicLook.LIVE else MicLook.IDLE,
        enabled = enabled,
        icon = when {
            state.locked -> Icons.Filled.Lock
            enabled -> MarmaladeIcons.Stop
            else -> MarmaladeIcons.Mic
        },
        size = MIC_SIZE,
        reach = RING_REACH,
        level = level,
        busy = phase == SheetPhase.LOADING || phase == SheetPhase.FINISHING,
        discModifier = Modifier
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onLongClickLabel = lockLabel,
                onLongClick = if (state.canLock) onLongPress else null,
                onClick = onTap,
            )
            .semantics {
                contentDescription = description
                stateDescription = stateText
            },
    )
}

/**
 * What the talk line says ([TalkLine], the keyboard's words): the status,
 * then, while it listens, "Stops when you're done": a request from another
 * app always ends on its own (other apps never get Tap to stop,
 * `SpeechPrefs.APPS_ENDS`, #41), and a tap on the mic ends it at once too.
 * Locked: "Locked: tap to stop". Null for a problem, which has its own
 * message.
 */
internal fun SheetState.talk(): Talk? = when {
    locked && phase != SheetPhase.PROBLEM -> Talk(R.string.lock_status)
    else -> when (phase) {
        SheetPhase.LOADING -> Talk(R.string.ime_status_loading)
        SheetPhase.LISTENING -> Talk(R.string.ime_status_listening, R.string.ime_hint_auto_stop)
        SheetPhase.HEARING -> Talk(R.string.ime_status_hearing, R.string.ime_hint_auto_stop)
        SheetPhase.FINISHING -> Talk(R.string.ime_status_finishing)
        SheetPhase.PROBLEM -> null
    }
}

/** The mic's TalkBack state, in the Dictate mic's words. */
@StringRes
private fun SheetPhase.buttonStateRes(): Int = when (this) {
    SheetPhase.LOADING -> R.string.dictate_state_loading
    SheetPhase.LISTENING, SheetPhase.HEARING -> R.string.dictate_state_listening
    SheetPhase.FINISHING -> R.string.dictate_state_finishing
    SheetPhase.PROBLEM -> R.string.dictate_state_idle // no mic is shown then
}

@StringRes
private fun SheetProblem?.messageRes(): Int = when (this) {
    SheetProblem.NO_SPEECH, null -> R.string.dictate_no_speech
    SheetProblem.NO_MODEL -> R.string.recognizer_no_model
    SheetProblem.MODEL_LOAD_ERROR -> R.string.dictate_error_model
    SheetProblem.MIC_BLOCKED -> R.string.recognizer_mic_blocked
    SheetProblem.MIC_ERROR -> R.string.dictate_error_mic
    SheetProblem.RECOGNITION_ERROR -> R.string.dictate_error_recognition
    SheetProblem.BUSY -> R.string.dictate_error_busy
    SheetProblem.LANGUAGE_UNAVAILABLE -> R.string.recognizer_language_unavailable
    SheetProblem.LANGUAGE_NOT_SUPPORTED -> R.string.recognizer_language_not_supported
}
