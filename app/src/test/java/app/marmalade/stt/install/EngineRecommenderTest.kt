package app.marmalade.stt.install

import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.EngineRecommender.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locale → engine (#27), on phones of different memory and speed. The
 * reference table is pinned here (#27's costs in Parakeet Ultra units since
 * #45; the app's peak memory since #31) so a new measurement changes
 * [SpeedBudget.REFERENCE] without silently changing what these tests check.
 * Phones are given as a speed factor against the reference phone
 * ([SpeedBudget.budget]) and their RAM as `totalMem` reports it.
 *
 * Since #37 (Max, 2026-10-02) Nemotron 3.5 (the 1120 ms export) is
 * recommended for Hindi, Arabic and Vietnamese only, Whisper turbo for
 * Turkish and Norwegian, and Parakeet TDT_CTC 0.6B ja Japanese since #60.
 * Since #50 an engine wins only where it is about as accurate as the best
 * that fits ([EngineQuality.nearBest]); Qwen3-ASR takes Chinese and Korean
 * where it fits, and nothing else though it is offered for 30 languages
 * (#88).
 *
 * Since #202 Cohere Transcribe 2.0 Nano is the one recommendation for its 14
 * languages on every phone it fits, and since #234 X-ASR for Chinese in
 * Simplified characters. Since #259 kulak takes Turkish on every phone, and turbo
 * isn't a Turkish candidate (Max, 2026-12-20). The tests before #202's run without
 * the three ([ruleCatalog], [recommend]'s default catalog): the rules that pick for
 * the phones they don't fit, and for every other language. Turkish is in none of
 * them, as it has no candidate there. #202's, #234's and #259's tests put them in.
 */
class EngineRecommenderTest {

    private val reference = mapOf(
        "whisper-turbo" to EngineSpeed(9.79, 2170),
        SttEngineCatalog.PARAKEET_ULTRA to EngineSpeed(1.00, 1930),
        "canary-180m-flash" to EngineSpeed(2.46, 1090),
        SttEngineCatalog.NEMOTRON_35_1120MS to EngineSpeed(2.68, 940),
        "qwen3-asr-0-6b" to EngineSpeed(5.96, 4110),
        "parakeet-tdt-110m-en" to EngineSpeed(0.321, 810),
        SttEngineCatalog.PARAKEET_JA to EngineSpeed(0.98, 1240),
        // #112's Pixel 6a run, as SpeedBudget.REFERENCE.
        SttEngineCatalog.CANARY_1B_V2 to EngineSpeed(3.97, 2680, LeanMode(1940, 1.46)),
        // #184's Pixel 6a run, as SpeedBudget.REFERENCE.
        SttEngineCatalog.OMNILINGUAL to OMNI_SPEED,
    )

    private val gib = 1024L * 1024L * 1024L
    private val pixel8a = 8 * gib // speed factor 1.0 by definition

    private val nano = SttEngineCatalog.COHERE_2_NANO

    private val xasr = SttEngineCatalog.XASR_ZH_EN

    private val kulak = SttEngineCatalog.KULAK_TR

    /**
     * The catalog without Cohere Transcribe 2.0 Nano (#202), X-ASR (#234) and kulak (#259): the rules they override
     * where they fit, and the pinned [reference] table has no row for kulak.
     */
    private val ruleCatalog: (String) -> SttEngineDescriptor? =
        { id -> if (id == nano || id == xasr || id == kulak) null else SttEngineCatalog.byId(id) }

    /** [EngineRecommender.recommend], without the Nano, X-ASR and kulak unless [catalog] has them. */
    private fun recommend(
        language: String,
        ram: Long,
        budget: Double,
        table: Map<String, EngineSpeed> = SpeedBudget.REFERENCE,
        tooSlow: Set<String> = emptySet(),
        catalog: (String) -> SttEngineDescriptor? = ruleCatalog,
    ) = EngineRecommender.recommend(language, ram, budget, table, tooSlow, catalog)

    private fun pick(
        language: String,
        ram: Long = pixel8a,
        factor: Double = 1.0,
        table: Map<String, EngineSpeed> = reference,
    ): EngineRecommender.Recommendation =
        recommend(language, ram, SpeedBudget.budget(factor), table)

    private val parakeet = SttEngineCatalog.PARAKEET_ULTRA
    private val nemotron = SttEngineCatalog.NEMOTRON_35_1120MS
    private val turbo = "whisper-turbo"
    private val qwen3 = SttEngineCatalog.QWEN3
    private val parakeetJa = SttEngineCatalog.PARAKEET_JA
    private val canary1b = SttEngineCatalog.CANARY_1B_V2
    private val omni = SttEngineCatalog.OMNILINGUAL
    private val gigaamV4 = SttEngineCatalog.GIGAAM_V4
    private val gigaamMl = SttEngineCatalog.GIGAAM_MULTILINGUAL

    @Test
    fun `on a Pixel 8a, by locale`() {
        val table = listOf(
            "en-US" to parakeet,
            "en-GB" to parakeet,
            "de-DE" to parakeet,
            "fr-FR" to parakeet,
            "es-MX" to parakeet,
            "pt-BR" to parakeet,
            "pl-PL" to parakeet,
            "uk-UA" to parakeet,
            "hi-IN" to nemotron,
            "ar-EG" to nemotron,
            "vi-VN" to nemotron,
            "ja-JP" to parakeetJa,
        )
        for ((locale, engine) in table) {
            val r = pick(locale)
            assertEquals(locale, engine, r.engine.id)
            assertEquals(locale, Reason.BEST_FIT, r.reason)
            assertTrue(locale, r.languageCovered)
        }
    }

    @Test
    fun `Chinese, Korean and Norwegian no longer get turbo on a Pixel 8a (#264)`() {
        // Before #264 turbo (2.2 GB, 9.79 over 3.57 x 1.25) was all these got there: may be slow. Now Chinese and Korean
        // keep Qwen3, though the pinned table's 4.1 GB doesn't fit (the Nano and X-ASR are left out here), and
        // Norwegian, which only turbo writes, gets no recommendation of its own: the English one.
        for (locale in listOf("zh-CN", "zh-TW", "ko-KR")) {
            val r = pick(locale)
            assertEquals(locale, qwen3 to Reason.LOW_MEMORY, r.engine.id to r.reason)
            assertTrue(locale, r.languageCovered)
        }
        for (locale in listOf("nb-NO", "no-NO")) for (factor in listOf(1.0, 3.0)) {
            val r = pick(locale, factor = factor)
            assertEquals(locale, parakeet to Reason.BEST_FIT, r.engine.id to r.reason)
            assertFalse(locale, r.languageCovered)
        }
    }

    @Test
    fun `Japanese gets Parakeet-ja on every phone it fits, also where it fell behind (#60, #264)`() {
        // The most accurate (5.4 against turbo's 7.2, inside the margin) and first in order: on every
        // phone from 3 GB to 16 GB, slow or fast, where it fits.
        for ((ram, factor) in listOf(pixel8a to 1.0, 4 * gib to 0.25, 16 * gib to 4.0, (3.1 * gib).toLong() to 1.0)) {
            assertEquals("$ram $factor", parakeetJa to Reason.BEST_FIT, pick("ja-JP", ram, factor).let { it.engine.id to it.reason })
        }
        // It fell behind on a fast phone: until #264 turbo, the lighter-for-phone pick; now it stays, the only
        // Japanese candidate besides the Nano (left out here).
        val fast = recommend("ja-JP", 16 * gib, SpeedBudget.budget(4.0), reference, setOf(parakeetJa))
        assertEquals(parakeetJa to Reason.MAY_BE_SLOW, fast.engine.id to fast.reason)
        // It fell behind on a Pixel 8a: the same.
        val pixel = recommend("ja-JP", pixel8a, SpeedBudget.budget(1.0), reference, setOf(parakeetJa))
        assertEquals(parakeetJa to Reason.MAY_BE_SLOW, pixel.engine.id to pixel.reason)
        // 2 GB: neither fits (1.24 GB needs 3.1 GB); the one needing the least memory.
        assertEquals(parakeetJa to Reason.LOW_MEMORY, pick("ja-JP", 2 * gib).let { it.engine.id to it.reason })
    }

    @Test
    fun `languages only turbo covers get the English recommendation, as one nothing covers (#264)`() {
        // Turbo was their pick, may be slow, until #264. Indonesian and Persian: Qwen3-ASR is offered there
        // too, not recommended (clearly worse than turbo, #261).
        for (locale in listOf("id-ID", "fa-IR", "he-IL", "iw-IL")) for (ram in listOf(4 * gib, pixel8a)) {
            val r = pick(locale, ram)
            assertEquals(locale, pick("en-US", ram).engine.id, r.engine.id)
            assertFalse(locale, r.languageCovered)
            assertEquals(locale, EngineLanguages.normalize(locale), r.language)
        }
        // Swahili has Omnilingual ASR since #264.
        assertEquals(omni, pick("sw-KE").engine.id)
    }

    @Test
    fun `Qwen3 takes Chinese, Korean and Thai wherever it fits memory, nothing else (#50, #88, #261)`() {
        for (locale in listOf("zh-CN", "zh-TW", "ko-KR", "th-TH")) {
            // 16 GB at four times a Pixel's speed: both fit; Qwen3 is first of those near the best.
            assertEquals(locale, qwen3 to Reason.BEST_FIT, pick(locale, 16 * gib, 4.0).let { it.engine.id to it.reason })
            // 12 GB at a Pixel's speed: both over budget; Qwen3 (5.96) is cheaper than turbo (9.79).
            assertEquals(locale, qwen3 to Reason.MAY_BE_SLOW, pick(locale, 12 * gib).let { it.engine.id to it.reason })
        }
        // A Pixel 8a: the pinned table's Qwen3 (4.1 GB, no lean mode) doesn't fit; turbo did, until #264.
        assertEquals(qwen3 to Reason.LOW_MEMORY, pick("zh-CN").let { it.engine.id to it.reason })
        // Not for the languages it lost elsewhere or wasn't measured in.
        for (locale in listOf("ja-JP", "id-ID", "fa-IR", "en-US", "hi-IN", "tr-TR")) {
            for (ram in listOf(pixel8a, 16 * gib)) {
                assertTrue("$locale $ram", pick(locale, ram, 4.0).engine.id != qwen3)
            }
        }
    }

    @Test
    fun `Korean on a fast phone gets Qwen3, about as good as turbo and before it`() {
        // 4.7 (turbo) is the best; Qwen3's 6.35 is inside 4.7 + 2, and Qwen3 comes before turbo.
        assertEquals(qwen3 to Reason.BEST_FIT, pick("ko-KR", 16 * gib, 4.0).let { it.engine.id to it.reason })
        // Chinese: turbo's 9.5 is outside Qwen3's 6.05 + 2, so turbo never wins there while Qwen3 fits.
        val qwen3Pricier = reference + (qwen3 to EngineSpeed(12.0, 4110))
        assertEquals(qwen3, pick("zh-CN", 16 * gib, 0.25, table = qwen3Pricier).engine.id)
        // Korean with Qwen3 the pricier: both are near the best, both over budget; turbo, the cheaper, until #264.
        assertEquals(qwen3, pick("ko-KR", 16 * gib, 0.25, table = qwen3Pricier).engine.id)
    }

    @Test
    fun `a costlier engine wins only where it is clearly more accurate (#50)`() {
        // Sixteen GB at four times a Pixel's speed: everything fits, so only accuracy and order decide.
        fun best(locale: String) = pick(locale, 16 * gib, 4.0).let { it.engine.id to it.reason }
        // Spanish and German: turbo is the best measured, Ultra within 2 points; French: Ultra is the best.
        for (locale in listOf("es-ES", "de-DE", "fr-FR", "en-US")) assertEquals(locale, parakeet to Reason.BEST_FIT, best(locale))
        // Hindi, Arabic and Vietnamese: Nemotron, the only candidate here (the Nano is left out).
        for (locale in listOf("hi-IN", "ar-EG", "vi-VN")) assertEquals(locale, nemotron to Reason.BEST_FIT, best(locale))
        // Japanese: Parakeet-ja. Norwegian, turbo's until #264: the English recommendation.
        assertEquals(parakeetJa to Reason.BEST_FIT, best("ja-JP"))
        assertEquals(parakeet to Reason.BEST_FIT, best("nb-NO"))
        // A Spanish phone where Ultra fell behind: turbo until #264; now Canary (7.1), the lighter one for it.
        val es = recommend("es-ES", 16 * gib, SpeedBudget.budget(4.0), reference, setOf(parakeet))
        assertEquals("canary-180m-flash" to Reason.LIGHTER_FOR_PHONE, es.engine.id to es.reason)
        // On a 4 GB phone too, where turbo never fitted.
        assertEquals("canary-180m-flash", pick("es-ES", 4 * gib, 4.0).engine.id)
    }

    @Test
    fun `nearBest keeps the engines within the margin of the best measured, in order`() {
        // Without Cohere Transcribe 2 (#202) and X-ASR (#234): their own rows are checked in their tests below.
        val engines = EngineRecommender.preference.mapNotNull(ruleCatalog).filter { it.id != SttEngineCatalog.COHERE_2 }
        fun ids(language: String, of: List<SttEngineDescriptor> = engines) =
            EngineRecommender.nearBest(of.filter { EngineLanguages.supports(it, language) }, language).map { it.id }
        // 5.75, 4.525, 6.55, 5.8, 6.15, 6.475: 110M outside 4.525 + 2 by 0.025, kept as Ultra's fallback (#261,
        // NEAR_BEST_EXEMPT). Neither Canary is excluded here, nor Qwen3 outside Chinese and Korean (#88): the
        // recommendation drops them for English before this.
        assertEquals(listOf(canary1b, parakeet, "parakeet-tdt-110m-en", "canary-180m-flash", qwen3, turbo), ids("en"))
        assertEquals(listOf(canary1b, parakeet, turbo), ids("es")) // 3.6, 2.5, 2.0
        // 5.3, 4.9, 8.9, 6.2: Ultra is the best measured in French, and turbo is inside 4.9 + 2; Canary 180M Flash
        // is outside it.
        assertEquals(listOf(canary1b, parakeet, turbo), ids("fr"))
        assertEquals(listOf(nemotron), ids("hi"))
        assertEquals(listOf(nemotron, turbo), ids("ar"))
        assertEquals(listOf(qwen3), ids("zh"))
        assertEquals(listOf(qwen3, turbo), ids("ko"))
        assertEquals(listOf(parakeetJa, turbo), ids("ja")) // 5.4, 6.2 (inside 5.4 + 2)
        // Italian, measured since #112: Ultra 2.3, Canary 1B v2 4.2 (inside 2.3 + 2); turbo and Qwen3 unmeasured.
        assertEquals(listOf(canary1b, parakeet, qwen3, turbo), ids("it"))
        // Thai: 10.9 (#305), and turbo's 15.5 outside its margin.
        assertEquals(listOf(qwen3), ids("th"))
        // Nothing measured: all of them, in order.
        assertEquals(listOf(turbo), ids("ur"))
    }

    @Test
    fun `an engine not measured in a measured language is kept, after the measured near-best`() {
        val nemotronHi = SttEngineCatalog.byId(nemotron)!!
        val turboHi = SttEngineCatalog.byId(turbo)!!
        // A Hindi engine nobody measured, ahead of the others in order.
        val unmeasured = SttEngineCatalog.byId("canary-180m-flash")!!.copy(id = "unmeasured-hi", languages = listOf("hi"))
        assertEquals(
            listOf(nemotronHi, unmeasured), // turbo (31.2) is outside Nemotron's 14.4 + margin
            EngineRecommender.nearBest(listOf(unmeasured, nemotronHi, turboHi), "hi"),
        )
        // Only unmeasured ones: all of them.
        assertEquals(listOf(unmeasured), EngineRecommender.nearBest(listOf(unmeasured), "hi"))
    }

    /**
     * #184 (Max's A1): Omnilingual ASR for Gujarati, Kannada, Tamil and Telugu, where turbo's character errors
     * are two to four times its own (turbo outside the margin, so never the near-best), and for the nine
     * languages only it covers. Under a third of turbo's cost and less memory (1.58 GB, or 1.08 GB without the arena,
     * against 2.17), so it fits every phone turbo fits, and 3 GB ones turbo doesn't.
     */
    @Test
    fun `Omnilingual for its fifteen languages on every phone, turbo nowhere there (#184, #264)`() {
        val rams = listOf(3.6, 5.5, 7.4, 11.3).map { (it * gib).toLong() }
        // Georgian went to GigaAM Multilingual in #208 (CER 1.8 against 7.1).
        for (language in EngineLanguages.OMNILINGUAL - "ka") for (ram in rams) for (factor in listOf(0.25, 0.5, 1.0, 2.0, 4.0)) {
            val r = pick("$language-IN", ram, factor)
            assertEquals("$language $ram $factor", omni, r.engine.id)
            assertTrue(language, r.languageCovered)
            // Within the budget it is the best fit: nothing better for the language, on any phone.
            val phone = SpeedBudget.forPhone(ram, reference)
            if (!SpeedBudget.overBudget(r.engine, SpeedBudget.budget(factor), phone)) assertEquals(Reason.BEST_FIT, r.reason)
        }
        // A 3 GB phone (2.7 GB reported) runs it lean (1.08 GB within 40 %), where turbo doesn't fit.
        assertEquals(omni, pick("ta-IN", (2.7 * gib).toLong()).engine.id)
        assertTrue(SpeedBudget.runsLean(omni, (2.7 * gib).toLong(), reference))
        // A 2 GB phone fits neither: the one needing the least memory.
        assertEquals(omni to Reason.LOW_MEMORY, pick("gu-IN", 2 * gib).let { it.engine.id to it.reason })
        // Where it fell behind on a fast phone: turbo, the lighter one for the phone, until #264; now it stays.
        val fast = recommend("ta-IN", 16 * gib, SpeedBudget.budget(4.0), reference, setOf(omni))
        assertEquals(omni to Reason.MAY_BE_SLOW, fast.engine.id to fast.reason)
        // Marathi and Swahili since #264 (turbo before); Armenian goes to GigaAM Multilingual since #208.
        for (locale in listOf("mr-IN", "sw-KE")) assertEquals(locale, omni, pick(locale, 16 * gib, 4.0).engine.id)
        assertEquals(gigaamMl, pick("hy-AM", 16 * gib, 4.0).engine.id)
        // Hindi stays Nemotron's; Urdu, turbo's until #264, and Bengali and Lao are uncovered.
        assertEquals(nemotron, pick("hi-IN").engine.id)
        for (locale in listOf("ur-PK", "bn-IN", "lo-LA")) assertFalse(locale, pick(locale).languageCovered)
    }

    @Test
    fun `a language no engine covers falls back to English`() {
        val r = pick("zu-ZA")
        assertEquals(parakeet, r.engine.id)
        assertFalse(r.languageCovered)
        assertEquals("zu", r.language)
    }

    @Test
    fun `Bengali isn't sent to turbo, which can't write it (#108)`() {
        val r = pick("bn-BD")
        assertEquals(parakeet, r.engine.id)
        assertFalse(r.languageCovered)
        assertEquals("bn", r.language)
    }

    @Test
    fun `a 4 GB phone gets a small engine for English, Nemotron for Hindi, Parakeet-ja for Japanese`() {
        val en = pick("en-US", 4 * gib)
        assertEquals("parakeet-tdt-110m-en", en.engine.id)
        assertEquals(Reason.LIGHTER_FOR_PHONE, en.reason)
        // Nemotron's 0.94 GB needs 2.3 GB of RAM.
        assertEquals(nemotron to Reason.BEST_FIT, pick("hi-IN", 4 * gib).let { it.engine.id to it.reason })
        // Parakeet-ja's 1.24 GB needs 3.1 GB (#60); before it, turbo, which didn't fit.
        assertEquals(parakeetJa to Reason.BEST_FIT, pick("ja-JP", 4 * gib).let { it.engine.id to it.reason })
        // Norwegian: turbo, which didn't fit, until #264; now the English recommendation.
        assertEquals("parakeet-tdt-110m-en" to Reason.LIGHTER_FOR_PHONE, pick("nb-NO", 4 * gib).let { it.engine.id to it.reason })
        // 2 GB: Parakeet 110M (810 MB) fits, just.
        assertEquals("parakeet-tdt-110m-en" to Reason.LIGHTER_FOR_PHONE, pick("en-US", 2 * gib).let { it.engine.id to it.reason })
        // 1 GB: nothing fits; the leanest, Parakeet 110M. No Whisper model is offered any more.
        assertEquals("parakeet-tdt-110m-en" to Reason.LOW_MEMORY, pick("en-US", gib).let { it.engine.id to it.reason })
    }

    @Test
    fun `a slow phone keeps Parakeet for English, Nemotron for Hindi and Parakeet-ja for Japanese`() {
        // A quarter of the reference phone, budget 0.89: Ultra (1.0) and Parakeet-ja (0.98) are within
        // 0.89 × 1.25; Nemotron (2.68) isn't, but there is no other Hindi candidate. Norwegian gets the English
        // recommendation (#264; turbo, may be slow, before).
        assertEquals(parakeet to Reason.BEST_FIT, pick("en-US", factor = 0.25).let { it.engine.id to it.reason })
        assertEquals(nemotron to Reason.MAY_BE_SLOW, pick("hi-IN", factor = 0.25).let { it.engine.id to it.reason })
        assertEquals(parakeetJa to Reason.BEST_FIT, pick("ja-JP", factor = 0.25).let { it.engine.id to it.reason })
        assertEquals(parakeet to Reason.BEST_FIT, pick("nb-NO", factor = 0.25).let { it.engine.id to it.reason })
        // 0.7 × the reference phone, budget 2.5: Nemotron (2.68) fits.
        assertEquals(nemotron to Reason.BEST_FIT, pick("hi-IN", factor = 0.7).let { it.engine.id to it.reason })
        // The slowest phone with 2 recognizer threads: Ultra costs 1.45 there, over 0.89 x 1.25,
        // so English gets Parakeet 110M (approved as the small option, 2026-09-28).
        val twoThreads = SpeedBudget.costsAt(2, reference)
        val slowest = SpeedBudget.budget(SpeedBudget.MIN_FACTOR)
        assertEquals(
            "parakeet-tdt-110m-en" to Reason.LIGHTER_FOR_PHONE,
            recommend("en-US", pixel8a, slowest, twoThreads).let { it.engine.id to it.reason },
        )
        // Half the reference phone with 4 GB: Parakeet 110M (0.321) fits memory and speed.
        assertEquals("parakeet-tdt-110m-en" to Reason.LIGHTER_FOR_PHONE, pick("en-US", 4 * gib, 0.5).let { it.engine.id to it.reason })
    }

    @Test
    fun `memory check uses the engine's peak against 40 percent of RAM`() {
        val ultra = SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA)!!
        val mb = 1024L * 1024L
        val edge = (1930 * mb / EngineRecommender.RAM_FRACTION).toLong() + 1
        assertTrue(EngineRecommender.fitsMemory(ultra, edge, reference))
        assertFalse(EngineRecommender.fitsMemory(ultra, edge - 10 * mb, reference))
        // No measurement: assumed to fit.
        assertTrue(EngineRecommender.fitsMemory(ultra, 1, emptyMap()))
    }

    @Test
    fun `the preference is GigaAM v4, Canary 1B v2, Ultra, kulak, 110M, Canary, X-ASR, Parakeet-ja, Nano, GigaAM Multilingual, Nemotron, Omnilingual, Qwen3, turbo, the 2B, every user engine`() {
        assertEquals(
            listOf(
                gigaamV4, canary1b, SttEngineCatalog.PARAKEET_ULTRA, kulak, "parakeet-tdt-110m-en", "canary-180m-flash",
                xasr, parakeetJa, nano, gigaamMl, nemotron, omni, qwen3, turbo, SttEngineCatalog.COHERE_2,
            ),
            EngineRecommender.preference,
        )
        // Every user engine, once (#143): one left out would never be recommended, not even where it is
        // the only engine for the language. The 2B is there before Max offers it (#202, OFFER_COHERE_2).
        assertEquals(
            (SttEngineCatalog.engines.filterNot { it.developer || it.retired }.map { it.id } + SttEngineCatalog.COHERE_2).distinct().sorted(),
            EngineRecommender.preference.sorted(),
        )
        // Cheapest first after GigaAM v4 (#261: Russian only, first to keep Russian from Ultra), Canary 1B v2 and Ultra,
        // by the shipped costs. Not the 2B: never recommended, its place is moot, and it sits last though it costs less
        // than turbo once OFFER_COHERE_2 gives it a row.
        val costs = EngineRecommender.preference.drop(3).filterNot { it == SttEngineCatalog.COHERE_2 }
            .mapNotNull { SpeedBudget.REFERENCE[it]?.relativeCost }
        assertEquals(costs.sorted(), costs)
    }

    /**
     * #88: Qwen3-ASR is offered for all 30 of its languages but recommended for Chinese, Korean
     * and Thai only ([EngineRecommender.QWEN3_RECOMMENDED]). So every other language gets what it got
     * when Qwen3 was offered for those alone: the pick with Qwen3 left out of the catalog. Checked
     * on every phone class, speed and engine that fell behind here, with both cost tables.
     */
    @Test
    fun `outside Chinese, Korean and Thai the recommendation is the one without Qwen3`() {
        val withoutQwen3: (String) -> SttEngineDescriptor? = { id -> if (id == qwen3) null else SttEngineCatalog.byId(id) }
        val languages = EngineLanguages.userChoices() - EngineRecommender.QWEN3_RECOMMENDED + listOf("xx", "en-GB", "pt-BR")
        assertTrue(EngineLanguages.of(SttEngineCatalog.byId(qwen3)!!).all { it in languages || it in EngineRecommender.QWEN3_RECOMMENDED })
        val rams = listOf(1.8, 2.7, 3.6, 5.5, 7.4, 11.3, 15.0).map { (it * gib).toLong() }
        val factors = listOf(SpeedBudget.MIN_FACTOR, 0.5, 1.0, 2.0)
        val slow = listOf(emptySet(), setOf(nemotron), setOf(parakeet), setOf(parakeetJa), setOf("canary-180m-flash"), setOf(nemotron, turbo))
        for (table in listOf(reference, SpeedBudget.REFERENCE)) for (language in languages) for (ram in rams) {
            for (factor in factors) for (tooSlow in slow) {
                fun run(catalog: (String) -> SttEngineDescriptor?) =
                    recommend(language, ram, SpeedBudget.budget(factor), table, tooSlow, catalog)
                val now = run(SttEngineCatalog::byId)
                assertEquals("$language $ram $factor $tooSlow", run(withoutQwen3), now)
                assertFalse(now.engine.id == qwen3)
            }
        }
    }

    /**
     * #259's acceptance (Max, 2026-12-20: "kulak is the Turkish pick on ALL phones, no speed exception for turbo"):
     * kulak for Turkish at every RAM and speed. Turbo, 2.9 points better on FLEURS (7.2 against 10.1), isn't a
     * Turkish candidate (since #264 none anywhere, [EngineRecommender.NOT_RECOMMENDED]) but is still offered there. At 0.22 units and
     * 580 MB kulak fits every phone from 1.42 GiB at every speed.
     */
    @Test
    fun `kulak for Turkish on every phone, turbo offered but never recommended there (#259)`() {
        fun shipped(ram: Double, factor: Double, tooSlow: Set<String> = emptySet()) =
            EngineRecommender.recommend("tr-TR", (ram * gib).toLong(), SpeedBudget.budget(factor), tooSlow = tooSlow)
                .let { it.engine.id to it.reason }
        assertEquals(7.2, EngineQuality.error(turbo, "tr")!!, 1e-9)
        assertEquals(10.1, EngineQuality.error(kulak, "tr")!!, 1e-9)
        assertFalse(kulak in EngineRecommender.SOLE_RECOMMENDATIONS)
        assertTrue(turbo in EngineRecommender.NOT_RECOMMENDED)
        // Offered: the Engines tab lists turbo for Turkish under Other engines.
        assertTrue(EngineLanguages.supports(SttEngineCatalog.byId(turbo)!!, "tr"))
        for (ram in listOf(1.8, 2.7, 3.6, 4.25, 5.5, 7.4, 11.3, 16.0)) {
            for (factor in listOf(SpeedBudget.MIN_FACTOR, 157.0 / 282, 1.0, 2.0, 2.5, 3.0, 4.0)) {
                assertEquals("$ram $factor", kulak to Reason.BEST_FIT, shipped(ram, factor))
                // Where turbo fell behind, nothing changes; where kulak did, it is still all there is.
                assertEquals("$ram $factor", kulak to Reason.BEST_FIT, shipped(ram, factor, tooSlow = setOf(turbo)))
                assertEquals("$ram $factor", kulak to Reason.MAY_BE_SLOW, shipped(ram, factor, tooSlow = setOf(kulak)))
            }
        }
        // Too little memory even for kulak (580 MB against 40 % of 1 GiB): still kulak, the one needing the least.
        assertEquals(kulak to Reason.LOW_MEMORY, shipped(1.0, 1.0))
        // Not offered beyond Turkish.
        for (locale in listOf("az-AZ", "en-US", "de-DE", "kk-KZ")) assertFalse(locale, EngineRecommender.recommend(locale, pixel8a, SpeedBudget.budget(1.0)).engine.id == kulak)
    }

    /** #259: every language but Turkish gets what it got before kulak, on every phone. */
    @Test
    fun `outside Turkish the recommendation is the one without kulak (#259)`() {
        val withoutKulak: (String) -> SttEngineDescriptor? = { id -> if (id == kulak) null else SttEngineCatalog.byId(id) }
        val languages = EngineLanguages.userChoices() - "tr" + listOf("zh-TW", "en-GB", "ja-JP", "ko-KR")
        val rams = listOf(1.0, 1.8, 2.7, 3.6, 5.5, 7.4, 11.3).map { (it * gib).toLong() }
        for (language in languages) for (ram in rams) for (factor in listOf(SpeedBudget.MIN_FACTOR, 1.0, 4.0)) {
            val now = EngineRecommender.recommend(language, ram, SpeedBudget.budget(factor))
            val before = EngineRecommender.recommend(language, ram, SpeedBudget.budget(factor), catalog = withoutKulak)
            assertEquals("$language $ram $factor", before, now)
        }
    }

    /**
     * #117: with the app's own table, Canary 1B v2's v14 files (1.92 units, 1860 MB; lean 1.92 x 1.18 = 2.27
     * units, 1310 MB) fit for Latvian on an 8 GB phone down to 0.43 of a Pixel 8a's speed (1.92 <= 3.57 x f x
     * 1.25), a Pixel 6a included; on a 6 GB one too, now with the arena (1860 MB within 40 % of 5.5 GB); and
     * on a 4 GB one without the arena (1310 MB within 40 % of 3.6 GB) down to 0.51 of it. Before #117 (3.97,
     * 2680 MB) it took an 8a's speed and 8 GB.
     */
    @Test
    fun `the faster, smaller Canary 1B v2 fits slower and smaller phones (#117)`() {
        val table = SpeedBudget.REFERENCE
        val fourGb = (3.6 * gib).toLong()
        val sixGb = (5.5 * gib).toLong()
        val eightGb = (7.4 * gib).toLong()
        fun pick(ram: Long, factor: Double) = recommend("lv", ram, SpeedBudget.budget(factor), table).engine.id
        assertEquals(canary1b, pick(eightGb, 157.0 / 282)) // a Pixel 6a
        assertEquals(canary1b, pick(eightGb, 0.47))
        assertEquals(parakeet, pick(eightGb, 0.39))
        assertFalse(SpeedBudget.runsLean(canary1b, sixGb, table))
        assertEquals(canary1b, pick(sixGb, 0.47))
        assertTrue(SpeedBudget.runsLean(canary1b, fourGb, table))
        assertEquals(canary1b, pick(fourGb, 157.0 / 282))
        assertEquals(parakeet, pick(fourGb, 0.47))
    }

    /**
     * #112's acceptance: Canary 1B v2 on a capable phone where it is clearly better than Ultra, Ultra
     * elsewhere; since #119 (both 4-bit) 9 languages, Czech, Croatian, Slovak and Estonian back to Ultra;
     * Estonian again since #261's rerun (Max 2026-12-20 23:43).
     */
    @Test
    fun `Canary 1B v2 for its 10 languages on a Pixel 8a, Ultra for its other 15 (#112, #119, #261)`() {
        val nine = listOf("sl", "lv", "el", "da", "ro", "lt", "sv", "fi", "nl", "et")
        assertEquals(nine.toSet(), EngineRecommender.CANARY_1B_V2_RECOMMENDED)
        for (table in listOf(reference, SpeedBudget.REFERENCE)) {
            // An 8 GB Pixel 8a, as it reports its RAM.
            for (language in nine + listOf("nl-BE", "sv-FI", "el-GR")) {
                val r = recommend(language, (7.4 * gib).toLong(), SpeedBudget.budget(1.0), table)
                assertEquals(language, canary1b to Reason.BEST_FIT, r.engine.id to r.reason)
            }
            val others = EngineLanguages.EUROPEAN_25 - nine.toSet()
            assertEquals(setOf("en", "es", "de", "fr", "it", "pt", "ru", "uk", "bg", "pl", "hu", "mt", "cs", "hr", "sk"), others)
            // Russian: GigaAM v4 since #208.
            for (language in others - "ru") {
                val r = recommend(language, (7.4 * gib).toLong(), SpeedBudget.budget(1.0), table)
                assertEquals(language, parakeet, r.engine.id)
            }
        }
        // Offered in all 25: the engine card and the language list know it.
        assertEquals(EngineLanguages.EUROPEAN_25, EngineLanguages.of(SttEngineCatalog.byId(canary1b)!!))
    }

    @Test
    fun `Canary 1B v2 is not recommended on a 6 GB phone, a slower phone, or as may be slow (#112)`() {
        val sixGb = (5.5 * gib).toLong() // 2253 MB allowed: lean only, 3.97 x 1.46 = 5.8 units
        val eightGb = (7.4 * gib).toLong()
        fun pick(ram: Long, factor: Double, tooSlow: Set<String> = emptySet(), language: String = "lv") =
            recommend(language, ram, SpeedBudget.budget(factor), reference, tooSlow).let { it.engine.id to it.reason }
        assertTrue(SpeedBudget.runsLean(canary1b, sixGb, reference))
        // A Pixel 8a's speed: lean is over its budget (3.57 x 1.25 = 4.46).
        assertEquals(parakeet to Reason.LIGHTER_FOR_PHONE, pick(sixGb, 1.0))
        // A phone 20 % faster than an 8a doesn't afford it lean (5.36), one 35 % faster does (6.02).
        assertEquals(parakeet to Reason.LIGHTER_FOR_PHONE, pick(sixGb, 1.2))
        assertEquals(canary1b to Reason.BEST_FIT, pick(sixGb, 1.35))
        // A phone with a Pixel 6a's speed (probe 282 ms against the 8a's 157) and 8 GB: 3.97 is over its 2.5.
        assertEquals(parakeet to Reason.LIGHTER_FOR_PHONE, pick(eightGb, 157.0 / 282))
        // 4 GB: it doesn't fit even lean, nor does Ultra in this table (no lean mode); lean, it
        // would need less memory than Ultra with the arena, but the least memory is Ultra's.
        assertEquals(parakeet to Reason.LOW_MEMORY, pick((3.6 * gib).toLong(), 2.0))
        // Nothing fits the speed budget: the slow pick is Ultra, never a 4x costlier engine.
        assertEquals(parakeet to Reason.MAY_BE_SLOW, pick(eightGb, 0.5, setOf(parakeet)))
        assertEquals(parakeet to Reason.MAY_BE_SLOW, pick(eightGb, SpeedBudget.MIN_FACTOR, setOf(parakeet), "nl"))
        // Nothing fits in memory: the least memory, never Canary 1B v2, even where its lean peak (1940) is
        // below Ultra's (2000 here; turbo 2170).
        val bigUltra = reference + (parakeet to EngineSpeed(1.0, 2000))
        val lowMemory = recommend("lv", (3.6 * gib).toLong(), SpeedBudget.budget(2.0), bigUltra)
        assertEquals(parakeet to Reason.LOW_MEMORY, lowMemory.engine.id to lowMemory.reason)
        // It fell behind on this phone: Ultra.
        assertEquals(parakeet to Reason.LIGHTER_FOR_PHONE, pick(eightGb, 1.0, setOf(canary1b)))
    }

    @Test
    fun `a 6 GB phone gets Parakeet Ultra, a 4 GB one doesn't`() {
        // Phones report a little under their nominal RAM (totalMem). Ultra's 1.93 GB needs 4.7 GB.
        val sixGb = (5.5 * gib).toLong()
        for (locale in listOf("en-US", "de-DE", "fr-FR", "es-ES", "it-IT", "pt-BR")) {
            assertEquals(locale, parakeet to Reason.BEST_FIT, pick(locale, sixGb).let { it.engine.id to it.reason })
        }
        val fourGb = (3.6 * gib).toLong()
        assertEquals("parakeet-tdt-110m-en", pick("en-US", fourGb).engine.id)
        assertEquals("canary-180m-flash", pick("de-DE", fourGb).engine.id)
    }

    /** #45's and #37's acceptance, with the shipped costs rather than the pinned table. */
    @Test
    fun `a fresh install recommends Ultra, 110M on small or slow English phones, Nemotron or Parakeet-ja elsewhere`() {
        fun shipped(language: String, ram: Long = pixel8a, factor: Double = 1.0, threads: Int = 4): EngineRecommender.Recommendation =
            recommend(language, ram, SpeedBudget.budget(factor), SpeedBudget.costsAt(threads))
        for (locale in listOf("en-US", "de-DE", "es-ES", "fr-FR", "it-IT", "pt-BR", "pl-PL")) {
            assertEquals(locale, parakeet, shipped(locale).engine.id)
        }
        val threeGb = (2.7 * gib).toLong() // as a 3 GB phone reports it
        // A 3 GB phone fits Ultra's 4-bit encoder without ORT's arena (1.01 GB, #119); it got 110M before.
        assertEquals(parakeet to Reason.BEST_FIT, shipped("en-US", ram = threeGb).let { it.engine.id to it.reason })
        assertTrue(SpeedBudget.runsLean(parakeet, threeGb))
        assertEquals("parakeet-tdt-110m-en", shipped("en-US", factor = SpeedBudget.MIN_FACTOR, threads = 2).engine.id)
        // Hindi, Arabic and Vietnamese: Nemotron 3.5, on a 3 GB phone too.
        for (locale in listOf("hi-IN", "ar-SA", "vi-VN")) {
            assertEquals(locale, nemotron to Reason.BEST_FIT, shipped(locale).let { it.engine.id to it.reason })
            assertEquals(locale, nemotron to Reason.BEST_FIT, shipped(locale, ram = threeGb).let { it.engine.id to it.reason })
        }
        // Japanese: Parakeet-ja (#60), on a 3 GB phone too, there without ORT's arena (1.03 GB).
        assertEquals(parakeetJa to Reason.BEST_FIT, shipped("ja-JP").let { it.engine.id to it.reason })
        assertEquals(parakeetJa to Reason.BEST_FIT, shipped("ja-JP", ram = threeGb).let { it.engine.id to it.reason })
        assertTrue(SpeedBudget.runsLean(parakeetJa, threeGb))
        // Norwegian: turbo, never Nemotron or Qwen3 (#37), until #264; now the English recommendation.
        assertEquals(parakeet to Reason.BEST_FIT, shipped("nb-NO").let { it.engine.id to it.reason })
        assertEquals(parakeet to Reason.BEST_FIT, shipped("nb-NO", ram = threeGb).let { it.engine.id to it.reason })
        // Turkish: kulak on both since #259 (the shipped catalog: [ruleCatalog] leaves it out).
        for (ram in listOf(pixel8a, threeGb)) {
            val tr = recommend("tr-TR", ram, SpeedBudget.budget(1.0), SpeedBudget.costsAt(4), catalog = SttEngineCatalog::byId)
            assertEquals(kulak to Reason.BEST_FIT, tr.engine.id to tr.reason)
        }
        // Chinese and Korean without the Nano and X-ASR: Qwen3 (#50), lean on a Pixel 8a. On smaller phones it
        // doesn't fit (1.88 GB lean), but is the only candidate since #264 (turbo, lean from 4.25 GiB, before).
        for (locale in listOf("zh-CN", "ko-KR")) {
            assertEquals(locale, qwen3 to Reason.MAY_BE_SLOW, shipped(locale, ram = (7.4 * gib).toLong()).let { it.engine.id to it.reason })
            for (ram in listOf(threeGb, (4.25 * gib).toLong())) {
                assertEquals(locale, qwen3 to Reason.LOW_MEMORY, shipped(locale, ram = ram).let { it.engine.id to it.reason })
            }
        }
        // Swahili: turbo until #264, Omnilingual ASR now.
        assertEquals(omni, shipped("sw-KE", ram = 12 * gib).engine.id)
        // A 3 GB German, French or Italian phone: Ultra, lean (#119). Before it German and French got
        // Canary (#45 fix round), and Italian Ultra as the least memory, with nothing Italian fitting.
        for (locale in listOf("de-DE", "fr-FR", "it-IT")) {
            assertEquals(locale, parakeet to Reason.BEST_FIT, shipped(locale, ram = threeGb).let { it.engine.id to it.reason })
        }
        // A 4 GB phone (3.6 GB reported) fits Ultra with ORT's memory arena since #119 (lean since
        // #47, 6 GB with the arena since #31, 8 GB before).
        val fourGb = (3.6 * gib).toLong()
        for (locale in listOf("de-DE", "en-US", "it-IT")) assertEquals(locale, parakeet, shipped(locale, ram = fourGb).engine.id)
        assertFalse(SpeedBudget.runsLean(parakeet, fourGb))
        assertFalse(SpeedBudget.runsLean("parakeet-tdt-110m-en", threeGb))
    }

    @Test
    fun `a 4 GB German, French or Spanish phone gets Canary, never an English phone`() {
        for (locale in listOf("de-DE", "fr-FR", "es-ES")) {
            assertEquals(locale, "canary-180m-flash" to Reason.LIGHTER_FOR_PHONE, pick(locale, 4 * gib).let { it.engine.id to it.reason })
        }
        // 8 GB: Ultra, as before.
        assertEquals(parakeet to Reason.BEST_FIT, pick("de-DE").let { it.engine.id to it.reason })
        // English: 110M, even when 110M fell behind on this phone (Canary is slower still).
        assertEquals("parakeet-tdt-110m-en", pick("en-US", 4 * gib).engine.id)
        val en = recommend("en-US", 4 * gib, SpeedBudget.budget(1.0), reference, setOf("parakeet-tdt-110m-en"))
        assertTrue(en.engine.id != "canary-180m-flash")
        // Italian is neither Canary's nor, since #37, Nemotron's: Ultra and turbo are too big for
        // the pinned table's 4 GB phone, and Ultra needs the less memory.
        assertEquals(parakeet to Reason.LOW_MEMORY, pick("it-IT", 4 * gib).let { it.engine.id to it.reason })
        // A language nothing covers falls back to the English candidates, still without Canary.
        assertEquals("parakeet-tdt-110m-en", pick("zu-ZA", 4 * gib).engine.id)
    }

    @Test
    fun `Recognition language on Auto follows the system locale, a chosen one overrides it`() {
        fun forPrefs(prefs: SpeechPrefs, systemLocale: String) =
            recommend(prefs.spokenLanguage(systemLocale), pixel8a, SpeedBudget.budget(1.0), reference).engine.id
        assertEquals(parakeet, forPrefs(SpeechPrefs(), "de-DE"))
        assertEquals(parakeetJa, forPrefs(SpeechPrefs(), "ja-JP"))
        assertEquals(nemotron, forPrefs(SpeechPrefs(), "hi-IN"))
        // A German phone whose user speaks Japanese, and the other way round.
        assertEquals(parakeetJa, forPrefs(SpeechPrefs(recognitionLanguage = "ja"), "de-DE"))
        assertEquals(parakeet, forPrefs(SpeechPrefs(recognitionLanguage = "de"), "ja-JP"))
        assertEquals(qwen3, forPrefs(SpeechPrefs(recognitionLanguage = "ko"), "en-US"))
        assertEquals(nemotron, forPrefs(SpeechPrefs(recognitionLanguage = "vi"), "en-US"))
    }

    @Test
    fun `an engine that fell behind on this phone is passed over`() {
        val budget = SpeedBudget.budget(1.0)
        fun pick(language: String, tooSlow: Set<String>, ram: Long = pixel8a) =
            recommend(language, ram, budget, reference, tooSlow).let { it.engine.id to it.reason }
        // Parakeet Ultra fell behind: the next English candidate, Parakeet 110M.
        assertEquals("parakeet-tdt-110m-en" to Reason.LIGHTER_FOR_PHONE, pick("en-US", setOf(parakeet)))
        // #261: the same with the shipped catalog and costs, on a 3 GB phone (the Nano doesn't fit): 110M is 0.025
        // outside Ultra's English margin, kept as its lighter fallback (NEAR_BEST_EXEMPT).
        val shipped = EngineRecommender.recommend(
            "en-US", (2.7 * gib).toLong(), budget, SpeedBudget.REFERENCE, setOf(parakeet), SttEngineCatalog::byId,
        )
        assertEquals("parakeet-tdt-110m-en" to Reason.LIGHTER_FOR_PHONE, shipped.engine.id to shipped.reason)
        // Both Parakeets fell behind: no other English candidate here (turbo isn't one since #264, Nemotron has no
        // English since #37), so the cheaper, 110M, marked slow.
        assertEquals("parakeet-tdt-110m-en" to Reason.MAY_BE_SLOW, pick("en-US", setOf(parakeet, "parakeet-tdt-110m-en")))
        // Nemotron fell behind (#47): it stays, marked slow, the only Hindi candidate since #264 (turbo, at 3.6x
        // its estimate, would have fallen behind too).
        for (ram in listOf(4 * gib, pixel8a, 12 * gib)) {
            assertEquals("$ram", nemotron to Reason.MAY_BE_SLOW, pick("hi-IN", setOf(nemotron), ram))
        }
    }

    @Test
    fun `an unproven engine beats one that fell behind only at no higher estimated cost`() {
        // A budget nothing fits (0.2 x 1.25): Ultra (1.0) and 110M are both over it. English, where the two are
        // near each other (110M 6.9 against Ultra's 5.0, inside the margin). Turbo and Nemotron were the pair until #264.
        val small = "parakeet-tdt-110m-en"
        val ultraCost = reference.getValue(parakeet).relativeCost
        fun pick(smallCost: Double, tooSlow: Set<String>) = recommend(
            "en-US", pixel8a, 0.2, reference + (small to EngineSpeed(smallCost, 810)), tooSlow,
        ).let { it.engine.id to it.reason }
        // Nothing has fallen behind yet: the cheaper of the two.
        assertEquals(small to Reason.MAY_BE_SLOW, pick(0.5, emptySet()))
        // Ultra fell behind; 110M, unproven, costs less, the same, or more than it.
        assertEquals(small to Reason.MAY_BE_SLOW, pick(ultraCost - 0.1, setOf(parakeet)))
        assertEquals(small to Reason.MAY_BE_SLOW, pick(ultraCost, setOf(parakeet)))
        assertEquals(parakeet to Reason.MAY_BE_SLOW, pick(ultraCost + 0.1, setOf(parakeet)))
        // 110M fell behind instead: Ultra, unproven and cheaper, wins.
        assertEquals(parakeet to Reason.MAY_BE_SLOW, pick(1.2, setOf(small)))
    }

    @Test
    fun `a phone Ultra fits only without the arena gets it lean, counted at its lean memory and cost`() {
        // Ultra 1700 MB with the arena, 1200 MB and 1.4x the cost without.
        val lean = reference + (parakeet to EngineSpeed(1.0, 1700, LeanMode(peakRssMb = 1200, costFactor = 1.4)))
        fun pick(table: Map<String, EngineSpeed>, ram: Long, locale: String = "de-DE", factor: Double = 1.0): String =
            recommend(locale, ram, SpeedBudget.budget(factor), table).engine.id
        val fourGb = (3.6 * gib).toLong() // as a 4 GB phone reports it: 1475 MB allowed
        assertFalse(SpeedBudget.runsLean(parakeet, pixel8a, lean))
        assertEquals(parakeet, pick(lean, pixel8a))
        assertTrue(SpeedBudget.runsLean(parakeet, fourGb, lean))
        assertEquals(parakeet, pick(lean, fourGb))
        // Without a lean mode Ultra doesn't fit 4 GB: Canary.
        assertEquals("canary-180m-flash", pick(lean + (parakeet to EngineSpeed(1.0, 1700)), fourGb))
        // At 0.3x a Pixel's speed the budget is 1.07 x 1.25 = 1.34: Ultra with the arena (1.0) is within it,
        // lean (1.4) isn't, so the 4 GB English phone gets 110M instead.
        assertEquals(parakeet, pick(lean, pixel8a, "en-US", factor = 0.3))
        assertEquals("parakeet-tdt-110m-en", pick(lean, fourGb, "en-US", factor = 0.3))
    }

    @Test
    fun `a 6 GB phone runs turbo lean, an 8 GB one with the arena, and neither recommends it (#58, #264)`() {
        val table = reference + (turbo to TURBO_SPEED)
        val sixGb = (5.5 * gib).toLong() // as a 6 GB phone reports it: 2253 MB allowed
        val eightGb = (7.4 * gib).toLong()
        assertTrue(SpeedBudget.runsLean(turbo, sixGb, table))
        assertFalse(SpeedBudget.runsLean(turbo, eightGb, table))
        assertEquals(EngineSpeed(9.79 * 1.24, 1660), SpeedBudget.forPhone(sixGb, table).getValue(turbo))
        assertEquals(TURBO_SPEED, SpeedBudget.forPhone(eightGb, table).getValue(turbo))
        // Its languages got it as "may be slow" on 6 GB phones (#58) until #264; now the English recommendation, as
        // the languages nothing covers, on every phone and speed.
        for (locale in listOf("nb-NO", "he-IL", "ur-PK", "id-ID")) {
            for (ram in listOf((3.6 * gib).toLong(), sixGb, eightGb)) for (factor in listOf(1.0, 4.0)) {
                val r = recommend(locale, ram, SpeedBudget.budget(factor), table)
                assertEquals("$locale $ram $factor", recommend("zu-ZA", ram, SpeedBudget.budget(factor), table).engine.id, r.engine.id)
                assertFalse(locale, r.languageCovered)
            }
        }
    }

    @Test
    fun `real 4 to 12 GB phones get Qwen3 for Thai, and for Chinese without the Nano and X-ASR`() {
        // Phones report less than their nominal RAM: 6 GB about 5.5 GiB, 8 GB (a Pixel 8a) about 7.4.
        fun shipped(ram: Double, locale: String = "th-TH") =
            SpeechPrefs(deviceProbeMs = SpeedBudget.PROBE_REFERENCE_MS).recommendation((ram * gib).toLong(), locale)
                .let { it.engine.id to it.reason }
        // #202: the shipped catalog, the Nano in it: Chinese in Traditional characters gets it on every phone below
        // that fits it; in Simplified ones X-ASR (#234), on these and smaller phones.
        for (ram in listOf(5.5, 7.4, 11.3)) assertEquals(nano to Reason.BEST_FIT, shipped(ram, "zh-TW"))
        for (ram in listOf(1.8, 3.6, 5.5, 7.4, 11.3)) assertEquals(xasr to Reason.BEST_FIT, shipped(ram, "zh-CN"))
        // Thai gets Qwen3 since #261 (about as accurate as turbo, #264 item 1): lean on 6 and 8 GB phones, "may be
        // slow"; a 4 GB phone fits it neither way, the only candidate all the same.
        for (ram in listOf(5.5, 7.4, 11.3)) assertEquals("$ram", qwen3 to Reason.MAY_BE_SLOW, shipped(ram))
        assertEquals(qwen3 to Reason.LOW_MEMORY, shipped(3.6))
        // Without the Nano and X-ASR (a phone neither fits), 12 GB and 6 GB (lean, #47) fit Qwen3 for Chinese.
        fun noNano(ram: Double) = recommend("zh-CN", (ram * gib).toLong(), SpeedBudget.budget(1.0)).let { it.engine.id to it.reason }
        assertEquals(qwen3 to Reason.MAY_BE_SLOW, noNano(11.3))
        assertEquals(qwen3 to Reason.MAY_BE_SLOW, noNano(5.5))
        // A user engine does run lean in the recommendation: 3 GB gets Parakeet Ultra (#119; 4 GB before).
        assertEquals(parakeet, shipped(2.7, "de-DE").first)
    }

    /**
     * #202 (Max, 2026-12-10, option B): Cohere Transcribe 2.0 Nano is the one recommended engine for its 14
     * languages on every phone it fits, over the margin and the engines that led there before (Qwen3-ASR in
     * Chinese included). The shipped catalog and table. Since #240 its 4/8-bit encoder needs 1.38 GB within 40 %
     * of the RAM, so 4 GB phones (3.37 GiB reported, and up) fit it; 6 GB ones did before (1.73 GB). Its lean mode
     * (1.13 GB) isn't counted ([LeanMode.recommended], #240), so smaller phones keep the picks they had.
     */
    @Test
    fun `a fresh install recommends Cohere Nano for its 14 languages on every phone it fits (#202)`() {
        fun shipped(language: String, ram: Double, factor: Double = 1.0, tooSlow: Set<String> = emptySet()) =
            EngineRecommender.recommend(language, (ram * gib).toLong(), SpeedBudget.budget(factor), tooSlow = tooSlow)
        assertEquals(SttEngineCatalog.COHERE_LANGUAGES.toSet(), EngineRecommender.COHERE_NANO_RECOMMENDED)
        assertEquals(14, EngineRecommender.COHERE_NANO_RECOMMENDED.size)
        val locales = listOf(
            // Chinese in Traditional characters: in Simplified ones X-ASR leads (#234, its own test).
            "en-US", "en-GB", "el-GR", "ja-JP", "zh-TW", "zh-HK", "ko-KR", "fr-FR", "de-DE", "es-MX", "it-IT", "pt-BR",
            "nl-NL", "pl-PL", "vi-VN", "ar-EG",
        )
        // 4, 6, 8 and 12 GB phones as they report their RAM; a Pixel 6a's speed, an 8a's, the fastest; the slowest.
        for (locale in locales) for (ram in listOf(3.6, 5.5, 7.4, 11.3)) {
            for (factor in listOf(SpeedBudget.MIN_FACTOR, 157.0 / 282, 1.0, 4.0)) {
                val r = shipped(locale, ram, factor)
                assertEquals("$locale $ram $factor", nano to Reason.BEST_FIT, r.engine.id to r.reason)
                assertTrue(locale, r.languageCovered)
            }
        }
        // Plain "zh" is Simplified: X-ASR's (#234).
        for (language in EngineRecommender.COHERE_NANO_RECOMMENDED - "zh") assertEquals(language, nano, shipped(language, 7.4).engine.id)
        assertEquals(nano, shipped("zh-Hant", 7.4).engine.id)
        // Where it doesn't fit with the arena (a 3 GB phone, or one reporting up to 3.36 GiB) or fell behind, the
        // engine the rules pick without it, now as the lighter one for the phone: Ultra for English, as before #202.
        assertEquals(EngineSpeed(1.02, 1380, LeanMode(1130, 1.23, recommended = false)), SpeedBudget.REFERENCE[nano])
        assertFalse(EngineRecommender.fitsMemory(1380, (3.36 * gib).toLong()))
        assertTrue(EngineRecommender.fitsMemory(1380, (3.37 * gib).toLong()))
        // Korean and Traditional Chinese keep the Nano there since #264, lean (TurboNeverRecommendedTest).
        for (locale in locales - listOf("ko-KR", "zh-TW", "zh-HK")) for (ram in listOf(1.8, 2.7, 3.0, 3.25, 3.36)) {
            val without = recommend(locale, (ram * gib).toLong(), SpeedBudget.budget(1.0)).engine.id
            assertEquals("$locale $ram", without, shipped(locale, ram).engine.id)
        }
        for (locale in listOf("ko-KR", "zh-TW", "zh-HK")) for (ram in listOf(1.8, 2.7, 3.0, 3.25, 3.36)) {
            assertEquals("$locale $ram", nano, shipped(locale, ram).engine.id)
        }
        assertEquals(parakeet to Reason.LIGHTER_FOR_PHONE, shipped("en-US", 2.7).let { it.engine.id to it.reason })
        // Its lean mode would fit 3.0 GiB (1.13 GB within 40 %), but isn't counted (#240) outside Korean and Traditional
        // Chinese (#264): Ultra, as without it.
        assertTrue(EngineRecommender.fitsMemory(1130, (3.0 * gib).toLong()))
        assertEquals(parakeet to Reason.LIGHTER_FOR_PHONE, shipped("en-US", 3.0).let { it.engine.id to it.reason })
        // A user who picks it there still runs it, lean (OrtTuning.forPhone).
        assertTrue(SpeedBudget.runsLean(nano, (3.0 * gib).toLong()))
        assertEquals(parakeet to Reason.LIGHTER_FOR_PHONE, shipped("en-US", 7.4, tooSlow = setOf(nano)).let { it.engine.id to it.reason })
        assertEquals(qwen3, shipped("zh-TW", 11.3, tooSlow = setOf(nano)).engine.id)
        // The slowest phone with 2 recognizer threads: its encoder-bound cost (1.02 x 1.45) is over the budget there,
        // as Ultra's is, so English gets Parakeet 110M as before #202 (SpeedBudget.threadPenalty).
        val twoThreads = SpeedBudget.costsAt(2)
        val slowest = SpeedBudget.budget(SpeedBudget.MIN_FACTOR)
        assertEquals(
            "parakeet-tdt-110m-en",
            EngineRecommender.recommend("en-US", (7.4 * gib).toLong(), slowest, twoThreads).engine.id,
        )
    }

    /**
     * #234's acceptance (Max, 2026-12-19): a fresh install recommends X-ASR on Chinese phones written in Simplified
     * characters, on every phone it fits (0.43 GB: 2 GB phones included) at every speed, over the Nano and Qwen3-ASR
     * (#206: 1.5 s to the Final against Qwen3's 4-28 s). It writes no Traditional characters, so a phone set to
     * them keeps what it got before (the Nano where it fits) and is never recommended X-ASR.
     */
    @Test
    fun `X-ASR for Chinese in Simplified characters on every phone it fits, never in Traditional (#234)`() {
        fun shipped(language: String, ram: Double, factor: Double = 1.0, tooSlow: Set<String> = emptySet()) =
            EngineRecommender.recommend(language, (ram * gib).toLong(), SpeedBudget.budget(factor), tooSlow = tooSlow)
        assertEquals(setOf("zh"), EngineRecommender.XASR_RECOMMENDED)
        assertTrue(xasr in EngineRecommender.SOLE_RECOMMENDATIONS)
        val simplified = listOf("zh", "zh-CN", "zh-SG", "zh-Hans", "zh-Hans-CN", "zh-Hans-HK", "zh_CN")
        val traditional = listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant", "zh-Hant-TW", "zh-Hant-CN")
        val rams = listOf(1.8, 2.7, 3.6, 5.5, 7.4, 11.3)
        val factors = listOf(SpeedBudget.MIN_FACTOR, 157.0 / 282, 1.0, 4.0)
        for (ram in rams) for (factor in factors) {
            for (locale in simplified) {
                val r = shipped(locale, ram, factor)
                assertEquals("$locale $ram $factor", xasr to Reason.BEST_FIT, r.engine.id to r.reason)
                assertTrue(locale, r.languageCovered)
            }
            for (locale in traditional) {
                // What it got before X-ASR, on every phone.
                val before = EngineRecommender.recommend(
                    locale, (ram * gib).toLong(), SpeedBudget.budget(factor),
                    catalog = { id -> if (id == xasr) null else SttEngineCatalog.byId(id) },
                )
                assertEquals("$locale $ram $factor", before, shipped(locale, ram, factor))
                for (tooSlow in listOf(emptySet(), setOf(nano))) assertFalse(locale, shipped(locale, ram, factor, tooSlow).engine.id == xasr)
            }
        }
        assertEquals(nano, shipped("zh-TW", 7.4).engine.id)
        // Where X-ASR fell behind: the Nano, the other leader in Chinese, where it fits; else X-ASR is still the
        // cheapest about-as-good one (Qwen3 and turbo cost far more).
        assertEquals(nano to Reason.LIGHTER_FOR_PHONE, shipped("zh-CN", 7.4, tooSlow = setOf(xasr)).let { it.engine.id to it.reason })
        assertEquals(nano to Reason.LIGHTER_FOR_PHONE, shipped("zh-CN", 3.6, tooSlow = setOf(xasr)).let { it.engine.id to it.reason }) // 4 GB since #240
        assertEquals(xasr to Reason.MAY_BE_SLOW, shipped("zh-CN", 2.7, tooSlow = setOf(xasr)).let { it.engine.id to it.reason })
        // Too little memory even for it (0.43 GB within 40 % of 1 GB): the one needing the least memory, still X-ASR.
        assertEquals(xasr to Reason.LOW_MEMORY, shipped("zh-CN", 1.0).let { it.engine.id to it.reason })
        // Not offered beyond Chinese: Cantonese, Japanese and English phones never get it.
        for (locale in listOf("yue-HK", "ja-JP", "en-US", "ko-KR")) assertFalse(locale, shipped(locale, 7.4).engine.id == xasr)
    }

    /**
     * #234 (head, 2026-12-19): Settings → Recognition language set to plain "Chinese" follows the phone's script. On
     * a phone set to Traditional characters it counts as Traditional (no X-ASR); on any other phone it is Simplified.
     */
    @Test
    fun `a plain Chinese choice on a Traditional phone counts as Traditional (#234)`() {
        val eightGb = (7.4 * gib).toLong()
        val chinese = SpeechPrefs(recognitionLanguage = "zh", deviceProbeMs = SpeedBudget.PROBE_REFERENCE_MS)
        for (locale in listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant-TW")) {
            assertEquals(locale, nano, chinese.recommendation(eightGb, locale).engine.id)
            assertEquals(locale, "zh", chinese.recommendation(eightGb, locale).language)
        }
        for (locale in listOf("zh-CN", "zh-SG", "en-US", "ja-JP", "zh-Hans-HK")) {
            assertEquals(locale, xasr, chinese.recommendation(eightGb, locale).engine.id)
        }
        // On Auto the phone's locale decides as before; another chosen language is unaffected.
        val auto = SpeechPrefs(deviceProbeMs = SpeedBudget.PROBE_REFERENCE_MS)
        assertEquals(nano, auto.recommendation(eightGb, "zh-TW").engine.id)
        assertEquals(xasr, auto.recommendation(eightGb, "zh-CN").engine.id)
        assertEquals(nano, SpeechPrefs(recognitionLanguage = "ja", deviceProbeMs = SpeedBudget.PROBE_REFERENCE_MS)
            .recommendation(eightGb, "zh-TW").engine.id)
    }

    /** #234: every language but Chinese gets what it got before X-ASR, on every phone. */
    @Test
    fun `outside Chinese the recommendation is the one without X-ASR (#234)`() {
        val withoutXasr: (String) -> SttEngineDescriptor? = { id -> if (id == xasr) null else SttEngineCatalog.byId(id) }
        val languages = EngineLanguages.userChoices() - "zh" + listOf("yue-HK", "en-GB", "ja-JP", "ko-KR")
        val rams = listOf(1.8, 2.7, 3.6, 5.5, 7.4, 11.3).map { (it * gib).toLong() }
        for (language in languages) for (ram in rams) for (factor in listOf(SpeedBudget.MIN_FACTOR, 1.0, 4.0)) {
            val now = EngineRecommender.recommend(language, ram, SpeedBudget.budget(factor))
            val before = EngineRecommender.recommend(language, ram, SpeedBudget.budget(factor), catalog = withoutXasr)
            assertEquals("$language $ram $factor", before, now)
        }
    }

    /**
     * #208's acceptance: a fresh install recommends GigaAM Multilingual on Kazakh, Kyrgyz, Uzbek, Belarusian, Tajik,
     * Azerbaijani, Armenian and Georgian phones (turbo, nothing, or Omnilingual before) and GigaAM v4 on Russian ones
     * (Ultra before), on every phone they fit; elsewhere nothing changes (the next test).
     */
    @Test
    fun `GigaAM Multilingual for its eight languages and v4 for Russian on every phone they fit (#208)`() {
        fun shipped(language: String, ram: Double, factor: Double = 1.0, tooSlow: Set<String> = emptySet()) =
            EngineRecommender.recommend(language, (ram * gib).toLong(), SpeedBudget.budget(factor), tooSlow = tooSlow)
        val eight = listOf("kk-KZ", "ky-KG", "uz-UZ", "be-BY", "tg-TJ", "az-AZ", "hy-AM", "ka-GE")
        for (ram in listOf(3.6, 5.5, 7.4, 11.3)) for (factor in listOf(157.0 / 282, 1.0, 4.0)) {
            for (locale in eight) {
                val r = shipped(locale, ram, factor)
                assertEquals("$locale $ram $factor", gigaamMl to Reason.BEST_FIT, r.engine.id to r.reason)
                assertTrue(locale, r.languageCovered)
            }
            val r = shipped("ru-RU", ram, factor)
            assertEquals("ru $ram $factor", gigaamV4 to Reason.BEST_FIT, r.engine.id to r.reason)
        }
        // A 3 GB phone (2.7 GB reported) has room for neither turbo nor Multilingual (1.46 GB, no lean mode): the
        // one needing the least memory, Multilingual; Georgian, where Omnilingual runs lean, keeps it there.
        assertEquals(gigaamMl to Reason.LOW_MEMORY, shipped("kk-KZ", 2.7).let { it.engine.id to it.reason })
        assertEquals(omni to Reason.LIGHTER_FOR_PHONE, shipped("ka-GE", 2.7).let { it.engine.id to it.reason })
        // v4 needs 0.72 GB: a 2 GB phone runs it.
        assertEquals(gigaamV4 to Reason.BEST_FIT, shipped("ru-RU", 1.8).let { it.engine.id to it.reason })
        // Where v4 fell behind: Ultra (6.4), within the margin of Multilingual's 4.6 and cheaper.
        assertEquals(parakeet, shipped("ru-RU", 7.4, tooSlow = setOf(gigaamV4)).engine.id)
        // Ukrainian isn't one of GigaAM's: Ultra stays (#208's issue).
        assertEquals(parakeet, shipped("uk-UA", 7.4).engine.id)
    }

    /**
     * #208: every language but GigaAM's nine gets what it got before GigaAM, on every phone (Romanian, Polish,
     * German and Spanish too, which Multilingual-v2 transcribes but isn't offered for).
     */
    @Test
    fun `outside GigaAM's nine languages the recommendation is the one without it (#208)`() {
        val gigaam = EngineLanguages.GIGAAM_MULTILINGUAL + "ru"
        val withoutGigaam: (String) -> SttEngineDescriptor? = { id -> if (id == gigaamV4 || id == gigaamMl) null else SttEngineCatalog.byId(id) }
        val languages = EngineLanguages.userChoices() - gigaam + listOf("ro-RO", "pl-PL", "de-DE", "es-ES", "uk-UA", "tt", "ba", "tk")
        val rams = listOf(1.8, 2.7, 3.6, 5.5, 7.4, 11.3).map { (it * gib).toLong() }
        for (language in languages) for (ram in rams) for (factor in listOf(SpeedBudget.MIN_FACTOR, 1.0, 4.0)) {
            val now = EngineRecommender.recommend(language, ram, SpeedBudget.budget(factor))
            val before = EngineRecommender.recommend(language, ram, SpeedBudget.budget(factor), catalog = withoutGigaam)
            assertEquals("$language $ram $factor", before, now)
        }
    }

    /** #202: languages Cohere doesn't cover get exactly what they got before, on every phone. */
    @Test
    fun `outside Cohere's 14 languages the recommendation is the one without the Nano (#202)`() {
        val languages = EngineLanguages.userChoices() - EngineRecommender.COHERE_NANO_RECOMMENDED + listOf("xx", "zu-ZA", "bn-BD", "hi-IN")
        val rams = listOf(1.8, 2.7, 3.6, 5.5, 7.4, 11.3, 15.0).map { (it * gib).toLong() }
        val slow = listOf(emptySet(), setOf(parakeet), setOf(nemotron, turbo))
        val withoutNano: (String) -> SttEngineDescriptor? = { id -> if (id == nano) null else SttEngineCatalog.byId(id) }
        for (language in languages) for (ram in rams) for (factor in listOf(SpeedBudget.MIN_FACTOR, 1.0, 4.0)) for (tooSlow in slow) {
            val now = recommend(language, ram, SpeedBudget.budget(factor), tooSlow = tooSlow, catalog = SttEngineCatalog::byId)
            val before = recommend(language, ram, SpeedBudget.budget(factor), tooSlow = tooSlow, catalog = withoutNano)
            assertEquals("$language $ram $factor $tooSlow", before, now)
            assertFalse(now.engine.id == nano)
        }
        assertEquals("hi" to nemotron, recommend("hi-IN", pixel8a, SpeedBudget.budget(1.0), catalog = SttEngineCatalog::byId).let { it.language to it.engine.id })
    }

    /**
     * #202: the 2B (behind [SttEngineCatalog.OFFER_COHERE_2]) is never recommended, even as a user engine on a
     * phone that passes its RAM gate and affords it.
     */
    @Test
    fun `the 2B is never recommended (#202)`() {
        assertTrue(SttEngineCatalog.COHERE_2 in EngineRecommender.NOT_RECOMMENDED)
        val offered: (String) -> SttEngineDescriptor? = { id -> if (id == SttEngineCatalog.COHERE_2) SttEngineCatalog.cohere2 else SttEngineCatalog.byId(id) }
        val table = SpeedBudget.REFERENCE + (SttEngineCatalog.COHERE_2 to EngineSpeed(3.80, 4390))
        for (language in EngineRecommender.COHERE_NANO_RECOMMENDED) for (tooSlow in listOf(emptySet(), setOf(nano))) {
            val r = recommend(language, 16 * gib, SpeedBudget.budget(4.0), table, tooSlow, offered)
            assertFalse(language, r.engine.id == SttEngineCatalog.COHERE_2)
        }
    }

    /**
     * #240: a retired engine is never recommended. Granite, the one retired engine, is a developer engine, which the
     * recommender skips anyway, so this retires a user engine: GigaAM v4, Russian's pick on every phone.
     */
    @Test
    fun `a retired user engine is never recommended (#240)`() {
        val retiredV4: (String) -> SttEngineDescriptor? = { id ->
            SttEngineCatalog.byId(id)?.let { if (id == gigaamV4) it.copy(retired = true) else it }
        }
        for (ram in listOf(1.8, 3.6, 7.4)) for (factor in listOf(157.0 / 282, 1.0, 4.0)) {
            val budget = SpeedBudget.budget(factor)
            val ramBytes = (ram * gib).toLong()
            assertEquals("$ram $factor", gigaamV4, EngineRecommender.recommend("ru-RU", ramBytes, budget).engine.id)
            val retired = EngineRecommender.recommend("ru-RU", ramBytes, budget, catalog = retiredV4)
            assertFalse("$ram $factor", retired.engine.id == gigaamV4)
            assertTrue("$ram $factor", retired.languageCovered) // GigaAM Multilingual and others still cover Russian
        }
    }

    private companion object {
        /** Omnilingual ASR's [SpeedBudget.REFERENCE] row (#184), pinned. */
        val OMNI_SPEED = EngineSpeed(2.88, 1580, LeanMode(1080, 1.19))

        /** Whisper turbo's [SpeedBudget.REFERENCE] row with #58's lean mode, pinned. */
        val TURBO_SPEED = EngineSpeed(9.79, 2270, LeanMode(1660, 1.24))
    }
}
