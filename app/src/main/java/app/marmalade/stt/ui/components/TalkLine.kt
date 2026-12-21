package app.marmalade.stt.ui.components

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import app.marmalade.ui.theme.MarmaladeMotion
import app.marmalade.ui.theme.riseIn

/**
 * One talk line ([TalkLine]): its [word] (the status, in the ink when
 * [strong]) and the touch [hint] after it, if any.
 */
data class Talk(@StringRes val word: Int, @StringRes val hint: Int? = null, val strong: Boolean = true)

/**
 * The talk line under the mic (#228, the Marmalade Assistant's), shared by
 * the voice keyboard and the speak-now sheet (#242): what the session is
 * doing, and what a touch does now ("Paused · Tap to talk, or hold",
 * "Hearing you… · Tap to stop", or "… · Stops when you're done" in an auto
 * end of speech, which also stops on a tap), or what went wrong last time.
 * The hint shows only when the line fits on one. Empty, but a line tall,
 * for a null [talk]. TalkBack hears only the first part, politely: the hint
 * is for touch, and the mic's own label says what a double-tap does.
 *
 * A new line rises in over the old one (#84). The live region and the
 * words TalkBack reads sit on the outer Row, which stays put; the animated
 * lines inside are hidden from it, so the line on its way out is never read.
 */
@Composable
fun TalkLine(talk: Talk?, modifier: Modifier = Modifier) {
    val spoken = talk?.let { stringResource(it.word) }.orEmpty()
    val enter = riseIn(MarmaladeMotion.BASE_MS)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                liveRegion = LiveRegionMode.Polite
                this.text = AnnotatedString(spoken)
            },
        horizontalArrangement = Arrangement.Center,
    ) {
        AnimatedContent(
            targetState = talk,
            contentAlignment = Alignment.Center,
            // The line rises in when its status changes, not its hint: the hint
            // appears in place when the end of speech is first read (the
            // keyboard's endKnown).
            contentKey = { it?.copy(hint = null) },
            // No size animation: the keyboard panel's height drives the
            // app's insets, so it changes once, not every frame.
            transitionSpec = { (enter togetherWith MarmaladeMotion.fadeExit) using null },
            label = "talkLine",
        ) { shown ->
            val word = shown?.let { stringResource(it.word) }.orEmpty()
            val hint = shown?.hint?.let { stringResource(it) }
            val style = MaterialTheme.typography.bodyMedium
            val strong = SpanStyle(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            BoxWithConstraints(contentAlignment = Alignment.Center) {
                val measurer = rememberTextMeasurer()
                val maxWidth = constraints.maxWidth
                val text = remember(measurer, word, hint, shown?.strong, style, strong, maxWidth) {
                    talkLine(word, hint, strong.takeIf { shown?.strong == true }) { line ->
                        !measurer.measure(line, style, maxLines = 1, constraints = Constraints(maxWidth = maxWidth)).hasVisualOverflow
                    }
                }
                Text(
                    text = text,
                    style = style,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    // No maxLines: error notices need three or four lines at large
                    // font scales, and the panel has room to grow (#68).
                )
            }
        }
    }
}

/**
 * The talk line's text: [word] (in [strong], if given), then "  ·  " and
 * [hint] only when [fits] says the whole line fits on one line. Wrapped,
 * the line (and the panel with it) would change height as the status
 * changes, at large font sizes and in long languages.
 */
internal fun talkLine(word: String, hint: String?, strong: SpanStyle?, fits: (AnnotatedString) -> Boolean): AnnotatedString {
    fun line(withHint: Boolean) = buildAnnotatedString {
        if (strong != null) withStyle(strong) { append(word) } else append(word)
        if (withHint && hint != null) append("  ·  $hint")
    }
    return if (hint != null && fits(line(true))) line(true) else line(false)
}
