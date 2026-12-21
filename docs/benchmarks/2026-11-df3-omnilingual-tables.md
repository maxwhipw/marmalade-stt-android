# DF3 6 dB on Omnilingual ASR: ta gu kn te, full tables (#169)

`python -m asrbench.df3_langs score` on #169's run (Omnilingual's texts after the app's Indic fold); the report is [2026-11-df3-omnilingual.md](2026-11-df3-omnilingual.md).

Δ = DF3 6 dB − today (SoftAgc), points, [95 % paired bootstrap interval]; ▲/▼: the interval excludes 0 (▲ worse); *: still significant after Holm's correction over the language's tests on that engine; (rerun): a cell made bigger after a needs-more, judged before the correction.

## Verdicts

| language | recommended engine | verdict | losses (raw; * = survives Holm) | gate rises explained by the FLEURS reference |
|---|---|---|---|---|
| ta | omnilingual-300m-ctc-v2 | **on** | – | – |
| gu | omnilingual-300m-ctc-v2 | **on** | – | – |
| kn | omnilingual-300m-ctc-v2 | **off** | svq-clean wer +5.25*; svq-traffic wer +2.34 | – |
| te | omnilingual-300m-ctc-v2 | **off** | svq-speech wer +1.93 (rerun); svq-speech last_del +4.00 (rerun) | – |

## ta (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| omnilingual-300m-ctc-v2 | today WER % | 53.39 | 74.46 | 65.80 | 65.80 | 62.44 | 56.67 | 48.35 | 58.17 | 66.50 |
| omnilingual-300m-ctc-v2 | Δ WER | +0.58 [-0.89, +2.37] | -1.52 [-3.26, +0.18] | -2.89 [-4.99, -0.99] ▼ | -0.53 [-2.68, +1.76] | -0.35 [-2.07, +1.53] | -0.49 [-2.12, +1.09] | -0.61 [-2.01, +0.76] | +0.98 [-0.75, +2.74] | -1.18 [-2.84, +0.41] |
| omnilingual-300m-ctc-v2 | last word deleted % (today → DF3) | 13 → 11 | 36 → 28 | 20 → 21 | 26 → 21 | 17 → 19 | 15 → 14 | 6 → 7 | 9 → 10 | 20 → 18 |
| omnilingual-300m-ctc-v2 | first word deleted % (today → DF3) | 0 → 0 | 4 → 0 | 1 → 0 | 1 → 0 | 0 → 0 | 0 → 0 | 0 → 0 | 0 → 0 | 0 → 0 |
| omnilingual-300m-ctc-v2 | clips | 200 | 200 | 100 | 100 | 100 | 200 | 400 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 2 → 2 (3 → 3) | 10 → 4 (10 → 4) | 4 → 1 (6 → 2) | 7 → 1 (8 → 3) | 1 → 0 (3 → 2) |
| missed | 0 → 0 (2 → 2) | 6 → 2 (6 → 4) | 2 → 2 (4 → 3) | 3 → 2 (5 → 4) | 37 → 21 (39 → 23) |
| median delay | 1.25 → 1.25 | 1.95 → 1.96 | 1.89 → 1.38 | 1.64 → 1.45 | 2.07 → 1.53 |

## gu (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| omnilingual-300m-ctc-v2 | today WER % | 30.41 | 46.37 | 36.27 | 37.39 | 37.29 | 50.53 | 55.82 | 53.36 | 56.38 |
| omnilingual-300m-ctc-v2 | Δ WER | +0.29 [-0.30, +0.87] | -2.97 [-4.15, -1.85] ▼ | -0.98 [-2.43, +0.39] | -0.98 [-2.28, +0.19] | -0.24 [-1.48, +0.98] | +1.92 [-0.07, +3.98] | +0.91 [-1.10, +2.88] | -0.62 [-3.06, +1.62] | -4.14 [-6.61, -1.86] ▼ |
| omnilingual-300m-ctc-v2 | last word deleted % (today → DF3) | 2 → 2 | 12 → 12 | 3 → 3 | 1 → 1 | 3 → 3 | 6 → 6 | 8 → 10 | 4 → 6 | 4 → 6 |
| omnilingual-300m-ctc-v2 | first word deleted % (today → DF3) | 1 → 0 | 4 → 0 | 1 → 1 | 4 → 1 | 1 → 1 | 0 → 0 | 0 → 0 | 0 → 0 | 0 → 0 |
| omnilingual-300m-ctc-v2 | clips | 200 | 200 | 100 | 100 | 100 | 200 | 200 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 0 → 0 (0 → 0) | 0 → 0 (0 → 0) | 0 → 0 (0 → 0) | 0 → 0 (0 → 0) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 2 → 2 (2 → 2) | 1 → 1 (1 → 1) | 2 → 1 (2 → 1) | 67 → 46 (67 → 46) |
| median delay | 1.24 → 1.26 ▲ | 2.15 → 2.10 | 2.12 → 1.60 | 1.92 → 1.50 | 1.62 → 1.48 |

## kn (WER; verdict: off)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| omnilingual-300m-ctc-v2 | today WER % | 34.09 | 60.61 | 49.90 | 53.29 | 47.67 | 48.44 | 53.34 | 52.60 | 58.16 |
| omnilingual-300m-ctc-v2 | Δ WER | -0.16 [-0.98, +0.65] | -3.98 [-5.55, -2.49] ▼ | -1.79 [-3.84, +0.07] | +0.00 [-1.53, +1.52] | +0.45 [-1.32, +2.24] | +5.25 [+3.20, +7.37] ▲ | +0.49 [-1.62, +2.66] | -1.26 [-2.88, +0.27] | +2.34 [+0.25, +4.44] ▲ |
| omnilingual-300m-ctc-v2 | last word deleted % (today → DF3) | 8 → 8 | 34 → 26 | 17 → 16 | 17 → 17 | 13 → 9 | 20 → 20 | 22 → 20 | 22 → 20 | 17 → 20 |
| omnilingual-300m-ctc-v2 | first word deleted % (today → DF3) | 0 → 0 | 5 → 0 | 0 → 0 | 0 → 0 | 0 → 0 | 1 → 0 | 0 → 0 | 0 → 0 | 0 → 0 |
| omnilingual-300m-ctc-v2 | clips | 200 | 200 | 100 | 100 | 100 | 200 | 200 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 2 → 1 (2 → 1) | 14 → 5 (12 → 4) | 5 → 1 (3 → 1) | 3 → 1 (1 → 1) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 12 → 2 (10 → 2) | 1 → 0 (1 → 0) | 4 → 2 (4 → 2) | 36 → 28 (36 → 28) |
| median delay | 1.25 → 1.25 | 1.58 → 1.44 | 1.70 → 1.44 | 1.56 → 1.41 | 1.36 → 1.36 |

## te (WER; verdict: off)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| omnilingual-300m-ctc-v2 | today WER % | 44.67 | 65.95 | 56.26 | 56.81 | 50.76 | 55.56 | 70.13 | 66.16 | 85.32 |
| omnilingual-300m-ctc-v2 | Δ WER | -0.30 [-1.07, +0.47] | -3.22 [-4.62, -1.87] ▼ | -2.42 [-4.23, -0.75] ▼ | -0.60 [-2.38, +1.08] | -0.42 [-1.92, +1.23] | +1.65 [-0.72, +4.08] | +1.93 [+0.04, +3.84] ▲ | +0.36 [-2.04, +2.78] | -0.09 [-2.08, +2.00] |
| omnilingual-300m-ctc-v2 | last word deleted % (today → DF3) | 6 → 6 | 24 → 22 | 11 → 8 | 12 → 9 | 11 → 12 | 8 → 9 | 20 → 24 ▲ | 17 → 18 | 26 → 28 |
| omnilingual-300m-ctc-v2 | first word deleted % (today → DF3) | 0 → 0 | 2 → 0 | 1 → 0 | 0 → 0 | 0 → 1 | 0 → 0 | 0 → 1 | 0 → 0 | 0 → 0 |
| omnilingual-300m-ctc-v2 | clips | 200 | 200 | 100 | 100 | 100 | 200 | 400 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 4 → 5 (4 → 5) | 8 → 2 (8 → 2) | 2 → 3 (2 → 3) | 4 → 5 (4 → 5) | 1 → 1 (1 → 1) |
| missed | 0 → 0 (0 → 0) | 6 → 2 (6 → 2) | 0 → 1 (0 → 1) | 2 → 2 (2 → 2) | 40 → 30 (40 → 30) |
| median delay | 1.24 → 1.24 | 1.97 → 1.98 | 1.90 → 1.35 | 1.68 → 1.47 | 1.60 → 1.28 |

