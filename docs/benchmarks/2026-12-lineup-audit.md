# Engine lineup audit: keep, drop or replace, and what to upload (#230, 2026-12-19)

**Question.** main's catalog lists 14 user engines and one developer engine, and nine engines-repo releases it
downloads from are unpublished (v13–v17, v19, v22, v23 and #234's v25). Which engines earn their place, which are redundant, and which uploads does the
next release actually need? Every engine we keep is one more to maintain, test and eventually migrate users off,
so the bar for keeping one is a clear job no other engine we ship does as well.

Everything here comes from existing measurements (sources at the end) plus this issue's Cohere Nano quantization
run (`2026-12-nano-quant.md`). Nothing in the app or the catalog changes until Max picks.

## Answers first

- **Drop two engines that have no users yet: Zipformer Turkish (v16) and the Cohere 2B (v20).** Zipformer
  Turkish is never recommended (Max's A2: turbo stays the Turkish pick), so it is an engine few people would
  ever find. The 2B is off behind `OFFER_COHERE_2` and would only ever serve 8 GB phones. Neither is in a
  released app, so dropping them strands nobody.
- **Retire one released developer engine: Granite Speech.** It is hidden from users (developer engines only),
  it was there to benchmark against, and it carries its own engine pipeline outside sherpa-onnx
  (`GraniteTranscriber`, `GraniteFrontend`, `GraniteDecoding`) that no other engine uses. (ONNX Runtime's Java API
  stays: the formatter, voice cleanup and Smart Turn use it.) Its bundled cousin,
  the Granite *formatter*, is a separate model and stays.
- **Add one: X-ASR zh-en as the recommended Chinese engine** (Max, 2026-12-19, built in #234 pending his own look;
  #206's pick): as accurate as Qwen3-ASR on Chinese once numbers are set aside, clearly better than the Nano,
  streaming, a 168 MB download and 240 MB of memory. Qwen3-ASR stays as the multilingual option in all its
  languages (Max: useful for people who mix languages).
- **Keep everything else.** Each kept engine is either the only engine for some languages, or the one that
  fits phones the better engines don't. Several roles narrowed since the Nano: Parakeet Japanese, Canary 180M
  Flash and Nemotron 3.5 are mostly small-phone fallbacks. They are released, so dropping them costs a migration; the table says what each still does.
- **Reduced upload list (8 tags, about 3.3 GB):** v15 (Parakeet Ultra 4-bit encoder), a new tag for the Cohere
  Nano's smaller files in place of v19, v14 (Canary 1B v2), v13 (Canary 180M Flash's faster decoder), v17
  (Omnilingual ASR), v22 and v23 (GigaAM, promised in the #24 reply), and v25 (X-ASR zh-en). Not v16,
  v19 or v20.
- **Cohere Nano: ship a mixed 4/8-bit encoder instead of v19's** (`2026-12-nano-quant.md`): as accurate as the
  shipped files on all 16 sets (pooled WER −0.01, CER +0.02, no set worse), 420 MB instead of 568, decoding in
  0.92× the time in 0.77× the memory on a Pixel 6a. That brings the Nano to 4 GB phones, a recommendation change
  Max should know comes with it.

## The table

Phone sizes are where an engine fits the recommender's memory rule (its peak within 40 % of the RAM the phone
reports, `EngineRecommender.RAM_FRACTION`; "lean" = without ONNX Runtime's memory arena, slower). A phone sold as
4 GB reports about 3.6 GiB, 6 GB about 5.5 GiB. Cost is decode time in units of the int8 Parakeet Ultra on a
Pixel 8a (`SpeedBudget.REFERENCE`). Errors are the app's `EngineQuality.SCORES` (WER %, CER for ja/zh/ko and the
Indic and other scripts), lower is better.

| Engine (tag) | State | Languages offered | Role on main | Download | Cost · peak MB · fits | Accuracy where it matters | What beats it | Verdict |
|---|---|---|---|---|---|---|---|---|
| Parakeet Ultra (v1 → **v15**) | released (v1); v15 draft | 25 European | Main engine, the default. Pick for the 25 on phones the Nano doesn't fit, and for bg hr cs et hu mt sk uk everywhere | 402 MB (v15) | 0.94 · 1420 (lean 1010) · 4 GB (3 GB lean) | en 5.0 mean; FLEURS 3.5–24 | The Nano in its 14 (ties in en es de it pt pl), Canary 1B v2 in 7, GigaAM in ru | **Keep; upload v15** (4-bit: more accurate and 270 MB smaller than v1) |
| Cohere Transcribe 2 Nano (v19 → **new tag**) | new | ar de el en es fr it ja ko nl pl pt vi zh | The one recommended engine for its 14 on phones it fits (#202); 13 with X-ASR | 568 MB (4/8-bit: 420) | 1.11 · 1730 · 6 GB (4/8-bit: ~1.02 · ~1380 · 4 GB) | Best or tied in 13 of 14 (zh behind Qwen3 and X-ASR) | X-ASR and Qwen3-ASR in zh | **Keep; upload the 4/8-bit files under a new tag, not v19** (Chinese moves to X-ASR) |
| Parakeet 110M (v2 → v9) | released | en | English on phones too small or slow for Ultra and the Nano | 137 MB | 0.38 · 830 (lean 570) · 3 GB (2 GB lean) | en 6.9 mean | Ultra and the Nano on accuracy, nothing on cost | **Keep** (the light English engine) |
| Parakeet Japanese (v3) | released | ja | Japanese on phones the Nano doesn't fit | 656 MB | 0.98 · 1240 (lean 1030) · 4 GB (3 GB lean) | ja CER 5.4 | The Nano (3.7) where it fits | **Keep** (only Japanese engine for 3–4 GB phones; turbo needs ~4.1 GiB lean) |
| Canary 180M Flash (v4 → **v13**) | released (v4); v13 draft | en es de fr (never recommended for en) | es/de/fr on phones under ~2.5 GiB, where even lean Ultra doesn't fit | 207 MB | 0.86 (v4: 1.92) · 930 (lean 500) · 3 GB (2 GB lean) | es 7.6, de 8.6, fr 11.6 | Ultra and the Nano wherever they fit | **Keep; upload v13** (same engine, 2.2× faster decoder; patch 0011 ships for Canary 1B v2 anyway) |
| Canary 1B v2 (**v14**) | new | 25 European | Pick for sl lv da ro lt sv fi on phones it fits; el nl on 4 GB phones (lean), where the Nano doesn't fit | 666 MB | 1.92 · 1860 (lean 1310) · 6 GB (4 GB lean) | WER points better than Ultra: sl 9.4, lv 7.3, da 5.0, ro 4.2, lt 2.2, sv 2.6, fi 2.3 | The Nano in el nl | **Keep; upload v14** |
| Nemotron 3.5 (v5 → v10) | released | hi ar vi | Hindi everywhere; ar vi on phones the Nano doesn't fit | 682 MB | 2.86 · 960 · 3 GB | hi 14.4 (turbo 31.2, Qwen3 27.3) | The Nano in ar vi where it fits | **Keep** (by far the best Hindi engine; live text) |
| Whisper Large v3 Turbo (v6) | released | ~90 | The pick for every language nothing else covers (tr nb he ur fa id th …) | 1037 MB | 9.79 · 2270 (lean 1660) · 6 GB lean | tr 8.3, nb 9.2 | Many engines in their own languages | **Keep** (the catch-all) |
| Qwen3-ASR (v8 → v11) | released | 30 | Offered for 30; recommended for zh ko only where the Nano doesn't fit, but Qwen3 needs more memory than the Nano, so in practice nowhere | 988 MB | 5.96 · 3218 (lean 1878) · 6 GB, lean (an 8 GB phone reports under the 7.9 GiB the arena needs) | zh CER 9.2 / AISHELL 2.7, the most accurate Chinese with punctuation and digits (Nano 10.2 / 7.7) | X-ASR in zh on speed and memory, the Nano in ko | **Keep in all 30** (Max 2026-12-19: the multilingual option, for people who mix languages) |
| X-ASR zh-en (**v25**) | new, on main since #234 | zh (en) | The Chinese pick (Max 2026-12-19, pending his look, #234) | 168 MB | 0.94 · 430 · 2 GB (6a: Final 1.5 s after speech at any length; Qwen3 4–28 s) | FLEURS-zh without numbers 6.9 (Qwen3 6.6, n.s.; Nano 8.3), AISHELL-1 3.8 (Qwen3 3.1, Nano 7.7); writes numbers as characters and almost no full stops (full FLEURS 11.2) | – | **Add; upload v25** (streaming, no new native code) |
| Granite Speech (v7) | released, developer only | en | None for users: a benchmark reference (#13) | 552 MB | 0.76 · 1150 · 3 GB | en 5.0 mean (it trained on AMI) | Nothing a user sees | **Drop** (own runtime path; see below) |
| Zipformer Turkish (v16) | new | tr | Hand-picked only; never recommended | 24 MB | 0.45 · 280 · any | tr 12.1 (turbo 8.3; ties turbo on clips without numbers) | Turbo on accuracy | **Drop: don't publish** (see "Choices for Max" 2) |
| Omnilingual ASR (**v17**) | new | ta te kn gu ml ne pa as sd am ka my km | The only engine for ml ne pa as sd am my km; pick for gu kn ta te (beats turbo 2–4×) | 366 MB | 2.88 · 1580 (lean 1080) · 6 GB (3 GB lean) | CER 6–23 | GigaAM Multilingual in ka where it fits | **Keep; upload v17** |
| GigaAM v4 (**v22**) | new | ru | Russian pick | 242 MB | 0.45 · 720 · 2 GB | ru 3.8 (Ultra 6.4) | – | **Keep; upload v22** (promised, #24) |
| GigaAM Multilingual (**v23**) | new | kk ky uz be tg az hy ka ru | Pick for kk ky uz be tg az hy ka | 809 MB | 1.55 · 1460 · 4 GB | WER 4–11 (turbo and Omnilingual 23–112) | GigaAM v4 in ru | **Keep; upload v23** (promised, #24) |
| Cohere Transcribe 2, 2B (v20) | new, switched off | the Nano's 14 | None: `OFFER_COHERE_2 = false`, never recommended, 8 GB phones only | 2.47 GB | 3.80 · 4390 · 8 GB gate | 1–22 points better than today's picks | – | **Drop for now: don't publish** (keep it as a debug candidate) |

Canary 1B v2's margins over Ultra are from #112's FLEURS run against the 4-bit Ultra (`EngineQuality.SCORES`:
sl 23.3 vs 13.9, lv 24.3 vs 17.0, da 20.9 vs 15.9, ro 13.2 vs 9.0, lt 19.3 vs 17.1, sv 16.6 vs 14.0, fi 13.2 vs
10.9); `EngineRecommender.CANARY_1B_V2_RECOMMENDED` lists the paired intervals that make them clear.

## Why each borderline call went the way it did

**Zipformer Turkish (drop).** It is never recommended (`EngineRecommender.NOT_RECOMMENDED`, Max's A2 on
2026-11-13), so its users would be the few Turkish speakers who open "Other engines" and pick it. It is less
accurate than turbo where numbers or names come up (FLEURS-tr 12.1 against 8.3 through the app's Turkish number
cleanup) and ties it otherwise. An engine nobody is pointed to is exactly the kind that piles up. The one real
case for it: Turkish on a 4 GB phone, where turbo doesn't fit even lean (it needs about 4.1 GiB) and is slow
everywhere (about 10× Ultra's cost); today such a phone still gets turbo "low on memory". If Max wants a
small-phone Turkish engine, keep v16 and recommend it only where turbo doesn't fit; that's a rule change, not
this issue's call.

**Granite Speech (drop).** A developer engine since #13: no user sees it, and its English is matched by the
Nano and Ultra. It is the only engine on its own Kotlin pipeline (front-end, CTC decoding and ONNX Runtime
session outside sherpa-onnx), so dropping it removes code, not just a catalog row. It is published (v7), so
only phones with Settings → Developer engines on can have it; `cleanUpRemovedEngines` deletes its files and
re-recommends on first launch. The Granite formatter (bundled, punctuation for engines without it) is another
model and is unaffected.

**Cohere 2B (drop for now).** The most accurate engine measured, but 2.47 GB, 3.3 GB of its own memory and 4×
Ultra's decode time on a Pixel 6a: an opt-in for 8 GB phones at most. Offering it adds an engine and a 2.5 GB
upload for a small share of phones. Keep it in `DebugEngines`; revisit when phones or the runtime change.

**Qwen3-ASR (keep, Max's call).** Since #202 the Nano takes Chinese and Korean on every phone that fits it, and
Qwen3 needs more memory than the Nano, so the recommender never picks Qwen3 any more; with X-ASR as the Chinese
pick that stays so. Max (2026-12-19) keeps it in all ~30 of its languages as the option for people who mix
languages. It is also the one Chinese engine that writes full stops and digits (AISHELL-1 CER 2.7 in
`EngineRatings`, 3.1 in #206's run). Where it was measured outside Chinese it trails (ar 24.6, tr 29.3, hi 27.3,
fr 16.2), so its quality bars there say so.

**Parakeet Japanese, Canary 180M Flash, Nemotron 3.5 (keep).** Each lost languages to the Nano on phones it
fits, and each is still the only fitting choice on smaller phones: Japanese on 3–4 GB phones, Spanish, German
and French on 2 GB phones, Arabic and Vietnamese on 3–4 GB phones. Nemotron also keeps Hindi, where it is twice
as accurate as anything else. With the 4/8-bit Nano (below) those small-phone roles shrink from "3–4 GB" to "3 GB and
under" in the Nano's languages, but they don't go away. All three are released, so dropping them costs a
migration and saves little code:
Canary 1B v2 runs on Canary's family code, and Nemotron shares the streaming family with X-ASR.

**Parakeet 110M (keep).** The light English engine, at 0.6 of Ultra's memory and 0.4 of its cost, for 2–3 GB phones.

## Migration (only Granite is released)

The app already has one mechanism for an engine that leaves the catalog (`RemovedEngines.cleanUpRemovedEngines`,
#45): at startup it deletes the engine's files, forgets the stored choice, and recommends again, pinning an
installed engine that runs rather than one that would need a download. That is a hard switch with no notice.

- **Granite** (developer engine): that mechanism is enough. Only phones with Developer engines on can run it.
- **Zipformer Turkish, the 2B:** never in a released app; remove the entries (and the 2B's `DebugEngines`
  stays). No migration.
- **If Max later retires a released user engine**, the softer path doesn't exist yet: a `retired` flag that keeps the engine
  running and updatable for phones that have it, hides it from new installs and the recommender, and shows a
  one-time notice suggesting the replacement. Build it once, when the first released user engine goes.

## Upload list for Max's yes

| Tag | What | Files | Size | Why |
|---|---|---|---|---|
| v15 | Parakeet Ultra 4-bit encoder | 1 | 384 MB | The main engine's update: more accurate, 270 MB smaller, a bit faster (#119) |
| new tag (v24) | Cohere Transcribe 2 Nano, 4/8-bit encoder + v19's decoder and tokens | 3 | 420 MB | The recommended engine for 13 of its 14 languages (#202; Chinese goes to X-ASR) |
| v14 | Canary 1B v2 | 3 | 666 MB | The pick in 7 languages |
| v13 | Canary 180M Flash faster decoder | 3 | 207 MB | 2.2× faster for the phones that run it (#117) |
| v17 | Omnilingual ASR | 2 | 366 MB | 8 languages nothing else covers, 4 where it beats turbo (#184) |
| v22 | GigaAM v4 | 4 | 242 MB | Russian (#208), promised in #24 |
| v23 | GigaAM Multilingual | 14 | 809 MB | 8 languages of Central Asia and the Caucasus (#208), promised in #24 |
| v25 | X-ASR zh-en (our int8 of the authors' 960 ms export) | 4 | 168 MB | The Chinese pick (#206, #234) |
| ~~v16~~ | Zipformer Turkish | | | Dropped |
| ~~v19~~ | Cohere Nano 8-bit | | | Replaced by the 4/8-bit files |
| ~~v20~~ | Cohere 2B | | | Not offered |

v13 is the one optional item: without it, Canary 180M Flash's entry goes back to v4's files (a one-line
`replacingFiles` removal plus its `SpeedBudget` row), and the 2 GB phones it serves decode 2.2× slower.

## Choices for Max

1. **The drops above** (Zipformer Turkish, Granite, the 2B): yes or no each.
2. **Turkish on small phones:** drop Zipformer Turkish (rec), or keep it as the Turkish pick only where turbo
   doesn't fit.

## Nano quantization

From `2026-12-nano-quant.md` (#230's runs). A calibrated 4-bit encoder alone is nearly lossless (no set clearly
worse) but its Japanese, Korean and Chinese sets pooled are +0.14 CER, at the edge of measurable. Keeping 58 of
the encoder's 298 layers in 8 bits (the subsampling and output projections, the decoder's cross-attention keys
and values, the first and last two conformer blocks) removes that:

| Nano files | Download | Accuracy vs v19's (1,850 clips, 16 sets) | Pixel 6a decode | Own memory (6a) | Fits |
|---|---|---|---|---|---|
| v19, 8-bit (planned) | 568 MB | – | 1 | 985–1024 MB | 6 GB phones |
| **4/8-bit encoder** | **420 MB** | pooled WER −0.01 (−0.11 … +0.08), CER +0.02 (−0.09 … +0.13), no set worse | **0.91–0.93×** | **770–792 MB** | **4 GB phones** |
| 4-bit encoder | 385 MB | WER +0.04 (n.s.), CER +0.14 (+0.00 … +0.29) | 0.85–0.95× | 700–728 MB | 4 GB phones |

The noise band used: #199's 8-bit files against fp32 moved each set by −0.27 … +0.08 points with no interval
clear of 0; the 4/8-bit file's per-set changes are −0.36 … +0.27, none clear of 0. Shipping it means a new tag
in place of v19 (never published, so nobody migrates), the catalog's Nano entry and `SpeedBudget` row, and a
`RULES_VERSION` bump, since 4 GB phones then get the Nano in the languages it is recommended for.

## Not measured

- Every cost and memory number is the Pixel 6a's or 8a's; no 2–4 GB phone was measured, so the small-phone
  roles above follow from the recommender's memory rule, not from runs on such phones.
- Qwen3-ASR in 19 of its 30 languages.
- Zipformer Turkish's real usage: no telemetry, by design.

## Sources

`SttEngineCatalog.kt` (files, sizes, tags), `EngineRatings.kt` (`EngineQuality.SCORES`, languages),
`SpeedBudget.kt` (`REFERENCE`), `EngineRecommender.kt` (rules, sets). Benchmarks: `2026-12-cohere-transcribe-2.md`
and `-tables.md` (#199, #202), `2026-12-gigaam.md` (#207), `2026-11-omnilingual-engine.md` (#180),
`2026-11-trending-engines.md` and `2026-11-turkish-numbers.md` (#175, #181), `2026-10-4bit.md` (#114),
`2026-10-canary-1b-v2-app.md` (#112), `2026-10-canary-decoder-speed.md` (#117), `2026-10-nemotron-decision.md`
(#37), `2026-09-host-wer.md` (#14, #25, #26), `2026-10-japanese.md` (#52), `2026-12-chinese-candidates.md` (#206).
