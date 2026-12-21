package app.marmalade.stt.ime

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import app.marmalade.stt.R
import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.assertAccessible
import app.marmalade.stt.ui.a11y.string
import app.marmalade.stt.ui.theme.Appearance
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The voice keyboard's mic key under touch and accessibility (#132): a tap,
 * a hold past the threshold (push to talk), the phone's longer touch-and-hold
 * delay, and the click and lock actions TalkBack and Switch Access use.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class VoiceImeMicGestureTest {
    @get:Rule
    val rule = createComposeRule()

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(VoiceImeState())

    private fun setPanel(longPressTimeoutMs: Long? = null) {
        rule.setContent {
            val base = LocalViewConfiguration.current
            val config = if (longPressTimeoutMs == null) {
                base
            } else {
                object : ViewConfiguration by base {
                    override val longPressTimeoutMillis: Long = longPressTimeoutMs
                }
            }
            CompositionLocalProvider(LocalViewConfiguration provides config) {
                VoiceImePanel(
                    state = state,
                    appearance = Appearance(),
                    level = { 0f },
                    onCancel = {},
                    onMic = { calls += "click" },
                    onMicDown = { calls += "down" },
                    onMicTapUp = { calls += "tapUp" },
                    onMicHold = { calls += "hold" },
                    onMicRelease = { calls += "release" },
                    onMicLock = { calls += "lock" },
                    onDone = {},
                    onAllowMic = {},
                    onOpenApp = {},
                    onDelete = {},
                )
            }
        }
    }

    private fun running(end: EndOfDictation): VoiceImeState =
        VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true), end)

    private fun idleMic() = rule.onNodeWithContentDescription(string(R.string.ime_resume))

    private fun runningMic() = rule.onNodeWithContentDescription(string(R.string.ime_pause))

    @Test
    fun `a quick touch is a tap, and clickable doesn't click again for it`() {
        setPanel()
        idleMic().performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(200)
        idleMic().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(listOf("down", "tapUp"), calls)
    }

    @Test
    fun `a touch held past half a second is a hold, and letting go releases it`() {
        state = running(EndOfDictation.SMART_TURN)
        setPanel()
        runningMic().performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(600)
        assertEquals(listOf("down", "hold"), calls)
        // Moving off the key doesn't end a hold.
        runningMic().performTouchInput { moveBy(Offset(0f, -400f)) }
        assertEquals(listOf("down", "hold"), calls)
        runningMic().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(listOf("down", "hold", "release"), calls)
    }

    @Test
    fun `a quick touch slid off the key before lifting is no tap, as with clickable`() {
        state = running(EndOfDictation.SMART_TURN)
        setPanel()
        runningMic().performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(100)
        runningMic().performTouchInput { moveBy(Offset(0f, -400f)) }
        runningMic().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(listOf("down"), calls)
    }

    @Test
    fun `a longer touch-and-hold delay in Accessibility settings raises the threshold`() {
        setPanel(longPressTimeoutMs = 1000L)
        idleMic().performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(700)
        idleMic().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(listOf("down", "tapUp"), calls)
    }

    @Test
    fun `accessibility - the click action is the tap, and the long-press action locks in an auto mode`() {
        state = running(EndOfDictation.PAUSE)
        setPanel()
        rule.assertAccessible()
        runningMic().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.dictate_state_listening)))
        runningMic().assert(
            SemanticsMatcher("long-press label is Lock listening") {
                it.config.getOrElseNullable(SemanticsActions.OnLongClick) { null }?.label == string(R.string.lock_action)
            },
        )
        runningMic().performSemanticsAction(SemanticsActions.OnClick)
        runningMic().performSemanticsAction(SemanticsActions.OnLongClick)
        assertEquals(listOf("click", "lock"), calls)
    }

    @Test
    fun `accessibility - no lock action while Tap to stop runs, where a tap already stops`() {
        state = running(EndOfDictation.TAP_STOP)
        setPanel()
        runningMic().assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnLongClick))
    }

    @Test
    fun `held, the mic says so to TalkBack`() {
        state = VoiceIme.holding(running(EndOfDictation.TAP_STOP))
        setPanel()
        rule.assertAccessible()
        runningMic().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.ime_held_state)))
    }
}
