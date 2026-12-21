package app.marmalade.stt.recognizer

import android.app.Application
import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import app.marmalade.stt.R
import app.marmalade.stt.speech.SttErrorKind
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.assertAccessible
import app.marmalade.stt.ui.a11y.hasRole
import app.marmalade.stt.ui.a11y.string
import app.marmalade.stt.ui.components.previewTextStyle
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import app.marmalade.stt.ui.theme.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The speak-now sheet as the voice keyboard's twin (#242, Max's pick R1):
 * ✕ and ✓ are labelled buttons, the mic stops and locks, the talk line
 * tells TalkBack the status, "Speak now" is only the empty text's hint, a
 * caller's prompt stays in view, the words hold five lines (three in
 * landscape), and
 * the sheet is accessible in every state and theme, at 200 % and in
 * landscape.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class RecognizeSpeechSheetTest {
    @get:Rule
    val rule = createComposeRule()

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(SheetState())
    private var prompt by mutableStateOf<String?>(null)
    private var preset by mutableStateOf(ThemePreset.MARMALADE)
    private var dark by mutableStateOf(false)
    private var fontScale by mutableStateOf(1f)

    /** One line of the words' text, in dp, as the sheet draws it ([app.marmalade.stt.ui.components.previewHeight]). */
    private var lineDp = 0f

    private fun setSheet() {
        rule.setContent {
            // A font scale the platform's way, with its non-linear scaling.
            val base = LocalContext.current
            val config = Configuration(base.resources.configuration).also { it.fontScale = fontScale }
            val density = Density(base.createConfigurationContext(config))
            CompositionLocalProvider(LocalDensity provides density, LocalConfiguration provides config) {
                MarmaladeSttTheme(darkTheme = dark, themePreset = preset) {
                    val style = previewTextStyle()
                    lineDp = with(LocalDensity.current) { style.fontSize.toDp() }.value * style.lineHeight.value / style.fontSize.value
                    RecognizeSpeechSheet(
                        state = state,
                        prompt = prompt,
                        level = { 0.5f },
                        onCancel = { calls += "cancel" },
                        onDone = { calls += "done" },
                        onLock = { calls += "lock" },
                        onRetry = { calls += "retry" },
                        onOpenApp = { calls += "open app" },
                        onOpenSettings = { calls += "open settings" },
                    )
                }
            }
        }
    }

    private val listening = SpeechSheet.started(modelLoaded = true)
    private val hearing = SpeechSheet.reduce(SpeechSheet.reduce(listening, SttEvent.SpeechStarted), SttEvent.Partial("thanks for having"))
    private val locked = SpeechSheet.joined(SpeechSheet.locking(hearing), "Thanks for having us over on Saturday.")
        .copy(partial = "the kids haven't stopped")

    /** Locked, with more words than the box holds. */
    private val long = SpeechSheet.joined(SpeechSheet.locking(hearing), List(12) { "Thanks for having us over on Saturday." }.joinToString(" "))

    /** How many lines of words the text area shows. */
    private fun textLines(): Float {
        val px = rule.onNodeWithTag(SPOKEN_TEXT_TAG, useUnmergedTree = true).fetchSemanticsNode().size.height
        return px / rule.density.density / lineDp
    }

    /** Every state the sheet draws, problems included. */
    private val states = listOf(
        SpeechSheet.started(modelLoaded = false),
        listening,
        hearing,
        locked,
        SpeechSheet.stopping(hearing),
        SpeechSheet.ended(OneShotOutcome.NoMatch(heardSpeech = true)),
        SpeechSheet.micDenied(),
        SpeechSheet.ended(OneShotOutcome.Failed(SttErrorKind.MODEL)),
    )

    @Test
    fun `cancel and done are labelled buttons, and the mic stops`() {
        state = hearing
        setSheet()
        rule.onNodeWithContentDescription(string(R.string.recognizer_cancel)).assert(hasRole(Role.Button)).performClick()
        rule.onNodeWithContentDescription(string(R.string.recognizer_done)).assert(hasRole(Role.Button)).performClick()
        rule.onNodeWithContentDescription(string(R.string.recognizer_mic_stop)).assert(hasRole(Role.Button)).performClick()
        assertEquals(listOf("cancel", "done", "done"), calls)
    }

    @Test
    fun `press and hold locks, offered as a labelled action until locked`() {
        state = hearing
        setSheet()
        val mic = rule.onNodeWithContentDescription(string(R.string.recognizer_mic_stop))
        val action = mic.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnLongClick)
        assertEquals(string(R.string.lock_action), action?.label)
        action?.action?.invoke()
        assertEquals(listOf("lock"), calls)
        state = locked
        mic.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnLongClick))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.lock_state)))
    }

    @Test
    fun `done is greyed while it finishes`() {
        state = SpeechSheet.stopping(hearing)
        setSheet()
        rule.onNodeWithContentDescription(string(R.string.recognizer_done)).assertIsNotEnabled()
        rule.onNodeWithContentDescription(string(R.string.recognizer_mic_stop)).assertIsNotEnabled()
    }

    @Test
    fun `the talk line reads the status politely, not the touch hint`() {
        state = listening
        setSheet()
        rule.onNodeWithText(string(R.string.ime_status_listening))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        rule.onNodeWithText(string(R.string.ime_hint_auto_stop), substring = true).assertDoesNotExist()
        state = locked
        rule.onNodeWithText(string(R.string.lock_status)).assertExists()
    }

    @Test
    fun `speak now is the empty text's hint, and the caller's prompt replaces it`() {
        state = listening
        setSheet()
        rule.onNodeWithText(string(R.string.recognizer_speak_now)).assertIsDisplayed()
        prompt = "Which contact?"
        rule.onNodeWithText("Which contact?").assertIsDisplayed()
        rule.onNodeWithText(string(R.string.recognizer_speak_now)).assertDoesNotExist()
    }

    @Test
    fun `the caller's prompt stays in view once words come, and locked, shown once`() {
        prompt = "Which contact?"
        state = hearing
        setSheet()
        // onNodeWithText fails on two matches: the prompt is on its own line, not also the hint.
        rule.onNodeWithText("Which contact?").assertIsDisplayed()
        rule.onNodeWithText("thanks for having").assertIsDisplayed()
        for (s in listOf(locked, SpeechSheet.locking(listening), SpeechSheet.stopping(listening))) {
            state = s
            rule.onNodeWithText("Which contact?").assertIsDisplayed()
            rule.onNodeWithText(string(R.string.recognizer_speak_now)).assertDoesNotExist()
        }
    }

    @Test
    fun `finishing before any words shows no hint`() {
        state = SpeechSheet.stopping(listening)
        setSheet()
        rule.onNodeWithText(string(R.string.recognizer_speak_now)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.ime_status_finishing)).assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // legacy graphics lays all text on one line
    fun `the words hold five lines, then scroll`() {
        state = long
        setSheet()
        assertEquals(5f, textLines(), 0.05f)
    }

    @Test
    fun `locked, the finished words stay above the utterance being heard`() {
        state = locked
        setSheet()
        rule.onNodeWithText("Thanks for having us over on Saturday. the kids haven't stopped").assertIsDisplayed()
    }

    @Test
    fun `Chinese and Japanese words join with no space, as the result does`() {
        state = SpeechSheet.joined(SpeechSheet.locking(hearing), "今日は晴れです。").copy(partial = "明日も")
        setSheet()
        rule.onNodeWithText("今日は晴れです。明日も").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // legacy graphics lays all text on one line
    fun `a long prompt before any words shows from its start, at 200 percent`() {
        fontScale = 2f
        prompt = List(6) { "Which of your contacts should this message go to?" }.joinToString(" ")
        state = listening
        setSheet()
        rule.assertAccessible()
        // The text area's own scroller: the smallest one (the sheet scrolls too).
        val box = rule.onNodeWithTag(SPOKEN_TEXT_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val scroller = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .filter { box.contains(it.boundsInRoot.center) }
            .minBy { it.boundsInRoot.height }
        val range = scroller.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("taller than the box", range.maxValue() > 0f)
        // Its first words in view: scrolled to its start, not to its end as the words are.
        val atStart = if (range.reverseScrolling) range.value() == range.maxValue() else range.value() == 0f
        assertTrue("from its start", atStart)
    }

    @Test
    fun `accessible in every state and theme`() {
        setSheet()
        for (p in listOf(ThemePreset.MARMALADE, ThemePreset.HIGH_CONTRAST)) {
            for (d in listOf(false, true)) {
                preset = p
                dark = d
                for (s in states) {
                    state = s
                    rule.assertAccessible()
                }
            }
        }
    }

    @Test
    fun `at 200 percent the keys and the talk line can still be reached`() {
        fontScale = 2f
        setSheet()
        for (s in states) {
            state = s
            rule.assertAccessible()
        }
        state = locked
        rule.onNodeWithContentDescription(string(R.string.recognizer_done)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(string(R.string.lock_status)).performScrollTo().assertIsDisplayed()
        // A long prompt wraps in full above the words, and the keys stay reachable.
        prompt = "Which of your contacts should this message go to, and should it go now?"
        rule.assertAccessible()
        rule.onNodeWithText(prompt!!).performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription(string(R.string.recognizer_done)).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w914dp-h411dp-land-xxhdpi")
    fun `in landscape the keys and the talk line can still be reached`() {
        setSheet()
        for (s in states) {
            state = s
            rule.assertAccessible()
        }
        state = locked
        rule.onNodeWithContentDescription(string(R.string.recognizer_done)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(string(R.string.lock_status)).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w914dp-h411dp-land-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `in landscape the words hold three lines, then scroll`() {
        state = long
        setSheet()
        assertEquals(3f, textLines(), 0.05f)
    }
}
