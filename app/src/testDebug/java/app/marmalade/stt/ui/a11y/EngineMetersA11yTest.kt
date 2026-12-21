package app.marmalade.stt.ui.a11y

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import app.marmalade.stt.R
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.EngineQuality
import app.marmalade.stt.install.EngineRecommender
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.ui.onboarding.SetupCardKind
import app.marmalade.stt.ui.onboarding.SetupEngineCard
import app.marmalade.stt.ui.onboarding.recommendationWhy
import app.marmalade.stt.ui.screen.EngineCard
import app.marmalade.stt.ui.screen.EngineDetails
import app.marmalade.stt.ui.screen.EngineRow
import app.marmalade.stt.ui.theme.MarmaladeSttTheme
import app.marmalade.stt.ui.theme.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The engine meters (#227's D5a) on every surface that draws them: the
 * Engines tab's card and row, the details dialog and the setup guide's card.
 * A Spanish + Catalan + English speaker on Auto: Whisper turbo writes all
 * three and was never tested in Catalan; Parakeet Ultra doesn't write Catalan.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class EngineMetersA11yTest {
    @get:Rule
    val rule = createComposeRule()

    private val turbo = engine(SttEngineCatalog.WHISPER_TURBO)
    private val ultra = engine(SttEngineCatalog.PARAKEET_ULTRA)
    private val prefs = SpeechPrefs(autoLanguages = listOf("es-ES", "ca-ES", "en-GB"))
    private val languages = listOf("es", "ca", "en")

    /** All four, in a scrolling column: past the window's bottom they'd be laid out at no height. */
    @Composable
    private fun Surfaces(engine: SttEngineDescriptor) = Column(Modifier.verticalScroll(rememberScrollState())) {
        EngineCard(engine = engine, state = InstallState.NotInstalled, prefs = prefs, onUse = {}, onShowMore = {}, onAction = {})
        EngineRow(engine = engine, state = InstallState.Installed, prefs = prefs, onSelect = {}, onShowMore = {}, onAction = {})
        EngineDetails(
            engine = engine,
            state = InstallState.NotInstalled,
            prefs = prefs,
            checking = false,
            snackbarHostState = remember { SnackbarHostState() },
            onAction = {},
            onChooseLanguage = {},
            onOpenLicense = {},
            onDismiss = {},
        )
        SetupEngineCard(
            engine = engine,
            kind = SetupCardKind.RECOMMENDED,
            why = recommendationWhy(EngineRecommender.Recommendation(engine, EngineRecommender.Reason.BEST_FIT, "es", true)),
            alsoWrites = emptyList(),
            languages = languages,
            selected = true,
            installState = InstallState.NotInstalled,
            speedTier = prefs.speedTier(engine),
            onSelect = {},
            onAction = {},
        )
    }

    /** Every preset, light and dark (#227's "in every theme"); SYSTEM is Material You on this SDK. */
    @Test
    fun `the meters pass the checker in every theme`() {
        val theme = mutableStateOf(ThemePreset.MARMALADE to false)
        rule.setContent {
            val (preset, dark) = theme.value
            MarmaladeSttTheme(darkTheme = dark, themePreset = preset) {
                Surface(color = MaterialTheme.colorScheme.surface) { Surfaces(turbo) }
            }
        }
        val problems = ThemePreset.entries.flatMap { preset ->
            listOf(false, true).flatMap { dark ->
                theme.value = preset to dark
                rule.accessibilityProblems().map { "$preset ${if (dark) "dark" else "light"}: $it" }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /** One description per meter, read as part of the card's one stop: speed once, accuracy per language. */
    @Test
    fun `each meter has its description, merged into the card`() {
        rule.setThemedContent {
            EngineCard(engine = turbo, state = InstallState.NotInstalled, prefs = prefs, onUse = {}, onShowMore = {}, onAction = {})
        }
        val tier = checkNotNull(prefs.speedTier(turbo))
        val speed = string(R.string.a11y_engine_speed_of, tier.meterFill, 5)
        val spanish = string(
            R.string.a11y_engine_accuracy_of,
            "Spanish",
            EngineQuality.stars("es", checkNotNull(EngineQuality.error(turbo.id, "es"))),
            5,
        )
        val catalan = string(R.string.a11y_engine_accuracy_untested, "Catalan")
        val card = rule.onNode(hasText(turbo.displayName, substring = true) and hasContentDescription(speed))
        val spoken = card.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals(listOf(speed, spanish, catalan), spoken.filter { it.startsWith("Speed") || it.startsWith("Accuracy") }.take(3))
        assertEquals(1, spoken.count { it.startsWith("Speed") })
    }

    /** No bars for a language the engine can't write: the card says so instead. */
    @Test
    fun `a language the engine doesn't write gets the note, not bars`() {
        rule.setThemedContent {
            EngineCard(engine = ultra, state = InstallState.NotInstalled, prefs = prefs, onUse = {}, onShowMore = {}, onAction = {})
        }
        rule.onNode(hasText(string(R.string.engine_card_language_missing, "Catalan"), substring = true)).assertExists()
        rule.onAllNodes(hasContentDescription("Catalan", substring = true)).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        rule.onNode(hasContentDescription(string(R.string.a11y_engine_accuracy_of, "English", EngineQuality.stars("en", EngineQuality.error(ultra.id, "en")!!), 5)))
            .assertExists()
    }

    /** 320 dp at 200 % font: every meter line stays inside the screen, and nothing breaks the checker. */
    @Test
    @Config(qualifiers = "w320dp-h1600dp-port-xxhdpi", fontScale = 2.0f)
    fun `the meters fit a small phone at twice the font size`() {
        rule.setThemedContent { Surfaces(turbo) }
        rule.assertAccessible()
        val width = rule.onAllNodes(isRoot()).fetchSemanticsNodes().first().size.width
        val meters = rule.onAllNodes(meterLine, useUnmergedTree = true).fetchSemanticsNodes()
        // Card, row, dialog and setup card: speed and three languages each.
        assertEquals(16, meters.size)
        for (node in meters) {
            assertTrue("${node.config} ends at ${node.boundsInRoot.right} of $width", node.boundsInRoot.right <= width + 0.5f)
        }
    }

    private val meterLine = SemanticsMatcher("a meter line") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            .any { it.startsWith("Speed on this phone") || it.startsWith("Accuracy in") }
    }

    private fun engine(id: String) = checkNotNull(SttEngineCatalog.byId(id)) { id }
}
