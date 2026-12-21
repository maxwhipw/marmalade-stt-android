# Cohere Nano with a smaller encoder on a Pixel 6a (#230)

Pixel 6a (Tensor G1, Android 14, 5.7 GB RAM), 2026-12-19, on USB power (not charging, battery 76 %), screen off,
thermal status 0 throughout. Debug builds of child/230 (`-PdebugIdSuffix=.c230`, their own package) with
`DebugEngines`' `cohere-transcribe-2-nano-q4`, the shipped Nano (engines repo v19's files) and Parakeet Ultra
(the shipped 4-bit encoder) in the same runs. Two candidate files, two runs each:

- `c230-*.json`: the calibrated 4-bit encoder (`q4imx` in `2026-12-nano-quant.md`, 232 MB).
- `c230b-*.json`: the mixed 4/8-bit encoder that passed the accuracy check (`q4c`, 268 MB).

Both with the shipped 8-bit decoder and tokens. `tools/speed-bench`'s service, 4 threads, `--ez shuffleClips true
--ei repeats 1` (first decodes), clips `ls05-1`, `ls05-2`, `ls28-1`, `ls28-2`, `--es language en`, tunings `cpu`
(arena on, what users get) and `cpu-noarena` (lean), sessions off; seeds 230 and 231.

| Engine | Tuning | Load, s | Decode × shipped Nano, ~5 s / ~27 s | Own memory, MB (two runs) |
|---|---|---|---|---|
| Nano, shipped 8-bit | arena | 4.0–4.2 | 1 | 969, 976 · 985, 1024 |
| Nano, 4-bit (`q4imx`) | arena | 3.6 | 0.95 (0.85–1.05) / 0.90 (0.89–0.90) | 700, 728 |
| **Nano, 4/8-bit (`q4c`)** | arena | 3.7 | **0.91 (0.90–0.92) / 0.92** | **770, 792** |
| Parakeet Ultra | arena | 4.2–4.3 | 1.01–1.05 / 0.97 | 807, 880 · 831, 887 |
| Nano, shipped 8-bit | lean | 4.4–6.6 | 1 | 861, 875 · 873, 821 |
| Nano, 4-bit (`q4imx`) | lean | 3.7–3.9 | 0.85 (0.83–0.88) / 0.92 (0.86–0.99) | 565, 560 |
| **Nano, 4/8-bit (`q4c`)** | lean | 3.7–4.0 | **0.91 (0.90–0.92) / 0.93 (0.90–0.95)** | **627, 627** |
| Parakeet Ultra | lean | 4.0–5.0 | 0.99–1.04 / 0.97–0.98 | 655, 645 · 716, 614 |

Own memory is the process peak minus its baseline (the 28 s clips included); decode ratios are
`paired.py --base cohere-transcribe-2-nano` per pair of runs (geometric mean of per-clip ratios, range over the
two runs). `summarize.py --kotlin`, in each pair's own units (Ultra = 1.00):

```
# c230-*  (q4imx)
"cohere-transcribe-2-nano" to EngineSpeed(1.02, 1160, LeanMode(1060, 1.24)), // 2+2 turns
"cohere-transcribe-2-nano-q4" to EngineSpeed(0.93, 910, LeanMode(750, 1.25)), // 2+2 turns
SttEngineCatalog.PARAKEET_ULTRA to EngineSpeed(1.00, 1060, LeanMode(840, 1.22)), // 2+2 turns
# c230b-* (q4c)
"cohere-transcribe-2-nano" to EngineSpeed(1.01, 1210, LeanMode(1060, 1.22)), // 2+2 turns
"cohere-transcribe-2-nano-q4" to EngineSpeed(0.93, 980, LeanMode(810, 1.23)), // 2+2 turns
SttEngineCatalog.PARAKEET_ULTRA to EngineSpeed(1.00, 1070, LeanMode(900, 1.22)), // 2+2 turns
```

`2026-12-nano-quant.md` scales them to `SpeedBudget.REFERENCE`.
