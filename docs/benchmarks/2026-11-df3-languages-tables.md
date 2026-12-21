# DF3 6 dB across languages (#172)

Δ = DF3 6 dB − today (SoftAgc), points, [95 % paired bootstrap interval]; ▲/▼: the interval excludes 0 (▲ worse); *: still significant after Holm's correction over the language's tests on that engine; (rerun): a cell made bigger after a needs-more, judged before the correction.

## Verdicts

| language | recommended engine | verdict | losses (raw; * = survives Holm) | gate rises explained by the FLEURS reference |
|---|---|---|---|---|
| es | parakeet-ultra | **on** | – | – |
| es | canary-180m-flash-v4 | **on** | – | – |
| pt | parakeet-ultra | **on** | – | – |
| fr | parakeet-ultra | **off** | road5 early +3.00 (rerun) | – |
| fr | canary-180m-flash-v4 | **off** | road5 early +3.00 (rerun) | – |
| de | parakeet-ultra | **off** | road5 early +4.00 (rerun) | – |
| de | canary-180m-flash-v4 | **off** | road5 early +4.00 (rerun) | – |
| ru | parakeet-ultra | **on** | – | – |
| ja | parakeet-ja | **off** | svq-traffic wer +0.85 (rerun); svq-traffic last_del +2.25 (rerun); clean early +3.25 (rerun) | clean missed |
| it | parakeet-ultra | **on** | – | – |
| tr | whisper-turbo | **off** | road5 early +4.00* (rerun) | – |
| ko | qwen3-asr-0-6b | **off** | svq-traffic wer +1.31 (rerun) | – |
| zh | qwen3-asr-0-6b | **on** | – | – |
| hi | nemotron-3-5-streaming-1120ms | **on** | – | – |
| ar | nemotron-3-5-streaming-1120ms | **on** | – | – |
| id | whisper-turbo | **off** | svq-speech wer +9.59* | – |
| vi | nemotron-3-5-streaming-1120ms | **on** | – | – |
| pl | parakeet-ultra | **on** | – | – |
| nl | canary-1b-v2-v12 | **on** | – | – |
| nl | parakeet-ultra | **on** | – | – |
| uk | parakeet-ultra | **on** | – | clean missed |
| th | whisper-turbo | **on** | – | – |
| fa | whisper-turbo | **on** | – | clean missed |
| sv | canary-1b-v2-v12 | **on** | – | – |
| sv | parakeet-ultra | **on** | – | – |
| ro | canary-1b-v2-v12 | **on** | – | – |
| ro | parakeet-ultra | **on** | – | – |
| el | canary-1b-v2-v12 | **on** | – | – |
| el | parakeet-ultra | **on** | – | – |
| cs | parakeet-ultra | **on** | – | – |
| hu | parakeet-ultra | **on** | – | – |
| he | whisper-turbo | **on** | – | – |
| fi | canary-1b-v2-v12 | **on** | – | – |
| fi | parakeet-ultra | **on** | – | – |
| da | canary-1b-v2-v12 | **on** | – | – |
| da | parakeet-ultra | **on** | – | – |
| nb | whisper-turbo | **on** | – | – |
| bg | parakeet-ultra | **on** | – | – |
| sk | parakeet-ultra | **off** | clean wer +0.39 (rerun) | – |
| hr | parakeet-ultra | **on** | – | clean early, clean missed |
| lt | canary-1b-v2-v12 | **on** | – | – |
| lt | parakeet-ultra | **on** | – | – |
| sl | canary-1b-v2-v12 | **on** | – | – |
| sl | parakeet-ultra | **on** | – | – |
| lv | canary-1b-v2-v12 | **on** | – | – |
| lv | parakeet-ultra | **on** | – | – |
| et | parakeet-ultra | **on** | – | – |
| mt | parakeet-ultra | **on** | – | clean missed |
| ur | whisper-turbo | **off** | svq-speech wer +2.98; svq-media wer +7.16; svq-traffic wer +4.00* | – |
| ta | whisper-turbo | **on** | – | – |

## es (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 3.38 | 8.36 | 3.68 | 3.87 | 10.03 |
| parakeet-ultra | Δ WER | +0.13 [-0.06, +0.35] | -1.47 [-2.47, -0.59] ▼ | +0.23 [-0.07, +0.55] | -0.04 [-0.46, +0.37] | -0.56 [-2.08, +0.77] |
| parakeet-ultra | last word deleted % (today → DF3) | 3 → 4 | 6 → 4 | 3 → 2 | 2 → 3 | 3 → 3 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 4 → 0 | 0 → 0 | 1 → 0 | 0 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |
| canary-180m-flash-v4 | today WER % | 7.94 | 16.71 | 8.90 | 9.65 | 12.55 |
| canary-180m-flash-v4 | Δ WER | +0.29 [-0.11, +0.70] | -1.49 [-3.07, -0.06] ▼ | +0.23 [-0.70, +1.16] | +0.23 [-0.51, +0.96] | -1.95 [-4.63, -0.07] ▼ |
| canary-180m-flash-v4 | last word deleted % (today → DF3) | 2 → 2 | 10 → 6 | 5 → 6 | 5 → 2 | 8 → 8 |
| canary-180m-flash-v4 | first word deleted % (today → DF3) | 0 → 0 | 4 → 1 | 2 → 2 | 1 → 0 | 1 → 2 |
| canary-180m-flash-v4 | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 4 → 2 (4 → 2) | 6 → 5 (5 → 4) | 0 → 0 (0 → 0) | 4 → 2 (4 → 2) | 1 → 1 (1 → 1) |
| missed | 0 → 0 (0 → 0) | 0 → 0 (0 → 0) | 0 → 0 (0 → 0) | 1 → 1 (1 → 1) | 34 → 31 (34 → 31) |
| median delay | 1.24 → 1.24 | 1.79 → 1.36 | 1.77 → 1.37 | 1.62 → 1.35 | 1.86 → 1.57 |

## pt (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 4.54 | 12.05 | 4.59 | 5.73 | 20.13 |
| parakeet-ultra | Δ WER | -0.02 [-0.23, +0.18] | -2.57 [-4.03, -1.23] ▼ | -0.25 [-0.96, +0.36] | -0.47 [-2.08, +0.59] | -1.32 [-3.29, +0.21] |
| parakeet-ultra | last word deleted % (today → DF3) | 3 → 2 | 6 → 6 | 0 → 0 | 0 → 0 | 2 → 1 |
| parakeet-ultra | first word deleted % (today → DF3) | 2 → 1 | 10 → 3 | 3 → 0 | 0 → 0 | 0 → 0 |
| parakeet-ultra | clips | 400 | 200 | 100 | 100 | 100 |
| whisper-turbo | today WER % | 5.35 | 12.95 | – | – | – |
| whisper-turbo | Δ WER | -0.55 [-4.46, +2.65] | -3.31 [-5.45, -1.39] ▼ | – | – | – |
| whisper-turbo | last word deleted % (today → DF3) | 0 → 0 | 5 → 2 | – | – | – |
| whisper-turbo | first word deleted % (today → DF3) | 2 → 2 | 8 → 1 | – | – | – |
| whisper-turbo | clips | 100 | 100 | – | – | – |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 5 → 4 (5 → 4) | 8 → 8 (8 → 8) | 2 → 4 (2 → 4) | 3 → 2 (3 → 2) | 1 → 0 (1 → 0) |
| missed | 0 → 0 (0 → 0) | 5 → 4 (5 → 4) | 3 → 1 (3 → 1) | 3 → 3 (3 → 3) | 47 → 39 (47 → 39) |
| median delay | 1.24 → 1.24 | 1.74 → 1.40 | 1.72 → 1.39 | 1.58 → 1.38 | 1.67 → 1.40 |

## fr (WER; verdict: off)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 5.63 | 21.43 | 11.86 | 15.52 | 16.25 |
| parakeet-ultra | Δ WER | -0.35 [-0.76, +0.02] | -2.97 [-4.33, -1.71] ▼ | -0.41 [-1.33, +0.51] | -0.87 [-2.13, +0.31] | +0.68 [-0.67, +2.11] |
| parakeet-ultra | last word deleted % (today → DF3) | 1 → 1 | 15 → 16 | 8 → 7 | 5 → 7 | 3 → 4 |
| parakeet-ultra | first word deleted % (today → DF3) | 1 → 1 | 9 → 0 | 2 → 2 | 5 → 3 | 2 → 2 |
| parakeet-ultra | clips | 200 | 200 | 200 | 100 | 200 |
| canary-180m-flash-v4 | today WER % | 9.28 | 33.00 | 20.03 | 22.67 | 25.08 |
| canary-180m-flash-v4 | Δ WER | -0.39 [-0.83, +0.02] | -1.22 [-4.88, +4.44] | -0.74 [-2.01, +0.51] | -0.90 [-2.42, +0.55] | -2.82 [-11.36, +2.24] |
| canary-180m-flash-v4 | last word deleted % (today → DF3) | 2 → 3 | 20 → 20 | 10 → 11 | 12 → 9 | 14 → 11 |
| canary-180m-flash-v4 | first word deleted % (today → DF3) | 2 → 2 | 5 → 4 | 3 → 2 | 4 → 0 | 1 → 2 |
| canary-180m-flash-v4 | clips | 200 | 200 | 200 | 100 | 200 |
| whisper-turbo | today WER % | 6.28 | 25.63 | – | – | – |
| whisper-turbo | Δ WER | +0.32 [-0.44, +1.07] | +0.00 [-1.80, +1.85] | – | – | – |
| whisper-turbo | last word deleted % (today → DF3) | 1 → 0 | 13 → 9 | – | – | – |
| whisper-turbo | first word deleted % (today → DF3) | 0 → 0 | 9 → 0 | – | – | – |
| whisper-turbo | clips | 100 | 100 | – | – | – |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 2 → 0 (2 → 0) | 7 → 4 (6 → 4) | 2 → 4 ▲ (2 → 4 ▲) | 1 → 2 (1 → 2) | 0 → 2 (0 → 2) |
| missed | 0 → 0 (0 → 0) | 5 → 3 (5 → 3) | 4 → 4 (4 → 4) | 3 → 3 (3 → 3) | 34 → 30 (34 → 30) |
| median delay | 1.25 → 1.25 | 1.78 → 1.65 | 1.78 → 1.35 | 1.67 → 1.34 | 1.83 → 1.50 |

## de (WER; verdict: off)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 4.46 | 23.85 | 11.24 | 12.65 | 21.47 |
| parakeet-ultra | Δ WER | +0.20 [+0.00, +0.43] | -5.05 [-7.23, -3.01] ▼ | -0.86 [-1.79, +0.00] | -1.35 [-3.20, +0.23] | -1.35 [-2.94, +0.14] |
| parakeet-ultra | last word deleted % (today → DF3) | 4 → 3 | 20 → 6 | 6 → 4 | 7 → 7 | 3 → 3 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 1 | 10 → 0 | 2 → 0 | 2 → 0 | 1 → 0 |
| parakeet-ultra | clips | 200 | 200 | 200 | 100 | 100 |
| canary-180m-flash-v4 | today WER % | 10.47 | 36.08 | 19.50 | 19.80 | 23.81 |
| canary-180m-flash-v4 | Δ WER | +0.02 [-0.50, +0.57] | -4.12 [-6.66, -1.68] ▼ | -1.60 [-4.43, +0.76] | -1.08 [-3.23, +0.85] | -0.90 [-3.76, +1.74] |
| canary-180m-flash-v4 | last word deleted % (today → DF3) | 6 → 6 | 30 → 23 | 10 → 9 | 9 → 9 | 8 → 9 |
| canary-180m-flash-v4 | first word deleted % (today → DF3) | 4 → 4 | 10 → 2 | 2 → 2 | 3 → 2 | 6 → 3 |
| canary-180m-flash-v4 | clips | 200 | 200 | 200 | 100 | 100 |
| whisper-turbo | today WER % | 5.81 | 29.03 | – | – | – |
| whisper-turbo | Δ WER | -0.81 [-3.14, +0.54] | -4.91 [-8.34, -1.78] ▼ | – | – | – |
| whisper-turbo | last word deleted % (today → DF3) | 3 → 3 | 18 → 8 | – | – | – |
| whisper-turbo | first word deleted % (today → DF3) | 0 → 0 | 9 → 2 | – | – | – |
| whisper-turbo | clips | 100 | 100 | – | – | – |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 3 → 3 (2 → 2) | 8 → 8 (7 → 8) | 6 → 10 ▲ (6 → 10 ▲) | 3 → 2 (2 → 3) | 4 → 2 (4 → 2) |
| missed | 0 → 0 (0 → 0) | 8 → 2 (6 → 2) | 2 → 2 (2 → 2) | 4 → 2 (4 → 3) | 48 → 48 (48 → 48) |
| median delay | 1.24 → 1.25 ▲ | 1.82 → 1.86 | 1.94 → 1.51 | 1.85 → 1.49 | 2.40 → 1.61 |

## ru (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 6.90 | 22.88 | 12.43 | 14.08 | 19.87 | 20.78 | 28.47 | 35.23 | 27.32 |
| parakeet-ultra | Δ WER | -0.24 [-0.55, +0.05] | -4.70 [-7.04, -2.61] ▼ | -1.12 [-2.65, +0.10] | -0.11 [-1.16, +0.91] | -1.38 [-3.41, +0.57] | -0.15 [-1.02, +0.65] | +0.00 [-1.36, +1.49] | -0.58 [-2.64, +1.30] | -0.60 [-2.27, +0.98] |
| parakeet-ultra | last word deleted % (today → DF3) | 0 → 0 | 12 → 8 | 4 → 3 | 7 → 6 | 0 → 3 | 4 → 5 | 2 → 3 | 2 → 3 | 5 → 5 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 6 → 4 | 0 → 0 | 3 → 0 | 1 → 1 | 1 → 0 | 0 → 0 | 0 → 0 | 0 → 1 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 | 200 | 200 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 1 (1 → 1) | 10 → 4 (10 → 4) | 3 → 4 (3 → 4) | 2 → 1 (2 → 1) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 6 → 3 (6 → 3) | 2 → 1 (2 → 1) | 3 → 2 (3 → 2) | 51 → 45 (51 → 45) |
| median delay | 1.24 → 1.24 | 1.91 → 1.78 | 1.90 → 1.64 | 1.51 → 1.40 | 1.60 → 1.34 |

## ja (CER; verdict: off)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| parakeet-ja | today CER % | 4.74 | 10.29 | 6.05 | 7.06 | 15.16 | 9.24 | 11.85 | 10.34 | 15.29 |
| parakeet-ja | Δ CER | -0.09 [-0.35, +0.14] | -2.48 [-4.40, -0.81] ▼ | +0.11 [-0.56, +0.88] | -1.58 [-2.98, -0.51] ▼ | -1.16 [-3.15, +0.66] | -0.11 [-0.53, +0.32] | -0.31 [-1.73, +1.31] | -0.35 [-1.23, +0.51] | +0.85 [+0.20, +1.51] ▲ |
| parakeet-ja | last word deleted % (today → DF3) | 0 → 0 | 6 → 3 | 1 → 1 | 5 → 2 | 1 → 2 | 2 → 2 | 2 → 2 | 3 → 4 | 7 → 10 ▲ |
| parakeet-ja | first word deleted % (today → DF3) | 6 → 6 | 14 → 9 | 7 → 6 | 11 → 5 | 5 → 4 | 2 → 1 | 0 → 0 | 2 → 2 | 4 → 4 |
| parakeet-ja | clips | 400 | 200 | 200 | 100 | 100 | 200 | 200 | 200 | 400 |
| whisper-turbo | today CER % | 5.82 | 16.53 | – | – | – | – | – | – | – |
| whisper-turbo | Δ CER | +0.06 [-0.79, +0.82] | -5.48 [-9.26, -2.31] ▼ | – | – | – | – | – | – | – |
| whisper-turbo | last word deleted % (today → DF3) | 0 → 0 | 6 → 3 | – | – | – | – | – | – | – |
| whisper-turbo | first word deleted % (today → DF3) | 0 → 0 | 6 → 2 | – | – | – | – | – | – | – |
| whisper-turbo | clips | 100 | 100 | – | – | – | – | – | – | – |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 12 → 16 ▲ (11 → 14 ▲) | 10 → 11 (10 → 10) | 7 → 10 (6 → 10) | 12 → 6 (12 → 5) | 6 → 10 (6 → 10) |
| missed | 0 → 2 ▲ (0 → 0) | 3 → 2 (3 → 2) | 2 → 0 (1 → 0) | 3 → 3 (3 → 2) | 19 → 16 (19 → 16) |
| median delay | 1.25 → 1.22 | 1.70 → 1.36 | 1.65 → 1.30 | 1.46 → 1.34 | 1.78 → 1.69 |

## it (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 2.80 | 7.73 | 3.67 | 4.02 | 4.90 |
| parakeet-ultra | Δ WER | +0.00 [-0.21, +0.22] | -1.66 [-2.52, -0.88] ▼ | -0.42 [-0.83, -0.04] ▼ | -0.23 [-0.82, +0.32] | +0.04 [-0.78, +0.92] |
| parakeet-ultra | last word deleted % (today → DF3) | 2 → 2 | 4 → 4 | 4 → 4 | 3 → 4 | 2 → 2 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 9 → 2 | 6 → 2 | 3 → 2 | 0 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 2 → 2 (2 → 2) | 5 → 6 (5 → 6) | 3 → 4 (3 → 4) | 2 → 2 (2 → 2) | 0 → 1 (0 → 1) |
| missed | 0 → 0 (0 → 0) | 1 → 0 (1 → 0) | 3 → 3 (3 → 3) | 1 → 1 (1 → 1) | 46 → 29 (46 → 29) |
| median delay | 1.24 → 1.25 | 1.86 → 1.36 | 1.82 → 1.30 | 1.60 → 1.41 | 1.95 → 1.78 |

## tr (WER; verdict: off)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| whisper-turbo | today WER % | 7.67 | 26.21 | 15.34 | 17.02 | 15.79 |
| whisper-turbo | Δ WER | +0.42 [-0.21, +1.10] | -3.54 [-8.87, +0.03] | +0.76 [-0.89, +2.77] | -1.46 [-3.30, +0.12] | +1.28 [-0.91, +3.60] |
| whisper-turbo | last word deleted % (today → DF3) | 1 → 1 | 8 → 6 | 2 → 2 | 1 → 2 | 0 → 0 |
| whisper-turbo | first word deleted % (today → DF3) | 2 → 2 | 5 → 2 | 2 → 0 | 3 → 1 | 1 → 1 |
| whisper-turbo | clips | 200 | 200 | 200 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 0 → 2 (0 → 2) | 8 → 8 (8 → 8) | 4 → 8 ▲ (4 → 8 ▲) | 3 → 1 (3 → 1) | 2 → 3 (2 → 3) |
| missed | 0 → 0 (0 → 0) | 6 → 2 (6 → 2) | 4 → 3 (4 → 3) | 2 → 2 (2 → 2) | 35 → 29 (35 → 29) |
| median delay | 1.26 → 1.25 | 2.00 → 1.83 | 1.93 → 1.72 | 1.76 → 1.41 | 2.00 → 1.99 |

## ko (CER; verdict: off)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| qwen3-asr-0-6b | today CER % | 7.25 | 15.10 | 10.21 | 10.38 | 27.16 | 9.99 | 30.85 | 7.69 | 8.10 |
| qwen3-asr-0-6b | Δ CER | -0.04 [-0.54, +0.48] | -0.36 [-1.73, +0.93] | +0.04 [-0.94, +1.02] | +0.40 [-0.57, +1.36] | -3.53 [-6.59, -0.51] ▼ | +0.87 [-0.07, +1.83] | -2.81 [-6.88, +1.00] | -0.76 [-2.11, +0.62] | +1.31 [+0.47, +2.15] ▲ |
| qwen3-asr-0-6b | last word deleted % (today → DF3) | 0 → 0 | 5 → 3 | 0 → 0 | 1 → 0 | 2 → 1 | 0 → 0 | 0 → 0 | 1 → 0 | 2 → 2 |
| qwen3-asr-0-6b | first word deleted % (today → DF3) | 2 → 2 | 6 → 2 | 0 → 0 | 0 → 0 | 0 → 0 | 0 → 0 | 0 → 0 | 0 → 0 | 0 → 1 |
| qwen3-asr-0-6b | clips | 200 | 200 | 100 | 100 | 100 | 200 | 200 | 200 | 400 |
| whisper-turbo | today CER % | 5.16 | 12.15 | – | – | – | – | – | – | – |
| whisper-turbo | Δ CER | -0.02 [-0.23, +0.18] | -1.92 [-4.14, -0.12] ▼ | – | – | – | – | – | – | – |
| whisper-turbo | last word deleted % (today → DF3) | 0 → 0 | 0 → 0 | – | – | – | – | – | – | – |
| whisper-turbo | first word deleted % (today → DF3) | 0 → 0 | 7 → 1 | – | – | – | – | – | – | – |
| whisper-turbo | clips | 100 | 100 | – | – | – | – | – | – | – |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 2 (1 → 1) | 4 → 7 (4 → 6) | 3 → 2 (3 → 2) | 1 → 0 (1 → 0) | 0 → 0 (0 → 0) |
| missed | 0 → 1 (0 → 0) | 2 → 2 (2 → 1) | 2 → 0 (2 → 0) | 1 → 0 (1 → 0) | 19 → 17 (19 → 17) |
| median delay | 1.25 → 1.25 | 1.77 → 1.66 | 1.75 → 1.40 | 1.68 → 1.37 | 1.39 → 1.28 |

## zh (CER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| qwen3-asr-0-6b | today CER % | 8.04 | 15.83 | 8.53 | 9.20 | 31.01 |
| qwen3-asr-0-6b | Δ CER | -0.15 [-0.77, +0.47] | -2.85 [-4.33, -1.54] ▼ | -1.10 [-2.19, -0.16] ▼ | -0.74 [-2.04, +0.61] | +3.32 [-1.39, +9.80] |
| qwen3-asr-0-6b | last word deleted % (today → DF3) | 0 → 0 | 15 → 12 | 2 → 2 | 5 → 2 | 1 → 0 |
| qwen3-asr-0-6b | first word deleted % (today → DF3) | 2 → 0 | 3 → 1 | 2 → 1 | 1 → 1 | 2 → 0 |
| qwen3-asr-0-6b | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 4 → 4 (4 → 4) | 10 → 6 (9 → 6) | 3 → 4 (3 → 4) | 5 → 2 (5 → 2) | 1 → 3 (1 → 3) |
| missed | 0 → 0 (0 → 0) | 3 → 2 (2 → 2) | 2 → 2 (2 → 2) | 8 → 6 (8 → 6) | 29 → 26 (29 → 26) |
| median delay | 1.24 → 1.25 ▲ | 1.77 → 1.71 | 1.97 → 1.73 | 1.56 → 1.48 | 2.32 → 1.96 |

## hi (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| nemotron-3-5-streaming-1120ms | today WER % | 15.98 | 35.34 | 24.13 | 25.00 | 23.74 | 15.56 | 19.03 | 18.62 | 20.95 |
| nemotron-3-5-streaming-1120ms | Δ WER | -0.30 [-0.76, +0.14] | -2.74 [-4.28, -1.23] ▼ | -1.54 [-3.45, +0.24] | -0.83 [-2.18, +0.45] | -0.12 [-1.30, +1.00] | -0.56 [-1.47, +0.35] | -1.21 [-2.56, +0.06] | -0.16 [-0.85, +0.53] | +1.00 [-0.27, +2.39] |
| nemotron-3-5-streaming-1120ms | last word deleted % (today → DF3) | 2 → 2 | 11 → 11 | 6 → 6 | 5 → 6 | 4 → 6 | 1 → 0 | 2 → 1 | 0 → 0 | 6 → 8 |
| nemotron-3-5-streaming-1120ms | first word deleted % (today → DF3) | 1 → 0 | 13 → 3 | 8 → 3 | 2 → 4 | 4 → 0 | 1 → 1 | 2 → 2 | 0 → 0 | 4 → 0 |
| nemotron-3-5-streaming-1120ms | clips | 200 | 200 | 100 | 100 | 100 | 200 | 200 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 2 → 2 (2 → 2) | 6 → 2 (6 → 2) | 2 → 0 (2 → 0) | 1 → 0 (1 → 0) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 4 → 2 (4 → 2) | 1 → 1 (1 → 1) | 5 → 4 (5 → 4) | 65 → 51 (65 → 51) |
| median delay | 1.24 → 1.24 | 1.91 → 1.84 | 2.03 → 1.55 | 1.94 → 1.51 | 1.75 → 1.33 |

## ar (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| nemotron-3-5-streaming-1120ms | today WER % | 9.99 | 24.11 | 14.49 | 16.85 | 23.55 | 23.75 | 41.94 | 33.79 | 32.34 |
| nemotron-3-5-streaming-1120ms | Δ WER | +0.08 [-0.39, +0.55] | -2.50 [-4.04, -1.07] ▼ | -1.26 [-2.74, +0.22] | -0.66 [-1.99, +0.57] | -0.77 [-2.25, +0.61] | +0.25 [-1.12, +1.66] | -3.38 [-6.85, -0.17] ▼ | -0.42 [-2.32, +1.48] | -0.68 [-2.59, +1.24] |
| nemotron-3-5-streaming-1120ms | last word deleted % (today → DF3) | 0 → 0 | 7 → 4 | 3 → 1 | 1 → 0 | 1 → 1 | 4 → 4 | 5 → 7 | 4 → 3 | 12 → 11 |
| nemotron-3-5-streaming-1120ms | first word deleted % (today → DF3) | 0 → 0 | 6 → 1 | 3 → 1 | 3 → 1 | 1 → 0 | 2 → 2 | 2 → 2 | 3 → 4 | 6 → 4 |
| nemotron-3-5-streaming-1120ms | clips | 200 | 200 | 100 | 100 | 100 | 200 | 200 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 0 → 0 (0 → 0) | 3 → 1 (2 → 1) | 0 → 1 (0 → 1) | 1 → 0 (0 → 0) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 6 → 2 (5 → 2) | 5 → 2 (5 → 2) | 5 → 2 (5 → 2) | 55 → 48 (55 → 48) |
| median delay | 1.24 → 1.24 | 1.98 → 1.83 | 1.98 → 1.65 | 1.94 → 1.52 | 2.33 → 1.73 |

## id (WER; verdict: off)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| whisper-turbo | today WER % | 7.21 | 25.86 | 13.81 | 13.71 | 17.91 | 19.95 | 29.77 | 20.29 | 31.50 |
| whisper-turbo | Δ WER | -0.28 [-0.70, +0.15] | -4.69 [-6.64, -2.80] ▼ | -0.42 [-1.98, +1.11] | -0.93 [-2.31, +0.32] | +0.78 [-1.41, +3.01] | +1.09 [-2.00, +4.41] | +9.59 [+4.83, +14.82] ▲ | +1.10 [-2.09, +4.32] | -0.47 [-3.71, +2.59] |
| whisper-turbo | last word deleted % (today → DF3) | 2 → 2 | 20 → 7 | 5 → 4 | 7 → 5 | 3 → 2 | 4 → 2 | 2 → 4 | 4 → 4 | 7 → 6 |
| whisper-turbo | first word deleted % (today → DF3) | 1 → 1 | 10 → 2 | 2 → 1 | 3 → 2 | 1 → 0 | 1 → 0 | 4 → 0 | 2 → 1 | 0 → 1 |
| whisper-turbo | clips | 200 | 200 | 100 | 100 | 100 | 200 | 200 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 0 → 0 (0 → 0) | 6 → 4 (6 → 4) | 2 → 3 (2 → 3) | 2 → 1 (2 → 1) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 4 → 0 (5 → 0) | 5 → 2 (5 → 2) | 4 → 3 (4 → 3) | 43 → 34 (43 → 34) |
| median delay | 1.24 → 1.23 | 1.88 → 1.72 | 1.88 → 1.52 | 1.78 → 1.59 | 1.67 → 1.31 |

## vi (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| nemotron-3-5-streaming-1120ms | today WER % | 15.38 | 33.13 | 19.18 | 22.18 | 24.71 |
| nemotron-3-5-streaming-1120ms | Δ WER | -0.18 [-0.68, +0.30] | -4.08 [-5.83, -2.46] ▼ | +0.67 [-0.62, +1.95] | -1.80 [-3.37, -0.25] ▼ | -0.67 [-2.16, +0.72] |
| nemotron-3-5-streaming-1120ms | last word deleted % (today → DF3) | 2 → 5 | 20 → 16 | 5 → 9 | 12 → 6 | 1 → 3 |
| nemotron-3-5-streaming-1120ms | first word deleted % (today → DF3) | 2 → 1 | 14 → 4 | 3 → 3 | 6 → 4 | 1 → 3 |
| nemotron-3-5-streaming-1120ms | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 16 → 16 (16 → 16) | 17 → 10 (17 → 10) | 6 → 8 (6 → 8) | 8 → 6 (8 → 6) | 9 → 8 (9 → 8) |
| missed | 0 → 0 (0 → 0) | 10 → 3 (10 → 3) | 3 → 1 (3 → 1) | 5 → 0 (5 → 0) | 42 → 38 (42 → 38) |
| median delay | 1.24 → 1.23 | 1.99 → 1.81 | 1.91 → 1.48 | 1.88 → 1.62 | 2.26 → 1.46 |

## pl (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 7.57 | 23.34 | 12.90 | 14.76 | 18.21 |
| parakeet-ultra | Δ WER | +0.13 [-0.21, +0.49] | -1.86 [-3.22, -0.56] ▼ | +0.74 [-0.26, +1.99] | -0.42 [-1.83, +1.02] | -0.42 [-2.42, +1.45] |
| parakeet-ultra | last word deleted % (today → DF3) | 2 → 2 | 8 → 8 | 5 → 5 | 3 → 3 | 5 → 6 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 3 → 0 | 0 → 0 | 4 → 0 | 0 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 1 (1 → 1) | 2 → 0 (2 → 0) | 1 → 3 (1 → 3) | 1 → 1 (1 → 1) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 7 → 2 (7 → 2) | 1 → 0 (1 → 0) | 1 → 0 (1 → 0) | 36 → 32 (36 → 32) |
| median delay | 1.24 → 1.24 | 1.72 → 1.49 | 1.71 → 1.30 | 1.57 → 1.39 | 1.48 → 1.32 |

## nl (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| canary-1b-v2-v12 | today WER % | 6.71 | 30.63 | 13.87 | 15.42 | 26.96 |
| canary-1b-v2-v12 | Δ WER | -0.29 [-0.72, +0.15] | -5.59 [-12.16, +0.18] | -2.33 [-4.26, -0.47] ▼ | -0.99 [-2.46, +0.42] | +2.07 [-0.59, +4.97] |
| canary-1b-v2-v12 | last word deleted % (today → DF3) | 3 → 2 | 16 → 10 | 2 → 1 | 3 → 2 | 5 → 2 |
| canary-1b-v2-v12 | first word deleted % (today → DF3) | 0 → 0 | 6 → 1 | 0 → 0 | 1 → 1 | 0 → 0 |
| canary-1b-v2-v12 | clips | 200 | 200 | 100 | 100 | 100 |
| parakeet-ultra | today WER % | 7.45 | 17.72 | 8.96 | 10.34 | 25.84 |
| parakeet-ultra | Δ WER | +0.07 [-0.31, +0.45] | -1.64 [-2.89, -0.49] ▼ | -0.17 [-1.03, +0.69] | -0.17 [-1.29, +0.92] | -0.22 [-2.49, +2.19] |
| parakeet-ultra | last word deleted % (today → DF3) | 2 → 2 | 10 → 8 | 2 → 2 | 4 → 2 | 4 → 3 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 7 → 2 | 0 → 0 | 2 → 1 | 0 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 2 → 2 (2 → 2) | 3 → 1 (3 → 1) | 1 → 3 (1 → 3) | 2 → 3 (2 → 3) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 5 → 2 (5 → 2) | 1 → 1 (1 → 1) | 4 → 3 (4 → 3) | 46 → 36 (46 → 36) |
| median delay | 1.26 → 1.24 | 1.74 → 1.66 | 1.74 → 1.32 | 1.50 → 1.34 | 2.44 → 1.74 |

## uk (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 7.04 | 23.91 | 13.77 | 13.57 | 12.26 |
| parakeet-ultra | Δ WER | -0.08 [-0.44, +0.30] | -4.02 [-5.86, -2.38] ▼ | -0.15 [-1.32, +0.99] | -0.40 [-1.36, +0.55] | +0.15 [-0.93, +1.26] |
| parakeet-ultra | last word deleted % (today → DF3) | 0 → 0 | 10 → 6 | 5 → 4 | 4 → 3 | 3 → 2 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 13 → 5 | 2 → 0 | 4 → 1 | 4 → 3 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 2 (0 → 0) | 5 → 0 (4 → 0) | 0 → 0 (0 → 0) | 0 → 1 (0 → 1) | 0 → 0 (0 → 0) |
| missed | 0 → 2 ▲ (0 → 0) | 6 → 2 (6 → 2) | 6 → 2 (6 → 2) | 2 → 2 (2 → 2) | 40 → 26 (40 → 26) |
| median delay | 1.25 → 1.24 | 1.87 → 1.72 | 1.89 → 1.61 | 1.86 → 1.42 | 2.50 → 1.55 |

## th (CER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| whisper-turbo | today CER % | 15.08 | 31.60 | 22.21 | 27.15 | 23.48 |
| whisper-turbo | Δ CER | -0.22 [-1.41, +0.58] | -3.66 [-5.35, -2.00] ▼ | -1.65 [-4.02, +0.20] | -3.45 [-6.57, -0.44] ▼ | -2.90 [-6.85, -0.41] ▼ |
| whisper-turbo | last word deleted % (today → DF3) | 6 → 8 | 21 → 17 | 15 → 6 | 16 → 13 | 10 → 10 |
| whisper-turbo | first word deleted % (today → DF3) | 2 → 2 | 17 → 4 | 7 → 2 | 6 → 1 | 1 → 0 |
| whisper-turbo | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 6 → 6 (6 → 6) | 6 → 4 (6 → 4) | 4 → 2 (5 → 3) | 7 → 2 (8 → 3) | 2 → 2 (2 → 2) |
| missed | 0 → 0 (0 → 0) | 5 → 2 (5 → 2) | 2 → 1 (2 → 1) | 11 → 2 (12 → 3) | 68 → 63 (69 → 63) |
| median delay | 1.26 → 1.23 | 1.88 → 1.75 | 1.97 → 1.55 | 1.69 → 1.49 | 2.39 → 1.33 |

## fa (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| whisper-turbo | today WER % | 33.48 | 44.01 | 39.15 | 42.68 | 42.52 |
| whisper-turbo | Δ WER | +0.19 [-1.01, +1.86] | -0.74 [-2.25, +0.70] | -0.16 [-1.68, +1.30] | -0.96 [-2.51, +0.50] | -1.44 [-3.91, +0.67] |
| whisper-turbo | last word deleted % (today → DF3) | 2 → 2 | 9 → 9 | 3 → 3 | 7 → 3 | 2 → 3 |
| whisper-turbo | first word deleted % (today → DF3) | 0 → 0 | 2 → 0 | 1 → 1 | 2 → 0 | 2 → 0 |
| whisper-turbo | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 26 → 26 (15 → 14) | 17 → 20 (11 → 12) | 13 → 14 (5 → 5) | 20 → 17 (7 → 6) | 11 → 14 (4 → 7) |
| missed | 0 → 12 ▲ (0 → 0) | 10 → 11 (3 → 2) | 10 → 11 (2 → 2) | 16 → 13 (3 → 2) | 33 → 34 (30 → 27) |
| median delay | 1.24 → 1.23 | 1.84 → 1.69 | 1.89 → 1.49 | 1.70 → 1.34 | 1.48 → 1.30 |

## sv (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| canary-1b-v2-v12 | today WER % | 11.21 | 55.03 | 42.61 | 42.09 | 35.85 |
| canary-1b-v2-v12 | Δ WER | +0.00 [-0.55, +0.57] | +4.74 [-10.41, +22.34] | -11.13 [-34.37, +1.32] | -7.54 [-27.80, +8.38] | -4.68 [-14.72, +1.73] |
| canary-1b-v2-v12 | last word deleted % (today → DF3) | 2 → 4 | 24 → 14 | 6 → 2 | 9 → 5 | 5 → 6 |
| canary-1b-v2-v12 | first word deleted % (today → DF3) | 2 → 2 | 8 → 4 | 3 → 1 | 4 → 2 | 3 → 4 |
| canary-1b-v2-v12 | clips | 200 | 200 | 100 | 100 | 100 |
| parakeet-ultra | today WER % | 13.93 | 31.76 | 22.48 | 23.67 | 26.01 |
| parakeet-ultra | Δ WER | +0.44 [-0.05, +0.95] | -2.89 [-5.17, -0.90] ▼ | +0.00 [-1.57, +1.46] | +0.73 [-0.69, +2.24] | -0.52 [-2.50, +1.45] |
| parakeet-ultra | last word deleted % (today → DF3) | 5 → 6 | 21 → 14 | 3 → 4 | 5 → 7 | 4 → 3 |
| parakeet-ultra | first word deleted % (today → DF3) | 2 → 2 | 4 → 2 | 3 → 5 | 2 → 2 | 2 → 2 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 0 (1 → 0) | 5 → 0 (5 → 0) | 2 → 1 (2 → 1) | 0 → 2 (0 → 2) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 6 → 4 (6 → 4) | 2 → 1 (2 → 1) | 3 → 2 (3 → 2) | 45 → 38 (45 → 38) |
| median delay | 1.24 → 1.24 | 1.98 → 1.58 | 1.88 → 1.34 | 1.73 → 1.45 | 1.94 → 1.34 |

## ro (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| canary-1b-v2-v12 | today WER % | 8.97 | 55.54 | 43.26 | 32.11 | 24.99 |
| canary-1b-v2-v12 | Δ WER | +0.39 [-0.24, +1.02] | -4.84 [-18.16, +8.53] | -13.35 [-31.75, -1.21] ▼ | +12.22 [-0.23, +28.46] | -2.52 [-3.94, -1.20] ▼ |
| canary-1b-v2-v12 | last word deleted % (today → DF3) | 3 → 4 | 30 → 20 | 17 → 12 | 12 → 10 | 12 → 12 |
| canary-1b-v2-v12 | first word deleted % (today → DF3) | 0 → 1 | 13 → 4 | 3 → 1 | 6 → 1 | 3 → 3 |
| canary-1b-v2-v12 | clips | 200 | 200 | 100 | 200 | 100 |
| parakeet-ultra | today WER % | 10.95 | 38.76 | 25.50 | 26.13 | 20.92 |
| parakeet-ultra | Δ WER | +0.41 [-0.11, +0.94] | -4.71 [-7.11, -2.59] ▼ | -0.86 [-2.63, +0.81] | -1.23 [-2.24, -0.24] ▼ | +0.17 [-1.01, +1.26] |
| parakeet-ultra | last word deleted % (today → DF3) | 2 → 2 | 24 → 18 | 10 → 7 | 10 → 8 | 3 → 3 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 12 → 0 | 4 → 0 | 4 → 1 | 2 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 200 | 100 |
| whisper-turbo | today WER % | 13.18 | 44.16 | – | – | – |
| whisper-turbo | Δ WER | +1.03 [-0.62, +2.76] | -0.43 [-3.03, +2.17] | – | – | – |
| whisper-turbo | last word deleted % (today → DF3) | 2 → 3 | 23 → 11 | – | – | – |
| whisper-turbo | first word deleted % (today → DF3) | 0 → 0 | 5 → 0 | – | – | – |
| whisper-turbo | clips | 100 | 100 | – | – | – |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 0 → 0 (0 → 0) | 6 → 1 (6 → 2) | 2 → 0 (2 → 0) | 1 → 0 (1 → 0) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 8 → 3 (8 → 3) | 3 → 0 (3 → 0) | 3 → 1 (3 → 1) | 38 → 31 (38 → 31) |
| median delay | 1.24 → 1.23 | 1.98 → 1.88 | 1.84 → 1.56 | 1.99 → 1.75 | 1.82 → 1.42 |

## el (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| canary-1b-v2-v12 | today WER % | 47.32 | 64.70 | 58.99 | 66.54 | 65.56 |
| canary-1b-v2-v12 | Δ WER | +1.32 [-5.32, +10.47] | +1.87 [-4.97, +8.78] | +4.62 [-3.74, +18.51] | +6.62 [-1.14, +17.00] | -17.85 [-45.24, -0.16] ▼ |
| canary-1b-v2-v12 | last word deleted % (today → DF3) | 4 → 2 | 19 → 16 | 12 → 8 | 12 → 12 | 4 → 8 |
| canary-1b-v2-v12 | first word deleted % (today → DF3) | 0 → 0 | 8 → 3 | 5 → 1 | 4 → 2 | 0 → 0 |
| canary-1b-v2-v12 | clips | 200 | 200 | 100 | 100 | 100 |
| parakeet-ultra | today WER % | 48.75 | 60.41 | 55.15 | 55.72 | 55.88 |
| parakeet-ultra | Δ WER | -0.17 [-0.80, +0.47] | -1.89 [-3.43, -0.42] ▼ | -0.65 [-2.14, +0.70] | -0.25 [-1.62, +1.10] | +0.29 [-0.97, +1.43] |
| parakeet-ultra | last word deleted % (today → DF3) | 6 → 4 | 18 → 18 | 14 → 11 | 18 → 16 | 5 → 7 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 8 → 2 | 2 → 0 | 1 → 0 | 0 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 2 → 0 (1 → 0) | 6 → 1 (6 → 2) | 4 → 1 (4 → 1) | 1 → 0 (2 → 0) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 7 → 2 (7 → 2) | 5 → 0 (5 → 0) | 1 → 1 (2 → 1) | 47 → 39 (47 → 39) |
| median delay | 1.24 → 1.25 | 1.87 → 1.42 | 1.72 → 1.30 | 1.70 → 1.40 | 1.60 → 1.29 |

## cs (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 11.32 | 37.78 | 23.81 | 23.18 | 26.90 |
| parakeet-ultra | Δ WER | +0.30 [-0.35, +0.97] | -3.92 [-5.76, -2.17] ▼ | -2.40 [-5.03, -0.23] ▼ | -4.29 [-7.33, -1.57] ▼ | +1.03 [-1.67, +3.68] |
| parakeet-ultra | last word deleted % (today → DF3) | 2 → 2 | 17 → 15 | 10 → 7 | 12 → 6 | 3 → 3 |
| parakeet-ultra | first word deleted % (today → DF3) | 4 → 0 | 16 → 5 | 10 → 3 | 5 → 2 | 0 → 1 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 4 → 2 (4 → 2) | 11 → 6 (12 → 7) | 1 → 2 (1 → 2) | 9 → 2 (9 → 2) | 0 → 1 (0 → 1) |
| missed | 0 → 0 (0 → 0) | 5 → 3 (6 → 3) | 3 → 3 (3 → 3) | 7 → 4 (7 → 4) | 43 → 29 (43 → 29) |
| median delay | 1.24 → 1.23 | 1.97 → 1.87 | 1.90 → 1.81 | 1.83 → 1.50 | 2.02 → 1.56 |

## hu (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 13.35 | 25.52 | 17.63 | 20.23 | 23.32 |
| parakeet-ultra | Δ WER | +0.14 [-0.33, +0.60] | -1.60 [-2.93, -0.35] ▼ | -0.62 [-1.69, +0.41] | +0.17 [-1.12, +1.42] | +1.30 [-0.33, +3.02] |
| parakeet-ultra | last word deleted % (today → DF3) | 3 → 4 | 8 → 10 | 8 → 5 | 3 → 3 | 3 → 1 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 6 → 0 | 0 → 0 | 4 → 0 | 0 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 0 (1 → 0) | 4 → 2 (4 → 2) | 3 → 1 (3 → 1) | 1 → 2 (1 → 2) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 4 → 1 (4 → 1) | 0 → 0 (0 → 0) | 4 → 4 (4 → 4) | 32 → 27 (32 → 27) |
| median delay | 1.25 → 1.25 | 1.83 → 1.69 | 1.87 → 1.38 | 1.82 → 1.50 | 1.51 → 1.32 |

## he (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| whisper-turbo | today WER % | 33.16 | 55.42 | 48.74 | 50.64 | 42.01 |
| whisper-turbo | Δ WER | -0.50 [-1.50, +0.48] | -1.17 [-3.03, +0.67] | -1.29 [-3.37, +0.51] | -0.90 [-5.15, +2.17] | +1.57 [-0.05, +3.26] |
| whisper-turbo | last word deleted % (today → DF3) | 10 → 11 | 24 → 22 | 14 → 16 | 17 → 16 | 16 → 14 |
| whisper-turbo | first word deleted % (today → DF3) | 2 → 2 | 9 → 2 | 4 → 2 | 2 → 2 | 2 → 2 |
| whisper-turbo | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 1 (1 → 1) | 4 → 3 (3 → 2) | 1 → 0 (1 → 0) | 0 → 0 (0 → 0) | 1 → 1 (1 → 1) |
| missed | 0 → 0 (0 → 0) | 7 → 3 (7 → 2) | 1 → 2 (1 → 2) | 2 → 1 (2 → 1) | 34 → 22 (34 → 22) |
| median delay | 1.25 → 1.24 | 1.86 → 1.57 | 1.74 → 1.46 | 1.55 → 1.34 | 1.74 → 1.29 |

## fi (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| canary-1b-v2-v12 | today WER % | 10.68 | 40.01 | 21.93 | 24.53 | 32.05 | 41.54 | 99.30 | 79.63 | 83.60 |
| canary-1b-v2-v12 | Δ WER | +0.21 [-0.37, +0.81] | -10.89 [-24.82, -2.14] ▼ | -1.36 [-3.07, +0.35] | -4.01 [-7.49, -1.41] ▼ | -0.57 [-4.76, +4.94] | +5.98 [-11.56, +28.34] | -18.19 [-46.65, +0.62] | +3.72 [-20.74, +26.76] | -23.87 [-60.97, +0.48] |
| canary-1b-v2-v12 | last word deleted % (today → DF3) | 2 → 2 | 18 → 14 | 4 → 3 | 5 → 4 | 1 → 3 | 12 → 14 | 19 → 18 | 18 → 19 | 16 → 16 |
| canary-1b-v2-v12 | first word deleted % (today → DF3) | 2 → 0 | 9 → 2 | 6 → 2 | 5 → 1 | 1 → 0 | 7 → 8 | 10 → 10 | 12 → 10 | 10 → 12 |
| canary-1b-v2-v12 | clips | 200 | 200 | 100 | 100 | 100 | 200 | 200 | 200 | 200 |
| parakeet-ultra | today WER % | 12.40 | 24.27 | 19.50 | 19.50 | 33.52 | 38.60 | 81.51 | 68.85 | 60.81 |
| parakeet-ultra | Δ WER | +0.24 [-0.32, +0.83] | -0.74 [-2.26, +0.79] | -0.90 [-2.29, +0.45] | -2.43 [-4.10, -1.02] ▼ | -2.04 [-4.61, +0.31] | +0.81 [-0.72, +2.34] | -1.29 [-4.45, +1.63] | +2.15 [+0.00, +4.34] | +1.57 [-0.65, +3.74] |
| parakeet-ultra | last word deleted % (today → DF3) | 4 → 4 | 8 → 8 | 3 → 2 | 4 → 3 | 2 → 1 | 4 → 4 | 12 → 10 | 4 → 4 | 6 → 8 |
| parakeet-ultra | first word deleted % (today → DF3) | 2 → 0 | 6 → 1 | 2 → 0 | 2 → 1 | 1 → 0 | 0 → 0 | 0 → 1 | 0 → 0 | 0 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 | 200 | 200 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 0 (1 → 0) | 4 → 4 (4 → 4) | 3 → 0 (3 → 0) | 4 → 1 (4 → 1) | 1 → 2 (1 → 2) |
| missed | 0 → 0 (0 → 0) | 4 → 2 (4 → 2) | 4 → 5 (4 → 5) | 3 → 2 (3 → 2) | 29 → 25 (29 → 25) |
| median delay | 1.24 → 1.24 | 1.84 → 1.62 | 1.89 → 1.36 | 1.64 → 1.40 | 1.66 → 1.74 |

## da (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| canary-1b-v2-v12 | today WER % | 14.06 | 56.34 | 30.89 | 28.07 | 27.65 |
| canary-1b-v2-v12 | Δ WER | -0.35 [-1.05, +0.36] | -12.83 [-27.16, -2.96] ▼ | -3.97 [-9.68, -0.37] ▼ | -1.92 [-4.11, +0.16] | +1.58 [-0.27, +3.57] |
| canary-1b-v2-v12 | last word deleted % (today → DF3) | 2 → 4 | 16 → 14 | 11 → 10 | 7 → 7 | 3 → 2 |
| canary-1b-v2-v12 | first word deleted % (today → DF3) | 0 → 0 | 6 → 1 | 0 → 0 | 1 → 0 | 0 → 0 |
| canary-1b-v2-v12 | clips | 200 | 200 | 100 | 100 | 100 |
| parakeet-ultra | today WER % | 16.95 | 33.68 | 22.35 | 22.40 | 33.58 |
| parakeet-ultra | Δ WER | -0.46 [-0.97, +0.00] | -1.83 [-3.20, -0.51] ▼ | -0.64 [-1.79, +0.46] | +0.26 [-0.76, +1.30] | +0.43 [-1.21, +1.98] |
| parakeet-ultra | last word deleted % (today → DF3) | 4 → 5 | 20 → 18 | 9 → 8 | 7 → 7 | 3 → 3 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 6 → 1 | 3 → 0 | 2 → 0 | 0 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 4 → 4 (3 → 2) | 4 → 6 (3 → 4) | 1 → 4 (1 → 4) | 3 → 6 (3 → 6) | 3 → 3 (3 → 3) |
| missed | 0 → 1 (0 → 0) | 7 → 3 (6 → 2) | 1 → 0 (1 → 0) | 5 → 2 (5 → 2) | 31 → 23 (31 → 23) |
| median delay | 1.25 → 1.25 | 1.77 → 1.67 | 1.68 → 1.37 | 1.68 → 1.44 | 1.51 → 1.32 |

## nb (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| whisper-turbo | today WER % | 9.18 | 21.07 | 14.88 | 16.06 | 20.09 |
| whisper-turbo | Δ WER | +0.14 [-0.33, +0.60] | -1.13 [-2.55, +0.14] | -1.78 [-5.06, +0.18] | +0.49 [-0.67, +1.71] | -1.77 [-3.96, +0.09] |
| whisper-turbo | last word deleted % (today → DF3) | 2 → 2 | 5 → 3 | 2 → 2 | 4 → 2 | 3 → 2 |
| whisper-turbo | first word deleted % (today → DF3) | 0 → 0 | 2 → 0 | 0 → 0 | 1 → 0 | 0 → 0 |
| whisper-turbo | clips | 200 | 200 | 200 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 0 → 0 (0 → 0) | 10 → 10 (10 → 10) | 4 → 6 (4 → 6) | 1 → 3 (1 → 3) | 2 → 2 (2 → 2) |
| missed | 0 → 0 (0 → 0) | 2 → 2 (2 → 2) | 2 → 1 (2 → 1) | 3 → 0 (3 → 0) | 23 → 21 (23 → 21) |
| median delay | 1.24 → 1.25 ▲ | 1.64 → 1.33 | 1.56 → 1.28 | 1.52 → 1.37 | 1.52 → 1.42 |

## bg (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 13.19 | 29.39 | 24.08 | 24.18 | 23.59 |
| parakeet-ultra | Δ WER | +0.33 [-0.14, +0.79] | -2.14 [-3.28, -1.01] ▼ | -0.93 [-1.91, +0.05] | +0.00 [-2.13, +1.72] | +1.08 [-0.54, +2.83] |
| parakeet-ultra | last word deleted % (today → DF3) | 3 → 4 | 13 → 8 | 7 → 8 | 11 → 8 | 5 → 5 |
| parakeet-ultra | first word deleted % (today → DF3) | 2 → 2 | 6 → 2 | 0 → 0 | 2 → 0 | 1 → 1 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 1 (1 → 1) | 2 → 2 (2 → 2) | 0 → 1 (0 → 1) | 1 → 1 (1 → 1) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 4 → 2 (4 → 2) | 4 → 2 (4 → 2) | 4 → 1 (4 → 1) | 53 → 43 (53 → 43) |
| median delay | 1.24 → 1.24 | 1.83 → 1.41 | 1.76 → 1.41 | 1.67 → 1.37 | 1.46 → 1.30 |

## sk (WER; verdict: off)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 7.78 | 20.33 | 12.03 | 13.28 | 21.48 |
| parakeet-ultra | Δ WER | +0.39 [+0.08, +0.73] ▲ | -1.27 [-2.42, -0.20] ▼ | +0.00 [-1.00, +0.98] | +0.00 [-0.91, +0.92] | -1.39 [-3.26, +0.35] |
| parakeet-ultra | last word deleted % (today → DF3) | 1 → 2 | 11 → 8 | 7 → 6 | 6 → 5 | 2 → 3 |
| parakeet-ultra | first word deleted % (today → DF3) | 1 → 0 | 6 → 2 | 2 → 0 | 1 → 0 | 1 → 0 |
| parakeet-ultra | clips | 400 | 200 | 100 | 100 | 100 |
| whisper-turbo | today WER % | 10.19 | 29.09 | – | – | – |
| whisper-turbo | Δ WER | +0.10 [-0.64, +0.86] | -1.39 [-3.62, +0.65] | – | – | – |
| whisper-turbo | last word deleted % (today → DF3) | 2 → 1 | 7 → 7 | – | – | – |
| whisper-turbo | first word deleted % (today → DF3) | 0 → 0 | 3 → 2 | – | – | – |
| whisper-turbo | clips | 100 | 100 | – | – | – |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 1 (1 → 1) | 6 → 6 (6 → 6) | 1 → 2 (1 → 2) | 5 → 1 (5 → 1) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 4 → 4 (4 → 4) | 2 → 1 (2 → 1) | 2 → 1 (2 → 1) | 38 → 30 (38 → 30) |
| median delay | 1.25 → 1.25 | 1.77 → 1.39 | 1.74 → 1.29 | 1.58 → 1.38 | 1.43 → 1.39 |

## hr (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 10.64 | 29.96 | 19.11 | 20.06 | 17.66 |
| parakeet-ultra | Δ WER | +0.26 [-0.16, +0.68] | -2.35 [-3.80, -0.99] ▼ | -0.25 [-1.77, +1.04] | -1.05 [-2.28, +0.05] | +0.80 [-0.46, +2.12] |
| parakeet-ultra | last word deleted % (today → DF3) | 2 → 2 | 14 → 10 | 3 → 4 | 4 → 4 | 2 → 2 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 4 → 1 | 2 → 1 | 2 → 1 | 2 → 2 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 0 → 6 ▲ (0 → 0) | 2 → 2 (1 → 2) | 1 → 2 (0 → 0) | 0 → 2 (0 → 0) | 1 → 1 (0 → 0) |
| missed | 0 → 6 ▲ (0 → 0) | 4 → 2 (4 → 2) | 4 → 4 (3 → 2) | 2 → 3 (2 → 1) | 36 → 26 (36 → 25) |
| median delay | 1.27 → 1.23 | 2.11 → 1.85 | 2.16 → 1.44 | 1.80 → 1.38 | 2.76 → 1.94 |

## lt (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| canary-1b-v2-v12 | today WER % | 15.55 | 72.99 | 41.09 | 58.73 | 33.78 |
| canary-1b-v2-v12 | Δ WER | +0.85 [+0.00, +1.74] | +1.53 [-13.55, +18.39] | -3.44 [-8.15, +0.13] | -3.08 [-9.97, +1.69] | +16.31 [-3.72, +50.73] |
| canary-1b-v2-v12 | last word deleted % (today → DF3) | 2 → 1 | 26 → 20 | 8 → 6 | 13 → 13 | 8 → 6 |
| canary-1b-v2-v12 | first word deleted % (today → DF3) | 0 → 0 | 16 → 8 | 1 → 1 | 6 → 2 | 3 → 1 |
| canary-1b-v2-v12 | clips | 200 | 200 | 100 | 100 | 100 |
| parakeet-ultra | today WER % | 19.11 | 43.03 | 35.77 | 40.97 | 30.63 |
| parakeet-ultra | Δ WER | +0.50 [-0.23, +1.23] | -1.23 [-2.52, +0.00] | -0.24 [-2.05, +1.69] | -0.73 [-2.91, +1.28] | -1.39 [-3.22, +0.32] |
| parakeet-ultra | last word deleted % (today → DF3) | 2 → 2 | 16 → 13 | 9 → 4 | 7 → 2 | 3 → 2 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 2 → 0 | 0 → 0 | 0 → 0 | 0 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 0 → 1 (0 → 0) | 2 → 0 (1 → 0) | 0 → 0 (0 → 0) | 1 → 1 (0 → 0) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 4 → 2 (4 → 2) | 1 → 0 (1 → 0) | 1 → 1 (0 → 0) | 43 → 31 (43 → 31) |
| median delay | 1.26 → 1.24 | 1.92 → 1.60 | 1.75 → 1.38 | 1.44 → 1.37 | 2.11 → 1.37 |

## sl (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| canary-1b-v2-v12 | today WER % | 14.53 | 46.24 | 31.90 | 43.85 | 35.19 |
| canary-1b-v2-v12 | Δ WER | -0.10 [-1.49, +1.00] | -5.48 [-9.12, -2.58] ▼ | -2.68 [-4.91, -0.61] ▼ | -4.35 [-13.38, +5.05] | +1.22 [-2.55, +5.32] |
| canary-1b-v2-v12 | last word deleted % (today → DF3) | 0 → 2 | 27 → 23 | 14 → 11 | 12 → 14 | 11 → 8 |
| canary-1b-v2-v12 | first word deleted % (today → DF3) | 0 → 0 | 18 → 12 | 6 → 2 | 5 → 3 | 5 → 3 |
| canary-1b-v2-v12 | clips | 200 | 200 | 100 | 100 | 100 |
| parakeet-ultra | today WER % | 20.98 | 43.33 | 33.27 | 40.81 | 36.66 |
| parakeet-ultra | Δ WER | +0.57 [-0.10, +1.25] | -1.95 [-3.57, -0.37] ▼ | -0.10 [-1.69, +1.36] | -0.86 [-3.29, +1.32] | -0.86 [-3.02, +1.23] |
| parakeet-ultra | last word deleted % (today → DF3) | 2 → 2 | 21 → 18 | 8 → 7 | 16 → 11 | 11 → 10 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 9 → 2 | 1 → 0 | 1 → 0 | 1 → 1 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 1 (1 → 1) | 4 → 0 (3 → 0) | 1 → 2 (1 → 2) | 2 → 1 (2 → 1) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 7 → 3 (7 → 3) | 2 → 0 (2 → 0) | 4 → 3 (4 → 3) | 43 → 35 (43 → 35) |
| median delay | 1.28 → 1.25 | 1.92 → 1.52 | 1.88 → 1.35 | 1.55 → 1.42 | 2.41 → 1.89 |

## lv (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| canary-1b-v2-v12 | today WER % | 16.31 | 52.80 | 34.26 | 41.05 | 39.55 |
| canary-1b-v2-v12 | Δ WER | +0.16 [-0.63, +0.95] | -3.19 [-9.73, +4.02] | +1.02 [-5.17, +11.33] | +0.21 [-10.35, +14.47] | -1.34 [-3.73, +1.08] |
| canary-1b-v2-v12 | last word deleted % (today → DF3) | 0 → 1 | 28 → 21 | 14 → 10 | 16 → 16 | 13 → 12 |
| canary-1b-v2-v12 | first word deleted % (today → DF3) | 0 → 0 | 24 → 14 | 11 → 5 | 11 → 6 | 5 → 4 |
| canary-1b-v2-v12 | clips | 200 | 200 | 100 | 100 | 100 |
| parakeet-ultra | today WER % | 19.57 | 38.15 | 28.17 | 31.53 | 33.46 |
| parakeet-ultra | Δ WER | +0.08 [-0.45, +0.60] | -3.03 [-4.42, -1.71] ▼ | -0.59 [-1.74, +0.54] | -1.39 [-2.58, -0.31] ▼ | -1.44 [-3.07, +0.11] |
| parakeet-ultra | last word deleted % (today → DF3) | 1 → 2 | 6 → 4 | 5 → 7 | 6 → 3 | 2 → 2 |
| parakeet-ultra | first word deleted % (today → DF3) | 0 → 0 | 9 → 2 | 6 → 0 | 7 → 0 | 1 → 2 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 3 → 3 (3 → 3) | 4 → 4 (4 → 4) | 2 → 3 (2 → 3) | 1 → 1 (1 → 1) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 4 → 3 (4 → 3) | 2 → 2 (2 → 2) | 2 → 0 (2 → 0) | 43 → 36 (43 → 36) |
| median delay | 1.25 → 1.24 | 1.86 → 1.43 | 1.71 → 1.28 | 1.80 → 1.38 | 2.08 → 1.29 |

## et (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 15.52 | 31.08 | 23.41 | 24.13 | 25.39 |
| parakeet-ultra | Δ WER | +0.27 [-0.22, +0.77] | -2.55 [-3.95, -1.24] ▼ | -0.96 [-2.39, +0.44] | +0.24 [-1.09, +1.62] | -1.56 [-4.11, +0.42] |
| parakeet-ultra | last word deleted % (today → DF3) | 4 → 4 | 10 → 7 | 5 → 4 | 6 → 7 | 8 → 6 |
| parakeet-ultra | first word deleted % (today → DF3) | 1 → 0 | 6 → 1 | 3 → 1 | 2 → 3 | 1 → 1 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 1 → 1 (1 → 1) | 1 → 0 (1 → 0) | 1 → 1 (1 → 1) | 1 → 0 (1 → 0) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 2 → 1 (2 → 1) | 9 → 5 (9 → 5) | 0 → 0 (0 → 0) | 45 → 41 (45 → 41) |
| median delay | 1.26 → 1.24 | 2.03 → 1.68 | 2.24 → 1.32 | 1.59 → 1.31 | 2.69 → 1.67 |

## mt (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|---|
| parakeet-ultra | today WER % | 17.92 | 35.52 | 25.77 | 28.75 | 33.03 |
| parakeet-ultra | Δ WER | -0.32 [-0.88, +0.23] | -1.92 [-3.20, -0.75] ▼ | -0.29 [-1.53, +0.90] | -2.01 [-4.10, -0.17] ▼ | -1.26 [-2.88, +0.30] |
| parakeet-ultra | last word deleted % (today → DF3) | 2 → 2 | 15 → 11 | 6 → 9 | 8 → 6 | 1 → 2 |
| parakeet-ultra | first word deleted % (today → DF3) | 1 → 2 | 9 → 0 | 2 → 2 | 1 → 0 | 0 → 0 |
| parakeet-ultra | clips | 200 | 200 | 100 | 100 | 100 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 13 → 11 (2 → 0) | 10 → 10 (5 → 3) | 7 → 10 (3 → 4) | 14 → 13 (2 → 1) | 5 → 4 (0 → 1) |
| missed | 0 → 11 ▲ (0 → 0) | 8 → 8 (4 → 1) | 6 → 6 (1 → 1) | 14 → 13 (4 → 1) | 29 → 27 (28 → 25) |
| median delay | 1.25 → 1.25 | 1.90 → 1.56 | 1.73 → 1.30 | 1.53 → 1.41 | 1.42 → 1.30 |

## ur (WER; verdict: off)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| whisper-turbo | today WER % | 23.75 | 34.93 | 29.16 | 31.16 | 30.56 | 36.08 | 39.75 | 41.34 | 58.41 |
| whisper-turbo | Δ WER | -0.50 [-1.04, +0.04] | -1.72 [-3.01, -0.52] ▼ | -1.16 [-2.13, -0.21] ▼ | -0.60 [-1.69, +0.47] | -0.98 [-2.16, +0.14] | +0.47 [-0.82, +1.77] | +2.98 [+0.06, +5.91] ▲ | +7.16 [+0.84, +17.61] ▲ | +4.00 [+1.86, +6.32] ▲ |
| whisper-turbo | last word deleted % (today → DF3) | 2 → 2 | 6 → 6 | 5 → 5 | 4 → 3 | 2 → 4 | 2 → 4 | 12 → 12 | 8 → 11 | 26 → 30 |
| whisper-turbo | first word deleted % (today → DF3) | 0 → 0 | 5 → 0 | 4 → 1 | 1 → 0 | 0 → 0 | 0 → 0 | 0 → 0 | 0 → 1 | 0 → 0 |
| whisper-turbo | clips | 200 | 200 | 100 | 100 | 100 | 200 | 200 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 0 → 0 (0 → 0) | 1 → 1 (1 → 1) | 0 → 0 (0 → 0) | 0 → 0 (0 → 0) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 4 → 2 (4 → 2) | 4 → 2 (4 → 2) | 2 → 4 (2 → 4) | 78 → 60 (78 → 60) |
| median delay | 1.24 → 1.24 | 1.84 → 1.36 | 1.88 → 1.28 | 1.61 → 1.37 | 3.25 → 2.54 |

## ta (WER; verdict: on)

| engine | row | clean | road0 | road5 | kitchen5 | tv5 | svq-clean | svq-speech | svq-media | svq-traffic |
|---|---|---|---|---|---|---|---|---|---|---|
| whisper-turbo | today WER % | 71.32 | 88.83 | 84.96 | 82.90 | 80.60 | 67.99 | 63.28 | 84.40 | 84.72 |
| whisper-turbo | Δ WER | +1.25 [-0.58, +3.12] | -1.58 [-3.82, +0.78] | -1.53 [-4.38, +1.70] | -0.41 [-2.61, +1.84] | -0.18 [-2.70, +2.12] | +2.18 [-0.16, +4.58] | +1.98 [-0.49, +4.82] | +1.63 [-1.54, +4.85] | +1.93 [-1.91, +5.89] |
| whisper-turbo | last word deleted % (today → DF3) | 14 → 15 | 35 → 26 | 27 → 23 | 23 → 21 | 25 → 17 | 10 → 12 | 9 → 8 | 12 → 14 | 16 → 16 |
| whisper-turbo | first word deleted % (today → DF3) | 1 → 0 | 3 → 2 | 5 → 1 | 3 → 1 | 2 → 1 | 0 → 0 | 1 → 1 | 0 → 0 | 2 → 1 |
| whisper-turbo | clips | 200 | 200 | 100 | 100 | 100 | 200 | 400 | 200 | 200 |

End of dictation, Pause 1.2 s (today → DF3): early ends %, missed ends % (against #166's reference; against DF3's in brackets), median end delay s.

| row | clean | road0 | road5 | kitchen5 | tv5 |
|---|---|---|---|---|---|
| early | 2 → 2 (2 → 2) | 8 → 4 (8 → 4) | 3 → 2 (3 → 2) | 6 → 1 (6 → 1) | 0 → 0 (0 → 0) |
| missed | 0 → 0 (0 → 0) | 6 → 3 (6 → 3) | 4 → 2 (4 → 2) | 3 → 2 (3 → 2) | 52 → 42 (52 → 42) |
| median delay | 1.25 → 1.24 | 1.95 → 1.76 | 1.85 → 1.36 | 1.88 → 1.37 | 1.90 → 1.66 |

