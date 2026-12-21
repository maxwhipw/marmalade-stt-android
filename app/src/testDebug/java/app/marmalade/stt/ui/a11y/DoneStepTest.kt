package app.marmalade.stt.ui.a11y

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.R
import app.marmalade.stt.ui.onboarding.DoneStep
import app.marmalade.stt.ui.onboarding.FutoStatus
import app.marmalade.stt.ui.onboarding.ModelStatus
import app.marmalade.stt.ui.onboarding.OnboardingState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The setup guide's last step says "all set" exactly when every row it shows
 * is done (#270, Max's 8a: four ✓ rows under "Ready when you are", with FUTO
 * Keyboard installed but unable to say what it uses).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class DoneStepTest {
    @get:Rule
    val rule = createComposeRule()

    private fun string(id: Int): String = ApplicationProvider.getApplicationContext<Application>().getString(id)

    /** Max's phone: mic, engine, voice keyboard and speech service done, FUTO installed. */
    private val everything = OnboardingState(
        micGranted = true,
        model = ModelStatus.INSTALLED,
        keyboardEnabled = true,
        speechServiceSupported = true,
        speechServiceSelected = true,
        futoInstalled = true,
    )

    private fun show(futo: FutoStatus?) = rule.setThemedContent { DoneStep(everything.copy(futo = futo)) }

    @Test
    fun aFutoThatCantBeAskedHasNoRowAndTheGuideIsAllSet() {
        show(FutoStatus.UNKNOWN)
        rule.onNodeWithText(string(R.string.onboarding_done_title)).assertExists()
        rule.onNodeWithText(string(R.string.onboarding_summary_futo)).assertDoesNotExist()
    }

    @Test
    fun aFutoUsingMarmaladeIsAllSet() {
        show(FutoStatus.SELECTED)
        rule.onNodeWithText(string(R.string.onboarding_done_title)).assertExists()
        rule.onNodeWithText(string(R.string.onboarding_summary_futo_on)).assertExists()
    }

    @Test
    fun aFutoStillBeingAskedShowsItsRowAsCheckingAndStepsStillOpen() {
        show(null)
        rule.onNodeWithText(string(R.string.onboarding_done_title_partial)).assertExists()
        rule.onNodeWithText(string(R.string.onboarding_futo_checking)).assertExists()
    }

    @Test
    fun aFutoUsingAnotherVoiceInputShowsItsRowAndStepsStillOpen() {
        show(FutoStatus.NOT_SELECTED)
        rule.onNodeWithText(string(R.string.onboarding_done_title_partial)).assertExists()
        rule.onNodeWithText(string(R.string.onboarding_summary_futo_off)).assertExists()
    }
}
