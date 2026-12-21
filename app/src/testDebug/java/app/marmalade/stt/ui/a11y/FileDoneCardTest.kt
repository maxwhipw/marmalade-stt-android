package app.marmalade.stt.ui.a11y

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.marmalade.stt.R
import app.marmalade.stt.ui.screen.FileDone
import app.marmalade.stt.ui.screen.FileDoneCard
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Dictate screen's done card (#222): what it says, Save as file and its ✕. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class FileDoneCardTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun `a finished file shows its name, Save as file and a close button, all accessible`() {
        var saves = 0
        var dismissals = 0
        rule.setThemedContent { FileDoneCard(FileDone("interview.m4a", stopped = false), onSave = { saves++ }, onDismiss = { dismissals++ }) }
        rule.onNodeWithText(string(R.string.file_done)).assertIsDisplayed()
        rule.onNodeWithText("interview.m4a").assertIsDisplayed()
        rule.assertAccessible()
        rule.onNodeWithText(string(R.string.file_save)).performClick()
        rule.onNodeWithContentDescription(string(R.string.file_done_dismiss)).performClick()
        assertEquals(1, saves)
        assertEquals(1, dismissals)
    }

    @Test
    fun `a file that stopped early says so`() {
        rule.setThemedContent { FileDoneCard(FileDone(null, stopped = true), onSave = {}, onDismiss = {}) }
        rule.onNodeWithText(string(R.string.file_stopped)).assertIsDisplayed()
        rule.assertAccessible()
    }
}
