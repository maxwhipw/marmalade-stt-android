package app.marmalade.stt.install

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The setup guide's engines for a language (#244): the recommender's order, and the lighter option's rule. */
class SetupEngineChoicesTest {

    private fun choices(language: String, ramGib: Double, factor: Double = 1.0): SetupChoices {
        val ram = (ramGib * GIB).toLong()
        val budget = SpeedBudget.budget(factor)
        val recommendation = EngineRecommender.recommend(language, ram, budget)
        return SetupEngineChoices.choices(recommendation, language, ram, budget)
    }

    @Test
    fun `an English 4 GiB phone gets the Nano, with Parakeet 110M as the lighter option`() {
        // Rules 11 (#240): the Nano's 4/8-bit files fit from 3.37 GiB; at about 420 MB it gets a lighter option.
        val c = choices("en", 4.0)
        assertEquals(SttEngineCatalog.COHERE_2_NANO, c.recommended.engine.id)
        assertEquals(SttEngineCatalog.PARAKEET_110M, c.lighter?.id)
        assertFalse(SttEngineCatalog.PARAKEET_110M in c.others.map { it.id })
    }

    @Test
    fun `a language no engine covers offers the English engines, the lighter one too`() {
        val c = choices("xx", 4.0)
        assertFalse(c.recommended.languageCovered)
        // A language no engine covers never falls back to the Nano (EngineRecommender, #202).
        assertEquals(SttEngineCatalog.PARAKEET_ULTRA, c.recommended.engine.id)
        assertEquals(SttEngineCatalog.PARAKEET_110M, c.lighter?.id)
        assertTrue(c.all.all { EngineLanguages.supports(it, "en") })
    }

    @Test
    fun `on a phone too small for them, engines that don't fit its memory aren't offered`() {
        // 2.8 GiB: under the Nano's 3.37 GiB (rules 11) and turbo's memory; the recommender would still name them last.
        val c = choices("en", 2.8, factor = 0.6)
        assertEquals(SttEngineCatalog.PARAKEET_ULTRA, c.recommended.engine.id)
        assertEquals(SttEngineCatalog.PARAKEET_110M, c.lighter?.id)
        val offered = c.all.map { it.id }
        assertFalse(SttEngineCatalog.COHERE_2_NANO in offered)
        assertFalse(SttEngineCatalog.WHISPER_TURBO in offered)
    }

    @Test
    fun `a small recommended download gets no lighter option`() {
        val ultra = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))
        val small = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_110M))
        assertTrue(small.sizeBytes < SetupEngineChoices.LIGHTER_FROM_BYTES)
        val ranked = listOf(small, ultra).map { EngineRecommender.Recommendation(it, EngineRecommender.Reason.BEST_FIT, "en", true) }
        assertNull(SetupEngineChoices.lighter(ranked, "en", SpeedBudget.REFERENCE))
    }

    @Test
    fun `the lighter option must be at most half the download and need less memory`() {
        val ultra = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))
        val small = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_110M))
        val ranked = listOf(ultra, small).map { EngineRecommender.Recommendation(it, EngineRecommender.Reason.BEST_FIT, "en", true) }
        assertEquals(small, SetupEngineChoices.lighter(ranked, "en", SpeedBudget.REFERENCE))
        // Needing as much memory as Ultra at its peak, it isn't lighter.
        val heavy = SpeedBudget.REFERENCE + (small.id to EngineSpeed(0.4, SpeedBudget.REFERENCE.getValue(ultra.id).peakRssMb))
        assertNull(SetupEngineChoices.lighter(ranked, "en", heavy))
    }

    @Test
    fun `over every language and phone the list is the recommender's, without repeats, and the lighter one keeps the rule`() {
        for (language in EngineLanguages.userChoices() + "xx") for (ram in RAM_GIB) for (factor in FACTORS) {
            val c = choices(language, ram, factor)
            val where = "$language ${ram}G x$factor"
            val ids = c.all.map { it.id }
            assertEquals(where, ids.distinct(), ids)
            val spoken = if (c.recommended.languageCovered) language else "en"
            // #264: turbo only as itself, where the language has no recommendation of its own.
            c.slowOnly?.let { assertEquals(where, EngineRecommender.slowOnly(language, (ram * GIB).toLong()), it) }
            for (e in c.all) {
                assertTrue("$where ${e.id} for $spoken", EngineLanguages.supports(e, spoken))
                if (e == c.slowOnly) continue
                assertFalse("$where ${e.id}", e.developer || e.retired || e.id in EngineRecommender.NOT_RECOMMENDED)
                assertTrue("$where ${e.id}", e.allowedOn((ram * GIB).toLong()))
            }
            val lighter = c.lighter ?: continue
            val recommended = c.recommended.engine
            assertTrue(where, recommended.sizeBytes >= SetupEngineChoices.LIGHTER_FROM_BYTES)
            assertTrue(where, lighter.sizeBytes <= recommended.sizeBytes * SetupEngineChoices.LIGHTER_SIZE_SHARE)
            // Worked out here, not with SpeedBudget.forPhone: an engine too big for the phone runs lean, if it can.
            val mem = (ram * GIB).toLong()
            fun peak(id: String): Int {
                val speed = SpeedBudget.REFERENCE.getValue(id)
                val lean = speed.lean
                return if (lean != null && !EngineRecommender.fitsMemory(speed.peakRssMb, mem)) lean.peakRssMb else speed.peakRssMb
            }
            assertTrue(where, peak(lighter.id) < peak(recommended.id))
            assertTrue(where, EngineQuality.countsFor(lighter, spoken))
        }
    }

    @Test
    fun `the lighter option must count for the language, not only for English`() {
        val turbo = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.WHISPER_TURBO))
        val ultra = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))
        // The premise: Ultra is half turbo's download and lighter at its peak, but measured weak in Danish.
        assertTrue(ultra.sizeBytes <= turbo.sizeBytes * SetupEngineChoices.LIGHTER_SIZE_SHARE)
        assertFalse(EngineQuality.countsFor(ultra, "da"))
        assertTrue(EngineQuality.countsFor(ultra, "de"))
        fun ranked(language: String) = listOf(turbo, ultra).map { EngineRecommender.Recommendation(it, EngineRecommender.Reason.BEST_FIT, language, true) }
        assertNull(SetupEngineChoices.lighter(ranked("da"), "da", SpeedBudget.REFERENCE))
        assertEquals(ultra, SetupEngineChoices.lighter(ranked("de"), "de", SpeedBudget.REFERENCE))
    }

    @Test
    fun `the first of the ranking is the recommendation, the rest in the recommender's order`() {
        val ram = 8L * GIB
        val budget = SpeedBudget.budget(1.0)
        val first = EngineRecommender.recommend("de", ram, budget)
        val ranked = SetupEngineChoices.ranked(first, "de", ram, budget)
        assertEquals(first, ranked.first())
        // The second is what the recommender picks once the first is gone.
        val second = EngineRecommender.recommend("de", ram, budget) { id -> SttEngineCatalog.byId(id)?.takeIf { it.id != first.engine.id } }
        assertEquals(second.engine, ranked[1].engine)
    }

    // --- Several languages (#244, Max's card R) ----------------------------------

    private fun forLanguages(tags: List<String>, ramGib: Double, factor: Double = 1.0, catalog: (String) -> SttEngineDescriptor? = SttEngineCatalog::byId): SetupChoices {
        val ram = (ramGib * GIB).toLong()
        val budget = SpeedBudget.budget(factor)
        val recommendation = SetupEngineChoices.forLanguages(tags, ram, budget, catalog = catalog)
        return SetupEngineChoices.choices(recommendation, tags.first(), ram, budget, catalog = catalog, languages = tags.map(EngineLanguages::normalize))
    }

    @Test
    fun `a Greek and English phone gets the Nano, which does both well`() {
        for (ram in listOf(4.0, 8.0)) {
            val c = forLanguages(listOf("el-GR", "en-US"), ram)
            assertEquals("$ram", SttEngineCatalog.COHERE_2_NANO, c.recommended.engine.id)
            assertTrue("$ram", c.servesAll)
            assertEquals(listOf("el", "en"), c.languages)
            c.lighter?.let { assertTrue("$ram ${it.id}", SetupEngineChoices.servesAll(it, listOf("el", "en"))) }
        }
    }

    @Test
    fun `serving several languages means counting for each and detecting among them`() {
        val ultra = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.PARAKEET_ULTRA))
        val canary = checkNotNull(SttEngineCatalog.byId(SttEngineCatalog.CANARY_1B_V2))
        assertTrue(SetupEngineChoices.servesAll(ultra, listOf("de", "en")))
        assertFalse(SetupEngineChoices.servesAll(ultra, listOf("de", "ja")))
        // Canary takes one language at a time: fine for one, not for two.
        assertTrue(canary.languageOptions?.let { LanguageOptions.AUTO !in it.codes } ?: false)
        assertFalse(SetupEngineChoices.servesAll(canary, listOf("de", "en")))
    }

    @Test
    fun `when no engine serves them all, the main language's pick stays, and says so`() {
        val onlyParakeet = setOf(SttEngineCatalog.PARAKEET_ULTRA, SttEngineCatalog.PARAKEET_110M)
        val c = forLanguages(listOf("de-DE", "ja-JP"), 8.0) { id -> SttEngineCatalog.byId(id)?.takeIf { it.id in onlyParakeet } }
        assertEquals(SttEngineCatalog.PARAKEET_ULTRA, c.recommended.engine.id)
        assertFalse(c.servesAll)
    }

    @Test
    fun `over language pairs and phones the pick serves them all or is the main language's, and is offered once`() {
        // (or, where only turbo writes the main language, the other one's)
        val languages = EngineLanguages.userChoices()
        for (main in languages) for (other in listOf("en", "de", "ja", "zh", "yue", "el")) {
            if (other == main) continue
            for (ram in RAM_GIB) {
                val where = "$main+$other ${ram}G"
                val c = forLanguages(listOf(main, other), ram)
                val alone = EngineRecommender.recommend(main, (ram * GIB).toLong(), SpeedBudget.budget(1.0))
                // #264 (Max 2026-12-20 23:42): a main language only turbo writes gets the other language's pick.
                val otherPick = EngineRecommender.recommend(other, (ram * GIB).toLong(), SpeedBudget.budget(1.0))
                val forOther = EngineRecommender.turboOnly(main, (ram * GIB).toLong()) && otherPick.languageCovered
                assertTrue(where, c.servesAll || c.recommended.engine == (if (forOther) otherPick else alone).engine)
                assertTrue(where, c.recommended.engine.allowedOn((ram * GIB).toLong()))
                val ids = c.all.map { it.id }
                assertEquals(where, ids.distinct(), ids)
            }
        }
    }

    private companion object {
        const val GIB = 1024L * 1024L * 1024L
        val RAM_GIB = listOf(2.0, 3.0, 4.0, 6.0, 8.0, 12.0)
        val FACTORS = listOf(0.3, 0.6, 1.0, 2.0)
    }
}
