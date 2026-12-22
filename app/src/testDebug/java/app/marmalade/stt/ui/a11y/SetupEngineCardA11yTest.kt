package app.marmalade.stt.ui.a11y

import android.app.Application
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.marmalade.stt.R
import app.marmalade.stt.install.EngineRecommender
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SpeedTier
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.ui.formatBytes
import app.marmalade.stt.ui.onboarding.SetupCardKind
import app.marmalade.stt.ui.onboarding.SetupEngineCard
import app.marmalade.stt.ui.onboarding.lighterWhy
import app.marmalade.stt.ui.onboarding.recommendationWhy
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The setup guide's engine cards (#244): radios, one Download on the picked card, accessible. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class SetupEngineCardA11yTest {
    @get:Rule
    val rule = createComposeRule()

    private val ultra = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))
    private val small = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_110M))
    private val canary = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.CANARY_180M))

    private fun show() = rule.setThemedContent {
        var picked by remember { mutableStateOf(ultra.id) }
        val recommendation = EngineRecommender.Recommendation(ultra, EngineRecommender.Reason.BEST_FIT, "en", true)
        Column(Modifier.selectableGroup()) {
            for ((engine, kind) in listOf(ultra to SetupCardKind.RECOMMENDED, small to SetupCardKind.LIGHTER, canary to SetupCardKind.OTHER)) {
                SetupEngineCard(
                    engine = engine,
                    kind = kind,
                    why = when (kind) {
                        SetupCardKind.RECOMMENDED -> recommendationWhy(recommendation)
                        SetupCardKind.LIGHTER -> lighterWhy(small, ultra)
                        SetupCardKind.SLOW_ONLY, SetupCardKind.OTHER -> null
                    },
                    alsoWrites = if (engine == ultra) listOf("de") else emptyList(),
                    languages = listOf("en"),
                    selected = engine.id == picked,
                    installState = InstallState.NotInstalled,
                    speedTier = SpeedTier.FAST,
                    onSelect = { picked = engine.id },
                    onAction = {},
                )
            }
        }
    }

    /** What TalkBack and Voice Access call the card's Download. */
    private fun download(engine: SttEngineDescriptor) =
        string(R.string.a11y_engine_download_named, engine.displayName, formatBytes(engine.sizeBytes, Locale.US))

    @Test
    fun `the recommended card is picked with the one Download, and tapping another picks it`() {
        show()
        rule.onAllNodes(hasRole(Role.RadioButton)).assertCountEquals(3)
        rule.onNodeWithText(ultra.displayName, substring = true, useUnmergedTree = true).assertExists()
        rule.onAllNodes(hasContentDescription(download(ultra))).assertCountEquals(1)
        rule.onAllNodes(hasContentDescription(download(small))).assertCountEquals(0)
        rule.onNodeWithText("Also transcribes: German", substring = true).assertExists()
        rule.assertAccessible()

        rule.onNodeWithText(string(R.string.setup_engine_lighter_pill), substring = true).performClick()
        rule.onAllNodes(hasContentDescription(download(small))).assertCountEquals(1)
        rule.onAllNodes(hasContentDescription(download(ultra))).assertCountEquals(0)
        rule.onNodeWithText(string(R.string.setup_engine_lighter_pill), substring = true).assertIsSelected()
        rule.onNodeWithText(string(R.string.engine_badge_recommended), substring = true).assertIsNotSelected()
        rule.assertAccessible()
    }

    /** #264: turbo's own card where it is the only engine for the user's language, picked first, accessible. */
    @Test
    fun `the only-engine card says so and is accessible`() {
        val turbo = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.WHISPER_TURBO))
        rule.setThemedContent {
            Column(Modifier.selectableGroup()) {
                SetupEngineCard(
                    engine = turbo,
                    kind = SetupCardKind.SLOW_ONLY,
                    why = null,
                    alsoWrites = emptyList(),
                    languages = listOf("he"),
                    selected = true,
                    installState = InstallState.NotInstalled,
                    speedTier = SpeedTier.SLOW,
                    onSelect = {},
                    onAction = {},
                    slowOnlyFor = listOf("he"),
                )
            }
        }
        rule.onNodeWithText(string(R.string.engine_badge_only_engine, "Hebrew"), substring = true).assertExists()
        rule.onAllNodes(hasContentDescription(download(turbo))).assertCountEquals(1)
        rule.assertAccessible()
    }

    /** #301: two cards with a download under way have the same buttons; each says whose it is. */
    @Test
    fun `a downloading and a paused card's buttons name their engine`() {
        rule.setThemedContent {
            Column(Modifier.selectableGroup()) {
                for ((engine, state) in listOf(
                    ultra to InstallState.Downloading(1_000_000, ultra.sizeBytes, "encoder"),
                    small to InstallState.Paused(1_000_000, small.sizeBytes),
                )) {
                    SetupEngineCard(
                        engine = engine,
                        kind = SetupCardKind.OTHER,
                        why = null,
                        alsoWrites = emptyList(),
                        languages = listOf("en"),
                        selected = engine == ultra,
                        installState = state,
                        speedTier = SpeedTier.FAST,
                        onSelect = {},
                        onAction = {},
                    )
                }
            }
        }
        for ((label, engine) in listOf(
            R.string.engine_action_cancel to ultra,
            R.string.engine_action_resume to small,
            R.string.engine_action_remove_download to small,
        )) {
            rule.onNodeWithContentDescription(string(R.string.a11y_engine_action_named, string(label), engine.displayName)).assertExists()
        }
        rule.assertAccessible()
    }
}
