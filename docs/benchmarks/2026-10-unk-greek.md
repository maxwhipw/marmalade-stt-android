# `<unk>` in the engines' text, and Greek routing, October 2026 (#105)

#102 reported that Parakeet Ultra writes sherpa-onnx's `<unk>` in 82 of 100 FLEURS-el clips and that "nothing
strips it". This run checks what reaches the user, measures Greek as the app now writes it, and settles which
engine Greek speakers get on a phone too small for Canary 1B v2 (#112). Nothing new was decoded except Whisper
turbo on FLEURS-el (on auto-detect, as the app runs it, and hinted); the rest re-reads #109's and #112's runs, all
on a Ryzen AI Max+ 395 (exact int8 kernels, AVX-512 VNNI; #104). Tables from `python -m asrbench.report_105`
(`tools/asr-bench`).

## Result

- **`<unk>` never reached the user.** `:textproc` has removed it from Finals and partials since #60 (stage 1,
  `TextPipeline.normalize`); #102's "nothing strips it" was wrong. Two things were still wrong with it, both fixed:
  - **Ultra's Greek `<unk>` is the final sigma.** Parakeet v3's vocabulary, which Ultra keeps, has every modern
    Greek letter but ς (and the rare ϋ, ΐ, ΰ), the same gap as Canary 1B v2's (#112), not "most Greek letters"
    (#102). 251 of its 253 Greek `<unk>` end a word (one of them before a second `<unk>`). Ultra now gets #112's rule (`unkIsFinalSigma`): FLEURS-el
    38.2 → **29.8**. Like Canary, it also drops some sigmas unmarked ("συνθήκε").
  - **Between two letters, `<unk>` was a quote or a dash that took the space with it** (Ultra in Ukrainian and
    Russian: "означає<unk>цивільний<unk>," for «цивільний», "название<unk>Операция"). Deleting it merged the
    two words. It now becomes a space, outside Chinese and Japanese text. Better or the same on every set it
    occurs in; the one mid-word case seen, a missing ё ("З<unk>й"), is wrong either way.
- **Canary's prompt tokens could leak.** sherpa-onnx writes out any token Canary emits, special ones included:
  #109's Canary 1B v2 runs on sherpa v1.13.8 had `<|startofcontext|>`, `<|el|>` and the like in 70 of 4,300 clips.
  None in the 8,950 clips since patch 0009 (#111), but `:textproc` now strips `<|…|>` for Canary as it did for
  Qwen3-ASR (#57).
- **Greek on a phone too small for Canary 1B v2: Ultra, as before** (`LIGHTER_FOR_PHONE`). Whisper turbo is the
  most accurate engine in Greek (16.3 on auto-detect; Canary 1B v2 with ς, 19.2, is a tie with it), and Ultra with
  ς is clearly worse (29.8). But turbo costs 9.79× Ultra and peaks at 2.27 GB (`SpeedBudget.REFERENCE`): on every
  phone too slow for Canary 1B v2 (3.97×) it is far over the speed budget too, running at or behind real time
  (RTF 0.77 on a Pixel 8a, #31), and every phone too small for Canary's lean 1.94 GB is too small for it. So no
  phone that can't take Canary 1B v2 takes turbo comfortably; it stays the user's choice. Its Greek score is
  not in `EngineQuality.SCORES` (#112 left turbo out of the European rows): with it, the margin rule would make
  turbo the "may be slow" pick for Greek on a phone where Ultra fell behind real time, at ten times Ultra's cost.
  For #103's ranking to weigh.
- **Ukrainian and Russian need no change.** `<unk>` in 8 and 11 of Ultra's 100 clips (13 and 12 tokens: dashes,
  quotes, brackets, ё). WER with the app's handling 8.4 and 9.6, Ultra still the most accurate there (Canary 1B
  v2 14.4 and 10.9).
- **Turbo doesn't need a Greek hint:** 16.3 on auto-detect against 15.8 hinted, one clip written in another
  language; inside the noise.

## Greek

FLEURS-el test, 100 clips, through the harness's session pipeline; WER as `score.py` (Whisper's
BasicTextNormalizer), `<unk>` handled as the app does. Paired against Whisper turbo on auto-detect, 95 %
bootstrap interval (`paired.py`).

| FLEURS-el, 100 clips | WER | − turbo auto-detect (95 %) | Worse / better clips | No Greek letter |
|---|---|---|---|---|
| Whisper turbo, auto-detect (the app) | 16.3 |  | 0 / 0 | 1 |
| Whisper turbo, hint el | 15.8 | -0.5 (-1.6 … +0.0) | 0 / 1 | 0 |
| Whisper turbo, hint el (#109's run) | 15.8 | -0.5 (-1.6 … +0.0) | 0 / 1 | 0 |
| Canary 1B v2 (shipped), with ς | 19.2 | +2.9 (-0.2 … +5.9) | 44 / 30 | 0 |
| Canary 1B v2 (shipped), without | 28.3 | +12.0 (+8.8 … +14.9) | 74 / 12 | 0 |
| Parakeet Ultra, with ς | 29.8 | +13.6 (+10.8 … +16.5) | 84 / 7 | 1 |
| Parakeet Ultra, without | 38.2 | +22.0 (+18.7 … +25.2) | 93 / 4 | 1 |

"Without" is what the app wrote before (#112 for Canary, this issue for Ultra): `<unk>` deleted. The hinted turbo
run reproduces #109's text exactly. Ultra's "no Greek letter" clip is an empty Final.

Phone classes (`EngineRecommender.recommend`, `SpeedBudget.REFERENCE`, RAM within 40 %):

| Phone | Canary 1B v2 | Whisper turbo | Ultra | Gets |
|---|---|---|---|---|
| 8 GB, a Pixel 8a's speed or faster | fits (3.97 ≤ 4.46) | over budget (9.79) | fits | Canary 1B v2 |
| 6 GB, under about 1.3× a Pixel 8a | lean only, over budget (5.8) | over budget; fits memory from 5.5 GB as reported | fits | Ultra |
| 8 GB, slower than about 0.9× a Pixel 8a | over budget | further over budget | fits | Ultra |
| under about 4.7 GB | doesn't fit | doesn't fit (needs 5.5 GB) | fits (lean from 2.9 GB) | Ultra |

## `<unk>` per engine

| Engine | Set | Clips with `<unk>` | `<unk>` | Word-final Greek (ς) | WER, `<unk>` stripped |
|---|---|---|---|---|---|
| parakeet-ultra | fleurs-el | 84 | 253 | 251 | 29.8 |
| parakeet-ultra | fleurs-uk | 8 | 13 | 0 | 8.4 |
| parakeet-ultra | fleurs-ru | 11 | 12 | 0 | 9.6 |
| canary-1b-v2 | fleurs-el | 60 | 262 | 262 | 19.2 |
| canary-1b-v2 | fleurs-uk | 1 | 1 | 0 | 14.4 |
| canary-1b-v2 | fleurs-ru | 3 | 3 | 0 | 10.9 |

"WER, `<unk>` stripped" is the app's text: Greek with ς, a space between two letters. Whisper turbo and Qwen3-ASR
(byte-level vocabularies) never write `<unk>`. Elsewhere in the recorded runs it turns up for Parakeet ja (14,
#60) and the English candidates Bark and Fluid (#107, #110).

## `<unk>` between two letters

| Engine | Set | `<unk>` between letters | WER, deleted | WER, a space |
|---|---|---|---|---|
| parakeet-ultra | fleurs-el | 1 | 29.85 | 29.85 |
| parakeet-ultra | fleurs-et | 2 | 20.69 | 20.69 |
| parakeet-ultra | fleurs-hu | 1 | 22.15 | 22.15 |
| parakeet-ultra | fleurs-mt | 7 | 32.03 | 31.94 |
| parakeet-ultra | fleurs-ru | 2 | 9.68 | 9.63 |
| parakeet-ultra | fleurs-uk | 3 | 8.69 | 8.43 |

Canary 1B v2 has none on these sets. Across every recorded run of the harness (the English candidates Fluid Speech
Mini and Bark included), a space was better in 13 of the 14 runs where the two differ, and worse once by 0.02
points (Bark 3.0 Pro, FLEURS-en).

## Canary's special tokens

| Canary 1B v2 run | Clips | With a `<|…|>` token |
|---|---|---|
| #109, sherpa v1.13.8 (before patch 0009) | 4300 | 70 |
| #109 @nemopos and #112 (patch 0009, the app's) | 8950 | 0 |

## The app's text path

`app/src/test/resources/unk/fleurs-finals.tsv` holds every Final with `<unk>` from the Ultra and Canary 1B v2 runs
above (167). `UnkCleanupTest` runs them through the transcriber's `offlineEngineText` and `TextPipeline` as Finals
and as partials: no `<unk>` or `<|` survives, no doubled or stray spaces, and every ς the transcriber restores
(251 + 262) reaches the text, which it wouldn't if the cleanup ran first.

## Reproduce

```bash
# From a copy of tools/asr-bench one level under $WORK (the manifests' audio paths are relative).
cd $WORK/harness
python -m asrbench.run --work .. --results results-105 --engine whisper-turbo --auto fleurs-el
python -m asrbench.run --work .. --results results-105 --engine whisper-turbo --hint el fleurs-el
python -m asrbench.report_105 --work ..
```
