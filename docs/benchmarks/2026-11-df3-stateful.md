# DeepFilterNet3 as one stateful graph, November 2026 (#169)

The app's "Reduce background noise" path (`Df3Denoiser`, `docs/ARCHITECTURE.md` step 2) needs
DeepFilterNet3 as a graph ONNX Runtime can stream: the published graphs keep no state between calls.
`tools/df3-export` exports the released checkpoint (v0.5.6, `model_120.ckpt.best`) as one graph with
every state as an input and an output, and checks it. This note has the checks, the export in #166's
cleanup bench as the app runs it, its cost on a Pixel 6a, and a study of the end-of-dictation gate for
the three languages #172 left off only because of it.

**Answers:**

- **The export is DeepFilterNet3, to the last bit that matters.** On 30 whole clips (342 s) every
  output sample is within one 16-bit step of the `deep-filter` binary #166 and #172 benched, and
  99.80 % are identical.
- **In the bench it scores as #166's DF3 did**, once its delay is allowed for: Parakeet Ultra, 200
  clips per cell, no cell differs significantly from the bench's own DF3.
- **The app's path adds 41 ms of delay** (the resampler's first hop, 178 samples, plus DF3's own 480
  at 16 kHz). Uncompensated, as the app will run it, it costs a little on road noise at 0 dB (+0.88
  WER points against the delay-free DF3) and gains on TV at 0 dB (−2.17); both still sit inside #166's
  intervals for DF3 against today.
- **On a Pixel 6a it costs 4–5 % of one core alone, 8 % next to an engine,** slightly less than the
  published graphs, which leave the STFT, features and resynthesis to the caller.
- **No small gate change rescues French, German and Turkish cleanly.** Lowering Silero's threshold
  doesn't help; 1.4 s of silence while DF3 is on leaves no cell significantly worse but only shrinks
  their extra early ends, and makes every clean-speech dictation end 0.2 s later.

## The export

| | |
|---|---|
| file | `df3_stream.onnx`, 8,784,321 bytes, SHA-256 `e3badf556db6b7c646a9549fb6d55b9c083a00da8068eb186b9e8d20d17822c8` |
| inputs | `audio` `[n]` (48 kHz, whole 480-sample frames), `state` `[31240]` (all zeros: a fresh stream), `atten_lim_db` `[1]` |
| outputs | `enhanced` `[n]`, `new_state` `[31240]`, `lsnr` |
| inside | the STFT and its inverse (a four-step DFT, 32 × 30), the ERB and spectral features with their running norms, the three networks, the deep filter, the attenuation cap |
| delay | 1440 samples at 48 kHz (the STFT's 480 plus two frames of look-ahead), as `deep-filter` before its `-D` cut |

The file is kept off git (it is our own conversion of a downloadable checkpoint; NOTICE.md pins it).

## Parity

- **Against `deep-filter` 0.5.6** (the bench's DF3, 16-bit output after its delay cut): 30 clips,
  10 each from #166's clean, road 0 dB and TV 0 dB cells. Every sample within 1 LSB; 99.80 % equal.
  The export mirrors libDF's silent-frame rule (a frame under −70 dBFS is zeros and leaves the state
  alone) and the binary's truncating 16-bit write.
- **Against DeepFilterNet's PyTorch model** (offline, whole clip): after a start-up transient the
  difference is 100–133 dB below the signal (float level). The first seconds differ by 22–60 dB
  because the offline model drops two look-ahead frames that streaming runs through its GRUs; the
  transient decays over 60–90 s of a long stream. `deep-filter` streams too, and the export matches
  it from the first sample.
- **Ten-frame calls against one call over the whole clip:** largest difference 2.2e-8.

## In the cleanup bench

#166's harness, Parakeet Ultra (v15 files), 200 clips per cell, WER points, paired 95 % bootstrap
intervals. `softagc` is today's audio; `df3-al6` is `deep-filter -D -a 6` (#166's DF3); `df3s` is the
export run as the app runs it (16 → 48 kHz with the app's resampler, ten frames per call, back to 16
kHz), with the app's 41 ms delay; `df3sD` is the same with that delay cut. The regenerated `softagc`
and `df3-al6` reproduce #166's rows exactly.

| cell | softagc WER | df3-al6 − softagc (#166) | df3s − softagc | df3s − df3-al6 | df3sD − df3-al6 |
|---|---|---|---|---|---|
| clean | 5.13 | +0.09 [−0.18, +0.35] | −0.12 [−0.54, +0.25] | −0.21 [−0.59, +0.18] | +0.15 [−0.06, +0.41] |
| road 0 dB | 15.45 | −2.52 [−4.06, −1.21] | −1.64 [−3.30, −0.08] | +0.88 [+0.13, +1.71] | +0.50 [−0.32, +1.38] |
| TV 0 dB | 34.58 | −9.06 [−12.37, −5.90] | −11.23 [−15.04, −7.93] | −2.17 [−3.84, −0.55] | −0.03 [−1.26, +1.17] |

With the delay cut, the app's path matches the bench's DF3 in every cell, so the resampler and the
graph change nothing; the two differences in `df3s − df3-al6` come from the 41 ms delay alone (it
moves where Silero cuts each segment). The ASR effect of that delay is within #166's intervals.

## Cost on a Pixel 6a

`tools/cleanup-phone`'s `ort_hop_bench`, ONNX Runtime 1.28.0, one thread, ten frames (one 100 ms hop)
per call, phone at 34–35 °C, quartiles of milliseconds per hop:

| | alone | next to Parakeet 110M's encoder |
|---|---|---|
| stateful export (the whole path) | 4.16 / 4.60 / 5.35 | 8.3 (8.1 % of a core) |
| published graphs (networks only) | 3.83 / 4.20 / 4.52 | 9.2 (9.3 %) |

Next to DF3 the engine's encoder runs about 25 % slower (312 → 392 ms per call). One frame per call
costs 2.1 ms per 10 ms (21 %): the per-call overhead dominates, so the app batches ten. Warmer runs
(up to 40 °C) were noisier but not different in kind. The Kotlin resampler's own cost on the phone
is not measured.

## The gate in French, German and Turkish

#172 left French, German and Turkish off only because, with road noise at 5 dB, the end-of-dictation
gate (Pause, 1.2 s of silence) ended a dictation before its last stretch of speech more often with
DF3 on. Could a small gate change, made only while DF3 is on, undo that without costing elsewhere?
`tools/df3-export/gate_tweak.py` replays the gate on #172's streams (today's audio and DF3 at 6 dB,
regenerated; today's gate on both reproduces #172's turn rows exactly, 7200 of 7200 clips each) with
the DF3 stream's Silero threshold (0.5, 0.45, 0.4, 0.35) or minimum silence (1.2, 1.3, 1.4, 1.5 s)
changed. Cells: road 5 dB in all 38 languages; clean, kitchen 5 dB and TV 5 dB in fr de tr es it pl
nl (100 or 200 clips per cell, as #172 ran them); and #166's English clean, road 0/5, TV 0/5 and
kitchen 10 dB cells (200 clips each): 65 cells. Each variant is judged against today as #172 judged
the gate (early ends against both references, missed ends, median end delay; 95 % paired
bootstrap). Full tables:
[2026-11-df3-stateful-gate-tables.md](2026-11-df3-stateful-gate-tables.md).

**Answers:**

- **A lower Silero threshold doesn't help.** German and Turkish stay significantly worse at every
  threshold down to 0.35, and new early-end losses appear elsewhere (Japanese and Norwegian at 0.45;
  Danish and Norwegian at 0.4; five more cells at 0.35).
- **1.4 s of silence while DF3 is on is the only variant with no cell significantly worse**, among
  the 65. It shrinks the three rises but doesn't remove them: early ends at road 5 dB, today → DF3
  now → DF3 at 1.4 s, are fr 1.5 → 4.5 → 4.0 %, de 6.5 → 10.5 → 9.5 %, tr 3.5 → 7.5 → 6.0 % (200
  clips each; the remaining +2.5 to +3.0 points are no longer significant). Across all 38 languages'
  road 5 dB cells the mean early-end rate goes 2.59 % today → 3.22 % with DF3 → 2.33 % at 1.4 s.
- **Its cost is time.** On clean speech, where DF3 changes nothing, every dictation ends about 0.2 s
  later than today (median 1.24 → 1.44 s; English 1.25 → 1.42 s). In noise DF3 still ends dictations
  sooner than today, but by about half as much (road 5 dB median −0.41 → −0.21 s), and some of its
  gain on TV noise goes (dictations that never end on their own, English TV 5 dB: today 91 %, DF3
  75.5 %, DF3 at 1.4 s 79.5 %).
- 1.3 s leaves Turkish significantly worse; 1.5 s makes clean speech's end delay significantly
  longer (+0.27 s in English). Threshold 0.4 with 1.4 s brings fr/de/tr closest to today (2.0, 8.0,
  5.5 %) but costs missed ends and delay in four other cells.

Not measured: a longer silence only while the noise floor is high, which would avoid the clean-speech
cost; and how a DF3-only change would sit with the user's minimum-silence setting (0.3–1.5 s).
