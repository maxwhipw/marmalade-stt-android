package app.marmalade.stt.ui.a11y

import android.app.Application
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.marmalade.stt.R
import app.marmalade.stt.install.EngineRecommender.Reason
import app.marmalade.stt.install.EngineRecommender.Recommendation
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SetupChoices
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.ui.onboarding.ModelStep
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The model step's "Languages you speak" (#244 review, Max's walkthrough):
 * the languages as plain text, Change the one way to edit them; Change waits
 * while an engine downloads and tells TalkBack why; a list no engine is for
 * is named.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class SetupLanguageHoldTest {
    @get:Rule
    val rule = createComposeRule()

    private val ultra = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))

    private val ultraChoices = SetupChoices(Recommendation(ultra, Reason.BEST_FIT, "de", true), lighter = null, others = emptyList())

    private fun show(
        held: Boolean,
        languages: List<String> = listOf("de", "en"),
        all: List<String> = languages,
        choices: SetupChoices? = ultraChoices,
        loadFailed: Boolean = false,
        onRetry: () -> Unit = {},
    ) {
        rule.setThemedContent {
            ModelStep(
                choices = choices,
                chosen = ultra.id,
                chosenState = InstallState.NotInstalled,
                stateOf = { InstallState.NotInstalled },
                languages = languages,
                allLanguages = all,
                languagesHeld = held,
                loadFailed = loadFailed,
                onRetry = onRetry,
                onChangeLanguages = {},
                card = { _, _, _ -> },
            )
        }
    }

    /** An explicit state description would replace TalkBack's "selected" / "not selected". */
    private val hasStateDescription = SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)

    private val saysWhy = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.setup_language_held))

    @Test
    fun `while an engine downloads Change waits and says why`() {
        show(held = true)
        rule.onNodeWithText(string(R.string.languages_line_change)).assertIsNotEnabled().assert(saysWhy)
        rule.onNodeWithText("German, English", substring = true).assertExists()
    }

    @Test
    fun `the languages are text, not controls, and Change works`() {
        show(held = false)
        rule.assertAccessible()
        rule.onNodeWithText("German, English", substring = true).assertExists().assert(!hasClickAction())
        rule.onAllNodes(hasRole(Role.Checkbox)).assertCountEquals(0)
        rule.onAllNodes(hasRole(Role.RadioButton)).assertCountEquals(0)
        rule.onNodeWithText(string(R.string.languages_line_change)).assertIsEnabled().assert(!saysWhy).assert(!hasStateDescription)
    }

    @Test
    fun `a list no engine is for is named`() {
        show(held = false, languages = emptyList(), all = listOf("zu"))
        rule.onNodeWithText("Zulu", substring = true).assertExists()
        rule.onNodeWithText(string(R.string.languages_line_change)).assertIsEnabled()
    }

    @Test
    fun `a first load that failed offers Try again instead of checking forever`() {
        var retried = 0
        show(held = false, choices = null, loadFailed = true, onRetry = { retried++ })
        rule.onNodeWithText(string(R.string.setup_check_failed)).assertExists()
        rule.onNodeWithText(string(R.string.setup_language_failed)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.onboarding_recommend_checking)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.recognizer_try_again)).performClick()
        assertEquals(1, retried)
    }
}
