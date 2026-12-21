# Whisper turbo without ONNX Runtime's arena: a lean mode for 6 GB phones, November 2026 (#58)

Whisper turbo needs 2270 MB at the 28 s utterance cap with ONNX Runtime's memory arena (`SpeedBudget.REFERENCE`,
#47). A 6 GB phone reports about 5.5 GiB and allows an engine 40 % of it, 2253 MB, so turbo didn't fit there and
was recommended as "low on memory" for the languages only it covers (Turkish, Norwegian, Hebrew, Urdu, Thai,
Indonesian, …). #55 had found on the host that turbo without the arena uses about 549 MB less at 1.19–1.39× the
time. This measures that on a phone, as #47 did for the other offline engines.

**Answers:**

- **Transcripts are identical with the arena on and off**: on the host (25 LibriSpeech test-clean and 25 FLEURS
  Turkish clips, the app's offline session, hypotheses and Finals byte for byte) and on the phone (14 LibriSpeech
  clips × 2 runs).
- **Lean cost factor 1.24** on first decodes (1.12 and 1.35 in the two runs, pooled over both), within #55's host
  range.
- **Lean memory 1660 MB** against 2270 with the arena: turbo's own peak without the arena was 70 % and 66 % of its
  own peak with it in the same runs (1397 / 1974 MB and 1378 / 2076 MB).
- **So `REFERENCE` gets `LeanMode(1660, 1.24)` for turbo.** A 6 GB phone runs it lean (1660 of 2253 MB allowed) at
  9.79 × 1.24 = 12.1 Ultra units; 8 GB phones keep the arena; 4 GB phones (1475 MB allowed) fit it neither way.
- **For the languages turbo is recommended for, the pick stays the same.** Turbo was already the pick on 6 GB phones
  for the languages only it covers, as the one needing the least memory. Now it fits, so it is marked "may be slow"
  instead of "low on memory" (on a phone 2.7× a Pixel 8a's speed or faster it is within the budget), and it loads
  without the arena instead of risking more memory than the phone has.
- **Chinese and Korean phones under 4.75 GiB get turbo instead of Qwen3-ASR** (`RULES_VERSION` 7,
  `RecommenderSnapshotTest`'s only changed lines). Qwen3 fits none of them (1878 MB lean needs 4.59 GiB). Up to
  4 GiB turbo doesn't fit either, but now needs less memory (1660 against 1878 MB), and the rule then picks the one
  needing the least. At 4.25–4.5 GiB turbo fits, lean. For Chinese that trades Qwen3's accuracy (CER 5.95) for
  turbo's (9.45) on those phones; for Korean the two are within the margin (#50).

## Method

- Pixel 6a (Android 14), the debug `SpeedBenchmarkService` via `tools/speed-bench/run.sh`, built with its own
  package suffix. 4 recognizer threads, sessions off (whole-clip decodes only), the screen awake (`svc power stayon
  true`, `--ez screenOk true`; the service's threads may still run on cores 0–5 only, so absolute speeds are lower
  than in the app; ratios hold), on USB power at 100 %.
- First decodes as #47: `--ez shuffleClips true --ei repeats 1`, seeds 1 and 2, so every timed decode is the first
  of its length after a warm-up on 0.5 s of silence. Clips: the 12 LibriSpeech `ls02/05/10/20-*` and the two ~27 s
  `ls28-*` (the cap's memory). Each run has turbo and Parakeet Ultra (the 4-bit files, the cost unit's check) with
  the arena on (`cpu-arena`) and off (`cpu-noarena`), in a shuffled order with a 60 s cool-down between turns.
- Own memory = a turn's peak RSS minus the process's RSS before its load (#31, #47). The `REFERENCE` row scales the
  lean peak by turbo's own row: 1397 × (2270 − 180) / 1974 + 180 = 1659 (run 1) and 1378 × 2090 / 2076 + 180 = 1567
  (run 2); the larger, rounded up, as the other 6a rows are.
- `python3 tools/speed-bench/summarize.py docs/benchmarks/2026-11-turbo-lean-6a/*.json --kotlin` prints the pooled
  factor (`LeanMode(…, 1.24)`).
- Host: `python -m asrbench.run --engine whisper-turbo --threads 2 --limit 25 [--no-arena] ls-clean fleurs-tr` on
  the benchmark host (Ryzen AI Max+ 395), both runs at once, so their times aren't comparable. The process peak
  fell from 2345 to 1897 MB after the LibriSpeech set and from 3525 to 2822 MB after FLEURS Turkish as well.

## Conditions

2026-11-19, 21:46–22:23. Battery 100 % on USB power, thermal status 0–1 (light) in every turn, service probe
294–296 ms.

## Pixel 6a: first decodes

RTF with the arena / without it = factor, pooled per length group (3 clips each, 2 for `ls28`):

| Run | Engine | 2 s | 5 s | 10 s | 20 s | 27 s | All | Own MB on / off |
|---|---|---|---|---|---|---|---|---|
| seed 1 | whisper-turbo | 4.02 / 4.58 = 1.14 | 2.60 / 3.48 = 1.34 | 2.37 / 2.47 = 1.04 | 1.99 / 2.23 = 1.13 | 1.45 / 1.54 = 1.06 | 2.03 / 2.27 = **1.12** | 1974 / 1397 |
| seed 2 | whisper-turbo | 4.74 / 6.62 = 1.40 | 2.92 / 3.89 = 1.33 | 2.11 / 2.96 = 1.40 | 1.78 / 2.56 = 1.44 | 1.71 / 2.06 = 1.21 | 2.05 / 2.77 = **1.35** | 2076 / 1378 |
| seed 1 | parakeet-ultra | 0.23 / 0.23 = 1.00 | 0.23 / 0.21 = 0.90 | 0.15 / 0.20 = 1.32 | 0.16 / 0.20 = 1.25 | 0.14 / 0.20 = 1.37 | 0.163 / 0.201 = 1.23 | 1008 / 729 |
| seed 2 | parakeet-ultra | 0.23 / 0.25 = 1.12 | 0.17 / 0.19 = 1.16 | 0.15 / 0.15 = 1.01 | 0.18 / 0.19 = 1.10 | 0.19 / 0.22 = 1.13 | 0.179 / 0.197 = 1.10 | 926 / 662 |

Ultra's own factors (1.23, 1.10) agree with its `REFERENCE` lean factor (1.19, #114), so the runs behave like #47's
and #114's. WER over the clips was the same with the arena on and off (turbo 1.9 %, Ultra 1.7 %).

## Notes

- Turbo decodes at about twice real time on the 6a in this service (RTF ~2.0 with the arena), and the 2 s clips at
  4–5× real time. Lean makes that 1.24× longer on average. On a 6 GB phone that's the price of running turbo at all.
- Turbo against the 4-bit Ultra with the arena: 12.5× and 11.5× in the two runs (11.2× the int8 Ultra unit after
  Ultra's 0.94), against `REFERENCE`'s 9.79, which comes from a Pixel 8a (#47: 10.2–10.5 there). The 6a's ratio is
  about 15 % higher; the row's cost stays the 8a's, as the reference phone's.
- Not measured: an 8a, the app in front (top-app cpuset), memory past the 28 s cap (#152).
