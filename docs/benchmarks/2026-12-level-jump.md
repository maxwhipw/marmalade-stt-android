# Level jumps: quieter speech straight after louder speech (#239, 2026-12-19)

**Question.** A 28 s clip of three FLEURS-en sentences joined with no pause
came back, on the emulator with Parakeet Ultra, as one Final holding only its
first sentence, both as a file run and in dictation. Is long unpaused speech
losing text?

**Answer.** No: the length and the missing pause don't matter. The lost
sentences were recorded 20–35 dB quieter than the one before them (FLEURS
clips range from −21 to −65 dBFS). Silero VAD (v4, the bundled model) carried
its recurrent state (`h`, `c`) from one segment to the next, and right after
loud speech it held the probability of the quieter speech at 0.1–0.5, below
the 0.5 threshold. The segment closed about a second into the quieter
speech, and no onset ever came for the rest, so it was never decoded. On
their own, the same quiet sentences, with no gain at all at −45 to −60 dBFS,
were detected and transcribed in full. Nothing in the decode was involved:
not the 28 s cap, Ultra's input length, the loop and hallucination guards,
x86 int8 saturation or the 30 s backlog cap. Silero runs in fp32 before any
engine, so every engine and CPU is affected alike.

The app now resets the VAD model whenever the main VAD closes a segment
(`SpeechVad.feed`, with the `ResetModel()` that sherpa-onnx patch 0014
adds), so the next segment is detected as at the stream's start. The
speculative Final's early VAD is reset in that same window, never at its
own earlier close, so the two VADs keep the same state (see "Speculative
Final"). Mean end-of-speech latency moved by 0.03 s or less per mode, and
fewer clips were cut off (Pause 12.3 → 11.5 %).

## Setup

Host harness (`tools/asr-bench`) on an AMD Ryzen AI Max+ 395 (AVX-512 VNNI,
so ONNX Runtime's int8 is exact), Parakeet Ultra with the app's 4-bit
encoder, the app's offline session (0.6 s pre-roll, Silero 1.2 s minimum
silence, 28 s cap), 0.5 s lead and 1 s tail of −70 dBFS mic floor. Two
conditions: the harness's AGC stand-in (one gain per clip), and
`--no-agc --soft-agc` (a mic without a platform AGC, the app's SoftAgc: what
ClipMic and file runs get on such a phone). "Before" is sherpa v1.13.8 with
patches 0001–0013 (the shared venv, `ASRBENCH_VAD_WITHOUT_RESET=1`); "after"
adds 0014 (a side venv built by `setup.sh`). The first version of 0014 reset
the model inside the detector at each segment end; for the main VAD that is
the same window as the app's reset, and re-running the checks with the final
version gave the same segments: the same level-jump cover, the same Ultra
text on all 480 ami-long, ami-multi and level-jump clips, and the same
end-of-speech rates.

## Reproduction

Clips of 2, 3 and 5 FLEURS-en sentences, 12–58 s, joined with no pause:
`raw` (whole clips, FLEURS' own edge silences kept), `trim` (each cut to its
speech, about 0.1 s apart) and `level` (trimmed, each sentence at −25 dBFS).

| set (12 clips each) | clips that lost text, before | WER before | WER after |
|---|---|---|---|
| raw | 3 | 17.8 | 7.5 |
| trim | 2 | 10.6 | 9.1 |
| level | 0 | 7.0 | 7.0 |

Every loss was a sentence much quieter than the one before it: trim-2s-2,
−26 then −63 dBFS, kept only sentence 1; trim-3s-3 lost its −55 dBFS middle
sentence between two at −21 and −26. The levelled clips lost nothing at any
length up to 58 s, before or after. Through SoftAgc the result was the same:
its slow release (0.3 dB/s, #176) doesn't lift a 30 dB drop in time.

**The VAD's view.** raw-3s-1 (29.5 s): one segment, 1.5–18.0 s, then the VAD
stays off through 12 s of speech. Silero's probability per 0.5 s over the
third sentence: 0.13–0.77, mostly below 0.5. With the model state zeroed at
that segment's end, the same windows read 0.56–0.97, mostly above 0.9, and a
second segment covers them.

**A sweep of drops** (6 pairs: a sentence at −25 dBFS, then another D dB
quieter): the share of the second sentence's words in the transcript, before
the fix.

| drop | 10 dB | 15 dB | 20 dB | 25 dB | 30 dB | 35 dB |
|---|---|---|---|---|---|---|
| pairs that lost most of it (< 0.5) | 0 | 0 | 1 | 2–3 | 3 | 3–4 |

The same second sentences alone at −25 − D dBFS with no gain: 0.94–1.00
(one at 0.70 at −60 dBFS).

## The regression set

`python -m asrbench.level_jump` (`tools/asr-bench/README.md`): 20 FLEURS-en
pairs, the second sentence 0, 10, 20 or 30 dB quieter, no pause. `check` runs
the VAD alone and measures how much of the quieter sentence its segments
cover (mean over the 20 pairs):

| drop | 0 dB | 10 dB | 20 dB | 30 dB |
|---|---|---|---|---|
| before, AGC stand-in / SoftAgc | 0.87 / 0.87 | 0.85 / 0.86 | 0.57 / 0.55 | 0.22 / 0.26 |
| after | 0.87 / 0.87 | 0.87 / 0.88 | 0.86 / 0.85 | 0.81 / 0.80 |
| budget (`check` fails below) | 0.82 | 0.82 | 0.80 | 0.75 |

The cover isn't 1 even at 0 dB: Silero's segments start about 0.3 s after
the onset (the pre-roll covers that) and end at the last speech, inside the
clips' 50 ms margins. What stays lost after the fix is the first ~1.2 s of
the quieter sentence, which Silero hears as the minimum silence that ends the
louder segment; the fresh state starts only at that segment's end.

Decoded with Ultra (`run.py … level-jump`, `level_jump score`): the share of
the quieter sentence's words in the transcript, mean over the 20 pairs, and
the pairs that kept less than half of it.

| drop | 0 dB | 10 dB | 20 dB | 30 dB |
|---|---|---|---|---|
| AGC stand-in, before → after | 0.95 → 0.94 | 0.95 → 0.95 | 0.67 → 0.93 (7 → 0) | 0.32 → 0.89 (15 → 0) |
| SoftAgc, before → after | 0.95 → 0.94 | 0.95 → 0.95 | 0.62 → 0.89 (9 → 1) | 0.38 → 0.89 (12 → 0) |

Other engines, AGC stand-in, before → after: Nemotron 3.5 streaming 560 ms
(`OnlineSession`, its own VAD loop) and Canary 1B v2.

| drop | 0 dB | 10 dB | 20 dB | 30 dB |
|---|---|---|---|---|
| Nemotron 3.5 560 ms | 0.92 → 0.92 | 0.91 → 0.92 | 0.69 → 0.92 (6 → 0) | 0.38 → 0.90 (14 → 0) |
| Canary 1B v2 | 0.95 → 0.95 | 0.94 → 0.94 | 0.69 → 0.94 (6 → 0) | 0.33 → 0.90 (15 → 0) |

**On a Pixel 6a** (Arm, the debug APKs of `main` and of the branch side by
side, Ultra with the app's 4-bit encoder, the level-jump pair jump30-09: a
6 s sentence, then a 28-word sentence 30 dB quieter, 17.7 s in all):

| | `main` | with patch 0014 |
|---|---|---|
| Dictate with ClipMic (the clip as the mic), 3 trials | first sentence only, 3 of 3 | both sentences, 3 of 3 |
| Transcribe an audio file (the picker), 2 runs | first sentence only, 2 of 2 | both sentences, 2 of 2 |

With the patch, every run lost only the quieter sentence's first word ("His
work is…" came out as "Work is…"), inside the minimum-silence span above.

## Did anything else move?

**End of speech** (`asrbench.turn_defaults`, #64's harness: ami-long,
ami-multi, ami-ihm, fleurs-en, fleurs-ja and vox-it, four silence models
each, the four shipped modes; pooled over 4,116 clip runs per mode):

| mode | cut off, before → after | mid-sentence pauses cut | mean latency s |
|---|---|---|---|
| Pause 1.2 s | 12.3 → 11.5 % | 5.2 → 5.1 % | 1.266 → 1.244 |
| Smart Turn Quick | 32.2 → 31.6 % | 19.4 → 19.3 % | 0.849 → 0.841 |
| Smart Turn Normal | 7.6 → 7.0 % | 2.8 → 2.7 % | 1.650 → 1.625 |
| Smart Turn Relaxed | 4.1 → 3.9 % | 1.2 → 1.4 % | 1.952 → 1.935 |

Smart Turn's latency includes the model's own run time, which varies with the
host's load by about 0.01 s between runs of the same segments. No set,
silence or mode moved its mean latency by more than 0.06 s. Medians
jump in a few cells (Smart Turn's ends are bimodal, #64), so read the means.
Fewer clips end early because the speech after a quiet stretch now reopens a
segment. FLEURS and VoxPopuli are scored against Silero's own segments,
which the patch changes as well (7,142 → 6,968 reference pauses), so those
rates compare reference sets that differ slightly.

**Phantoms** (Ultra; Whisper turbo with the en hint), the `noise` and
`noise-short` sets through the app's VAD session, with the AGC stand-in and
with SoftAgc: 0 Finals before and after for Ultra in all four runs; turbo
wrote 1 on noise-short with the AGC stand-in before and after, the same one,
and none otherwise. These clips hold no speech before the noise, so they
check the fresh state at mic open; speech followed by quieter sound is what
AMI below covers.

**Decodes** (Ultra, before → after):

| set | WER | Finals | same text |
|---|---|---|---|
| ami-long | 10.17 → 10.23 | 223 → 223 | 197 of 200 |
| ami-long, SoftAgc | 9.74 → 9.78 | 224 → 224 | 198 of 200 |
| ami-multi | 10.75 → 10.70 | 263 → 267 | 184 of 200 |
| ami-multi, SoftAgc | 10.53 → 10.64 | 268 → 271 | 188 of 200 |
| fleurs-en | 5.90 → 5.90 | 202 → 202 | 200 of 200 |

These are single runs, and the WER changes are within noise.

The new AMI Finals are mostly quieter speech the old VAD dropped after a
louder stretch: "Yep, that's fine then." (reference "yeah that's fine"), "Oh
god.", "Yeah, I didn't expect…"; a few are short fragments ("I", "Ooh",
"So"). The other changed texts are re-cut segments, better and worse alike.

**Long clips past the 28 s cap** (the reproduction's 36 clips, Ultra,
before → after, word counts). The levelled clips of 43–58 s kept their words:
level-5s-0 94 → 94, level-5s-1 94 → 94, level-5s-3 116 → 115, where "after"
dropped a doubled "to" at the cut ("is going to to drive" → "is going to
drive"). Every other levelled clip had the same word count. Of the raw and
trim clips, five gained 6–54 words (raw-5s-2 53 → 107 of 112), and two lost
some. raw-5s-0 (48.7 s) lost its last 5 words: after the loud first sentence,
the four sentences at −63 dBFS now ran into one 28.7 s segment instead of
three, and the rest after the cap decoded as nothing. trim-5s-1 lost its
first 3 words of a sentence at −65 dBFS: the fresh state opened the segment
2.2 s into it, where the old state had opened it early. Both of these are
sentences near the −70 dBFS mic floor.

**Speculative Final** (#91, `tools/speed-audit/early_vad_sim.py`, early VAD
0.624 s): hits are main-VAD segments whose early VAD ended at the same
sample, so the Final could take the speculative text; misses are early
closes the main VAD didn't confirm (a decode wasted).

| set (main segments) | before: hits / misses | reset in each detector | reset in lockstep (shipped) |
|---|---|---|---|
| ls-clean (202) | 201 / 39 | 193 / 47 | 201 / 39 |
| ami-long (225) | 218 / 170 | 177 / 205 | 217 / 171 |
| dictation (40) | 40 / 0 | 40 / 0 | 40 / 0 |

A reset in each detector, at its own close, left the early VAD's state
differing from the main one's, and 41 of AMI's hits became misses. The app
resets both models in the window where the main VAD closes
(`SpeechVad.feed`); the early VAD alone never resets.

**`asrbench.regress`** (silence before an abrupt start, #18): the same empty
results before and after for every NeMo engine at both lead-ins. Parakeet v3
at a 0.5 s lead-in has 2 against a budget of 1 on both, so that predates this
change. Canary 180M ran with its v4 files, the only ones on the benchmark
host.

## The trade-off

After every segment the VAD now hears as it does at mic open. A quieter
background talker right after the user's utterance (a TV, in Pause) is
therefore as detectable as it already was before the user's first word, and
can become a Final. Measured with Ultra through the turn gate (every turn in
each clip decoded, AGC stand-in), before → after:

| set | mode | Finals | clips with 2+ Finals | words | WER |
|---|---|---|---|---|---|
| svq-bgspeech (300) | Pause 1.2 s | 304 → 313 | 5 → 14 | 2,373 → 2,396 | 21.26 → 22.33 |
| svq-bgspeech | Smart Turn Normal | 302 → 310 | 3 → 11 | 2,371 → 2,392 | 21.21 → 22.14 |
| bgspeech-10db (100) | both | 100 → 100 | 0 → 0 | 2,084 → 2,084 | 2.78 → 2.78 |

The new Finals are a few words of the podcast or radio playing after the
question ("Some people.", "You guys", "Yeah."). No clip lost a Final. In
bgspeech-10db the other voice stops 0.5 s after the target, too soon to
open a segment of its own.

## Files

Patch: `third_party/patches/sherpa-onnx/0014-vad-fresh-state-per-segment.patch`.
App side: `SpeechVad.feed` (`SttFacades.kt`; tests in `SpeechVadFeedTest`
and `SpeculativeFinalTest`). Regression check:
`tools/asr-bench/asrbench/level_jump.py` (tests in `tests/test_level_jump.py`;
the harness refuses a venv without the patch), and
`tests/test_vad_reset_silero.py`, the bundled Silero over a LibriSpeech pair.
