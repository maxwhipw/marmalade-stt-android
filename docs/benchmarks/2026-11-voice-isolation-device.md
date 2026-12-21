# Voice isolation on a Pixel 6a: the app's own x7 stream, live mic, November 2026 (#188)

#186 picked VoxLock's distilled x7-longcall student and measured it on a host and as a bare stream on a Pixel 6a.
#188 wired it into the app's capture path (`VoiceIsolator`, between SoftAgc and DeepFilterNet3; see
`docs/ARCHITECTURE.md`, "Voice isolation"). This pass runs that code on the 6a in real dictation sessions and asks:
does it lock on, does it keep up beside the speech model, and does it help text quality against DF3 alone, which
is what English dictation gets by default once DF3's model ships (#169)?

**Answers:**

- **It helps a lot with a second talker and costs little elsewhere.** Against DF3 alone, on Parakeet Ultra
  (10 clips per cell, WER %): talker 6 dB under the user through a room 32.8 → 12.6 (−20.2, significant),
  equally loud talker 82.4 → 61.9 (−20.4, just short of significant), road noise at 5 dB 1.1 → 3.6 (+2.5, not
  significant), clean 0.6 → 1.1 (+0.6, one word). All four cells together 29.2 → 19.8 (−9.4, significant).
- **It also lets the session end.** With a second talker, DF3 alone kept the session listening past the user's
  last word: in 6 of 20 talker trials it never ended on its own (Stop was tapped). With x7 the other voice is
  quiet enough for end-of-speech: 1 of 20, and the median wait after speech fell from 3.4 s to 2.1 s (all noisy
  cells). It also cut the user's last word less often (16 → 7 of 30 noisy trials).
- **It locks every time on these clips and keeps up in front.** It locked in 40 of 40 trials after a median 4.5 s
  of audio (at most 8.8 s), and the isolated audio started a median 1.2 s after the lock (at most 2.1 s; the
  warm-up runs off the capture thread). Over a session it took a median 24 % of real time on the capture thread
  beside Ultra's decodes, at most 29 %; none stopped.
- **In a slower cpuset it stops itself, as designed.** In the debug benchmark service (a foreground service, not
  the app in front: Android gives it cores 0–5 only, without the big cores) it took 32–53 % of real time and its
  load check stopped it in 5 of 6 sessions; those sessions went on with DF3 alone. #191 measured the other entry
  points since (`2026-11-voice-isolation-cpuset.md`): the voice keyboard, FUTO Keyboard's mic key included, runs
  in the top-app cpuset and x7 kept up; only our recognition service called by another app runs in `/foreground`,
  where the guard stopped it in 10 of 20 sessions.
- **Clean and road noise cost a little latency and a word now and then.** The result came a median 0.2 s later
  on clean clips (1.79 → 2.01 s) and 0.1 s later in road noise; the stream itself added 32 ms (42 ms since
  #188's review, which added a fade back at a stop). Road noise lost one
  last word in 10 trials (0 with DF3 alone).

## Setup

- **Phone:** Pixel 6a (Google Tensor G1), screen on. App: a debug build of this branch
  with its own package (`-PdebugIdSuffix`), so the installed app was untouched. Engine: Parakeet Ultra (int8 q4),
  Smart Turn on, VAD defaults.
- **Model:** x7-longcall's plain ONNX files (`enroll.onnx`, `chunk_int8.onnx`) from Hugging Face
  `YamiSukkehirho/voxlock-distill` revision `5fe7d0f2`, SHA-256-checked, copied into the app's files and selected
  with the debug knob (`DebugKnobs` `voiceIsolation=x7`). DF3: the stateful export (`tools/df3-export`).
- **Audio:** ClipMic (the debug build's file-backed microphone): each trial streams one WAV through the real
  capture path in real time, so nothing played from the speaker and the room's own sound played no part. The
  clips: 10 LibriSpeech test-clean utterances of 8–20 s, picked with seed 188 (`tools/live-mic/make_clips.py`,
  `CELLS=clean,road-5,talker-0,talker-near SETS=ls-clean:10 LEN=8,20 SEED=188`), mixed by the asr-bench cleanup
  harness, with a 1.5 s noise lead and a 5 s noise tail, the speech at −24 dBFS RMS:
  - `clean`: the utterance alone;
  - `road-5`: road noise at 5 dB SNR;
  - `talker-0`: a second LibriSpeech talker as loud as the user;
  - `talker-near`: the second talker through a room impulse response, 6 dB under the user (#187's cell).
- **Conditions:** `df3` (DF3 at 6 dB attenuation limit, platform noise suppressor off as the app does with DF3)
  and `x7` (x7 + DF3), the echo canceller off in both. 80 trials (40 clips × 2), driven by
  `tools/live-mic/driver.py --clipmic` from the debug `SpeechTestActivity` ("Listen: ours", the app in front),
  scored with `tools/live-mic/analyze.py`.
- **Isolation numbers** come from the session's own log line (`Voice isolation: locked=… switchMs=… load=…
  stopped=…`): `locked` is the input heard when it locked, `switchMs` the time from the lock to isolated audio,
  `load` the stream's busy time over the audio it took (warm-up included).

## Text quality

WER %, Parakeet Ultra, 10 clips per cell:

| cell | clips | DF3 alone | x7 + DF3 |
|---|---|---|---|
| clean | 10 | 0.6 | 1.1 |
| road-5 | 10 | 1.1 | 3.6 |
| talker-0 | 10 | 82.4 | 61.9 |
| talker-near | 10 | 32.8 | 12.6 |
| all noisy | 30 | 38.7 | 26.1 |
| all | 40 | 29.2 | 19.8 |

x7 + DF3 against DF3 alone, paired by clip (WER points, 95 % bootstrap interval):

| clean | road-5 | talker-0 | talker-near | all noisy | all |
|---|---|---|---|---|---|
| +0.6 [+0.0, +2.0] | +2.5 [−0.3, +5.8] | −20.4 [−43.3, +0.7] | −20.2 [−37.8, −4.9] | −12.7 [−23.1, −3.3] | −9.4 [−17.2, −2.2] |

The direction matches #186 and #187's host runs (talker cells much better, road noise a couple of points worse
against DF3 alone), on the phone's own int8 kernels and the app's own stream.

Clipped words: the reference's first / last word missing from the result's first / last 3 words (of 10 trials):

| cell | DF3 alone | x7 + DF3 |
|---|---|---|
| clean | 0 / 0 | 0 / 0 |
| road-5 | 0 / 0 | 0 / 1 |
| talker-0 | 7 / 10 | 7 / 5 |
| talker-near | 5 / 6 | 6 / 1 |

## Latency: when the result came

Seconds from the end of the user's speech to the final result, median [IQR]. "Stopped" = no end within 3 s of
the clip's end, so Stop was tapped; "early" = the session ended before the speech did.

| cell | DF3 alone | x7 + DF3 |
|---|---|---|
| clean | 1.79 [1.75, 1.99] | 2.01 [1.78, 2.20] |
| road-5 | 1.90 [1.67, 2.38] | 2.02 [1.89, 3.23] |
| talker-0 | 7.00 [4.87, 7.42]; stopped 3 | 2.37 [1.78, 3.26]; early 2, stopped 1 |
| talker-near | 6.33 [4.92, 6.79]; stopped 3 | 2.12 [1.97, 2.54] |
| all noisy | 3.40 [2.03, 6.68]; stopped 6 | 2.05 [1.86, 3.26]; early 2, stopped 1 |

The stream delayed the audio by a fixed 512 samples (32 ms) in this pass; since #188's review it is 672 (42 ms),
for a 10 ms fade back to the input when it stops. The two early ends in `talker-0` look like locks onto the other talker, whose speech ended first (not checked;
#186 found 53 % wrong locks with an equally loud talker).

## The isolator

| cell | trials | locked | lock at, s (median [max]) | switch, ms | load |
|---|---|---|---|---|---|
| clean | 10 | 10 | 5.4 [6.6] | 1226 [1521] | 0.224 [0.246] |
| road-5 | 10 | 10 | 5.3 [8.8] | 1236 [2143] | 0.247 [0.290] |
| talker-0 | 10 | 10 | 4.2 [4.6] | 1122 [1332] | 0.264 [0.280] |
| talker-near | 10 | 10 | 4.3 [4.7] | 1030 [1428] | 0.240 [0.294] |
| all | 40 | 40 | 4.5 [8.8] | 1188 [2143] | 0.240 [0.294] |

- Lock time includes the 1.5 s noise lead; it needs 3 s of voiced 10 ms frames (VoxLock's rule), so short
  dictations never lock and pass through (#186: 16 % of clean dictations).
- Until the switch, the audio passes through unchanged; the warm-up over the last ≤ 30 s runs on its own thread and
  catches up on the hops that arrived meanwhile, so the capture thread never waits for it.
- `load` is per session, warm-up included. The guard (`VoiceIsolator.MAX_LOAD`) stopped it when any 2 s of audio
  took more than half that audio's time; it never fired with the app in front.

### In the benchmark service

The same build and knobs in the debug `SpeedBenchmarkService`'s live sessions (Ultra, 3 `talker-near` clips and
1 clean clip, 6 sessions): Android ran the service in the `/foreground` cpuset, cores 0–5 (the Tensor G1's four
little and two middle cores, not the two big ones), confirmed by sampling the process's cpuset during the run.
There x7 took 0.32–0.53 of real time per session and the guard stopped it in 5 of 6 sessions (switch 1.7–6.5 s),
after which those sessions carried on with DF3 alone. In this build the guard's first window took in the whole
warm-up; since #188's review the warm-up has its own limit and the 2 s windows start at the switch, so this
cpuset may now keep it in some sessions (not re-measured). That is the guard doing its job, and also the reason the
app gates on the CPU probe's speed factor: `VoiceIsolation.MIN_SPEED_FACTOR` is 0.5 (the 6a's in-app probe read
191 ms here, factor 0.82; #186 read 282 ms, 0.56).

## Not done

- **Speaker plays** (talker mixes played from the phone's speaker into its own microphone, #187 step 4's second
  part) were not run: the media volume couldn't be set from the shell on this phone at the time, and the one
  attempt picked up real speech in the room instead of the clip. Nothing from it was kept. ClipMic covers the
  capture path end to end except the microphone and the room.
- **A keyboard's voice input from another app** was not timed here; #191 did
  (`2026-11-voice-isolation-cpuset.md`). FUTO Keyboard's mic key opens our voice keyboard, which runs in the
  top-app cpuset (0 stops in 20); our recognition service called by another app runs in `/foreground`, where the
  guard stopped x7 in 10 of 20 sessions.
- One clip set (LibriSpeech read speech) and one engine; the bystander and meeting cells of #186 weren't replayed.
