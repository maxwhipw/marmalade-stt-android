# Whisper turbo's sentence loops past the loop guard (#177, 2026-11-13)

**Question.** In #175, Whisper Large v3 Turbo wrote one Turkish FLEURS sentence ("Kayak rotasını
yürüyüş rotasının bir benzeri olarak düşünün.") eleven times and a bit, to its 224-token limit, with the
loop guard on. Why didn't the guard stop it, and what is the smallest fix?

**Answer.** Each copy of the sentence is 20 turbo tokens, and the guard (sherpa patch 0007, #104) looked
only for repeated blocks of 1 to 16 tokens. Turbo repeats whole sentences of up to 74 tokens. The guard
now takes blocks of any length, still at least 4 copies over at least 24 tokens. The clip now decodes
once: 20 tokens instead of 224, 2.5 s instead of 6.9 s on the benchmark host. On 14,516 distinct saved
turbo Finals the longer blocks stop 36 more decodes, and all 36 are loops. In a paired run of 38 sets
(3,206 clips: FLEURS in the 23 languages the app hints turbo for, plus #104's and #77's loop sets),
the only texts that changed were 17 runaways the guard now stops; no Final lost a word.

A Turkish token budget (as #54 gave Hindi) would not have fixed the text: the decode would still stop
partway through the repeats, with 2 or 3 copies and no loop flag, so `Phantoms.cutRestart` wouldn't run.
Turkish gets no budget.

Everything below is greedy decoding of the app's int8 turbo files through the host harness
(`tools/asr-bench`: Silero, the 0.6 s pre-roll, the AGC stand-in, `tail_paddings` 1000, the app's hints
and token budgets, 2 threads) on the benchmark host (AMD Ryzen AI Max+ 395, AVX-512 VNNI).

## The runaway

FLEURS tr_tr test `9877595235399869111` (set `fleurs-tr-400`, not in the 100 clips of `fleurs-tr`;
one-clip set `repro177-tr`), Turkish hint: one VAD segment of 3.66 s.

| Build | Tokens | Loop flag | Decode | Text |
|---|---|---|---|---|
| patch 0007 as of #104 (blocks up to 16) | 224 of 224 | no | 6.9 s | the sentence 11 times, then "Kayak rotas" (682 characters) |
| blocks of any length | 20 | yes | 2.5 s | "Kayak rotasını yürüyüş rotasının bir benzeri olarak düşünün." |

The guard stops after the fourth copy (token 81) and keeps the first; the fourth copy's first token
("Kayak", with the space the first copy lacks) is the restart that `Phantoms.cutRestart` trims, as on
every decode the guard stopped (#77).

## How often turbo repeats long blocks: a token scan

`python -m asrbench.loop_guard` re-encodes every distinct Final saved from Whisper turbo runs on the
host (14,516 from the benchmarks kept on it, every language and setting tried, including runs with the
encoder window cut short) with turbo's BPE, and replays the guard after every token, as the decoder runs it. Saved
Finals from runs with the guard on had already been stopped by the old rule. The old rule stops 94 of
them; with no longest block, 36 more stop (or stop earlier):

| Block (tokens) | 18 | 19 | 20 | 21 | 23 | 26 | 27 | 28 | 30 | 31 | 35 | 36 | 37 | 42 | 47 | 48 | 51 | 74 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Finals | 6 | 4 | 4 | 3 | 2 | 2 | 1 | 1 | 3 | 1 | 2 | 1 | 1 | 1 | 1 | 1 | 1 | 1 |

All 36 are loops: a sentence written over and over (Spanish, French, German, English, Japanese, Chinese,
Croatian, Italian and this Turkish one), or garbage repeating in languages turbo can't write (Amharic,
Bengali, Gujarati, Nepali; one Hindi decode cut by a 10 s cap). Most come from #46's runs with the
encoder window cut to 100 or 300 frames, where turbo loops far more. A longest block of 32 would have
missed 9 of the 36 (blocks of 35 to 74 tokens). So the limit went rather than moving: a longer block
needs the same 4 copies, and a sentence said four times over word for word is rarer in real speech than
the short repeats #104 already checked ("No, no, no, no"). The check stays
cheap: at most n / 4 block lengths per token.

## Before and after, paired

The same harness runs with two builds that differ only in patch 0007 (`report_177.py`); the old build is
the repo's patch set before this change. Texts the guard didn't stop are identical between the two
builds, so the paired difference is the runaways alone.

| Run | Clips | Changed | Guard stops (before → after) | Runaways | Decode s, sum (longest) | Error rate | Δ (95 %) |
|---|---|---|---|---|---|---|---|
| ami-ihm@wtail300 | 200 | 0 | 1 → 1 | 17 → 17 | 325 (4.4) → 327 (4.0) | WER 21.49 → 21.49 | +0.00 (+0.00 … +0.00) |
| fleurs-ar | 100 | 0 | 0 → 0 | 0 → 0 | 577 (13.7) → 580 (13.8) | WER 9.89 → 9.89 | +0.00 (+0.00 … +0.00) |
| fleurs-de | 50 | 0 | 0 → 0 | 0 → 0 | 290 (14.5) → 289 (14.4) | WER 5.37 → 5.37 | +0.00 (+0.00 … +0.00) |
| fleurs-en | 200 | 0 | 0 → 0 | 0 → 0 | 854 (10.0) → 854 (9.9) | WER 6.68 → 6.68 | +0.00 (+0.00 … +0.00) |
| fleurs-es | 50 | 0 | 0 → 0 | 0 → 0 | 250 (10.5) → 246 (10.3) | WER 3.10 → 3.10 | +0.00 (+0.00 … +0.00) |
| fleurs-es@wtail100 | 50 | 4 | 1 → 5 | 9 → 5 | 218 (16.3) → 190 (9.3) | WER 43.01 → 11.72 | -31.30 (-70.61 … -4.29) |
| fleurs-fr | 50 | 0 | 0 → 0 | 0 → 0 | 255 (12.3) → 253 (12.3) | WER 8.86 → 8.86 | +0.00 (+0.00 … +0.00) |
| fleurs-fr@wtail100 | 50 | 5 | 2 → 7 | 11 → 6 | 228 (16.5) → 194 (11.1) | WER 67.95 → 20.18 | -47.77 (-98.12 … -9.20) |
| fleurs-gu | 50 | 0 | 2 → 2 | 0 → 0 | 1614 (56.9) → 1617 (57.3) | WER 35.98 → 35.98 | +0.00 (+0.00 … +0.00) |
| fleurs-he | 200 | 0 | 0 → 0 | 1 → 1 | 1103 (16.4) → 1120 (17.1) | WER 29.52 → 29.52 | +0.00 (+0.00 … +0.00) |
| fleurs-hi | 100 | 0 | 0 → 0 | 0 → 0 | 1171 (27.8) → 1173 (27.8) | WER 30.84 → 30.84 | +0.00 (+0.00 … +0.00) |
| fleurs-it | 100 | 0 | 0 → 0 | 0 → 0 | 622 (16.6) → 624 (16.5) | WER 4.16 → 4.16 | +0.00 (+0.00 … +0.00) |
| fleurs-ja | 200 | 0 | 1 → 1 | 0 → 0 | 1165 (13.3) → 1159 (13.3) | CER 6.17 → 6.17 | +0.00 (+0.00 … +0.00) |
| fleurs-kn | 50 | 0 | 2 → 2 | 0 → 0 | 1099 (52.2) → 1119 (53.4) | WER 29.75 → 29.75 | +0.00 (+0.00 … +0.00) |
| fleurs-ko | 100 | 0 | 0 → 0 | 0 → 0 | 526 (13.2) → 516 (13.3) | CER 4.31 → 4.31 | +0.00 (+0.00 … +0.00) |
| fleurs-mr | 50 | 0 | 0 → 0 | 0 → 0 | 650 (31.9) → 650 (32.0) | WER 39.71 → 39.71 | +0.00 (+0.00 … +0.00) |
| fleurs-nb | 100 | 0 | 0 → 0 | 0 → 0 | 533 (11.6) → 535 (11.6) | WER 9.01 → 9.01 | +0.00 (+0.00 … +0.00) |
| fleurs-nl | 100 | 0 | 0 → 0 | 0 → 0 | 494 (14.7) → 494 (14.7) | WER 8.47 → 8.47 | +0.00 (+0.00 … +0.00) |
| fleurs-pl | 100 | 0 | 0 → 0 | 0 → 0 | 517 (11.1) → 518 (11.1) | WER 8.64 → 8.64 | +0.00 (+0.00 … +0.00) |
| fleurs-pt | 100 | 0 | 0 → 0 | 0 → 0 | 513 (13.2) → 514 (13.3) | WER 6.14 → 6.14 | +0.00 (+0.00 … +0.00) |
| fleurs-ru | 100 | 0 | 0 → 0 | 0 → 0 | 591 (13.7) → 590 (14.0) | WER 8.83 → 8.83 | +0.00 (+0.00 … +0.00) |
| fleurs-ta@hint-ta | 50 | 0 | 2 → 2 | 0 → 0 | 601 (24.0) → 600 (23.9) | WER 34.53 → 34.53 | +0.00 (+0.00 … +0.00) |
| fleurs-te | 50 | 0 | 2 → 2 | 0 → 0 | 1032 (44.5) → 1033 (45.1) | WER 35.38 → 35.38 | +0.00 (+0.00 … +0.00) |
| fleurs-tr-400 | 400 | 1 | 1 → 2 | 1 → 0 | 2129 (17.8) → 2113 (15.5) | WER 8.31 → 7.15 | -1.15 (-3.54 … +0.00) |
| fleurs-ur | 50 | 0 | 0 → 0 | 0 → 0 | 382 (17.9) → 383 (18.2) | WER 28.85 → 28.85 | +0.00 (+0.00 … +0.00) |
| fleurs-vi | 100 | 0 | 0 → 0 | 0 → 0 | 674 (15.0) → 673 (15.5) | WER 10.19 → 10.19 | +0.00 (+0.00 … +0.00) |
| fleurs-zh | 100 | 0 | 0 → 0 | 0 → 0 | 521 (12.6) → 522 (13.1) | CER 9.98 → 9.98 | +0.00 (+0.00 … +0.00) |
| fleurs-zh@wtail100 | 100 | 5 | 4 → 9 | 12 → 9 | 385 (17.9) → 392 (12.6) | CER 30.49 → 15.26 | -15.23 (-31.41 … -3.51) |
| ls-clean | 200 | 0 | 0 → 0 | 1 → 1 | 748 (13.4) → 747 (13.0) | WER 1.82 → 1.82 | +0.00 (+0.00 … +0.00) |
| noise-short@direct@hint-hi | 21 | 0 | 3 → 3 | 0 → 0 | 39 (4.6) → 27 (2.3) | (no reference text) | |
| repro177-tr | 1 | 1 | 0 → 1 | 1 → 0 | 7 (6.9) → 3 (2.5) | WER 1025.00 → 0.00 | -1025.00 (-1025.00 … -1025.00) |
| repro77-hi | 2 | 0 | 0 → 0 | 0 → 0 | 32 (18.5) → 33 (18.7) | WER 43.10 → 43.10 | +0.00 (+0.00 … +0.00) |
| repro77-hiburst | 6 | 0 | 0 → 0 | 0 → 0 | 66 (13.4) → 66 (13.6) | WER 44.25 → 44.25 | +0.00 (+0.00 … +0.00) |
| repro77-hirev | 12 | 0 | 0 → 0 | 0 → 0 | 123 (10.6) → 123 (10.5) | WER 58.33 → 58.33 | +0.00 (+0.00 … +0.00) |
| repro77-hitail | 7 | 0 | 0 → 0 | 0 → 0 | 70 (10.1) → 70 (10.0) | WER 42.86 → 42.86 | +0.00 (+0.00 … +0.00) |
| repro77-hr@auto | 2 | 1 | 0 → 1 | 1 → 0 | 20 (14.4) → 19 (12.5) | WER 253.85 → 7.69 | -246.15 (-505.26 … +0.00) |
| repro77-ja | 4 | 0 | 0 → 0 | 1 → 1 | 15 (7.4) → 15 (7.5) | CER 2.86 → 2.86 | +0.00 (+0.00 … +0.00) |
| repro77-jaf | 1 | 0 | 1 → 1 | 0 → 0 | 3 (3.4) → 3 (3.4) | CER 2.86 → 2.86 | +0.00 (+0.00 … +0.00) |

38 runs, 3,206 clips per build: 17 texts changed, every one a runaway the new guard stopped (17 more
stops: 22 → 39). No set lost a word to the change, and the 23 FLEURS sets in the languages turbo is
hinted for (Turkish as `fleurs-tr-400`) are identical text for text but for the Turkish runaway. The
changed texts:

- the Turkish clip above, in `fleurs-tr-400` and `repro177-tr`;
- 4 Spanish, 5 French and 5 Chinese clips from the runs with the encoder window cut to 100 frames
  (#46's loop setting): each sentence written 3 to 12 times is now written once (decode 16.3 → 5.0 s,
  15.7 → 5.0 s, …). Two Chinese decodes still keep a few irregular repeats before the stop. In one
  clip the runaway was the first of two VAD segments: 196 tokens of repeats become 19;
- one Croatian clip of #77's set on auto-detect (written 3 times, now once).

Error rates as `score.py` (WER; CER for ja, zh, ko). "Runaways": texts `paired.compare` flags (a cut
repeat, or more than twice the reference's length). Decode seconds summed over the set (the longest
decode in brackets); the two builds ran side by side on a shared machine, so totals move a little with
load (the noise set's 39 → 27 s is load: every decode there has the same tokens in both builds).

## Reproduce

On a host with the harness (`tools/asr-bench/README.md`); `VENV=venv-new setup.sh` builds the second venv
from a patch directory (`PATCH_ROOT`) holding the new patch 0007:

```
python -m asrbench.prepare_data --work $WORK fleurs-tr-400
python -m asrbench.loop_guard --work $WORK --old 16 --new 0          # the token scan
python -m asrbench.run --work $WORK --engine whisper-turbo --results results-177 fleurs-tr-400 ...
$WORK/venv-new/bin/python -m asrbench.run --work $WORK --engine whisper-turbo --results results-177n ...
python -m asrbench.report_177 --work $WORK --before results-177 --after results-177n --show
```

The loop sets: `--whisper-tail-paddings 300 ami-ihm`, `--whisper-tail-paddings 100 fleurs-fr fleurs-es
fleurs-zh`, `--hint ta fleurs-ta`, `--direct --hint hi noise-short`, `ls-clean`, and #77's `repro77-*`.
