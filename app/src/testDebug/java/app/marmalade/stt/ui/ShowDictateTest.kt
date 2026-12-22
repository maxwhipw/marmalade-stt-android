package app.marmalade.stt.ui

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A share, or a tap on the done notification, brings Dictate to the front, but never past an open setup guide (#301). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ShowDictateTest {
    @get:Rule
    val rule = createComposeRule()

    /** Where [showDictate] leaves the user who started at [start] and opened [opened] in turn. */
    private fun shownFrom(start: String, vararg opened: String): String? {
        lateinit var nav: NavHostController
        rule.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = start) {
                for (route in listOf(Routes.Dictate, Routes.Settings, Routes.Onboarding, Routes.Languages)) {
                    composable(route) { Text(route) }
                }
            }
        }
        // As the app gets there: Settings by its tab, the rest as detail screens.
        for (route in opened) rule.runOnIdle { if (route == Routes.Settings) nav.navigateToTab(route) else nav.navigate(route) }
        rule.runOnIdle { nav.showDictate() }
        return rule.runOnIdle { nav.currentDestination?.route }
    }

    @Test
    fun `the first launch's guide stays, on its languages page too`() {
        assertEquals(Routes.Languages, shownFrom(Routes.Onboarding, Routes.Languages))
    }

    @Test
    fun `the guide itself stays`() {
        assertEquals(Routes.Onboarding, shownFrom(Routes.Onboarding))
    }

    @Test
    fun `a guide opened from Settings stays, on its languages page too`() {
        assertEquals(Routes.Languages, shownFrom(Routes.Dictate, Routes.Settings, Routes.Onboarding, Routes.Languages))
    }

    @Test
    fun `the languages page opened from Settings gives way to Dictate`() {
        assertEquals(Routes.Dictate, shownFrom(Routes.Dictate, Routes.Settings, Routes.Languages))
    }
}
