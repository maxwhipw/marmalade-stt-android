# Live partials for Cohere Transcribe 2: Pixel 6a, Dictate in front (#201, 2026-12-09)

**Question.** #199 ran the Cohere Transcribe 2 engines without live partials: the user sees nothing until the
Final. Can they show text while the user speaks, at Parakeet Ultra's cadence, without making the Final later? And
what is the real end of speech → Final latency in foreground dictation on a Pixel 6a, Nano and 2B against Ultra?

## Answers first

- **The Nano gets live partials at Ultra's cadence.** First partial 0.15 s after the VAD's onset (Ultra
  0.17 s), one every 0.56 s through a 5 s utterance and every 0.87 s through a 27 s one (Ultra 0.56 / 0.82 s),
  each decode about 0.6 s at most (0.68 s worst).
- **Final latency with them:** no change after ~5 s of speech (1.34 s against 1.32 s without partials, inside the
  run-to-run spread). After ~27 s, **+0.26 s** (3.42 s against 3.16 s, 8 %), the same as Ultra pays there today
  (+0.25 s: 3.08 against 2.83 s). What is left is mostly the Final's own decode running about 7 % slower after
  27 s of partial work (2.59 against 2.43 s; the app averages 2.6 cores with partials, 1.3 without), and
  sometimes a partial still finishing when the speech ends. Before the quiet-audio rule below it was +0.43 s
  (3.63 against 3.20 s).
- **The 2B gets no partials on a Pixel 6a, by measurement.** In front it decodes about 310 ms per second of audio
  (400 at 27 s): even a 4 s partial would take ~1.3 s, over the 1 s budget, so partials pause after two measured
  decodes (the first session shows at most two). Forced onto Ultra's fixed 6 s schedule it would show 4 partials
  in 5 s and about 5 in 27 s (one every 4.8 s, each up to 5–8 s of decode), and its Final would come **2.95 s**
  instead of 2.37 s after 5 s of speech and **17.8 s** instead of 12.1 s after 27 s. On a phone about 1.3x
  faster than the 6a, the same rule gives it partials.
- **Memory:** partials add none (process peak at 5 / 27 s, the same on and off: Nano 0.9–1.1 / 1.3–1.5 GB,
  Ultra 0.88 / 1.32, 2B 3.14 / 3.4). **No low-memory kills** in any run: the only exit records are the runs' own force-stops.
- **Foreground latency (no partials), end of speech → Final:** Nano **1.33 s / 3.14 s** at ~5 / ~27 s, Ultra
  1.32 / 2.83, 2B 2.37 / 12.1. These are faster than #199's bench-service numbers (Nano 1.6 / 5.0, Ultra 2.3 /
  6.5, 2B 3.8 / 16.5): the app in front gets the big cores; the service doesn't.

## What changed in the app

- **`PartialPace`** (`speech/PartialPace.kt`): one per engine instance, shared by its sessions. Every decode
  (partials, commits, speculative and real Finals of 1.5 s or more) records its time per sample.
- **`SttEngineDescriptor.partialBudgetMs`**: how long one partial may take on the phone it runs on. With a
  budget, a partial decodes at most the audio the phone gets through in that time (between 4 s and the fixed 6 s
  window), and partials pause while the last two measured decodes both say 4 s would take longer; a later decode
  fast enough resumes them. The Cohere candidates have 1 s; released engines have none and keep the fixed window.
- **Quiet audio:** with a budget, no partial starts while every 100 ms hop since the last shown one began is
  30 dB below the loudest hop of the last 3 s (before gain). Such audio can't change what is shown, and in the
  silence after the speech that partial is the one the Final's decode would wait behind. A commit (which shows
  nothing) doesn't restart the check, and one loud bump on the phone ages out of the reference after 3 s. In a
  room too noisy for the drop, partials run as before.
- Debug knobs `livePartials` and `partialBudgetMs` (`SpeedBenchmarkService use --es knobs`) for A/B runs.
- `tools/asr-bench`: `offline_session` mirrors both; `latency.py` gained `--partial-budget`, `--no-partials` and
  a linear offline cost model (`--offline-rtf`, `--offline-overhead`).

Why 1 s: the Nano's 6 s partials take ~0.6 s on the 6a, so it keeps the full window with room to spare and keeps
partials on phones down to about 2.5x slower than the 6a; the 2B's shortest window (~1.3 s) is over it there.

## Pixel 6a, Dictate in front

Pixel 6a (Tensor G1, Android 14), 2026-12-09, USB power (plugged in, not charging; battery 75 → 73 %, 36–37 °C).
A debug build of this branch with its own package; the Dictate screen (End of speech: Pause, 1.2 s) with ClipMic
feeding LibriSpeech clips trimmed to their speech (± 50 ms): `ls05-1`, `ls05-2` (4.5 and 5.0 s) and `ls28-1`,
`ls28-2` (26.1 and 25.8 s). Arms alternate trial by trial; 3 reps per clip (2 for the 2B), medians over both
clips of a length, range in brackets. End of speech = ClipMic's last clip sample less the 50 ms margin; Final =
the `final sent` stamp of the clip's last part. CPU is the app process's average cores over the trial
(`/proc/<pid>/stat`), memory its peak VmRSS.

| Engine, partials | n | End of speech → Final, ~5 s | ~27 s | First partial after onset | Partials, ~5 / ~27 s | One partial every, ~5 / ~27 s | Longest partial decode | CPU cores, ~5 / ~27 s |
|---|---|---|---|---|---|---|---|---|
| Ultra, on (fixed 6 s window, today) | 12 | 1.33 s (1.26–1.61) | 3.08 s (2.95–3.48) | 0.17 s | 8.5 / 31.5 | 0.56 / 0.82 s | 0.56 s | 1.6 / 2.1 |
| Ultra, off | 12 | 1.32 s (1.26–1.41) | 2.83 s (2.79–2.87) | – | – | – | – | 0.8 / 1.1 |
| **Nano, on (1 s budget)** | 12 | **1.34 s (1.26–1.38)** | **3.42 s (3.05–3.76)** | 0.15 s | 8.5 / 30 | 0.56 / 0.87 s | 0.60 s | 2.1 / 2.6 |
| Nano, off | 12 | 1.32 s (1.27–1.40) | 3.16 s (2.89–3.45) | – | – | – | – | 1.0 / 1.3 |
| Nano, on, first quiet-audio rule (whole-utterance reference) | 12 | 1.37 s (1.26–1.53) | 3.46 s (3.16–3.86) | 0.14–0.16 s | 8.5 / 30.5 | 0.56 / 0.86 s | 0.59 s | 2.1 / 2.6 |
| Nano, off (same run) | 12 | 1.33 s (1.25–1.39) | 3.14 s (2.92–3.42) | – | – | – | – | 0.9 / 1.3 |
| Nano, on, before the quiet-audio rule | 12 | 1.31 s (1.26–1.36) | 3.63 s (3.16–3.97) | 0.14–0.16 s | 8.5 / 28.5 | 0.56 / 0.91 s | 0.64 s | 2.0 / 2.6 |
| Nano, off (same run) | 12 | 1.32 s (1.25–1.38) | 3.20 s (2.90–3.54) | – | – | – | – | 0.9 / 1.3 |
| **2B, on (1 s budget): paused** | 8 | **2.23 s (2.12–2.39)** | **11.2 s (10.4–18.7)** | (one trial: 0.54 s, 2 partials) | 0 / 0 | – | – | 1.3 / 2.4 |
| 2B, off | 8 | 2.37 s (2.14–2.59) | 12.1 s (10.6–13.7) | – | – | – | – | 1.4 / 2.4 |
| 2B, fixed 6 s window (as Ultra) | 8 | 2.95 s (2.30–3.84) | 17.8 s (12.6–22.6) | 0.43 / 1.03 s | 4 / 5.5 | 1.19 / 4.75 s | 5.0 s (up to 8.2) | 2.6 / 3.5 |

- The Final waits for the early VAD (~0.6 s of silence) and then the speculative decode of the whole utterance
  (#91), or for the main VAD's 1.2 s, whichever is later. After 5 s the main VAD's wait hides the decode and any
  partial in flight, so partials cost nothing there; after 27 s the decode (Nano ~2.4 s, Ultra ~2.1 s) is
  what the user waits for.
- The 2B's 27 s Finals vary from 10 to 19 s from run to run (the phone heats up; its decode is 10–18 s); its
  "on" and "off" arms are the same configuration on this phone (no partials either way).
- The 2B's first session after its load (17–30 s) showed no partials: the session started behind the mic, and
  partials wait until it has caught up (#30).
- Memory, process peak: Nano 1.10 / 1.46 GB (0.92 / 1.28 and 1.10 / 1.44 in the earlier runs; on and off alike),
  Ultra 0.88 / 1.32, 2B 3.14 / 3.37–3.45 GB. In the earlier run that followed the 2B, the Nano's first trial read
  3.3 GB: the 2B was still loaded then.
- Builds: the Nano's main rows are this branch's final code. Ultra's ran on its first build; Ultra has no
  budget, so none of the later changes touch it. The 2B and the earlier Nano rows ran on builds before the
  review fixes, which only change the quiet-audio rule (the 2B never gets that far: its partials are paused).

Per-trial rows: `2026-12-cohere-partials-6a/{nano,nano-first-quiet-rule,nano-before-quiet-skip,ultra,cohere-2b}.tsv` (arm 0 = the
engine's default, 1 = `livePartials=false`, 2 = `partialBudgetMs=0`, w = the engine's first session).

## Latency simulation (`tools/asr-bench`)

`latency.py` on LibriSpeech test-clean (12 utterances per length) with a cost model fitted to the Nano's decodes
on the 6a (0.039 s + 0.100 s per second of audio), and a 2B estimate (0.15 s + 0.40 s per second); `--scale 2.4`
is a phone 2.4x slower than the 6a. Median end of speech → Final (s); the simulation has no early VAD and no
thermal effect, so it shows only the wait behind partials. Full tables: `2026-12-cohere-partials-6a/latency-sim.txt`.

| Cost model | Length | No partials | Fixed 6 s window | 1 s budget | Partials with the budget |
|---|---|---|---|---|---|
| Nano, 6a | 5 / 10 / 22 / 27 s | 1.7 / 2.1 / 3.2 / 3.4 | 1.9 / 2.2 / 3.2 / 3.5 | 1.7 / 2.2 / 3.2 / 3.4 | 8 / 12.5 / 23 / 28 |
| Nano, 2.4x slower phone | | 2.4 / 3.5 / 5.8 / 6.6 | 3.2 / 3.9 / 6.0 / 7.6 | 2.4 / 3.5 / 5.8 / 6.6 | 0 / 1.5 / 3 / 3.5 (at the edge: 4 s takes 1.0 s) |
| 2B, 6a (estimate) | | 3.3 / 5.0 / 8.9 / 10.8 | 3.6 / 5.6 / 10.1 / 11.4 | 3.3 / 5.0 / 8.9 / 10.8 | 0 |

## Not done or not verified

- The remaining +0.26 s after 27 s of speech for the Nano is a cadence trade: spacing partials further apart on
  long turns would cut it, at the cost of fewer updates. Not changed here; Ultra has the same trade today.
- Only LibriSpeech English clips, one phone, ClipMic (no live mic, no room noise); the quiet-audio rule was not
  tried in a noisy room (by design it then does nothing).
- The 2B on a phone fast enough for its partials was not available.

## Reproduce

Build `assembleFdroidDebug -PabiFilters=arm64-v8a -PdebugIdSuffix=.<name>`, stage the engines with
`tools/speed-bench/push-models.sh` (the 2B's sharded encoder from `tools/cohere2/shard_external.py`, see
`tools/cohere2/PACKAGING.md`), push the trimmed clips as `/data/local/tmp/c91-<name>.wav`, then under the phone lock:

```sh
PKG=app.marmalade.stt.<name> CLIPS=<clip dir> python3 tools/speed-audit/dictate_ab.py out-nano cohere-transcribe-2-nano 3 "none|livePartials=false"
PKG=app.marmalade.stt.<name> CLIPS=<clip dir> python3 tools/speed-audit/dictate_ab.py out-2b cohere-transcribe-2 2 "none|livePartials=false|partialBudgetMs=0"
python3 tools/speed-audit/dictate_summary.py out-nano --tsv nano.tsv
# simulation, in the bench work dir's data/:
python -m asrbench.latency --work $WORK --set ls-clean --buckets 5,10,22,27 --offline-rtf 0.100 --offline-overhead 0.039 [--partial-budget 1.0 | --no-partials] [--scale 2.4]
```
