# Voice enrolment and the owner check on a Pixel 6a, November 2026 (#189)

Does the app's own enrolment and owner check work on a phone, end to end? A reader records their voice through the
debug enrolment screen; then their dictations and other people's go through the real capture path with voice
isolation (x7-longcall + DeepFilterNet3) and the CAM++ check (`docs/benchmarks/2026-11-speaker-check.md` chose it).

**Answers:**

- **Enrolment works from the app's own recording path.** 4 of 4 readings (10 s each, through the mic path with
  ClipMic as the microphone) were stored.
- **The check tells the owner from someone else.** The owner's dictations in a quiet room matched 12 of 12 (cosine
  0.55–0.80); other readers' dictations were rejected 12 of 12 (−0.02 to 0.25), so they learned their own voice, as
  without enrolment. With another reader talking 6 dB under the owner, 6 of 8 matched (0.21–0.64); the 2 misses
  learned the voice live, which is today's behaviour. Threshold 0.29.
- **The check is cheap.** 146 ms median, 218 ms at most, once per dictation, on everything heard up to the lock
  (median 5.5 s, at most 6.8 s of audio). It runs on the warm-up thread, so the switch to isolated audio came about as
  soon as without it (median 1.23 s after the lock, 1.22 s without the check).
- **Text:** Parakeet Ultra, WER % (10–13 words a dictation, so small numbers):

  | who dictated | n | learning live (x7) | with the check (x7e) |
  |---|---|---|---|
  | the owner, quiet | 12 | 1.9 | 1.9 |
  | the owner, a talker 6 dB under | 8 | 23.7 | 18.3 |
  | someone else | 12 | 2.0 | 2.3 |

  Someone else's text is unchanged within noise: the check keeps their words. The owner-with-a-talker gain is in
  line with #187's bench (an enrolled print beats live learning with a nearby talker), on far fewer clips.
- Nothing stopped isolation (0 of 64 too slow), every dictation locked, no errors.

## Method

- **Phone:** Pixel 6a (Tensor G1), debug build with its own package (`-PdebugIdSuffix`), the app in front
  (`SpeechTestActivity`, "Listen: ours"), screen on, USB power. The CPU probe read 297 ms (speed factor 0.53, just over
  voice isolation's 0.5 floor), stored with `SpeedBenchmarkService probe --ez store true`.
- **Models:** x7-longcall (`enroll.onnx`, `chunk_int8.onnx`) and DeepFilterNet3's stateful export, as in #188;
  CAM++ VoxCeleb fp32 (`3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx`, SHA-256 `98daf9bc…`), all staged with
  the debug knobs (`voiceIsolation`, `noiseReduction`, `speakerCheck`). Parakeet Ultra (4-bit) for the text.
- **Audio:** ClipMic, the debug build's file-backed microphone, so the real capture path runs without a room or a
  speaker. `tools/live-mic/make_enrol_clips.py` (seed 189): 4 LibriSpeech test-clean readers as owners, each with a
  setup reading of their own utterances joined to over 11 s (the app records 10 s), 3 clean dictations and 2 with
  another reader 6 dB under them (dry, from 0.3 s), and 3 dictations by readers who aren't owners. No utterance is in
  both a reading and a dictation. Speech at −24 dBFS RMS, white noise at −60 dBFS under everything.
- **Runs:** `tools/live-mic/driver.py --plan clips/plan.json --conds x7,x7e --clipmic`: per owner, enrol through
  the debug `VoiceEnrolmentPrototypeActivity` (`--es action enrol`), then each dictation as `x7` (no check: the print
  is never used) and `x7e` (with the check), the order rotated per clip; the stored voice deleted at the end.
  64 dictations. `tools/live-mic/owner_summary.py` makes the numbers above from the session log lines
  (`Voice isolation: … owner=match 0.68 146ms`; since the round-1 review the verdict is a separate debug-only line,
  `Voice isolation owner check: owner=…`, which `driver.py` appends to the isolation record).

## Caveats

- LibriSpeech read speech fed as the microphone, not a person at a phone; no room, no phone microphone.
- 4 owners, 8 other readers: the false-accept and false-reject rates are #187's (616 trials), not these.
- The talker clips are dry mixes, not #187's room-reverberated `talker-near` cell.
- The check's time grows with the audio before the lock; it was not measured past 6.8 s here (the cap is 30 s).
