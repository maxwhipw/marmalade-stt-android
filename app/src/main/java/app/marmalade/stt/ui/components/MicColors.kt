package app.marmalade.stt.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import app.marmalade.stt.ui.theme.accent
import app.marmalade.ui.theme.depth
import kotlinx.coroutines.flow.collectLatest

/** How a mic button looks: waiting ([IDLE]), listening ([LIVE]) or held for push to talk ([HELD]). */
enum class MicLook { IDLE, LIVE, HELD }

/**
 * A mic button's colours: its [container] fill and [content] icon, the even
 * [edge] that sets an idle disc off the page ([Color.Unspecified] for none),
 * the [ring] drawn round it while it listens, and the level [halo] behind it.
 */
@Immutable
data class MicColors(val container: Color, val content: Color, val edge: Color, val ring: Color, val halo: Color)

/**
 * Colours for the three mic buttons (Dictate screen, voice keyboard, speech
 * sheet), kept in one place so they look alike (#228, Max's pick K4, after
 * the Marmalade Assistant's talk button). The disc is a neutral raised
 * surface with an ink mic until it listens; listening adds a ring in the
 * preset's mic accent ([app.marmalade.stt.ui.theme.AccentColors.mic]: orange
 * in light mode, toast in Marmalade's dark mode, never an orange disc on the
 * stone page, #68); a finger holding it (push to talk, #132) fills it with
 * that accent. So the one colour on the button means "listening".
 *
 * The idle disc's edge is the hairline the cards use, or High contrast's
 * 3:1 control edge ([app.marmalade.stt.ui.theme.AccentColors.micEdge]).
 * Disabled (finishing, or blocked) is the neutral M3 pair, with no ring.
 * The halo is decorative (the status line and the button's state say the
 * same in words).
 */
@Composable
fun micColors(enabled: Boolean, look: MicLook): MicColors {
    val colors = MaterialTheme.colorScheme
    val accent = MaterialTheme.accent
    val halo = accent.mic.copy(alpha = 0.22f)
    if (!enabled) {
        return MicColors(colors.onSurface.copy(alpha = 0.12f), colors.onSurface.copy(alpha = 0.38f), Color.Unspecified, Color.Unspecified, halo)
    }
    return when (look) {
        MicLook.IDLE -> MicColors(
            container = colors.surfaceContainerHighest,
            content = colors.onSurface,
            edge = accent.micEdge.takeOrElse { MaterialTheme.depth.line2 },
            ring = Color.Unspecified,
            halo = halo,
        )
        MicLook.LIVE -> MicColors(colors.surfaceContainerHighest, colors.onSurface, Color.Unspecified, accent.mic, halo)
        MicLook.HELD -> MicColors(accent.mic, accent.onMic, Color.Unspecified, Color.Unspecified, halo)
    }
}

/**
 * The mic level 0..1 for the ring, eased with a spring. With "Remove
 * animations" on (the animator duration scale is 0, read live as
 * [JarMascot] does) it stays at 0, so the ring doesn't pulse ten times a
 * second (#68). Read `.value` only in the draw phase.
 */
@Composable
fun rememberMicMeter(level: () -> Float): Animatable<Float, AnimationVector1D> {
    val meter = remember { Animatable(0f) }
    LaunchedEffect(meter) {
        val motion = coroutineContext[MotionDurationScale]
        snapshotFlow(level).collectLatest {
            if (motion?.scaleFactor == 0f) {
                meter.snapTo(0f)
            } else {
                meter.animateTo(it, spring(stiffness = Spring.StiffnessMediumLow))
            }
        }
    }
    return meter
}
