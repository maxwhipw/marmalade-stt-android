package app.marmalade.stt.install

import app.marmalade.stt.install.EngineRecommender.Recommendation

/**
 * The engines the setup guide offers for one language (#244, GitHub #31 and
 * #42; Max's ruling 20, 2026-12-19): the recommended one first, at most one
 * lighter one beside it, the rest folded under "Other engines".
 *
 * @property recommended [EngineRecommender.recommend]'s pick, the default.
 * @property lighter the lighter option ([SetupEngineChoices.lighter]), or null.
 * @property others the rest, most suitable first ([SetupEngineChoices.ranked]).
 * @property languages the languages the engines are for, codes, the main one
 *   first: the user's languages on Auto (#244, Max's card R), else the one
 *   language.
 * @property servesAll whether [recommended] serves all of [languages]
 *   ([SetupEngineChoices.servesAll]); with none that does on this phone it
 *   is the main language's pick.
 * @property slowOnly Whisper turbo where one of [languages] has no
 *   recommendation of its own ([EngineRecommender.slowOnly], #264): its own
 *   card, "The only engine for Hebrew", never
 *   "Recommended". It leads, and is picked first, when that is the main
 *   language ([slowOnlyLeads]); then the English engines recommended for a
 *   language nothing covers are among [others].
 * @property slowOnlyFor the languages of [languages] [slowOnly] is the only
 *   engine for (empty where another is offered there, not recommended).
 * @property noneFitFor the user's languages whose only engine, turbo, is too
 *   big for this phone ([EngineRecommender.noneFits]): "No engine for Hebrew
 *   fits this phone" (#264, Max 2026-12-20).
 */
data class SetupChoices(
    val recommended: Recommendation,
    val lighter: SttEngineDescriptor?,
    val others: List<SttEngineDescriptor>,
    val languages: List<String> = listOf(recommended.language),
    val servesAll: Boolean = true,
    val slowOnly: SttEngineDescriptor? = null,
    val slowOnlyFor: List<String> = emptyList(),
    val noneFitFor: List<String> = emptyList(),
) {
    /** [slowOnly] leads: the main language has no recommendation of its own (#264). */
    val slowOnlyLeads: Boolean get() = slowOnly != null && !recommended.languageCovered

    /** The engine picked before the user picks one: [slowOnly] where it leads, else the recommended one. */
    val firstPick: SttEngineDescriptor get() = slowOnly?.takeIf { slowOnlyLeads } ?: recommended.engine

    /** Every engine offered, in the order shown. */
    val all: List<SttEngineDescriptor>
        get() = if (slowOnlyLeads) listOfNotNull(slowOnly) + others else listOfNotNull(recommended.engine, lighter, slowOnly) + others

    /** The language the engines are rated in: the one asked for ([Recommendation.language]). */
    val language: String get() = recommended.language
}

/**
 * Builds [SetupChoices] on top of [EngineRecommender] without changing its
 * rules: the order is the recommender's own, asked again with each pick
 * taken out ([ranked]).
 */
object SetupEngineChoices {

    /**
     * The lighter option's download is at most this share of the
     * recommended engine's (Max, 2026-10-23: two engines "because Parakeet
     * is so large"; GitHub #31 wanted something small just to try the app).
     */
    const val LIGHTER_SIZE_SHARE = 0.5

    /** A recommended download smaller than this needs no lighter option beside it. */
    const val LIGHTER_FROM_BYTES = 300_000_000L

    /**
     * [engine] serves [languages] (codes) together (#244, Max's card R: "an
     * engine that does both well"): it counts for each
     * ([EngineQuality.countsFor]) and, with two or more, hears them without
     * being told which: it detects the language ([SttEngineDescriptor.detectsFreely])
     * or chooses among them ([SttEngineDescriptor.detectsAmongSet], Canary 1B
     * v2, #316). Canary 180M, which must be told one, serves one at a time.
     */
    fun servesAll(engine: SttEngineDescriptor, languages: List<String>): Boolean =
        languages.all { EngineQuality.countsFor(engine, it) } &&
            (languages.size < 2 || engine.detectsFreely || engine.detectsAmongSet)

    /**
     * The first of [engines] that serves [languages] together ([servesAll])
     * and detects the language by itself, else the first that chooses among
     * them; null for none. In that order, because Canary 1B v2 (#316) often
     * takes the wrong one in short phrases, and next to Parakeet Ultra it was
     * no clear gain at twice the decode time. Where nothing else serves them
     * all (Dutch with Danish, Latvian or Slovenian) it is the one.
     */
    fun firstServingAll(engines: List<SttEngineDescriptor>, languages: List<String>): SttEngineDescriptor? =
        engines.filter { servesAll(it, languages) }.let { all -> all.firstOrNull { it.detectsFreely } ?: all.firstOrNull() }

    /**
     * The engine for the user's languages [tags] (the phone's tags, the main
     * one first): with one, [EngineRecommender.recommend]'s pick; with more,
     * the first of the main language's [ranked] engines that serves them all
     * ([firstServingAll]), else the main language's pick. The recommender's rules
     * aren't changed: this only walks its order (#247 may replace it).
     *
     * Where only Whisper turbo writes the main language
     * ([EngineRecommender.turboOnly]: Hebrew), the engine for the user's
     * other languages that have a pick of their own (Hebrew + English: the
     * English pick), and turbo stands beside it as "The only engine for
     * Hebrew" (#264, Max 2026-12-20 23:42). With none, the main language's
     * fallback, the English engines.
     */
    fun forLanguages(
        tags: List<String>,
        totalMemBytes: Long,
        budget: Double,
        reference: Map<String, EngineSpeed> = SpeedBudget.REFERENCE,
        tooSlow: Set<String> = emptySet(),
        catalog: (String) -> SttEngineDescriptor? = SttEngineCatalog::byId,
    ): Recommendation {
        val first = EngineRecommender.recommend(tags.first(), totalMemBytes, budget, reference, tooSlow, catalog)
        if (tags.size < 2) return first
        if (!first.languageCovered) {
            if (!EngineRecommender.turboOnly(tags.first(), totalMemBytes, catalog)) return first
            val rest = tags.drop(1).filter {
                EngineRecommender.recommend(it, totalMemBytes, budget, reference, tooSlow, catalog).languageCovered
            }
            return if (rest.isEmpty()) first else forLanguages(rest, totalMemBytes, budget, reference, tooSlow, catalog)
        }
        val codes = tags.map(EngineLanguages::normalize)
        val ranked = ranked(first, tags.first(), totalMemBytes, budget, reference, tooSlow, catalog)
        val pick = firstServingAll(ranked.map { it.engine }, codes)
        return ranked.firstOrNull { it.engine == pick } ?: first
    }

    /**
     * [recommended] first, then the engines [EngineRecommender.recommend]
     * picks for the same language and phone when each earlier pick is taken
     * out of [catalog], until none is left for the language: the
     * recommender's own order of suitability. Engines it never recommends
     * ([EngineRecommender.NOT_RECOMMENDED], developer and retired engines,
     * those the phone's RAM rules out) aren't listed, nor after the first
     * those that don't fit its memory ([EngineRecommender.Reason.LOW_MEMORY]);
     * the Engines tab has them. For a
     * language no engine covers ([Recommendation.languageCovered] false),
     * the English engines.
     */
    fun ranked(
        recommended: Recommendation,
        languageTag: String,
        totalMemBytes: Long,
        budget: Double,
        reference: Map<String, EngineSpeed> = SpeedBudget.REFERENCE,
        tooSlow: Set<String> = emptySet(),
        catalog: (String) -> SttEngineDescriptor? = SttEngineCatalog::byId,
    ): List<Recommendation> {
        val picks = mutableListOf(recommended)
        while (true) {
            val taken = picks.map { it.engine.id }.toSet()
            // recommend() needs a candidate left for the language: with none, it throws on its empty fallback list.
            val next = try {
                EngineRecommender.recommend(languageTag, totalMemBytes, budget, reference, tooSlow) { id ->
                    if (id in taken) null else catalog(id)
                }
            } catch (e: NoSuchElementException) {
                break
            }
            // Out of engines for the language: recommend() fell back to English.
            if (next.languageCovered != recommended.languageCovered) break
            // Out of engines that fit the phone's memory: recommend() picks those first, so the rest don't either.
            if (next.reason == EngineRecommender.Reason.LOW_MEMORY) break
            picks += next
        }
        return picks
    }

    /**
     * The lighter option among [ranked] (its first is the recommended
     * engine): the first after it whose download is at most
     * [LIGHTER_SIZE_SHARE] of the recommended one's, that needs less memory
     * at its peak on this phone ([phone]: [SpeedBudget.forPhone]), and that
     * counts for [language] ([EngineQuality.countsFor]: at least two bars
     * where it was measured there).
     * None when the recommended download is under [LIGHTER_FROM_BYTES].
     */
    fun lighter(ranked: List<Recommendation>, language: String, phone: Map<String, EngineSpeed>): SttEngineDescriptor? =
        lighter(ranked, listOf(language), phone)

    /** [lighter] for several [languages]: the lighter one must serve them all too ([servesAll]). */
    fun lighter(ranked: List<Recommendation>, languages: List<String>, phone: Map<String, EngineSpeed>): SttEngineDescriptor? {
        val recommended = ranked.firstOrNull()?.engine ?: return null
        if (recommended.sizeBytes < LIGHTER_FROM_BYTES) return null
        fun peak(e: SttEngineDescriptor) = phone[e.id]?.peakRssMb ?: Int.MAX_VALUE
        return ranked.drop(1).map { it.engine }.firstOrNull { e ->
            e.sizeBytes <= recommended.sizeBytes * LIGHTER_SIZE_SHARE &&
                peak(e) < peak(recommended) &&
                servesAll(e, languages)
        }
    }

    /**
     * [SetupChoices] for [recommended] ([EngineRecommender.recommend]'s answer
     * for these same arguments, or with two or more [languages], codes, main
     * first and [languageTag] its tag, [forLanguages]'). The others are the
     * main language's ranking; the lighter one serves them all.
     */
    fun choices(
        recommended: Recommendation,
        languageTag: String,
        totalMemBytes: Long,
        budget: Double,
        reference: Map<String, EngineSpeed> = SpeedBudget.REFERENCE,
        tooSlow: Set<String> = emptySet(),
        catalog: (String) -> SttEngineDescriptor? = SttEngineCatalog::byId,
        languages: List<String> = emptyList(),
    ): SetupChoices {
        val several = languages.size >= 2 && recommended.languageCovered
        // #264: on Auto with a turbo-only main language, the engines are for the language recommended for (English).
        val rankTag = if (several && EngineRecommender.turboOnly(languageTag, totalMemBytes, catalog)) recommended.language else languageTag
        val first = if (several) EngineRecommender.recommend(rankTag, totalMemBytes, budget, reference, tooSlow, catalog) else recommended
        val ranked = ranked(first, rankTag, totalMemBytes, budget, reference, tooSlow, catalog)
        // With several languages the recommended engine may sit further down the main language's ranking.
        val order = listOf(recommended) + ranked.filter { it.engine.id != recommended.engine.id }
        val rated = if (recommended.languageCovered) recommended.language else "en"
        val served = if (several) languages else listOf(rated)
        val lighter = lighter(order, served, SpeedBudget.forPhone(totalMemBytes, reference))
        val shown = if (several) languages else listOf(recommended.language)
        // #264: Whisper turbo where a language has no recommendation of its own, among all the user's languages (the
        // main one too when nothing covers it); the main one asks by its tag.
        val ticked = if (languages.size >= 2) languages else listOf(recommended.language)
        fun tag(i: Int, code: String) = if (i == 0) languageTag else code
        val slow = ticked.mapIndexedNotNull { i, code ->
            EngineRecommender.slowOnly(tag(i, code), totalMemBytes, catalog, reference)?.let { code to it }
        }
        val noneFit = ticked.filterIndexed { i, code -> EngineRecommender.noneFits(tag(i, code), totalMemBytes, catalog, reference) }
        val slowOnly = slow.firstOrNull()?.second
        val others = order.drop(1).map { it.engine } - setOfNotNull(lighter)
        val leads = slowOnly != null && !recommended.languageCovered
        return SetupChoices(
            recommended,
            lighter = lighter.takeUnless { leads },
            // Where turbo leads, the English engines it stands in front of are the other engines.
            others = (if (leads) listOf(recommended.engine) + listOfNotNull(lighter) + others else others) - setOfNotNull(slowOnly),
            languages = shown,
            servesAll = !several || servesAll(recommended.engine, languages),
            slowOnly = slowOnly,
            slowOnlyFor = slow.map { it.first }.filter { code ->
                SttEngineCatalog.engines.none { e ->
                    catalog(e.id) != null && !e.developer && !e.retired && e.id != slowOnly?.id && EngineLanguages.supports(e, code)
                }
            },
            noneFitFor = noneFit,
        )
    }
}
