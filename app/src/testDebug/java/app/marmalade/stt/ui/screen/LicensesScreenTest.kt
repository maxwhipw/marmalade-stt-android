package app.marmalade.stt.ui.screen

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.setThemedContent
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The licences screen after the move to Apache-2.0 (#263): the posture says Apache-2.0, the app
 * heads the list under Apache-2.0, its text screen shows the Apache body under the app's copyright
 * line, and the code contributed under MIT has its own entry showing that MIT notice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class LicensesScreenTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun top(text: String) =
        rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y

    @Test
    fun theAppIsListedFirstUnderApache() {
        rule.setThemedContent { LicensesScreen(onBack = {}, onViewComponentText = {}) }
        rule.onNodeWithText("Source code — Apache-2.0", substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithText("App binary — Apache-2.0", substring = true, useUnmergedTree = true).assertExists()
        val apache = top("Apache-2.0")
        val app = top("Marmalade STT")
        val mitEntry = top("Marmalade STT code contributed under MIT")
        val mit = top("MIT")
        assertTrue("Apache-2.0 header ($apache) above the app ($app)", apache < app)
        assertTrue("the app ($app) above the MIT header ($mit)", app < mit)
        assertTrue("the MIT header ($mit) above the contributed code ($mitEntry)", mit < mitEntry)
    }

    @Test
    fun theAppShowsTheApacheTextUnderItsCopyright() {
        rule.setThemedContent { LicenseTextScreen(componentKey = "marmalade-stt", onBack = {}) }
        rule.onNodeWithText("Copyright (c) 2026 Maxwell Warren", useUnmergedTree = true).assertExists()
        // "Apache License" is in four paragraphs; this line is in the first only.
        rule.onNodeWithText("Version 2.0, January 2004", substring = true, useUnmergedTree = true).assertExists()
        rule.onNodeWithText("MIT License", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun theContributedCodeShowsItsMitNotice() {
        rule.setThemedContent { LicenseTextScreen(componentKey = "marmalade-stt-mit", onBack = {}) }
        // Each paragraph of a licence text is its own Text, ending in a newline.
        rule.onNodeWithText("MIT License\n", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Copyright (c) 2026 marmalade-stt contributors\n", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Permission is hereby granted", substring = true, useUnmergedTree = true).assertExists()
    }
}
