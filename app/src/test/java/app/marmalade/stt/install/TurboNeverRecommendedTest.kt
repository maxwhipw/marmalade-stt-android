package app.marmalade.stt.install

import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.EngineRecommender.Reason
import app.marmalade.stt.ui.screen.EngineFact
import app.marmalade.stt.ui.screen.missingLanguages
import app.marmalade.stt.ui.screen.slowOnlyFact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #264 (Max, 2026-12-20: Whisper turbo isn't designed for phone processors): turbo is never recommended
 * or picked automatically, on the shipped catalog and [SpeedBudget.REFERENCE]; where no other engine may be
 * recommended for a language it is shown as "the only engine for Hebrew · slow on most phones"; a phone
 * running it keeps it.
 */
class TurboNeverRecommendedTest {

    private val gib = 1024L * 1024L * 1024L
    private val turbo = SttEngineCatalog.WHISPER_TURBO
    private val nano = SttEngineCatalog.COHERE_2_NANO
    private val rams = listOf(2.0, 2.5, 3.0, 3.6, 4.0, 5.5, 7.4, 11.3, 16.0).map { (it * gib).toLong() }
    private val factors = listOf(0.25, 1.0, 4.0)

    /** Every language some engine is offered for, as codes and a few regional tags that change the pick. */
    private val languages: List<String> =
        SttEngineCatalog.engines.flatMap { EngineLanguages.of(it) }.distinct().sorted() +
            listOf("zh-TW", "zh-Hant-HK", "zh-CN", "iw-IL", "no-NO", "zu-ZA")

    /** Every engine but turbo: each fell behind on this phone at once, the hardest case for the fallback rules. */
    private val allTooSlow = SttEngineCatalog.engines.map { it.id }.toSet() - turbo

    private fun prefs(tags: List<String>, ram: Long, factor: Double = 1.0, tooSlow: Set<String> = emptySet()) = SpeechPrefs(
        autoLanguages = tags.takeIf { it.size >= 2 }.orEmpty(),
        deviceProbeMs = (SpeedBudget.PROBE_REFERENCE_MS / factor).toLong(),
        deviceProbeThreads = SpeedBudget.REFERENCE_THREADS,
        deviceTotalMemBytes = ram,
        tooSlowEngineIds = tooSlow,
    )

    @Test
    fun `no language, phone or fallback recommends turbo, nor offers it as the lighter one`() {
        for (language in languages) for (ram in rams) for (factor in factors) for (tooSlow in listOf(emptySet(), allTooSlow)) {
            val what = "$language ${ram / (gib / 10) / 10.0} GiB x$factor slow=${tooSlow.size}"
            val budget = SpeedBudget.budget(factor)
            val r = EngineRecommender.recommend(language, ram, budget, SpeedBudget.REFERENCE, tooSlow)
            assertNotEquals(what, turbo, r.engine.id)
            val choices = SetupEngineChoices.choices(r, language, ram, budget, SpeedBudget.REFERENCE, tooSlow)
            assertNotEquals(what, turbo, choices.recommended.engine.id)
            assertNotEquals(what, turbo, choices.lighter?.id)
            // Turbo is offered only as itself: never among the ranked others too.
            assertFalse(what, choices.others.any { it.id == turbo })
            // Turbo is offered exactly where slowOnly names it, and picked first only where the language has no
            // recommendation of its own.
            assertEquals(what, EngineRecommender.slowOnly(language, ram)?.id, choices.slowOnly?.id)
            assertEquals(what, if (choices.slowOnly != null && !r.languageCovered) turbo else r.engine.id, choices.firstPick.id)
        }
    }

    @Test
    fun `the setup guide's language lists never recommend turbo either`() {
        val sets = listOf(
            listOf("he-IL", "en-US"), listOf("en-US", "he-IL"), listOf("en-US", "ja-JP", "sa-IN"),
            listOf("es-ES", "ca-ES", "en-GB"), listOf("nb-NO", "en-GB"), listOf("th-TH", "en-US"), listOf("ko-KR", "en-US"),
        )
        for (tags in sets) for (ram in rams) for (factor in factors) {
            val p = prefs(tags, ram, factor)
            val r = p.recommendation(ram, tags.first())
            assertNotEquals("$tags $ram $factor", turbo, r.engine.id)
            assertNotEquals("$tags $ram $factor", turbo, p.setupChoices(r, ram, tags.first()).lighter?.id)
        }
    }

    @Test
    fun `a phone running turbo keeps it when the new rules recommend something else`() {
        // Rules 11 recommended turbo for Hebrew; it was installed and running, nothing selected.
        val old = SpeechPrefs(recommendedEngineId = turbo, recommendationRules = "11", deviceTotalMemBytes = 8 * gib)
        assertTrue(old.recommendationOutdated)
        val now = old.recommendation(8 * gib, "he-IL").engine.id
        assertNotEquals(turbo, now)
        // The calibrator pins the running engine before storing the new recommendation (SpeedCalibrator).
        assertEquals(turbo, old.engineToPin(now) { it == turbo })
        // Not installed (recommended, never downloaded): nothing to keep.
        assertNull(old.engineToPin(now) { false })
        // Picked by hand: it stays the selection whatever is recommended.
        val picked = old.copy(selectedEngineId = turbo)
        assertNull(picked.engineToPin(now) { true })
        assertEquals(turbo, picked.copy(recommendedEngineId = now).activeEngine.id)
    }

    @Test
    fun `Hebrew, Catalan and Norwegian show turbo as the only engine for them, slow on most phones`() {
        for ((tag, code) in listOf("he-IL" to "he", "iw-IL" to "he", "ca-ES" to "ca", "nb-NO" to "nb", "no-NO" to "nb")) {
            assertEquals(tag, turbo, EngineRecommender.slowOnly(tag, 8 * gib)?.id)
            val p = prefs(listOf(tag), 8 * gib)
            val r = p.recommendation(8 * gib, tag)
            assertFalse(tag, r.languageCovered)
            val c = p.setupChoices(r, 8 * gib, tag)
            assertEquals(tag, turbo, c.slowOnly?.id)
            assertTrue(tag, c.slowOnlyLeads)
            assertEquals(tag, turbo, c.firstPick.id)
            assertEquals(tag, listOf(code), c.slowOnlyFor)
            assertNull(tag, c.lighter)
            assertEquals(tag, turbo, c.all.first().id)
            // The Engines tab says the same on turbo's card, and nothing on the others.
            val shown = p.copy(recommendedEngineId = r.engine.id)
            assertEquals(tag, EngineFact.SlowOnly(listOf(code)), slowOnlyFact(SttEngineCatalog.byId(turbo)!!, shown, tag))
            assertNull(tag, slowOnlyFact(SttEngineCatalog.byId(r.engine.id)!!, shown, tag))
        }
    }

    /** Max, 2026-12-20 23:42: a turbo-only main language with nothing else ticked keeps turbo first; with a language
     * that has its own pick, that pick is recommended and turbo stands beside it, unselected. */
    @Test
    fun `Hebrew and English on Auto recommend the English pick, with turbo beside it as the only engine for Hebrew`() {
        for (ram in listOf(6 * gib, 8 * gib)) for (tags in listOf(listOf("he-IL", "en-US"), listOf("he-IL", "ca-ES", "en-US"))) {
            val what = "$tags $ram"
            val p = prefs(tags, ram)
            val r = p.recommendation(ram, "he-IL")
            // English's own pick, as an English-only phone gets it.
            assertEquals(what, prefs(listOf("en-US"), ram).recommendation(ram, "en-US").engine.id, r.engine.id)
            assertTrue(what, r.languageCovered)
            val c = p.setupChoices(r, ram, "he-IL")
            assertFalse(what, c.slowOnlyLeads)
            assertEquals(what, r.engine.id, c.firstPick.id)
            assertEquals(what, r.engine.id, c.all.first().id)
            assertEquals(what, turbo, c.slowOnly?.id)
            assertEquals(what, tags.dropLast(1).map { it.substringBefore('-') }, c.slowOnlyFor)
            assertFalse(what, c.others.any { it.id == turbo })
            assertTrue(what, c.noneFitFor.isEmpty())
        }
        // Hebrew alone: as built, turbo first.
        val he = prefs(listOf("he-IL"), 8 * gib).let { it.setupChoices(it.recommendation(8 * gib, "he-IL"), 8 * gib, "he-IL") }
        assertTrue(he.slowOnlyLeads)
        assertEquals(turbo, he.firstPick.id)
        // English first, Hebrew second: unchanged, the English pick with turbo beside it.
        val enHe = prefs(listOf("en-US", "he-IL"), 8 * gib).let { it.setupChoices(it.recommendation(8 * gib, "en-US"), 8 * gib, "en-US") }
        assertFalse(enHe.slowOnlyLeads)
        assertEquals(turbo, enHe.slowOnly?.id)
    }

    @Test
    fun `turbo is the only engine for 38 languages, as the README and release notes say`() {
        val only = EngineLanguages.of(SttEngineCatalog.byId(turbo)!!).filter { code ->
            EngineRecommender.slowOnly(code, 8 * gib) != null &&
                SttEngineCatalog.engines.none { !it.developer && !it.retired && it.id != turbo && EngineLanguages.supports(it, code) }
        }.sorted()
        assertEquals(only.joinToString(" "), 38, only.size)
        assertTrue(listOf("he", "ca", "nb", "ur").all { it in only })
    }

    @Test
    fun `with several languages, turbo's card names each it alone writes, the main one uncovered too`() {
        // Hebrew and Catalan: both only turbo's; the English recommendation stands behind it.
        val heCa = prefs(listOf("he-IL", "ca-ES"), 8 * gib).let { it.setupChoices(it.recommendation(8 * gib, "he-IL"), 8 * gib, "he-IL") }
        assertEquals(turbo, heCa.slowOnly?.id)
        assertEquals(listOf("he", "ca"), heCa.slowOnlyFor)
        assertTrue(heCa.slowOnlyLeads)
        // Zulu (nothing writes it) and Hebrew: turbo is still offered, for Hebrew, and leads.
        val zuHe = prefs(listOf("zu-ZA", "he-IL"), 8 * gib).let { it.setupChoices(it.recommendation(8 * gib, "zu-ZA"), 8 * gib, "zu-ZA") }
        assertEquals(turbo, zuHe.slowOnly?.id)
        assertEquals(listOf("he"), zuHe.slowOnlyFor)
        assertEquals(turbo, zuHe.firstPick.id)
        // A stale turbo recommendation (rules 12) shows no badge on the Engines tab until it is redone.
        val stale = prefs(listOf("he-IL"), 8 * gib).copy(recommendedEngineId = turbo, recognitionLanguage = "he")
        assertNull(app.marmalade.stt.ui.screen.shownRecommendation(stale, "he-IL"))
    }

    /** Max, 2026-12-20 9:02 and 9:07 PM: never offer turbo as the only engine where it can't run; say so plainly. */
    @Test
    fun `where turbo doesn't fit the phone, setup says no engine for Hebrew fits and recommends the English pick`() {
        val small = (3.6 * gib).toLong() // a 4 GB phone: turbo's 1.66 GB lean peak needs 4.05 GiB
        assertNull(EngineRecommender.slowOnly("he-IL", small))
        assertTrue(EngineRecommender.noneFits("he-IL", small))
        assertFalse(EngineRecommender.noneFits("he-IL", 8 * gib))
        // Not where nothing writes the language, nor where another engine is recommended.
        assertFalse(EngineRecommender.noneFits("zu-ZA", small))
        assertFalse(EngineRecommender.noneFits("en-US", small))
        val p = prefs(listOf("he-IL"), small)
        val c = p.setupChoices(p.recommendation(small, "he-IL"), small, "he-IL")
        assertNull(c.slowOnly)
        assertFalse(c.slowOnlyLeads)
        assertEquals(listOf("he"), c.noneFitFor)
        assertNotEquals(turbo, c.firstPick.id)
        assertFalse(c.all.any { it.id == turbo })
        // With English ticked too: English's own pick, and the line for Hebrew (Max 9:07 PM: "the best engine for
        // the user's other languages").
        val heEn = prefs(listOf("he-IL", "en-US"), small).let { it.setupChoices(it.recommendation(small, "he-IL"), small, "he-IL") }
        assertEquals(listOf("he"), heEn.noneFitFor)
        assertNull(heEn.slowOnly)
        assertEquals(prefs(listOf("en-US"), small).recommendation(small, "en-US").engine.id, heEn.firstPick.id)
        // Said once: the recommended card names the main language, so no line above it repeats that.
        assertEquals("he", c.recommended.language)
        assertEquals(emptyList<String>(), app.marmalade.stt.ui.onboarding.noneFitHeadings(c))
        // There the card says no engine is good at all the languages, so the line above it names Hebrew.
        assertEquals(listOf("he"), app.marmalade.stt.ui.onboarding.noneFitHeadings(heEn))
        val heCa = prefs(listOf("he-IL", "ca-ES"), small).let { it.setupChoices(it.recommendation(small, "he-IL"), small, "he-IL") }
        assertEquals(listOf("he", "ca"), heCa.noneFitFor)
        assertEquals(listOf("ca"), app.marmalade.stt.ui.onboarding.noneFitHeadings(heCa))
        // The Engines tab: turbo's card says it may not fit; no only-engine pill there.
        val shown = p.copy(recommendedEngineId = c.recommended.engine.id)
        val facts = app.marmalade.stt.ui.screen.engineFactsFor(SttEngineCatalog.byId(turbo)!!, shown, false, null, "he-IL")
        assertTrue(EngineFact.MayNotFit in facts)
        assertFalse(facts.any { it is EngineFact.SlowOnly })
        // The English pick keeps its badge there, as setup gives it.
        assertEquals(c.recommended.engine.id, app.marmalade.stt.ui.screen.shownRecommendation(shown, "he-IL"))
        val big = app.marmalade.stt.ui.screen.engineFactsFor(SttEngineCatalog.byId(turbo)!!, prefs(listOf("he-IL"), 8 * gib), false, null, "he-IL")
        assertFalse(EngineFact.MayNotFit in big)
    }

    @Test
    fun `where Qwen3-ASR is offered but not recommended, turbo is slow on most phones, not the only engine`() {
        // #264 item 1: #261 measured Qwen3 clearly worse than turbo in these, Cantonese aside (Simplified characters).
        for (tag in listOf("id-ID", "fa-IR", "ms-MY", "mk-MK", "fil-PH", "yue-HK")) {
            val c = prefs(listOf(tag), 8 * gib).let { it.setupChoices(it.recommendation(8 * gib, tag), 8 * gib, tag) }
            assertEquals(tag, turbo, c.slowOnly?.id)
            assertEquals(tag, emptyList<String>(), c.slowOnlyFor)
            // No pill on its Engines card there (Max 9:01 PM: the speed bar says it is slow); still a card.
            val shown = prefs(listOf(tag), 8 * gib).copy(recommendedEngineId = SttEngineCatalog.PARAKEET_ULTRA)
            val facts = app.marmalade.stt.ui.screen.engineFactsFor(SttEngineCatalog.byId(turbo)!!, shown, false, null, tag)
            assertFalse(tag, facts.any { it is EngineFact.SlowOnly })
        }
    }

    @Test
    fun `languages another engine is recommended for show no only-engine line`() {
        for (tag in listOf("en-US", "de-DE", "ja-JP", "hi-IN", "ko-KR", "zh-TW", "ru-RU", "ta-IN", "mr-IN", "sw-KE", "tr-TR", "th-TH")) {
            assertNull(tag, EngineRecommender.slowOnly(tag, 8 * gib))
        }
        // Nothing covers Zulu, not even turbo: the English fallback, as before #264.
        assertNull(EngineRecommender.slowOnly("zu-ZA", 8 * gib))
    }

    @Test
    fun `Korean and Traditional Chinese phones too small for the Nano's arena get it lean, smaller ones as may not fit`() {
        for (tag in listOf("ko-KR", "zh-TW")) {
            // 3 GiB: the Nano's 1130 MB lean peak fits 40 % of it (2.76 GiB needed), its 1380 MB arena doesn't (3.37).
            val three = EngineRecommender.recommend(tag, 3 * gib, SpeedBudget.budget(1.0))
            assertEquals(tag, nano, three.engine.id)
            assertTrue(tag, SpeedBudget.runsLean(nano, 3 * gib, SpeedBudget.REFERENCE))
            assertNotEquals(tag, Reason.LOW_MEMORY, three.reason)
            // 2.5 GiB: it doesn't fit either way; still the Nano, marked as not fitting.
            val small = EngineRecommender.recommend(tag, (2.5 * gib).toLong(), SpeedBudget.budget(1.0))
            assertEquals(tag, nano to Reason.LOW_MEMORY, small.engine.id to small.reason)
        }
        // Simplified Chinese is X-ASR's, and English and Japanese don't count the Nano's lean mode (#240).
        assertNotEquals(nano, EngineRecommender.recommend("zh-CN", 3 * gib, SpeedBudget.budget(1.0)).engine.id)
        for (tag in listOf("en-US", "ja-JP", "de-DE")) {
            assertNotEquals(tag, nano, EngineRecommender.recommend(tag, 3 * gib, SpeedBudget.budget(1.0)).engine.id)
        }
    }

    @Test
    fun `Marathi and Swahili get Omnilingual ASR`() {
        for (tag in listOf("mr-IN", "sw-KE")) for (ram in listOf(4 * gib, 8 * gib)) {
            val r = EngineRecommender.recommend(tag, ram, SpeedBudget.budget(1.0))
            assertEquals(tag, SttEngineCatalog.OMNILINGUAL, r.engine.id)
            assertTrue(tag, r.languageCovered)
        }
    }

    @Test
    fun `English, Japanese and Sanskrit - the Nano recommended for the first two, turbo the only engine for Sanskrit`() {
        val tags = listOf("en-US", "ja-JP", "sa-IN")
        val p = prefs(tags, 8 * gib)
        val r = p.recommendation(8 * gib, "en-US")
        assertEquals(nano, r.engine.id)
        val c = p.setupChoices(r, 8 * gib, "en-US")
        assertFalse(c.servesAll)
        assertFalse(c.slowOnlyLeads)
        assertEquals(nano, c.firstPick.id)
        assertEquals(turbo, c.slowOnly?.id)
        assertEquals(listOf("sa"), c.slowOnlyFor)
        // The Nano's card says it doesn't transcribe Sanskrit; turbo's handles all three.
        val shown = p.copy(recommendedEngineId = nano)
        assertEquals(listOf("sa"), missingLanguages(SttEngineCatalog.byId(nano)!!, shown, "en-US"))
        assertEquals(emptyList<String>(), missingLanguages(SttEngineCatalog.byId(turbo)!!, shown, "en-US"))
        assertEquals(EngineFact.SlowOnly(listOf("sa")), slowOnlyFact(SttEngineCatalog.byId(turbo)!!, shown, "en-US"))
    }
}
