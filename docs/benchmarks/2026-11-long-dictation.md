# Long dictations: 2, 5 and 10 minutes, November 2026 (#152)

Does a long dictation cost more per minute as it goes on? The hub's voice
lab had two such problems: it re-checked all the audio so far at every
pause, so its work grew with the square of the session's length (its #22),
and ONNX Runtime's arena held the memory of the longest clip for good (its
#26). This checks the app for both, on every engine family, through the
voice keyboard and through another app's RecognitionService session.

**Answers:**

- **No work grows with the session's length.** End of speech → Final
  latency, CPU and the model's memory are flat from the first two minutes
  to the last five, for every engine and both surfaces. Every buffer in a
  session holds one utterance (at most the 28 s cap), each Final decodes its
  own utterance, and partials decode at most 6 s of it.
  `LongDictationTest` holds this: every utterance of a 10-minute session
  costs exactly what the first one did, and the session's audio buffer peaks
  at the same size after 10 minutes as after 1.
- **Memory comes back after the session.** Once the model is freed (at once
  on a 4 GB device, after the 5-minute warm hold on 6 GB phones), the app's
  native heap is 8–14 MB above where it started, PSS about 30 MB (loaded
  native code, mostly), the same after 2, 5 and 10 minutes. A session that
  used Smart Turn also keeps that model (8.7 MB file, about 18 MB of native
  heap), as designed (`SmartTurnModel`).
- **While a model is loaded, its native heap creeps by about 15–20 MB over
  10 minutes, slowing down,** and it is all freed with the model. It isn't
  ONNX Runtime's CPU arena: with the arena off it creeps just the same.
  It looks like a cache keyed on the input's shape; not identified.
- **The keyboard's Tap to stop keeps the whole dictation as composing text**
  and hands it to the editor again at every partial. The keyboard's own
  panel stays about as smooth at minute 9 as at minute 1, and so does another
  app's editor (FUTO Keyboard's text field). Only the debug app's own plain
  `EditText` got slower as the composing region grew: see
  [the frames](#frames-the-keyboards-tap-to-stop). Nothing was changed.

## Method

`tools/long-dictation/`: three clips (2, 5 and 10 minutes of LibriSpeech
test-clean in a seeded random order, pauses of 1.5–3 s between most
utterances and 0.4–0.7 s inside some, a ~26 s utterance first; the shorter
clips are prefixes of the 10-minute one), played in real time as the
microphone by the debug build's `ClipMic`. Per run: every Final's latency
(the mic's lag behind the end of speech when its decode began, plus the
decode; 0 ms decodes are speculative Finals), the process's CPU and
main-thread CPU and its memory every ~10 s, 60 s of samples after the
session, and for 10-minute runs the app's frame stats over minutes 1–2 and
8–9.5.

- **x86_64 emulator** (API 35, 4 vCPUs, 4 GB, Ryzen AI Max+ 395 host): the
  four engine families, the voice keyboard (Tap to stop, into a field of the
  app's own) and the RecognitionService (the recognizer probe, segmented by
  complete silence, so other apps' default Smart Turn). Engine files:
  Parakeet Ultra's 4-bit files (v15), 110M, Canary 180M's v4 files and
  Whisper turbo.
- **Pixel 6a**, screen awake, USB powered: Ultra and 110M through the voice
  keyboard, into the app's own field and into another app's (FUTO
  Keyboard's "Try typing here", its own process).

On the emulator, Ultra's 4-bit encoder and Whisper turbo are slower than
real time with partials, so the session falls behind and Finals come 8–11 s
after the speech. The question here is the trend, which is flat; the
phone's numbers are the ones a user sees.

## Latency, CPU and memory per window

End of speech → Final, median (max), in ms; CPU of the process and of its
main thread in seconds per minute; the native heap's largest sample in MB.
Minutes 0–2 / 2–5 / 5–10 of the 10-minute clip.

| Run | Final latency | CPU | Main thread | Native heap |
|---|---|---|---|---|
| 6a, keyboard, Ultra | 1292 (3108) / 1528 (3100) / 1476 (3500) | 109 / 113 / 114 | 13.5 / 14.5 / 15.0 | 1070 / 1077 / 1085 |
| 6a, keyboard, 110M | 1244 (1608) / 1240 (1504) / 1240 (1596) | 131 / 138 / 128 | 14.8 / 16.5 / 14.9 | 468 / 480 / 491 |
| 6a, keyboard into another app, 110M | 1244 (1508) / 1240 (1404) / 1240 (1496) | 127 / 135 / 125 | 15.0 / 15.8 / 14.7 | 465 / 476 / 484 |
| emulator, keyboard, Ultra | 8340 / 10304 / 9496 (behind) | 125 / 111 / 112 | 7.8 / 6.2 / 6.3 | 1044 / 1047 / 1049 |
| emulator, keyboard, 110M | 1244 (2008) / 1236 (1300) / 1240 (1396) | 74 / 67 / 68 | 5.2 / 5.4 / 6.3 | 469 / 478 / 488 |
| emulator, keyboard, 110M, arena off | 1244 (2008) / 1240 (1604) / 1240 (1696) | 68 / 71 / 65 | 4.4 / 5.4 / 5.8 | 230 / 237 / 365 * |
| emulator, keyboard, Canary 180M | 2326 (7708) / 1636 (6404) / 1844 (6696) | 114 / 108 / 102 | 4.4 / 4.3 / 4.7 | 875 / 882 / 889 |
| emulator, keyboard, Whisper turbo | 10736 / 9972 / 10882 (behind) | 151 / 135 / 156 | 3.6 / 3.5 / 3.6 | 1933 / 2463 † / 2467 |
| emulator, service, Ultra | 3948 (4908) / 4120 (5700) / 2528 (4432) | 101 / 97 / 86 | 0.2 / 0.2 / 0.1 | 1063 / 1064 / 1074 |
| emulator, service, 110M | 1298 (2540) / 1286 (2600) / 1272 (2600) | 53 / 55 / 49 | 0.2 / 0.2 / 0.2 | 487 / 495 / 502 |

\* Without the arena each decode allocates and frees its own buffers, so
single samples catch a decode's peak (365 MB during a 24 s utterance). Its
floor between decodes went 198 → 219 MB over the 10 minutes: the same creep
as with the arena (465 → 484 MB).

† A one-time step at a 20 s utterance two minutes in (Whisper's decoder
needed bigger buffers), flat after it. The longest utterance bounds it, not
the session's length.

Ultra's 2 and 5-minute emulator sessions, run on another day, had 3036 and
3532 / 3600 ms medians: how far the emulator falls behind depends on the
host's other load, and within each run the windows match.

## Memory after the session

Native heap allocated and PSS, in MB, against the same process's idle
sample before the session.

| Run | Native heap after − before | PSS after − before |
|---|---|---|
| emulator, keyboard, Ultra, 2 / 5 / 10 min | +12 / +13 / +13 | +31 / +32 / +31 |
| emulator, keyboard, 110M / Canary / turbo, 10 min | +14 / +13 / +13 | +29 / +35 / +33 |
| emulator, service (Smart Turn), Ultra / 110M, 10 min | +31 / +31 | +34 / +37 |
| 6a, keyboard into another app, 110M, 10 min, after the warm hold | +8 | +33 |

The emulator has 4 GB, so the model is freed as the session ends; the
samples are 60 s after it. The 6a keeps the model for the 5-minute warm
hold (its 60 s samples still hold it); `EngineHolds` logged
`Warm hold over: freeing` and `Released` 5 minutes after each session, and
the sample after that is the row above. The service rows keep the Smart
Turn model loaded.

## Frames: the keyboard's Tap to stop

In Tap to stop (the keyboard's default), finished utterances are kept until
Done: every partial carries all of them, the keyboard cleans that text
(`TextPipeline.cleanPartial`), shows it in its panel, and replaces the
editor's composing region with it. By minute 10 that is about 9,000
characters, 2–4 times a second. Frame stats of the app's process, per
second, minutes 1–2 against 8–9.5, on the 6a:

| Run | Janky frames | Slow UI thread | p90 | p95 | p99 |
|---|---|---|---|---|---|
| 110M, the app's own field (panel + field) | 4.0 → 5.3 | 4.0 → 5.3 | 25 → 36 ms | 34 → 46 ms | 57 → 65 ms |
| Ultra, the app's own field (panel + field) | 2.5 → 4.0 | 2.5 → 4.0 | 13 → 19 ms | 29 → 44 ms | 53 → 69 ms |
| 110M, another app's field (the panel alone) | 1.6 → 1.9 | 1.6 → 1.8 | 13 → 11 ms | 20 → 25 ms | 42 → 57 ms |
| the same, run again | 1.7 → 1.8 | 1.7 → 1.7 | 17 → 12 ms | 23 → 25 ms | 44 → 53 ms |
| that run's editor (FUTO's popup field, its own process), minutes 2.5–3.5 → 8–9.5 | 0.03 → 0.04 | 0.03 → 0.04 | 9 → 11 ms | 12 → 12 ms | 15 → 15 ms |

The panel alone barely changes, and the main thread's CPU stays flat in every
run, so the text cleanup and the panel aren't what grows. FUTO's field
draws the growing composing text without slowing down either (about 5
frames a second, one per partial). The debug app's own field (a plain
`EditText` in a Compose screen, in the app's process) is the one that slows:
how much the editor pays for the replay depends on the editor. In real use
the field belongs to the app being typed into, so that cost lands in its
process, never in the keyboard's.

## Reproduce

`tools/long-dictation/README.md`.
