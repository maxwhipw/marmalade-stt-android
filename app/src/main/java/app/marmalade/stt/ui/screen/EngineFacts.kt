package app.marmalade.stt.ui.screen

import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.EngineRecommender
import app.marmalade.stt.install.SpeedTier
import app.marmalade.stt.install.SttEngineDescriptor

// The short facts the Engines screens print about an engine besides its
// specs (Max's picks from the design lab, 2026-09-28): the A1 card's pills
// and size-line tags, the A3 row's second line and the B1 dialog's pills.
// Plain functions so they are unit-tested; the composables only resolve the
// strings.

/**
 * Whether an engine over this phone's speed budget gets "May be slow on this
 * phone" ([EngineFact.MayBeSlow]) beside its one-bar speed meter: off, the
 * lab's Q3 default (#227, head 2026-12-20: one bar says it).
 */
const val MAY_BE_SLOW_SHOWN = false

/** Between facts on one line: "682 MB download · Streaming · Developer". */
const val FACT_SEPARATOR = " · "

/** One fact about an engine. [engineFacts] lists them in display order. */
sealed interface EngineFact {
    /** The engine recommended for this phone ([SpeechPrefs.recommendedEngineId]). */
    data object Recommended : EngineFact

    /**
     * Whisper turbo where no engine may be recommended for one of the user's
     * languages (#264, [slowOnlyFact]): "The only engine for Hebrew" for the
     * languages in [only], which no other listed engine writes (Max, 2026-12-20
     * 9:01 PM: without "slow on most phones", the speed bar says it). Never
     * empty: where another engine is offered too (Qwen3-ASR in Indonesian) turbo
     * gets no pill.
     */
    data class SlowOnly(val only: List<String>) : EngineFact

    /**
     * Too big for this phone's memory, even lean ([EngineRecommender.fitsMemory]
     * on [SpeechPrefs.engineCosts]): "May not fit this phone's memory" (#264,
     * Max 2026-12-20 9:02 PM: say it plainly, not just a low speed bar).
     */
    data object MayNotFit : EngineFact

    /** The engine that runs. */
    data object InUse : EngineFact

    /** Decodes audio as it arrives, in [stepMs] chunks when the export fixes one ([streamingStepMs]). */
    data class Streaming(val stepMs: Int?) : EngineFact

    /** Over this phone's speed budget ([SpeedTier.SLOW]), when [MAY_BE_SLOW_SHOWN]. */
    data object MayBeSlow : EngineFact

    /** Only listed with Settings → Developer engines on (or as the recommended engine); [EngineBadge.DEVELOPER]. */
    data object Developer : EngineFact
}

/**
 * The facts about [engine], in the A3 row's order: recommended, slow only
 * ([slowOnly], #264), in use, streaming, may be slow, developer. [recommendedId] is
 * [SpeechPrefs.recommendedEngineId]; [showDeveloper] is
 * [SpeechPrefs.developerEngines] ([engineBadges]); [tier] the engine's speed on this phone.
 * The A1 card shows [EngineFact.Recommended] and [EngineFact.MayBeSlow] as
 * pills, [EngineFact.Streaming] and [EngineFact.Developer] after its size,
 * and being in use as its action row.
 */
fun engineFacts(
    engine: SttEngineDescriptor,
    recommendedId: String?,
    showDeveloper: Boolean,
    inUse: Boolean,
    tier: SpeedTier?,
    slowOnly: EngineFact.SlowOnly? = null,
    fits: Boolean = true,
): List<EngineFact> {
    val badges = engineBadges(engine, recommendedId, showDeveloper)
    return buildList {
        if (EngineBadge.RECOMMENDED in badges) add(EngineFact.Recommended)
        if (slowOnly != null && slowOnly.only.isNotEmpty()) add(slowOnly)
        if (!fits) add(EngineFact.MayNotFit)
        if (inUse) add(EngineFact.InUse)
        if (EngineBadge.STREAMING in badges) add(EngineFact.Streaming(streamingStepMs(engine)))
        if (MAY_BE_SLOW_SHOWN && tier == SpeedTier.SLOW) add(EngineFact.MayBeSlow)
        if (EngineBadge.DEVELOPER in badges) add(EngineFact.Developer)
    }
}

/**
 * [engineFacts] for [engine] under [prefs] on the Engines tab and in the
 * details dialog: the recommended engine as [shownRecommendation] says, and
 * [slowOnlyFact] for [systemLocale]'s user.
 */
fun engineFactsFor(
    engine: SttEngineDescriptor,
    prefs: SpeechPrefs?,
    inUse: Boolean,
    tier: SpeedTier?,
    systemLocale: String,
): List<EngineFact> = engineFacts(
    engine,
    recommendedId = shownRecommendation(prefs, systemLocale),
    showDeveloper = prefs?.developerEngines == true,
    inUse = inUse,
    tier = tier,
    slowOnly = slowOnlyFact(engine, prefs, systemLocale),
    fits = prefs?.deviceTotalMemBytes?.let { EngineRecommender.fitsMemory(engine, it, prefs.engineCosts) } ?: true,
)

/** A streaming engine's chunk ("1120 ms steps", Nemotron 3.5): how often text arrives. Null for the rest. */
fun streamingStepMs(engine: SttEngineDescriptor): Int? = engine.chunkMs
