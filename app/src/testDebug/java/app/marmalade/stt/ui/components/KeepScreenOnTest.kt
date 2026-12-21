package app.marmalade.stt.ui.components

import android.app.Application
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The screen stays on only while a session runs, and goes back to timing out after (#248). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class KeepScreenOnTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun `keepScreenOn follows the listening state and clears when it leaves the composition`() {
        var listening by mutableStateOf(false)
        var shown by mutableStateOf(true)
        lateinit var view: View
        rule.setContent {
            view = LocalView.current
            if (shown) KeepScreenOn(listening)
        }
        rule.runOnIdle { assertFalse(view.keepScreenOn) }

        listening = true
        rule.runOnIdle { assertTrue(view.keepScreenOn) }

        listening = false
        rule.runOnIdle { assertFalse(view.keepScreenOn) }

        // Leaving mid-session (another tab, the panel closing) lets the screen time out again.
        listening = true
        rule.runOnIdle { assertTrue(view.keepScreenOn) }
        shown = false
        rule.runOnIdle { assertFalse(view.keepScreenOn) }
    }
}
