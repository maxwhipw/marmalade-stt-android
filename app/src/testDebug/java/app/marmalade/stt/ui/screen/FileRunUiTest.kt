package app.marmalade.stt.ui.screen

import android.Manifest
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import app.marmalade.stt.R
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.assertAccessible
import app.marmalade.stt.ui.a11y.setThemedContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A file run on the Dictate screen (#232): the card a shared or picked file
 * shows, with its progress and Cancel, whether or not notifications are
 * allowed, and the notification dialog at the first run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class FileRunUiTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun string(id: Int, vararg args: Any) = rule.activity.getString(id, *args)

    @Test
    fun `the card shows the file, its progress and a Cancel that cancels`() {
        var cancelled = 0
        rule.setThemedContent { FileCard(FileProgress(name = "interview.m4a", fraction = 0.4f), onCancel = { cancelled++ }) }

        rule.onNode(hasText(string(R.string.dictate_file_transcribing))).assertExists()
        rule.onNode(hasText("interview.m4a")).assertExists()
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(0.4f, 0f..1f))).assertExists()
        // The "40%" beside it is hidden from TalkBack (the bar says it), so it has no semantics node.
        rule.onNode(hasText(string(R.string.file_cancel)) and hasClickAction()).performClick()
        assertEquals(1, cancelled)
        rule.assertAccessible()
    }

    @Test
    fun `before the length is known the bar runs indeterminate, and Cancel is there`() {
        var cancelled = 0
        rule.setThemedContent { FileCard(FileProgress(name = null, fraction = null), onCancel = { cancelled++ }) }

        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).assertExists()
        rule.onNode(hasText(string(R.string.file_cancel)) and hasClickAction()).performClick()
        assertEquals(1, cancelled)
    }

    @Test
    fun `the first run shows the notification dialog once, and only the screen that claims it`() {
        var ask by mutableStateOf(false)
        var claims = 0
        var claimable = true
        rule.setContent {
            AskNotificationsEffect(ask = ask) {
                claims++
                claimable.also { claimable = false }
            }
        }
        rule.waitForIdle()
        assertEquals("no run yet: not asked", 0, claims)
        assertNull(shadowOf(rule.activity).lastRequestedPermission)

        ask = true
        rule.waitForIdle()
        val request = checkNotNull(shadowOf(rule.activity).lastRequestedPermission) { "the dialog wasn't shown" }
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), request.requestedPermissions.toList())

        // The flag drops and comes back (a second screen's view of the same run): not claimable again.
        ask = false
        rule.waitForIdle()
        ask = true
        rule.waitForIdle()
        assertEquals(2, claims)
        assertEquals("one dialog", request, shadowOf(rule.activity).lastRequestedPermission)
    }
}
