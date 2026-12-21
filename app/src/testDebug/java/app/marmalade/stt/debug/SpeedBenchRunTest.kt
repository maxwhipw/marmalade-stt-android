package app.marmalade.stt.debug

import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.debug.SpeedBenchRun.Companion.AUTO_LANGUAGE
import app.marmalade.stt.debug.SpeedBenchRun.Companion.languagesFor
import app.marmalade.stt.install.LanguageOptions.Companion.AUTO
import app.marmalade.stt.install.SttEngineCatalog
import org.junit.Assert.assertEquals
import org.junit.Test

/** #178: the speed bench times each engine with the language hint and Whisper budget a user would get. */
class SpeedBenchRunTest {

    private val turbo = SttEngineCatalog.byId(SttEngineCatalog.WHISPER_TURBO)!!
    private val nemotron = SttEngineCatalog.byId(SttEngineCatalog.NEMOTRON_35_1120MS)!!

    @Test
    fun `no extra keeps the English hint, engines without a language setting get none`() {
        assertEquals("en" to "", languagesFor(turbo, null, null, "tr-TR"))
        assertEquals("en" to "", languagesFor(turbo, null, "ta", "ta-IN"))
        // As before #178, though Nemotron 3.5 offers no "en" (the app runs it on auto-detect).
        assertEquals("en" to "", languagesFor(nemotron, null, null, "tr-TR"))
        assertEquals(AUTO to "", languagesFor(nemotron, "en", null, "tr-TR"))
        val parakeet110m = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_110M)!!
        assertEquals("" to "", languagesFor(parakeet110m, null, null, "tr-TR"))
        assertEquals("" to "", languagesFor(parakeet110m, "tr", "tr", "tr-TR"))
    }

    @Test
    fun `turbo hinted runs the hint with no budget language, on auto it budgets for the spoken language`() {
        assertEquals("tr" to "", languagesFor(turbo, "tr", null, "en-US"))
        assertEquals("hi" to "", languagesFor(turbo, "hi", null, "en-US"))
        assertEquals(AUTO to "ta", languagesFor(turbo, AUTO_LANGUAGE, null, "ta-IN"))
        assertEquals(AUTO to "ta", languagesFor(turbo, AUTO_LANGUAGE, "ta", "en-US"))
        // Turkish and English budgets never pass 224, so they set none (as the app).
        assertEquals(AUTO to "", languagesFor(turbo, AUTO_LANGUAGE, "tr", "ta-IN"))
        assertEquals(AUTO to "", languagesFor(turbo, AUTO_LANGUAGE, null, "en-US"))
        // Only Whisper has a token budget.
        assertEquals(AUTO to "", languagesFor(nemotron, AUTO_LANGUAGE, "ta", "ta-IN"))
    }

    @Test
    fun `a code the engine does not offer falls back to its default`() {
        // Turbo can't write Malayalam (#108), so it isn't offered: auto-detect, budgeted by the spoken language.
        assertEquals(AUTO to "", languagesFor(turbo, "ml", null, "ta-IN"))
        assertEquals(AUTO to "ta", languagesFor(turbo, "ml", "ta", "en-US"))
        // Tamil isn't offered either (#108: hints hurt it), but its budget is.
        assertEquals(AUTO to "ta", languagesFor(turbo, "ta", null, "en-US"))
        val canary = SttEngineCatalog.byId(SttEngineCatalog.CANARY_180M)!!
        assertEquals("en" to "", languagesFor(canary, "tr", null, "tr-TR"))
        assertEquals("en" to "", languagesFor(canary, AUTO_LANGUAGE, null, "tr-TR"))
    }

    /** The same answer as the app's [SpeechPrefs.languageFor] / [SpeechPrefs.budgetLanguageFor], engine by engine. */
    @Test
    fun `matches the app's choice for every engine and language`() {
        val locales = listOf("en-US", "tr-TR", "ta-IN", "hi-IN", "ja-JP", "th-TH", "de-DE", "ml-IN", "iw-IL")
        for (d in SttEngineCatalog.engines) for (locale in locales) {
            // The bench's "auto" is Recognition language's Detect automatically (#205), on an engine that
            // detects (else the app takes the phone's language).
            if (d.languageOptions?.codes?.contains(AUTO) != false) {
                val prefs = SpeechPrefs(recognitionLanguage = SpeechPrefs.DETECT)
                assertEquals("${d.id} auto $locale", prefs.languageFor(d, locale) to prefs.budgetLanguageFor(d, locale), languagesFor(d, AUTO_LANGUAGE, null, locale))
            }
            for (code in listOf("en", "tr", "ta", "hi", "ja", "ml", "he")) {
                val prefs = SpeechPrefs(recognitionLanguage = code)
                assertEquals("${d.id} $code $locale", prefs.languageFor(d, locale) to prefs.budgetLanguageFor(d, locale), languagesFor(d, code, null, locale))
            }
        }
    }
}
