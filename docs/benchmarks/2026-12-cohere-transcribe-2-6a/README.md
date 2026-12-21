# Cohere Transcribe 2.0 and 2.0 Nano on a Pixel 6a (#199)

Pixel 6a (Tensor G1, Android 14, 5.7 GB RAM), 2026-12-08, on USB power (plugged in, not charging; battery 74 → 73 %
over the session). The engines are the debug-only candidates `cohere-transcribe-2-nano` (Nano, int8) and
`cohere-transcribe-2` (2B, int8) of `tools/cohere2/PACKAGING.md`, run by the app's own code (sherpa-onnx with
patch 0013, ONNX Runtime 1.28.0) in a debug build with its own package; Parakeet Ultra (4-bit encoder, the
shipped files) in the same runs as the reference.

## In the app (SpeedBenchmarkService)

`tools/speed-bench`'s service, 4 threads (the phone's default), `--ei repeats 1 --ez shuffleClips true` (every timed
decode is the first of its length), `--es language en`, clips `ls05-1`, `ls05-2` (about 5 s) and `ls28-1`,
`ls28-2` (27 s, the longest utterance the app decodes at once), each also played in real time through a live
session. Medians over runs 2 and 3 (screen held on), range in brackets; run 1 (screen asleep) agrees.

| engine | download | load, s | RTF ~5 s | RTF ~27 s | end of speech → Final ~5 s, s | ~27 s, s | own memory, MB | decode time vs Ultra, ~5 s / ~27 s |
|---|---:|---|---|---|---|---|---|---|
| Parakeet Ultra | 402 MB | 4.2 (4.0–4.5) | 0.16 (0.14–0.18) | 0.14 (0.14–0.14) | 2.3 (1.6–2.4) | 6.5 (4.2–7.5) | 970 (951–988) | 1 |
| Cohere Transcribe 2 Nano, int8 | 568 MB | 4.6 (4.0–5.1) | 0.16 (0.12–0.17) | 0.17 (0.13–0.22) | 1.6 (1.5–1.7) | 5.0 (4.5–5.7) | 1188 (1137–1238) | 0.95× / 1.21× |
| Cohere Transcribe 2 (2B), int8 | 2.47 GB | 23 (17–30) | 0.63 (0.57–0.66) | 0.58 (0.51–0.62) | 3.8 (3.3–6.7) | 16.5 (15.0–21.9) | 3280 (3206–3355) | 3.90× / 4.06× |

- Own memory is the process's peak minus its baseline (`bench-memory` rule). The 2B ran in every run without the
  low-memory killer stopping it (no exit record), at 3.2–3.5 GB of the phone's 5.7; its load time doubled in one
  run (29.5 s against 16.7–16.8 s), when other apps had pushed its 2.25 GB of weights out of the page cache.
  The 2B 4-bit fallback was not needed and was not run.
- End of speech → Final: Ultra re-decodes the utterance every 200 ms for live partials, so its Final waits for a
  partial in flight; the Cohere engines have no live partials (`livePartials = false`), so theirs is about one
  decode plus the VAD's end-of-speech wait.
- The bench service gets cores 0–5 (`threadAffinity`), not the big cores the keyboard in front gets, so absolute
  times are slower than in dictation; the ratios hold.

FLEURS clips (two FLEURS test clips each from the model repos' `tests/audio`), decodes only:

| run | Nano RTF | 2B RTF |
|---|---|---|
| auto-detect (`--es language auto`): de, el, fr, ja, ko, zh | 0.08–0.20 | 0.30–0.70 |
| hinted de (10 s) | 0.17 | 0.57 |
| hinted el (25 s; Greek runs at 6.8 tokens a second, past v1's budget of 6) | 0.19 | 0.68 |

Text: the bench decodes Silero VAD utterances with the app's 0.6 s pre-roll, not whole files, so its text is
compared with the harness's whole-file decode only loosely: the same words in most decodes, and otherwise a comma,
a capital or one spelling (Rudolfo/Rodolfo, κοκολοφορίας/κοκκλοφορίας). The exact check is below.

## On-device parity (`on-device-parity/`)

`decode_c199`, a small C++ program linked against the APK build's own static sherpa-onnx libraries and its ONNX
Runtime 1.28.0 `.so`, run as the debug app (run-as) on the installed model files, whole clips, 4 threads: the
model repos' 28 test clips, language set and auto.

| files | language set | auto |
|---|---|---|
| Nano int8, same text as the host (x86) sherpa-onnx | 28/28 | 28/28 |
| 2B int8, same text as the host sherpa-onnx | 28/28 | 26/28 |

The two auto differences are near ties between Arm's and x86's kernels ("Uppsala"/"Uppsali", "(RockTiv, 2002)"/
"(RockTV 2002)"). Against the Python harness (`asrbench.cohere2`) the phone gives the same text in 110 of 112
decodes; the host comparison and its explanation are in `tools/cohere2/PACKAGING.md`.

## transcribe.cpp over adb shell (`transcribe-cpp/`)

transcribe.cpp 0.6.0 (`fcdf11ce`), static, `armv8.2-a+dotprod+fp16`, with `tools/cohere2/ggml/cohere2_bench.c`
linked in, run from `/data/local/tmp` through `adb shell` (not the app: the shell's cpuset differs from the
app's), `toybox time -v` for peak RSS, one warm-up decode, the same four LibriSpeech clips plus FLEURS de and el
(100 s of audio), GGUFs from `tools/cohere2/RUNTIMES.md`.

| GGUF | file | threads | RTF (all 6 clips) | RTF ~5 s / ~27 s | encoder share | peak RSS, MB | load, ms |
|---|---:|---|---|---|---|---|---|
| Nano Q8_0 | 528 MB | 4 | 0.138 | 0.13 / 0.13 | 67 % | 665 | 62 |
| Nano Q8_0 | | 6 | 0.311 | 0.35 / 0.28 | 84 % | 665 | 96 |
| Nano Q4_K_M | 335 MB | 4 | 0.164 | 0.14 / 0.15 | 73 % | 481 | 106 |
| Nano Q4_K_M | | 6 | 0.177 | 0.16 / 0.17 | 76 % | 481 | 93 |
| 2B Q4_K_M | 1.40 GB | 4 | 0.690 | 0.57 / 0.67 | 89 % | 1493 | 103 |
| 2B Q4_K_M | | 6 | 0.810 | 0.63 / 0.75 | 90 % | 1493 | 123 |

- Load is a memory map with the file just pushed (in the page cache); the weights are read during the first
  decode, which the warm-up absorbs. A cold start would add reading the file from storage.
- 6 threads are slower than 4 on this phone (2 big + 2 middle + 4 little cores): the extra threads land on little
  cores and the encoder's matrix multiplies wait for them.
- Against the app's ONNX path: the Nano Q8_0 is about as fast as the Nano int8 in the app (different cpusets, so
  roughly) at half the memory (665 against about 1,190 MB); the 2B Q4_K_M is slower than the 2B int8 in the app
  (its encoder takes 89 % of the time) but needs 1.5 instead of 3.3 GB.

## Reproduce

Build `assembleFdroidDebug -PabiFilters=arm64-v8a -PdebugIdSuffix=.<name>`, stage the files with `adb push` and
`run-as cp` into `files/models/<id>.partial/<name>.part`, then `--es cmd install` (the installer checks every
sha256), and run the service as in `tools/speed-bench/README.md`:

```sh
adb shell am start-foreground-service -n app.marmalade.stt.<name>/app.marmalade.stt.debug.SpeedBenchmarkService \
  --es cmd run --es engines cohere-transcribe-2-nano,cohere-transcribe-2,parakeet-ultra \
  --es clips ls05-1,ls05-2,ls28-1,ls28-2 --es language en --ez screenOk true --ei repeats 1 --ez shuffleClips true
python3 tools/speed-bench/summarize.py docs/benchmarks/2026-12-cohere-transcribe-2-6a/c199-r*.json
```

Hold the screen on with `svc power stayon usb` when the phone is on USB power (`stayon ac` doesn't apply there;
run 1's screen went to sleep that way), and `svc power stayon false` afterwards.
