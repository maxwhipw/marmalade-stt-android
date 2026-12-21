package app.marmalade.stt.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * How tall a live preview (the voice keyboard's partial, the speech sheet's)
 * may be before it scrolls: [previewLines] lines of [style] at the current
 * font scale.
 */
@Composable
fun previewHeight(style: TextStyle): Dp {
    // Compose draws an sp line height as a ratio of the font size, so under
    // non-linear font scaling it grows with the font, not as a size of its
    // own: bodyLarge at 200 % is 28 dp text on 42 dp lines, where
    // lineHeight.toDp() says 36 dp (and 2.5 lines showed in "three", #135).
    val line = with(LocalDensity.current) { style.fontSize.toDp() } * (style.lineHeight.value / style.fontSize.value)
    return line * previewLines(LocalConfiguration.current.screenHeightDp.dp)
}

/**
 * Five lines (#135) in a window at least 600 dp tall (a phone in portrait,
 * at any font size), three (the cap before #135) in a shorter one: a phone
 * in landscape is about 410 dp tall, and five lines there would leave the
 * app above the keyboard panel a sliver.
 */
fun previewLines(windowHeight: Dp): Int = if (windowHeight >= 600.dp) 5 else 3

/**
 * A live preview's text (Max's ruling on #135, 2026-12-19): bodyLarge about
 * 1 sp smaller (15 on 22.5 sp lines), so the five-line box is a little
 * shorter. Still in sp, so it follows the system font size. The voice
 * keyboard's partial and the speak-now sheet's text (#242).
 */
@Composable
@ReadOnlyComposable
fun previewTextStyle(): TextStyle {
    val body = MaterialTheme.typography.bodyLarge
    val size = body.fontSize.value - 1f
    return body.copy(fontSize = size.sp, lineHeight = (body.lineHeight.value * size / body.fontSize.value).sp)
}
