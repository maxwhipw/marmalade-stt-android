package app.marmalade.stt.ui.screen

import android.app.Application
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.marmalade.stt.R
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Clear, Transcribe and Copy share one icon-only row (#276). Three labelled
 * buttons didn't fit one line in German, Dutch, Polish, Russian and Ukrainian
 * at 360 dp (Max's rule: never wrap or shrink), so the names are descriptions.
 * Here, in every locale on a 360 dp phone (16 dp side padding, as the Dictate
 * screen has): three 48 dp touch targets, no visible text, named in that
 * locale, Clear at the start and Copy at the end (#126).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class TranscriptActionsFitTest {
    @get:Rule
    val rule = createComposeRule()

    private var locale by mutableStateOf(Locale.ENGLISH)

    private val density get() = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density

    @Test
    fun `three 48 dp icon buttons (touch targets) named in every locale fit the row`() {
        rule.setContent {
            val base = LocalContext.current
            val config = Configuration(base.resources.configuration).also { it.setLocale(locale); it.fontScale = 1f }
            val context = base.createConfigurationContext(config)
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides config, LocalDensity provides Density(context)) {
                MarmaladeSttTheme(darkTheme = false) {
                    Box(Modifier.width((SCREEN_WIDTH_DP - 2 * SCREEN_PADDING_DP).dp)) {
                        TranscriptActions(onPickFile = {}, canCopy = true, canClear = true, onCopy = {}, onClear = {})
                    }
                }
            }
        }
        for (tag in LOCALES) {
            locale = Locale.forLanguageTag(tag)
            rule.waitForIdle()
            val names = listOf(R.string.dictate_clear, R.string.dictate_transcribe_file, R.string.dictate_copy).map { label(it, locale) }
            val buttons = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes()
            assertEquals(tag, 3, buttons.size)
            val ordered = buttons.sortedBy { it.touchBoundsInRoot.left }
            // Start to end: Clear, Transcribe, Copy. The start is on the right in Arabic (#294).
            val startToEnd = if (tag == "ar") ordered.reversed() else ordered
            assertEquals(tag, names, startToEnd.map { it.config.getOrNull(SemanticsProperties.ContentDescription)?.single() })
            ordered.forEach {
                assertTrue("$tag: no visible text", it.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty())
                assertTrue("$tag: ${it.touchBoundsInRoot.width / density} dp wide", it.touchBoundsInRoot.width / density >= 48f - 0.01f)
                assertTrue("$tag: ${it.touchBoundsInRoot.height / density} dp high", it.touchBoundsInRoot.height / density >= 48f - 0.01f)
            }
            assertTrue("$tag: inside the row", ordered.first().touchBoundsInRoot.left >= 0f && ordered.last().touchBoundsInRoot.right <= (SCREEN_WIDTH_DP - 2 * SCREEN_PADDING_DP) * density + 0.5f)
            assertTrue("$tag: no overlap", ordered.zipWithNext().all { (a, b) -> a.touchBoundsInRoot.right <= b.touchBoundsInRoot.left + 0.5f })
        }
    }

    @Test
    fun `the English name of the Transcribe button is Transcribe`() {
        assertEquals("Transcribe", label(R.string.dictate_transcribe_file, Locale.ENGLISH))
    }

    /** String [id] in [locale], as the screen reads it. */
    private fun label(id: Int, locale: Locale): String {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(base.resources.configuration).also { it.setLocale(locale) }
        return base.createConfigurationContext(config).getString(id)
    }

    private companion object {
        const val SCREEN_WIDTH_DP = 360
        const val SCREEN_PADDING_DP = 16
        val LOCALES = listOf(
            "en", "ar", "cs", "de", "es", "fr", "hi", "in", "it", "ja", "ko", "nl", "pl", "pt-BR", "ru", "sv", "tr", "uk", "vi", "zh-CN", "zh-TW",
        )
    }
}
