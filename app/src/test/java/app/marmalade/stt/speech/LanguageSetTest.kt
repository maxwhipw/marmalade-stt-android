package app.marmalade.stt.speech

import app.marmalade.stt.install.EngineFamily
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.FileRole
import app.marmalade.stt.install.SttEngineCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #247, #316, sherpa patches 0018 and 0019: an engine that detects among the user's languages gets them as its model reads them. */
class LanguageSetTest {

    private fun engine(id: String) = checkNotNull(SttEngineCatalog.byId(id))
    private val nano = engine(SttEngineCatalog.COHERE_2_NANO)
    private val turbo = engine(SttEngineCatalog.WHISPER_TURBO)
    private val qwen = engine(SttEngineCatalog.QWEN3)
    private val canary = engine(SttEngineCatalog.CANARY_1B_V2)

    @Test
    fun `the option names each language in the model's form, with its bonus`() {
        assertEquals("en,pl:4.0", languageSetOption(nano, listOf("en", "pl")))
        assertEquals("en,no,tl", languageSetOption(turbo, listOf("en", "nb", "fil")))
        // Turbo hears Cantonese as Chinese; Qwen3 tells them apart.
        assertEquals("en,zh", languageSetOption(turbo, listOf("en", "yue")))
        assertEquals("English,Cantonese", languageSetOption(qwen, listOf("en", "yue")))
        assertEquals("da:1.5,en", languageSetOption(canary, listOf("da", "en")))
        assertEquals("", languageSetOption(nano, emptyList()))
        // 180M's language tokens carry no probability.
        assertEquals("", languageSetOption(engine(SttEngineCatalog.CANARY_180M), listOf("de", "en")))
        assertEquals("", languageSetOption(engine(SttEngineCatalog.NEMOTRON_35_1120MS), listOf("en", "hi")))
        // The 2B isn't the Nano: no bonus was measured for it.
        assertEquals("en,pl", languageSetOption(SttEngineCatalog.cohere2, listOf("en", "pl")))
    }

    @Test
    fun `it is sent only while no language is told`() {
        val set = "en,pl:4.0"
        assertEquals(set, offlineStreamOptions(EngineFamily.COHERE_TRANSCRIBE, "", 5.0, languages = set)["languages"])
        assertEquals(null, offlineStreamOptions(EngineFamily.COHERE_TRANSCRIBE, "pl", 5.0, languages = set)["languages"])
        assertTrue("languages" !in offlineStreamOptions(EngineFamily.COHERE_TRANSCRIBE, "", 5.0))
        assertEquals(mapOf("languages" to "da:1.5,en"), offlineStreamOptions(EngineFamily.CANARY, "", 5.0, languages = "da:1.5,en"))
        assertTrue(offlineStreamOptions(EngineFamily.CANARY, "da", 5.0, languages = "da:1.5,en").isEmpty())
        // Beside the family's other options.
        assertEquals("clean", offlineStreamOptions(EngineFamily.COHERE_TRANSCRIBE, "", 5.0, languages = set)[COHERE_TRANSCRIPT_MODE])
        assertEquals("English,Polish", offlineStreamOptions(EngineFamily.QWEN3_ASR, "", 5.0, languages = "English,Polish")["languages"])
        assertEquals(WHISPER_LOOP_GUARD, offlineStreamOptions(EngineFamily.WHISPER, "", 5.0, languages = "en,pl")["loop_guard"])
    }

    /**
     * The bonuses are what this very model does on noise. If this fails, the Nano's files changed: run
     * `tools/cohere2/language_prior.py` on the new ones, then update the map, its hashes and asr-bench's copy.
     */
    @Test
    fun `the Nano's bonuses belong to the files in the catalog and cover its languages`() {
        val files = nano.files.filter { it.role == FileRole.ENCODER || it.role == FileRole.DECODER }.map { it.sha256 }.toSet()
        assertEquals(SttEngineCatalog.COHERE_NANO_LANGUAGE_BONUS_FILES, files)
        assertEquals(EngineLanguages.of(nano), SttEngineCatalog.COHERE_NANO_LANGUAGE_BONUS.keys)
        assertEquals(SttEngineCatalog.COHERE_NANO_LANGUAGE_BONUS, nano.languageOptions?.setBonus)
        assertTrue(SttEngineCatalog.engines.filter { it != nano && it != canary }.all { it.languageOptions?.setBonus.orEmpty().isEmpty() })
    }

    /** The same for Canary 1B v2 (#316): `canary_set_study.py prior` on the new files. */
    @Test
    fun `Canary's bonuses belong to the files in the catalog and cover its languages`() {
        val files = canary.files.filter { it.role == FileRole.ENCODER || it.role == FileRole.DECODER }.map { it.sha256 }.toSet()
        assertEquals(SttEngineCatalog.CANARY_1B_V2_LANGUAGE_BONUS_FILES, files)
        assertEquals(EngineLanguages.of(canary), SttEngineCatalog.CANARY_1B_V2_LANGUAGE_BONUS.keys)
        assertEquals(SttEngineCatalog.CANARY_1B_V2_LANGUAGE_BONUS, canary.languageOptions?.setBonus)
    }
}
