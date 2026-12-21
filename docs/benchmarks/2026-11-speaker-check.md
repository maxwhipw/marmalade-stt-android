# Owner check for a stored voice print, November 2026 (#187)

With voice enrolment, the app keeps the owner's voice print and the voice isolator (x7-longcall, #186) can lock
to it. If someone else dictates on the owner's phone, locking to the owner's print removes most of what they
say. The safer design (#187 round 2) passes the sound through until the isolator would lock on (about 3 s of
speech), then checks whether that voice is the owner's. A match locks to the print; no match locks to the voice
it just heard, as without a print. The isolator's own layers gave only about 25 % equal error rate (EER) as a
voice check. This bench tries small dedicated speaker-verification models, the shortlist from data-curator #113.

**Answers:**

- **Every working candidate reaches about 4 % EER on noisy 3 s phone-like samples**, against 25 % for the
  isolator's own layers. The pooled EERs (3.6–4.4 %) are within each other's 95 % intervals (about ±1.5
  points; 616 trials from 43 speakers), so accuracy alone doesn't separate them.
- **At a threshold set on held-out speakers for 3 % false accepts, every model meets the target pooled:**
  under 5 % of other people let through and under 10 % of owner dictations missed. With CAM++, 3.2 % and
  3.7 %.
- **With that check the owner check costs nothing measurable.** The owner's WER with CAM++ is within 0.3
  points of a perfect check in every cell, on both engines. Someone else's WER equals what they'd get without
  a print: Ultra 3.16 in a quiet room and 8.69 in road noise, with 2.6 % and 3.6 % of their dictations let
  through to the owner's print. With the owner's print used for them, it would be 24.6 and 20.1.
- **Recommendation: 3D-Speaker CAM++ (VoxCeleb), fp32.** Lowest pooled EER (3.6 %) and the joint best where
  it matters most, with someone else talking nearby (4.3 %, against 8.0 % for ReDimNet2-B1). It has a ready
  sherpa-onnx front end (the app already builds sherpa-onnx), an Apache-2.0 licence, and 81 ms per check on a
  Pixel 6a with two threads (122 ms on one). It is 29.6 MB.
- **Runner-up: ReDimNet2-B1 (`vox2-lm`), fp32.** Almost as accurate overall (3.9 %) and the smallest file
  (9.9 MB), with the waveform going straight in (no feature code on the phone). MIT. 84 ms on the 6a. It is
  weaker with a nearby talker (8.0 % EER, 10 % of owner dictations missed at the 3 % threshold). The community
  ONNX matched the official v1.0.0 weights to within 2e-6 here.
- **int8 doesn't pay on the phone.** Dynamic int8 shrinks CAM++ to 8.9 MB (EER 4.4 %) and ReDimNet2-B1 to
  7.6 MB (4.1 %), but both run 4–5× slower on the 6a (330–600 ms), since their convolutions fall back to slow
  integer kernels. Quantising ReDimNet2's built-in mel front end broke it (36 % EER); it has to stay in float.
- **sherpa-onnx's WeSpeaker front end is incomplete.** sherpa-onnx 1.13.8 doesn't subtract the per-utterance
  feature mean that WeSpeaker models are trained with. Through sherpa, WeSpeaker ResNet34 scored about 30 % EER
  on this bench; with the mean subtracted, 3.7 %. That matters if a WeSpeaker file is ever used through
  sherpa-onnx on the phone.

## Results

The trial is everything the app heard up to the lock point, after its high-pass and level control; the
enrolment is a clean 3 s setup sample of the same speaker from another utterance. Impostors are other speakers'
setup samples from the same corpus. EER from all trials, with a 95 % interval from resampling speakers. FA and
FR at one threshold per model, chosen on the other half of the speakers for at most 3 % false accepts (two folds,
so every number is on speakers the threshold didn't see). "Talker near" is the user with another talker
across the room, 6 dB under.

| model | file | pooled EER | talker near EER | held-out FA | held-out FR | Pixel 6a, 1 / 2 threads |
|---|---|---|---|---|---|---|
| **3D-Speaker CAM++ VoxCeleb** | 29.6 MB | **3.6 %** [2.1–5.4] | **4.3 %** | 3.2 % | 3.7 % | 122 / 81 ms |
| ReDimNet2-B1 `vox2-lm` | 9.9 MB | 3.9 % [2.3–5.6] | 8.0 % | 3.1 % | 4.1 % | 133 / 84 ms |
| WeSpeaker ResNet34 (+ mean subtraction) | 26.5 MB | 3.7 % [2.2–6.1] | 4.3 % | 3.1 % | 4.1 % | – |
| NeMo TitaNet-S | 40.3 MB | 4.1 % [2.2–5.7] | 5.8 % | 3.4 % | 4.4 % | – |
| ReDimNet2-B2 `vox2-lm` | 16.0 MB | 4.2 % [2.6–6.1] | 8.7 % | 2.8 % | 5.2 % | – |
| WeSpeaker ResNet34-LM (+ mean subtraction) | 26.5 MB | 4.4 % [2.6–6.3] | 5.8 % | 2.8 % | 6.0 % | – |
| CAM++ int8 (dynamic) | 8.9 MB | 4.4 % [2.5–6.0] | 4.3 % | 3.1 % | 5.8 % | 594 / 329 ms |
| ReDimNet2-B1 int8 (front end in float) | 7.6 MB | 4.1 % [2.2–6.1] | 8.7 % | 3.6 % | 4.5 % | 555 / 381 ms |
| x7's own enrol layers (#187 round 2) | – | 25 % | – | – | – | – |

CAM++ per cell (EER; FA / FR at the 3 % threshold): clean 2.6 % (3.5 / 1.7), road 5 dB 3.6 % (3.6 / 2.7), road
0 dB 5.2 % (2.1 / 7.2), echoey room 3.7 % (2.8 / 4.7), talker near 4.3 % (3.6 / 4.3), fan 0 dB 2.0 % (4.1 / 0.0;
only 49 trials, since most fan clips never lock). Dictations that never lock (212 of 828, mostly short or in loud
steady noise) need no check: they pass through unchanged.

As a 5 % target the thresholds land slightly loose on held-out speakers (CAM++ 6.7 % FA, 3.2 % FR), so the
shipped threshold should aim for about 3 %. On this bench that's a cosine of about 0.29 for CAM++.

### What the check does to the text (CAM++, 3 % threshold)

WER %, 138 dictations per cell (LibriSpeech readers and AMI meeting speakers). "Live" is the isolator learning
the voice as today, "perfect" a check that is never wrong, "guarded" the CAM++ check. For someone else, a
perfect check gives exactly live.

| engine, cell | owner: live | perfect | guarded | someone else: their print used | guarded | let through |
|---|---|---|---|---|---|---|
| Ultra, clean | 3.17 | 3.27 | 3.27 | 24.62 | **3.16** | 2.6 % |
| Ultra, road 5 dB | 10.04 | 8.17 | 8.49 | 20.05 | **8.69** | 3.6 % |
| Ultra, road 0 dB | 15.98 | 15.55 | 15.58 | | | |
| Ultra, talker near | 10.08 | 9.86 | 10.26 | | | |
| Ultra, echoey room | 5.90 | 8.92 | 8.53 | | | |
| Ultra, fan 0 dB | 17.24 | 17.27 | 17.27 | | | |
| 110M, clean | 4.79 | 4.86 | 4.86 | 26.94 | **4.62** | 2.6 % |
| 110M, road 5 dB | 13.53 | 11.55 | 11.91 | 24.49 | **11.99** | 3.6 % |
| 110M, talker near | 11.91 | 12.34 | 12.63 | | | |
| 110M, echoey room | 9.86 | 13.21 | 12.99 | | | |

The guarded owner numbers follow the perfect check; what the print itself does (better in road noise, worse in an
echoey room, a big gain with an equally loud talker) is #187 round 2's finding, not the check's. The other cells
on 110M follow the same pattern.

## Method

- Cells and pipeline as #186/#187: LibriSpeech test-clean and AMI IHM test speech, mixed with road noise at
  5 and 0 dB, a fan at 0 dB, a BUT ReverbDB room, or another LibriSpeech reader through a room 6 dB under, then
  the app's high-pass and SoftAgc. The synthetic dictation set is left out (no speaker labels).
- Lock point: `voxlock.lock_point`, the moment x7's live mode locks (3 s of speech frames), found without
  running the isolator; the trial is all the audio up to it.
- Front ends: sherpa-onnx's `SpeakerEmbeddingExtractor` (the harness build, 1.13.8) for CAM++ and TitaNet-S;
  kaldi-native-fbank with per-utterance mean subtraction for WeSpeaker; the waveform for ReDimNet2.
  Cosine similarity.
- Guarded WER: the decoded outputs of `x7-lsample` (the owner's print at the lock), `x7-lsother` (someone else's
  print at the lock, clean and road 5 only) and `x7-live`, picked per dictation by the check, Parakeet Ultra
  (4-bit) and Parakeet TDT 110M.
- int8: ONNX Runtime 1.28 `quantize_dynamic`, weights int8, ReDimNet2's four front-end nodes kept in float.
- Phone: `tools/cleanup-phone/ort_hop_bench embed` on a Pixel 6a (Tensor G1), ONNX Runtime 1.28 (the app's),
  4 s of input, screen on, on USB power; fbank not timed (a few ms).
- The host runs were on an AMD Ryzen AI Max+ 395.
- Code: `tools/asr-bench/asrbench/speaker_check.py` (`fetch`, `score`, `report`, `quantize`).

## Caveats

- Bench mixes on a computer, not a phone microphone; 43 speakers (36 LibriSpeech readers, 7 AMI speakers). Small differences between models are noise.
- Read and meeting speech in English. Accents, children's voices and other languages weren't tested.
- The owner's setup sample is clean. A setup recording in noise wasn't scored for the check (round 2 found it
  made no difference to the isolator).
- Voice changes over time (a cold, years) weren't tested; re-recording in Settings covers it.
- Someone who sounds like the owner (a close relative) is the check's weak spot; LibriSpeech has no such pairs.

## Credits and licences

3D-Speaker CAM++ (Apache-2.0, Alibaba's 3D-Speaker team; sherpa-onnx's export). WeSpeaker ResNet34 and ResNet34-LM
(CC BY 4.0, WeSpeaker). NeMo TitaNet-S (Apache-2.0, NVIDIA). ReDimNet2 (MIT, Copyright (c) 2026 Palabra.ai; a
community ONNX export). sherpa-onnx (Apache-2.0, k2-fsa). All the models were trained on VoxCeleb, which was
collected from YouTube without the speakers' consent; TitaNet-S also on telephone corpora. The vetting records are
data-curator #113's; a shipped model needs its own licence entry and an ethics review.
