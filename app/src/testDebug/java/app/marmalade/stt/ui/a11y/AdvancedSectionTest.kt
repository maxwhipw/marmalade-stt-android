package app.marmalade.stt.ui.a11y

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.marmalade.stt.R
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.speech.WarmHoldTime
import app.marmalade.stt.ui.screen.AdvancedSection
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings → Advanced (#262): collapsed by default, opens to the warm hold row, whose dialog saves a choice. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class AdvancedSectionTest {
    @get:Rule
    val rule = createComposeRule()

    private var prefs by mutableStateOf(SpeechPrefs())
    private val picked = mutableListOf<WarmHoldTime>()

    private fun show() = rule.setThemedContent {
        AdvancedSection(
            prefs = prefs,
            onExpandedChange = { prefs = prefs.copy(advancedExpanded = it) },
            onWarmHoldChange = { picked += it },
        )
    }

    private val rowLabel get() = string(R.string.settings_warm_hold)

    @Test
    fun `the section starts collapsed, and its header opens and closes it`() {
        show()
        rule.onAllNodes(hasText(rowLabel)).assertCountEquals(0)
        val header = rule.onNodeWithText(string(R.string.settings_advanced))
        header.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        header.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.engines_other_collapsed)))
        rule.assertAccessible()

        header.performClick()
        rule.onNodeWithText(rowLabel).assertExists()
        header.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.engines_other_expanded)))
        rule.assertAccessible()

        header.performClick()
        rule.waitForIdle()
        rule.onAllNodes(hasText(rowLabel)).assertCountEquals(0)
    }

    @Test
    fun `Automatic says what it gives on this phone, and the dialog saves a choice`() {
        prefs = SpeechPrefs(advancedExpanded = true, deviceTotalMemBytes = 3_800_000_000L)
        show()
        rule.onNodeWithText(string(R.string.settings_warm_hold_auto_off), substring = true).assertExists()
        prefs = prefs.copy(deviceTotalMemBytes = 5_876_191_232L)
        rule.onNodeWithText(string(R.string.settings_warm_hold_auto_on), substring = true).assertExists()

        rule.onNodeWithText(rowLabel).performClick()
        rule.onNodeWithText(string(R.string.settings_choice_default, string(R.string.settings_warm_hold_auto))).assertExists()
        rule.onNodeWithText(string(R.string.settings_warm_hold_30s)).performClick()
        assertEquals(listOf(WarmHoldTime.SECONDS_30), picked)
        rule.onAllNodes(hasText(string(R.string.settings_warm_hold_5min))).assertCountEquals(0)
    }

    @Test
    fun `a chosen time shows as the row's value`() {
        prefs = SpeechPrefs(advancedExpanded = true, warmHold = WarmHoldTime.MINUTE_1, deviceTotalMemBytes = 5_876_191_232L)
        show()
        rule.onNodeWithText(string(R.string.settings_warm_hold_1min), substring = true).assertExists()
        rule.onAllNodes(hasText(string(R.string.settings_warm_hold_auto_on), substring = true)).assertCountEquals(0)
    }
}
