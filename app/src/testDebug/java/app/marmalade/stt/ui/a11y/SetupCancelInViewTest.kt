package app.marmalade.stt.ui.a11y

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.marmalade.stt.R
import app.marmalade.stt.install.DownloadTrouble
import app.marmalade.stt.install.EngineRecommender.Reason
import app.marmalade.stt.install.EngineRecommender.Recommendation
import app.marmalade.stt.install.InstallFailure
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.NetworkProblem
import app.marmalade.stt.install.SetupChoices
import app.marmalade.stt.install.SpeedTier
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.ui.formatBytes
import app.marmalade.stt.ui.onboarding.ModelStep
import app.marmalade.stt.ui.onboarding.SetupEngineCard
import app.marmalade.stt.ui.screen.ModelFileActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The setup guide's Cancel (or Retry, Resume) stays in view when the download's status grows, up
 * to a blocked host's named message and the Import hint (#253). Native graphics: text wraps as on
 * a phone. The page sizes are what the guide's bars leave of a 412 x 915 and a 360 x 640 dp phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupCancelInViewTest {
    @get:Rule
    val rule = createComposeRule()

    private val ultra = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))
    private val small = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_110M))
    private val blocked = NetworkProblem(NetworkProblem.Kind.NOT_FOUND, "release-assets.githubusercontent.com")

    private lateinit var size: String
    private var state by mutableStateOf<InstallState>(InstallState.NotInstalled)

    @Test
    @Config(qualifiers = "w412dp-h915dp-port-420dpi")
    fun `in view on a 412 dp phone`() = staysInView(412.dp, 689.dp)

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-xhdpi")
    fun `in view on a short phone`() = staysInView(360.dp, 416.dp)

    @Test
    @Config(qualifiers = "w412dp-h915dp-port-420dpi")
    fun `a guide opened on a blocked download shows Cancel`() {
        state = downloading(DownloadTrouble.Unreachable(blocked))
        show(412.dp, 689.dp)
        assertInView(button(R.string.engine_action_cancel), 689.dp)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-xhdpi")
    fun `a user who scrolled away from Cancel stays where they are`() {
        show(360.dp, 416.dp)
        state = downloading(null)
        rule.waitForIdle()
        scrollBy(-10_000f)
        val before = button(R.string.engine_action_cancel).getUnclippedBoundsInRoot().top
        assertTrue("Cancel is still in view", before > 416.dp)

        state = downloading(DownloadTrouble.Unreachable(blocked))
        rule.waitForIdle()

        // The page's top is still where it was: Cancel is no higher than before.
        assertTrue(button(R.string.engine_action_cancel).getUnclippedBoundsInRoot().top >= before)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-xhdpi")
    fun `opening the step doesn't scroll to Download`() {
        show(360.dp, 416.dp)
        val opened = download().getUnclippedBoundsInRoot().top
        scrollBy(-10_000f)
        assertEquals(opened, download().getUnclippedBoundsInRoot().top)
    }

    private fun staysInView(width: Dp, height: Dp) {
        show(width, height)
        // The user scrolls down just far enough to tap Download.
        val below = download().getUnclippedBoundsInRoot().bottom - height
        if (below > 0.dp) scrollBy(with(rule.density) { below.toPx() } + 1f)

        val steps = listOf(
            downloading(null) to R.string.engine_action_cancel,
            downloading(DownloadTrouble.Stalled) to R.string.engine_action_cancel,
            downloading(DownloadTrouble.Unreachable(null)) to R.string.engine_action_cancel,
            downloading(DownloadTrouble.Unreachable(blocked)) to R.string.engine_action_cancel,
            InstallState.Failed("blocked", InstallFailure.NETWORK, network = blocked) to R.string.engine_action_retry,
            InstallState.Paused(DONE, ultra.sizeBytes) to R.string.engine_action_resume,
        )
        for ((next, action) in steps) {
            state = next
            rule.waitForIdle()
            assertInView(button(action), height)
        }
    }

    private fun assertInView(node: SemanticsNodeInteraction, height: Dp) {
        val bounds = node.getUnclippedBoundsInRoot()
        assertTrue("$state: the button is at ${bounds.top}..${bounds.bottom}, the page 0..$height", bounds.top >= 0.dp && bounds.bottom <= height)
    }

    private fun downloading(trouble: DownloadTrouble?) = InstallState.Downloading(DONE, ultra.sizeBytes, "encoder", trouble)

    private fun download() =
        rule.onNodeWithContentDescription(string(R.string.a11y_engine_download_named, ultra.displayName, size))

    private fun button(label: Int) = rule.onNodeWithContentDescription(string(R.string.a11y_engine_action_named, string(label), ultra.displayName))

    private fun scrollBy(y: Float) {
        rule.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, y) }
        rule.waitForIdle()
    }

    private fun show(width: Dp, height: Dp) {
        rule.setThemedContent {
            size = formatBytes(ultra.sizeBytes)
            Box(Modifier.size(width, height)) {
                ModelStep(
                    choices = SetupChoices(Recommendation(ultra, Reason.BEST_FIT, "en", true), lighter = small, others = emptyList()),
                    chosen = ultra.id,
                    chosenState = state,
                    stateOf = { if (it == ultra.id) state else InstallState.NotInstalled },
                    languages = listOf("en"),
                    allLanguages = listOf("en"),
                    languagesHeld = state is InstallState.Downloading,
                    loadFailed = false,
                    onRetry = {},
                    onChangeLanguages = {},
                    importFiles = ModelFileActions(null, {}, {}, {}, {}),
                ) { engine, kind, why ->
                    SetupEngineCard(
                        engine = engine,
                        kind = kind,
                        why = why,
                        alsoWrites = emptyList(),
                        languages = listOf("en"),
                        selected = engine.id == ultra.id,
                        installState = if (engine.id == ultra.id) state else InstallState.NotInstalled,
                        speedTier = SpeedTier.VERY_FAST,
                        onSelect = {},
                        onAction = {},
                        importBelow = engine.id == ultra.id,
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    private companion object {
        const val DONE = 123_000_000L
    }
}
