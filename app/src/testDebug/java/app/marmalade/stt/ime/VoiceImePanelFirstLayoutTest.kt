package app.marmalade.stt.ime

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Insets
import android.graphics.Rect
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowMetrics
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.unit.IntSize
import app.marmalade.stt.R
import app.marmalade.stt.ui.a11y.string
import app.marmalade.stt.ui.theme.Appearance
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #322: a panel that grew while the keyboard was opening was sometimes left too low, its last line under
 * the navigation bar. Nothing tells Compose of the bar in this test, as in a new window's first moments.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VoiceImePanelFirstLayoutTest {
    @get:Rule
    val rule = createComposeRule()

    /** Each panel's sizes as it is laid out, one panel for each navigation bar on the screen. */
    private fun sizes(vararg bars: Insets): List<List<IntSize>> {
        val sizes = bars.map { mutableListOf<IntSize>() }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val context = LocalContext.current
            Box {
                bars.forEachIndexed { i, bar ->
                    CompositionLocalProvider(LocalContext provides WithBar(context, bar)) {
                        Box(Modifier.onSizeChanged { sizes[i] += it }) { Panel() }
                    }
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        return sizes
    }

    @Composable
    private fun Panel() = VoiceImePanel(
        state = VoiceImeState(),
        appearance = Appearance(),
        level = { 0f },
        onCancel = {},
        onMic = {},
        onMicDown = {},
        onMicTapUp = {},
        onMicHold = {},
        onMicRelease = {},
        onMicLock = {},
        onDone = {},
        onAllowMic = {},
        onOpenApp = {},
        onDelete = {},
    )

    private class WithBar(base: Context, private val bar: Insets) : ContextWrapper(base) {
        override fun getSystemService(name: String): Any? {
            val service = super.getSystemService(name)
            if (name != Context.WINDOW_SERVICE) return service
            return object : WindowManager by service as WindowManager {
                override fun getCurrentWindowMetrics() = WindowMetrics(
                    Rect(0, 0, 1080, 2400),
                    WindowInsets.Builder().setInsets(WindowInsets.Type.navigationBars(), bar)
                        .setInsetsIgnoringVisibility(WindowInsets.Type.navigationBars(), bar).build(),
                )
            }
        }
    }

    @Test
    fun `the panel leaves room for the navigation bar from its first layout (322)`() {
        val (without, with) = sizes(Insets.NONE, Insets.of(0, 0, 0, 63))
        assertEquals(63, with.first().height - without.first().height)
    }

    /** The bar stays away with the keyboard open: no empty strip may stay in its place. */
    @Test
    fun `a bar Compose never hears of leaves no strip under the panel (322)`() {
        val (without, with) = sizes(Insets.NONE, Insets.of(0, 0, 0, 63))
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        assertEquals(without.last(), with.last())
        assertEquals("it had made room at first", 2, with.size)
    }

    /** Landscape with 3-button navigation: the bar at the side is outside the keyboard's window. */
    @Test
    fun `a bar at the side takes no room from the panel (322)`() {
        sizes(Insets.NONE, Insets.of(0, 0, 126, 0))
        val done = rule.onAllNodesWithContentDescription(string(R.string.ime_done))
        assertEquals(done[0].getUnclippedBoundsInRoot().right, done[1].getUnclippedBoundsInRoot().right)
    }
}
