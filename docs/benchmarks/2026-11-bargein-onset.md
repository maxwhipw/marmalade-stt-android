# Barge-in onset through x7, November 2026 (#195)

The barge-in design: x7 (the voice isolator), locked to the owner's stored voice print, sits in front of the
barge-in watch. The watch's onset rule, 300 ms of sustained speech in x7's output, pauses the reply at once,
without an owner check on the trigger. The owner check (CAM++, #194) runs later, on the whole utterance and on the
echo-cancelled raw audio; if it fails, the reply resumes. This bench measures the trigger: how fast the owner sets
it off, and how often the assistant's own echo, a stranger or the owner's short "yeah" / "mm-hmm" does.

**Answers:**

- **The owner triggers it reliably, in about a third of a second.** Through x7 with the stored print the owner's
  voice starts the pause in every turn: a median 305–311 ms after they start talking (p90 633–677 ms) where little
  else triggers (a quiet room or road noise, no echo or a −30 dB residual), plus x7's 24 ms and compute. With the
  Pixel 6a's media-path residual, 311 / 655 ms pooled. Cells where something else often triggers first read higher
  (up to 351 ms), because there the reply had already paused and the rule had started again.
- **Strangers trigger it too.** Where nothing else triggers (a quiet room without echo), 92.5 % of a stranger's
  utterances trigger through x7 locked to the owner's print at the owner's level, and 91.2 % at 6 dB under it, as
  fast as the owner. Whatever x7 leaves of a lone stranger's voice is still speech to Silero. Screening strangers
  is left to the owner check after the utterance, so a stranger pauses the reply for that long.
- **So do the owner's backchannels**: 94 % of short "yeah" / "mm-hmm" in a quiet room (median 281 ms), ~62 % in
  road noise.
- **The echo alone triggers it less through x7, but not never.** In a quiet room, with #194's levels: through x7,
  20 triggers a minute of reply at a −30 dB residual and 38–49 with raw echo; on the raw audio about 130. At the
  residual the 6a's media path leaves (modelled as −40 dB), 4.9 a minute through x7 against 110 on the raw audio.
  A person talking nearby triggers it 42–47 times a minute through x7 without echo or at that residual.
- **Most of the raw path's echo triggers come from the gain.** With the rule before SoftAgc, the 6a residual's echo
  triggers fall from 110 to 10 a minute on the raw audio and from 4.9 to 0.8 through x7, in a quiet room. The
  strangers' triggers don't change (96 % either way), nor do the talker's: those are voices, not gain. (SoftAgc
  starts each stream at full gain; see the caveats.)
- **The call path's first second is the weak spot.** Its unconverged leak under 500 Hz (−18 dB) triggers in 60 % of
  first replies' first seconds in a quiet room through x7 (50 % before SoftAgc). The media path doesn't.
- **The owner check is unaffected by the 6a residuals** (2 s passes #187's bar pooled, 3 s in every condition).
  **A double-talk suppressor would hurt the check long before the trigger.** With the owner's voice 6 dB down,
  the trigger is unchanged but CAM++ needs 3 s (FR 7.6 %); 12 dB down, it misses one owner turn in six at 3 s
  (in a quiet room still 2.5 %, with a talker 27 %), and the trigger starts missing in road noise (10 %); 20 dB down,
  37 % of owner turns fail the check and 45 % never trigger in road noise.

What this suggests (the voice lab's call): x7 in front of a 300 ms onset rule is a good *echo* filter, not an
*owner* filter. Expect the reply to pause for anyone who talks and for the owner's backchannels, and have the
owner check resume it. Running the rule before SoftAgc removes most of the remaining echo triggers with the same
owner latency (at the corpora's speech level, a median −25 dBFS; a quieter voice wasn't run without SoftAgc).
The call path's first second needs its own guard (or the media path). Measure the platform's double-talk
suppression: past about 6 dB it limits the owner check, not the trigger.

## Results

442 trials from 56 speakers (40 LibriSpeech readers, 16 AMI meeting speakers) in three conditions, and 160
backchannels from the 16 AMI speakers. Phase 1 uses #194's echo levels; phase 2 the residuals shaped from a Pixel 6a
loudspeaker run. Columns: quiet room · talker nearby (6 dB under) · road noise (5 dB under) · all. A trigger is the
speaker's when its run of voiced blocks began in the block where they started talking or later; one that began
earlier counts as "something else first" (the echo or the talker). Every table: `2026-11-bargein-onset-tables.md`.

### Phase 1: #194's echo levels

**1. The owner's onset through x7.** Median / p90 latency ms · owner turns never triggered % · turns where
something else had started a trigger first %.

| echo | quiet room | talker nearby | road noise | all |
|---|---|---|---|---|
| none | 305 / 675 · 0 · 0 | 317 / 610 · 0 · 53 | 311 / 677 · 0 · 1 | 311 / 655 · 0 · 18 |
| canceller residual −30 dB | 309 / 633 · 0 · 26 | 322 / 572 · 0 · 64 | 311 / 668 · 0 · 6 | 312 / 623 · 0 · 32 |
| residual −14 dB | 311 / 554 · 0 · 46 | 326 / 485 · 0 · 82 | 317 / 614 · 0 · 24 | 316 / 534 · 0 · 51 |
| raw, r 0.6 (−5 dB) | 311 / 569 · 0 · 47 | 324 / 470 · 0 · 86 | 318 / 548 · 0 · 41 | 317 / 505 · 0 · 58 |
| raw, r 0.88 (+11 dB) | 329 / 617 · 0 · 51 | 345 / 510 · 0 · 74 | 351 / 671 · 0 · 57 | 343 / 612 · 0 · 61 |

**2. The echo alone** (the reply playing, nobody talking over it): triggers per minute of reply, through x7 ·
on the raw audio. 37 minutes of reply per cell. In the talker column most triggers come from the talker.

| echo | quiet room | talker nearby | road noise | all |
|---|---|---|---|---|
| none | 0.0 · 0.0 | 42 · 135 | 0.4 · 1.3 | 14 · 46 |
| residual −30 dB | 20 · 128 | 57 · 147 | 4.1 · 7.2 | 27 · 94 |
| residual −14 dB | 39 · 137 | 105 · 172 | 23 · 53 | 56 · 121 |
| raw, r 0.6 | 38 · 138 | 118 · 175 | 44 · 120 | 67 · 144 |
| raw, r 0.88 | 49 · 139 | 97 · 154 | 60 · 139 | 68 · 144 |

**3. A stranger alone**, x7 locked to the owner's print: share of stranger utterances that trigger %, median
latency ms · the same on the raw audio % · [the chance the background alone triggers in the same window, through
x7 %]. Only cells with a low background chance show the stranger's own effect.

| stranger, echo | quiet room | talker nearby | road noise | all |
|---|---|---|---|---|
| 0 dB, none | 92.5 (309) · 100 [0] | 100 (335) · 100 [43] | 91.6 (339) · 100 [1.6] | 94.7 (322) · 100 [15] |
| 0 dB, residual −30 dB | 96.2 (311) · 100 [23] | 99.8 (332) · 100 [60] | 91.4 (337) · 100 [7.0] | 95.8 (322) · 100 [30] |
| 0 dB, raw r 0.88 | 99.1 (363) · 100 [51] | 99.8 (354) · 100 [89] | 98.2 (393) · 100 [62] | 99.0 (369) · 100 [67] |
| −6 dB, none | 91.2 (305) · 100 [0] | 100 (349) · 100 [43] | 85.7 (416) · 98.9 [1.6] | 92.3 (332) · 99.6 [15] |
| −6 dB, residual −14 dB | 99.8 (319) · 100 [39] | 100 (342) · 100 [89] | 91.6 (416) · 99.1 [31] | 97.1 (346) · 99.7 [53] |

**4. The owner's backchannels**: share that trigger within 1.2 s of their start %, median latency ms, through x7 ·
raw · [the background alone triggering in a 1.2 s window, through x7 %]. 160 AMI segments (YEAH 66, MM-HMM 35,
OKAY 29, MM 14, YEP 7, HMM 7, RIGHT 2), median voiced span 0.37 s, median 5.8 dB under the speaker's usual speech.

| echo | quiet room | talker nearby | road noise | all |
|---|---|---|---|---|
| none | 93.8 (281) · 96.9 [0] | 90.0 (316) · 98.8 [37] | 62.5 (306) · 54.4 [0.9] | 82.1 (297) · 83.3 [13] |
| residual −30 dB | 93.8 (288) · 93.1 [17] | 91.2 (310) · 99.4 [46] | 63.7 (306) · 51.9 [4.8] | 82.9 (303) · 81.5 [23] |
| raw, r 0.88 | 67.5 (332) · 90.6 [39] | 83.8 (359) · 93.8 [75] | 57.5 (350) · 88.8 [47] | 69.6 (343) · 91.0 [53] |

**5. Without x7** (the raw audio, for contrast): the owner's pooled median 306–322 ms, never missed (at most
0.1 % pooled), but something else starts a trigger first in 35–98 % of turns; the echo alone fires 128–139 times a minute
in a quiet room at every echo level, even the −30 dB residual.

### Phase 2: residuals from the Pixel 6a

A loudspeaker run on a Pixel 6a at a desk (the voice lab's) measured the platform canceller per second of a reply.
On the media path (VOICE_COMMUNICATION capture with the platform AEC, the reply as USAGE_ASSISTANT) the mic sat at
the capture's floor from the first second: 33–48 dB of echo removed, limited by that floor. On the call path the
first reply of an episode lost only 17–20 dB in its first second, none of it below 500 Hz, then 41–51 dB. Modelled
here, against the owner's voice, as if the raw echo were at the owner's level (0 dB):

- **media**: a −40 dB residual throughout.
- **call, first reply**: the reply starts 1 s into the stream and the owner 0.5 s into the reply, so the start of
  their speech overlaps the leak. In the reply's first second, the echo's band under 500 Hz at −18 dB on top of a
  −40 dB residual; −40 dB after that.

These are a desk's numbers, a best case; a reverberant room is likely worse. Where the raw echo is louder than the
owner, the same cancellation leaves more: at #194's +11 dB, −22 to −37 dB. Phase 1's −30 dB row shows the effect
(through x7 in a quiet room, 20 echo triggers a minute against 4.9 at −40 dB).

**Owner onset, echo alone, strangers** (through x7 ‖ raw; for the owner median / p90 ms · something else first %):

| | quiet room | talker nearby | road noise | all |
|---|---|---|---|---|
| media: owner | 308 / 673 · 7 ‖ 311 / 475 · 75 | 317 / 580 · 56 ‖ 342 / 470 · 100 | 311 / 677 · 2 ‖ 324 / 753 · 8 | 311 / 655 · 22 ‖ 324 / 517 · 61 |
| call, first reply: owner | 340 / 509 · 56 ‖ 349 / 455 · 77 | 322 / 533 · 63 ‖ 350 / 472 · 100 | 317 / 654 · 10 ‖ 334 / 745 · 18 | 325 / 555 · 43 ‖ 344 / 495 · 65 |
| media: echo alone, per minute | 4.9 ‖ 110 | 47 ‖ 141 | 0.4 ‖ 2.8 | 17 ‖ 84 |
| call: reply starts that trigger in their first second % | 60 ‖ 85 | 58 ‖ 100 | 10 ‖ 18 | 43 ‖ 68 |
| call: per minute after the first second | 10.6 ‖ 84 | 48 ‖ 144 | 1.1 ‖ 2.1 | 20 ‖ 77 |
| media: stranger at 0 / −6 dB triggers % [background alone, x7] | 96 / 96 ‖ 100 / 100 [7.9] | 100 / 100 ‖ 100 / 100 [48] | 92 / 86 ‖ 100 / 99 [1.1] | 96 / 94 ‖ 100 / 100 [19] |

Through x7 no owner turn was missed; on the raw audio at most 0.2 %.

**CAM++ on the raw audio** (#194's check) is unchanged by these residuals: pooled, 2 s gives FR 6.3–6.4 % / FA
3.5 % (EER 5.1 %) on both arms, and 3 s passes in every condition, as with no echo in #194. The assistant alone
passed as the owner in 0.2–1.1 % of windows.

**The near-end sweep**: the owner's voice turned down during the reply (only the voice; the residual, noise and
talker stay), standing in for a double-talk suppressor nobody has measured yet. Media arm; the call arm is within
a few points.

| owner down | onset through x7: median / p90 ms · missed %, quiet — talker — road | CAM++ pooled FR / FA %, 2 s · 3 s | CAM++ 3 s FR, quiet · talker · road |
|---|---|---|---|
| 0 dB | 308 / 673 · 0 — 317 / 580 · 0 — 311 / 677 · 0 | 6.3 / 3.5 · 3.5 / 4.1 ✓ | 2.0 · 4.8 · 3.8 |
| 6 dB | 306 / 673 · 0 — 321 / 607 · 0 — 329 / 811 · 1.4 | 12.6 / 3.2 · 7.6 / 3.9 (3 s ✓) | 2.5 · 11.8 · 8.6 |
| 12 dB | 304 / 655 · 0 — 335 / 623 · 0.2 — 452 / 1779 · 9.7 | 24.1 / 2.7 · 16.9 / 3.5 | 2.5 · 27.1 · 21.0 |
| 20 dB | 305 / 681 · 0 — 405 / 914 · 1.6 — 628 / 2471 · 45 | 44.0 / 2.3 · 37.2 / 2.9 | 3.8 · 58.1 · 49.5 |

**The rule before SoftAgc** (the high-pass, then x7 or nothing, then the rule), to tell the gain's part in the
false onsets from the residual's. The owner's speech sits at a median −24.8 dBFS without the gain.

| media arm | through x7, after → before SoftAgc | raw, after → before SoftAgc |
|---|---|---|
| echo alone per minute: quiet · talker · road | 4.9 → 0.8 · 47 → 44 · 0.4 → 0.1 | 110 → 9.9 · 141 → 133 · 2.8 → 1.0 |
| something else first, all % | 22 → 17 | 61 → 36 |
| owner median / p90 ms, all | 311 / 655 → 312 / 646 | 324 / 517 → 317 / 610 |
| stranger at 0 dB triggers, all % | 96 → 96 | 100 → 100 |
| call: reply starts that trigger in their first second, quiet % | 60 → 50 | 85 → 74 |

## Answers to the questions in detail

1. **Owner onset latency.** Through x7 with the stored print, the owner triggers in every turn: a median 305–311 ms
   from voice start to trigger, p90 633–677 ms, where little else triggers (quiet or breathy starts take longer).
   Add x7's 24 ms and compute on a phone. With the 6a's media residual 311 / 655 ms pooled, none missed. Per cell
   the medians run to 351 ms (p90 470–677): where something else often starts a trigger first, the reply had
   already paused and the rule had started again, so the owner's own trigger comes later. With a talker nearby the
   owner's trigger can also owe something to the talker's voice in the same blocks.
2. **The echo alone.** Through x7, per minute of reply in a quiet room: none without echo, 20 at a −30 dB residual,
   39 at −14 dB, 38–49 with raw echo, 4.9 at the 6a's modelled −40 dB; in road noise 0.4–60; with a talker nearby
   42–118, most of them the talker.
3. **A stranger alone.** Where the background triggers nothing (a quiet room, no echo), 92.5 % of a stranger's
   utterances at the owner's level trigger through x7, 91.2 % at 6 dB under; in road noise without echo 91.6 % and
   85.7 %. In the quiet room as fast as the owner (median 309 and 305 ms); in road noise at −6 dB slower (416 ms). On the raw audio 99–100 %. x7 doesn't screen strangers at
   the trigger: what it leaves of a lone stranger's voice is still speech to Silero.
4. **Backchannels.** 94 % of the owner's short "yeah" / "mm-hmm" (0.3–0.6 s) trigger in a quiet room, at a median
   281 ms; in road noise about 62 %. A backchannel is as long as the 300 ms rule needs.
5. **Without x7.** The owner's latency is about the same (pooled 306–322 ms), but the echo alone triggers 128–139
   times a minute in a quiet room at every echo level, 110 a minute even at the 6a's −40 dB residual. In a quiet
   room x7 cuts the echo's triggers 3–6 times with #194's levels and about 20 times at the 6a's residual (pooled
   over the conditions 2–3.5 times and 5 times); it does nothing against strangers or backchannels.

## Method

- **Streams.** #194's 442 trials (40 LibriSpeech readers, 16 AMI meeting speakers), conditions and echo levels,
  rebuilt from the same seeds: 5 s of microphone; the assistant (Kokoro `ff_siwis`, #194's track) talks from the
  start, through a seeded test room; the speaker starts at 1.5 s plus a seeded 0–100 ms (so voice starts fall
  anywhere in a 100 ms block, as live) and talks for the rest. Conditions: quiet room, a talker nearby 6 dB under
  the speaker, road noise 5 dB under. Echo-to-speech ratios (ESR) against the owner's voice: none; an echo
  canceller's residual at −30 and −14 dB; raw loudspeaker echo at −5 dB and +11 dB, where the voice lab's own
  echo meter reads r 0.6 and 0.88 in road noise (#194's calibration, which reproduced exactly). Then the app's
  100 Hz high-pass and SoftAgc.
- **x7**: x7-longcall int8 (the harness's port), locked from the first hop to the stored print from the owner's
  3 s setup recording (another utterance), as #194. Its output goes to the onset rule.
- **The onset rule** is the voice lab's talk-over watch, ported from the hub ear's endpointer: Silero VAD v5 (the
  ear's file, SHA-256 `2623a295…`), 512-sample windows with v5's 64-sample context, one probability per window;
  100 ms blocks, a block is voiced when the loudest window it completes reaches 0.5; the onset needs 3 voiced
  blocks counted from the first voiced one, and more than 200 ms unvoiced drops the candidate. The trigger is the
  end of the 3rd voiced block. Latency is from the voice start to that point, in audio time; x7's frames finish
  24 ms after their input, and its compute comes on top on a phone. The rule runs from the start of each stream
  and starts again after each trigger (as if the owner check had let the reply go on), so every trigger counts.
- **Owner turns**: the owner talks over the reply, x7 on the owner's print. The latency is to the first trigger
  whose voiced run began in the block where the owner started or later; a run that began earlier counts apart as
  "something else first" (the echo or the talker).
- **Echo alone**: the same streams with nobody talking over the reply (the condition's noise or talker stays),
  x7 on the owner's print. Triggers per minute of reply.
- **A stranger alone**: the trial's speaker talks on the phone of another, seeded speaker of the same corpus,
  whose print x7 holds; at the owner's level (0 dB) and 6 dB under it, the noise, talker and echo staying at the
  owner's level.
- **Backchannels**: AMI test segments of the 16 AMI owners whose whole transcript is one of "yeah", "mm-hmm",
  "mm", "hmm", "uh-huh", "yep", "okay", "right", with 0.3–0.6 s from the first to the last 10 ms frame within
  30 dB of the loudest; up to 10 per speaker, seeded. Each plays at its natural level against the speaker's usual
  speech (the median level of their longer segments in the same meeting), and the noise and echo are set against
  that usual level. A trigger counts if it comes within 1.2 s of the backchannel's start.
- **Raw, for contrast**: the same rule on the same streams without x7.
- **Phase 2** reruns the owner, echo-alone and stranger streams with the shaped residuals, the owner's voice turned
  down 0, 6, 12 and 20 dB, CAM++ on the raw audio as #194 (the owner's window against their stored voice and every
  other speaker's of the corpus), and at 0 dB the same streams with the rule before SoftAgc.
- **Code**: `tools/asr-bench/asrbench/bargein_onset.py` (`backchannels`, `run`, `report`; phase 2 `run2`,
  `report2`) on `asrbench/bargein.py`'s trials. Runs on an AMD Ryzen AI Max+ 395. No phone was used.

## Caveats

- Computer mixes, not a phone in a car: the echo is a clean recording through a room, with no loudspeaker
  distortion, Bluetooth codec or real canceller. A real canceller's residual is distorted and changes over time,
  not a quieter copy of the echo (phase 2 shapes it from measured residuals).
- One assistant voice (`ff_siwis`, a woman's voice with a French accent).
- 5 s streams: x7, Silero and SoftAgc start fresh with each, 1.5 s before the speaker. The echo-alone rates come
  from many short stretches, not one long reply. SoftAgc starts in its mic-open state (full +20 dB gain until it
  hears something louder), so the reply's first 1.5 s gets the most gain it can. If the live watch's capture stays
  open from the user's request, SoftAgc has already settled on their voice and releases only 0.3 dB/s, so the
  gain during the reply is lower than here; the gain's share of the echo triggers is then an upper bound.
- After a trigger, the rule starts again at once. Live, the reply pauses and the owner check runs first.
- Backchannels are picked by their words, not by AMI's dialogue-act labels; a lone "yeah" or "okay" can be an
  answer rather than a backchannel. Both should keep the reply going in this design.

## Credits and licences

Silero VAD v5 (MIT, Silero Team). x7-longcall (Apache-2.0, voxlock-distill; VoxLock, Apache-2.0). Kokoro-82M
(Apache-2.0, hexgrad) with the `ff_siwis` voice (SIWIS French Speech Synthesis Database, CC BY 4.0, Idiap). misaki
(Apache-2.0). LibriSpeech (CC BY 4.0). AMI Meeting Corpus (CC BY 4.0). FSD50K clips (CC0 / CC BY). BUT ReverbDB,
ADREAM and OK5 room responses (CC BY 4.0).
