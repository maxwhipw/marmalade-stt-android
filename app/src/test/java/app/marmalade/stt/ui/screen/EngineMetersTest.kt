package app.marmalade.stt.ui.screen

import app.marmalade.stt.R
import app.marmalade.stt.install.EngineQuality
import app.marmalade.stt.install.QualityRating
import app.marmalade.stt.install.SpeedTier
import app.marmalade.stt.install.SttEngineCatalog
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineMetersTest {

    /** #227: accuracy in the language itself, from SCORES; never another language's rating. */
    @Test
    fun `accuracy is rated in each language, untested there, or not offered`() {
        val nano = engine(SttEngineCatalog.COHERE_2_NANO)
        val turbo = engine(SttEngineCatalog.WHISPER_TURBO)
        val small = engine(SttEngineCatalog.PARAKEET_110M)
        // Measured: the stars of its own error there.
        assertEquals(
            Accuracy.Rated(EngineQuality.stars("el", EngineQuality.error(nano.id, "el")!!)),
            engineAccuracy(nano, "el"),
        )
        // Offered but never measured there (Whisper in Catalan): untested, not its English rating.
        assertNull(EngineQuality.error(turbo.id, "ca"))
        assertEquals(Accuracy.Untested, engineAccuracy(turbo, "ca"))
        // Not offered (an English-only engine in Greek): no line.
        assertNull(engineAccuracy(small, "el"))
    }

    @Test
    fun `accuracy lines keep the languages' order and drop the ones not offered`() {
        val turbo = engine(SttEngineCatalog.WHISPER_TURBO)
        val small = engine(SttEngineCatalog.PARAKEET_110M)
        assertEquals(listOf("es", "ca", "en"), accuracyLines(turbo, listOf("es", "ca", "en", "ca")).map { it.first })
        assertEquals(listOf("en"), accuracyLines(small, listOf("el", "en")).map { it.first })
        assertTrue(accuracyLines(small, listOf("el")).isEmpty())
    }

    /** D5a where it fits; the key above the languages, then each bar under its name, where it doesn't. */
    @Test
    fun `the grid steps down when its lines don't fit`() {
        // key 80, name 60, bars 82, gaps 12: the grid needs 246.
        assertEquals(MeterLayout.GRID, meterLayout(available = 246, keyWidth = 80, nameWidth = 60, bars = 82, gap = 12))
        assertEquals(MeterLayout.KEY_ABOVE, meterLayout(available = 245, keyWidth = 80, nameWidth = 60, bars = 82, gap = 12))
        assertEquals(MeterLayout.KEY_ABOVE, meterLayout(available = 154, keyWidth = 80, nameWidth = 60, bars = 82, gap = 12))
        assertEquals(MeterLayout.STACKED, meterLayout(available = 153, keyWidth = 80, nameWidth = 60, bars = 82, gap = 12))
    }

    /** The lab's defaults (#227, head 2026-12-20), each one switch. */
    @Test
    fun `untested languages show, the near-best floor is three bars`() {
        assertTrue(UNTESTED_SHOWN)
        assertEquals(3, EngineQuality.NEAR_BEST_MIN_STARS)
        assertEquals(5, METER_BARS)
        assertEquals(5, SpeedTier.FASTEST.meterFill)
        assertEquals(1, SpeedTier.SLOW.meterFill)
    }

    private fun engine(id: String) = checkNotNull(SttEngineCatalog.byId(id)) { id }

    /** #227 Q4 (Max 2026-12-20): the floor holds unless the error rate is over 15 % (2 bars at most) or 20 % (1). */
    @Test
    fun `a truly bad error rate caps the bars, the best engine's too`() {
        assertEquals(3, meterCap(3, 15.0))
        assertEquals(2, meterCap(3, 15.1))
        assertEquals(2, meterCap(2, 20.0))
        assertEquals(1, meterCap(3, 20.1))
        assertEquals(1, meterCap(1, 40.0))
        for ((language, scores) in EngineQuality.SCORES) for (id in scores.scores.keys) {
            val engine = SttEngineCatalog.byId(id) ?: continue
            val error = EngineQuality.error(id, language) ?: continue
            val stars = (engineAccuracy(engine, language) as? Accuracy.Rated)?.stars ?: continue
            if (error > 20.0) assertTrue("$id $language $error", stars <= 1)
            if (error > 15.0) assertTrue("$id $language $error", stars <= 2)
        }
    }

    @Test
    fun `the quality source names the tests behind the rating`() {
        assertEquals(QualitySource(R.string.engine_quality_source_english, null), qualitySource(QualityRating(5, "en")))
        assertEquals(QualitySource(R.string.engine_quality_source_fleurs, "fr"), qualitySource(QualityRating(3, "fr")))
        assertEquals(QualitySource(R.string.engine_quality_source_fleurs, "hi"), qualitySource(QualityRating(2, "hi")))
        // Chinese and Korean name their second set (#50).
        assertEquals(
            QualitySource(R.string.engine_quality_source_two_sets, "zh", listOf("FLEURS", "AISHELL-1")),
            qualitySource(QualityRating(4, "zh")),
        )
        assertEquals(
            QualitySource(R.string.engine_quality_source_two_sets, "ko", listOf("FLEURS", "Zeroth-Korean")),
            qualitySource(QualityRating(4, "ko")),
        )
        assertEquals(QualitySource(R.string.engine_quality_source_none, null), qualitySource(null))
    }

    @Test
    fun `one language is named, several are counted`() {
        assertEquals(LanguagesLabel.One("en"), languagesLabel(setOf("en")))
        assertEquals(LanguagesLabel.Many(4), languagesLabel(setOf("en", "es", "de", "fr")))
    }

    @Test
    fun `the languages list is by name, alphabetically`() {
        assertEquals(listOf("English", "French", "German", "Spanish"), sortedLanguageNames(setOf("fr", "en", "de", "es"), Locale.US))
        assertEquals(listOf("Deutsch", "Englisch"), sortedLanguageNames(setOf("en", "de"), Locale.GERMANY))
    }

    /** #51: the UI locale's collation, not a code-point compare ("Árabe" sorted after "Vietnamita"). */
    @Test
    fun `language names sort by the UI locale's collation`() {
        val es = Locale.forLanguageTag("es")
        assertEquals(listOf("Alemán", "Árabe", "Inglés", "Vietnamita"), sortedLanguageNames(setOf("vi", "ar", "en", "de"), es))
        assertEquals(listOf("de", "ar", "en", "vi"), sortedLanguageCodes(setOf("vi", "ar", "en", "de"), es))
        // Japanese collation ignores the voicing mark first: ドイツ before トルコ, ベトナム before
        // ヘブライ. Code points put the unvoiced ト and ヘ first.
        assertEquals(
            listOf("アラビア語", "ドイツ語", "トルコ語", "ベトナム語", "ヘブライ語"),
            sortedLanguageNames(setOf("he", "vi", "tr", "de", "ar"), Locale.JAPANESE),
        )
    }

    /** #89: the info dialog's language picker lists Auto-detect, then the languages by name in the UI language. */
    @Test
    fun `engine language pickers list auto first, then by name`() {
        fun picker(id: String, locale: Locale) =
            sortedLanguageChoices(SttEngineCatalog.byId(id)!!.languageOptions!!.codes, locale)
        assertEquals(
            listOf(
                "", "ar", "zh", "nl", "en", "fr", "de", "gu", "he", "hi", "id", "it", "ja", "kn", "ko", "mr", "nb", "pl", "pt",
                "ru", "es", "te", "tr", "ur", "vi",
            ),
            picker("whisper-turbo", Locale.ENGLISH),
        )
        assertEquals(
            listOf(
                "", "ar", "zh", "de", "en", "fr", "gu", "he", "hi", "id", "it", "ja", "kn", "ko", "mr", "nl", "nb", "pl", "pt",
                "ru", "es", "te", "tr", "ur", "vi",
            ),
            picker("whisper-turbo", Locale.GERMAN),
        )
        val qwen3 = picker(SttEngineCatalog.QWEN3, Locale.ENGLISH)
        assertEquals("", qwen3.first())
        assertEquals(SttEngineCatalog.byId(SttEngineCatalog.QWEN3)!!.languageOptions!!.codes.toSet(), qwen3.toSet())
        assertEquals(sortedLanguageNames(qwen3.drop(1), Locale.ENGLISH), qwen3.drop(1).map { languageName(it, Locale.ENGLISH) })
        // Canary has no Auto-detect: just the four, by name.
        assertEquals(listOf("en", "fr", "de", "es"), picker("canary-180m-flash", Locale.ENGLISH))
        assertEquals(listOf("de", "es", "fr", "en"), picker("canary-180m-flash", Locale.forLanguageTag("es")))
    }

    /** Names in the UI's language: an English UI on a Russian phone says "German", not "немецкий". */
    @Test
    fun `language names are in the given locale, not the phone's`() {
        val phone = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ru"))
            assertEquals("German", languageName("de", Locale.ENGLISH))
            assertEquals("alemán", languageNameInText("de", Locale.forLanguageTag("es")))
        } finally {
            Locale.setDefault(phone)
        }
    }
}
