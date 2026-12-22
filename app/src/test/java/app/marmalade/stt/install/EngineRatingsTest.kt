package app.marmalade.stt.install

import app.marmalade.stt.ui.screen.Accuracy
import app.marmalade.stt.ui.screen.engineAccuracy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineRatingsTest {

    private fun engine(id: String) = SttEngineCatalog.byId(id)!!

    /** The accuracy bars [engine]'s card shows for [tag]: null where it isn't offered or wasn't tested. */
    private fun bars(engine: SttEngineDescriptor, tag: String): Int? =
        (engineAccuracy(engine, EngineLanguages.normalize(tag)) as? Accuracy.Rated)?.stars

    @Test
    fun `locale tags normalise to the language part and current codes`() {
        assertEquals("pt", EngineLanguages.normalize("pt-BR"))
        assertEquals("zh", EngineLanguages.normalize("zh_Hant_TW"))
        assertEquals("he", EngineLanguages.normalize("iw"))
        assertEquals("id", EngineLanguages.normalize("in-ID"))
        assertEquals("nb", EngineLanguages.normalize("no"))
        assertEquals("fil", EngineLanguages.normalize("tl-PH"))
        assertEquals("en", EngineLanguages.normalize("EN"))
        assertEquals("zh", EngineLanguages.normalize("cmn-Hans-CN"))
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
    fun `the bars are the language's own, and none where the engine isn't offered`() {
        val ultra = engine(SttEngineCatalog.PARAKEET_ULTRA)
        assertEquals(5, bars(ultra, "en-US"))
        assertEquals(5, bars(ultra, "es-ES"))
        assertEquals(5, bars(ultra, "de-DE"))
        assertEquals(5, bars(engine("parakeet-tdt-110m-en"), "en-GB"))
        // Measured in Polish since #112 (6.6, within the Nano's 6.3 + 2): Good.
        assertEquals(4, bars(ultra, "pl-PL"))
        assertEquals(5, bars(engine("canary-180m-flash"), "en")) // 5.8
        assertEquals(4, bars(engine("canary-180m-flash"), "de")) // 7.8
        // Not offered in Japanese: no bars, never its English ones.
        assertNull(engineAccuracy(ultra, "ja"))
    }

    /** #112: Canary 1B v2 and Ultra measured in all 25 of their languages. */
    @Test
    fun `Canary 1B v2 and Ultra are rated in the 21 other European languages (#112)`() {
        val ultra = engine(SttEngineCatalog.PARAKEET_ULTRA)
        val c1b = engine(SttEngineCatalog.CANARY_1B_V2)
        for (language in EngineLanguages.EUROPEAN_25) {
            for (engine in listOf(ultra, c1b)) {
                assertNotNull("${engine.id} $language", EngineQuality.error(engine.id, language))
                assertNotNull("${engine.id} $language", bars(engine, language))
            }
        }
        // Latvian: Canary 1B v2 14.9, the best there, floored to 3; Ultra 21.7, far behind, 1.
        assertEquals(3, bars(c1b, "lv-LV"))
        assertEquals(1, bars(ultra, "lv-LV"))
        // Greek, both with their final sigmas back (#105): 16.8 against Ultra's 22.3. Canary was the best Greek,
        // floored to 3, until Cohere Transcribe 2.0 Nano's 7.1 (#202, #240, #261): now 1, as its scale says.
        assertEquals(1, bars(c1b, "el-GR"))
        assertEquals(1, bars(ultra, "el-GR"))
        // Where Ultra is better: Italian 2.3 (5) against 4.2 (5); Ukrainian 5.6 (4) against 13.1 (2).
        assertEquals(5, bars(ultra, "it-IT"))
        assertEquals(5, bars(c1b, "it-IT"))
        assertEquals(4, bars(ultra, "uk-UA"))
        assertEquals(2, bars(c1b, "uk-UA"))
        // Finnish: Canary 1B v2 9.5 (3), and Ultra's 11.4 inside its margin (9.5 + 2),
        // so floored to 3, not its scale's 2.
        assertEquals(3, bars(c1b, "fi-FI"))
        assertEquals(3, bars(ultra, "fi-FI"))
        // English: 5.75, 5 stars.
        assertEquals(5, bars(c1b, "en-US"))
    }

    @Test
    fun `markers are per language, with CER for Japanese, Chinese and Korean (#50)`() {
        val turbo = engine("whisper-turbo")
        assertEquals(4, bars(turbo, "ja-JP")) // 6.2 (#261; 7.2 before)
        assertEquals(4, bars(engine(SttEngineCatalog.PARAKEET_JA), "ja-JP")) // 5.4
        assertEquals(3, bars(turbo, "zh-CN")) // 10.0 / 9.0
        assertEquals(4, bars(turbo, "ko-KR")) // 4.3 / 5.1
        assertEquals(1, bars(turbo, "hi-IN")) // 30.8
        assertEquals(4, bars(turbo, "tr-TR")) // 7.2
        assertEquals(3, bars(turbo, "no-NO")) // 9.0
        // Thai: 15.5 CER, 1 on its scale, and far from Qwen3-ASR's 10.9 (#305; floored to 3 beside its 14.6 before).
        assertEquals(1, EngineQuality.stars("th", EngineQuality.error(turbo.id, "th")!!))
        assertEquals(1, bars(turbo, "th-TH"))
        // Offered in Urdu, not tested there: "?", never its English bars.
        assertEquals(Accuracy.Untested, engineAccuracy(turbo, "ur"))
        val nemotron = engine(SttEngineCatalog.NEMOTRON_35_1120MS)
        assertEquals(3, bars(nemotron, "hi-IN")) // 14.3, the best (#80)
        assertEquals(3, bars(nemotron, "ar-EG")) // 10.6
        // 15.0: near turbo's 14.1 it was floored to 3 (#80); since the Nano's 6.6 (#202) it is 2, its scale.
        assertEquals(2, bars(nemotron, "vi-VN"))
    }

    @Test
    fun `only languages the engine is offered for get bars`() {
        val nemotron = engine(SttEngineCatalog.NEMOTRON_35_1120MS)
        // Measured in English, Spanish, German, French, Japanese, Chinese, Korean, Turkish and Norwegian,
        // but offered for Hindi, Arabic and Vietnamese only (#37): elsewhere no bars.
        for (code in listOf("en", "es", "de", "fr", "ja", "zh", "ko", "tr", "nb", "it")) {
            assertNull(code, engineAccuracy(nemotron, code))
        }
    }

    /**
     * Qwen3-ASR offered for all its languages (#88): rated by the same rules
     * as every engine, in each language it was measured in; untested in the others.
     */
    @Test
    fun `Qwen3-ASR is rated in each of its measured languages, untested in its others`() {
        val qwen3 = engine(SttEngineCatalog.QWEN3)
        val measured = mapOf(
            "en" to 5, // 2.0 / 6.2 / 5.7 / 10.7: mean 6.15
            "es" to 4, // 7.6
            "de" to 3, // 8.4
            "fr" to 2, // 12.8
            "ja" to 2, // CER 13.5
            "zh" to 4, // CER 9.0 / 3.1, the best
            "ko" to 4, // CER 6.6 / 6.1, inside turbo's 4.7 + 2
            "hi" to 1, // 21.0 (#305)
            "ar" to 1, // 24.6
            "tr" to 1, // 29.2
            "vi" to 2, // 14.1 (the Nano's 6.6 is the best)
            // #261's seven against turbo:
            "yue" to 3, // CER 8.5, the best
            "th" to 3, // CER 10.9 (#305), the best: 2 on its scale, floored
            "id" to 1, "fil" to 1, "fa" to 1, "ms" to 1, "mk" to 1, // 16.9-71.0, far behind turbo
        )
        for ((code, stars) in measured) assertEquals(code, stars, bars(qwen3, code))
        // Every other language of its 30 was not measured: "?".
        for (code in EngineLanguages.of(qwen3) - measured.keys) {
            assertEquals(code, Accuracy.Untested, engineAccuracy(qwen3, code))
        }
        // A language it doesn't transcribe: no bars.
        assertNull(engineAccuracy(qwen3, "nb"))
    }

    /**
     * #184: Omnilingual ASR against turbo on FLEURS and SVQ (CER, #180). Omnilingual's errors are a third to a
     * half of turbo's: three bars as the near-best (its CER means of 10–14 alone are two), turbo one.
     * In the nine languages only Omnilingual writes, it is the best there is: three stars, though Sindhi's and
     * Khmer's errors over 20 % cap their bars at one (#227 Q4). Elsewhere it has none.
     */
    @Test
    fun `Omnilingual leads turbo in its Indic languages and is rated in its own (#184)`() {
        val omni = engine(SttEngineCatalog.OMNILINGUAL)
        val turbo = engine("whisper-turbo")
        for (language in listOf("gu", "kn", "ta", "te")) {
            assertEquals(language, 3, bars(omni, "$language-IN"))
            assertEquals(language, 1, bars(turbo, language))
            assertTrue(language, EngineQuality.SCORES.getValue(language).characters)
            assertEquals(listOf("FLEURS", "SVQ"), EngineQuality.SCORES.getValue(language).sets)
        }
        for (language in listOf("ml", "ne", "pa", "as", "sd", "am", "ka", "my", "km")) {
            assertEquals(language, 3, EngineQuality.stars(language, EngineQuality.error(omni.id, language)!!))
            assertEquals(language, if (language in setOf("sd", "km")) 1 else 3, bars(omni, language)) // 20.7, 22.9
        }
        assertNull(engineAccuracy(omni, "fr"))
        // Offered in Marathi and Swahili since #264 (#180's rows): rated in each. Armenian, measured too, isn't
        // offered (GigaAM Multilingual's): no bars.
        assertEquals(1, bars(turbo, "mr"))
        for (language in listOf("mr", "sw")) {
            assertTrue(language, language in EngineLanguages.OMNILINGUAL && language in EngineQuality.SCORES)
            assertNotNull(language, bars(omni, language))
        }
        assertNull(engineAccuracy(omni, "hy"))
    }

    /**
     * #202: Cohere Transcribe 2.0 Nano's quality bars, measured in each of its 14 languages (FLEURS and
     * LibriSpeech on the shipped 4/8-bit files, #261's run). Chinese is Good, a bar below Qwen3-ASR's Great: its
     * AISHELL-1 trails (7.6 against 3.1). The bars stay honest where Max chose it anyway.
     */
    @Test
    fun `Cohere Nano is rated in each of its 14 languages (#202)`() {
        val nano = engine(SttEngineCatalog.COHERE_2_NANO)
        val expected = mapOf(
            "en" to 5, "es" to 5, "de" to 5, "it" to 5, "ja" to 5, "ar" to 5, // en: 1.4 / 4.1 / 4.3 / 8.0; ja CER 3.8; ar 5.0
            "fr" to 5, "pt" to 5, "nl" to 5, // 3.9, 3.3, 5.0
            "vi" to 4, "ko" to 4, "el" to 4, "pl" to 4, // vi 6.6; ko 4.6 / 5.2 CER; el 7.1; pl 6.3
            "zh" to 3, // 10.3 / 7.6 CER
        )
        assertEquals(SttEngineCatalog.COHERE_LANGUAGES.toSet(), expected.keys)
        for ((language, stars) in expected) assertEquals(language, stars, bars(nano, language))
        assertEquals(4.45, EngineQuality.error(SttEngineCatalog.COHERE_2_NANO, "en")!!, 1e-9)
        assertEquals(8.95, EngineQuality.error(SttEngineCatalog.COHERE_2_NANO, "zh")!!, 1e-9)
        assertEquals(4, bars(engine(SttEngineCatalog.QWEN3), "zh"))
        // Greek: far ahead of Canary 1B v2 (16.8) and Ultra (22.3), which fall outside its margin.
        assertEquals(1, bars(engine(SttEngineCatalog.CANARY_1B_V2), "el"))
        // Not offered beyond its 14: no bars in Hindi.
        assertNull(engineAccuracy(nano, "hi"))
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
        for ((language, stars) in expected) assertEquals(language, stars, bars(ml, language))
        assertEquals(5, bars(v4, "ru-RU"))
        assertEquals(setOf("ru"), EngineLanguages.of(v4))
        // Not offered beyond them: no bars.
        assertNull(engineAccuracy(ml, "pl"))
        assertNull(engineAccuracy(v4, "en"))
        // Turbo on auto-detect in these languages: a bar.
        for (language in listOf("kk", "uz", "be", "tg", "az")) {
            assertEquals(language, 1, bars(engine("whisper-turbo"), language))
        }
        // Ultra's Russian (5.8): Good.
        assertEquals(4, bars(engine(SttEngineCatalog.PARAKEET_ULTRA), "ru"))
    }

    /**
     * #234: X-ASR is rated in Chinese only, FLEURS (numbers as characters count against it) and AISHELL-1:
     * 7.5 against Qwen3-ASR's 6.05, inside the margin, so Good; the Nano's 8.95 is just outside it.
     */
    @Test
    fun `X-ASR is rated in Chinese only (#234)`() {
        val xasr = engine(SttEngineCatalog.XASR_ZH_EN)
        assertEquals(7.5, EngineQuality.error(SttEngineCatalog.XASR_ZH_EN, "zh")!!, 1e-9)
        assertTrue(EngineQuality.nearBest(7.5, 6.05))
        assertEquals(3, bars(xasr, "zh-CN"))
        assertEquals(3, bars(xasr, "zh-TW"))
        // It isn't offered for English: no bars there.
        assertNull(engineAccuracy(xasr, "en"))
        assertEquals(setOf("zh"), EngineLanguages.of(xasr))
    }

    /**
     * #259: kulak is rated in Turkish only, FLEURS-tr's 400 clips without an input gain (#261): 10.1 against turbo's
     * 7.2, outside the margin, so its own scale: Good (3).
     */
    @Test
    fun `kulak is rated in Turkish only (#259)`() {
        val kulak = engine(SttEngineCatalog.KULAK_TR)
        assertEquals(setOf("tr"), EngineLanguages.of(kulak))
        assertEquals(10.1, EngineQuality.error(SttEngineCatalog.KULAK_TR, "tr")!!, 1e-9)
        assertFalse(EngineQuality.nearBest(10.1, 7.2))
        assertEquals(3, bars(kulak, "tr-TR"))
        // It isn't offered for English: no bars there.
        assertNull(engineAccuracy(kulak, "en"))
    }

    /** #234: X-ASR writes Simplified characters only; these phones and settings write Traditional ones. */
    @Test
    fun `Traditional Chinese is a Hant script or Taiwan, Hong Kong and Macau without one (#234)`() {
        for (tag in listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant", "zh-Hant-TW", "zh-Hant-CN", "zh_TW", "zh_Hant_HK", "cmn-Hant-TW", "cmn-TW")) {
            assertTrue(tag, EngineLanguages.isTraditionalChinese(tag))
        }
        for (tag in listOf("zh", "zh-CN", "zh-SG", "zh-Hans", "zh-Hans-TW", "zh-Hans-HK", "cmn", "cmn-Hans-CN", "en-TW", "yue-HK", "yue", "ja-JP", "", "xx")) {
            assertFalse(tag, EngineLanguages.isTraditionalChinese(tag))
        }
    }

    /** #80 (Max): an engine about as good as the best measured in a language gets at least 3 stars. */
    @Test
    fun `a near-best engine gets at least three stars`() {
        assertEquals(3, EngineQuality.stars("hi", 14.3)) // the best Hindi: 2 on the FLEURS scale
        assertEquals(3, EngineQuality.stars("hi", 16.3)) // within 2 points of it
        assertEquals(3, EngineQuality.stars("hi", 17.1)) // 1.196x the best: inside the 1.2x margin
        assertEquals(1, EngineQuality.stars("hi", 21.0)) // Qwen3's Hindi: nowhere near
        assertEquals(1, EngineQuality.stars("hi", 17.2)) // just past the margin (17.16)
        // Vietnamese: turbo and Nemotron (15.0) were the best and floored to 3 (#80), until Cohere
        // Transcribe 2.0 Nano's 6.6 (#202): on their scale now.
        assertEquals(2, EngineQuality.stars("vi", 15.0))
        assertEquals(4, EngineQuality.stars("vi", 6.5))
        // It only raises: near-best engines already above 3 keep their stars.
        assertEquals(5, EngineQuality.stars("es", 3.8))
        // Arabic was 3 already; a language with no measurements keeps its scale.
        assertEquals(3, bars(engine(SttEngineCatalog.NEMOTRON_35_1120MS), "ar"))
        assertEquals(2, EngineQuality.stars("ur", 14.0))
        val turbo = engine("whisper-turbo")
        assertEquals(3, bars(turbo, "vi-VN")) // 10.3
        assertEquals(1, bars(turbo, "hi-IN")) // 30.8, twice Nemotron's
    }

    @Test
    fun `an engine measured in none of its languages is untested`() {
        val unmeasured = engine(SttEngineCatalog.PARAKEET_JA).copy(id = "unmeasured-ja")
        assertEquals(Accuracy.Untested, engineAccuracy(unmeasured, "ja"))
        assertNull(engineAccuracy(unmeasured, "en"))
    }

    @Test
    fun `scores are means over the language's sets`() {
        assertEquals(6.05, EngineQuality.error("qwen3-asr-0-6b", "zh")!!, 1e-9)
        assertEquals(4.7, EngineQuality.error("whisper-turbo", "ko")!!, 1e-9)
        assertEquals(4.525, EngineQuality.error(SttEngineCatalog.PARAKEET_ULTRA, "en")!!, 1e-9)
        assertNull(EngineQuality.error("whisper-turbo", "it"))
        assertNull(EngineQuality.error("qwen3-asr-0-6b", "nb"))
    }

    @Test
    fun `the margin is 2 points or 1_2x, whichever is looser`() {
        assertTrue(EngineQuality.nearBest(2.5, 2.0)) // Ultra vs turbo, Spanish
        assertTrue(EngineQuality.nearBest(10.6, 9.9)) // Nemotron vs turbo, Arabic
        assertTrue(EngineQuality.nearBest(6.35, 4.7)) // Qwen3 vs turbo, Korean
        assertFalse(EngineQuality.nearBest(9.5, 6.05)) // turbo vs Qwen3, Chinese
        assertFalse(EngineQuality.nearBest(30.8, 14.3)) // turbo vs Nemotron, Hindi
        assertTrue(EngineQuality.nearBest(17.1, 14.3)) // 1.2x: 17.16
        assertFalse(EngineQuality.nearBest(17.2, 14.3))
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
