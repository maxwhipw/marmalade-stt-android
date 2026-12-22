# Full accuracy rerun of every shipped engine (#261, 2026-12-20)

> **Corrected by #305 (2026-12-21):** this run decoded Qwen3-ASR with a 128-token cap the app doesn't have, and scored text
> the app cuts. Its Qwen3-ASR cells are wrong in Hindi (21.0, not 29.4) and Thai (10.9, not 14.6: clearly better than
> Whisper turbo, not about the same), and by 0.3 or less in Persian and Macedonian. No pick moves; Whisper turbo's Thai
> marker is 1, not 3. See [2026-12-qwen3-uncapped.md](2026-12-qwen3-uncapped.md). The numbers below are as first measured.

**Question.** `EngineQuality.SCORES`, which sets every quality marker on the engine cards and every accuracy call
the recommender makes, held rows from runs months apart: September's host WER for Whisper turbo, Nemotron 3.5 and
Qwen3-ASR, October's 4-bit runs for Parakeet Ultra, December's for the Nano, GigaAM and X-ASR. #251 found what that
costs: Parakeet Ultra's FLEURS Russian was 8.6 in #114's run and 6.4 in #207's. How do the ratings look when every
engine is measured again on today's pipeline, in one run, scored one way?

## Answer in short

- **Today's pipeline reproduces the old rows; the scorer was the problem.** Scored as before, Parakeet Ultra
  matches #114 to the digit in 23 of its 25 languages and Canary 180M Flash matches #117. Only 12 of 152 cells
  move by more than half a point (table below), mostly in rows from September (#37): Nemotron 3.5's Chinese, and
  Whisper turbo's Vietnamese, Turkish and Japanese. #251's Russian gap (Ultra 8.6 against 6.4) was the scorer: the
  same transcripts score 8.7 with Whisper's basic normaliser and 6.4 with `normalise_world`.
- **Whisper's normalisers deleted spoken words.** They drop whatever is inside brackets, and FLEURS references put
  spoken words there. Fixed (below): every FLEURS row in English, Spanish, German, French and the other European
  languages falls by 0.5–3 points.
- **26 quality markers change** in languages the engine is offered for. 25 go up a star: 21 from the bracket fix
  (Spanish, German, French, Greek, Italian, Dutch, Polish, Portuguese, Slovak) and 4 from the pipeline (Whisper turbo
  in Japanese, Turkish and Vietnamese, Qwen3-ASR in Vietnamese). One goes down: Parakeet Ultra in Swedish, 3 → 2,
  because Canary 1B v2 improved more and Ultra left the near-best margin.
- **One recommendation moves under the rules: Russian.** With `<unk>` stripped as the app strips it, Ultra's
  Russian is 5.8 against GigaAM v4's 3.8: 0.02 inside the 2-point margin, so Ultra, first in the preference order,
  would take Russian on phones of 2.5 GB and more. Paired, Ultra is clearly worse (+2.0 points, 95 % +0.9 … +3.0)
  at about twice GigaAM v4's cost. So GigaAM v4 keeps Russian: it now comes before Ultra in
  `EngineRecommender.preference` (it is Russian-only, cheaper and more accurate).
- **One hand-kept list would grow: Estonian for Canary 1B v2.** By `CANARY_1B_V2_RECOMMENDED`'s own rule (paired
  interval clear of 0), Estonian is now clear (+2.1, +0.06 … +4.2; it was at the edge, −0.06). The nine already
  listed all stay clear. Estonian is on the list since #264.
- **Qwen3-ASR against Whisper turbo in seven more languages (Max's addition):** better in Cantonese (CER 8.5 against
  11.3, but 38 % of its texts come out in Simplified characters), about the same in Thai (14.6 against 15.5), worse
  in Indonesian, Filipino, Persian, Malay and Macedonian (by 10–53 WER points; in Macedonian 41 of 100 texts are in
  Latin letters).
- **The Cohere Nano detects Greek, English and Polish sentences without a slip** (0 wrong-language Finals of 401,
  WER within 0.2 of the language told). On #204's short Polish phrases, detecting writes 11 of 116 in clearly
  another language at normal level, 21 at −30 dB, 30 at −40 dB and 28–39 whispered (told: 0–1). Of those, English is
  1, 8, 24 and 10–17: what #247's limit to the ticked languages (Polish and English) would still leave.

## Method

- **Engines:** every engine `SttEngineCatalog` ships, on its shipped files (sha256-checked against the catalog's
  pins before the run): Parakeet Ultra (`v15`'s 4-bit encoder), Parakeet 110M, Parakeet Japanese, Canary 180M Flash
  (`v13`), Canary 1B v2 (`v14`), Nemotron 3.5 (1120 ms), Whisper Large v3 Turbo, Qwen3-ASR, Omnilingual ASR,
  GigaAM v4, GigaAM Multilingual, X-ASR zh-en, the Cohere Transcribe 2.0 Nano (`v24`'s 4/8-bit encoder), kulak (#259,
  `v26`'s files) and the retired developer engine Granite Speech, which keeps its English row. Not the Cohere 2B
  (switched off, no SCORES row).
- **Sets:** exactly the ones each SCORES row uses: LibriSpeech clean and other, FLEURS-en and AMI (200 clips each)
  for English; FLEURS in every rated language (50 clips for es de fr and Omnilingual's languages, 100 for most
  others, 200 for Japanese); AISHELL-1 and Zeroth-Korean beside FLEURS for Chinese and Korean; SVQ beside FLEURS
  for Gujarati, Kannada, Tamil and Telugu; FLEURS-tr's 400 clips for Turkish (#245's set, which #259's row uses).
  The same seeded subsets as every earlier run, so old and new rows score the same clips.
- **Pipeline:** the shared venv built from main's patch set `a0604d2ebd3d53be` (sherpa-onnx patches 0001–0014,
  #239's VAD reset included), the app's session as `tools/asr-bench` runs it (high-pass, Silero VAD, the AGC
  stand-in, 0.6 s pre-roll, the utterance cap), 2 threads. Each engine as the app runs it: the set's language as
  its hint where it takes one; Whisper turbo hinted where the app offers its hint and on auto-detect with the
  spoken language's token budget elsewhere (ta hy sw kk uz be tg az), as #184 and #207 ran it.
- **Text:** each Final as the app shows it: word-final Greek `<unk>` as ς for Ultra and Canary 1B v2, other
  `<unk>` stripped as `TextPipeline` does (a space between two letters), `Phantoms.cutLoops`, and the Indic script
  fold for Omnilingual ASR. Turkish goes through the app's whole cleanup with "Write numbers as digits" on
  (`report_181`), as #245 scored it, since kulak writes numbers as words.
- **Scoring, one way per language:** Whisper's English normaliser for English; its basic normaliser (WER) for
  Spanish, German, French and the other European languages; CER (`cer.py`) for Japanese, Chinese and Korean;
  `normalise_world` WER for Hindi, Arabic, Vietnamese, Norwegian, Russian, Turkish (apostrophes split, as FLEURS
  writes them) and GigaAM's and Omnilingual's WER languages; `normalise_world` CER without spaces for Omnilingual's
  scripts, Georgian and Marathi. These are the scorers the rows' own sources used; what changes is that every
  engine in a language now gets the same one, on the same day's pipeline.
- **Run:** `tools/asr-bench/run_261.sh` (62 jobs), CPU only, 2 threads per job, 2–8 jobs at once (2 while the machine was busy), `nice -n 19`
  on half the cores; scored by `asrbench.report_261`, which reads SCORES back from `EngineRatings.kt` and ports
  `EngineQuality.stars` (its bars checked against the Kotlin by `tests/test_report_261.py`).

## The scorer dropped words in brackets (fixed here)

#251's example, Parakeet Ultra's FLEURS Russian at 8.6 in #114's run and 6.4 in #207's, was not the pipeline. The
same transcripts score 8.7 with `score.normalise` (Whisper's basic normaliser, which #114 used) and 6.4 with
`normalise_world` (which #207 used). Whisper's English and basic normalisers delete whatever is inside ( ) and
[ ] (Whisper's own transcripts put "[music]" there), and FLEURS references hold spoken words in brackets: "на 80 км
(50 миль) вглубь", "фунт Фолклендских островов (FKP)". Those words left the reference, and an engine that said
them was charged insertions. 4 to 29 references per FLEURS set have brackets (29 of FLEURS-en's 200).

Every engine said them, so every engine lost 0.5–3 points per set; Parakeet Ultra, which writes `<unk>` for a
bracket, a little more. Since the star bars are absolute, the markers read low in every language scored this way:
English, Spanish, German, French and the other European languages. `cer.py` (Japanese, Chinese, Korean) and
`normalise_world` keep the words.

`score.normalise` now turns brackets into spaces before Whisper's normalisers (head's decision, option A), so the
words count; angle brackets (`<unk>`) are still dropped. `score.KEEP_BRACKETS = False` (`report_261
--drop-brackets`) scores as before. Every new number here uses the fixed scorer; the old-scorer table is kept beside
it to show what the pipeline alone changed.

## What the pipeline alone changed

Scored the old way (`--drop-brackets`), today's run moves 12 of 152 cells by more than half a point (mean over the
row's sets):

| Cell | Old row | Today, old scorer | Old row's run, and what differs |
|---|---|---|---|
| zh Nemotron 3.5 | 22.2 / 24.4 | 21.3 / 15.3 | #37 (September); AISHELL-1 alone moves (24.4 → 15.3) |
| vi Whisper turbo | 14.1 | 10.3 | #37 (September) |
| az Whisper turbo | 27.7 | 24.8 | #207, run the same way (auto-detect, spoken-language budget) |
| vi Qwen3-ASR | 16.3 | 14.1 | #37 |
| tr Nemotron 3.5 | 13.1 | 15.3 | different set: #37's 100 clips, now FLEURS-tr's 400 through the cleanup (#245's) |
| hi Qwen3-ASR | 27.3 | 29.4 | #37 (inside today's ±4.6) |
| tr Whisper turbo | 8.3 | 7.2 | FLEURS-tr-400 through the cleanup, as #259's row (7.2) has it; the loop #245 saw is stopped by #177's guard |
| ja Whisper turbo | 7.2 | 6.2 | #52 (October) |
| de, fr Qwen3-ASR | 10.1, 16.2 | 9.2, 15.3 | #37 |
| ko Qwen3-ASR | 6.5 / 4.9 | 6.6 / 6.1 | #37; Zeroth-Korean alone moves |
| ru Parakeet Ultra | 6.4 | 5.8 | #207, which scored the raw text: here `<unk>` is stripped as the app does (Ultra writes it for brackets and dashes) |

Most of the moves are in #37's September rows; the pipeline has changed in many places since (the VAD's silence,
#43; Whisper's token budgets, #54 and #108; the loop guard, #177; the VAD reset, #239), and they weren't traced to
one change each. Every other row from #114, #117, #180/#184, #202/#230, #206/#234 and #207 is within half a point.

## Markers and picks

Quality markers that change, for languages the engine is offered for (`EngineQuality.stars`, ported in
`report_261`; the Kotlin tests check the same bars):

| Language | Engine | Stars | Error, old → new |
|---|---|---|---|
| es | Qwen3-ASR | 3 → 4 | 8.9 → 7.6 |
| de | Whisper turbo | 4 → 5 | 5.8 → 4.1 |
| de | Parakeet Ultra | 4 → 5 | 5.5 → 4.6 |
| de | Canary 180M | 3 → 4 | 8.9 → 7.8 |
| de | Canary 1B v2 | 4 → 5 | 5.5 → 4.5 |
| fr | Whisper turbo | 3 → 4 | 9.4 → 6.2 |
| fr | Parakeet Ultra | 4 → 5 | 7.4 → 4.9 |
| fr | Canary 180M | 2 → 3 | 11.5 → 8.9 |
| fr | Qwen3-ASR | 1 → 2 | 16.2 → 12.8 |
| fr | Nano | 4 → 5 | 6.1 → 3.9 |
| ja | Whisper turbo | 3 → 4 | 7.2 → 6.2 |
| tr | Whisper turbo | 3 → 4 | 8.3 → 7.2 |
| vi | Whisper turbo | 2 → 3 | 14.1 → 10.3 |
| vi | Qwen3-ASR | 1 → 2 | 16.3 → 14.1 |
| el | Nano | 3 → 4 | 8.9 → 7.1 |
| it | Canary 1B v2 | 4 → 5 | 5.5 → 4.2 |
| nl | Canary 1B v2 | 3 → 4 | 8.2 → 6.8 |
| nl | Nano | 4 → 5 | 6.8 → 5.0 |
| pl | Parakeet Ultra | 3 → 4 | 8.6 → 6.6 |
| pl | Canary 1B v2 | 3 → 4 | 8.5 → 6.8 |
| pl | Nano | 3 → 4 | 8.4 → 6.3 |
| pt | Parakeet Ultra | 4 → 5 | 5.9 → 3.4 |
| pt | Canary 1B v2 | 4 → 5 | 6.4 → 3.7 |
| pt | Nano | 4 → 5 | 5.9 → 3.3 |
| sk | Canary 1B v2 | 3 → 4 | 10.0 → 8.0 |
| sv | Parakeet Ultra | 3 → 2 | 16.6 → 13.3 |

**Recommendations** (`RecommenderSnapshotTest` on the new cells, every language a user engine offers, RAM 1–16 GiB,
every speed): only Russian moves.

```
- ru current 1.00-16.00G: 0.25-4.00 gigaam-v4-rnnt
+ ru current 1.00-2.25G: 0.25-4.00 gigaam-v4-rnnt
+ ru current 2.50-3.25G: 0.25 gigaam-v4-rnnt | 0.26-4.00 parakeet-ultra
+ ru current 3.50-16.00G: 0.25-4.00 parakeet-ultra
```

(and the same on the previous files' rows). Ultra 5.81 against GigaAM v4's 3.83 is inside the margin by 0.02
points, so Ultra, earlier in `EngineRecommender.preference`, wins wherever it fits. Paired on the same 100 clips,
Ultra minus GigaAM v4 is +1.99 (+0.91 … +3.03) and GigaAM Multilingual minus GigaAM v4 +0.78 (+0.10 … +1.52):
GigaAM v4 stays clearly the most accurate, at about half Ultra's cost. With GigaAM v4 first in the preference order,
Russian stays with it on every phone.

One more case the snapshot doesn't hold, a phone where Ultra fell behind: Parakeet 110M's English mean (6.55) is now
0.025 points outside Ultra's margin (4.525 + 2). It stays Ultra's lighter English fallback by a named exemption
(`EngineRecommender.NEAR_BEST_EXEMPT`).

**`CANARY_1B_V2_RECOMMENDED`** (Parakeet Ultra minus Canary 1B v2, paired, FLEURS): the nine listed stay clear (sl
+9.45, lv +6.80, el +5.51, da +4.63, ro +3.41, lt +2.58, sv +2.34, fi +1.97, nl +1.26 with interval +0.04 … +2.44).
Estonian is newly clear: +2.10 (+0.06 … +4.18). Not clear: cs +1.07, sk +0.75, hu +0.71, hr +0.52, de +0.17; Canary
behind in it, mt, ru and uk. The list is kept by hand; Estonian joined it with #264.

## Qwen3-ASR against Whisper turbo in seven more languages

Max's addition (2026-12-20): FLEURS, Qwen3-ASR hinted (the app offers it in all 30 of its languages), Whisper turbo on
auto-detect with the spoken language's budget (the app offers it no hint in these, Indonesian aside, which is
hinted). 100 clips each, Thai and Persian 50 (the sets #108 and #104 made). Cantonese by `cer.py`'s CER, as Chinese
(Traditional folded to Simplified), Thai by `normalise_world` CER without spaces, the rest by `normalise_world` WER.
Verdict: "better" when the paired interval is below 0, "about the same" inside `EngineQuality.nearBest`'s margin or
with an interval across 0, else "worse".

| Language | Metric | Qwen3-ASR | Whisper turbo | Qwen3 − turbo (95 %) | Verdict |
|---|---|---:|---:|---|---|
| Cantonese (yue) | CER | 8.5 | 11.3 | −2.9 (−4.8 … −0.9) | better, but 38 % of its texts are in Simplified characters (turbo 9 %), which a reader of Traditional sees |
| Thai (th) | CER | 14.6 | 15.5 | −0.9 (−5.2 … +6.1) | about the same |
| Indonesian (id) | WER | 16.9 | 7.0 | +9.9 (+7.2 … +12.8) | worse |
| Filipino (fil) | WER | 45.6 | 15.3 | +30.3 (+27.1 … +33.7) | worse (it also writes numbers as words; FLEURS writes digits) |
| Persian (fa) | WER | 57.9 | 30.8 | +27.1 (+22.8 … +31.7) | worse |
| Malay (ms) | WER | 28.5 | 8.6 | +19.9 (+17.2 … +22.7) | worse |
| Macedonian (mk) | WER | 71.1 | 18.0 | +53.1 (+46.8 … +60.0) | worse: 41 of 100 texts in Latin letters |

By Max's rule (Qwen3 where it is about as accurate as turbo or better, turbo never recommended, #264), that is Thai
and, if Simplified characters are acceptable for Cantonese, Cantonese. Applied: Thai
gets Qwen3-ASR (`EngineRecommender.QWEN3_RECOMMENDED`, rules 14). Cantonese stays Whisper turbo's until Simplified
output can be converted (Max, 2026-12-20). In the five where Qwen3 is worse it no longer counts for the language, so a
phone set to Chinese or Korean and one of them gets X-ASR or the Nano, its main language's pick, instead of Qwen3.

## The Cohere Nano detecting the language (#244, #247)

FLEURS el, en and pl, the Nano told the language and detecting it (today it detects among all 14), the same pipeline.
Wrong-language Finals count Finals of three or more words that lingua (2.1.1) labels another language; Greek by its
letters (more Latin than Greek).

| Set | WER told | WER detected | Detected − told (95 %) | Wrong-language Finals, told / detected |
|---|---|---|---|---|
| FLEURS el | 7.1 ± 1.4 | 7.2 ± 1.4 | +0.2 (−0.0 … +0.4) | 0/100 / 0/100 |
| FLEURS en | 4.3 ± 0.8 | 4.4 ± 0.7 | +0.0 (+0.0 … +0.1) | 0/201 / 0/201 |
| FLEURS pl | 6.3 ± 1.4 | 6.3 ± 1.4 | +0.0 (−0.2 … +0.2) | 0/100 / 0/100 |

On whole sentences detection costs nothing. On #204's short Polish phrases (116 pieces of 0.6–3 s, `--no-agc
--soft-agc` as there; WER against the Nano's own Polish-told text at normal level), it does:

| Pieces | Told: clearly not Polish | Detecting: clearly not Polish | of which English | WER detecting |
|---|---|---|---|---|
| normal | 0 | 11 | 1 | 16.8 |
| −30 dB | 0 | 21 | 8 | 34.8 |
| −40 dB | 1 | 30 | 24 | 84.8 |
| whispered | 0 | 28 | 10 | 48.6 |
| whispered −30 dB | 0 | 39 | 17 | 73.6 |

"Clearly not Polish" is #204's count: a letter Polish doesn't write, or lingua says English. #204 (the 8-bit v19 files)
counted 7, 19, 27, 26 and 38; today's 4/8-bit files are within a few pieces. Limited to Polish and English (#247), a
wrong language could only be English: at most the "of which English" column, 1–24 of 116, against 11–39 now.

## Every cell, old against new

Errors in % (WER, or CER where SCORES marks the language `characters`), one value per set as SCORES holds them. "Old
row" is `EngineRatings.kt` before this run; "today, old scorer" this run scored as before #261; **today** this run with the
bracket fix, which is what SCORES holds since. Stars for every cell, whether the engine is offered there or not; bold
where they change.

| Lang | Engine | Old row | Today, old scorer | **Today** | ★ old → new |
|---|---|---|---|---|---|
| en | Whisper turbo | 1.7 / 5.2 / 6.7 / 14.4 | 1.8 / 5.2 / 6.7 / 13.9 | 1.8 / 5.2 / 5.0 / 13.9 | 5 |
| en | Canary 180M | 1.7 / 4.3 / 7.8 / 11.3 | 1.7 / 4.3 / 7.8 / 11.2 | 1.7 / 4.3 / 6.0 / 11.2 | 5 |
| en | Canary 1B v2 | 1.5 / 3.8 / 6.2 / 13.1 | 1.5 / 3.8 / 6.2 / 13.2 | 1.5 / 3.8 / 4.5 / 13.2 | 5 |
| en | Nemotron 3.5 | 2.8 / 7.1 / 9.5 / 12.9 | 2.8 / 7.1 / 9.5 / 12.7 | 2.8 / 7.1 / 7.8 / 12.7 | **3 → 4** |
| en | Qwen3-ASR | 2.0 / 6.5 / 7.6 / 10.6 | 2.0 / 6.2 / 7.4 / 10.7 | 2.0 / 6.2 / 5.7 / 10.7 | 5 |
| en | Parakeet 110M | 1.9 / 5.2 / 8.6 / 12.0 | 1.8 / 5.5 / 8.6 / 12.3 | 1.8 / 5.5 / 6.6 / 12.3 | 5 |
| en | Parakeet Ultra | 1.3 / 3.6 / 6.2 / 8.9 | 1.3 / 3.6 / 6.2 / 8.9 | 1.3 / 3.6 / 4.3 / 8.9 | 5 |
| en | Nano | 1.4 / 4.1 / 6.0 / 7.9 | 1.4 / 4.1 / 6.0 / 8.0 | 1.4 / 4.1 / 4.3 / 8.0 | 5 |
| en | Granite | 1.2 / 2.8 / 6.7 / 9.3 | 1.1 / 3.0 / 6.7 / 9.4 | 1.1 / 3.0 / 4.8 / 9.4 | 5 |
| es | Whisper turbo | 3.1 | 3.1 | 2.0 | 5 |
| es | Parakeet Ultra | 3.5 | 3.5 | 2.5 | 5 |
| es | Canary 180M | 7.4 | 7.4 | 7.1 | 4 |
| es | Nemotron 3.5 | 7.2 | 7.4 | 7.0 | 4 |
| es | Qwen3-ASR | 8.9 | 8.4 | 7.6 | **3 → 4** |
| es | Canary 1B v2 | 3.7 | 3.7 | 3.6 | 5 |
| es | Nano | 2.8 | 2.8 | 2.2 | 5 |
| de | Whisper turbo | 5.8 | 5.4 | 4.1 | **4 → 5** |
| de | Parakeet Ultra | 5.5 | 5.5 | 4.6 | **4 → 5** |
| de | Canary 180M | 8.9 | 8.9 | 7.8 | **3 → 4** |
| de | Nemotron 3.5 | 10.0 | 9.9 | 9.5 | 3 |
| de | Qwen3-ASR | 10.1 | 9.2 | 8.4 | 3 |
| de | Canary 1B v2 | 5.5 | 5.5 | 4.5 | **4 → 5** |
| de | Nano | 4.5 | 4.5 | 3.9 | 5 |
| fr | Whisper turbo | 9.4 | 8.9 | 6.2 | **3 → 4** |
| fr | Parakeet Ultra | 7.4 | 7.4 | 4.9 | **4 → 5** |
| fr | Canary 180M | 11.5 | 11.5 | 8.9 | **2 → 3** |
| fr | Nemotron 3.5 | 13.0 | 13.0 | 11.0 | **2 → 3** |
| fr | Qwen3-ASR | 16.2 | 15.3 | 12.8 | **1 → 2** |
| fr | Canary 1B v2 | 7.6 | 7.6 | 5.3 | 4 |
| fr | Nano | 6.1 | 6.1 | 3.9 | **4 → 5** |
| ja | Parakeet ja | 5.4 | 5.4 | 5.4 | 4 |
| ja | Whisper turbo | 7.2 | 6.2 | 6.2 | **3 → 4** |
| ja | Nemotron 3.5 | 14.5 | 14.4 | 14.4 | 2 |
| ja | Qwen3-ASR | 13.4 | 13.5 | 13.5 | 2 |
| ja | Nano | 3.8 | 3.8 | 3.8 | 5 |
| zh | Whisper turbo | 9.6 / 9.3 | 10.0 / 9.0 | 10.0 / 9.0 | 3 |
| zh | Nemotron 3.5 | 22.2 / 24.4 | 21.3 / 15.3 | 21.3 / 15.3 | 1 |
| zh | Qwen3-ASR | 9.2 / 2.7 | 9.0 / 3.1 | 9.0 / 3.1 | 4 |
| zh | Nano | 10.3 / 7.7 | 10.3 / 7.6 | 10.3 / 7.6 | 3 |
| zh | X-ASR | 11.2 / 3.8 | 11.2 / 3.8 | 11.2 / 3.8 | 3 |
| ko | Whisper turbo | 4.4 / 4.9 | 4.3 / 5.1 | 4.3 / 5.1 | 4 |
| ko | Nemotron 3.5 | 8.9 / 5.1 | 8.9 / 5.0 | 8.9 / 5.0 | 4 |
| ko | Qwen3-ASR | 6.5 / 4.9 | 6.6 / 6.1 | 6.6 / 6.1 | 4 |
| ko | Nano | 4.6 / 5.3 | 4.6 / 5.2 | 4.6 / 5.2 | 4 |
| hi | Whisper turbo | 31.2 | 30.8 | 30.8 | 1 |
| hi | Nemotron 3.5 | 14.4 | 14.3 | 14.3 | 3 |
| hi | Qwen3-ASR | 27.3 | 29.4 | 29.4 | 1 |
| ar | Whisper turbo | 10.3 | 9.9 | 9.9 | 3 |
| ar | Nemotron 3.5 | 10.6 | 10.6 | 10.6 | 3 |
| ar | Qwen3-ASR | 24.6 | 24.6 | 24.6 | 1 |
| ar | Nano | 5.0 | 5.0 | 5.0 | 5 |
| tr | Whisper turbo | 8.3 | 7.2 | 7.2 | **3 → 4** |
| tr | Nemotron 3.5 | 13.1 | 15.3 | 15.3 | **2 → 1** |
| tr | Qwen3-ASR | 29.3 | 29.2 | 29.2 | 1 |
| tr | kulak | – | 10.1 | 10.1 | new: 3 |
| vi | Whisper turbo | 14.1 | 10.3 | 10.3 | **2 → 3** |
| vi | Nemotron 3.5 | 15.0 | 15.0 | 15.0 | 2 |
| vi | Qwen3-ASR | 16.3 | 14.1 | 14.1 | **1 → 2** |
| vi | Nano | 6.6 | 6.6 | 6.6 | 4 |
| nb | Whisper turbo | 9.2 | 9.0 | 9.0 | 3 |
| nb | Nemotron 3.5 | 23.7 | 23.7 | 23.7 | 1 |
| bg | Parakeet Ultra | 10.5 | 10.5 | 9.9 | 3 |
| bg | Canary 1B v2 | 10.9 | 10.9 | 10.2 | 3 |
| cs | Parakeet Ultra | 14.2 | 14.3 | 11.6 | 3 |
| cs | Canary 1B v2 | 13.2 | 13.2 | 10.6 | 3 |
| da | Parakeet Ultra | 20.9 | 21.0 | 17.9 | 1 |
| da | Canary 1B v2 | 16.6 | 16.7 | 13.3 | 3 |
| el | Parakeet Ultra | 23.8 | 23.8 | 22.3 | 1 |
| el | Canary 1B v2 | 18.5 | 18.5 | 16.8 | 1 |
| el | Nano | 8.9 | 8.9 | 7.1 | **3 → 4** |
| et | Parakeet Ultra | 17.7 | 17.7 | 16.2 | 3 |
| et | Canary 1B v2 | 15.7 | 15.7 | 14.1 | 3 |
| fi | Parakeet Ultra | 13.2 | 13.2 | 11.4 | 3 |
| fi | Canary 1B v2 | 11.4 | 11.4 | 9.5 | 3 |
| hr | Parakeet Ultra | 13.1 | 13.1 | 10.9 | 3 |
| hr | Canary 1B v2 | 12.0 | 12.0 | 10.4 | 3 |
| hu | Parakeet Ultra | 16.2 | 16.2 | 13.9 | 3 |
| hu | Canary 1B v2 | 15.7 | 15.7 | 13.2 | 3 |
| it | Parakeet Ultra | 3.8 | 3.8 | 2.3 | 5 |
| it | Canary 1B v2 | 5.5 | 5.5 | 4.2 | **4 → 5** |
| it | Nano | 2.9 | 2.9 | 2.1 | 5 |
| lt | Parakeet Ultra | 19.3 | 19.3 | 18.0 | 3 |
| lt | Canary 1B v2 | 16.9 | 16.9 | 15.5 | 3 |
| lv | Parakeet Ultra | 24.3 | 24.4 | 21.7 | 1 |
| lv | Canary 1B v2 | 17.6 | 17.4 | 14.9 | 3 |
| mt | Parakeet Ultra | 19.4 | 19.4 | 16.4 | 3 |
| mt | Canary 1B v2 | 30.0 | 30.0 | 26.9 | 1 |
| nl | Parakeet Ultra | 9.8 | 9.8 | 8.1 | 3 |
| nl | Canary 1B v2 | 8.2 | 8.2 | 6.8 | **3 → 4** |
| nl | Nano | 6.8 | 6.8 | 5.0 | **4 → 5** |
| pl | Parakeet Ultra | 8.6 | 8.6 | 6.6 | **3 → 4** |
| pl | Canary 1B v2 | 8.5 | 8.5 | 6.8 | **3 → 4** |
| pl | Nano | 8.4 | 8.4 | 6.3 | **3 → 4** |
| pt | Parakeet Ultra | 5.9 | 5.9 | 3.4 | **4 → 5** |
| pt | Canary 1B v2 | 6.4 | 6.4 | 3.7 | **4 → 5** |
| pt | Nano | 5.9 | 5.9 | 3.3 | **4 → 5** |
| ro | Parakeet Ultra | 13.2 | 13.2 | 11.6 | 2 |
| ro | Canary 1B v2 | 9.6 | 9.6 | 8.2 | 3 |
| ru | Parakeet Ultra | 6.4 | 5.8 | 5.8 | 4 |
| ru | Canary 1B v2 | 8.4 | 8.2 | 8.2 | 3 |
| ru | Whisper turbo | 6.3 | 6.3 | 6.3 | 4 |
| ru | GigaAM v4 | 3.8 | 3.8 | 3.8 | 5 |
| ru | GigaAM ML | 4.6 | 4.6 | 4.6 | 5 |
| sk | Parakeet Ultra | 10.8 | 10.8 | 8.8 | 3 |
| sk | Canary 1B v2 | 10.0 | 10.0 | 8.0 | **3 → 4** |
| sl | Parakeet Ultra | 23.3 | 23.3 | 22.0 | 1 |
| sl | Canary 1B v2 | 13.9 | 13.9 | 12.5 | 3 |
| sv | Parakeet Ultra | 16.6 | 16.6 | 13.3 | **3 → 2** |
| sv | Canary 1B v2 | 14.4 | 14.4 | 10.9 | 3 |
| uk | Parakeet Ultra | 7.3 | 7.3 | 5.6 | 4 |
| uk | Canary 1B v2 | 14.7 | 14.7 | 13.1 | 2 |
| gu | Omnilingual | 6.9 / 14.0 | 6.9 / 14.0 | 6.9 / 14.0 | 3 |
| gu | Whisper turbo | 26.8 / 31.9 | 26.8 / 31.9 | 26.8 / 31.9 | 1 |
| kn | Omnilingual | 6.1 / 14.8 | 6.1 / 14.8 | 6.1 / 14.8 | 3 |
| kn | Whisper turbo | 19.6 / 26.5 | 19.6 / 26.5 | 19.6 / 26.5 | 1 |
| te | Omnilingual | 11.3 / 16.2 | 11.3 / 16.2 | 11.3 / 16.2 | 3 |
| te | Whisper turbo | 25.1 / 29.0 | 25.1 / 28.7 | 25.1 / 28.7 | 1 |
| ta | Omnilingual | 10.7 / 11.4 | 10.7 / 11.4 | 10.7 / 11.4 | 3 |
| ta | Whisper turbo | 24.1 / 21.1 | 24.1 / 21.1 | 24.1 / 21.1 | 1 |
| ml | Omnilingual | 9.1 | 9.1 | 9.1 | 3 |
| ne | Omnilingual | 13.7 | 13.7 | 13.7 | 3 |
| pa | Omnilingual | 14.2 | 14.2 | 14.2 | 3 |
| as | Omnilingual | 15.0 | 15.0 | 15.0 | 3 |
| sd | Omnilingual | 21.1 | 20.7 | 20.7 | 3 |
| am | Omnilingual | 11.6 | 11.6 | 11.6 | 3 |
| ka | Omnilingual | 7.1 | 7.1 | 7.1 | 3 |
| ka | GigaAM ML | 1.7 | 1.7 | 1.7 | 5 |
| my | Omnilingual | 15.0 | 15.0 | 15.0 | 3 |
| km | Omnilingual | 22.9 | 22.9 | 22.9 | 3 |
| mr | Whisper turbo | 26.2 | 26.3 | 26.3 | 1 |
| mr | Omnilingual | 13.4 | 13.4 | 13.4 | 3 |
| hy | Whisper turbo | 48.5 | 48.5 | 48.5 | 1 |
| hy | Omnilingual | 27.3 | 27.3 | 27.3 | 1 |
| hy | GigaAM ML | 5.5 | 5.5 | 5.5 | 4 |
| sw | Whisper turbo | 37.8 | 37.7 | 37.7 | 1 |
| sw | Omnilingual | 23.8 | 23.9 | 23.9 | 3 |
| kk | Whisper turbo | 24.2 | 24.3 | 24.3 | 1 |
| kk | Omnilingual | 25.1 | 25.0 | 25.0 | 1 |
| kk | GigaAM ML | 5.3 | 5.4 | 5.4 | 4 |
| ky | Omnilingual | 27.1 | 27.1 | 27.1 | 1 |
| ky | GigaAM ML | 6.1 | 6.1 | 6.1 | 4 |
| uz | Whisper turbo | 101.0 | 101.0 | 101.0 | 1 |
| uz | Omnilingual | 39.9 | 39.9 | 39.9 | 1 |
| uz | GigaAM ML | 5.1 | 5.1 | 5.1 | 4 |
| be | Whisper turbo | 75.0 | 75.0 | 75.0 | 1 |
| be | Omnilingual | 30.0 | 30.0 | 30.0 | 1 |
| be | GigaAM ML | 4.4 | 4.4 | 4.4 | 5 |
| tg | Whisper turbo | 112.4 | 112.4 | 112.4 | 1 |
| tg | Omnilingual | 22.8 | 22.8 | 22.8 | 1 |
| tg | GigaAM ML | 11.2 | 11.2 | 11.2 | 3 |
| az | Whisper turbo | 27.7 | 24.8 | 24.8 | 1 |
| az | Omnilingual | 40.9 | 40.9 | 40.9 | 1 |
| az | GigaAM ML | 6.3 | 6.3 | 6.3 | 4 |
| yue | Qwen3-ASR | – | 20.4 | 20.4 | new: 1 |
| yue | Whisper turbo | – | 13.8 | 13.8 | new: 3 |
| th | Qwen3-ASR | – | 14.6 | 14.6 | new: 3 |
| th | Whisper turbo | – | 15.5 | 15.5 | new: 3 |
| id | Qwen3-ASR | – | 16.9 | 16.9 | new: 1 |
| id | Whisper turbo | – | 7.0 | 7.0 | new: 4 |
| fil | Qwen3-ASR | – | 45.6 | 45.6 | new: 1 |
| fil | Whisper turbo | – | 15.3 | 15.3 | new: 3 |
| fa | Qwen3-ASR | – | 57.9 | 57.9 | new: 1 |
| fa | Whisper turbo | – | 30.8 | 30.8 | new: 3 |
| ms | Qwen3-ASR | – | 28.5 | 28.5 | new: 1 |
| ms | Whisper turbo | – | 8.6 | 8.6 | new: 3 |
| mk | Qwen3-ASR | – | 71.1 | 71.1 | new: 1 |
| mk | Whisper turbo | – | 18.0 | 18.0 | new: 3 |

New rows: kulak in Turkish 10.1 (#259's row too: the same 400 clips), and the
seven languages above.

## Not verified

- Granite Speech, retired and developer-only, keeps a row; its English moved like the others'.
- kulak ran from #259's branch (its harness copy and its pinned files, byte-identical to engines-repo v26), not from
  main (#259 merged after the run).
- No phone runs: accuracy doesn't depend on the device (the harness README), and nothing here changed cost or memory.
- Cantonese: no Traditional-script check of the app's own text path; the 38 % is what the model writes.
- FLEURS Filipino references hold mojibake for some accented letters ("AsunciÃ³n"); it costs both engines alike.

## Reproduce

```sh
# Canary 180M Flash's v13 files, if missing: tools/canary-1b-v2/cross_kv.py on its v4 files with --logits int8
# (byte-identical to the catalog's pins). Parakeet ja and Granite: their harness dirs as hard links of
# parakeet-ja-ctc and granite-speech-5-470m-ctc-qwertz92 (same files).
cd $WORK/harness-261   # tools/asr-bench, one level under $WORK
python -m asrbench.prepare_data --work .. fleurs-yue fleurs-id fleurs-fil fleurs-ms fleurs-mk
python -m asrbench.quiet_sets --work .. --chunks fleurs-pl --levels 0 30 40
python -m asrbench.quiet_sets --work .. --chunks --whisper fleurs-pl --levels 0 30
WORK=$WORK PHASE='en eu cjk world indic cis tr qwen3x detect' P=8 \
  choom -n 500 -- taskset -c <cores> nice -n 19 ./run_261.sh
WORK=$WORK RES=results-261-pl PHASE=phrases ./run_261.sh
python -m asrbench.run --work .. --results results-261 --engine kulak-tdt fleurs-tr-400   # #259's harness
python -m asrbench.report_181 --work .. --results results-261 --probe $PROBE \
  --engines whisper-turbo,nemotron-3-5-streaming-1120ms,qwen3-asr-0-6b,kulak-tdt fleurs-tr-400
python -m asrbench.report_261 --work .. --ratings $REPO/app/src/main/java/app/marmalade/stt/install/EngineRatings.kt \
  --extra tr:kulak-tdt --json 2026-12-full-rerun.json [--drop-brackets]
$LID_VENV/bin/python -m asrbench.report_261_detect label --work ..
python -m asrbench.report_261_detect table --work ..
$LID_VENV/bin/python -m asrbench.report_204 label --work .. --results results-261-pl
python -m asrbench.report_204 table --work .. --results results-261-pl --kind c \
  --runs cohere-transcribe-2-nano cohere-transcribe-2-nano/@auto@noagc@softagc      # and --kind v
```

Raw data: `2026-12-full-rerun.json` (every cell per set with its interval, the flips, the pairings and the verdicts).
