package app.marmalade.stt.ui.screen

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.speech.EndWords
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #291: Settings → End words, typed but not confirmed with the keyboard's
 * Done, are saved when the screen goes away. The field sits in a scrolling
 * column on a NavHost destination, as in the app: there a field that leaves
 * the composition gets no focus-lost event.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class EndWordsSaveTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var prefs by mutableStateOf(SpeechPrefs(keyboardEnd = EndOfDictation.END_WORD))
    private val saves = mutableListOf<String>()
    private lateinit var nav: NavHostController

    private fun show() = rule.activity.setContent {
        MarmaladeSttTheme(darkTheme = false) {
            nav = rememberNavController()
            NavHost(nav, startDestination = "settings") {
                composable("settings") {
                    Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) {
                        EndOfSpeechSection(
                            prefs = prefs,
                            onKeyboardEndChange = {},
                            onAppsEndChange = {},
                            onMinSilenceChange = {},
                            onPatienceChange = {},
                            onEndWordsChange = {
                                saves += it
                                prefs = prefs.copy(endWords = EndWords.parse(it))
                            },
                        )
                    }
                }
                composable("other") { Text("another tab") }
            }
        }
    }

    private val field get() = rule.onNode(hasSetTextAction())

    private fun type(text: String) {
        field.performClick()
        field.performTextReplacement(text)
        rule.waitForIdle()
        assertEquals("not saved while typing", emptyList<String>(), saves)
    }

    @Test
    fun `leaving for another tab saves the typed end words (291)`() {
        show()
        type("over, send it")

        rule.runOnUiThread { nav.navigate("other") }
        rule.waitForIdle()

        assertEquals(listOf("over, send it"), saves)
    }

    @Test
    fun `rotating saves the typed end words (291)`() {
        show()
        type("over, send it")

        rule.activityRule.scenario.recreate()

        assertEquals(listOf("over, send it"), saves)
    }

    @Test
    fun `Home saves the typed end words once, and they are still there on return (291)`() {
        show()
        type("over, send it")

        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(listOf("over, send it"), saves)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()

        field.assertTextContains("over, send it")
        assertEquals(listOf("over, send it"), saves)
    }

    @Test
    fun `choosing another end of speech saves the words of the field that goes (291)`() {
        show()
        type("over, send it")

        prefs = prefs.copy(keyboardEnd = EndOfDictation.PAUSE)
        rule.waitForIdle()

        assertEquals(listOf("over, send it"), saves)
    }

    @Test
    fun `nothing usable or nothing changed saves nothing on leaving (291)`() {
        show()
        type(" , ")
        rule.runOnUiThread { nav.navigate("other") }
        rule.waitForIdle()
        assertEquals(emptyList<String>(), saves)

        rule.runOnUiThread { nav.popBackStack() }
        rule.waitForIdle()
        rule.runOnUiThread { nav.navigate("other") }
        rule.waitForIdle()
        assertEquals(emptyList<String>(), saves)
    }
}
