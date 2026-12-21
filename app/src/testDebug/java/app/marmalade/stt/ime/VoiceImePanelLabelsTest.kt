package app.marmalade.stt.ime

import android.app.Application
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.marmalade.stt.R
import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.speech.HeadsetKey
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.assertAccessible
import app.marmalade.stt.ui.a11y.hasRole
import app.marmalade.stt.ui.a11y.string
import app.marmalade.stt.ui.screen.DictationNotice
import app.marmalade.stt.ui.theme.Appearance
import app.marmalade.stt.ui.theme.ThemeMode
import app.marmalade.stt.ui.theme.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The redesigned voice keyboard panel (#228): Back to keyboard is a labelled
 * keyboard key, Done keeps its label, and the talk line under the mic tells
 * TalkBack the status, in every theme the panel draws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class VoiceImePanelLabelsTest {
    @get:Rule
    val rule = createComposeRule()

    private companion object {
        const val PANEL = "panel"
    }

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(VoiceImeState())
    private var appearance by mutableStateOf(Appearance())
    private var fontScale by mutableStateOf(1f)

    /** The system's touch & hold delay, when a test sets one. */
    private var longPressMs by mutableStateOf<Long?>(null)

    private var focusManager: FocusManager? = null
    private var inputModeManager: InputModeManager? = null

    private fun setPanel() {
        rule.setContent {
            // A font scale the platform's way, with its non-linear scaling.
            val base = LocalContext.current
            val config = Configuration(base.resources.configuration).also { it.fontScale = fontScale }
            val density = Density(base.createConfigurationContext(config))
            val base2 = LocalViewConfiguration.current
            val touch = longPressMs?.let { ms -> object : ViewConfiguration by base2 { override val longPressTimeoutMillis = ms } } ?: base2
            focusManager = LocalFocusManager.current
            inputModeManager = LocalInputModeManager.current
            CompositionLocalProvider(LocalDensity provides density, LocalConfiguration provides config, LocalViewConfiguration provides touch) {
                Box(Modifier.testTag(PANEL)) {
                    VoiceImePanel(
                        state = state,
                        appearance = appearance,
                        level = { 0.5f },
                        onCancel = { calls += "cancel" },
                        onMic = {},
                        onMicDown = {},
                        onMicTapUp = {},
                        onMicHold = {},
                        onMicRelease = {},
                        onMicLock = {},
                        onDone = { calls += "done" },
                        onAllowMic = {},
                        onOpenApp = {},
                        onDelete = { calls += "delete" },
                        onHeadset = { calls += "headset" },
                    )
                }
            }
        }
    }

    @Test
    fun `back to keyboard and done are labelled buttons`() {
        setPanel()
        rule.onNodeWithContentDescription(string(R.string.ime_cancel)).assert(hasRole(Role.Button)).performClick()
        rule.onNodeWithContentDescription(string(R.string.ime_done)).assert(hasRole(Role.Button)).performClick()
        assertEquals(listOf("cancel", "done"), calls)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `Tab goes along the key row left to right, the mic second`() {
        setPanel()
        rule.runOnIdle { inputModeManager!!.requestInputMode(InputMode.Keyboard) }
        val order = (1..4).map {
            rule.runOnIdle { focusManager!!.moveFocus(FocusDirection.Next) }
            val node = rule.onNode(isFocused()).fetchSemanticsNode()
            node.boundsInRoot.left to node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
        }
        val names = order.map { it.second }
        assertEquals(string(R.string.ime_cancel), names[0])
        assertEquals(listOf(string(R.string.ime_delete_word), string(R.string.ime_done)), names.drop(2))
        assertTrue("left to right: $order", order.zipWithNext().all { (a, b) -> a.first < b.first })
    }

    @Test
    fun `the headset mic key shows only with a headset, as a switch that says which mic (#246)`() {
        setPanel()
        headsetKey().assertDoesNotExist()
        state = VoiceImeState(headset = HeadsetKey.OFF)
        headsetKey().assert(hasRole(Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()
        assertEquals(listOf("headset"), calls)
        state = VoiceImeState(headset = HeadsetKey.ON)
        headsetKey().assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `Tab reaches the headset key right after Back to keyboard`() {
        state = VoiceImeState(headset = HeadsetKey.ON)
        setPanel()
        rule.runOnIdle { inputModeManager!!.requestInputMode(InputMode.Keyboard) }
        val names = (1..3).map {
            rule.runOnIdle { focusManager!!.moveFocus(FocusDirection.Next) }
            rule.onNode(isFocused()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
        }
        assertEquals(listOf(string(R.string.ime_cancel), string(R.string.ime_headset_mic), string(R.string.ime_resume)), names)
    }

    private fun headsetKey() = rule.onNodeWithContentDescription(string(R.string.ime_headset_mic))

    @Test
    fun `delete word is a labelled button that deletes one word a tap`() {
        setPanel()
        deleteKey().assert(hasRole(Role.Button)).assertIsEnabled().performClick()
        assertEquals(listOf("delete"), calls)
    }

    @Test
    fun `held, delete goes after half a second, then three words a second, and letting go adds none`() {
        setPanel()
        deleteKey().performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(400)
        assertEquals(0, calls.count { it == "delete" })
        // 500 ms, then every 333 ms: 500, 833, 1166, 1499.
        rule.mainClock.advanceTimeBy(1100)
        assertEquals(4, calls.count { it == "delete" })
        deleteKey().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(4, calls.count { it == "delete" })
    }

    @Test
    fun `delete is greyed while a partial shows`() {
        state = VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true), EndOfDictation.TAP_STOP)
            .copy(phase = VoiceImePhase.HEARING, partial = "hello there")
        setPanel()
        deleteKey().assertIsNotEnabled()
    }

    private fun deleteKey() = rule.onNodeWithContentDescription(string(R.string.ime_delete_word))

    private val deletes get() = calls.count { it == "delete" }

    @Test
    fun `a longer touch and hold delay holds the first word back to it`() {
        longPressMs = 1000
        setPanel()
        deleteKey().performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(900)
        assertEquals("a slow tap is still one word", 0, deletes)
        rule.mainClock.advanceTimeBy(200)
        assertEquals(1, deletes)
        deleteKey().performTouchInput { up() }
    }

    @Test
    fun `a partial arriving mid-hold stops the repeat for good`() {
        setPanel()
        deleteKey().performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(700)
        assertEquals(1, deletes)
        val running = VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true), EndOfDictation.TAP_STOP)
        state = running.copy(phase = VoiceImePhase.HEARING, partial = "hello")
        // As on a phone, the panel recomposes within a frame of the change (the test clock alone wouldn't apply it).
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(400)
        // The utterance lands and the key comes back while the finger is still down.
        state = running
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(1500)
        assertEquals(1, deletes)
    }

    @Test
    fun `sliding off the key stops the repeat, and the next accessibility click still deletes once`() {
        setPanel()
        deleteKey().performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(900)
        assertEquals(2, deletes)
        deleteKey().performTouchInput { moveTo(Offset(-500f, -500f)) }
        rule.mainClock.advanceTimeBy(1500)
        assertEquals("cancelled by the slide", 2, deletes)
        deleteKey().performTouchInput { up() }
        rule.waitForIdle()
        // TalkBack's or Switch Access's click has no press: the cancelled hold mustn't swallow it.
        deleteKey().performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertEquals(3, deletes)
    }

    @Test
    @Config(qualifiers = "w320dp-h700dp-port-xxhdpi")
    fun `on a narrow screen the held mic stays clear of the delete key`() {
        state = VoiceIme.holding(VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true), EndOfDictation.TAP_STOP))
        setPanel()
        val mic = rule.onNodeWithContentDescription(string(R.string.ime_pause)).getUnclippedBoundsInRoot()
        val delete = deleteKey().getUnclippedBoundsInRoot()
        // The held disc is drawn 1.12× its bounds; Delete's 48 dp target reaches 4 dp past its 40 dp button.
        val heldEdge = (mic.left + mic.right) / 2 + mic.width / 2 * 1.12f
        val gap = delete.left - 4.dp - heldEdge
        assertTrue("gap $gap", gap >= 7.5.dp)
    }

    @Test
    fun `the talk line reads the status politely, not the touch hint`() {
        setPanel()
        rule.onNodeWithText(string(R.string.ime_talk_paused))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        state = VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true), EndOfDictation.SMART_TURN)
        rule.onNodeWithText(string(R.string.ime_status_listening)).assertExists()
        rule.onNodeWithText(string(R.string.ime_hint_auto_stop), substring = true).assertDoesNotExist()
    }

    @Test
    fun `the panel keeps one height whatever it says, up to the largest font`() {
        setPanel()
        val tap = VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true), EndOfDictation.TAP_STOP)
        val auto = VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true), EndOfDictation.SMART_TURN)
        val states = listOf(
            VoiceImeState(),
            VoiceIme.started(VoiceImeState(), modelLoaded = false),
            tap,
            auto,
            auto.copy(phase = VoiceImePhase.HEARING, partial = "and don't forget the tickets"),
            VoiceIme.holding(tap),
            auto.copy(headset = HeadsetKey.ON),
            auto.copy(headset = HeadsetKey.HIDDEN, micFellBack = true),
            VoiceImeState(notice = DictationNotice.NO_SPEECH),
            VoiceImeState(blocker = VoiceImeBlocker.NO_MIC_PERMISSION),
            VoiceImeState(blocker = VoiceImeBlocker.NO_MODEL),
        )
        for (scale in listOf(1f, 1.3f, 2f)) {
            fontScale = scale
            val heights = states.map { s ->
                state = s
                rule.onNodeWithTag(PANEL).getUnclippedBoundsInRoot().height
            }
            assertEquals("font scale $scale: $heights", 1, heights.distinct().size)
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h700dp-port-xxhdpi")
    fun `on a narrow screen every key keeps its 48 dp`() {
        // The headset key too, and it stays clear of the mic (#246's placement A).
        state = VoiceImeState(headset = HeadsetKey.ON)
        setPanel()
        val key = headsetKey().getUnclippedBoundsInRoot()
        val mic = rule.onNodeWithContentDescription(string(R.string.ime_resume)).getUnclippedBoundsInRoot()
        assertTrue("headset key ${key.right} vs mic ${mic.left}", key.right < mic.left)
        // The 48 dp touch targets (minimumInteractiveComponentSize, outside the button's bounds).
        rule.assertAccessible()
        // And the buttons themselves aren't squeezed: an IconButton is 40 dp inside its target.
        for (label in listOf(R.string.ime_cancel, R.string.ime_headset_mic, R.string.ime_delete_word, R.string.ime_done)) {
            val width = rule.onNodeWithContentDescription(string(label)).getUnclippedBoundsInRoot().width
            assertTrue("${string(label)}: $width", width >= 40.dp)
        }
    }

    @Test
    fun `accessible in every state and theme`() {
        setPanel()
        val running = VoiceIme.configured(VoiceIme.started(VoiceImeState(), modelLoaded = true), EndOfDictation.TAP_STOP)
        val states = listOf(
            VoiceImeState(),
            running,
            running.copy(phase = VoiceImePhase.HEARING, partial = "hello there"),
            VoiceIme.holding(running),
            VoiceImeState(blocker = VoiceImeBlocker.NO_MIC_PERMISSION),
            VoiceImeState(headset = HeadsetKey.OFF),
            running.copy(headset = HeadsetKey.ON),
            running.copy(micFellBack = true),
        )
        for (preset in listOf(ThemePreset.MARMALADE, ThemePreset.HIGH_CONTRAST)) {
            for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
                appearance = Appearance(preset = preset, mode = mode)
                for (s in states) {
                    state = s
                    rule.assertAccessible()
                }
            }
        }
    }
}
