# Owner check for barge-in, November 2026 (#194)

A voice assistant that lets its owner talk over it ("barge in") has to decide fast whether the voice talking
over its reply is the owner's or someone else's. This bench measures how much speech the app's owner check needs
for that. The check is 3D-Speaker CAM++ (VoxCeleb, fp32), sherpa-onnx's front end and the app's 0.29 threshold.
The bench also measures what the assistant's own voice coming back through the microphone (echo) does to the
check, and whether x7 (the voice isolator) with a stored print helps. #187 measured the check only on everything
heard before x7 locks, about 5 s of audio (`docs/benchmarks/2026-11-speaker-check.md`).

**Answers:**

- **Shortest usable clip: 2 s without echo.** At 0.29, 2 s of speech meets #187's bar (under 5 % of other
  people let through, under 10 % of the owner's turns missed) in a quiet room, with another talker nearby and in
  road noise: FR 2.5–9.0 %, FA 3.4–3.7 %. 1.5 s meets it pooled (FR 8.6 %, FA 3.0 %) and in a quiet room, but
  misses about 1 owner turn in 9 with a talker or road noise. 1 s works only in a quiet room (FR 7.2 %). 0.5 s
  isn't usable: EER 18 %.
- **With an echo canceller's residual, the same 2 s, or 3 s for the worst case.** A residual 30 dB under the
  owner's voice changes nothing. One 14 dB under it (a 25 dB canceller on the loudest raw echo) still passes
  pooled at 2 s (FR 7.5 %, FA 3.4 %), but with a talker nearby it needs 3 s.
- **Raw loudspeaker echo is a different story.** At the level where the voice lab's echo meter reads r 0.6 in
  road noise (the echo 5 dB under the owner), the check needs 3 s (FR 7.3 %, FA 3.9 %). At r 0.88 in road noise
  (the echo 11 dB over the owner) it isn't usable within 3 s: EER 24 %, and 44 % of the owner's turns missed at
  0.29.
- **The errors are missed owners, not let-through strangers.** At 0.29, false accepts against the full impostor
  set stay at 0.5–4.4 % at every length and echo level. Shorter clips push the owner's own scores down, so FR climbs. A different threshold per
  length can be read off the EER thresholds: 0.14 at 0.5 s, 0.21 at 1 s, 0.25 at 1.5 s, 0.27 at 2 s and 0.30 at
  3 s. At each of those, FA equals FR, so it is higher than the 3 % the shipped threshold aims for.
- **The assistant's voice alone doesn't pass as the owner.** With nobody talking over it, 0.2–2.0 % of
  assistant-only windows scored 0.29 or more against the owner's print.
- **x7 with the owner's print removes the assistant**: 23–27 dB while the assistant talks alone in a quiet room
  (8–20 dB with another talker or road noise, since those count too). It improves the owner's speech in the window (SI-SDR
  +6.9 → +13.7 dB without echo, −10.8 → +2.0 dB at r 0.88).
- **Running the check on x7's output helps only with loud echo, and it lets more strangers through.** Without
  echo or with a canceller's residual, EER is the same on raw and isolated audio. With raw echo, the isolated
  audio misses far fewer owner turns (at r 0.88, 3 s: FR 44 → 16 %, EER 24 → 11.5 %). But the false accepts rise
  above 5 % (3.2 → 5.8 %): locked to the owner's print, x7 makes a stranger's voice score more like the owner.
  The rise is clear from the −14 dB residual up (paired over the same trials at 3 s: 12 strangers accepted only
  on the raw audio against 28 only on x7's). At r 0.88 even x7's 3 s doesn't meet the bar.

What this suggests for barge-in (the voice lab's call): run the check on the raw (echo-cancelled) audio. Decide
after 2 s, or after 1.5 s with a lower threshold if letting more strangers through is acceptable (at 1.5 s the
EER threshold, 0.25, lets 6 % through). Keep listening rather than deciding once. Raw speaker echo needs cancelling first. Cleaning the echo with x7 and the owner's print
doesn't make the check trustworthy, because x7 pulls strangers towards the owner.

## Results

442 barge-in trials from 56 speakers (320 from 40 LibriSpeech readers, 122 from 16 AMI meeting speakers), each in
three conditions and five echo levels. A trial's window is the first L s after the speaker starts talking over the
assistant. Impostor scores compare that window with every other speaker's stored voice from the same corpus: about
14,000 per condition, so FA is "someone else talking on the owner's phone". EER has a 95 % interval from
resampling speakers. Every table, per condition and echo level: `2026-11-bargein-tables.md`.

### 1. CAM++ by clip length, no echo

EER % [95 %] · FR / FA % at 0.29. ✓ = #187's bar (FA < 5 %, FR < 10 %).

| length | quiet room | talker nearby (6 dB under) | road noise (5 dB under) | all |
|---|---|---|---|---|
| 0.5 s | 13.8 · 36.7 / 0.9 | 21.0 · 58.6 / 0.8 | 18.8 · 55.4 / 0.7 | 18.4 [15.6–20.5] · 50.2 / 0.8 |
| 1 s | 5.2 · 7.2 / 2.4 ✓ | 12.2 · 24.4 / 1.9 | 8.6 · 18.3 / 2.1 | 8.8 [6.8–10.5] · 16.7 / 2.1 |
| 1.5 s | 4.3 · 4.3 / 3.2 ✓ | 7.9 · 11.1 / 3.0 | 6.3 · 10.4 / 2.7 | 6.0 [4.2–7.5] · 8.6 / 3.0 ✓ |
| 2 s | 2.7 · 2.5 / 3.7 ✓ | 7.0 · 9.0 / 3.5 ✓ | 5.6 · 6.8 / 3.4 ✓ | 5.2 [3.7–6.7] · 6.1 / 3.5 ✓ |
| 3 s | 2.5 · 1.8 / 4.2 ✓ | 4.3 · 4.3 / 4.2 ✓ | 3.8 · 3.2 / 4.1 ✓ | 3.5 [2.1–5.0] · 3.1 / 4.2 ✓ |

At 3 s the check is about as good as on #187's ~5 s trials, cell by cell (EER quiet room 2.5 % against 2.6 %,
road noise 3.8 against 3.6, talker nearby 4.3 against 4.3). LibriSpeech readers do better than AMI meeting
speakers (2 s: EER 2.9 % against 9.5 %): the AMI headset segments are quieter and more broken up.

### 2. With the assistant's echo

All conditions pooled, EER % · FR / FA % at 0.29. The echo-to-speech ratio (ESR) is the echo's level against the
owner's voice.

| length | no echo | canceller residual, ESR −30 dB | residual, −14 dB | raw, r 0.6 (−5 dB) | raw, r 0.88 (+11 dB) |
|---|---|---|---|---|---|
| 0.5 s | 18.4 · 50.2 / 0.8 | 18.7 · 50.2 / 0.8 | 19.7 · 54.0 / 0.8 | 22.6 · 61.3 / 0.8 | 35.2 · 82.1 / 0.5 |
| 1 s | 8.8 · 16.7 / 2.1 | 8.7 · 16.8 / 2.1 | 10.0 · 21.0 / 2.0 | 12.9 · 29.1 / 1.9 | 32.0 · 68.3 / 1.3 |
| 1.5 s | 6.0 · 8.6 / 3.0 ✓ | 6.2 · 9.2 / 2.9 ✓ | 6.8 · 10.8 / 2.9 | 9.6 · 16.6 / 2.7 | 29.9 · 61.2 / 1.8 |
| 2 s | 5.2 · 6.1 / 3.5 ✓ | 5.4 · 6.2 / 3.5 ✓ | 6.2 · 7.5 / 3.4 ✓ | 7.8 · 12.1 / 3.2 | 29.1 · 54.5 / 2.0 |
| 3 s | 3.5 · 3.1 / 4.2 ✓ | 3.5 · 3.1 / 4.1 ✓ | 4.1 · 4.1 / 4.1 ✓ | 5.9 · 7.3 / 3.9 ✓ | 23.5 · 44.2 / 2.5 |
| assistant alone accepted (1 / 2 / 3 s) | – | 0.5 / 0.5 / 1.0 | 0.2 / 0.9 / 1.4 | 0.3 / 0.9 / 2.0 | 0.5 / 0.7 / 1.4 |

Per condition: at −14 dB a nearby talker needs 3 s (2 s: FR 10.2 %); at the r 0.6 level a quiet room passes at
2 s and the other two need 3 s. The r labels hold for road noise, where the levels were set. In a quiet room the
same echo stands out more: the meter reads r 0.95 at −5 dB there, and 0.67 with a talker nearby.

### 3. x7 with a stored print

x7 locked from the start to a stored print: the owner's own print for the owner's turns, and for a stranger's turn
the owner's print of a seeded other speaker (a stranger talking on that owner's phone). Suppression: x7's output
level against its input while the assistant talks alone (with the condition's noise), median dB. SI-SDR: the
owner's speech in the 3 s window, median dB. EER and FR / FA % at 0.29 use one seeded stranger per trial (1,326 per
echo level), raw → x7, so the raw numbers differ a little from tables 1 and 2. All conditions pooled.

| echo | suppression | SI-SDR raw → x7 | EER 1 s | EER 2 s | EER 3 s | FR / FA at 3 s |
|---|---|---|---|---|---|---|
| none | −22.1 dB | +6.9 → +13.7 | 8.7 → 8.0 | 5.3 → 4.8 | 3.7 → 3.7 | 3.1 / 4.5 → 2.8 / 4.8 |
| residual −30 dB | −19.5 dB | +6.9 → +13.6 | 8.4 → 8.3 | 5.2 → 4.9 | 3.5 → 3.7 | 3.1 / 4.3 → 3.0 / 4.8 |
| residual −14 dB | −16.4 dB | +6.2 → +12.5 | 9.2 → 9.0 | 6.2 → 6.0 | 4.2 → 4.1 | 4.1 / 4.4 → 3.7 / 5.7 |
| raw, r 0.6 | −14.5 dB | +3.1 → +10.2 | 12.8 → 11.5 | 7.7 → 7.4 | 6.2 → 5.4 | 7.3 / 3.8 → 5.2 / 5.4 |
| raw, r 0.88 | −20.3 dB | −10.8 → +2.0 | 32.6 → 22.6 | 29.2 → 16.2 | 24.2 → 11.5 | 44.2 / 3.2 → 16.2 / 5.8 |

Strangers accepted only on the raw audio against only on x7's, at 3 s (paired over the same 1,326 stranger
trials): no echo 8 vs 11, −30 dB 7 vs 14, −14 dB 12 vs 28, r 0.6 12 vs 33, r 0.88 13 vs 47. Owner turns rescued by
x7 against lost: 12 vs 8, 10 vs 9, 16 vs 11, 37 vs 9, 379 vs 8. Without echo or at −30 dB neither shift is beyond
chance. From the −14 dB residual up, the extra false accepts are (McNemar p 0.017, 0.002, < 0.001; trials from one
speaker aren't independent, so these p values are optimistic). In the quiet-room cell suppression is 23–27 dB at
every echo level. With another talker or road noise it is lower, because the measure includes them, and x7 removes
noise less than a voice. In the no-echo row it is the floor and the noise or talker alone, not the assistant.

## Method

- **Speakers and stored voices.** Every LibriSpeech test-clean reader, and every speaker with at least 2
  segments of 3.5 s of speech after their onset among the AMI IHM test segments the harness has prepared (385
  segments, a sample of the test meetings). Per speaker, seeded: one utterance of at least 4 s is the
  setup recording. Its loudest 3 s, after the app's high-pass and SoftAgc, is the stored voice: CAM++'s embedding
  and x7's print, both from the same 3 s as the app's enrolment. Up to 8 other utterances are trials.
- **A trial** is 5 s of microphone. The assistant talks from the start; the speaker starts at 1.5 s and talks
  for 3.5 s from their clip's onset (the first 10 ms frame within 30 dB of its loudest). Conditions as #187's
  cells: quiet room (the speaker and a −70 dBFS floor); talker nearby (LibriSpeech test-other readers back to back
  from the start, through a test room, 6 dB under the speaker); road noise (FSD50K road and traffic clips, 5 dB
  under). Levels are relative to the speaker's RMS over their 3.5 s. Then the app's 100 Hz high-pass and SoftAgc.
  The check's window is the first L s from the speaker's onset, whatever is in it: L is audio time, not speech
  time.
- **The assistant** is one 179 s track: 40 sentences of assistant-style replies, written for this bench, read by
  Kokoro-82M's `ff_siwis` voice in English. That voice is the only Kokoro voice the TTS app's voice-consent audit
  found consented: a professional speaker recorded the SIWIS French database for speech synthesis (tier B
  consent). It reads English with a French accent. Synthesised through misaki's English G2P without espeak-ng,
  so nothing GPL ran. Each trial takes a seeded stretch and plays it through a seeded test room (the loudspeaker
  across the room).
- **Echo levels.** The raw levels come from the voice lab's own echo meter: it correlates 20 ms loudness tracks
  of the mic and the reply, at the best lag up to 2.5 s, over 5 s. 0.6 is its threshold for "the reply is in the
  mic", and its phone sessions logged r up to about 0.88.
  On 60 road-noise streams with only the assistant playing, the meter's median r reached 0.6 at ESR −5 dB and
  0.88 at +11 dB (r sits near 0.43 with no audible echo: the best of 126 lags by chance). Those levels are used in
  every condition. The canceller
  residuals are each raw level minus 25 dB, the middle of a decent canceller's 20–30 dB of echo return loss
  enhancement: −30 dB and −14 dB.
- **x7**: x7-longcall int8 (`voxlock.Stream`, the harness's port), locked to the stored print from the first
  hop, as a stored print would run during a reply.
- **CAM++**: `3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx` (SHA-256 `98daf9bc…`, the app's file) through
  sherpa-onnx 1.13.8's `SpeakerEmbeddingExtractor`, one thread; cosine similarity; threshold 0.29
  (`SpeakerCheck.THRESHOLD`).
- **Code**: `tools/asr-bench/asrbench/bargein.py` (`trials`, `calibrate`, `score`, `report`) and
  `tools/asr-bench/bargein/synth.py`. Runs on an AMD Ryzen AI Max+ 395. No phone was used. CAM++ costs 81 ms per
  4 s check on a Pixel 6a with two threads (#187), less on shorter windows.

## Caveats

- Computer mixes, not a phone in a car: the echo is a clean recording through a room, with no loudspeaker
  distortion, Bluetooth codec or real canceller. A real canceller's residual is distorted and changes over time,
  not a quieter copy of the echo.
- One assistant voice. A voice closer to the owner's (same sex and accent) could pass as them more often than
  `ff_siwis` did.
- English read and meeting speech; 56 speakers. Close relatives, children and other languages weren't tested.
- The owner's stored voice is a clean 3 s; a setup recording made in noise wasn't scored.
- The window starts exactly at the speaker's onset, which the bench knows. A real barge-in detector starts late or
  early by its own delay.

## Credits and licences

3D-Speaker CAM++ (Apache-2.0, Alibaba's 3D-Speaker team; sherpa-onnx's export). sherpa-onnx (Apache-2.0, k2-fsa).
x7-longcall (Apache-2.0, voxlock-distill; VoxLock, Apache-2.0). Kokoro-82M (Apache-2.0, hexgrad) with the
`ff_siwis` voice (SIWIS French Speech Synthesis Database, CC BY 4.0, Idiap). misaki (Apache-2.0). LibriSpeech (CC BY 4.0).
AMI Meeting Corpus (CC BY 4.0). FSD50K clips (CC0 / CC BY). BUT ReverbDB, ADREAM and OK5 room responses (CC BY
4.0).
