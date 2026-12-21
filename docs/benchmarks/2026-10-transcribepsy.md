# TranscribePsy-250M-EU vs Parakeet Ultra, Parakeet 110M and Canary 180M Flash, October 2026 (#102)

GitHub #6 asked whether Tether's TranscribePsy-250M (a pruned and distilled Parakeet v3, 254M parameters) is worth
offering as a lighter engine. The ethics review passes (`docs/model-reviews/transcribepsy-250m.md`). This run puts it
on the host harness (`tools/asr-bench`: the app's session pipeline, VAD and sherpa-onnx build) against the three
engines it would sit beside. Every table's numbers come from `python -m asrbench.report_102`, which also wrote
`2026-10-transcribepsy.json` next to this file: per-engine, per-set statistics, every paired difference and the
pooled figures.

## Recommendation

**Don't offer it.** It is about half of Ultra's decode cost and about two thirds of its memory (0.64× lean, 0.71×
with ONNX Runtime's arena), but it is clearly less accurate than Ultra in almost every language. Where it would be the only lighter option, a phone too small for
Ultra, the app's current answer (Ultra, run lean) is still the better transcriber; nothing in this run shows a
language where TranscribePsy beats every engine the app already offers.

| Where | What it would replace | Result |
|---|---|---|
| English | 110M (the lighter English engine) | **Ties 110M** on LibriSpeech and AMI, worse on FLEURS-en, at about **2×** 110M's decode time and 1.8× its memory. No reason to offer it |
| es / de / fr | Canary 180M Flash (the lighter engine there) | **Worse than Canary** on FLEURS de/fr (+2.5–2.7), tied on es and VoxPopuli; Canary is smaller (207 vs 285 MB) |
| The other 21 European languages | nothing lighter today: Ultra | **+3.1 WER points pooled** over 13 test sets (18.1 vs 15.0, about 20 % more errors); worse in it/pt/pl/nl/sv (+2–5), much worse in Ukrainian (+14) and Russian (+8); tied in cs/fi/ro/hu; better only in Greek, where both are broken (see below) |

If the head or Max still wants a "lite" engine for phones below Ultra's budget in the non-Canary languages, the
adapter encoder alone would be the package (285 MB of int8 files; English would stay on 110M, so the app would not
need the trunk encoder). This run doesn't measure a phone, so how many phones fall into that gap is unknown; the
6a check was dropped (head, 2026-10-23: host ratios suffice).

## What was measured

- **Engines.** `transcribepsy-250m-eu`: the adapter encoder ("TP" below), Tether's path for every language but
  English. `transcribepsy-250m-eu-en`: the bare trunk ("TP-en"), Tether's English path; the two share one decoder
  and joiner. `transcribepsy-250m-eu-sub`: the 8-language variant ("Sub"), one encoder, no adapters. All three are
  int8 files from `tools/transcribepsy/export.py` (encoder QUInt8, decoder QInt8, joiner QInt8 per channel; see
  "The int8 joiner"), against the app's int8 Parakeet Ultra, Parakeet TDT_CTC 110M and Canary 180M Flash (Canary with
  the set's language hint, as the app does).
- **Sets.** English: LibriSpeech test-clean / test-other, AMI headset (200 each), FLEURS-en (200). Canary's other
  languages: FLEURS es/de/fr (50 each) and VoxPopuli es/de/fr (100). The rest: FLEURS it/pt and ten new FLEURS sets
  (pl, nl, sv, cs, uk, ru, fi, ro, el, hu; 100 each, `prepare_data.py`) plus VoxPopuli it. FLEURS is not in
  TranscribePsy's training data. VoxPopuli, AMI and LibriSpeech *train* splits are, as they are in Parakeet v3's;
  these are their test splits. Common Voice, the set where Tether's card shows its largest leads, isn't in the
  harness (account-gated, see `tools/asr-bench/README.md`).
- **Scoring.** Normalised WER as `score.py` (Whisper's normaliser: case, punctuation and number formats don't count);
  "±" is a 95 % bootstrap half-width. Differences are paired bootstraps over the same utterances
  (`paired.py --base-engine`, 2000 resamples); **bold** where the interval excludes 0.
- **Host:** Intel Core i7-8750H (6 cores, 12 threads, shared with other work), CPU only, at nice 10, 2 jobs × 3 threads for the
  WER runs, then the speed and memory probes alone (not the usual Ryzen benchmark host). The run was paused
  twice by a memory guard when other sessions' Gradle builds took the RAM; paused processes resume where they
  stopped, so no result is affected.

The export is faithful: TP-en's English matches Tether's own Open ASR Leaderboard numbers (LibriSpeech clean 1.97
here vs 2.48 on the card, other 6.21 vs 5.81, AMI 11.7 vs 13.9; different subsets and pipelines), and int8 costs
little against our fp32 export (TP, paired: ls-other +0.06, FLEURS-de +0.25, FLEURS-pl +0.32, all within noise).

## English

| Set | n | TP (adapters) | TP-en (trunk) | Sub | Ultra | 110M | Canary |
|---|---|---|---|---|---|---|---|
| LibriSpeech clean | 200 | 2.43 ±0.67 | 1.97 ±0.56 | 1.87 ±0.52 | **1.48** ±0.43 | 1.85 ±0.56 | 6.15 ±6.94 (one loop) |
| LibriSpeech other | 200 | 8.50 ±1.60 | 6.21 ±1.26 | 5.32 ±1.04 | **4.64** ±0.96 | 5.38 ±1.01 | **4.61** ±1.12 |
| AMI headset | 200 | 23.53 ±3.70 | 11.69 ±1.84 | 10.85 ±1.82 | **8.77** ±1.56 | 12.22 ±1.98 | 17.19 ±7.09 (one loop) |
| FLEURS-en | 200 | 9.41 ±1.45 | 10.04 ±1.39 | 9.41 ±1.46 | **6.84** ±1.27 | 8.54 ±1.42 | 9.33 ±2.87 (one loop) |

| Set | TP-en − Ultra | TP-en − 110M | TP − TP-en |
|---|---|---|---|
| LibriSpeech clean | **+0.49** (+0.05 … +0.93) | +0.12 (−0.33 … +0.57) | +0.46 (+0.00 … +0.97) |
| LibriSpeech other | **+1.58** (+0.65 … +2.58) | +0.83 (−0.10 … +1.90) | **+2.29** (+1.20 … +3.55) |
| AMI headset | **+2.92** (+1.74 … +4.32) | −0.53 (−1.86 … +0.80) | **+11.84** (+8.86 … +15.21) |
| FLEURS-en | **+3.21** (+2.37 … +4.10) | **+1.50** (+0.55 … +2.39) | −0.63 (−1.44 … +0.14) |

- **English needs the trunk.** Through the adapter encoder, AMI is twice as bad (23.5 vs 11.7): spontaneous English
  breaks the adapters, as Tether's "route deliberately" warns. One encoder can't serve both, so an app integration
  would need the trunk too, or (better) leave English to 110M.
- **TP-en is no better than 110M** anywhere and worse on FLEURS-en; 110M is the smaller, faster model (below).
- Canary's LibriSpeech clean, AMI and FLEURS-en lines each carry one repetition loop (`runaway` in the JSON), its
  known failure mode; the app doesn't use Canary for English.

## Canary's other languages

| Set | n | TP | Sub | Ultra | Canary | TP − Ultra | TP − Canary |
|---|---|---|---|---|---|---|---|
| FLEURS es | 50 | 6.11 ±1.74 | 6.28 ±1.99 | **3.68** ±1.69 | 7.78 ±2.96 | **+2.43** (+0.75 … +4.09) | −1.67 (−4.49 … +0.63) |
| FLEURS de | 50 | 11.08 ±2.53 | 10.41 ±2.57 | **6.21** ±2.02 | 8.40 ±2.65 | **+4.87** (+3.20 … +6.51) | **+2.69** (+0.69 … +4.63) |
| FLEURS fr | 50 | 14.02 ±4.50 | 14.41 ±3.97 | **8.17** ±3.55 | 11.56 ±4.03 | **+5.86** (+3.49 … +8.42) | **+2.47** (+0.23 … +4.76) |
| VoxPopuli es | 100 | 8.97 ±3.47 | 7.20 ±2.23 | **6.43** ±2.04 | 8.23 ±3.11 | +2.55 (+0.00 … +5.92) | +0.74 (−2.22 … +4.05) |
| VoxPopuli de | 100 | 15.15 ±4.46 | 11.71 ±2.59 | **9.91** ±1.85 | 13.18 ±2.48 | **+5.24** (+1.41 … +10.23) | +1.97 (−2.48 … +7.29) |
| VoxPopuli fr | 100 | 11.53 ±3.78 | 9.14 ±2.57 | **8.31** ±2.40 | 9.06 ±2.45 | **+3.22** (+0.84 … +6.39) | +2.47 (−0.15 … +5.55) |

This agrees with the head's desk comparison from the cards: for Canary's languages Canary is the better small
engine, and Ultra the better one overall.

## The other European languages

| Set | n | TP | Ultra | TP − Ultra |
|---|---|---|---|---|
| FLEURS it | 100 | 6.91 ±1.49 | **4.20** ±1.43 | **+2.71** (+1.46 … +4.00) |
| FLEURS pt (Brazil) | 100 | 10.52 ±2.64 | **6.31** ±2.37 | **+4.21** (+2.97 … +5.57) |
| VoxPopuli it | 100 | 18.14 ±4.26 | **16.17** ±3.91 | **+1.97** (+0.75 … +3.32) |
| FLEURS pl | 100 | 15.50 ±2.59 | **10.37** ±2.09 | **+5.13** (+3.37 … +6.93) |
| FLEURS nl | 100 | 14.46 ±2.61 | **10.78** ±1.97 | **+3.68** (+2.08 … +5.35) |
| FLEURS sv | 100 | 20.52 ±3.01 | **18.47** ±2.86 | **+2.06** (+0.45 … +3.68) |
| FLEURS cs | 100 | 19.69 ±3.21 | 18.82 ±3.09 | +0.88 (−1.72 … +3.25) |
| FLEURS uk | 100 | 22.82 ±2.67 | **8.84** ±2.03 | **+13.97** (+11.87 … +16.05) |
| FLEURS ru | 100 | 17.81 ±3.03 | **9.48** ±2.46 | **+8.33** (+6.72 … +9.89) |
| FLEURS fi | 100 | 16.73 ±3.25 | 16.35 ±3.43 | +0.38 (−1.32 … +1.96) |
| FLEURS ro | 100 | 17.02 ±2.47 | 16.77 ±2.30 | +0.25 (−1.38 … +2.04) |
| FLEURS el | 100 | **35.24** ±3.60 | 38.04 ±3.22 | **−2.81** (−5.31 … −0.09) |
| FLEURS hu | 100 | 22.36 ±3.50 | 22.47 ±3.46 | −0.10 (−2.26 … +2.05) |
| **Pooled (13 sets)** | 1300 | **18.09** | **15.03** | +3.06 |

- **Ukrainian and Russian are where it loses most.** Its Ukrainian drifts into Russian spellings ("можливость",
  "сяєво") and drops sounds; Tether's own Common Voice numbers also put Ukrainian among its weakest (41.7).
- **Greek is broken for both.** Parakeet v3's tokenizer lacks the final sigma (ς), so both models write `<unk>`
  (Ultra in 82 of 100 FLEURS-el clips, TranscribePsy in 83). TranscribePsy's small lead there is a lead between two
  unusable results. `<unk>` also turns up for rarer characters elsewhere: FLEURS-uk 9 clips (Ultra) / 8 (TP), ru 10 /
  10, pl 1 / 7 (e.g. "туалет<unk> мендозу"). ~~The app shows that `<unk>` to users today (nothing strips it)~~
  Corrected in #105: `:textproc` has removed `<unk>` since #60, and it was ς, not "most Greek letters", that the
  vocabulary lacks (it has every other modern Greek letter but ϋ, ΐ and ΰ); Ultra now reads it as ς
  (`docs/benchmarks/2026-10-unk-greek.md`).
- **EU-sub doesn't change the answer.** On its eight languages it is a little better than TP where the two differ
  (English, VoxPopuli, Polish −1.8) and worse on Portuguese (+4.4), and still behind Ultra on every set
  (FLEURS: es +2.6, de +4.2, fr +6.2, it +2.8, pt +8.6, pl +3.3, nl +3.9). Its one advantage is one encoder for all
  eight. Full table in the JSON.

## Speed and memory (i7-8750H host)

Decode time per utterance, median of 5 pieces × 3 repeats of real LibriSpeech speech (`decode_speed.py`; features
+ model, ms). Ultra and TP took turns piece by piece in one process, so their ratio is fair; 110M and Canary ran in
their own processes on the shared host.

| Engine | 2 threads: 5 / 10 / 20 s | 4 threads: 5 / 10 / 20 s | Host RTF, 20 s, 2 threads | vs Ultra |
|---|---|---|---|---|
| Parakeet Ultra | 620 / 1152 / 2456 | 500 / 870 / 1706 | 0.12 | 1.0 |
| **TranscribePsy (adapters)** | 332 / 628 / 1274 | 310 / 538 / 971 | 0.064 | **0.52–0.62** |
| Parakeet 110M | 167 / 326 / 651 | 165 / 282 / 550 | 0.033 | 0.27–0.33 |
| Canary 180M Flash | 715 / 1843 / 5699 | 633 / 1402 / 4130 | 0.28 | 1.2–2.4 |

Memory for one 27 s utterance (the longest the app decodes at once), 2 threads, in a fresh process (`memory.py`:
resident after load and peak, minus the process's baseline). "Lean" is ONNX Runtime's arena off, as the app runs an
engine on a phone it fits only that way (`--no-arena`, #47), so it is the column for small phones:

| Engine | int8 files | Load | Peak, arena on | Peak, lean |
|---|---|---|---|---|
| Parakeet Ultra | 671 MB | 811 MB | 1380 MB | 1073 MB |
| **TranscribePsy** (one encoder) | 285 MB | 407 MB | **984 MB** (0.71×) | **690 MB** (0.64×) |
| Parakeet 110M | 137 MB | 217 MB | 557 MB | 403 MB |
| Canary 180M Flash | 207 MB | 322 MB | 730 MB | 515 MB |

Phones: speed ratios carried over from the host in earlier runs ("ratios hold, absolutes don't"), so on a phone
expect TranscribePsy at roughly 0.55–0.6× Ultra's decode time. Canary's ratio matches September's host run (RTF
0.070 against Ultra's ≈0.033, `2026-09-host-wer.md`).

## The int8 joiner

With Ultra's quantisation recipe (k2-fsa's v3 export: QUInt8 encoder, **per-tensor** QInt8 decoder and joiner),
TranscribePsy drops runs of words ("IT WAS SIMPLE ENOUGH SONLY HAN BITL YOUR CLEVERNESS", where NeMo and our fp32
ONNX give the full sentence). Swapping one file at a time on LibriSpeech clean (30 clips, no VAD; TP-en):

| Files | WER |
|---|---|
| all int8, per-tensor joiner (Ultra's recipe) | 42.2 |
| fp32 encoder, int8 decoder + per-tensor joiner | 39.5 |
| fp32 encoder + decoder, int8 per-tensor joiner | 39.9 |
| int8 encoder + decoder, fp32 joiner | 2.2 |
| **int8 encoder + decoder, per-channel int8 joiner (used here)** | **2.2** |

These came from `run.py --direct --model-dir <variant> --variant <tag> --limit 30 ls-clean` on hand-assembled
model directories (scratch, not kept). So the joiner alone is sensitive. A likely cause is that the TDT joiner's 5 duration outputs share one weight scale
with its 8193 token outputs. Every TranscribePsy number above uses the per-channel joiner (6.2 MB, 47 KB more than
per-tensor). Ultra's per-tensor joiner doesn't fail like this, but its int8 export does cost it 0.3–1.4 points
against fp32 (#25, `2026-09-host-wer.md`), so a per-channel joiner for Ultra is worth one paired run (a follow-up,
not done here).

## Reproduce

```sh
VENV=$SCRATCH/venv-nemo tools/parakeet-ultra/setup.sh
$SCRATCH/venv-nemo/bin/python tools/transcribepsy/export.py --work $SCRATCH/transcribepsy               # out/, out-en/
$SCRATCH/venv-nemo/bin/python tools/transcribepsy/export.py --work $SCRATCH/transcribepsy-sub --model eu-sub   # out-sub/
# copy each output's int8 files to $WORK/models/transcribepsy-250m-eu{,-en,-sub}/, then:
cd $WORK/harness-102
../venv/bin/python -m asrbench.prepare_data --work .. fleurs-pl fleurs-nl fleurs-sv fleurs-cs fleurs-uk fleurs-ru fleurs-fi fleurs-ro fleurs-el fleurs-hu
WORK=$WORK RESULTS=results-102 PARALLEL=2 THREADS=3 NICE=10 SUB=1 TP_FP32=<fp32 dir> ./run_102.sh
../venv/bin/python -m asrbench.report_102 --work .. --results results-102 --json 2026-10-transcribepsy.json
../venv/bin/python -m asrbench.memory --work .. --engine transcribepsy-250m-eu [--no-arena]   # one engine per call
```

Two export runs gave byte-identical encoders and decoder. The harness venv on this host was built from the
repo's current sherpa patch set (`fc9518ca…`); the Ryzen host's shared venv carries an older set (`8987babe…`). The
patches touch Whisper, cancellation and session creation, not NeMo transducer decoding.
