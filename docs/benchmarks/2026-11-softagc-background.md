# SoftAgc and a quieter background talker, November 2026 (#170)

#166 found that SoftAgc, the app's own gain control on phones without a platform AGC, lifts a
quieter background talker along with the user: on the Krisp benchmark's office recordings Parakeet
Ultra's WER was 27 % without the gain and 42 % with it. Removing the gain is not the answer (room
and FLEURS speech are about 5 points worse without it). This bench asks whether a different
SoftAgc stops lifting the background talker without losing anything elsewhere.

**Answers:**

- **Why it happens:** SoftAgc's level envelope falls 3 dB per second whenever the user pauses, so
  the gain climbs back toward its +30 dB ceiling within seconds. A colleague talking 10–20 dB under
  the user during that pause ends up almost as loud as the user, and Silero and the model take
  them for the user.
- **A safe change exists: a slower release (0.3 dB/s instead of 3) and a lower ceiling (+20 dB
  instead of +30)**, `agc-r03m20` below. On Parakeet Ultra, in an office built from real AMI
  meetings (the user's own headset, colleagues across the room at their real turns), WER falls
  **14.0 points with colleagues 10 dB quieter (72.7 → 58.7 %) and 22.8 points at 20 dB quieter
  (53.4 → 30.6 %)**, and the colleagues' words transcribed during the user's pauses drop from 149
  to 113 and from 105 to 44 per minute. A second talker 5 dB under the user: −4.1 points; a TV
  at 10 dB: −0.8. **No cell is significantly worse**: on clean, quiet (−45 dBFS), road noise, a
  reverberant room, FLEURS (real speech around −58 dBFS) and SVQ's real phone recordings the
  largest rise is +0.15 points (the room). Parakeet 110M, Canary 180M and Whisper turbo agree:
  better in the meetings by 9 to 22 points, and no cell significantly worse on any of them.
- **End of dictation:** on clean, quiet, room and FLEURS speech the early ends and median end
  times stay within 2 points and 0.02 s; with a TV at 10 dB fewer dictations never end on their
  own (80 → 56 %). With a second voice the ends that do come are later (below).
- **The price:** after loud speech the gain now rises slowly, so a soft last word is lost a little
  more often: Ultra loses the last word in 13 of the 124 20 dB meeting windows instead of 4
  ("yeah", "good start") and in 17 of 200 room clips instead of 14; the other engines lose about
  as many or more in the meetings (up to 6 → 16 % on turbo), and Krisp shows almost none (0–3 %
  throughout). With a second talker, dictations also end a little later (median 2.36 → 2.78 s at
  10 dB). Those losses
  are inside the WER numbers above.
- **The ceiling alone (+20 dB, `agc-m20`) is the cautious half-step:** it is never significantly
  worse anywhere (no ▲; its largest rise is +0.27 on SVQ's clean recordings) and takes 6.5 and 10.2
  points off the meetings, under half of the full change.
- **On Krisp's real office and call-centre recordings it removes nearly all of the harm:** Ultra's
  WER falls 14.6 points in the office (42.2 → 27.6 %) and 12.9 in the call centre (32.2 → 19.3 %),
  against 15.1 and 15.1 for no gain at all, and the background talkers' words drop from 88 to 55
  and from 83 to 40 per minute. Parakeet 110M: −13.8 and −10.9. This run reproduces #166's Krisp
  numbers for today's gain and no gain to the second decimal.
- **With DeepFilterNet3 at 6 dB on** (#172's default for many languages) the winner doesn't change:
  against DF3 after today's gain, DF3 after the pick is −12.2 and −19.6 points in the meetings and
  −12.5 and −12.6 on Krisp, no cell significantly worse, and with a TV playing half as many
  dictations hang open (54 → 26 %).

## Recommendation

Change SoftAgc's `RELEASE_DB_PER_SECOND` from 3.0 to 0.3 and `MAX_GAIN_DB` from 30 to 20 (two
constants in `SoftAgc.kt`, and the same two in the harness's `session.SoftAgc`). Nothing else in the
algorithm changes: instant attack, the −20 dBFS target, the −50 dBFS start (full gain for a quiet
first word) and the −1 dBFS peak cap stay. All four engines and Krisp agree. Before it ships: one
live check on the Pixel 6a (a dictation with a colleague talking in the pauses, before and after),
since every number here comes from injected audio.

| variant | verdict | why |
|---|---|---|
| **release 0.3 dB/s, ceiling +20 dB** (`agc-r03m20`) | **ship** | Largest gain on background talkers of any variant that loses nothing elsewhere. |
| ceiling +20 dB alone (`agc-m20`) | fallback | Never significantly worse; under half the benefit. |
| release 0.3 dB/s alone (`agc-r03`), speech cap 0 dB (`agc-b0`) | don't | Nearly as good on talkers, but significantly worse in the room (+0.7, +0.8). |
| ceiling +12 dB (`agc-m12`) | don't | Worse in the room (+0.9). |
| target −26 dBFS (`agc-t26`) | don't | Worse in the room (+1.8), little help in the meetings. |
| speech cap 0 dB + ceiling 20, release 1 dB/s + ceiling 15 | close second | No ▲, a little less gain than the pick. |
| speech cap 6 or 12 dB, ceiling +15 dB | weaker | No ▲, smaller gains. |
| release 1 dB/s (`agc-r1`) | don't | Smaller gains, and worse on SVQ's clean recordings (+0.35 ▲). |

## Parakeet Ultra (the default engine): every variant

Δ WER points against today's SoftAgc; ▲/▼: the 95 % paired bootstrap interval excludes 0 (▲
worse). The first row is today's WER (%). 200 clips per cell, 100 FLEURS, 150 per SVQ cell, 124
meeting windows per meet cell (29 s on average).

| variant | clean | quiet | road 5 | TV 10 | talker 10 | talker 5 | room | FLEURS | SVQ bg speech | SVQ clean | meet 10 | meet 20 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| today (WER %) | 5.13 | 5.28 | 8.73 | 8.82 | 14.65 | 27.93 | 7.15 | 6.09 | 22.37 | 5.49 | 72.66 | 53.44 |
| no gain | +0.26 | +0.47 | +1.14 | -0.70 | -2.11 ▼ | -4.78 ▼ | +5.07 ▲ | +5.42 ▲ | -2.61 | +0.18 | -20.59 ▼ | -23.81 ▼ |
| release 1 dB/s | +0.12 | +0.12 | +0.00 | -0.23 | -1.49 ▼ | -3.17 ▼ | +0.35 | -0.09 | -1.40 | +0.35 ▲ | -6.68 ▼ | -12.66 ▼ |
| release 0.3 dB/s | +0.12 | +0.09 | +0.21 | -0.70 ▼ | -1.67 ▼ | -3.52 ▼ | +0.73 ▲ | -0.13 | -1.21 | +0.27 | -11.71 ▼ | -21.20 ▼ |
| ceiling +20 dB | +0.03 | -0.12 | -0.06 | -0.12 | -0.06 | -1.03 | +0.12 | -0.18 | +0.19 | +0.27 | -6.46 ▼ | -10.19 ▼ |
| ceiling +15 dB | +0.06 | -0.26 | -0.41 | -0.44 | -0.35 | -1.17 | +0.64 | -0.13 | -0.28 | +0.62 | -9.52 ▼ | -14.86 ▼ |
| ceiling +12 dB | +0.06 | -0.44 ▼ | -0.18 | -0.53 | -0.82 | -0.64 | +0.91 ▲ | +0.22 | +0.00 | +0.62 | -12.44 ▼ | -17.37 ▼ |
| target −26 dBFS | +0.06 | -0.03 | -0.59 ▼ | -0.41 | -1.79 ▼ | -2.78 ▼ | +1.76 ▲ | -0.22 | -3.08 ▼ | +0.18 | -3.20 ▼ | -2.27 |
| speech cap 12 dB | -0.03 | +0.00 | +0.00 | +0.00 | +0.03 | +0.00 | +0.00 | +0.00 | +0.00 | +0.00 | -1.43 ▼ | -2.11 ▼ |
| speech cap 6 dB | +0.09 | +0.03 | +0.03 | -0.12 | -0.41 | -0.94 ▼ | -0.06 | +0.00 | -0.47 | +0.00 | -5.21 ▼ | -9.72 ▼ |
| speech cap 0 dB | +0.23 | +0.12 | +0.06 | -0.47 | -1.52 ▼ | -3.25 ▼ | +0.79 ▲ | -0.09 | -1.40 | +0.27 | -10.16 ▼ | -18.10 ▼ |
| **release 0.3 + ceiling 20** | +0.12 | -0.12 | +0.00 | -0.76 ▼ | -1.70 ▼ | -4.07 ▼ | +0.15 | -0.27 | -0.37 | +0.09 | -13.97 ▼ | -22.83 ▼ |
| speech cap 0 + ceiling 20 | +0.15 | -0.09 | -0.03 | -0.67 | -1.55 ▼ | -3.99 ▼ | +0.29 | -0.27 | +0.47 | +0.09 | -12.08 ▼ | -20.69 ▼ |
| release 1 + ceiling 15 | -0.03 | -0.26 | -0.41 | -0.53 | -1.64 ▼ | -3.52 ▼ | +0.56 | -0.09 | -1.86 | +0.44 | -12.24 ▼ | -20.05 ▼ |

Cells: "talker" is a second LibriSpeech voice at that SNR under the clip; "meet" the AMI office
proxy with the colleagues 10 or 20 dB under the user; "SVQ bg speech" SVQ's real phone recordings
with a podcast, talk radio or video playing nearby; "quiet" the clip at −45 dBFS; FLEURS as recorded
(its speech is around −58 dBFS). "Speech cap D" keeps the gain in a pause at most D dB above the
gain the loudest recent hop got, whatever made it (that memory falls 0.5 dB/s); the first round was release,
ceiling and speech cap; the second round (ceiling 15 and 12, target, combinations) followed it.

**The pick and the fallback, with intervals** (last / first: % of utterances whose last / first
reference word was deleted; leak: the colleagues' words transcribed while only they talk, per
minute, or the second talker's words per utterance):

| cell | today WER % | today leak | today last / first | pick Δ [95 %] | pick leak | pick last / first | ceiling 20 Δ [95 %] | ceiling 20 leak | ceiling 20 last / first |
|---|---|---|---|---|---|---|---|---|---|
| clean | 5.13 |  | 2 / 2 | +0.12 [-0.06, +0.33] |  | 2 / 2 | +0.03 [-0.17, +0.22] |  | 2 / 2 |
| quiet | 5.28 |  | 3 / 2 | -0.12 [-0.53, +0.21] |  | 2 / 2 | -0.12 [-0.53, +0.24] |  | 2 / 2 |
| road 5 | 8.73 |  | 7 / 4 | +0.00 [-0.65, +0.71] |  | 7 / 4 | -0.06 [-0.77, +0.67] |  | 7 / 4 |
| TV 10 | 8.82 |  | 4 / 2 | -0.76 ▼ [-1.56, -0.06] |  | 6 / 2 | -0.12 [-0.64, +0.48] |  | 4 / 2 |
| talker 10 | 14.65 | 0.94 | 2 / 1 | -1.70 ▼ [-3.01, -0.60] | 0.78 | 3 / 2 | -0.06 [-0.83, +0.73] | 0.94 | 4 / 1 |
| talker 5 | 27.93 | 1.61 | 7 / 2 | -4.07 ▼ [-6.30, -2.17] | 1.42 | 6 / 0 | -1.03 [-2.37, +0.14] | 1.61 | 6 / 0 |
| room | 7.15 |  | 7 / 2 | +0.15 [-0.47, +0.78] |  | 8 / 2 | +0.12 [-0.35, +0.57] |  | 8 / 2 |
| FLEURS | 6.09 |  | 1 / 0 | -0.27 [-0.62, +0.04] |  | 1 / 0 | -0.18 [-0.48, +0.09] |  | 1 / 0 |
| SVQ bg speech | 22.37 |  | 1 / 0 | -0.37 [-2.94, +1.98] |  | 2 / 0 | +0.19 [-2.17, +2.46] |  | 2 / 0 |
| SVQ clean | 5.49 |  | 1 / 0 | +0.09 [-0.50, +0.72] |  | 1 / 0 | +0.27 [-0.34, +0.90] |  | 1 / 0 |
| meet 10 | 72.66 | 148.8 | 3 / 4 | -13.97 ▼ [-19.05, -9.29] | 112.9 | 6 / 3 | -6.46 ▼ [-10.24, -3.15] | 137.6 | 5 / 3 |
| meet 20 | 53.44 | 104.6 | 3 / 5 | -22.83 ▼ [-29.30, -17.37] | 44.0 | 10 / 6 | -10.19 ▼ [-14.07, -6.71] | 71.5 | 6 / 6 |

No gain leaks 87.7 and 33.8 words per minute in the meetings: the pick gets most of the way there at
20 dB and part of the way at 10 dB, where the colleagues are loud enough to be heard without any
gain. The meeting WERs are high for every variant: AMI is conversational speech full of
fragments and fillers, the colleagues overlap the user, and a 10 dB margin is close.

**Where the variants differ.** Slowing the release is what keeps the background down: in a pause
the gain now climbs 3 dB in 10 s instead of up to 30 dB. On its own it costs the room cell (+0.73 ▲,
last-word deletions 7 → 10 %); with the lower ceiling as well, the room is back to +0.15 (8 %). This
bench didn't take apart why the two interact there. The speech cap behaves like a slower release (at 0 dB it is nearly the same thing) and is no better, and lowering the
target lowers the user with the background, so it helps neither.

### End of dictation (Parakeet-independent: Silero and Smart Turn)

Each cell: early ends % / missed ends % / late ends % / median end latency in s, Pause 1.2 s (the
default), as #166 defines them (late: more than 1 s after the same clip's clean run today).

| variant | clean | quiet | road 5 | TV 10 | talker 10 | talker 5 | room | FLEURS |
|---|---|---|---|---|---|---|---|---|
| today | 4 / 0 / 0 / 1.25 | 3 / 0 / 1 / 1.26 | 4 / 4 / 15 / 1.67 | 0 / 80 / 6 / 1.98 | 0 / 66 / 18 / 2.36 | 1 / 64 / 20 / 2.68 | 4 / 0 / 2 / 1.25 | 4 / 0 / 0 / 1.28 |
| no gain | 3 / 0 / 0 / 1.24 | 4 / 1 / 2 / 1.27 | 4 / 6 / 8 / 1.49 | 1 / 46 / 24 / 2.17 | 0 / 62 / 22 / 2.86 | 0 / 62 / 22 / 2.80 | 5 / 4 / 1 / 1.25 | 8 / 7 / 0 / 1.28 |
| ceiling +20 dB | 3 / 0 / 0 / 1.24 | 4 / 0 / 0 / 1.25 | 4 / 4 / 14 / 1.65 | 1 / 74 / 8 / 1.95 | 0 / 57 / 24 / 2.74 | 0 / 60 / 24 / 2.62 | 4 / 0 / 2 / 1.25 | 2 / 0 / 0 / 1.28 |
| **release 0.3 + ceiling 20** | 4 / 0 / 0 / 1.24 | 4 / 0 / 0 / 1.24 | 4 / 4 / 13 / 1.65 | 1 / 56 / 17 / 2.10 | 0 / 59 / 24 / 2.78 | 1 / 57 / 25 / 2.82 | 4 / 0 / 2 / 1.24 | 2 / 0 / 0 / 1.28 |

With a TV or a second voice, fewer dictations hang open (TV 80 → 56 %), and those that end come
later: late ends with the TV 6 → 17 %, median with a second talker at 10 dB 2.36 → 2.78 s (at 5 dB
2.68 → 2.82 s). Ending later with another voice is the pick's second, smaller cost. Smart Normal and Smart Quick show the
same picture; Smart Quick's early ends rise by at most 2 points (road 8 → 10 %, room 16 → 18 %).

## Krisp's real recordings

The Krisp Voice Isolation Benchmark's office (`work`, 96 recordings) and call-centre (106) sets, ~75 s
each, real background talkers (#166's cells, rerun unchanged). Leak: words of Finals inside
background-only stretches, per minute.

| engine, cell | today WER % (leak) | pick Δ [95 %] (leak) | ceiling 20 Δ [95 %] (leak) | no gain Δ [95 %] (leak) |
|---|---|---|---|---|
| Ultra, office | 42.21 (87.8) | -14.62 ▼ [-18.23, -11.25] (55.4) | -3.87 ▼ [-5.70, -2.18] (79.4) | -15.14 ▼ [-19.46, -11.20] (55.1) |
| Ultra, call centre | 32.22 (82.9) | -12.94 ▼ [-15.29, -10.59] (40.1) | -4.74 ▼ [-6.61, -3.00] (59.8) | -15.07 ▼ [-17.93, -12.19] (28.8) |
| 110M, office | 41.89 (85.2) | -13.83 ▼ [-17.83, -10.50] (53.2) | -2.68 ▼ [-4.38, -1.27] (78.5) | – |
| 110M, call centre | 29.07 (76.6) | -10.92 ▼ [-13.36, -8.55] (37.6) | -4.16 ▼ [-6.26, -2.22] (57.4) | – |
| Ultra + DF3 6 dB, office | 41.19 (82.4) | -12.49 ▼ [-16.34, -9.02] (51.8) | – | – |
| Ultra + DF3 6 dB, call centre | 31.63 (83.8) | -12.56 ▼ [-15.22, -10.12] (41.1) | – | – |

The DF3 rows compare DF3 after the pick with DF3 after today's gain. Krisp shows little of the
soft-last-word cost: last-word deletions stay between 0 and 3 % for every candidate on both engines.

## Other engines

The pick against today on every engine: Δ WER points (▲/▼ as above); today's WER in parentheses.
Whisper turbo ran seven cells only (it decodes slowly on the host); the ceiling-alone fallback ran on
Ultra and 110M.

| engine | clean | quiet | road 5 | TV 10 | talker 10 | talker 5 | room | FLEURS | SVQ bg speech | SVQ clean | meet 10 | meet 20 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Parakeet Ultra | +0.12 (5.13) | -0.12 (5.28) | +0.00 (8.73) | -0.76 ▼ (8.82) | -1.70 ▼ (14.65) | -4.07 ▼ (27.93) | +0.15 (7.15) | -0.27 (6.09) | -0.37 (22.37) | +0.09 (5.49) | -13.97 ▼ (72.66) | -22.83 ▼ (53.44) |
| Parakeet 110M | -0.15 (6.54) | +0.03 (6.51) | -0.18 (11.90) | -0.70 (11.43) | -4.89 ▼ (26.26) | -4.48 ▼ (48.53) | -0.15 (11.31) | +0.13 (8.04) | -1.96 ▼ (32.90) | -0.80 (9.56) | -13.29 ▼ (62.28) | -17.57 ▼ (45.57) |
| Canary 180M | -0.09 (6.57) | -0.21 (6.89) | +0.12 (11.31) | -0.62 (11.99) | -2.61 ▼ (26.96) | -1.41 (48.30) | +0.38 (10.46) | -1.51 ▼ (8.57) | -1.12 (32.99) | +0.53 (7.52) | -9.12 ▼ (64.47) | -21.78 ▼ (53.42) |
| Whisper turbo | +0.15 (5.83) | – | – | – | – | -0.32 (35.93) | -0.12 (8.73) | -0.22 (6.57) | -2.05 (20.78) | – | -10.33 ▼ (65.42) | -19.83 ▼ (50.36) |

**Parakeet 110M** agrees with Ultra: the pick is better in both meetings (−13.3, −17.6), with a
second talker (−4.9 at 10 dB, −4.5 at 5 dB) and on SVQ's background-speech recordings (−2.0), and
not significantly worse anywhere (largest rise +0.13, FLEURS). Its price is the same soft last
word, more often: last-word deletions in the 10 dB meetings go from 4 to 13 %. The ceiling alone is
again never significantly worse and helps only in the meetings (−6.1, −6.8) and on Krisp (−2.7,
−4.2).

**Canary 180M Flash** (its v4 files, as #166): better in both meetings (−9.1, −21.8), with a second
talker at 10 dB (−2.6) and on FLEURS (−1.5), and not significantly worse anywhere (largest rise
+0.53 on SVQ's clean recordings, inside its interval). Last-word deletions in the meetings: 10 → 14
and 11 → 18 %.

**Whisper turbo:** better in both meetings (−10.3, −19.8); the other five cells within their
intervals (SVQ's background speech −2.1, the largest move). Last-word deletions in the meetings:
6 → 12 and 6 → 16 %.

**The soft last word is the pick's main cost.** On every engine the meetings lose
the last word more often (Ultra 3 → 6 and 3 → 10 %, 110M 4 → 13 and 10 → 15 %, Canary 10 → 14 and
11 → 18 %, turbo 6 → 12 and 6 → 16 %); elsewhere the largest rise is 4 points (110M with a second
talker at 5 dB, 10 → 14 %). A meeting window ends on the user's last turn, and the lost words are
soft ones after a pause ("yeah", "good start" in the Ultra examples checked), which the slower gain
no longer lifts. The WER, which counts those words, still falls by 9 to 23 points.

## With DeepFilterNet3 at 6 dB on

#172 turned DF3 at 6 dB on by default for many languages (behind the #169 flag), after SoftAgc. The
pick was rerun on Parakeet Ultra with DF3 after it (`agc-r03m20+df3-al6`), against DF3 after
today's SoftAgc (`df3-al6`, #166's DF3, which this run reproduces: road 5 dB −1.03, TV 10 dB −1.23,
SVQ background speech −2.24 against today without DF3).

| cell | DF3 after today's SoftAgc, WER % | DF3 after the pick: Δ [95 %] | colleagues' words per minute (today+DF3 → pick+DF3) |
|---|---|---|---|
| clean | 5.22 | -0.12 [-0.38, +0.14] | |
| quiet | 5.30 | -0.26 [-0.55, +0.00] | |
| road 5 | 7.71 | +0.23 [-0.17, +0.71] | |
| TV 10 | 7.59 | +0.03 [-0.75, +0.86] | |
| talker 10 | 15.24 | -1.85 ▼ [-3.36, -0.45] | |
| talker 5 | 26.11 | -2.29 ▼ [-4.08, -0.52] | |
| room | 7.68 | -0.26 [-1.16, +0.55] | |
| FLEURS | 5.91 | +0.31 [-0.09, +0.78] | |
| SVQ bg speech | 20.13 | +0.93 [-0.66, +2.57] | |
| SVQ clean | 5.58 | +0.53 [-0.26, +1.44] | |
| meet 10 | 71.24 | -12.24 ▼ [-16.58, -8.16] | 147.3 → 114.9 |
| meet 20 | 51.01 | -19.61 ▼ [-25.14, -14.67] | 91.7 → 42.4 |

**The winner doesn't change with DF3 on.** DF3 is a noise suppressor and keeps every voice (#166),
so it does little for the meetings (−1.4 and −2.4 against today), and the pick's gain there
survives it whole, as it does on Krisp (−12.5 and −12.6, in the Krisp table). No cell is
significantly worse; the five small rises (largest SVQ background speech +0.93) are inside their
intervals, and on SVQ's background speech pick + DF3 is still 1.30 points below today without DF3
(95 % interval −3.76 to +0.91).

The end of dictation with DF3 on (Pause 1.2 s; early / missed / late % / median s):

| | clean | quiet | road 5 | TV 10 | talker 10 | talker 5 | room | FLEURS |
|---|---|---|---|---|---|---|---|---|
| DF3 after today's SoftAgc | 3 / 0 / 0 / 1.23 | 3 / 0 / 1 / 1.24 | 4 / 3 / 8 / 1.34 | 2 / 54 / 7 / 1.35 | 0 / 54 / 28 / 2.88 | 0 / 54 / 28 / 2.82 | 4 / 0 / 2 / 1.24 | 19 / 18 / 0 / 1.24 |
| DF3 after the pick | 4 / 0 / 1 / 1.23 | 3 / 1 / 1 / 1.24 | 4 / 2 / 5 / 1.32 | 2 / 26 / 14 / 1.42 | 1 / 52 / 26 / 2.74 | 1 / 53 / 29 / 2.84 | 4 / 0 / 2 / 1.24 | 1 / 1 / 0 / 1.27 |

Together they leave half as many dictations hanging with a TV at 10 dB (54 → 26 %). And #166's
FLEURS artefact disappears: with DF3 after today's gain, 19 % of FLEURS dictations "end early" and
18 % "never end" against a reference whose last segment is a breath or click Silero took for speech
(#166, End of dictation); with the pick both fall to 1 %, which fits a gain that no longer climbs
to +30 dB on those quiet trailing sounds (not checked clip by clip). It is the reference artefact
going away, not words saved: FLEURS lost 1 % of last words in both runs.

## Method

`tools/asr-bench/asrbench/cleanup.py`, #166's cleanup bench: each clip becomes a mic stream (0.5 s
before the speech, the clip, then 1 s for the WER runs or 5 s for the end-of-dictation runs), goes
through the 100 Hz high-pass and the gain under test, then the app's offline loop (Silero, the
utterance cap, partials and Finals) or its end-of-dictation gate (Silero and Smart Turn), as #166
describes. Today's SoftAgc and the variants are `session.SoftAgc` with keyword arguments
(`AGC_VARIANTS`); `report_170.py` makes the interval tables.

- **The harness's SoftAgc is the app's, bit for bit.** `asrbench.softagc_parity` compiles
  `SoftAgc.kt` with the Kotlin compiler and compares the two on synthetic streams (a quiet first
  word, long pauses, a background talker under the user, hops near clipping, digital zeros) and on
  eight of the bench's FLEURS streams: every output sample is identical. The test suite checks the
  recorded hashes.
- **The variants** change only these knobs: the release rate, the ceiling, the target, or a cap
  on the gain in a pause relative to a slowly falling memory of the loudest hop level. Every
  variant keeps the instant attack, the −50 dBFS start and the −1 dBFS peak cap. A gain driven by
  Silero was considered and not run: Silero can't tell the user from a colleague, so it would hold
  or release the gain for both alike, and running the VAD before the gain would need it to work on
  the quiet signal the gain exists for.
- **The AMI office proxy** (`meet-10`, `meet-20`; `corpus --ami`) sits next to Krisp's office
  recordings as a check that isn't under a non-commercial licence. From AMI's 16 test meetings, for each
  participant, up to two windows of at most 30 s that start at one of their turns and end before
  a turn of theirs would be cut, with at least 5 s of them talking alone and 5 s of the others
  talking without them (124 windows, 29 s and 41 reference words on average, 9.7 s of
  colleagues-only speech). The user is their own headset recording at its recorded level; every
  other participant's headset segments go in at their real times through a room impulse
  response, 10 or 20 dB under the user (levels measured over speech only). The reference is the
  user's own transcript; the leak count uses the colleagues-only stretches, as #166's Krisp count
  did.
- **Cells:** #166's base set clean, at −45 dBFS, with road noise at 5 dB, a TV at 10 dB, a second
  talker at 10 and 5 dB, and a reverberant room; FLEURS-en as recorded; SVQ's background-speech and
  clean recordings; the two meeting cells. Speech levels quoted (FLEURS around −58 dBFS) are each
  clip's RMS over its louder half of 100 ms hops, before any gain, median over the cell's clips.
  #166's corpus is regenerated exactly by its seed:
  today's WER on clean (5.13 %) and SVQ background speech (22.37 %) match #166's table.
- **Engines:** Parakeet Ultra (the shipped 4-bit encoder) for the screen; the pick, the fallback and
  today's gain on Parakeet 110M; the pick and today's on Canary 180M Flash (v4 files, as #166) and
  Whisper turbo (seven cells); everything else int8, with ONNX Runtime's x64 quantisation precision
  fix, on an AMD Ryzen AI Max+ 395.
- **Scoring:** WER after the Whisper normaliser, Δ with a 95 % paired bootstrap interval (2000
  resamples), as #166.

## Limits

- **The AMI proxy** is real speech and real turn-taking, but the room and the level of the
  colleagues are simulated, and the user is a close headset. Krisp, which is real end to end,
  agrees with it.
- **The meeting windows aren't independent:** 124 windows from 16 meetings, and one participant's
  window is another's background. Their intervals are somewhat too narrow; the effects there are
  large enough that no conclusion changes.
- **Many comparisons, no correction.** 12 variants and no gain in 12 cells on Ultra: a few ▲ or ▼
  are expected by chance. The pick's case rests on large effects (−14 and −23 in the meetings, −15
  and −13 on Krisp, −4 with a second talker), repeated on four engines, and on no cell moving
  significantly against it; the losers' room losses (+0.7 to +1.8) repeat across variants of the same kind.
- **No real microphone or phone.** Like #166, the streams are injected; the 6a's platform noise
  suppressor is not in the loop. #176's Pixel 6a check (below) ran the app itself.
- **Very quiet speech:** below about −40 dBFS the lower ceiling gives up to 10 dB less gain than
  today. FLEURS (speech around −58 dBFS, a tenth of it below −62) showed no loss from that, nor did
  #176's 6a check at −62 dBFS; speech quieter still wasn't tested.

## Pixel 6a check (#176)

The pick shipped in #176 after a check on a Pixel 6a (no platform AGC, so SoftAgc runs). Two debug
builds that differ only in SoftAgc's two constants: the parent commit (release 3 dB/s, ceiling +30)
against the change (0.3 dB/s, +20). Parakeet Ultra, listening through the app's RecognitionService
as another app would call it, end of speech by Smart Turn (the default for other apps). Clips:
synthetic (TTS) sentences from the harness's dictation set, a LibriSpeech test-other voice as the
colleague.

- (a) **talker**: three sentences 0.7 s apart, the other voice 10 dB under from 0.5 s before the
  user to 6 s after;
- (b) **soft ends**: two sentences, the last 0.8 s of the second fading to −14 dB;
- (c) **plain**: one or two sentences.

**Fed in as the microphone** (the debug ClipMic: the real mic opens, its samples are swapped for the
clip, then the app's high-pass, SoftAgc, VAD, Smart Turn and model run as usual). Deterministic: two
reps gave identical text. The user's speech at −30, −45 and −62 dBFS RMS on a −70 dBFS floor (−87 at
−62).

| | before | after |
|---|---|---|
| (a) the other voice's words in the text, 3 clips × 2 reps, user at −30 / −45 dBFS | 86 / 78 | **36 / 36** |
| (a) the same at −62 dBFS, 3 clips | 20 | 18 |
| (a) text arrives after the user's last word, median, −30 / −45 / −62 | 9.0 / 9.5 / 9.2 s | 9.3 / 9.5 / 9.3 s |
| (b) last word kept, −30 / −45 / −62 | 6/6, 6/6, 3/3 | 6/6, 6/6, 3/3 |
| (b) end, median, −30 / −45 / −62 | 1.48 / 1.62 / 2.34 s | 1.53 / 1.73 / 2.38 s |
| (c) user-word errors, −30 / −45 / −62 | 2/84, 2/84, 0/42 | 2/84, 2/84, 0/42 (same text) |
| (c) end, median, −30 / −45 / −62 | 1.39 / 1.35 / 1.30 s | 1.34 / 1.39 / 1.75 s |

The counts include a few number-format differences ("6 45", "2" for "two") that both builds share.
What the change removed is the other voice once the user had stopped ("by the Duke. After my own
plans and design, in the house which the Duke had given me. It was"); a phrase the colleague says in
the user's short gaps between sentences still gets in on both. Both keep the dictation open while
the colleague keeps talking: the VAD still hears them, only their words are no longer written.

**Played from the phone's speaker** (a quiet room). The 6a's echo canceller, which the app
attaches to the microphone since #134, removes the phone's own speaker output once it has converged,
about 4–5 s into a clip: in every play with it on, on both builds and at media volume 6 and 18, the
level fell to the floor a few seconds in and Smart Turn ended the dictation after the first sentence.
**Any live test that plays from the 6a's own speaker needs the echo canceller off.** The 14 plays below ran
on both builds with a local test patch that skips only the echo canceller (not part of the change),
so the recording took the 6a's plain input path rather than its echo-cancelled one; levels may
differ a little from what users' 6a records. Volume 18 put the user at about −42 dBFS, volume 6 at
about −62.

| | before | after |
|---|---|---|
| (a) talker, volume 18, 2 clips | the other voice's last sentence in one clip, same text both | same text as before |
| (b) soft ends, volume 18 / 6 | 1/1, 1/1 kept, no errors | 1/1 kept; at volume 6 "2026" became "2023" (the other 16 words right) |
| (c) plain, volume 18 / 6 (1 + 2 clips) | 1 / 0 word errors | 1 / 1 ("555 Zin 142") |
| (b) and (c) ends, range | 1.2–2.4 s after the user | 1.1–2.2 s |

Live, at −42 dBFS, the change made no difference on the two talker clips: both builds wrote the same
text, other voice included. Soft ends and plain dictation were no worse, at the ordinary level or at
−62 dBFS. A handful of single plays can't separate the builds; the injected runs above and the bench
are the evidence for the talker gain.

## Credits and licences

- AMI Meeting Corpus (CC BY 4.0), the edinburghcstr/ami IHM test split; LibriSpeech (CC BY 4.0);
  FLEURS (CC BY 4.0); SVQ (CC BY 4.0); FSD50K (CC0 / CC BY); People's Speech (CC BY 4.0); BUT
  ReverbDB, ADREAM and OK5 room impulse responses (CC BY 4.0).
- Krisp Voice Isolation Benchmark (Krisp Technologies, CC BY-NC 4.0), HF revision 626bac8c, work and
  call-centre sets: used for evaluation only, kept on the benchmark host and deleted after the run,
  never committed, no training or tuning on it.
