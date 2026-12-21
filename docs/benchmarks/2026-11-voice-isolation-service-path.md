# Voice isolation on the service path: thread priority and the cost of a stop, Pixel 6a, November 2026 (#193)

#191 found that when another app calls our RecognitionService, Android runs our process in its `/foreground` cpuset
(cores 0–5 on the 6a), and voice isolation's load guard stopped x7 in half the sessions. This pass asks two questions
left over from it:

1. Does a higher thread priority for x7's work keep it under the guard more often?
2. When the guard stops x7 in the middle of an utterance, what happens to the text, compared with DF3 alone and with
   x7 running to the end?

**Answers:**

- **Urgent-audio priority roughly halves the stops, so the app now uses it.** With x7's calls on the capture thread
  and its warm-up thread at Android's `THREAD_PRIORITY_URGENT_AUDIO` (nice −19, which the 6a granted), the guard
  stopped x7 in **14 of 39** service sessions instead of **26 of 40**. Paired by clip it stopped 15 times without
  the priority where it ran on with it, and 4 times the other way round (exact sign test p = 0.019). There were fewer
  stops in every one of the four runs. Stops before the user had finished speaking fell from 13 to 6. The result came
  no later (median −0.1 s per pair), and the text was the same within noise (WER −1.4 points, 95 % interval −6.6 to
  +3.8).
- **A stop mid-utterance doesn't harm the text, but it loses isolation for the rest of it.** A stop forced at the
  guard's second window (3.8 s after the switch to isolated audio, with a median 6.6 s of speech still to come):
  - the words before the stop scored the same as with x7 running on;
  - the words after it scored like DF3 alone. With a second talker 6 dB under the user (`talker-near`) the words after
    the stop point had 39.9 % WER, against 44.4 % with DF3 alone and 1.0 % with x7 running on.
  - Over whole utterances, x7 stopped against DF3 alone was +1.7 points on `talker-near` (interval −8.1 to +11.5) and
    +4.2 over all three cells (−2.3 to +11.3), so no significant harm. Against x7 running on it was +19.1 on
    `talker-near` (+6.1 to +32.6, significant).
  - The switch back made no errors of its own: clean speech scored the same in all three conditions (5.1–5.4 %).
  - The session ending is also DF3's: on `talker-near` the result came 6.0 s after the speech (DF3 alone 6.5 s, x7 on
    2.4 s).
- **Recommendation: keep the priority (done, with a test), keep x7 on in the service path, change nothing else now.**
  A stop costs the session only what it would have lost by never isolating, so turning isolation off there (#191's
  option 3) would make every service session as good as a stopped one. A third of service sessions still stop,
  but only 6 of 39 before the speech ended. One cheap idea for later, not measured: most remaining stops come at
  busy moments (the final decode after the speech, partial decodes); a guard that needed two windows in a row over
  the line would ride out a single spike. The keyboard and Dictate, where x7 never came near the guard (#191), are
  unchanged apart from the priority.

## Method

- **Phone:** Pixel 6a (Google Tensor G1: cores 0–3 Cortex-A55, 4–5 Cortex-A76, 6–7 Cortex-X1), Android 14, on USB
  power, screen awake (every sample read `Awake`). App: debug builds with their own package (`-PdebugIdSuffix`), so
  the installed app was untouched, built from `main` at bc805114 (#191's merge) with the first version of
  `tools/live-mic/service-path-test.patch` applied (the test knobs below). Engine: Parakeet Ultra (int8, 4-bit encoder), Keep ready on, Smart Turn for other
  apps (the default). The CPU probe read 288 ms (speed factor 0.55, just over voice isolation's 0.5 floor), stored with
  `SpeedBenchmarkService probe --ez store true`.
- **Models:** x7-longcall (`enroll.onnx`, `chunk_int8.onnx`, the SHA-256s the harness pins) and DeepFilterNet3's
  stateful export, set with the debug knobs (`noiseReduction=df3_stream.onnx,voiceIsolation=x7`).
- **Audio:** ClipMic, the debug build's file-backed microphone: the real microphone opens and its samples are
  dropped, so nothing was recorded and nothing played from the speaker. Clips from `tools/live-mic/make_clips.py`
  (`CELLS=clean,talker-near,talker-0 SETS=ls-clean:10 LEN=12,20 SEED=193`): ten LibriSpeech test-clean utterances of
  12–20 s, mixed by the asr-bench cleanup harness with a 1.5 s lead and a 5 s tail, the speech at −24 dBFS RMS:
  - `clean`: the utterance alone;
  - `talker-near`: a second LibriSpeech talker through a room impulse response, 6 dB under the user (#187's cell);
  - `talker-0`: a second talker as loud as the user.
- **Test knobs** (`service-path-test.patch`, debug build only, never merged into the app's code):
  `isolationPriority=<nice>` sets the priority of x7's capture-thread calls and warm-up thread, and logs what the
  thread read before and after; `isolationStopWindow=<n>` makes the guard stop x7 at its nth 2 s window after the
  switch, through the same `stop("too slow")` as a real stop. The patch in the repo is rebased on the shipped change:
  there `isolationPriority` overrides `UrgentAudioPriority` (0 gives the thread back its own priority).

### 1. The priority A/B

`tools/live-mic/cpuset_pass.py --entry svc-app --alt-knobs "<A>;<B>"`: our RecognitionService called by the
recognizer probe (`tools/recognizer-probe`, a separate app, in front) through Android's `SpeechRecognizer`. Arm A:
DF3 + x7 as `main` had them (the thread's own priority, 0); arm B: the same with `isolationPriority=-19`. Each
`talker-near` clip ran in both arms back to back, the order alternating clip by clip, in four runs of 20 sessions
(the arm order swapped in runs 2 and 4), so the phone's warming fell on both arms alike: 40 sessions per arm. Before
each run one throwaway session loaded the models (the first session after the process starts runs without them). In
each session: the process's and threads' cpusets (every sample `/foreground`, cores 0–5; the warm-up thread too), the
session's `Voice isolation: locked=… switchMs=… load=… stopped=…` line, the stop line with its hop, the caller's
result, scored against the reference, and the timing line. One session in arm B lost its isolation (the process had
restarted between the throwaway session and the run, so the first session ran cold) and is left out, with its pair.
`tools/live-mic/service_path_summary.py ab` makes the table.

### 2. Stops mid-utterance

`tools/live-mic/driver.py --clipmic --conds df3,x7,x7stop`: the debug `SpeechTestActivity`'s "Listen: ours" (our
RecognitionService from our own activity, in the top-app cpuset, where x7 never stops by itself (#191), so the only
stop is the forced one). `df3`: DF3 alone; `x7`: x7 + DF3; `x7stop`: x7 + DF3 with `isolationStopWindow=2`. Each of
the 30 clips (3 cells × 10) ran in all three conditions, the order rotating clip by clip; 90 sessions, Smart Turn
ending each (Stop tapped if a session hadn't ended 3 s after the clip). Scored with `tools/live-mic/analyze.py`
(whole utterances) and `service_path_summary.py stop` (stop timing; the split before and after the stop's point).

Records in `2026-11-voice-isolation-service-path/` (`ab.jsonl`, `stop.jsonl`): numbers and each session's
reference-scored errors and word count; no transcripts and no audio.

## 1. Thread priority in the service path

| arm | sessions | priority (before → after) | locked | switch, ms | load | stopped | of which before the speech ended | result after the speech, s | WER % |
|---|---|---|---|---|---|---|---|---|---|
| thread's own (0) | 40 | unchanged | 40/40 | 1317 [2152] | 0.33 [0.40] | **26/40** | 13 | 3.69 [14.94] | 22.1 |
| urgent audio (−19) | 39 | capture 0 → −19, warm-up 0 → −19 | 39/39 | 1321 [1992] | 0.32 [0.37] | **14/39** | 6 | 3.92 [15.18] | 21.5 |

Median [max]. `switch`: from the lock to isolated audio; `load`: x7's busy time over the audio it took, per session,
warm-up included (the guard judges 2 s windows from the switch at 0.5, so a session averaging 0.33 can still stop);
`result after the speech`: the caller's result (`final=` in our `SttTiming: listen apps` line, less the mic's opening)
after the end of the user's speech in the clip.

| run (arm order) | stops, own priority | stops, urgent audio |
|---|---|---|
| 1 (A first) | 4/10 | 3/10 |
| 2 (B first) | 6/10 | 4/9 |
| 3 (A first) | 8/10 | 4/10 |
| 4 (B first) | 8/10 | 3/10 |

- **Paired by clip** (39 pairs): stopped in both 10, only at the thread's own priority 15, only at urgent audio 4
  (exact sign test p = 0.019). x7's session load was lower at urgent audio in 23 pairs and higher in 15 (median
  −0.004): the guard counts wall-clock time on the capture thread, waits for a core included, and those waits are
  what the priority shortens. It doesn't make x7 cheaper.
- **When the stops came**, in seconds after the switch: at the thread's own priority from 1.3 to 21.2 s, at urgent
  audio from 5.4 to 19.4 s. Half the stops or more in each arm came after the user's speech had ended (the final decode
  and Smart Turn are the busiest part of a session). Those don't touch the text.
- **The stop rate at the thread's own priority** (65 %) is higher than #191's 50 % on clean clips: these sessions
  run longer (5 s tail; a second talker keeps Smart Turn waiting), so they give the guard more windows to trip.
- **No cost found:** the result came a median 0.1 s *earlier* per pair at urgent audio (18 later, 21 earlier), and
  the text was the same within noise (WER −1.4 points [−6.6, +3.8], paired bootstrap). The decoder and DF3 keep
  their own priority; x7 takes about a third of one core.

## 2. A stop in the middle of an utterance

| cond | sessions | locked | switch, ms | stopped | stop after the switch, s | speech still to come at the stop, s |
|---|---|---|---|---|---|---|
| DF3 alone | 30 | – | – | – | – | – |
| x7 + DF3 | 30 | 30/30 | 1048 [1526] | 0 | – | – |
| x7 + DF3, stopped | 30 | 30/30 | 1126 [1620] | 27 | 3.8 [3.8] | 6.6 [13.4], at least 3.0 |

Three `x7stop` sessions ended at a pause before the second window came (Smart Turn), so they never stopped.

WER %, Parakeet Ultra, 10 clips per cell:

| cell | DF3 alone | x7 + DF3 | x7 + DF3, stopped |
|---|---|---|---|
| clean | 5.4 | 5.4 | 5.1 |
| talker-near | 34.0 | 16.6 | 35.7 |
| talker-0 | 80.9 | 79.0 | 92.2 |
| all | 40.1 | 33.7 | 44.3 |

Paired by clip (WER points, 95 % bootstrap interval):

| comparison | clean | talker-near | talker-0 | all |
|---|---|---|---|---|
| x7 + DF3 vs DF3 alone | +0.0 [−0.7, +0.7] | −17.4 [−33.4, −1.2] | −2.0 [−33.1, +26.3] | −6.4 [−18.6, +4.9] |
| x7 stopped vs DF3 alone | −0.2 [−0.8, +0.0] | +1.7 [−8.1, +11.5] | +11.2 [−5.0, +29.0] | +4.2 [−2.3, +11.3] |
| x7 stopped vs x7 throughout | −0.2 [−0.7, +0.0] | +19.1 [+6.1, +32.6] | +13.2 [−3.7, +35.2] | +10.7 [+2.9, +19.9] |

Before and after the stop's point: each clip's reference split where the `x7stop` session stopped (as a fraction of
the speech, so a steady speech rate is assumed), the same split for all three conditions; the 27 clips that stopped.

| cell | DF3 alone, before / after | x7 + DF3, before / after | x7 stopped, before / after |
|---|---|---|---|
| clean | 1.4 / 0.0 | 0.9 / 0.6 | 0.9 / 0.0 |
| talker-near | 20.8 / 44.4 | 23.0 / 1.0 | 23.6 / 39.9 |
| talker-0 | 84.2 / 77.7 | 108.5 / 47.3 | 101.1 / 83.0 |

(WER %; about 180 words before and 190 after per cell.) "Before" is mostly audio x7 hadn't isolated yet: the lock
needs 3 s of speech and the switch came a second later, so all three conditions start alike. After the stop the
stopped session is DF3 alone again, in its words and its other behaviour:

| cell | result after the speech, s: DF3 alone | x7 + DF3 | x7 stopped |
|---|---|---|---|
| clean | 2.09 | 2.09 | 2.02 |
| talker-near | 6.50; Stop tapped 3 | 2.44; 0 | 6.01; 4 |
| talker-0 | 5.23; Stop tapped 4 | 2.32; 1 | 3.36; 5 |

The user's last word was missing from the result's last three words in 7 of 10 `talker-near` sessions with DF3
alone, 1 with x7 running on and 8 with x7 stopped. On `talker-0`, an equally loud second talker, x7 often locks onto
the wrong voice (#186: about half the time; here 108.5 % WER before the stop point with x7), so neither arm is useful
there; that cell's differences aren't significant.

## Not done

- **Speaker or live-mic plays:** none (ClipMic only, as the issue asked).
- **The stop's cost in the service path itself:** measured in the top-app cpuset, where the forced stop is the only
  stop. The audio path after a stop is the same code in both; in the service path the decoder is slower, which this
  doesn't model.
- **The priority in front** (keyboard, Dictate, popup): not re-measured. x7 never came near the guard there (#191),
  and a priority can't add stops; whether it moves the decoder's timing in front is untested.
- **Other phones and Android versions:** the 6a granted nice −19 to an ordinary app thread. A phone that refuses it
  keeps the thread as it was (`UrgentAudioPriority` catches the refusal), so it would stop as often as before.
- **Screen off:** every session ran with the screen awake. With the screen off the slower clocks would make stops
  more frequent at either priority.
- **A guard that rides out single spikes** (two windows in a row over the line) was not tried.
