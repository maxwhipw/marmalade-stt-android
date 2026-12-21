# Fluid Speech Mini on a Pixel 6a: speed, memory and accuracy against Parakeet Ultra, October 2026 (#110)

#107 found Fluid Speech Mini as accurate as Parakeet Ultra on every English set, a third better with another voice in
the room, at 46 % of Ultra's download, and 0.78–0.92× Ultra's decode time on the host, in our int8-compute build
(`tools/fluid/wrap.py`). Its one open condition was that the speed holds on an Arm phone. This run measures it on the
Pixel 6a through the app's own code (the debug speed bench), interleaved with Ultra.

## Answers

- **The int8-compute build's speed does not hold on Arm.** On the 6a it decodes **1.26–1.46× slower than Ultra**
  (paired, clip by clip), where the host had it 0.8–0.9×. The slow part is its 118 2-bit layers: ONNX Runtime 1.28 runs
  them on its newer NEON dot-product kernel, while 4-bit layers go to Arm's KleidiAI kernels.
- **The same weights stored as 4-bit run at Ultra's speed.** `tools/fluid/repack4.py` stores every 2-bit layer as
  4-bit, exactly (q4 = q2 + 6 with the same scales), so all 264 layers take the 4-bit kernels. That build decodes at
  **0.94–1.06× Ultra's time**: as fast as Ultra, not faster. The encoder grows from 274 to 328 MB; the whole download
  is 364 MB against Ultra's 671.
- **Memory: about 0.6× Ultra's** in both builds: the 4-bit build's own memory over a speed run (27 s utterances
  included, arena on) is 916 MB against Ultra's 1537; on first decodes 722 against 1238, and 559 against 859 lean.
- **Accuracy holds on the phone.** Over 200 real clips decoded on the 6a, the 4-bit build writes the same as the
  int8-compute build (LibriSpeech test-other 3.98 vs 4.05, SVQ background speech 14.40 vs 14.40; 182 of 200 texts
  identical). Both are ahead of Ultra (4.56, 17.73) in the same direction as #107's host results, though not
  significantly on 100 clips per set. Arm's 4-bit kernels round scales to bf16; that
  costs nothing measurable.
- **The packed kernels do run.** With ONNX Runtime's weight prepacking turned off, the int8-compute build is 3.5×
  slower and the 4-bit one 4.5× (Ultra 1.3×), and ORT's verbose log puts every node on the CPU provider. The app's
  sherpa-onnx + ORT 1.28 build loads and runs `MatMulNBits` at both widths.
- **End of speech → Final in live sessions** is longer than Ultra's on 5–10 s utterances (1.34–1.36×, +0.5–0.9 s)
  even for the 4-bit build, although whole-utterance decodes take the same time. It is thread contention: with
  ONNX Runtime's thread spinning off (`cpu-nospin`), the 4-bit build's Final comes as soon as Ultra's or sooner.
  See "Live sessions".

So: **yes for the 4-bit build, no for the int8-compute build as #107 specified it.** If Fluid is adopted, ship the
4-bit repack.

## Pixel 6a results

Medians over every undisturbed turn of the seven speed runs (`pooled.py`; n = timed decodes or session clips per
length; Ultra and int8c ran in all 7, the 4-bit build in runs 3–7):

| Engine | Files | Load s | Own MB | RTF 5 / 10 / 20 / 27 s | First partial s 5 / 10 / 20 / 27 s | End of speech → Final s 5 / 10 / 20 / 27 s |
|---|---|---|---|---|---|---|
| Parakeet Ultra | 671 MB | 4.3 | 1537 | 0.182 / 0.152 / 0.189 / 0.197 (n = 63, 63, 63, 42) | 0.39 / 0.38 / 0.39 / 0.39 | 1.67 / 2.29 / 3.94 / 5.34 (n = 21, 21, 21, 14) |
| Fluid int8c (#107's build) | 310 MB | 4.4 | 882 | 0.249 / 0.225 / 0.259 / 0.265 (63, 63, 63, 42) | 0.40 / 0.37 / 1.23 / 0.37 | 2.36 / 3.36 / 5.35 / 7.45 (21, 21, 21, 14) |
| **Fluid 4-bit** (`repack4.py`) | 364 MB | 4.8 | 916 | 0.174 / 0.161 / 0.189 / 0.201 (45, 45, 45, 30) | 0.35 / 0.34 / 1.10 / 0.37 | 2.21 / 3.21 / 3.91 / 5.82 (15, 15, 15, 10) |

Paired, clip by clip against Ultra in the same run (`paired.py`; geometric mean over runs, range of the per-run
values):

| Engine | Runs | Decode × Ultra, 5 / 10 / 20 / 27 s | End of speech → Final × Ultra |
|---|---|---|---|
| Fluid int8c | 7 | 1.39 (1.15–1.80) / 1.46 (1.32–1.59) / 1.33 (1.22–1.52) / 1.26 (1.10–1.41) | 1.46 / 1.43 / 1.31 / 1.44 |
| Fluid 4-bit | 5 | 0.94 (0.78–1.02) / 1.06 (0.96–1.25) / 1.01 (0.95–1.08) / 0.99 (0.83–1.05) | 1.34 / 1.36 / 0.99 / 1.12 |

First decodes (each clip once, shuffled, #47), own memory at the 27 s clips, and `summarize.py --kotlin`'s cost
against Ultra with the arena:

| Engine | RTF pooled, arena on / off | Cost × Ultra | Own MB, arena on / off | Lean cost factor |
|---|---|---|---|---|
| Parakeet Ultra | 0.163 / 0.208 | 1.00 | 1238 / 859 | 1.28 |
| Fluid int8c | 0.214 / 0.256 | 1.31 | 701 / 522 | 1.19 |
| Fluid 4-bit | 0.160 / 0.181 | 0.98 | 722 / 559 | 1.13 |

- **Prepack control** (3 clips × 3, `summarize.py --sweep`): without weight prepacking, int8c is 3.50× slower,
  the 4-bit build 4.55×, Ultra 1.32×. So both Fluid builds run on prepacked (packed-kernel) weights normally.
- **Transcripts:** the two Fluid builds wrote identical text for all 11 speed clips; their LibriSpeech WER on these
  clips equals Ultra's (2.3 %).
- **First partial at 20 s** is ~1.1–1.2 s for both Fluid builds against 0.4 s for Ultra: on two of the three 20 s
  clips (`ls20-2`, `ls20-3`) Fluid writes nothing for its first partials; Ultra does the same on `ls20-2` (1.3–1.4 s
  in every run) but not on `ls20-3`. Its other first partials are as quick as Ultra's.
- **Load:** 4.3–4.8 s for all three in the service. In the keyboard smoke, a cold first listen was ready after
  3.2 s (Ultra), 3.5 s (int8c), 4.0 s (4-bit).
- **Keyboard smoke:** all three typed ls10-1 correctly into FUTO's test field through our voice keyboard (one cold
  and three warm opens each, top-app). Warm, the first partial came 0.15–0.25 s after speech began for all three.
  The keyboard keeps listening until the user stops it, so the smoke has no Final latency.
- **6a model for `SpeedBudget.REFERENCE`** (Pixel 8a units; #60's scaling by Ultra's REFERENCE / Ultra's own peak,
  + 180 MB): Fluid 4-bit ≈ `EngineSpeed(0.98, 1070, LeanMode(830, 1.13))`. A Pixel 8a first-decode run would
  replace this.

## Accuracy on the phone

200 real clips decoded on the 6a by the app (`acc`; `paired_wer.py`, the app's word normalisation, so number
formats count; differences are paired bootstraps):

| Set | n (words) | Ultra | Fluid int8c | Fluid 4-bit | 4-bit − int8c | 4-bit − Ultra | 4-bit = int8c text |
|---|---|---|---|---|---|---|---|
| LibriSpeech test-other | 100 (1556) | 4.56 | 4.05 | 3.98 | −0.06 (−0.21 … +0.00) | −0.58 (−1.45 … +0.19) | 95 / 100 |
| SVQ background speech | 100 (722) | 17.73 | 14.40 | 14.40 | +0.00 (−1.29 … +1.36) | −3.32 (−8.46 … +0.71) | 87 / 100 |

The 4-bit repack costs nothing on the phone's own kernels (Arm's 4-bit KleidiAI path rounds scales to bf16, which
the host can't reproduce). Against Ultra, 100 clips per set give wide intervals; the direction matches #107's
host results on 200–300 clips per set, where Fluid's lead was significant.

## Live sessions

Bench sessions play each clip in real time through the app's offline session (Silero VAD, partial re-decodes
every 200 ms, Smart Turn), so the recognizer's ONNX Runtime threads share the service's six cores (2 A76, 4 A55)
with the VAD and turn models. The 4-bit build decodes whole utterances as fast as Ultra but got fewer live
partials (e.g. 6–7 against 8–9 on 20 s clips) and a later Final on short utterances.

Two runs (`nospin1`, `nospin2`: Ultra and the 4-bit build, the six 5 and 10 s clips, once each per run, with ORT's
thread spinning on (`cpu`, the app's default) and off (`cpu-nospin`); medians, n = 6):

| Engine | Tuning | RTF 5 / 10 s | End of speech → Final s 5 / 10 s |
|---|---|---|---|
| Parakeet Ultra | cpu | 0.169 / 0.141 | 1.77 / 2.36 |
| Fluid 4-bit | cpu | 0.189 / 0.154 | 2.07 / 2.74 |
| Parakeet Ultra | cpu-nospin | 0.177 / 0.149 | 1.91 / 2.34 |
| Fluid 4-bit | cpu-nospin | 0.146 / 0.140 | 1.67 / 2.26 |

With spinning off, Fluid's Final latency is Ultra's or better, and Ultra loses a little. So the gap is how
KleidiAI's kernels share cores with spinning threads, not the model. If Fluid ships, measure `cpu-nospin` for it
(per-engine tuning, or in the app in front, where it has all eight cores) before deciding its default. Small
samples (n = 6 per cell); the int8c build wasn't in these runs.

## Method

- **Phone:** Google Pixel 6a (Tensor G1: 2 Cortex-X1, 2 A76, 4 A55; dot product, no i8mm), Android 14, wired USB to
  marmalade, on the charger (78 %, battery 36–40 °C, thermal status 0–1), screen off. The bench service runs outside
  Android's top-app cpuset: its threads may use cores 0–5 (both A76 and the four A55, no X1), so absolute speeds are
  slower than in the app in front; ratios between engines hold.
- **App:** this branch's debug build as its own package (`-PdebugIdSuffix=.fluid110`, `app.marmalade.stt.fluid110`)
  so it couldn't touch another session's debug install. The candidates are debug-only catalog entries
  (`app/src/debug/.../install/DebugEngines.kt`): `fluid-speech-mini` (the int8-compute build from #107,
  sha256 `bff69e64…` for the encoder) and `fluid-speech-mini-4bit` (`repack4.py` on it, `63ebd14c…`). Files pushed
  with `adb push` and installed by the app's installer (sha256 checked). Ultra is the shipped v1 files. 4 threads,
  ORT tuning `cpu` (arena on, as a 6 GB phone runs Ultra), the app's sherpa-onnx and ONNX Runtime 1.28.
- **Speed runs** (`speed1`–`speed7`): the 11 LibriSpeech test-clean clips of 5, 10, 20 and 27 s (`ls05/10/20/28-*`),
  3 timed decodes each after a warm-up, then each `ls` clip played in real time through a live session (first
  partial, end of speech → last Final). Engines in a shuffled order per run with 60 s cool-downs. Runs 1–2 had
  Ultra and the int8-compute build; runs 3–7 all three.
- **First decodes** (`first`): each clip once, shuffled, after a silence warm-up, with the arena on and off (#47).
- **Prepack control** (`prepack`): `cpu` against `cpu-noprepack` (`session.disable_prepacking`), 3 clips × 3.
- **Accuracy** (`acc`): the first 100 utterances of the harness's `ls-other` (LibriSpeech test-other) and
  `svq-bgspeech` (Google SVQ, background speech) manifests, resampled to 16 kHz WAV, decoded once each per engine.
  Scored on the host with the app's normalisation (lower case, punctuation dropped; number formats count), paired
  bootstrap over utterances (2000 resamples).
- **Keyboard smoke**: the debug IME over FUTO Keyboard's "Try typing here" field, the mic replaced by a recorded clip
  (`ClipMic`, `files/debug-mic/clip.wav`: ls10-1, 11 s), so nothing played through the speaker.

```sh
export ANDROID_SERIAL=<6a serial> PKG=app.marmalade.stt.fluid110
./gradlew -PabiFilters=arm64-v8a -PdebugIdSuffix=.fluid110 :app:assembleFdroidDebug
# encoder for the 4-bit build: venv-fluid/bin/python tools/fluid/repack4.py <out-int8compute>/encoder.onnx <dir>/encoder.onnx
OUT=results tools/speed-bench/run.sh --es tag speedN --el seed N \
  --es engines parakeet-ultra,fluid-speech-mini,fluid-speech-mini-4bit \
  --es clips ls05-1,ls05-2,ls05-3,ls10-1,ls10-2,ls10-3,ls20-1,ls20-2,ls20-3,ls28-1,ls28-2 --ei repeats 3
python3 tools/speed-bench/paired.py docs/benchmarks/2026-10-fluid-pixel6a/speed*.json --base parakeet-ultra
python3 tools/speed-bench/pooled.py docs/benchmarks/2026-10-fluid-pixel6a/speed*.json
python3 tools/speed-bench/summarize.py docs/benchmarks/2026-10-fluid-pixel6a/first-*.json --kotlin
python3 tools/speed-bench/summarize.py docs/benchmarks/2026-10-fluid-pixel6a/prepack-*.json --sweep
```

The result files are in `2026-10-fluid-pixel6a/`.
