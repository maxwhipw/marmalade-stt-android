# DeepFilterNet3 and the platform noise suppressor on a real microphone, November 2026 (#169)

#166 and #172 chose DeepFilterNet3 capped at 6 dB ("Reduce background noise") on injected audio, with
no phone microphone in the loop and none of the platform's own processing. This pass plays the same
kind of speech-plus-noise mixes through a Pixel 6a's speaker into its own microphone, and runs the app's
real capture path, in four conditions: DF3 off/on × the platform `NoiseSuppressor` on/off. The question
it answers: when DF3 is on, should the app stop attaching the platform suppressor?

**Answers:**

- **On the Pixel 6a the platform noise suppressor does nothing to our audio.** It attaches and enables
  without error, but its own HAL dump says "Do not apply effect on non-offload stream". With it on or
  off, the noise before the speech differs by 0.15 dB or less in road noise. WER doesn't move either:
  −1.2 points, interval [−6.2, +3.9], over all 50 clips with each clip played in both DF3 arms.
- **So whether DF3 turns it off makes no difference on this phone. The recommendation is still to turn
  it off while DF3 is on** (and keep it on while DF3 is off, as today). On a phone whose suppressor does
  work, two suppressors would run back to back. #166 found that more attenuation (12 dB, uncapped) loses
  where 6 dB doesn't, and stacking a second suppressor is more attenuation of the same kind. That last
  step is reasoning, not a measurement: no phone in this pass has a working platform suppressor.
- **DF3 helps live as it did in the bench:** with Parakeet Ultra, −16.6 WER points over the 40 noisy
  clips [−26.6, −7.7], pooled over both suppressor arms. Most of that is TV noise (TV 5 dB −29.2,
  TV 0 dB −31.4, both significant). Road 5 dB −6.7 and road 0 dB +0.8 are not significant, and clean
  is −1.1. Parakeet 110M, checked at 0 dB only, agrees: TV −22.8, road +1.7 (not significant).
- **DF3 makes dictations end a little later:** about 0.15 s on clean speech (median 1.48 → 1.63 s
  after the last word with the suppressor on, 1.38 → 1.56 s with it off). After a TV stops, about
  0.3–0.5 s later.
- **Nothing odd specific to DF3:** no word-chopping beyond what today's audio has (DF3 trials lost a
  first word less often: 28 of 100 against 41 of 100), and no failures. The level log shows DF3
  taking exactly its 6 dB cap off steady road noise. Two things go wrong with or without DF3: in road
  noise at 0 dB, a dictation sometimes ends on the noise before the speech starts (5 of 40 trials);
  and with a TV playing, a dictation never ends while the TV talks (79 of 80 trials).

## Setup

- **Phone:** Pixel 6a, Android 14, lying where it sits on its charger in a quiet indoor room with
  nobody home, untouched between plays. With nothing playing, the room's floor at the mic is about
  −70 dBFS.
- **Source:** the clips play from the phone's own speaker (`TestAudioPlayerService`, media stream) at
  media volume **17 of 25**. Lower volumes were too quiet: at 12, clean speech reached the mic at
  about −53 dBFS before SoftAgc; at 16, −47 dBFS. At 17, the speech parts of the clean clips
  measured −43.9 dBFS, within the −40 to −55 range of real dictation. Volume was restored to 0 (muted,
  as found) after every cell.
- **Capture:** a debug build (`-PdebugIdSuffix`, arm64) of this branch, through the app's
  RecognitionService (the path other apps and keyboards use) from the debug `SpeechTestActivity`:
  `VOICE_RECOGNITION`, 16 kHz, 100 ms hops, the high-pass, **SoftAgc as it was before #176** (the
  Pixel has no platform AGC; #176's release 0.3 dB/s and +20 dB ceiling merged after this build), DF3 per condition, Silero, and the
  default end of dictation for other apps (Smart Turn). Engine: Parakeet Ultra (the 4-bit v15
  encoder), kept loaded.
- **Echo canceller off in every condition** (`DebugKnobs` `platformAec=false`). The 6a's echo
  canceller gets the phone's own playback as its reference and, once it converges (about 4–5 s,
  found in #176), it removes the clip itself, speech included. With it off this is the plain input
  path, not the HAL's echo-cancelled path: in real use the noise and the voice don't come out of the
  phone, so the canceller has nothing to remove.
- **Conditions** (switched per trial with `DebugKnobs`, debug builds only): **today** (suppressor on,
  DF3 off), **DF3** (suppressor on, DF3 on), **NS off** (neither), **DF3 alone** (suppressor off, DF3
  on). DF3 is the stateful export of `docs/benchmarks/2026-11-df3-stateful.md` (8,784,321 bytes,
  SHA-256 `e3badf55…22c8`), capped at 6 dB, as `Df3Denoiser` runs it.
- **Clips** (`tools/live-mic/make_clips.py`): #166's English mixes, built by its own
  `asrbench.cleanup.build`. Ten speech clips: five LibriSpeech test-clean, two AMI IHM and three
  synthetic dictation, 4–8 s each. Each comes in five cells: clean, road 5 dB, road 0 dB, TV 5 dB and
  TV 0 dB. Road is FSD50K traffic and car noise. TV is #166's TV room: People's Speech talkers over a
  music bed, through a room. Every file has 1.5 s of noise before the speech and 5 s after it, and the
  speech is set to −24 dBFS RMS in every cell, so only the noise changes. That makes 50 files and 200
  trials, played one cell at a time. Each clip plays its four conditions back to back, in an order
  rotated from clip to clip, after one warm-up dictation per cell.
- **Measured per trial** (`tools/live-mic/driver.py`, `analyze.py`): the transcript, scored with the
  harness's English normaliser; when the result came, relative to the clip's last speech sample
  leaving the player; and each hop's level before SoftAgc, after it and after DF3. The levels come
  from a per-hop log in the throwaway build, `tools/live-mic/level-log.patch`, which is not committed
  to the app. No audio was recorded or stored, only these numbers and the app's transcripts. If a
  dictation hadn't ended 3 s after the clip ended, Stop was tapped and the result taken as it came.

## WER

WER %, 10 clips per cell (170 reference words per cell; the TV cells exceed 100 % because the
dictation keeps transcribing the TV after the speaker stops, see below):

| cell | today (NS on, DF3 off) | NS on, DF3 on | NS off, DF3 off | NS off, DF3 on |
|---|---|---|---|---|
| clean | 7.8 | 6.7 | 7.8 | 6.7 |
| road 5 dB | 15.0 | 10.0 | 17.8 | 9.4 |
| road 0 dB | 30.6 | 25.0 | 30.6 | 37.8 |
| TV 5 dB | 80.6 | 50.0 | 72.8 | 45.0 |
| TV 0 dB | 142.2 | 117.2 | 141.7 | 103.9 |
| all noisy (40) | 67.1 | 50.6 | 65.7 | 49.0 |

Differences in WER points, paired 95 % bootstrap over clips. "Pooled" counts each clip in both arms
of the other switch, which doubles the plays behind each number:

| comparison | clean | road 5 | road 0 | TV 5 | TV 0 | all noisy |
|---|---|---|---|---|---|---|
| **DF3 on vs off, pooled** | −1.1 [−2.8, 0.0] | −6.7 [−20.9, +1.9] | +0.8 [−15.1, +17.6] | **−29.2** [−49.4, −13.1] | **−31.4** [−54.0, −14.3] | **−16.6** [−26.6, −7.7] |
| **NS off vs on, pooled** | 0.0 [−0.8, +0.9] | +1.1 [−2.3, +5.5] | +6.4 [−2.5, +20.4] | −6.4 [−23.7, +9.6] | −6.9 [−21.2, +5.5] | −1.5 [−8.0, +5.0] |
| DF3 (NS on) vs today | −1.1 | −5.0 | −5.6 | **−30.6** | **−25.0** | **−16.5** [−24.4, −9.5] |
| with DF3: NS off vs on | 0.0 | −0.6 | +12.8 | −5.0 | −13.3 | −1.5 [−11.2, +8.7] |
| without DF3: NS off vs on | 0.0 | +2.8 | 0.0 | −7.8 | −0.6 | −1.4 [−7.3, +4.3] |

Since the suppressor does nothing on this phone, "NS off vs on" is in effect the same condition played
twice. Its spread (up to ±13 points in a 10-clip cell) is how much a replay through the room varies, not
a suppressor effect. Most of it comes from single trials. Road 0 dB's +12.8 with DF3 is one dictation
that ended on the road noise before the speech began and returned only "Yeah." (27 errors). The
per-cell intervals are wide. The pooled noisy row and the TV cells are the ones that clear zero.

In the TV cells the session never ends while the TV talks (one trial of 80 did). Everything the TV
says until it stops, up to 5 s after the speaker, ends up in the transcript, which is most of the
error there. DF3 is a noise suppressor, not a voice isolator, so it doesn't stop that; it lowers the
TV enough that fewer of its words come through. #166's TV 0 dB gain for Ultra was smaller (−9.1)
because its WER runs stopped 1 s after the speech.

## End of dictation

Seconds from the clip's last speech sample to the result (median [quartiles]). The time includes the
player's output latency, which is the same in every condition:

| cell | today | NS on, DF3 on | NS off, DF3 off | NS off, DF3 on |
|---|---|---|---|---|
| clean | 1.48 [1.38, 1.54] | 1.63 [1.60, 1.74] | 1.38 [1.23, 1.48] | 1.56 [1.47, 1.74] |
| road 5 dB | 1.69 [1.61, 3.02] | 1.78 [1.57, 2.33] | 1.67 [1.49, 2.70] | 1.70 [1.53, 2.28] |
| road 0 dB | 1.61 [1.31, 2.56] | 1.94 [1.66, 2.39] | 1.78 [1.30, 2.69] | 1.64 [0.75, 2.01] |

- **Clean speech:** DF3 adds about 0.15 s at the median (0.15 and 0.18 s in the two suppressor arms),
  more than its 41 ms delay alone. 18 of its 20 clean trials ended within 2.1 s; two took 3.4 and
  3.5 s, against at most 1.9 s without DF3. Too few to call, but worth watching in step 3.
- **Road noise:** every condition ends most dictations within about 2 s. A dictation ended on the
  noise before the speech started in 2, 0, 1 and 2 of the road 0 dB trials (today, DF3, NS off,
  DF3 alone). None did so at 5 dB or in clean.
- **TV:** no condition ends while the TV plays (see above). Once it stops, the dictation ends 2.8 s
  later today and 3.3 s with DF3 (suppressor arms 2.7 / 3.1 s; medians over both TV cells, with
  trials still open at 3 s counted at the moment Stop was tapped). With DF3, 14 of 40 trials ended
  within 3 s, against 28 of 40 without.

## Levels at the mic and after DF3

Power means in dBFS: the noise in the 1 s before the speech, and the speech parts. "raw" is before
SoftAgc (the mic as the app reads it); "out" is what Silero and the engine get.

| cell | condition | noise raw | noise out | speech raw | speech out | out: speech − noise |
|---|---|---|---|---|---|---|
| clean | today | −63.2 | −33.2 | −43.9 | −25.8 | 7.5 |
| clean | DF3 | −63.4 | −39.3 | −44.0 | −26.3 | 13.1 |
| road 5 | today | −52.8 | −25.0 | −42.1 | −24.4 | 0.5 |
| road 5 | DF3 | −52.9 | −30.8 | −42.1 | −26.8 | 4.1 |
| road 0 | today | −45.3 | −23.3 | −40.0 | −23.9 | −0.6 |
| road 0 | DF3 | −45.2 | −29.5 | −40.1 | −27.1 | 2.4 |
| TV 5 | today | −46.9 | −23.9 | −41.9 | −25.4 | −1.5 |
| TV 5 | DF3 | −46.9 | −28.2 | −41.9 | −27.8 | 0.4 |
| TV 0 | today | −43.3 | −24.6 | −40.5 | −24.6 | 0.1 |
| TV 0 | DF3 | −43.5 | −28.5 | −40.5 | −28.2 | 0.3 |

- **DF3 takes its full 6 dB off steady road noise** (6.2 dB) and about 3 dB off the speech mixed with
  it, a net 3 dB at the engine. In TV it takes 4 dB off and gains 0.2–1.9 dB: the TV is mostly
  speech, which DF3 keeps.
- **The suppressor on vs off:** the raw noise level, the same clip with the suppressor on minus off,
  averages −0.05 to −0.15 dB in road noise (largest single clip −1.0 dB). In TV it averages +0.13 to
  +0.65 dB, in clean −0.10 to −0.63 dB, with single clips spreading ±4 dB on the −63 dBFS floor; the
  means don't point the same way. A working suppressor would take several dB off steady road noise.
- **Why:** during a capture, `dumpsys media.audio_flinger` lists one effect on our session, "Noise
  Suppressor", implementor Fortemedia: enabled, a tunneled hardware pre-processing effect
  (`liboffloadeffect.so`). Its HAL dump reads "Do not apply effect on non-offload stream". Our
  16 kHz `VOICE_RECOGNITION` capture is not an offload stream. #176 found that the 6a's echo
  canceller does act on this path; which implementation that is, and whether other Pixels' suppressors
  behave like this one, wasn't checked.

## Clipped words

The reference's first word missing from the transcript's first three words, of 10 trials per cell:

| cell | today | NS on, DF3 on | NS off, DF3 off | NS off, DF3 on |
|---|---|---|---|---|
| clean | 1 | 0 | 1 | 0 |
| road 5 dB | 2 | 2 | 3 | 0 |
| road 0 dB | 3 | 2 | 3 | 2 |
| TV 5 dB | 4 | 3 | 4 | 2 |
| TV 0 dB | 10 | 9 | 10 | 8 |

Without DF3, 41 of 100 trials lost a first word; with DF3, 28 of 100. Last words, counted the same way
in clean and road noise (the TV talks past the end, so its cells don't count), went missing in 11, 9,
11 and 10 of 30 trials: the dictation clips' addresses make that count noisy, and it shows no
difference.

## Second engine: Parakeet 110M

The same setup, Parakeet 110M (the small English engine), DF3 off vs on with the suppressor on (as
today), in the two 0 dB cells: 40 trials. The suppressor arms were left out once the dump showed it
does nothing here.

| cell | today | DF3 | DF3 − today |
|---|---|---|---|
| road 0 dB | 27.8 | 29.4 | +1.7 [−5.7, +9.8] |
| TV 0 dB | 109.4 | 86.7 | **−22.8** [−36.4, −9.5] |
| both (20 clips) | 68.6 | 58.1 | **−10.6** [−20.8, −1.2] |

As with Ultra: a large gain with a TV playing, nothing significant in road noise at 0 dB, and DF3
takes 6.1 dB off the road noise and about 3 dB off the speech. The end after the speech moved
1.87 → 1.79 s in road noise (medians); after the TV stopped, the result came about 0.35 s later with
DF3. First words lost: 14 of 20 trials without DF3, 10 with it.

## Limits

- **One phone, one room, one loudspeaker:** the phone's own speaker is small and close to its mic. A
  person speaking is further away and fuller in the low end. The echo canceller was off throughout, as
  explained above.
- **10 clips per cell:** only the pooled noisy row and the TV cells clear zero. Replay variation (see
  the suppressor rows) is about as large as the road-noise effects.
- **No phone with a working platform suppressor was available** (the Pixel 8a is Max's own phone,
  outside this pass). The recommendation to turn it off with DF3 on rests on #166's attenuation result,
  not on a live measurement.
- The SoftAgc in this build is the one before #176 (release 3 dB/s, ceiling +30 dB). #176's slower
  release and lower ceiling, merged since, lift a background talker less and may shift the TV
  results; the platform suppressor finding doesn't depend on it.

## Reproducing

`tools/live-mic/README.md`: the clip builder, the trial driver and the scorer. The pass ran on
2026-11-13 under the shared phone lock, one cell per hold.
