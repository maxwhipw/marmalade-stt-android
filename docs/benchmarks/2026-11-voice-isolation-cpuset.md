# Voice isolation by entry point on a Pixel 6a: which cpuset, and does the load guard stop it? November 2026 (#191)

#188 found that in the debug benchmark service, which Android runs in its `/foreground` cpuset (cores 0–5 on the
6a), voice isolation's load guard stopped x7 in 5 of 6 sessions. Before x7 goes on by default for English, this
pass asks which cpuset each way into the app gets, FUTO Keyboard's voice input above all, and whether the guard
stops isolation there.

**Answers:**

- **FUTO Keyboard's mic key never reaches our RecognitionService.** FUTO Keyboard 0.1.30 (the 6a's version and the
  current release) either runs its own voice input or, with "Disable built-in voice input" on, switches to the
  first enabled voice keyboard (ARCHITECTURE D6). That is our voice IME, the same as nearly every other keyboard's mic key.
- **Our voice keyboard runs in `/top-app` (all 8 cores) whichever app is in front, and x7 keeps up.** Through
  FUTO's own mic key over another app's text field: 10 of 10 sessions in `/top-app`, scheduling group TOP_APP, the
  warm-up thread in `/top-app` too (cores 0–7); x7 took a median 23 % of real time (at most 24 %), and the guard
  never stopped it. Over another app's field by `ime set`, and over our own app's field (what #91 measured), the
  numbers are the same (10/10 each, 24 %, 0 stops), as is Dictate.
- **Only our RecognitionService, called by another app, runs in `/foreground`.** That is the path of apps that call
  Android's speech recognizer with our app as the phone's voice input service. Every sample of every session read
  `/foreground` (cores 0–5: the four Cortex-A55 and two Cortex-A76 cores, not the two Cortex-X1), scheduling group
  DEFAULT, warm-up thread included. There x7 took a median 32 % of real time per session (at most 46 %), its
  switch to isolated audio came later (1.6 s median after the lock against 1.1 s), and the guard stopped it in
  **10 of 20** sessions (5 of 10 in each of two runs). Four of those stops came after the user had stopped
  speaking, three in the last 2 s of speech, and three mid-speech, with 4.6–7.2 s of speech still to come. So 17
  of 20 service sessions were isolated to the end of the user's speech, or nearly.
- **x7 costs the service path about the time it costs in front.** Paired with DF3 alone on the same clips, the
  result came a median 0.18 s later with x7 (6 of 10 later, by up to 0.7 s), against #188's 0.2 s with the app in
  front.
- **Recommendation: no code change.** Ship English default-on as planned for every entry point. The keyboard, which
  is how FUTO Keyboard and nearly every other keyboard reach the app, runs in front and never came near the guard.
  In the recognizer service the guard does what it was built for: a session that can't keep up goes on with DF3
  alone, which is exactly what turning x7 off there would give, while the other half keep isolation. The options
  and why none is needed now are at the end.

## Method

- **Phone:** Pixel 6a (Google Tensor G1: cores 0–3 Cortex-A55, 4–5 Cortex-A76, 6–7 Cortex-X1), Android 14, on USB
  power, screen awake throughout (every sample read `Awake`). App: a debug build of `main` at 9a5c35c8 with its own
  package (`-PdebugIdSuffix`), so the installed app was untouched. Engine: Parakeet Ultra (int8, 4-bit encoder),
  Keep ready on, Smart Turn for other apps (the default), Tap to stop for the keyboard (the default). The CPU probe
  read 285 ms (speed factor 0.55, over voice isolation's 0.5 floor), stored with `SpeedBenchmarkService probe
  --ez store true`.
- **Models:** x7-longcall (`enroll.onnx`, `chunk_int8.onnx`, the SHA-256s the harness pins) and DeepFilterNet3's
  stateful export, staged with the debug knobs (`noiseReduction=df3_stream.onnx,voiceIsolation=x7`). No owner check.
- **Audio:** ClipMic, the debug build's file-backed microphone: the real mic opens and its samples are dropped, so
  nothing was recorded and nothing played from the speaker. Ten LibriSpeech test-clean utterances of 12–20 s (seed
  191), speech at −24 dBFS RMS, a 1 s lead and 2 s tail, white noise at −60 dBFS under everything. Clean speech only:
  x7's cost per hop doesn't depend on what the audio holds, and #188 measured the text.
- **Entry points** (`tools/live-mic/cpuset_pass.py`), 10 sessions each:
  - `dictate`: the app's Dictate tab (the app in front).
  - `ime-own`: our voice keyboard over the debug `SpeechTestActivity`'s field. That activity is in our own app,
    which puts our process in front by itself.
  - `ime-app`: our voice keyboard over another app's field (the recognizer probe's plain editor), opened with
    `ime set`, FUTO Keyboard the keyboard before it.
  - `futo-key`: the same, opened by FUTO Keyboard's own mic key, with "Disable built-in voice input" on and our
    keyboard the only enabled voice keyboard (Google's and FUTO's voice keyboards turned off for the run, then the
    exact list restored).
  - `svc-app`: our RecognitionService called by the recognizer probe (a separate app, in front) through Android's
    `SpeechRecognizer`.
  The main pass ran `dictate`, `ime-own`, `ime-app` and `svc-app` once per clip, rotating their order clip by clip,
  so warming of the phone fell on all four alike; the `futo-key` run (10 in a row) and the service A/B below came
  after it.
- **Each session:** the process's cpuset and cgroups, every thread's cpuset and allowed cores, ActivityManager's
  scheduling group and process state for our process, and the screen state, sampled three times (about 2 s in,
  before the lock; around 7 s, after the switch; around 12 s); the warm-up thread (which lives only from the lock to
  the switch, 1–2 s) caught by a separate poll in the `futo-key` and A/B runs; then the session's own line
  `Voice isolation: locked=… switchMs=… load=… stopped=…` and, when it stopped, the stop line with its hop.
  `tools/live-mic/cpuset_summary.py` makes the table from the per-session records in
  `2026-11-voice-isolation-cpuset/` (`main.jsonl`, `futo-key.jsonl`, `ab-df3.jsonl`, `ab-x7.jsonl`; numbers only).

## Results

| entry point | sessions | cpuset (all samples) | scheduling group | process state | warm-up thread | locked | switch, ms | load | stopped |
|---|---|---|---|---|---|---|---|---|---|
| Dictate | 10 | `/top-app` 30/30 | TOP_APP | TOP | – | 10/10 | 1118 [1629] | 0.24 [0.26] | 0/10 |
| keyboard, our app in front | 10 | `/top-app` 30/30 | TOP_APP | TOP | – | 10/10 | 1124 [1426] | 0.24 [0.26] | 0/10 |
| keyboard, another app in front | 10 | `/top-app` 30/30 | TOP_APP | BOUND_FOREGROUND_SERVICE | – | 10/10 | 1120 [1428] | 0.24 [0.24] | 0/10 |
| FUTO Keyboard's mic key | 10 | `/top-app` 30/30 | TOP_APP | BOUND_FOREGROUND_SERVICE | `/top-app` 0–7 (9 caught) | 10/10 | 1120 [1333] | 0.23 [0.24] | 0/10 |
| RecognitionService, another app | 10 | `/foreground` 30/30 | DEFAULT | IMPORTANT_FOREGROUND | – | 10/10 | 1617 [3172] | 0.32 [0.36] | **5/10** |
| the same, A/B run (x7 arm) | 10 | `/foreground` 30/30 | DEFAULT | IMPORTANT_FOREGROUND | `/foreground` 0–5 (10 caught) | 10/10 | 1594 [4797] | 0.32 [0.46] | **5/10** |

Median [max]. `switch`: from the lock to isolated audio; `load`: x7's busy time over the audio it took, per session,
warm-up included (the guard judges 2 s windows from the switch at 0.5, so a session's average can sit well under
0.5 and still stop). Every thread of the process read the same cpuset as the process in every sample; `/top-app`
allowed cores 0–7 and `/foreground` 0–5. The cgroup line read `cpuset:/top-app` or `cpuset:/foreground`, with the
v1 `cpu` controller at the root in both.

- **The keyboard is in front even when its app isn't.** With another app's field in front, our process's state is
  BOUND_FOREGROUND_SERVICE (it is a bound service, not an activity), but Android schedules it as TOP_APP, in the
  top-app cpuset. That fits AOSP's input method service binding the shown keyboard with
  `BIND_SCHEDULE_LIKE_TOP_APP` (from AOSP's source, not re-checked against the 6a's build). #91's keyboard numbers
  happened to be taken with our own app in front, so they couldn't show this; this pass does.
- **The recognizer service is not.** Since Android 11 the system binds a recognition service for the calling app.
  Our process then sits at IMPORTANT_FOREGROUND with the DEFAULT scheduling group, the same `/foreground` cpuset as
  the benchmark service, though the caller was the app in front with its screen on.
- **When the ten service sessions stopped** (hop = 0.1 s of audio from the mic opening; the speech ends 2 s before
  the clip does). The sessions that stopped differ between the two runs on the same clips: the 2 s windows sit near
  the 0.5 line, so it is chance per session, not a property of a clip.

  | run | clip | stop at | speech still to come |
  |---|---|---|---|
  | main | c02 | 21.1 s | none: 2.0 s after it, as the final decode ran |
  | main | c03 | 22.0 s | none: 1.8 s after it, as the final decode ran |
  | A/B | c04 | 24.1 s | none: 3.0 s after it |
  | A/B | c05 | 15.7 s | none: 1.5 s after it |
  | main | c05 | 13.6 s | 0.6 s |
  | A/B | c01 | 12.0 s | 1.5 s |
  | A/B | c00 | 13.2 s | 1.7 s |
  | main | c07 | 9.4 s | 4.6 s |
  | A/B | c08 | 15.7 s | 4.6 s |
  | main | c08 | 13.1 s | 7.2 s |

  After a stop the session carries on with DF3 alone, after a 10 ms crossfade, without losing a sample (#188).

## In the service path: x7 against DF3 alone

Does x7 slow the result down where it has only six slower cores? Each clip ran twice through the probe, once with
DF3 alone and once with DF3 + x7, the order alternating per clip (20 sessions, Smart Turn ending each). The result
(`final=` in the `SttTiming: listen apps` line, from the request) came a median **0.18 s later** with x7, paired by
clip: 6 of 10 later by 0.1–0.7 s, 4 earlier (by 0.2, 0.6, 1.1 and 3.8 s, where Smart Turn ended sooner). #188 measured
0.2 s on clean clips with the app in front, so the slower cpuset adds no visible cost on top. The DF3-alone sessions
ran in the same `/foreground` cpuset (all 30 samples).

## Options for the service path

Only RecognitionService sessions from another app are affected; they are a smaller share of use than the keyboard
(apps that call Android's recognizer with our app chosen as the voice input service, such as #90's Duolingo and
Waze's voice reports). Each option below would be a follow-up issue.

1. **A thread priority or affinity hint.** Affinity can't help: Android intersects `sched_setaffinity` with the
   cpuset, so no hint reaches the X1 cores from `/foreground` (#31 found the same on the 8a). A higher priority for
   the capture and warm-up threads (`THREAD_PRIORITY_URGENT_AUDIO`) would win more CPU against other work on cores
   0–5, but x7's time per hop is mostly the slower cores themselves (median load 0.24 in front, 0.32 here). It
   might keep a few more sessions under the guard; it would not change the cores. Measured since (#193,
   `2026-11-voice-isolation-service-path.md`): urgent-audio priority cut the stops from 26 of 40 sessions to 14 of
   39, and the app now uses it.
2. **A lighter x7 configuration** for that path (a smaller student or fewer frames per call). It needs a new bench
   (#186's harness) and a second model to ship, for a minority path.
3. **Isolation off for recognizer-service sessions that aren't in front.** The session would decide at its start,
   as it does for the language and the phone's speed: off when our process isn't in the top-app cpuset (or simply
   for `MarmaladeRecognitionService` sessions, since the speak-now popup is our own activity and runs in front).
   Users of those apps then always get DF3 alone: no mid-dictation switch and no x7 warm-up on six slower cores,
   but no isolation either, even in the half of sessions that keep up.
4. **A wider guard margin** (`MAX_LOAD` above 0.5). The guard exists so DF3 and the decoder keep up; in `/foreground`
   the decoder itself is about 1.7 times slower than in front (#78), so this is the path where the margin matters
   most. Raising it there trades the guard's safety for a few more isolated sessions.

**Recommendation: none of them now; ship as planned.** A stop leaves the session with DF3 alone after a seamless
crossfade, which is what option 3 would give it from the start, and the half of service sessions that keep up get
isolation that option 3 would take away (#188: a nearby second talker 32.8 → 12.6 % WER). x7's cost there was the
same 0.2 s as in front. The cheapest worthwhile follow-up is option 1 as a measurement: one priority line for the
two threads and this pass's `svc-app` run again, kept only if it clearly cuts the stops. Option 3 comes back if a
later check finds that a stop mid-utterance hurts the text (not measured here), or if the 8a or slower phones stop
far more often.

## Not done

- **Speaker or live-mic plays:** none (ClipMic only, as the issue asked).
- **Screen off:** every session ran with the screen awake. A recognizer call with the screen off would also lose
  the faster clocks (#118: decodes about 2.5 times slower), so the same `/foreground`
  result would be worse there.
- **Other phones:** the 8a's `/foreground` is cores 0–7 without its X3 (#31), so the gap there may be smaller; not
  measured. Phones near the 0.5 speed floor will be closer to the guard in front too.
- **The speak-now popup** (`RecognizeSpeechActivity`, our own activity) wasn't re-measured: #91 found it in
  `/top-app`, and it is an activity of ours in front, like Dictate.
- **Text quality** wasn't scored here (clean clips; #188 measured x7's effect on text), including whether a stop
  in mid-utterance, x7 handing back to DF3 alone, changes the words around it.
