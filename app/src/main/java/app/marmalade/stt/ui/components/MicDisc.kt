package app.marmalade.stt.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.marmalade.stt.ui.theme.accent

/** The live ring's width, drawn just outside the disc. */
private val RING_WIDTH = 3.dp

/** The busy ring's gap outside the disc. */
private val SPINNER_GAP = 5.dp

/**
 * The mic button the Dictate screen, the voice keyboard and the speech sheet
 * share (#228): a [size] disc in [micColors] for [look], with the live ring
 * round it and the level halo behind, which reaches [reach] past the disc at
 * full input level ([rememberMicMeter]; read only in the draw phase, so its
 * ten updates a second redraw the halo without recomposing anything).
 * [busy] draws the progress ring (loading, finishing). [scale] grows the
 * disc while held (#132). [discModifier] goes on the disc itself, after its
 * shape and fill: each caller's gestures and semantics.
 */
@Composable
fun MicDisc(
    look: MicLook,
    enabled: Boolean,
    icon: ImageVector,
    size: Dp,
    reach: Dp,
    level: () -> Float,
    modifier: Modifier = Modifier,
    discModifier: Modifier = Modifier,
    busy: Boolean = false,
    iconSize: Dp = 32.dp,
    scale: Float = 1f,
) {
    val colors = micColors(enabled, look)
    val meter = rememberMicMeter(level)
    Box(
        modifier = modifier
            .size(size + reach * 2)
            .drawBehind {
                val radius = size.toPx() / 2 * scale
                if (look != MicLook.IDLE) drawCircle(colors.halo, radius = radius + reach.toPx() * meter.value)
                if (colors.ring.isSpecified) {
                    val width = RING_WIDTH.toPx()
                    drawCircle(colors.ring, radius = radius + width / 2, style = Stroke(width))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(size + SPINNER_GAP * 2)
                    .clearAndSetSemantics {},
                color = MaterialTheme.accent.progress,
                strokeWidth = 3.dp,
            )
        }
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .background(colors.container)
                .then(if (colors.edge.isSpecified) Modifier.border(1.dp, colors.edge, CircleShape) else Modifier)
                .then(discModifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = colors.content, modifier = Modifier.size(iconSize))
        }
    }
}
