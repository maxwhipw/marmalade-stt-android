package app.marmalade.stt.ui.onboarding

import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.SttEngineCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoDetectedLanguagesTest {

    private fun engine(id: String) = checkNotNull(SttEngineCatalog.byId(id))

    @Test
    fun `a multilingual engine that detects the language itself gives its count`() {
        val parakeet = SttEngineCatalog.default
        assertEquals(EngineLanguages.of(parakeet).size, autoDetectedLanguages(parakeet))
        val omnilingual = engine(SttEngineCatalog.OMNILINGUAL)
        assertEquals(EngineLanguages.of(omnilingual).size, autoDetectedLanguages(omnilingual))
    }

    @Test
    fun `a one-language engine gets no sentence`() {
        assertNull(autoDetectedLanguages(engine("parakeet-tdt-110m-en")))
    }

    @Test
    fun `an engine held to the user's languages gets no sentence`() {
        // Canary 180M Flash starts on English until the user picks another.
        assertNull(autoDetectedLanguages(engine("canary-180m-flash")))
        // These are told the user's language on Auto, or detect among theirs (#205, #247).
        for (id in listOf(
            SttEngineCatalog.COHERE_2_NANO, SttEngineCatalog.WHISPER_TURBO, SttEngineCatalog.QWEN3,
            SttEngineCatalog.NEMOTRON_35_1120MS, SttEngineCatalog.GIGAAM_MULTILINGUAL,
        )) {
            assertNull(id, autoDetectedLanguages(engine(id)))
        }
    }
}
