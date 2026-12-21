package app.marmalade.stt.install

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineRatingsTest {

    private fun engine(id: String) = SttEngineCatalog.byId(id)!!

    @Test
    fun `locale tags normalise to the language part and current codes`() {
        assertEquals("pt", EngineLanguages.normalize("pt-BR"))
        assertEquals("zh", EngineLanguages.normalize("zh_Hant_TW"))
        assertEquals("he", EngineLanguages.normalize("iw"))
        assertEquals("id", EngineLanguages.normalize("in-ID"))
        assertEquals("nb", EngineLanguages.normalize("no"))
        assertEquals("fil", EngineLanguages.normalize("tl-PH"))
        assertEquals("en", EngineLanguages.normalize("EN"))
    }

    @Test
    fun `language support`() {
        val parakeet = engine(SttEngineCatalog.PARAKEET_ULTRA)
        assertTrue(EngineLanguages.supports(parakeet, "de-DE"))
        assertFalse(EngineLanguages.supports(parakeet, "ja-JP"))
        // Nemotron 3.5: Hindi, Arabic and Vietnamese only (#37).
        val nemotron = engine(SttEngineCatalog.NEMOTRON_35_1120MS)
        for (code in listOf("hi-IN", "ar-EG", "vi-VN")) assertTrue(code, EngineLanguages.supports(nemotron, code))
        for (code in listOf("en", "ja-JP", "zh-CN", "ko", "tr", "nb", "es", "it", "el")) {
            assertFalse(code, EngineLanguages.supports(nemotron, code))
        }
        assertTrue(EngineLanguages.supports(engine("parakeet-tdt-110m-en"), "en-AU"))
        assertFalse(EngineLanguages.supports(engine("parakeet-tdt-110m-en"), "de"))
        assertTrue(EngineLanguages.supports(engine("canary-180m-flash"), "fr-CA"))
        assertFalse(EngineLanguages.supports(engine("canary-180m-flash"), "it"))
        // Qwen3-ASR: its 30 languages (#88), English included; not Norwegian or Hebrew.
        val qwen3 = engine(SttEngineCatalog.QWEN3)
        assertEquals(30, EngineLanguages.of(qwen3).size)
        for (code in listOf("en-US", "zh-Hant-TW", "yue", "ko", "th", "tl-PH", "fa", "mk")) {
            assertTrue(code, EngineLanguages.supports(qwen3, code))
        }
        for (code in listOf("nb", "he", "uk", "sw")) assertFalse(code, EngineLanguages.supports(qwen3, code))
        assertTrue(EngineLanguages.supports(engine("whisper-turbo"), "sw"))
    }

    @Test
    fun `every catalog engine has languages`() {
        for (e in SttEngineCatalog.engines) assertTrue(e.id, EngineLanguages.of(e).isNotEmpty())
    }

    @Test
    fun `English WER maps to stars`() {
        val table = listOf(6.7 to 5, 7.0 to 5, 7.01 to 4, 8.0 to 4, 8.4 to 3, 9.5 to 3, 10.3 to 2, 11.0 to 2, 13.0 to 1)
        for ((wer, stars) in table) assertEquals("WER $wer", stars, EngineQuality.englishStars(wer))
    }

    @Test
    fun `FLEURS WER maps to stars`() {
        val table = listOf(3.1 to 5, 5.0 to 5, 5.9 to 4, 8.0 to 4, 10.1 to 3, 13.8 to 2, 15.0 to 2, 16.2 to 1)
        for ((wer, stars) in table) assertEquals("WER $wer", stars, EngineQuality.fleursStars(wer))
    }

    @Test
    fun `CER maps to stars`() {
        val table = listOf(2.7 to 5, 4.0 to 5, 4.65 to 4, 5.95 to 4, 7.0 to 4, 8.1 to 3, 9.45 to 3, 10.0 to 3, 14.6 to 2, 23.3 to 1)
        for ((cer, stars) in table) assertEquals("CER $cer", stars, EngineQuality.cerStars(cer))
    }

    @Test
    fun `the rating is in the user's language when measured, else English`() {
        val ultra = engine(SttEngineCatalog.PARAKEET_ULTRA)
        assertEquals(QualityRating(5, "en"), EngineQuality.rating(ultra, "en-US"))
        assertEquals(QualityRating(5, "es"), EngineQuality.rating(ultra, "es-ES"))
        assertEquals(QualityRating(4, "de"), EngineQuality.rating(ultra, "de-DE"))
        assertEquals(QualityRating(5, "en"), EngineQuality.rating(engine("parakeet-tdt-110m-en"), "en-GB"))
        // Measured in Polish since #112 (10.1): no longer its English marker.
        assertEquals(QualityRating(3, "pl"), EngineQuality.rating(ultra, "pl-PL"))
        assertEquals(QualityRating(5, "en"), EngineQuality.rating(engine("canary-180m-flash"), "en")) // 6.3 (#117's v13 files)
        assertEquals(QualityRating(3, "de"), EngineQuality.rating(engine("canary-180m-flash"), "de"))
        // English engines on a Japanese phone: English.
        assertEquals(QualityRating(5, "en"), EngineQuality.rating(ultra, "ja-JP"))
    }

    /** #112: Canary 1B v2 and Ultra measured in all 25 of their languages. */
    @Test
    fun `Canary 1B v2 and Ultra are rated in the 21 other European languages (#112)`() {
        val ultra = engine(SttEngineCatalog.PARAKEET_ULTRA)
        val c1b = engine(SttEngineCatalog.CANARY_1B_V2)
        for (language in EngineLanguages.EUROPEAN_25) {
            assertEquals(language, language, EngineQuality.rating(ultra, language)?.language)
            assertEquals(language, language, EngineQuality.rating(c1b, language)?.language)
        }
        // Latvian: Canary 1B v2 17.6, the best there, floored to 3; Ultra 24.3, far behind, 1.
        assertEquals(QualityRating(3, "lv"), EngineQuality.rating(c1b, "lv-LV"))
        assertEquals(QualityRating(1, "lv"), EngineQuality.rating(ultra, "lv-LV"))
        // Greek, both with their final sigmas back (#105): 18.5 against Ultra's 23.8. Canary was the best Greek,
        // floored to 3, until Cohere Transcribe 2.0 Nano's 8.9 (#202, #240): now 1, as its scale says.
        assertEquals(QualityRating(1, "el"), EngineQuality.rating(c1b, "el-GR"))
        assertEquals(QualityRating(1, "el"), EngineQuality.rating(ultra, "el-GR"))
        // Italian, where Ultra is better: 3.8 (5) against 5.5 (4); Ukrainian 7.3 (4) against 14.7 (2).
        assertEquals(QualityRating(5, "it"), EngineQuality.rating(ultra, "it-IT"))
        assertEquals(QualityRating(4, "it"), EngineQuality.rating(c1b, "it-IT"))
        assertEquals(QualityRating(2, "uk"), EngineQuality.rating(c1b, "uk-UA"))
        // Finnish (#251): Canary 1B v2's shipped files 11.4 (3), and Ultra's 13.2 inside its margin (11.4 + 2),
        // so floored to 3, not its scale's 2.
        assertEquals(QualityRating(3, "fi"), EngineQuality.rating(c1b, "fi-FI"))
        assertEquals(QualityRating(3, "fi"), EngineQuality.rating(ultra, "fi-FI"))
        // English: 6.15, 5 stars.
        assertEquals(QualityRating(5, "en"), EngineQuality.rating(c1b, "en-US"))
    }

    @Test
    fun `markers are per language, with CER for Japanese, Chinese and Korean (#50)`() {
        val turbo = engine("whisper-turbo")
        assertEquals(QualityRating(3, "ja"), EngineQuality.rating(turbo, "ja-JP")) // 7.2 (#52)
        assertEquals(QualityRating(4, "ja"), EngineQuality.rating(engine(SttEngineCatalog.PARAKEET_JA), "ja-JP")) // 5.4
        assertEquals(QualityRating(3, "zh"), EngineQuality.rating(turbo, "zh-CN")) // 9.6 / 9.3
        assertEquals(QualityRating(4, "ko"), EngineQuality.rating(turbo, "ko-KR")) // 4.4 / 4.9
        assertEquals(QualityRating(1, "hi"), EngineQuality.rating(turbo, "hi-IN")) // 31.2
        assertEquals(QualityRating(4, "tr"), EngineQuality.rating(turbo, "tr-TR")) // 7.2 (#245; 8.3 until #259)
        assertEquals(QualityRating(3, "nb"), EngineQuality.rating(turbo, "no-NO")) // 9.2
        // Not measured in Thai: English.
        assertEquals(QualityRating(5, "en"), EngineQuality.rating(turbo, "th-TH"))
        val nemotron = engine(SttEngineCatalog.NEMOTRON_35_1120MS)
        assertEquals(QualityRating(3, "hi"), EngineQuality.rating(nemotron, "hi-IN")) // 14.4, the best (#80)
        assertEquals(QualityRating(3, "ar"), EngineQuality.rating(nemotron, "ar-EG")) // 10.6
        // 15.0: near turbo's 14.1 it was floored to 3 (#80); since the Nano's 6.5 (#202) it is 2, its scale.
        assertEquals(QualityRating(2, "vi"), EngineQuality.rating(nemotron, "vi-VN"))
    }

    @Test
    fun `only languages the engine is offered for get a marker`() {
        val nemotron = engine(SttEngineCatalog.NEMOTRON_35_1120MS)
        // Measured in English, Spanish, German, French, Japanese, Chinese, Korean, Turkish and Norwegian,
        // but offered for Hindi, Arabic and Vietnamese only (#37): elsewhere its Hindi marker (#76).
        for (code in listOf("en", "es", "de", "fr", "ja", "zh", "ko", "tr", "nb", "it")) {
            assertEquals(code, QualityRating(3, "hi"), EngineQuality.rating(nemotron, code))
        }
    }

    /**
     * Qwen3-ASR offered for all its languages (#88): rated by the same rules
     * as every engine, in each language it was measured in, else in English.
     */
    @Test
    fun `Qwen3-ASR is rated in each of its measured languages, else in English`() {
        val qwen3 = engine(SttEngineCatalog.QWEN3)
        val measured = mapOf(
            "en" to 5, // 2.0 / 6.5 / 7.6 / 10.6: mean 6.675
            "es" to 3, // 8.9
            "de" to 3, // 10.1
            "fr" to 1, // 16.2
            "ja" to 2, // CER 13.4 (#52)
            "zh" to 4, // CER 9.2 / 2.7, the best
            "ko" to 4, // CER 6.5 / 4.9
            "hi" to 1, // 27.3
            "ar" to 1, // 24.6
            "tr" to 1, // 29.3
            "vi" to 1, // 16.3: 1 on the scale (near turbo's 14.1, it was 3 until the Nano's 6.5, #202)
        )
        for ((code, stars) in measured) assertEquals(code, QualityRating(stars, code), EngineQuality.rating(qwen3, code))
        // Every other language of its 30 was not measured: its English marker, "Tested in English".
        for (code in EngineLanguages.of(qwen3) - measured.keys) {
            assertEquals(code, QualityRating(5, "en"), EngineQuality.rating(qwen3, code))
        }
        // A language it doesn't transcribe: English too, as for any engine offered for English.
        assertEquals(QualityRating(5, "en"), EngineQuality.rating(qwen3, "nb"))
    }

    @Test
    fun `an engine offered for neither the user's language nor English shows its main language (#76)`() {
        val parakeetJa = engine(SttEngineCatalog.PARAKEET_JA)
        // Was "Not rated" on an English phone; now "Tested in Japanese".
        assertEquals(QualityRating(4, "ja"), EngineQuality.rating(parakeetJa, "en-US"))
        assertEquals(QualityRating(4, "ja"), EngineQuality.rating(parakeetJa, "de"))
        // Nemotron 3.5's main language is Hindi (the first it is offered for), not its best-scoring Arabic.
        assertEquals(QualityRating(3, "hi"), EngineQuality.rating(engine(SttEngineCatalog.NEMOTRON_35_1120MS), "en"))
        // English still comes before the main language when the engine is offered for it.
        assertEquals(QualityRating(5, "en"), EngineQuality.rating(engine("whisper-turbo"), "th"))
        assertEquals(QualityRating(5, "en"), EngineQuality.rating(engine("canary-180m-flash"), "it"))
    }

    /**
     * #184: Omnilingual ASR against turbo on FLEURS and SVQ (CER, #180). Omnilingual's errors are a third to a
     * half of turbo's: three bars as the near-best (its CER means of 10–14 alone are two), turbo one, where its
     * card showed its English rating before. In the nine languages only Omnilingual writes, it is the best
     * there is: three bars. Elsewhere it shows its main language, Tamil.
     */
    @Test
    fun `Omnilingual leads turbo in its Indic languages and is rated in its own (#184)`() {
        val omni = engine(SttEngineCatalog.OMNILINGUAL)
        val turbo = engine("whisper-turbo")
        for (language in listOf("gu", "kn", "ta", "te")) {
            assertEquals(language, QualityRating(3, language), EngineQuality.rating(omni, "$language-IN"))
            assertEquals(language, QualityRating(1, language), EngineQuality.rating(turbo, language))
            assertTrue(language, EngineQuality.SCORES.getValue(language).characters)
            assertEquals(listOf("FLEURS", "SVQ"), EngineQuality.SCORES.getValue(language).sets)
        }
        for (language in listOf("ml", "ne", "pa", "as", "sd", "am", "ka", "my", "km")) {
            assertEquals(language, QualityRating(3, language), EngineQuality.rating(omni, language))
        }
        assertEquals(QualityRating(3, "ta"), EngineQuality.rating(omni, "fr-FR"))
        // Offered in Marathi and Swahili since #264 (#180's rows): rated in each. Armenian, measured too, isn't
        // offered (GigaAM Multilingual's): Omnilingual's main language for it.
        assertEquals(QualityRating(1, "mr"), EngineQuality.rating(turbo, "mr"))
        for (language in listOf("mr", "sw")) {
            assertTrue(language, language in EngineLanguages.OMNILINGUAL && language in EngineQuality.SCORES)
            assertEquals(language, language, EngineQuality.rating(omni, language)?.language)
        }
        assertEquals(QualityRating(3, "ta"), EngineQuality.rating(omni, "hy"))
    }

    /**
     * #202: Cohere Transcribe 2.0 Nano's quality bars, measured in each of its 14 languages (FLEURS and
     * LibriSpeech on the shipped 4/8-bit files since #240, from #230's run; #202's AMI, AISHELL-1 and Zeroth-Korean
     * on the 8-bit ones). Chinese is Good, a bar below Qwen3-ASR's Great: its AISHELL-1 trails (7.7 against 2.7).
     * The bars stay honest where Max chose it anyway. Arabic went from 4 to 5 with #240 (5.1 -> 5.0, within noise).
     */
    @Test
    fun `Cohere Nano is rated in each of its 14 languages (#202)`() {
        val nano = engine(SttEngineCatalog.COHERE_2_NANO)
        val expected = mapOf(
            "en" to 5, "es" to 5, "de" to 5, "it" to 5, "ja" to 5, "ar" to 5, // en: 1.4 / 4.1 / 6.0 / 7.9; ja CER 3.8; ar 5.0
            "fr" to 4, "pt" to 4, "nl" to 4, "vi" to 4, "ko" to 4, // ko: 4.6 / 5.3 CER
            "el" to 3, "pl" to 3, "zh" to 3, // el 8.9, the best Greek measured; zh 10.3 / 7.7 CER
        )
        assertEquals(SttEngineCatalog.COHERE_LANGUAGES.toSet(), expected.keys)
        for ((language, stars) in expected) assertEquals(language, QualityRating(stars, language), EngineQuality.rating(nano, language))
        assertEquals(4.85, EngineQuality.error(SttEngineCatalog.COHERE_2_NANO, "en")!!, 1e-9)
        assertEquals(9.0, EngineQuality.error(SttEngineCatalog.COHERE_2_NANO, "zh")!!, 1e-9)
        assertEquals(QualityRating(4, "zh"), EngineQuality.rating(engine(SttEngineCatalog.QWEN3), "zh"))
        // Greek: far ahead of Canary 1B v2 (18.5) and Ultra (23.8), which fall outside its margin.
        assertEquals(1, EngineQuality.rating(engine(SttEngineCatalog.CANARY_1B_V2), "el")!!.stars)
        // Not offered beyond its 14: a Hindi speaker sees its English bars.
        assertEquals(QualityRating(5, "en"), EngineQuality.rating(nano, "hi"))
    }

    /**
     * #208: GigaAM Multilingual is rated in its nine languages (#207's FLEURS, on its "auto" slot), GigaAM v4 in
     * Russian only; neither is offered for English, where neither was measured.
     */
    @Test
    fun `GigaAM is rated in its own languages (#208)`() {
        val ml = engine(SttEngineCatalog.GIGAAM_MULTILINGUAL)
        val v4 = engine(SttEngineCatalog.GIGAAM_V4)
        val expected = mapOf(
            "be" to 5, "ru" to 5, // 4.5, 4.3
            "kk" to 4, "ky" to 4, "uz" to 4, "az" to 4, "hy" to 4, // 5.2-6.5
            "ka" to 5, // CER 1.8
            "tg" to 3, // 11.0, the best Tajik measured
        )
        assertEquals(EngineLanguages.GIGAAM_MULTILINGUAL, expected.keys)
        for ((language, stars) in expected) assertEquals(language, QualityRating(stars, language), EngineQuality.rating(ml, language))
        assertEquals(QualityRating(5, "ru"), EngineQuality.rating(v4, "ru-RU"))
        assertEquals(setOf("ru"), EngineLanguages.of(v4))
        // Not offered beyond them: a Polish speaker sees Multilingual's Kazakh bars, v4's Russian ones.
        assertEquals(QualityRating(4, "kk"), EngineQuality.rating(ml, "pl"))
        assertEquals(QualityRating(5, "ru"), EngineQuality.rating(v4, "en"))
        // Turbo on auto-detect in these languages: a bar.
        for (language in listOf("kk", "uz", "be", "tg", "az")) {
            assertEquals(language, 1, EngineQuality.rating(engine("whisper-turbo"), language)!!.stars)
        }
        // Ultra's Russian from #207's run (6.4): Good.
        assertEquals(QualityRating(4, "ru"), EngineQuality.rating(engine(SttEngineCatalog.PARAKEET_ULTRA), "ru"))
    }

    /**
     * #234: X-ASR is rated in Chinese only, from #206's FLEURS (numbers as characters count against it) and AISHELL-1:
     * 7.5 against Qwen3-ASR's 5.95, inside the margin, so Good; the Nano's 8.95 is just outside it.
     */
    @Test
    fun `X-ASR is rated in Chinese only (#234)`() {
        val xasr = engine(SttEngineCatalog.XASR_ZH_EN)
        assertEquals(7.5, EngineQuality.error(SttEngineCatalog.XASR_ZH_EN, "zh")!!, 1e-9)
        assertTrue(EngineQuality.nearBest(7.5, 5.95))
        assertEquals(QualityRating(3, "zh"), EngineQuality.rating(xasr, "zh-CN"))
        assertEquals(QualityRating(3, "zh"), EngineQuality.rating(xasr, "zh-TW"))
        // An English speaker sees its Chinese bars: it isn't offered for English.
        assertEquals(QualityRating(3, "zh"), EngineQuality.rating(xasr, "en"))
        assertEquals(setOf("zh"), EngineLanguages.of(xasr))
    }

    /**
     * #259: kulak is rated in Turkish only, from #245's FLEURS run without an input gain: 10.1 against turbo's 7.2
     * (turbo without the clip the bench's pre-#177 build looped on), outside the margin, so its own scale: Good (3).
     */
    @Test
    fun `kulak is rated in Turkish only (#259)`() {
        val kulak = engine(SttEngineCatalog.KULAK_TR)
        assertEquals(setOf("tr"), EngineLanguages.of(kulak))
        assertEquals(10.1, EngineQuality.error(SttEngineCatalog.KULAK_TR, "tr")!!, 1e-9)
        assertFalse(EngineQuality.nearBest(10.1, 7.2))
        assertEquals(QualityRating(3, "tr"), EngineQuality.rating(kulak, "tr-TR"))
        // An English speaker sees its Turkish bars: it isn't offered for English.
        assertEquals(QualityRating(3, "tr"), EngineQuality.rating(kulak, "en"))
    }

    /** #234: X-ASR writes Simplified characters only; these phones and settings write Traditional ones. */
    @Test
    fun `Traditional Chinese is a Hant script or Taiwan, Hong Kong and Macau without one (#234)`() {
        for (tag in listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant", "zh-Hant-TW", "zh-Hant-CN", "zh_TW", "zh_Hant_HK")) {
            assertTrue(tag, EngineLanguages.isTraditionalChinese(tag))
        }
        for (tag in listOf("zh", "zh-CN", "zh-SG", "zh-Hans", "zh-Hans-TW", "zh-Hans-HK", "en-TW", "yue-HK", "yue", "ja-JP", "", "xx")) {
            assertFalse(tag, EngineLanguages.isTraditionalChinese(tag))
        }
    }

    /** #80 (Max): an engine about as good as the best measured in a language gets at least 3 stars. */
    @Test
    fun `a near-best engine gets at least three stars`() {
        assertEquals(3, EngineQuality.stars("hi", 14.4)) // the best Hindi: 2 on the FLEURS scale
        assertEquals(3, EngineQuality.stars("hi", 16.4)) // within 2 points of it
        assertEquals(3, EngineQuality.stars("hi", 17.2)) // 1.19x the best: inside the 1.2x margin
        assertEquals(1, EngineQuality.stars("hi", 27.3)) // Qwen3's Hindi: nowhere near
        assertEquals(1, EngineQuality.stars("hi", 17.3)) // just past the margin (17.28)
        // Vietnamese: turbo (14.1) and Nemotron (15.0) were the best and floored to 3 (#80), until Cohere
        // Transcribe 2.0 Nano's 6.5 (#202): on their scale now.
        assertEquals(2, EngineQuality.stars("vi", 15.0))
        assertEquals(4, EngineQuality.stars("vi", 6.5))
        // It only raises: near-best engines already above 3 keep their stars.
        assertEquals(5, EngineQuality.stars("es", 3.8))
        // Arabic was 3 already; a language with no measurements keeps its scale.
        assertEquals(QualityRating(3, "ar"), EngineQuality.rating(engine(SttEngineCatalog.NEMOTRON_35_1120MS), "ar"))
        assertEquals(2, EngineQuality.stars("th", 14.0))
        val turbo = engine("whisper-turbo")
        assertEquals(QualityRating(2, "vi"), EngineQuality.rating(turbo, "vi-VN"))
        assertEquals(QualityRating(1, "hi"), EngineQuality.rating(turbo, "hi-IN")) // 31.2, twice Nemotron's
    }

    @Test
    fun `an engine measured in none of its languages is not rated`() {
        val unmeasured = engine(SttEngineCatalog.PARAKEET_JA).copy(id = "unmeasured-ja")
        assertNull(EngineQuality.rating(unmeasured, "ja"))
        assertNull(EngineQuality.rating(unmeasured, "en"))
    }

    @Test
    fun `scores are means over the language's sets`() {
        assertEquals(5.95, EngineQuality.error("qwen3-asr-0-6b", "zh")!!, 1e-9)
        assertEquals(4.65, EngineQuality.error("whisper-turbo", "ko")!!, 1e-9)
        assertEquals(5.0, EngineQuality.error(SttEngineCatalog.PARAKEET_ULTRA, "en")!!, 1e-9)
        assertNull(EngineQuality.error("whisper-turbo", "it"))
        assertNull(EngineQuality.error("qwen3-asr-0-6b", "nb"))
    }

    @Test
    fun `the margin is 2 points or 1_2x, whichever is looser`() {
        assertTrue(EngineQuality.nearBest(3.8, 3.1)) // Ultra vs turbo, Spanish
        assertTrue(EngineQuality.nearBest(10.6, 10.3)) // Nemotron vs turbo, Arabic
        assertTrue(EngineQuality.nearBest(5.7, 4.65)) // Qwen3 vs turbo, Korean
        assertFalse(EngineQuality.nearBest(9.45, 5.95)) // turbo vs Qwen3, Chinese
        assertFalse(EngineQuality.nearBest(31.2, 14.4)) // turbo vs Nemotron, Hindi
        assertTrue(EngineQuality.nearBest(17.2, 14.4)) // 1.2x: 17.28
        assertFalse(EngineQuality.nearBest(17.3, 14.4))
        assertTrue(EngineQuality.nearBest(7.0, 5.0)) // 2 points: 7.0
        assertFalse(EngineQuality.nearBest(7.01, 5.0))
    }

    @Test
    fun `only catalog engines have scores, and every one has an English score`() {
        for ((language, scores) in EngineQuality.SCORES) {
            for (id in scores.scores.keys) assertTrue("$language $id", SttEngineCatalog.byId(id) != null)
        }
        assertTrue(EngineLanguages.BY_ENGINE.keys.all { SttEngineCatalog.byId(it) != null })
        // Every engine was measured in English, bar the Japanese-only Parakeet-ja
        // and Omnilingual ASR, not offered for English (#184), nor GigaAM (#208) and X-ASR (#234), whose English
        // wasn't measured.
        assertEquals(
            SttEngineCatalog.engines.map { it.id }.toSet() - SttEngineCatalog.PARAKEET_JA -
                SttEngineCatalog.OMNILINGUAL - SttEngineCatalog.GIGAAM_V4 - SttEngineCatalog.GIGAAM_MULTILINGUAL -
                SttEngineCatalog.XASR_ZH_EN - SttEngineCatalog.KULAK_TR,
            EngineQuality.SCORES.getValue("en").scores.keys,
        )
    }

    @Test
    fun `Recognition language offers every language a user engine transcribes`() {
        val choices = EngineLanguages.userChoices()
        // Parakeet Ultra's and Nemotron 3.5's languages, and Whisper turbo's ~100 (a user engine since #45),
        // which keeps Japanese, Chinese, Korean, Turkish and Norwegian now Nemotron dropped them (#37).
        for (code in listOf("en", "de", "el", "mt", "lv", "ja", "zh", "ko", "hi", "ar", "vi", "tr", "nb", "th", "id", "he", "sw")) {
            assertTrue(code, code in choices)
        }
        assertEquals(
            EngineLanguages.of(engine("whisper-turbo")) + EngineLanguages.of(engine(SttEngineCatalog.PARAKEET_ULTRA)) +
                EngineLanguages.OMNILINGUAL + EngineLanguages.GIGAAM_MULTILINGUAL,
            choices.toSet(),
        )
        assertTrue(EngineLanguages.NEMOTRON_35.all { it in choices })
        // Bengali and Lao are in Whisper's vocabulary, but turbo can't write them (#108) and Omnilingual ASR
        // isn't offered for them (#184: Lao in Thai script): no engine offers them. Omnilingual covers the rest
        // of the languages turbo can't write.
        assertEquals(setOf("bn", "lo"), EngineLanguages.WHISPER_TURBO_UNUSABLE.filterNot { it in choices }.toSet())
        for (code in listOf("ml", "am", "ka", "km", "my", "as", "sd", "ne", "pa")) assertTrue(code, code in choices)
        assertEquals(choices.sorted(), choices)
        assertEquals(choices.distinct(), choices)
    }

    /**
     * #240: a retired engine's languages aren't offered. Granite, the one retired engine, is a developer engine, which
     * doesn't count anyway, so this retires a user engine: Omnilingual ASR, the only one for Malayalam and eight more.
     */
    @Test
    fun `Recognition language leaves out a retired engine's languages (#240)`() {
        val retiredOmni = SttEngineCatalog.engines.map { if (it.id == SttEngineCatalog.OMNILINGUAL) it.copy(retired = true) else it }
        val choices = EngineLanguages.userChoices(retiredOmni)
        val others = SttEngineCatalog.engines.filter { !it.developer && it.id != SttEngineCatalog.OMNILINGUAL }
            .flatMap { EngineLanguages.of(it) }.toSet()
        val onlyOmni = EngineLanguages.OMNILINGUAL - others
        assertTrue(onlyOmni.toString(), "ml" in onlyOmni && "km" in onlyOmni)
        assertEquals(EngineLanguages.userChoices() - onlyOmni, choices)
    }
}
