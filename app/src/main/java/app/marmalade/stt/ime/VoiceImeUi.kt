package app.marmalade.stt.ime

import android.os.Build
import android.view.WindowManager
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.marmalade.stt.R
import app.marmalade.stt.speech.HeadsetKey
import app.marmalade.stt.ui.MarmaladeIcons
import app.marmalade.stt.ui.components.MicDisc
import app.marmalade.stt.ui.components.MicLook
import app.marmalade.stt.ui.components.Talk
import app.marmalade.stt.ui.components.TalkLine
import app.marmalade.stt.ui.components.previewHeight
import app.marmalade.stt.ui.components.previewTextStyle
import app.marmalade.stt.ui.components.rememberAnnouncer
import app.marmalade.stt.ui.contentDirection
import app.marmalade.stt.ui.screen.DictationNotice
import app.marmalade.stt.ui.theme.Appearance
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import app.marmalade.stt.ui.theme.accent
import app.marmalade.ui.theme.MarmaladeMotion
import app.marmalade.ui.theme.depth
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val MIC_SIZE = 72.dp

/** How long a new panel takes the navigation bar's height from the screen: Compose hears of it within 0.1 s. */
private const val FIRST_LAYOUT_MS = 1_000L

/** Extra ring radius at full input level, beyond the mic button's edge. */
private val RING_REACH = 20.dp

/** The partial area's vertical padding, inside [bodyHeight]. */
private val BODY_PADDING = 8.dp

/**
 * The partial area's height: five lines of the partial at any font scale
 * (#135), 128.5 dp at 100 %; three on a phone in landscape ([previewHeight]).
 * A blocker message and its button take the same room, so the panel keeps
 * its height.
 */
@Composable
private fun bodyHeight(): Dp = previewHeight(previewTextStyle()) + BODY_PADDING * 2

/**
 * The voice keyboard panel (#228, Max's pick K4, after the Marmalade
 * Assistant): the live partial, then Back to keyboard (and the headset mic
 * key while a headset offers a mic, #246) · mic · delete · Done, then the
 * talk line under the mic. One key family: the mic is the shared [MicDisc]
 * (neutral until it listens), the side keys bare glyphs in the quiet ink.
 * About as tall as a keyboard. [level] is read only in the draw phase.
 */
@Composable
fun VoiceImePanel(
    state: VoiceImeState,
    appearance: Appearance,
    level: () -> Float,
    onCancel: () -> Unit,
    onMic: () -> Unit,
    onMicDown: () -> Unit,
    onMicTapUp: () -> Unit,
    onMicHold: () -> Unit,
    onMicRelease: () -> Unit,
    onMicLock: () -> Unit,
    onDone: () -> Unit,
    onAllowMic: () -> Unit,
    onOpenApp: () -> Unit,
    onDelete: () -> Unit,
    onHeadset: () -> Unit = {},
) {
    MarmaladeSttTheme(appearance) {
        // A hairline along the top sets the panel off the app above it (#84).
        // No bar shadow: the IME window ends at the panel's top edge, and its
        // frame clips anything drawn above it.
        val line = MaterialTheme.depth.line
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .drawWithContent {
                    drawContent()
                    val stroke = 1.dp.toPx()
                    drawLine(line, Offset(0f, stroke / 2), Offset(size.width, stroke / 2), stroke)
                },
        ) {
            Column(
                modifier = Modifier
                    .windowInsetsPadding(navigationBarFromTheStart())
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val blocker = state.blocker
                if (blocker != null) {
                    BlockerMessage(blocker = blocker, onAllowMic = onAllowMic, onOpenApp = onOpenApp)
                } else {
                    PartialText(state)
                }
                // A Box, not a weighted Row: the mic stays centred, and the side
                // keys sit at the edges over the mic's decorative halo, so Delete
                // and Done keep their 48 dp on a narrow screen (a large Display
                // size) instead of being squeezed. Declared in visual order, for
                // Tab and the d-pad; zIndex keeps the side keys drawn over the halo.
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    // The headset mic key (#246, Max's placement A) beside Back to keyboard: two
                    // keys each side, and nothing moves when it comes or goes.
                    Row(
                        modifier = Modifier.align(Alignment.CenterStart).zIndex(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SideKey(MarmaladeIcons.Keyboard, stringResource(R.string.ime_cancel), onClick = onCancel)
                        if (state.headset != HeadsetKey.HIDDEN) {
                            HeadsetMicKey(on = state.headset == HeadsetKey.ON, onClick = onHeadset)
                        }
                    }
                    MicButton(
                        state = state,
                        level = level,
                        actions = MicActions(
                            onClick = onMic,
                            onDown = onMicDown,
                            onTapUp = onMicTapUp,
                            onHold = onMicHold,
                            onRelease = onMicRelease,
                            onLock = onMicLock,
                        ),
                    )
                    // Delete and Done touch (their 48 dp targets side by side): on a
                    // 320 dp screen that keeps ~8 dp between the held mic (×1.12) and
                    // Delete's target, so a missed push-to-talk hold isn't a held delete.
                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd).zIndex(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DeleteKey(enabled = state.partial.isEmpty(), onDelete = onDelete)
                        SideKey(Icons.Filled.Check, stringResource(R.string.ime_done), onClick = onDone)
                    }
                }
                // The headset went mid-session (#246): TalkBack hears it once (it reads only the talk
                // line's first part), and the line leads with it for a few seconds, which push to
                // talk and the lock need (their own line fills the first part).
                val switched = stringResource(R.string.ime_switched_to_phone_mic)
                val announce = rememberAnnouncer()
                var switchFresh by remember { mutableStateOf(false) }
                LaunchedEffect(state.micFellBack) {
                    switchFresh = state.micFellBack
                    if (state.micFellBack) {
                        announce(switched)
                        delay(SWITCH_NOTICE_MS)
                        switchFresh = false
                    }
                }
                TalkLine(state.talk(switchFresh), Modifier.padding(top = 2.dp, bottom = 4.dp))
            }
        }
    }
}

/**
 * The navigation bar's insets, right from the panel's first layout (#322). Compose
 * starts at 0 and hears of the bar a moment later, so the panel grew by the bar's
 * height while the keyboard was opening, and Android sometimes left it where it
 * was: its last line under the bar. So for the first second the bar's height comes
 * from the screen, also over an app that hides the bar (it returns with the
 * keyboard); then only Compose's value counts, so no empty strip can stay.
 *
 * The bottom only: Android keeps the keyboard's window clear of a bar at the side,
 * and before Android 15 of one at the bottom too, where Compose rightly stays at 0.
 */
@Composable
private fun navigationBarFromTheStart(): WindowInsets {
    val heard = WindowInsets.navigationBars
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return heard
    val context = LocalContext.current
    var first by remember {
        val bar = context.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(android.view.WindowInsets.Type.navigationBars())
        mutableStateOf<WindowInsets?>(WindowInsets(bottom = bar.bottom))
    }
    LaunchedEffect(Unit) {
        delay(FIRST_LAYOUT_MS)
        first = null
    }
    return first?.union(heard) ?: heard
}

/**
 * A side key (#228): a bare 48 dp glyph in the quiet ink, as the Marmalade
 * Assistant's side controls; the mic is the row's only disc. [enabled] false
 * is Material's disabled look.
 */
@Composable
private fun SideKey(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
    ) {
        Icon(icon, contentDescription = label)
    }
}

/**
 * The headset mic key (#246, GitHub #41): shown only while a connected device
 * offers a mic. A switch: [on] uses the headset's mic, off the phone's (the
 * default), and a tap flips it (remembered). Off is the plain Bluetooth glyph
 * in the side keys' quiet ink; on is the connected glyph (a dot either side,
 * so it reads by shape too) in toast ink in light mode and the mic's toast in
 * dark mode: `accent.ink` is the orange primary in Marmalade dark, which
 * stays off dark surfaces. TalkBack: "Headset mic, switch, on".
 */
@Composable
private fun HeadsetMicKey(on: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.accent
    val tint = when {
        !on -> MaterialTheme.colorScheme.onSurfaceVariant
        MaterialTheme.depth.isDark -> accent.mic
        else -> accent.ink
    }
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(40.dp)
            .clip(CircleShape)
            .toggleable(
                value = on,
                role = Role.Switch,
                onValueChange = { onClick() },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (on) MarmaladeIcons.BluetoothConnected else MarmaladeIcons.Bluetooth,
            contentDescription = stringResource(R.string.ime_headset_mic),
            tint = tint,
        )
    }
}

/**
 * Deletes the word before the cursor (#168, [ImeTextWriter.deleteWord]), as
 * a [SideKey]. A tap deletes one word; held, it deletes one after the hold
 * threshold ([holdThresholdMs]: half a second, or the phone's touch & hold
 * delay if that is longer, as the mic's push to talk) and then three a
 * second ([DELETE_REPEAT_MS], Max's pick on #168) until let go, and letting
 * go adds none. Disabled while a partial shows: that utterance isn't in the
 * text yet, and the words before it aren't what the user is looking at.
 *
 * The repeat follows the press interactions themselves, not recomposition,
 * so it stops with the click that ends the hold and a cancelled hold can't
 * swallow the next tap. It also stops for good when the key turns disabled
 * mid-hold (a partial arrived) and when the panel stops (input finished:
 * ON_STOP), whatever Compose emits then. TalkBack's double-tap is a click
 * without a press.
 */
@Composable
private fun DeleteKey(enabled: Boolean, onDelete: () -> Unit) {
    val delete by rememberUpdatedState(onDelete)
    val isEnabled by rememberUpdatedState(enabled)
    val holdMs by rememberUpdatedState(holdThresholdMs(LocalViewConfiguration.current.longPressTimeoutMillis))
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val interactions = remember { MutableInteractionSource() }
    val hold = remember { HeldDelete() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { hold.stop() }
    LaunchedEffect(interactions) {
        interactions.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    hold.repeat?.cancel()
                    hold.repeated = false
                    hold.repeat = launch {
                        delay(holdMs)
                        while (isEnabled && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            hold.repeated = true
                            delete()
                            delay(DELETE_REPEAT_MS)
                        }
                    }
                }
                is PressInteraction.Release -> hold.repeat?.cancel()
                is PressInteraction.Cancel -> hold.stop()
            }
        }
    }
    SideKey(
        icon = MarmaladeIcons.Backspace,
        label = stringResource(R.string.ime_delete_word),
        onClick = {
            hold.repeat?.cancel()
            // The hold already deleted: the click that ends it doesn't delete again.
            if (hold.repeated) hold.repeated = false else delete()
        },
        enabled = enabled,
        interactionSource = interactions,
    )
}

/** A held delete key's repeat; main thread only. */
private class HeldDelete {
    var repeat: Job? = null
    var repeated = false

    /** The hold ended without its click (cancelled, the panel stopped): the next click deletes. */
    fun stop() {
        repeat?.cancel()
        repeated = false
    }
}

/** Three words a second while the delete key is held (Max's "slower, 3 wps" on #168). */
private const val DELETE_REPEAT_MS = 333L

/** How long "Switched to the phone mic" leads the talk line in push to talk and the lock (#246). */
internal const val SWITCH_NOTICE_MS = 4_000L

/**
 * What the talk line says for this state; null while a blocker shows.
 * [switchFresh]: the session left the headset in the last few seconds
 * ([SWITCH_NOTICE_MS]).
 */
internal fun VoiceImeState.talk(switchFresh: Boolean = false): Talk? {
    val active = phase.isActive
    // Until the first session has read the end of speech, no hint rather than a wrong one.
    val stopHint = when {
        // The headset went (or failed) mid-session (#246): say so for the rest of it, in the hint's place.
        micFellBack -> R.string.ime_switched_to_phone_mic
        !endKnown -> null
        autoStop -> R.string.ime_hint_auto_stop
        else -> R.string.ime_hint_tap_stop
    }
    return when {
        blocker != null -> null
        // Push to talk and the lock keep their own line, with the headset's switch beside it (it drops
        // when it doesn't fit) and leading it for its first few seconds.
        (held || locked) && active && micFellBack && switchFresh -> Talk(R.string.ime_switched_to_phone_mic)
        held && active -> Talk(R.string.ime_held_state, R.string.ime_switched_to_phone_mic.takeIf { micFellBack })
        locked && active -> Talk(R.string.lock_status, R.string.ime_switched_to_phone_mic.takeIf { micFellBack })
        !active && notice != null -> Talk(notice.messageRes(), strong = false)
        else -> when (phase) {
            VoiceImePhase.IDLE -> Talk(R.string.ime_talk_paused, R.string.ime_hint_tap_or_hold)
            VoiceImePhase.LOADING -> Talk(R.string.ime_status_loading)
            VoiceImePhase.LISTENING -> Talk(R.string.ime_status_listening, stopHint)
            VoiceImePhase.HEARING -> Talk(R.string.ime_status_hearing, stopHint)
            VoiceImePhase.FINISHING -> Talk(R.string.ime_status_finishing)
        }
    }
}

/**
 * The live partial in muted italics, or "Speak now" while the mic waits.
 * Long partials scroll: reverse scrolling keeps the newest words in view.
 * The box holds five lines at any font scale ([bodyHeight]; three before
 * #135, font-aware since #68). Its height doesn't follow the text, so the
 * panel never changes height as a partial grows, comes or goes: no jump of
 * the mic row or the app above it. Fixed rather than growing from three to
 * five: five lines make the panel 286 dp at 100 % (#228), still lower than AOSP's
 * keyboard (298 dp), so the extra height costs little.
 *
 * The hint and the partial fade in and out rather than pop (#84); a partial
 * growing word by word just updates in place.
 */
@Composable
private fun PartialText(state: VoiceImeState) {
    val hint = state.partial.isEmpty()
    val style = previewTextStyle()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(bodyHeight())
            .padding(vertical = BODY_PADDING),
        contentAlignment = Alignment.Center,
    ) {
        val shown = when {
            !hint -> PartialShown(PartialKind.PARTIAL, state.partial)
            state.phase == VoiceImePhase.LISTENING -> PartialShown(PartialKind.HINT, "")
            else -> PartialShown(PartialKind.NONE, "")
        }
        AnimatedContent(
            targetState = shown,
            // Keyed on the kind: a new partial is the same content, recomposed
            // in place. The partial on its way out keeps its last words.
            contentKey = { it.kind },
            contentAlignment = Alignment.Center,
            transitionSpec = { (MarmaladeMotion.fadeEnter togetherWith MarmaladeMotion.fadeExit) using null },
            label = "imePartial",
        ) { content ->
            if (content.kind == PartialKind.NONE) return@AnimatedContent
            val isHint = content.kind == PartialKind.HINT
            Text(
                text = if (isHint) stringResource(R.string.ime_speak_now) else content.text,
                style = if (isHint) style else style.contentDirection(),
                fontStyle = if (isHint) FontStyle.Normal else FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState(), reverseScrolling = true),
            )
        }
    }
}

/**
 * Why the keyboard can't listen, with the one action that fixes it. The
 * message takes the preview's place (the talk line goes blank), so it is a
 * new node, which a live region wouldn't announce: it is spoken once when it
 * appears instead (#68).
 */
@Composable
private fun BlockerMessage(blocker: VoiceImeBlocker, onAllowMic: () -> Unit, onOpenApp: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = bodyHeight()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        val (message, action, onClick) = when (blocker) {
            VoiceImeBlocker.NO_MIC_PERMISSION -> Triple(R.string.ime_mic_needed, R.string.ime_mic_allow, onAllowMic)
            VoiceImeBlocker.NO_MODEL -> Triple(R.string.ime_no_model, R.string.ime_open_app, onOpenApp)
        }
        val messageText = stringResource(message)
        val announce = rememberAnnouncer()
        LaunchedEffect(messageText) { announce(messageText) }
        Text(
            text = messageText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        // primaryContainer: the theme's dark primary is orange, which
        // marmalade-design keeps off dark surfaces.
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        ) {
            Text(stringResource(action))
        }
    }
}

/**
 * What the mic does. A finger's touch goes to [onDown], then [onTapUp] if it
 * lifts before the hold threshold ([holdThresholdMs]), else [onHold] at the
 * threshold and [onRelease] when it lets go (push to talk, #132). [onClick] is
 * the click without a finger: a hardware key, TalkBack's double-tap, Switch
 * Access. [onLock] is the long-press accessibility action (#43).
 */
@Immutable
data class MicActions(
    val onClick: () -> Unit,
    val onDown: () -> Unit,
    val onTapUp: () -> Unit,
    val onHold: () -> Unit,
    val onRelease: () -> Unit,
    val onLock: () -> Unit,
)

/**
 * How long a finger stays on the mic before it is a hold (#132): Max's
 * half second, or the phone's touch-and-hold delay when that is longer
 * (Settings → Accessibility → Touch & hold delay; 400 ms by default, longer
 * for people who need more time), so a slow tap isn't taken for a hold.
 */
fun holdThresholdMs(longPressTimeoutMs: Long): Long = maxOf(HOLD_MIN_MS, longPressTimeoutMs)

private const val HOLD_MIN_MS = 500L

/** How much the mic grows while held (#132). */
private const val HELD_SCALE = 1.12f

/**
 * Pause/resume: the shared [MicDisc] (#228), as the Dictate screen's and the
 * speech sheet's mic. Neutral while paused; the accent ring and a halo that
 * grows with the input level while it listens; filled with the accent while
 * a finger holds it; the busy ring while loading or finishing.
 *
 * Touch (#132): a tap is the mic tap; a hold past [holdThresholdMs] is push
 * to talk, and while held the mic grows and shows the mic icon (letting go
 * stops, it doesn't pause). The finger's gesture is read in the Initial pass
 * ahead of `clickable`, which keeps the ripple, the role, focus and hardware
 * keys; the finger's lift is consumed, so `clickable` never also clicks for
 * it. Accessibility: the click action is the tap. The long-press action is
 * "Lock listening" while [VoiceImeState.canLock] (#43): a TalkBack or Switch
 * Access user who can't hold gets listening that lasts until the next tap.
 * TalkBack's double-tap-and-hold either passes the hold through as a touch
 * (push to talk) or runs that action, depending on the version. Locked, it
 * shows a lock.
 */
@Composable
private fun MicButton(state: VoiceImeState, level: () -> Float, actions: MicActions) {
    val phase = state.phase
    val clickable = state.blocker == null && phase != VoiceImePhase.FINISHING
    val active = phase.isActive
    val locked = state.locked && active
    val held = state.held && active
    val scale by animateFloatAsState(if (held) HELD_SCALE else 1f, label = "micHeld")

    val description = stringResource(if (active) R.string.ime_pause else R.string.ime_resume)
    // A state per phase, as the Dictate mic: "Pause listening" alone is
    // misleading while the model is still loading (#68).
    val stateText = stringResource(
        when {
            held -> R.string.ime_held_state
            locked -> R.string.lock_state
            else -> phase.buttonStateRes()
        },
    )
    val canLock = clickable && state.canLock
    val lockLabel = stringResource(R.string.lock_action)
    val holdMs = holdThresholdMs(LocalViewConfiguration.current.longPressTimeoutMillis)
    val currentActions by rememberUpdatedState(actions)
    val enabled by rememberUpdatedState(clickable)

    MicDisc(
        look = when {
            held -> MicLook.HELD
            phase == VoiceImePhase.LISTENING || phase == VoiceImePhase.HEARING -> MicLook.LIVE
            else -> MicLook.IDLE
        },
        enabled = clickable,
        icon = when {
            held -> MarmaladeIcons.Mic
            locked -> Icons.Filled.Lock
            active -> MarmaladeIcons.Stop
            else -> MarmaladeIcons.Mic
        },
        size = MIC_SIZE,
        reach = RING_REACH,
        level = level,
        busy = phase == VoiceImePhase.LOADING || phase == VoiceImePhase.FINISHING,
        scale = scale,
        discModifier = Modifier
            .pointerInput(holdMs) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!enabled) return@awaitEachGesture
                    currentActions.onDown()
                    var lift: PointerInputChange? = null
                    val beforeHold = withTimeoutOrNull(holdMs) { lift = awaitLift(down.id) } != null
                    if (beforeHold) {
                        // A tap only when the finger lifts on the key, as clickable's: a press
                        // the system cancelled (its lift comes consumed) or one slid off the key
                        // does nothing more.
                        val change = lift
                        if (change != null && !change.isConsumed && !change.isOutOfBounds(size, extendedTouchPadding)) {
                            change.consume()
                            currentActions.onTapUp()
                        } else {
                            change?.consume()
                        }
                        return@awaitEachGesture
                    }
                    currentActions.onHold()
                    try {
                        awaitLift(down.id)?.consume()
                    } finally {
                        // Lifted, cancelled, or the panel went away mid-hold.
                        currentActions.onRelease()
                    }
                }
            }
            .clickable(enabled = clickable, role = Role.Button, onClick = actions.onClick)
            .semantics {
                contentDescription = description
                stateDescription = stateText
                if (canLock) {
                    onLongClick(label = lockLabel) {
                        currentActions.onLock()
                        true
                    }
                }
            },
    )
}

/**
 * Waits, in the Initial pass, until pointer [id] lifts, and returns its
 * change; null if the pointer goes missing. A cancelled gesture comes as a
 * lift that is already consumed. Moving off the mic doesn't end a hold.
 */
private suspend fun AwaitPointerEventScope.awaitLift(id: PointerId): PointerInputChange? {
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == id } ?: return null
        if (!change.pressed) return change
    }
}

private enum class PartialKind { NONE, HINT, PARTIAL }

private data class PartialShown(val kind: PartialKind, val text: String)

/** The mic's TalkBack state, in the Dictate mic's words. */
@StringRes
private fun VoiceImePhase.buttonStateRes(): Int = when (this) {
    VoiceImePhase.IDLE -> R.string.dictate_state_idle
    VoiceImePhase.LOADING -> R.string.dictate_state_loading
    VoiceImePhase.LISTENING, VoiceImePhase.HEARING -> R.string.dictate_state_listening
    VoiceImePhase.FINISHING -> R.string.dictate_state_finishing
}

@StringRes
private fun DictationNotice.messageRes(): Int = when (this) {
    DictationNotice.NO_SPEECH -> R.string.dictate_no_speech
    DictationNotice.MIC_ERROR -> R.string.dictate_error_mic
    DictationNotice.MODEL_ERROR -> R.string.dictate_error_model
    DictationNotice.RECOGNITION_ERROR -> R.string.dictate_error_recognition
    DictationNotice.BUSY -> R.string.dictate_error_busy
    DictationNotice.TOO_SLOW -> R.string.dictate_too_slow
    // An audio file's (#137): only the Dictate screen transcribes files, so the keyboard never shows these.
    DictationNotice.FILE_UNREADABLE -> R.string.dictate_file_unreadable
    DictationNotice.FILE_NO_AUDIO -> R.string.dictate_file_no_audio
    DictationNotice.FILE_NO_MODEL -> R.string.dictate_file_no_model
    DictationNotice.FILE_WHILE_DICTATING -> R.string.dictate_file_while_dictating
    DictationNotice.FILE_RUNNING -> R.string.dictate_file_running
    DictationNotice.FILE_TIME_LIMIT -> R.string.dictate_file_time_limit
    DictationNotice.FILE_CUT_SHORT -> R.string.dictate_file_cut_short
}
