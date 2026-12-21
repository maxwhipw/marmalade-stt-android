package app.marmalade.stt.ui.a11y

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.R
import app.marmalade.stt.ui.onboarding.SpeechServiceStep
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Setup's speech service step shows its numbered steps directly, whether or not Marmalade STT is already the service (Max, 2026-12-21). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class SpeechServiceStepTest {
    @get:Rule
    val rule = createComposeRule()

    private fun string(id: Int): String = ApplicationProvider.getApplicationContext<Application>().getString(id)

    @Test
    fun theStepsAreShownDirectlyWhenItIsAlreadyTheService() {
        rule.setThemedContent { SpeechServiceStep(selected = true, onOpenSettings = {}, onCopyCommand = {}) }
        rule.onNodeWithText(string(R.string.onboarding_speech_open)).assertExists()
        rule.onNodeWithText(string(R.string.onboarding_speech_step_pick)).assertExists()
    }

    @Test
    fun theStepsAreShownDirectlyWhenItIsNot() {
        rule.setThemedContent { SpeechServiceStep(selected = false, onOpenSettings = {}, onCopyCommand = {}) }
        rule.onNodeWithText(string(R.string.onboarding_speech_open)).assertExists()
        rule.onNodeWithText(string(R.string.onboarding_speech_step_pick)).assertExists()
    }
}
