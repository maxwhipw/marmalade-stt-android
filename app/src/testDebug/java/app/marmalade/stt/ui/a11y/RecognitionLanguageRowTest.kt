package app.marmalade.stt.ui.a11y

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.ui.screen.SpeechSection
import java.util.Locale
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings → Recognition language's text (#205): its choices, and the note on an engine that ignores it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class RecognitionLanguageRowTest {
    @get:Rule
    val rule = createComposeRule()

    private val saved = Locale.getDefault()

    @After
    fun restoreLocale() = Locale.setDefault(saved)

    private val onUltra = SpeechPrefs(
        selectedEngineId = SttEngineCatalog.PARAKEET_ULTRA,
        recommendedEngineId = SttEngineCatalog.COHERE_2_NANO,
    )

    private fun show(prefs: SpeechPrefs) =
        rule.setThemedContent { SpeechSection(prefs = prefs, onRecognitionLanguageChange = {}, onKeepModelLoadedChange = {}) }

    @Test
    fun `on Parakeet Ultra the row says it ignores the setting and points to the Nano`() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        show(onUltra)
        rule.onNodeWithText("Languages you speak (Polish)", substring = true).assertExists()
        rule.onNodeWithText(
            "Parakeet Ultra doesn't use this setting: it works out the language itself. " +
                "Cohere Transcribe 2 Nano listens for Polish.",
            substring = true,
        ).assertExists()
        rule.assertAccessible()
    }

    @Test
    fun `the dialog offers your languages, then Detect automatically`() {
        Locale.setDefault(Locale.forLanguageTag("en-US"))
        show(SpeechPrefs(selectedEngineId = SttEngineCatalog.COHERE_2_NANO))
        // Nano takes the language: no note.
        rule.onAllNodes(hasText("doesn't use this setting", substring = true)).assertCountEquals(0)
        rule.onNodeWithText("Recognition language").performClick()
        rule.onNodeWithText("Languages you speak (English)").assertExists()
        rule.onNodeWithText("Detect automatically").assertExists()
    }

    /** #244, Max's card R: Auto stands for the user's languages, and with several the Nano detects among them. */
    @Test
    fun `Auto names the user's languages, and with several points to no engine told one`() {
        Locale.setDefault(Locale.forLanguageTag("en-US"))
        show(onUltra.copy(autoLanguages = listOf("el-GR", "en-US")))
        rule.onNodeWithText("Languages you speak (Greek, English)", substring = true).assertExists()
        rule.onAllNodes(hasText("Nano listens for", substring = true)).assertCountEquals(0)
    }

    @Test
    fun `Detect automatically names itself and points nowhere`() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        show(onUltra.copy(recognitionLanguage = SpeechPrefs.DETECT))
        rule.onNodeWithText("Detect automatically", substring = true).assertExists()
        rule.onNodeWithText("Parakeet Ultra doesn't use this setting: it works out the language itself.", substring = true)
            .assertExists()
        rule.onAllNodes(hasText("Nano listens for", substring = true)).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "pl-$A11Y_QUALIFIERS")
    fun `the Polish translation renders with the language in the nominative`() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        show(onUltra)
        rule.onNodeWithText("Języki, którymi mówisz (polski)", substring = true).assertExists()
        rule.onNodeWithText(
            "Parakeet Ultra nie korzysta z tego ustawienia: sam wykrywa język. " +
                "Cohere Transcribe 2 Nano słucha języka: polski.",
            substring = true,
        ).assertExists()
    }
}
