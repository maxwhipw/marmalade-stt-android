# Audio cleanup before the VAD and the model, November 2026 (#165, #166)

Does cleaning the microphone audio before Silero, Smart Turn and the speech model help the app?
Two candidates were asked for: **DeepFilterNet3** noise suppression (#166) and **VoxLock** voice
isolation (#165). GTCRN, the denoiser sherpa-onnx ships, ran as a comparator. Every candidate sits
where the app would run it, after the 100 Hz high-pass and SoftAgc, so it changes where utterances
start and end as well as what the model hears. The questions: WER with and without cleanup on noisy
speech, clipped soft endings, the effect on the end-of-dictation gate, and what it costs on a phone.
An earlier internal audio-prep study (October 2026, Parakeet Ultra only) found that
full-strength denoisers hurt Parakeet while DF3 capped at 6 dB after SoftAgc helped a little; this
bench repeats that through the app's own pipeline, on four engines, with the gate and the phone.

**Answers:**

- **DeepFilterNet3 with its attenuation capped at 6 dB is safe for English and worth shipping.**
  On English speech it is never significantly worse than today's pipeline, on any of the four
  engines, and it helps where the noise is heavy: Ultra's WER drops 2.5 points at road noise 0 dB,
  6.7 with kitchen noise at 0 dB, 9.1 with a TV at 0 dB, 2.2 on real phone recordings with a
  podcast or TV playing (SVQ); Whisper turbo's drops 2.8 at road noise 0 dB. On clean and quiet
  speech it changes nothing measurable (±0.3).
- **In other languages the evidence is mixed** (50 clips per cell): neutral on Ultra, better on
  German with road noise for Canary and turbo, but worse on Spanish road noise for Canary (+1.5)
  and on French for turbo (clean +0.8, road noise +3.4).
- **It clips fewer soft endings.** In heavy noise the last word of an utterance is deleted about a
  third less often (Ultra, 0 dB: road 16 → 10 %, kitchen 20 → 14 %, fan 20 → 12 %, TV 16 → 10 %),
  and the first word much less often (road 0 dB: 12 → 4 %).
- **It ends dictations sooner in steady noise.** With the default Pause 1.2 s gate, road noise at
  0 dB ends a dictation 1.44 s after the speech instead of 1.68 s (median), and a TV playing stops
  blocking the end so often (TV at 10 dB: 80 → 54 % of dictations never end on their own). With a
  second talker nearby it ends later (talker 10 dB: 2.36 → 2.88 s). It adds no early ends in
  English, apart from a reference artefact on FLEURS explained below; Spanish with road noise goes
  from 1 to 5 of 50 clips.
- **The 12 dB cap helps the gate more but is occasionally worse**: +1.9 points on Ultra and +2.1
  on 110M with a second talker at 10 dB, +1.3 on Italian with road noise, +4.4 on Canary in a
  reverberant room and +2.1 with Spanish road noise. **Uncapped DF3 and GTCRN make transcripts worse** in many conditions (uncapped
  DF3: +12 points in a room with road noise; GTCRN: +11.6 with a TV at 0 dB), both are worse even on
  clean speech on 110M (+1.6, +1.0), and they start more false turns on road noise. Don't ship either.
- **On a Pixel 6a (Tensor G1) DF3 costs 4–8 % of one big core alone and 7–17 % while the engine
  decodes**, and slows that decode by 21–29 %. The 16 → 48 → 16 kHz resampling it needs costs
  0.3 %. On the little cores it would take 21–45 % of a core.
- **VoxLock is not shippable as it is.** It is remarkable with a background voice: on the Krisp
  benchmark's office recordings Ultra's WER falls from 42 % to 9 % (call centre: 32 → 8 %) and the
  background talker's words drop from 88 per minute to 0.4; with a TV at 10 dB it removes every
  blocked end. But it makes road and fan noise worse (Ultra +2.5 to +3.7 points at 0–5 dB), it
  drops words in Krisp's telephone recordings (WER 5.9 → 19.8 %), it never locks on 14 % of
  ordinary dictations (too short), it locks onto the wrong talker in 53 % of clips with an equally
  loud second talker, a clean voice sample fails in a reverberant room (+21 points), and **it is not
  real-time on a Tensor G1**: one thread runs at 1.45× real time, and it needs three to four cores to
  keep up.
- **Side finding (out of scope):** SoftAgc raises a quieter background talker along with the user.
  On Krisp's office recordings Ultra's WER is 27 % with no gain and 42 % with SoftAgc (call centre:
  17 and 32 %), and the background talker's leaked words go from 55 to 88 per minute.

## Recommendation

| candidate | verdict | notes |
|---|---|---|
| **DF3, capped at 6 dB** | **ship** | A setting, "Reduce background noise": on by default for English, off by default for other languages until a wider language check; after one live-mic check (below). After SoftAgc, before Silero. |
| DF3, capped at 12 dB | don't (as the default) | Better gate in noise, but significantly worse in five cells across three engines. Not worth a second level in the UI. |
| DF3, uncapped | don't | Worse in road, room and non-English noise cells. |
| GTCRN | don't | Worse with TV and a second talker; false turns on road noise. |
| VoxLock, live | needs more | Real gains with background voices; losses in road noise and on telephone audio; not real-time on a Tensor G1. |
| VoxLock, voice sample | needs more | A clean sample fails in a reverberant room; needs a sample taken in the same place, and the same cost problem. |
| VoxLock + DF3 6 dB | needs more | Takes the best of both on Ultra (only the telephone recordings worse), at VoxLock's cost. |

**The DF3 setting, described (no app change made here):** one switch under the audio settings,
"Reduce background noise". Its default follows the dictation language: on for English, off for the
rest until FLEURS in the app's other languages with road noise (turbo and Canary, which serve them)
shows it is safe there; the user's choice overrides the default either way. The engine runs DF3 at
48 kHz on the 100 ms hop (resample up, ten 10 ms frames, resample down), with the attenuation limit
fixed at 6 dB, between SoftAgc and Silero. Off leaves today's pipeline untouched. No per-condition automatic switching: DF3
at 6 dB was neutral on clean speech in every cell, so an automatic gate would only save CPU. A
noise-floor gate (run DF3 only while the floor is above some level) could save that CPU on quiet
phones, but it wasn't benched. The switch's wording and place go through a design lab before it
ships.

**Before turning it on by default:** the Pixel 6a attaches its platform noise suppressor
(Fortemedia, "Pre Processing") to the app's capture, so on a real microphone DF3 would run on top of
it. Injected audio bypasses the platform effect, so this bench couldn't test the stack. One live-mic
pass (the same speech played from a speaker in a noisy room, DF3 on and off, platform NS on and off)
settles whether DF3 should turn the platform suppressor off when it is on.

**Building it:** the published DF3 ONNX graphs carry no GRU state between calls, so a streaming port
needs a re-export with the GRU states as inputs and outputs (or tract, which the `deep-filter` binary
uses). The phone cost below is for the published graphs, frame by frame; a stateful export does the
same arithmetic, but its cost is unmeasured.

## Parakeet Ultra (the default engine)

Δ WER points against today's pipeline (`softagc`); ▲/▼: the 95 % paired bootstrap interval
excludes 0 (▲ worse). The first row is today's WER (%). 200 clips per English noise cell, 50 per
language cell, 150 per SVQ cell, 265 Krisp recordings (office 96, call centre 106, telephone 63).
Full tables for every cell and engine: [2026-11-audio-cleanup-tables.md](2026-11-audio-cleanup-tables.md).

| candidate | clean | quiet | road 5 | road 0 | TV 5 | TV 0 | kitchen 0 | fan 0 | talker 5 | talker 0 | room | room+road 10 | FLEURS | SVQ + TV | Krisp office | Krisp call centre | Krisp telephone |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| today (WER %) | 5.13 | 5.28 | 8.73 | 15.45 | 14.71 | 34.58 | 20.98 | 17.61 | 27.93 | 73.12 | 7.15 | 16.35 | 6.09 | 22.37 | 42.21 | 32.22 | 5.86 |
| no gain | +0.26 | +0.47 | +1.14 | +1.61 | -1.67 | -5.30 ▼ | -0.59 | +0.56 | -4.78 ▼ | +0.56 | +5.07 ▲ | +3.46 ▲ | +5.42 ▲ | -2.61 | -15.14 ▼ | -15.07 ▼ | -0.81 ▼ |
| **DF3 6 dB** | +0.09 | +0.03 | -1.03 ▼ | -2.52 ▼ | -1.52 | -9.06 ▼ | -6.68 ▼ | -5.30 ▼ | -1.82 ▼ | -4.57 ▼ | +0.53 | -1.79 ▼ | -0.18 | -2.24 ▼ | -1.02 | -0.59 | -0.16 |
| DF3 12 dB | +0.03 | -0.12 | -0.76 | -1.70 ▼ | -2.17 ▼ | -11.23 ▼ | -6.57 ▼ | -4.92 ▼ | -1.29 | -6.68 ▼ | +0.70 | -0.62 | -0.04 | -2.70 ▼ | -2.49 ▼ | -1.46 ▼ | -0.06 |
| DF3 uncapped | +0.15 | +0.06 | +1.99 ▲ | +2.93 ▲ | +2.11 | -3.63 | -0.18 | +1.08 | +5.95 ▲ | -3.34 | +4.84 ▲ | +12.05 ▲ | -0.27 | -7.08 ▼ | -6.18 ▼ | -3.09 ▼ | +3.65 ▲ |
| GTCRN | +0.12 | -0.06 | +0.97 | +1.17 | +6.10 ▲ | +11.61 ▲ | -2.11 | -0.70 | +2.67 ▲ | +1.44 | +1.00 ▲ | +2.73 ▲ | +0.22 | +2.24 | +2.71 ▲ | +2.10 ▲ | -0.37 |
| VoxLock live | -0.03 | -0.09 | +2.61 ▲ | +2.46 ▲ | -1.38 | -7.42 ▼ | -0.29 | +3.71 ▲ | -6.77 ▼ | -12.87 ▼ | +0.21 | +1.38 | +0.13 | -3.63 ▼ | -33.26 ▼ | -23.92 ▼ | +13.96 ▲ |
| VoxLock sample | -0.15 | -0.18 | +4.54 ▲ | +7.71 ▲ | -5.89 ▼ | -16.63 ▼ | +1.64 | +13.70 ▲ | -18.17 ▼ | -58.50 ▼ | +20.60 ▲ | +36.62 ▲ | – | – | – | – | – |
| VoxLock + DF3 6 dB | +0.03 | -0.06 | +1.49 | +0.21 | -2.84 ▼ | -10.78 ▼ | -4.93 ▼ | +2.64 | -8.26 ▼ | -13.66 ▼ | +0.32 | +0.29 | +0.04 | -5.50 ▼ | -33.59 ▼ | -23.89 ▼ | +11.67 ▲ |

Cells: road/car, TV, kitchen and fan noise at an SNR in dB; "talker" is a second LibriSpeech voice
at that SNR; "room" a reverberant room; FLEURS-en as recorded; SVQ's real phone recordings with a
podcast or TV playing; Krisp: real office, call-centre and telephone-band recordings with
background talkers (it was seen by VoxLock's authors during development, so VoxLock's Krisp numbers
may be optimistic). Krisp has no second recording of each speaker, so there are no sample rows.
Eight cells have only their 68 LibriSpeech clips in the VoxLock rows (prep stopped part-way, in
manifest order): kitchen and fan at 10 and 0 dB, road and TV at 20 dB, TV at 0 dB and the room with
road noise. Their Δ WER is paired on those clips; the unpaired tables below (clipped endings, end
of dictation) compare 68 LibriSpeech clips with 200 mixed ones there. The rest have every clip.

In the cells not shown, DF3 at 6 dB is significantly better with a TV at 10 dB (−1.2) and a fan
at 10 dB (−0.7), and nowhere significantly worse; in the language cells (de/es/fr/it, clean and road 5 dB) it is within ±1.3
points, none significant.

### Clipped endings (Parakeet Ultra)

% of utterances whose last / first reference word was deleted.

| candidate | clean | road 5 | road 0 | TV 0 | kitchen 0 | fan 0 | talker 0 | room | room+road 10 | de road 5 | fr road 5 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| no gain | 3 / 3 | 8 / 6 | 16 / 14 | 16 / 10 | 23 / 13 | 22 / 14 | 17 / 2 | 13 / 7 | 18 / 12 | 10 / 2 | 12 / 6 |
| today | 2 / 2 | 7 / 4 | 16 / 12 | 16 / 8 | 20 / 12 | 20 / 14 | 16 / 0 | 7 / 2 | 12 / 12 | 10 / 10 | 14 / 6 |
| **DF3 6 dB** | 2 / 2 | 6 / 2 | 10 / 4 | 10 / 6 | 14 / 5 | 12 / 4 | 17 / 1 | 7 / 2 | 12 / 8 | 4 / 2 | 12 / 2 |
| DF3 12 dB | 2 / 2 | 6 / 2 | 12 / 5 | 12 / 6 | 12 / 4 | 10 / 4 | 16 / 1 | 6 / 2 | 12 / 8 | 4 / 0 | 10 / 2 |
| DF3 uncapped | 2 / 2 | 8 / 4 | 15 / 8 | 18 / 13 | 15 / 4 | 16 / 6 | 17 / 3 | 10 / 6 | 22 / 13 | 8 / 2 | 16 / 6 |
| GTCRN | 2 / 2 | 5 / 2 | 16 / 6 | 26 / 13 | 14 / 4 | 18 / 4 | 16 / 2 | 8 / 3 | 16 / 6 | 6 / 0 | 8 / 6 |
| VoxLock live | 2 / 2 | 8 / 4 | 17 / 12 | 7 / 4 | 10 / 9 | 10 / 9 | 18 / 1 | 7 / 2 | 4 / 9 | – | – |
| VoxLock sample | 2 / 2 | 12 / 10 | 26 / 16 | 4 / 1 | 15 / 15 | 12 / 19 | 7 / 4 | 28 / 20 | 37 / 34 | – | – |

The same pattern holds on 110M (road 0 dB: last word 22 → 19 %, first 16 → 7 % with DF3 6 dB) and
Canary (road 0 dB: 18 → 16 %, 13 → 6 %).

### Background words leaked (Parakeet Ultra)

| candidate | talker 10 | talker 5 | talker 0 | Krisp office | Krisp call centre |
|---|---|---|---|---|---|
| no gain | 0.65 | 1.41 | 2.99 | 55.1 | 28.8 |
| today | 0.94 | 1.61 | 3.02 | 87.8 | 82.9 |
| DF3 6 dB | 1.08 | 1.72 | 2.94 | 82.4 | 83.8 |
| DF3 12 dB | 1.23 | 1.62 | 3.06 | 80.9 | 74.4 |
| VoxLock live | 0.45 | 0.71 | 1.88 | 0.4 | 0.2 |
| VoxLock sample | 0.18 | 0.27 | 0.49 | – | – |
| VoxLock + DF3 6 dB | 0.54 | 0.74 | 2.02 | 1.8 | 4.5 |

Talker cells: words the second talker said that appear in the transcript, per utterance. Krisp:
words transcribed while only the background talker was speaking, per minute of that audio. DF3 is
a noise suppressor: it keeps every voice, as expected.

## Other engines

**Parakeet 110M** shows the same picture. DF3 at 6 dB is significantly better at road 5 and
0 dB (−1.0, −2.8), TV 5 and 0 dB (−1.7, −4.3), kitchen and fan at 0 dB (−6.0, −6.1), the room with
road noise (−1.7) and SVQ with TV (−5.3), and never significantly worse. DF3 at 12 dB is worse
with a second talker at 10 dB (+2.1). VoxLock live is worse with road noise at 10, 5 and 0 dB
(+1.9, +3.3, +2.3) and fan at 0 dB (+4.6), and much better with a second talker (−8.2, −18.8,
−13.5) and TV (−2.4, −6.4).

**Canary 180M Flash** (the v4 files; see Limits). DF3 at 6 dB is better at road 0 dB (−2.6), TV
0 dB (−6.7), the room with road noise (−2.5), SVQ with TV (−5.3) and German with road noise
(−23.2, nearly all of it one clip where Canary loops for 242 words without cleanup), and worse
with Spanish road noise (+1.5). DF3 at 12 dB is worse in the room (+4.4) and on Spanish road noise (+2.1).
VoxLock live is worse in every road cell (+1.7 to +2.8) and on clean French (+0.9), better with a
second talker (−6.5 to −18.1) and TV (−2.1, −4.8).

**Whisper turbo** ran on fewer cells (turbo decodes slowly on the host): today, no gain and DF3
6 dB on 17 cells; DF3 12 dB and VoxLock live on six English ones. DF3 at 6 dB is better at road
0 dB (−2.8), on FLEURS-en (−0.8) and on German with road noise (−2.8); worse on French, clean (+0.8:
six clips worse by one to four words, none better) and with road noise (+3.4: 20 clips worse, 8
better, spread across the cell rather than one runaway). VoxLock live is worse with road noise at 5
and 0 dB (+2.8, +2.6) and better with a second talker (−11.3) and a TV (−1.1). No gain is worse in
the room (+3.9) and on FLEURS (+4.3), as on the other engines. Phantoms on noise without speech
barely move with DF3 (road 4 → 8 words, kitchen 17 → 30, over 30 clips each).

## End of dictation

The gate doesn't depend on the engine: these are Silero and Smart Turn on the cleaned stream, the
same 200 base clips per condition as above with 5 s of the condition after the speech. Each cell:
early ends % / missed ends % / late ends % / median end latency in s. Early: the dictation ended
before the last stretch of speech began. Missed: it didn't end within the 5 s after the speech.
Late: it ended more than 1 s after the same clip's clean run with today's pipeline.

**Pause 1.2 s** (the app's default):

| candidate | clean | road 10 | road 0 | TV 10 | TV 5 | kitchen 0 | fan 0 | talker 5 | room+road 10 | FLEURS |
|---|---|---|---|---|---|---|---|---|---|---|
| today | 4 / 0 / 0 / 1.25 | 2 / 4 / 9 / 1.57 | 5 / 8 / 18 / 1.68 | 0 / 80 / 6 / 1.98 | 0 / 91 / 4 / 2.26 | 6 / 10 / 15 / 1.52 | 3 / 4 / 10 / 1.57 | 1 / 64 / 20 / 2.68 | 4 / 8 / 21 / 1.75 | 4 / 0 / 0 / 1.28 |
| **DF3 6 dB** | 3 / 0 / 0 / 1.23 | 3 / 3 / 4 / 1.26 | 4 / 3 / 12 / 1.44 | 2 / 54 / 7 / 1.35 | 0 / 76 / 6 / 1.52 | 4 / 4 / 10 / 1.40 | 4 / 1 / 11 / 1.47 | 0 / 54 / 28 / 2.82 | 3 / 5 / 23 / 1.84 | 19 / 18 / 0 / 1.24 |
| DF3 12 dB | 4 / 0 / 0 / 1.24 | 3 / 2 / 1 / 1.23 | 4 / 2 / 6 / 1.28 | 2 / 34 / 8 / 1.30 | 1 / 55 / 8 / 1.33 | 4 / 4 / 6 / 1.32 | 2 / 0 / 7 / 1.31 | 0 / 54 / 28 / 2.82 | 3 / 3 / 20 / 1.60 | 21 / 20 / 0 / 1.23 |
| GTCRN | 3 / 0 / 0 / 1.23 | 4 / 0 / 2 / 1.22 | 3 / 2 / 9 / 1.25 | 0 / 69 / 6 / 1.31 | 0 / 88 / 4 / 1.46 | 2 / 2 / 8 / 1.24 | 4 / 3 / 10 / 1.26 | 0 / 55 / 26 / 2.66 | 4 / 0 / 4 / 1.21 | 20 / 19 / 0 / 1.22 |
| VoxLock live | 4 / 0 / 0 / 1.24 | 3 / 0 / 3 / 1.30 | 7 / 6 / 10 / 1.50 | 0 / 0 / 22 / 1.37 | 1 / 6 / 26 / 1.51 | 6 / 3 / 7 / 1.31 | 6 / 4 / 9 / 1.55 | 2 / 10 / 10 / 1.26 | 3 / 1 / 12 / 1.52 | 11 / 10 / 0 / 1.23 |
| VoxLock sample | 3 / 0 / 0 / 1.24 | 4 / 1 / 0 / 1.24 | 8 / 8 / 2 / 1.25 | 3 / 0 / 2 / 1.25 | 2 / 2 / 4 / 1.25 | 4 / 7 / 3 / 1.29 | 6 / 6 / 1 / 1.24 | 2 / 4 / 4 / 1.25 | 15 / 16 / 10 / 1.31 | – |

- **Steady noise** (road, kitchen, fan): DF3 at 6 dB ends dictations 0.1–0.4 s sooner and cuts
  the missed ends (road 0 dB 8 → 3 %, kitchen 0 dB 10 → 4 %); 12 dB a little more.
- **A TV or a second voice** keeps Silero open, so today 80–91 % of dictations with a TV at 5–10 dB
  never end by themselves. DF3 helps with the TV, but with a near second
  talker it ends dictations later (late ends 18–24 → 28–30 %). VoxLock live removes nearly all of them, at the price of more late
  ends while it is still learning the voice.
- **FLEURS** (real quiet recordings): every denoiser shows ~20 % early and ~19 % missed ends. The
  reference here is Silero's own segmentation of the untouched recording, and FLEURS clips end
  with breaths, clicks and room sounds after the last word that Silero takes for speech. The
  denoisers remove them, so the dictation "ends early" or "never ends" against a final segment
  that isn't speech. No words are lost: last-word deletions on FLEURS stay at 1 % for every
  cleanup candidate, on all four engines. Other clean cells show no rise. FLEURS has no separate
  clean run, so its late column is always 0.
- **Smart Quick** (0.5 s pause) shows more early ends with DF3 in road noise (road 10 dB: 5 → 12 %).
  That is the clean rate (13 %) coming back: in noise today, the noise bridges short pauses. Smart
  Normal behaves like Pause 1.2 s. Both are in the full tables.

**False turns on noise without speech** (Pause 1.2 s, % of 30 clips that started a turn): road
noise today 13 %, DF3 6 dB 10 %, DF3 12 dB 17 %, uncapped DF3 37 %, GTCRN 57 %. Kitchen and fan:
7–20 % for every candidate but GTCRN (37 %). A TV starts a turn in 97–100 % of clips with every
candidate: it is speech.

**Phantom text:** with Parakeet, DF3 at 6 or 12 dB produces text on at most 3 % of road, kitchen
or fan clips without speech (at most 4 words; uncapped DF3 10 words on 110M); GTCRN does more
(road 23 %). TV audio gets transcribed by every candidate (90–100 % of clips): it is real speech, and VoxLock live doesn't stop it either, since the
TV is the only voice it hears. Canary's phantoms on kitchen noise fall from 237 words to 14 with DF3
6 dB, while road noise rises from 3 words to 34 (the same 10 % of clips).

## VoxLock in detail (#165)

VoxLock (Apache-2.0, HF revision 1df3074a, int8 ONNX) isolates one voice. **Live mode** passes audio
through until it has heard 3 s of speech, then takes that speech as the voice to keep. **Sample
mode** is given a 3 s sample of the same speaker up front (here a clean clip of the same speaker,
held in memory for the session; nothing stored).

**Locking (live mode):**

| cell | clips | never locked | median lock time | locked mostly on something else |
|---|---|---|---|---|
| clean | 199 | 28 (14 %) | 4.0 s | 0 |
| room | 199 | 50 (25 %) | 4.1 s | 0 |
| road 5 dB | 199 | 36 | 4.7 s | 0 |
| road 0 dB | 199 | 62 | 4.8 s | 62 (45 % of locks: the noise) |
| kitchen 0 dB | 68 | 14 | 4.5 s | 23 (43 %: the noise) |
| TV 0 dB | 68 | 0 | 5.0 s | 37 (54 %: the TV) |
| talker 10 / 5 dB | 199 / 200 | 0 | 3.9 / 3.8 s | 0 |
| talker 0 dB | 199 | 0 | 3.8 s | **106 (53 %): the other talker** |
| FLEURS, de/es/fr/it clean | 300 | 0 | 3.8–4.1 s | 0 |
| Krisp (all three sets) | 265 | 0 | 4.4–4.7 s | 0 |

- **Short dictations never lock**: 3 s of speech is a long time for a keyboard dictation, so for
  a quarter of the room clips and 14 % of clean ones VoxLock does nothing at all.
- **When the noise is as loud as the voice, it locks onto the noise** (road, kitchen, TV at 0 dB),
  which is why it hurts road noise. With fan noise at 0 dB it mostly never locks (35 of 68 clips).
- **With two equally loud voices it keeps the wrong one half the time.** At 10 and 5 dB it always
  picks the user.
- **Telephone-band audio loses words.** On Krisp's telephone recordings (little energy above 4 kHz)
  it locks onto the right voice but removes parts of it: deletions 2 → 16 %, last word deleted
  0 → 30 %, Ultra's WER 5.9 → 19.8 % (110M: 7.9 → 23.3 %). A phone's own mic is wideband, so this
  matters most for narrowband Bluetooth headsets. Not investigated further.
- **Sample mode** fixes the locking and is the best thing measured with a background talker
  (talker 0 dB: 73 → 15 % WER), but a clean sample doesn't match the user in a reverberant room
  (+20.6 points) or in heavy noise (road 0 dB +7.7, fan 0 dB +13.7). A sample would have to be
  taken where the user is.
- **VoxLock + DF3 at 6 dB** gives VoxLock's wins and DF3's road gains: on Ultra no cell is worse
  except Krisp's telephone recordings (+11.7). It costs VoxLock's compute.

**Phone cost: not real-time.** VoxLock's chunk model on the app's ONNX Runtime 1.28, Pixel 6a:

| setup | ms per 96 ms of audio | real-time factor |
|---|---|---|
| int8, 1 thread | 135 | 1.45 |
| int8, 1 thread, engine decoding alongside | 150 | 1.53 |
| int8, 40 ms chunks, 1 thread | 84 per 40 ms | 2.18 |
| int8, 2 threads | 103 | 1.07 |
| int8, 4 threads | 63 | 0.65 |
| int8, 1 thread pinned to the X1 cores | 95 | 1.02 |
| fp32, 1 / 2 threads | 150 / 114 | 1.56 / 1.20 |

Enrolment (taking a voice sample) costs 45–164 ms once. Keeping up needs three to four of the 6a's
cores, which the engine needs too. **Verdict: needs more.** It is worth another look if a smaller
VoxLock model appears, or as an opt-in "noisy office / other people talking" mode on fast phones,
with live locking replaced by a sample taken at the start of the session in the same place.

**Follow-up (#186):** a distilled VoxLock, voxlock-distill's x7-longcall, matches VoxLock's quality at about a
seventh of its cost on the 6a and doesn't lose words on telephone audio. Alkove Focus doesn't fit dictation. See
[2026-11-voice-isolation.md](2026-11-voice-isolation.md).

## Phone cost of DF3

Pixel 6a (Tensor G1), the app's ONNX Runtime 1.28.0, one thread, DF3's published ONNX graphs (opset
12: encoder, ERB decoder, DF decoder). "With the engine": Parakeet 110M's encoder decoding 8 s of
audio in a loop on two other threads, as during a dictation. CPU is thread CPU time over audio time.

| setup | ms per call | % of one core | engine decode |
|---|---|---|---|
| one call per 10 ms frame, alone | 0.82 per 10 ms | 8.2 % | – |
| one call per 10 ms frame, with the engine | 1.61 | 16.9 % | 231 → 297 ms (+29 %) |
| ten frames per call (one 100 ms hop), alone | 3.86 per 100 ms | 3.9 % | – |
| ten frames per call, with the engine | 6.34 | 6.5 % | 257 → 311 ms (+21 %) |
| 100 frames per call, alone | 43.6 per 1 s | 4.1 % | – |
| one call per frame, pinned to the X1 cores | 0.96 | 9.7 % | – |
| one call per frame, little cores only | 4.65 | 45 % | – |
| ten frames per call, little cores only | 21.5 | 21 % | – |
| resampling 16 → 48 → 16 kHz (per 100 ms hop) | 0.28 | 0.3 % | – |

Batching a hop's ten frames into one call halves the cost; a stateful export would allow that.
DF3 adds about 40 ms of delay (its look-ahead), small next to the 1.2 s pause. Both models load on
the app's ONNX Runtime 1.28 as they are (VoxLock: opset 17 plus Microsoft's DynamicQuantizeLSTM).

## Method

`tools/asr-bench/asrbench/cleanup.py` (corpus, prep, decode, turn, score), `run_166.sh` (the job
runner) and `tools/cleanup-phone/` (the phone cost); the asr-bench README has the commands.

- **The stream.** Each clip becomes a mic stream: 0.5 s before the speech, the clip, then 5 s for
  the gate runs or 1 s for the WER runs. Noise, a room or a second talker cover the whole stream,
  lead and tail included, so the cleanup hears the noise before the first word and the gate hears
  it after the last. SNR is the clip's RMS over the noise's. The cleaned stream goes through the
  app's own offline loop (`offline_session`: Silero, the utterance cap, partials and Finals) and its
  end-of-dictation gate (`turn_session`: Silero and Smart Turn with the app's three presets), so a
  cleanup that moves where an utterance starts or ends shows up in the WER and the turn ends.
- **Candidates**, each on the high-passed stream: no gain (a phone with neither AGC); today
  (SoftAgc, what the app does on a Pixel, which has no platform AGC); then, after SoftAgc: DF3
  through the `deep-filter` 0.5.6 binary (its streaming tract path, 40 ms delay compensated) with no
  cap, 12 dB or 6 dB; GTCRN through sherpa-onnx's OnlineSpeechDenoiser; VoxLock live and with a
  sample, through a port of voxlock 1.3.0's streaming loop on ONNX Runtime (its output is identical
  to the package's); and VoxLock followed by DF3 at 6 dB. NearSilence judges the level before any
  gain, as in the app.
- **Cells.** A base set of 200 clips (100 LibriSpeech test-clean, 60 AMI IHM test, 40 synthetic
  dictations, seed 165), clean, at −45 dBFS, with road/car, TV, kitchen and fan noise at 20, 10, 5
  and 0 dB (not every level for every noise), a second talker (LibriSpeech test-other) at 10, 5 and
  0 dB, a reverberant room and a room with road noise at 10 dB; FLEURS-en as recorded (100 clips);
  FLEURS de, es, fr and it, clean and with road noise at 5 dB (50 each); SVQ phone recordings with
  and without a podcast or TV playing (150 each); the Krisp Voice Isolation Benchmark (265 real
  recordings, 5.6 h); and noise without speech (30 clips per noise, plus the harness's noise
  clips) for phantoms and false turns.
- **Noise sources:** FSD50K eval clips (CC0 / CC-BY) labelled road traffic, car, idling and the
  like (road), dishes, cutlery, frying, tap and boiling (kitchen), mechanical fan (fan), without
  speech or music; People's Speech (CC-BY 4.0) TV-room streams (TV); BUT ReverbDB, ADREAM and OK5 room
  impulse responses (CC-BY 4.0).
- **Engines:** Parakeet Ultra (the shipped 4-bit encoder, v15), Parakeet 110M, Canary 180M Flash
  (v4 files) and Whisper turbo, through the app's pipeline in the host harness on a Ryzen AI Max+ 395,
  int8 with ONNX Runtime's x64 quantisation precision fix.
- **Scoring:** WER after the Whisper normaliser; Δ with a 95 % paired bootstrap interval (2000
  resamples); deletions split into first and last reference word; background words from the
  alignment against the second talker's transcript (talker cells) or Finals inside Krisp's
  secondary-only stretches; turn ends against Silero's segmentation of the clean clip.

## Limits

- **Synthetic mixes** for most noise cells. SVQ and Krisp are real recordings and agree with the
  mixes: DF3 helps with a TV or podcast playing, VoxLock with a background talker.
- **No real microphone.** The platform noise suppressor the app attaches on the 6a can't be tested
  with injected audio (see the recommendation).
- **Canary ran on its v4 files**, not the v13 files the catalog now points to: v13's release assets
  aren't available, so the check of the newer files is left to whoever picks this up.
- **VoxLock rows in eight cells cover 68 of 200 clips** (prep time): kitchen and fan at 10 and
  0 dB, road and TV at 20 dB, TV at 0 dB, the room with road noise.
- **Whisper turbo's coverage is partial**: DF3 12 dB and VoxLock live on six English cells only,
  and its road 10 dB cell has 79–89 of 200 clips per candidate (a LibriSpeech-only part, so its
  WER is below turbo's clean WER: don't compare it with other cells). Language cells have 50 clips each
  on every engine, so a single loop can move one (Canary's German).
- **No correction for many comparisons.** Each candidate is tested in about 85 cells at 95 %, so
  two or so ▲ or ▼ are expected by chance. The case against 12 dB and the three non-English DF3
  6 dB losses rest on one to three cells each, some of 50 clips; treat them as flags, not proof.
  Large but non-significant moves exist too (Canary, talker 0 dB, DF3 6 dB: +9.4).
- **Krisp was seen by VoxLock's authors** during development, so VoxLock's Krisp numbers may be
  optimistic. The talker and SVQ cells weren't.
- **The FLEURS gate numbers** carry the reference artefact described above.
- **Host CPU numbers** from this run aren't reliable (the first prep pass didn't count the
  `deep-filter` child process). The phone table is the cost to use; the earlier audio-prep study
  measured DF3 at 0.09× real time on the same CPU.

## Credits and licences

- DeepFilterNet3 (Schröter et al.), MIT / Apache-2.0: the `deep-filter` 0.5.6 binary and the
  published ONNX export.
- GTCRN (Rong et al.), MIT, through sherpa-onnx (Apache-2.0).
- VoxLock 1.3.0, Apache-2.0, ONNX files from Hugging Face revision 1df3074a.
- Krisp Voice Isolation Benchmark (Krisp Technologies, CC BY-NC 4.0). Used for evaluation only, kept
  local, never committed, no training or tuning on it. VoxLock saw it during development.
- LibriSpeech (CC BY 4.0), AMI (CC BY 4.0), FLEURS (CC BY 4.0), SVQ (CC BY 4.0), FSD50K (CC0 /
  CC-BY), People's Speech (CC-BY 4.0), BUT ReverbDB / ADREAM / OK5 (CC-BY 4.0).
