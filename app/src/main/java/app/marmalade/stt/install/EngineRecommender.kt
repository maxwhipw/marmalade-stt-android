package app.marmalade.stt.install

/**
 * The engine the setup guide recommends (#27): by the phone's language,
 * then what the phone can carry, then accuracy against cost (#50). Nothing
 * is bundled (D5); the user downloads the one recommended, or picks another.
 *
 * 1. The candidates are [preference] filtered to user engines that are
 *    offered for the language ([EngineLanguages]) and on this phone's RAM
 *    ([SttEngineDescriptor.allowedOn]), never Whisper turbo (#264) nor the
 *    2B ([NOT_RECOMMENDED]), Qwen3-ASR only for
 *    [QWEN3_RECOMMENDED], Canary 1B v2 only for [CANARY_1B_V2_RECOMMENDED],
 *    Canary 180M never for English, X-ASR never for Chinese written in
 *    Traditional characters ([EngineLanguages.isTraditionalChinese]). A language no engine covers falls
 *    back to the English candidates.
 * 2. In [COHERE_NANO_RECOMMENDED], Cohere Transcribe 2.0 Nano whenever it fits
 *    the phone (#202, Max's decision; the margin doesn't apply), and in
 *    [XASR_RECOMMENDED] (Chinese) X-ASR the same way (#234), before the Nano. Otherwise
 *    the rules below pick among the other candidates, as they did before it.
 *    Of those that fit the phone, counted as the phone runs them
 *    ([SpeedBudget.forPhone]: without ONNX Runtime's arena, slower and
 *    leaner, where only that fits; a lean mode not [LeanMode.recommended]
 *    doesn't count here, #240), the first in [preference] whose
 *    measured error is about as good as the best fitting one's
 *    ([EngineQuality.nearBest]). Fitting is peak memory within
 *    [RAM_FRACTION] of the phone's RAM and cost within the speed budget
 *    ([SpeedBudget.overBudget]; an engine that fell behind real time on
 *    this phone never is, #30). [preference] runs from cheap to costly
 *    (bar Parakeet Ultra, the main engine, ahead of Parakeet 110M), so a
 *    costly engine wins only where it is clearly more accurate. An engine
 *    not measured in the language comes after the measured near-best ones
 *    ([nearBest]); in a language nothing was measured in, the first that
 *    fits.
 * 3. If none fits, the cheapest of those that fit in memory and are about
 *    as good as the best of them (it will be slow), else a leader that fits
 *    in memory (#264: the Nano in Korean), or failing that the one
 *    needing the least memory, leaders included; never Canary 1B v2 (#112: only on a phone it
 *    fits). An engine that fell behind on this phone is
 *    ranked by its estimated cost like any other (#47): an unproven engine
 *    beats it only when its estimate is no higher. An unproven engine that
 *    costs more would most likely fall behind too.
 *
 * What #50's rule picks with every engine fitting, from the measured
 * errors ([EngineQuality.SCORES]): Parakeet Ultra for English, Spanish,
 * German and French (Whisper turbo is within the margin or worse at about
 * 10x the cost); Parakeet TDT_CTC 0.6B ja for Japanese (#60: the most
 * accurate, turbo within the margin at about 10x the cost); Nemotron 3.5 for
 * Hindi (turbo is twice its error), Arabic (a tie) and Vietnamese (a tie until
 * #261, now turbo by 4.7 points, but turbo is recommended nowhere); Whisper
 * turbo for Norwegian (nothing else is close; Turkish until #259: below); Qwen3-ASR for
 * Chinese and Korean (Chinese: the most accurate; Korean: 6.4 against
 * turbo's 4.7, inside the margin, at about 0.6x the cost), and, since
 * #261, Thai, more accurate than turbo ([QWEN3_RECOMMENDED], #88); Canary 1B v2 for Slovenian, Latvian,
 * Greek, Danish, Romanian, Lithuanian, Swedish, Finnish, Dutch and Estonian (#261) on a phone
 * it fits (4 GB of RAM at a Pixel 6a's speed, 6 GB if somewhat slower, since
 * #117's files), Ultra on smaller phones ([CANARY_1B_V2_RECOMMENDED], #112,
 * #119; in Greek and Dutch the Nano takes every phone it fits since #240); Omnilingual ASR for Gujarati,
 * Kannada, Tamil and Telugu (turbo's character errors are two to four times
 * its own) and for the nine languages only it covers (#184,
 * [EngineLanguages.OMNILINGUAL]). Since #202 Cohere Transcribe 2.0 Nano
 * replaces all of those in its 14 languages on a phone it fits (since #240's
 * smaller files memory for 1.38 GB with the arena: 4 GB phones yes, 3 GB
 * phones no; its lean mode isn't counted), Greek and Dutch included where
 * Canary 1B v2 led, and the picks above stand on phones it doesn't. Since #208, by the same margin: GigaAM v4 for Russian
 * (3.8 against Ultra's 5.8, at half its cost; first in [preference] since #261) and GigaAM Multilingual for
 * Kazakh, Kyrgyz, Uzbek, Belarusian, Tajik, Azerbaijani, Armenian and
 * Georgian (a fifth to a twentieth of turbo's or Omnilingual's errors), on
 * every phone it fits. Since #234 X-ASR for Chinese in Simplified characters, in
 * the Nano's place (Max's decision; Qwen3 is the more accurate on AISHELL-1 and
 * with numbers, X-ASR streams its text and lands the Final in 1.5 s where Qwen3
 * takes 4 to 28). It writes no Traditional characters, so phones set to them
 * keep the Nano (lean on small phones since #264) and, where it can't keep up, Qwen3-ASR. Since #259 kulak
 * for Turkish on every phone (Max, 2026-12-20): turbo, 2.9 points better on
 * FLEURS, wasn't a Turkish candidate (and since #264 is nowhere), so kulak is the
 * only one; at a fiftieth of turbo's cost and a quarter of its memory it fits
 * every phone of 1.5 GB and more at every speed.
 *
 * Since #264 (Max, 2026-12-20: turbo isn't designed for phone processors)
 * Whisper turbo is recommended nowhere ([NOT_RECOMMENDED]), the picks above
 * that named it included: Norwegian, Hebrew and the other languages only it
 * writes, and the six where Qwen3-ASR is offered but not recommended, get
 * an English engine as for a language nothing covers, and setup and the
 * Engines tab show turbo for them as "The only engine for Hebrew"
 * ([slowOnly]). Hebrew with a language that has its own pick (Hebrew +
 * English on Auto) gets that language's pick, turbo beside it
 * ([SetupEngineChoices.forLanguages]). Estonian joins Canary 1B v2's
 * languages ([CANARY_1B_V2_RECOMMENDED], #261's rerun). Korean and Traditional Chinese phones too small
 * for the Nano with its arena get it lean ([NANO_LEAN_RECOMMENDED]), or below
 * that as the one needing the least memory; Marathi and Swahili get
 * Omnilingual ASR ([EngineLanguages.OMNILINGUAL]).
 */
object EngineRecommender {

    /**
     * Candidates in order, cheapest first apart from GigaAM v4, Canary 1B v2 and
     * Parakeet Ultra, the main engine (#45). GigaAM v4 (#208, Russian only) comes
     * first (#261): in Russian it is clearly the most accurate (3.8 against
     * Ultra's 5.8, paired +2.0, 95 % +0.9 … +3.0) at half Ultra's cost, and Ultra,
     * inside its margin there, would otherwise take Russian wherever it fits
     * (Max's standing pick, GitHub #24). Canary 1B v2 (#112) is a
     * candidate only in [CANARY_1B_V2_RECOMMENDED], where it leads: it is
     * the most accurate there, and on a phone it fits it wins even where
     * Ultra is inside the margin (Dutch). kulak (#259, Turkish only), the
     * cheapest of all, comes right after it; the only Turkish candidate (turbo is none anywhere, [NOT_RECOMMENDED]).
     * Then Parakeet TDT_CTC 110M (#25): English only, close to Ultra's English accuracy in a
     * quarter of its memory. Then Canary 180M Flash (#45 fix round, head's
     * decision): Spanish, German or French on a phone too small for Ultra
     * (0.93 GB at its peak against Ultra's 1.18 GB without the arena, #47).
     * Never for English, where 110M is lighter and faster, and about as
     * accurate (6.6 against Canary's 5.8 mean WER) ([CANARY]).
     * X-ASR (#234, Chinese only) after Canary 180M, by its cost, which also
     * puts it before the Nano: in Chinese both lead ([XASR_RECOMMENDED],
     * [COHERE_NANO_RECOMMENDED]) and the first offered wins.
     * Then Parakeet TDT_CTC 0.6B ja for Japanese (#60; about Ultra's cost;
     * after Canary since #117 made Canary cheaper, though the two never
     * compete for a language). Then Nemotron 3.5 for Hindi, Arabic and Vietnamese (#37), Omnilingual
     * ASR (#184) for the languages of [EngineLanguages.OMNILINGUAL], Qwen3-ASR
     * for Chinese, Korean (#50) and Thai (#261, [QWEN3_RECOMMENDED]), and turbo last, the
     * costliest. Omnilingual competes only with turbo (in Gujarati, Kannada,
     * Tamil and Telugu), and wins there on both counts: far fewer errors
     * ([EngineQuality.SCORES]) at under a third of turbo's cost and about two thirds of its memory ([SpeedBudget.REFERENCE]).
     * Developer and retired engines and ids not in the catalog are skipped.
     * Cohere Transcribe 2.0 Nano (#202) sits by its cost after Parakeet ja; it
     * is picked only as the leader in [COHERE_NANO_RECOMMENDED], whatever the
     * order, and the rules pick among the others without it. GigaAM
     * Multilingual (#208) after it, by its cost; it competes with turbo and
     * Omnilingual in its eight languages, and wins on both counts, and in
     * Russian with GigaAM v4, which comes first and is more accurate. Cohere
     * Transcribe 2.0 (the 2B, behind [SttEngineCatalog.OFFER_COHERE_2]) comes
     * last and is never a candidate ([NOT_RECOMMENDED]).
     * Every user engine must be here (EngineRecommenderTest, #143): one left
     * out is never recommended, not even where it is the only engine for the
     * language.
     */
    val preference: List<String> = listOf(
        SttEngineCatalog.GIGAAM_V4,
        SttEngineCatalog.CANARY_1B_V2,
        SttEngineCatalog.PARAKEET_ULTRA,
        SttEngineCatalog.KULAK_TR,
        SttEngineCatalog.PARAKEET_110M,
        CANARY,
        SttEngineCatalog.XASR_ZH_EN,
        SttEngineCatalog.PARAKEET_JA,
        SttEngineCatalog.COHERE_2_NANO,
        SttEngineCatalog.GIGAAM_MULTILINGUAL,
        SttEngineCatalog.NEMOTRON_35_1120MS,
        SttEngineCatalog.OMNILINGUAL,
        SttEngineCatalog.QWEN3,
        SttEngineCatalog.WHISPER_TURBO,
        SttEngineCatalog.COHERE_2,
    )

    /**
     * The rules' version, stored with each recommendation
     * ([app.marmalade.stt.data.SpeechPrefs.recommendationRules]). A phone
     * whose stored recommendation was made under other rules gets a new
     * one at startup (`cleanUpRemovedEngines`), pinning an installed engine
     * that is running. Change it whenever the rules or the tables they read
     * change what a phone is recommended: RecommenderSnapshotTest holds the
     * picks over languages, RAM and speeds under this version and fails until
     * it changes with them (#143). 1: #50's accuracy margin (and
     * #37's Nemotron 3.5 for Hindi, Arabic and Vietnamese only, which had
     * no version). 2: Parakeet TDT_CTC 0.6B ja for Japanese (#60). "+qwen3":
     * Qwen3-ASR for Chinese and Korean (#50; it was a switch until #88,
     * which offers Qwen3 for more languages but recommends it nowhere new,
     * so the version stays). 3: Canary 1B v2 for its 13 languages (#112).
     * 4: Parakeet Ultra's 4-bit encoder (#119): its new SCORES and memory,
     * and Canary 1B v2 for 9 languages. 5: #117's faster Canary decoders
     * and Canary 1B v2's 4-bit encoder (#114), whose cheaper, smaller
     * [SpeedBudget.REFERENCE] rows fit Canary 1B v2 on phones it didn't: 8
     * and 6 GB down to 0.43 of a Pixel 8a's speed (a Pixel 6a included), 4
     * GB without the arena down to 0.51. 6: Omnilingual ASR (#184) for the
     * nine languages no engine covered (an English engine until then) and
     * for Gujarati, Kannada, Tamil and Telugu (turbo until then). 7: Whisper
     * turbo's lean mode (#58, 1.66 GB): Chinese and Korean phones under 4.75
     * GiB get turbo instead of Qwen3, which fits none of them (1.88 GB lean):
     * up to 4 GiB as the one needing the least memory, at 4.25-4.5 GiB because
     * turbo fits there lean. Elsewhere only the reason changes (6 GB phones
     * fit turbo lean: "may be slow", no longer "low on memory"). 8: Cohere
     * Transcribe 2.0 Nano (#202) for its 14 languages ([COHERE_NANO_RECOMMENDED])
     * on every phone it fits; a phone that recommended another engine before
     * keeps running that one ([app.marmalade.stt.data.SpeechPrefs.engineToPin])
     * until the user picks the Nano. 9: GigaAM (#208): v4 for Russian (Ultra
     * until then), Multilingual for Kazakh, Kyrgyz, Uzbek, Belarusian, Tajik,
     * Azerbaijani and Armenian (turbo until then) and Georgian (Omnilingual).
     * 10: X-ASR for Chinese in Simplified characters (#234; the Nano until then,
     * Qwen3-ASR or turbo on phones the Nano doesn't fit), on every phone it fits.
     * 11: the Nano's 4/8-bit encoder (#240, `docs/benchmarks/2026-12-nano-quant.md`):
     * its [SpeedBudget.REFERENCE] row went from 1.11 and 1730 MB to 1.02 and 1380 MB,
     * so in its 14 languages phones from 3.37 GiB of RAM (4 GB phones) get it, where
     * they got Parakeet Ultra, Parakeet Japanese, Canary 1B v2 (Greek, Dutch),
     * Nemotron 3.5 (Arabic, Vietnamese) or turbo (Korean); its new lean mode (1130
     * MB) only runs it on smaller phones whose user picks it ([LeanMode.recommended]);
     * and the Nano's FLEURS and LibriSpeech scores are the new files' (#230's run).
     * 12: kulak for Turkish on every phone (#259, Max 2026-12-20; turbo until then),
     * turbo no longer a Turkish candidate (since #264 [NOT_RECOMMENDED]). Turbo's Turkish
     * score went from 8.3 to #245's 7.2, which changes no other pick.
     * 13: Whisper turbo never recommended (#264, Max 2026-12-20, [NOT_RECOMMENDED]): the 38
     * languages only it writes, and Cantonese, Thai, Indonesian, Filipino, Persian, Malay and
     * Macedonian (Qwen3-ASR offered, not recommended), get no recommendation of their own (an
     * English engine, as for a language nothing covers; setup and the Engines tab show turbo as
     * [slowOnly]); Korean and Traditional Chinese phones too small for the Nano with its arena get
     * it lean ([NANO_LEAN_RECOMMENDED]) or as the one needing the least memory, where they got
     * turbo or Qwen3-ASR; Omnilingual ASR for Marathi and Swahili (turbo until then); Canary 1B
     * v2 for Estonian where it fits (#261's rerun, Max 2026-12-20 23:43; Ultra until then);
     * Hebrew + English on Auto, the English pick ([SetupEngineChoices.forLanguages]).
     * 14: Qwen3-ASR for Thai ([QWEN3_RECOMMENDED], #261; an English engine until then), and #261's rerun of
     * every [EngineQuality.SCORES] row: Qwen3-ASR, now measured far behind turbo in Indonesian, Filipino, Persian,
     * Malay and Macedonian, no longer serves one of those together with Chinese or Korean on Auto
     * ([SetupEngineChoices.servesAll]), so such a phone gets its Chinese or Korean pick (X-ASR or the Nano). The
     * snapshot holds single languages only. Nothing else moves: GigaAM v4 went first in [preference] to keep
     * Russian, and Parakeet 110M keeps its English place ([NEAR_BEST_EXEMPT]).
     * 15: Canary 1B v2, which now chooses among a set, instead of the Nano for Dutch first with Danish, Latvian or
     * Slovenian among the user's languages, the only engine good at both ([SetupEngineChoices.firstServingAll], #316). Single languages
     * and every other pair of Europe's 25 are unchanged.
     */
    const val RULES_VERSION: String = "15"

    /**
     * Largest share of the phone's RAM (`totalMem`, a little under the
     * nominal size) an engine's peak may take. Android, the keyboard and the
     * app in front need the rest. With the app's own peaks at a 28 s
     * utterance (#47, [SpeedBudget.REFERENCE]), as reported RAM: Parakeet
     * Ultra's 4-bit files (#119) need 3.5 GB with ONNX Runtime's arena (1.42
     * GB), so a 4 GB phone, and 2.5 GB without it (1.01 GB, 1.19x slower), so
     * a 3 GB phone (its int8 files needed 4.2 and 2.9 GB); a 3 GB phone also
     * fits Parakeet 110M, Canary and Nemotron, a 2 GB one 110M and Canary
     * without the arena; Omnilingual ASR (#184) 3.9 GB with the arena (1.58 GB)
     * and 2.7 GB without it (1.08 GB); Whisper turbo 5.5 GB with the arena
     * (2.27 GB) and 4.1 GB without it (1.66 GB, 1.24x slower, #58), so a 6 GB
     * phone runs it lean.
     */
    const val RAM_FRACTION = 0.4

    /**
     * User engines never recommended or picked automatically, in any language
     * and on any phone: they are picked by hand. Cohere Transcribe 2's 2B
     * (#202), while [SttEngineCatalog.OFFER_COHERE_2] would offer it, on 8 GB
     * phones only. Whisper turbo (#264, Max 2026-12-20: it isn't designed for
     * phone processors): it stays installable, and where no other engine may
     * be recommended for a language it is shown as what it is ([slowOnly]).
     * A phone running it already keeps it ([app.marmalade.stt.data.SpeechPrefs.engineToPin]).
     * Every recommendation is the one it would be without them.
     */
    val NOT_RECOMMENDED = setOf(SttEngineCatalog.COHERE_2, SttEngineCatalog.WHISPER_TURBO)

    /**
     * The engine shown for a language that no recommendable engine covers
     * (#264): Whisper turbo, offered for it but never recommended
     * ([NOT_RECOMMENDED]). The setup guide and the Engines tab show it as "the
     * only engine for Hebrew", or with no pill where another engine is offered
     * but not recommended (Qwen3-ASR in six languages, [slowOnly]).
     */
    const val SLOW_ONLY = SttEngineCatalog.WHISPER_TURBO

    /**
     * Where Cohere Transcribe 2.0 Nano's lean mode (no ONNX Runtime arena,
     * [LeanMode.recommended] false elsewhere) counts for the recommendation
     * (#264 item 3, Max 2026-12-20): Korean, and Chinese in Traditional
     * characters ([EngineLanguages.isTraditionalChinese]), where the
     * alternative on a small phone was Whisper turbo. So the Nano is the pick
     * on phones of about 2.8–3.4 GB too, and below that the one needing the
     * least memory ([Reason.LOW_MEMORY]: "may not fit this phone's memory").
     */
    val NANO_LEAN_RECOMMENDED = setOf("ko")

    /**
     * The languages Cohere Transcribe 2.0 Nano is recommended for (#202, Max 2026-12-10, option B: "probably
     * tucking away" the others): all 14 of its own. It is the one recommendation there on every phone it fits,
     * over the margin ([EngineQuality.nearBest]) and the engines that led before: #199 measured it clearly
     * better than the engine recommended until then in Greek, Arabic, Vietnamese, Japanese, Korean, Dutch and
     * French, about as good in English, Spanish, German, Italian, Portuguese and Polish, and behind Qwen3-ASR
     * in Chinese, which Max took for one engine across the 14 that detects the language
     * (`docs/benchmarks/2026-12-cohere-transcribe-2.md`). In Chinese X-ASR comes first since #234
     * ([XASR_RECOMMENDED]), so the Nano leads there only where X-ASR isn't a candidate: Traditional characters.
     * The Engines tab shows it alone, the others under "Other engines" (`engineGroups`).
     */
    val COHERE_NANO_RECOMMENDED: Set<String> = SttEngineCatalog.COHERE_LANGUAGES.toSet()

    /**
     * Where X-ASR is the one recommendation on every phone it fits (#234, Max 2026-12-19), over the margin
     * ([EngineQuality.nearBest]) and the engines that led before, as for the Nano: Chinese.
     * `docs/benchmarks/2026-12-chinese-candidates.md` (#206): as accurate as Qwen3-ASR on FLEURS once numbers are
     * set aside (6.9 against 6.6, not significant) and better than the Nano (8.3), behind Qwen3 on AISHELL-1 (3.8
     * against 3.1); on a Pixel 6a it streams its text and lands the Final 1.5 s after speech at any length (Qwen3:
     * 4, 19 and 28 s after 5, 16 and 27 s of speech) in 240 MB of its own (Qwen3 2.7 GB). It writes no full stops
     * and writes numbers as characters. Qwen3 stays offered in all 30 of its languages (Max, the same day).
     * Its vocabulary has Simplified characters only: phones set to Traditional ones
     * ([EngineLanguages.isTraditionalChinese]) are never recommended it and keep the Nano's lead.
     */
    val XASR_RECOMMENDED: Set<String> = setOf("zh")

    /** Engines that lead in their languages whatever the margin and the order (step 2 of the rules). */
    private val LEADERS: Map<String, Set<String>> = mapOf(
        SttEngineCatalog.COHERE_2_NANO to COHERE_NANO_RECOMMENDED,
        SttEngineCatalog.XASR_ZH_EN to XASR_RECOMMENDED,
    )

    /**
     * Engines that, when recommended, are the only one the Engines tab shows as a card besides the one in use
     * (#202, `engineGroups`): Cohere Transcribe 2.0 Nano and X-ASR (#234), each recommended only for its own
     * languages.
     */
    val SOLE_RECOMMENDATIONS: Set<String> = setOf(SttEngineCatalog.COHERE_2_NANO, SttEngineCatalog.XASR_ZH_EN)

    /** Canary 180M Flash: a candidate for its other three languages, never English. */
    private const val CANARY = SttEngineCatalog.CANARY_180M

    /**
     * The languages Canary 1B v2 is recommended for (#112, Max 2026-10-24),
     * by #112's rule: where it is clearly more accurate than Parakeet Ultra on
     * FLEURS, the paired 95 % interval clear of 0. Since #119 both are 4-bit
     * builds (#114's calibrated b32 encoders, `docs/benchmarks/2026-10-4bit.md`),
     * and since #251 the pairing is between the shipped files: Ultra's `v15`
     * against Canary 1B v2's `v14` (#117's files on that encoder;
     * `docs/benchmarks/2026-10-canary-decoder-speed/host-kvq4-vs-ultra-q4b32i.json`).
     * Canary leads clearly in these 9 (Ultra's WER minus Canary's: sl +9.4,
     * lv +6.8, el +5.4, da +4.4, ro +3.6, lt +2.4, sv +2.2, fi +1.8, nl +1.5).
     * Czech, Croatian and Slovak are no longer significant (+1.0, +1.1, +0.7):
     * those three, recommended with the int8 Ultra (#112), get Ultra now.
     * #261's rerun of the same files keeps all nine clear and adds Estonian
     * (+2.10, interval +0.06 … +4.18; at the edge before, −0.06;
     * `docs/benchmarks/2026-12-full-rerun.md`; Max, 2026-12-20 23:43). Against
     * the int8 Ultra the int8 Canary files also led clearly in Polish, Hungarian
     * and Bulgarian, kept off until Max decided; the 4-bit Canary doesn't
     * against the 4-bit Ultra (+0.1, +0.5, −0.5). The margin ([EngineQuality.nearBest]) can't
     * make this call: Dutch's lead is inside 2 points and real. It is offered
     * in all 25.
     */
    val CANARY_1B_V2_RECOMMENDED = setOf("sl", "lv", "el", "da", "ro", "lt", "sv", "fi", "nl", "et")

    /**
     * The languages Qwen3-ASR is recommended for (#50): Chinese, where it is
     * the most accurate engine we measured, and Korean, where it is within
     * [EngineQuality.MARGIN_POINTS] of Whisper turbo at about 0.6x its cost
     * (`docs/benchmarks/2026-10-nemotron-decision.md`), on phones the Nano
     * doesn't fit (and in Chinese, X-ASR, #234). It is offered for
     * all 30 of its languages since #88 (Max, 2026-10-17: pickable, not
     * newly recommended).
     *
     * And Thai since #261: of the seven languages where only Whisper turbo competed, Qwen3 is recommended where
     * it is about as accurate as turbo or better (#264 item 1, Max 2026-12-20; `docs/benchmarks/2026-12-full-rerun.md`).
     * Thai: 10.9 against 15.5 (CER, paired −4.7, 95 % −6.2 … −3.1; #305,
     * `docs/benchmarks/2026-12-qwen3-uncapped.md`). It is clearly worse in Indonesian (16.9 against
     * 7.0 WER), Filipino (45.6, 15.3), Persian (57.6, 30.8), Malay (28.5, 8.6) and Macedonian (71.0, 18.0), which stay
     * [slowOnly] like the 38. Cantonese does too, though Qwen3 is better there (8.5 against 11.3 CER): 38 % of its
     * texts come out in Simplified characters (Max, 2026-12-20 23:43: revisit once they can be converted).
     */
    val QWEN3_RECOMMENDED = setOf("zh", "ko", "th")

    /** Why [Recommendation.engine] was chosen. */
    enum class Reason {
        /** The engine the rules pick for the language on any phone, and it fits this one. */
        BEST_FIT,

        /** A better engine for the language needs more memory or speed than the phone has. */
        LIGHTER_FOR_PHONE,

        /** Nothing for the language fits the phone's speed: the cheapest about-as-good one that fits in memory. */
        MAY_BE_SLOW,

        /** Nothing for the language fits in memory: the one needing the least. */
        LOW_MEMORY,
    }

    /**
     * @property languageCovered false when no engine transcribes the phone's
     *   language and an English engine was picked instead.
     */
    data class Recommendation(
        val engine: SttEngineDescriptor,
        val reason: Reason,
        val language: String,
        val languageCovered: Boolean,
    )

    fun fitsMemory(engine: SttEngineDescriptor, totalMemBytes: Long, reference: Map<String, EngineSpeed>): Boolean {
        val peakMb = reference[engine.id]?.peakRssMb ?: return true
        return fitsMemory(peakMb, totalMemBytes)
    }

    /** A peak of [peakMb] fits a phone with [totalMemBytes]: within [RAM_FRACTION] of it. */
    fun fitsMemory(peakMb: Int, totalMemBytes: Long): Boolean = peakMb * MB <= totalMemBytes * RAM_FRACTION

    /**
     * The recommendation for [language] (a BCP-47 tag, e.g. the system
     * locale's) on a phone with [totalMemBytes] of RAM and speed [budget]
     * ([SpeedBudget.budget]). [catalog] looks engines up by id (tests pass
     * Qwen3-ASR as a user engine).
     */
    fun recommend(
        language: String,
        totalMemBytes: Long,
        budget: Double,
        reference: Map<String, EngineSpeed> = SpeedBudget.REFERENCE,
        tooSlow: Set<String> = emptySet(),
        catalog: (String) -> SttEngineDescriptor? = SttEngineCatalog::byId,
    ): Recommendation {
        // Memory and cost as this phone runs each engine: lean where only that fits (#47).
        // A lean mode the recommender may not count on (LeanMode.recommended, #240) is left out first: such an engine
        // is recommended only where it fits with the arena.
        val lang = EngineLanguages.normalize(language)
        val traditional = EngineLanguages.isTraditionalChinese(language)
        val nanoLean = lang in NANO_LEAN_RECOMMENDED || lang == "zh" && traditional
        val counted = reference.mapValues { (id, s) ->
            val leanCounts = s.lean?.recommended != false || id == SttEngineCatalog.COHERE_2_NANO && nanoLean
            if (leanCounts) s else s.copy(lean = null)
        }
        val phone = SpeedBudget.forPhone(totalMemBytes, counted)
        fun candidatesFor(language: String) = candidates(language, traditional, totalMemBytes, catalog)
        val forLanguage = candidatesFor(lang)
        val covered = forLanguage.isNotEmpty()
        val (spoken, offered) = if (covered) lang to forLanguage else "en" to candidatesFor("en")

        fun cost(e: SttEngineDescriptor) = phone[e.id]?.relativeCost ?: Double.MAX_VALUE
        fun memory(e: SttEngineDescriptor) = phone[e.id]?.peakRssMb ?: Int.MAX_VALUE
        fun fits(e: SttEngineDescriptor) = fitsMemory(e, totalMemBytes, phone) && !SpeedBudget.overBudget(e, budget, phone, tooSlow)

        // #202: in its languages the Nano is the pick wherever it fits, and in Chinese X-ASR, before it in [preference]
        // (#234): the first leader that fits, so a phone where X-ASR fell behind gets the Nano. Everything below picks
        // among the others, as before the Nano: its scores never move the margin, and a language no engine covers
        // never falls back to it. X-ASR stays among the candidates below.
        val leaders = offered.filter { covered && spoken in LEADERS[it.id].orEmpty() }
        val leader = leaders.firstOrNull()
        val candidates = offered.filterNot { it.id == SttEngineCatalog.COHERE_2_NANO }.ifEmpty { offered }
        val inMemory = candidates.filter { fitsMemory(it, totalMemBytes, phone) }
        val fit = leaders.firstOrNull(::fits) ?: nearBest(candidates.filter(::fits), spoken).firstOrNull()
        // Canary 1B v2 only on a phone it fits (#112): at 2-4x Ultra's cost, slow is very slow. Ultra,
        // a candidate wherever it is, stays.
        fun fallback(engines: List<SttEngineDescriptor>) = engines.filterNot { it.id == SttEngineCatalog.CANARY_1B_V2 }
        val (engine, reason) = when {
            fit != null -> fit to if (fit == (leader ?: nearBest(candidates, spoken).first())) Reason.BEST_FIT else Reason.LIGHTER_FOR_PHONE
            // The cheapest near-best; at the same cost, one that hasn't fallen behind here.
            fallback(inMemory).isNotEmpty() ->
                nearBest(fallback(inMemory), spoken).minWith(compareBy(::cost, { it.id in tooSlow })) to Reason.MAY_BE_SLOW
            // #264: where only a leader is left (the Nano in Korean or Traditional Chinese, the heavy
            // engines being out of memory or never recommended), it rather than nothing.
            leaders.any { fitsMemory(it, totalMemBytes, phone) } ->
                leaders.first { fitsMemory(it, totalMemBytes, phone) } to Reason.MAY_BE_SLOW
            else -> fallback(candidates + (leaders - candidates.toSet())).minBy(::memory) to Reason.LOW_MEMORY
        }
        return Recommendation(engine, reason, lang, covered)
    }

    /**
     * The engines that may be recommended for [language] (a normalised code)
     * on a phone with [totalMemBytes], in [preference] order (step 1 of the
     * rules); [traditional]: Chinese written in Traditional characters.
     */
    private fun candidates(
        language: String,
        traditional: Boolean,
        totalMemBytes: Long,
        catalog: (String) -> SttEngineDescriptor?,
    ): List<SttEngineDescriptor> = preference.mapNotNull(catalog).filter {
        !it.developer && !it.retired &&
            EngineLanguages.supports(it, language) && it.allowedOn(totalMemBytes) && it.id !in NOT_RECOMMENDED &&
            !(it.id == CANARY && language == "en") &&
            !(it.id == SttEngineCatalog.XASR_ZH_EN && traditional) &&
            !(it.id == SttEngineCatalog.QWEN3 && language !in QWEN3_RECOMMENDED) &&
            !(it.id == SttEngineCatalog.CANARY_1B_V2 && language !in CANARY_1B_V2_RECOMMENDED)
    }

    /**
     * [SLOW_ONLY] (Whisper turbo) when it is offered for [language] (a BCP-47
     * tag or code), fits this phone's memory (lean where only that fits,
     * [SpeedBudget.forPhone] on [reference]) and no engine may be recommended
     * there (#264): the 38 languages only turbo writes, and the six where
     * Qwen3-ASR is offered too but not recommended ([QWEN3_RECOMMENDED]:
     * Cantonese, Indonesian, Filipino, Persian, Malay, Macedonian). Null elsewhere: the recommendation covers the
     * language, nothing writes it, or turbo is too big for the phone
     * ([noneFits]; Max 2026-12-20 9:02 PM: never offer it as the only engine
     * where it can't run).
     */
    fun slowOnly(
        language: String,
        totalMemBytes: Long,
        catalog: (String) -> SttEngineDescriptor? = SttEngineCatalog::byId,
        reference: Map<String, EngineSpeed> = SpeedBudget.REFERENCE,
    ): SttEngineDescriptor? =
        unrecommended(language, totalMemBytes, catalog)
            ?.takeIf { fitsMemory(it, totalMemBytes, SpeedBudget.forPhone(totalMemBytes, reference)) }

    /**
     * [language] has no recommendation of its own and the engine that writes
     * it, Whisper turbo, doesn't fit this phone's memory even lean (#264, Max
     * 2026-12-20 9:07 PM): setup says "No engine for Hebrew fits this phone"
     * and recommends for the user's other languages, or English.
     */
    fun noneFits(
        language: String,
        totalMemBytes: Long,
        catalog: (String) -> SttEngineDescriptor? = SttEngineCatalog::byId,
        reference: Map<String, EngineSpeed> = SpeedBudget.REFERENCE,
    ): Boolean = unrecommended(language, totalMemBytes, catalog) != null && slowOnly(language, totalMemBytes, catalog, reference) == null

    /**
     * Only Whisper turbo writes [language] here, whether or not it fits this
     * phone's memory: [slowOnly] or [noneFits] (#264).
     */
    fun turboOnly(
        language: String,
        totalMemBytes: Long,
        catalog: (String) -> SttEngineDescriptor? = SttEngineCatalog::byId,
    ): Boolean = unrecommended(language, totalMemBytes, catalog) != null

    /** [SLOW_ONLY] where it is offered for [language] on this phone's RAM gate and no other engine may be recommended. */
    private fun unrecommended(
        language: String,
        totalMemBytes: Long,
        catalog: (String) -> SttEngineDescriptor?,
    ): SttEngineDescriptor? {
        val code = EngineLanguages.normalize(language)
        val engine = catalog(SLOW_ONLY)?.takeIf { EngineLanguages.supports(it, code) && it.allowedOn(totalMemBytes) }
            ?: return null
        return engine.takeIf { candidates(code, EngineLanguages.isTraditionalChinese(language), totalMemBytes, catalog).isEmpty() }
    }

    /**
     * [engines] without those measured in [language] clearly worse than the
     * best measured one ([EngineQuality.nearBest]): the measured near-best
     * first, then the unmeasured ones, each in [engines]' order. So an
     * engine nobody measured in the language is never ruled out by the
     * margin, but a measured near-best one comes before it; it competes on
     * cost only on a phone where nothing fits the speed budget. All of
     * [engines] when none was measured there.
     */
    internal fun nearBest(engines: List<SttEngineDescriptor>, language: String): List<SttEngineDescriptor> {
        val errors = engines.associateWith { EngineQuality.error(it.id, language) }
        val best = errors.values.filterNotNull().minOrNull() ?: return engines
        val (measured, unmeasured) = engines.partition { errors[it] != null }
        val exempt = NEAR_BEST_EXEMPT[language].orEmpty()
        return measured.filter { EngineQuality.nearBest(errors.getValue(it)!!, best) || it.id in exempt } + unmeasured
    }

    /**
     * Engines [nearBest] keeps in a language whatever the margin: Parakeet 110M in English, Ultra's lighter
     * fallback on a phone where Ultra fell behind (#261, the head's call, 2026-12-20). #261's rerun put its English
     * mean (6.55) 0.025 points outside Ultra's margin (4.525 + 2), once the scorer kept the words FLEURS writes in
     * brackets; before, 6.9 against 5.0, inside. Without this, such a phone would keep Ultra, marked slow.
     */
    private val NEAR_BEST_EXEMPT: Map<String, Set<String>> = mapOf("en" to setOf(SttEngineCatalog.PARAKEET_110M))

    private const val MB = 1024L * 1024L
}
