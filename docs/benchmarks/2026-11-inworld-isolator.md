# Inworld Voice Isolator v1 against DF3 and x7-longcall, November 2026 (#196)

Is Inworld's voice isolator (Hugging Face `inworld/voice-isolator`, Apache-2.0, released 2026-11-14) better than
DeepFilterNet3 for the voice lab's talk-over audio and for dictation, and can it run live? It keeps the dominant
talker and removes noise, music, room tail and quieter voices, at 48 kHz, in two checkpoints of one network: an
offline one (64.0 M parameters, two-sided over 8 s chunks) and a realtime one (58.2 M, causal, 20 ms of look-ahead,
63 ms algorithmic latency). It takes no voice sample, so it can't pick the user out of a louder voice. This bench
runs Inworld's own PyTorch code and weights on the cells and pipeline of #186, against today's pipeline, DF3 at
6 dB and x7-longcall.

**Answers:**

- **It doesn't beat DF3 at 6 dB on the voice lab's cells. The realtime checkpoint is worse in five of eight cells
  and level in the other three** (Parakeet Ultra, Δ WER points against DF3 at 6 dB, ▲ = significantly worse):
  - A second talker as loud as the user: +6.4 ▲ (DF3 68.6 %, Inworld 75.0 %). Its card says voices at similar
    levels are usually both kept; here it removes much of the user's speech instead: deletions go from 5.6 %
    of words (today) and 6.8 % (DF3) to 13.6 %, and the user's last word is lost in 30 % of clips (DF3 17 %).
    Most likely it keeps whichever voice is louder from moment to moment.
  - AMI meetings, colleagues 10 dB under: +11.7 ▲, and 155 of the colleagues' words leak per minute where only
    they speak (DF3 115, today 113, x7-longcall 34). Deletions don't change, so the loss is the colleagues' words
    being typed. It keeps whichever voice is loudest at the moment, so in the user's pauses it keeps the
    colleagues, and its cleanup likely makes their room-distant speech easier for the model to transcribe.
  - TV at 0 dB: +6.5 ▲. Fan at 0 dB: +2.4 ▲. Road at 0 dB: +1.8 ▲. Against today's pipeline it only helps with fan
    noise (−2.9 ▼); TV, road and the second talker are within about a point and not significant.
  - Clean speech, road at 5 dB and Krisp's telephone recordings: level (+0.1, +0.4, −0.4, none significant).
  - DF3 after it changes little (second talker +4.7, not significant; meetings +10.0 ▲; TV +6.5 ▲).
  - x7-longcall + DF3 stays the better choice where other people talk (meetings −32.4 ▼, TV −4.3 ▼ against DF3),
    as #186 found; neither beats DF3 alone in steady noise.
- **It also can't run in real time on the voice lab's CPU (an i7-8750H), nor on the bench CPU.**
  - The realtime checkpoint costs about 255–275 GMAC per second of audio (measured), roughly 700 times the
    0.36 GMAC/s DeepFilterNet2's paper gives for DF3's predecessor.
  - On a Ryzen AI Max+ 395 it runs at a real-time factor of 8.4 on one core and 2.6 on eight (16 threads): eight
    cores keep up with less than 40 % of the audio. A 20 ms push takes 44 ms at the median on eight cores.
  - The i7-8750H (6 cores, AVX2) can do at most 16 float multiply-adds per cycle per core, 66 GMAC/s per core at
    its 4.1 GHz top turbo. Even at that theoretical peak, one core would run at RTF 4.2, and all six together
    would need 70 % of the whole CPU before the speech model runs. PyTorch reached 33 GMAC/s per Zen 5 core here,
    20–40 % of that core's peak (83 or 166 GMAC/s, depending on whether its AVX-512 units are 256 or 512 bits
    wide). At the same share, expect RTF 10–20 on one i7-8750H core and about 3–7 on all six (threads scaled 3.2×
    from one to eight here). The voice lab measured DF3 at RTF 0.205 on that CPU. An estimate from the measured
    compute, not a run on that machine.
  - The GPU real-time factor is not measured: GPU work on the bench machine needs Max's OK for that session, and
    it hasn't been given.
- **Only the realtime checkpoint was scored.** The offline one (the quality ceiling, about 10 h more on the bench
  CPU) needed its own quiet window on the bench machine and didn't get one; it can't run live either. Its speed
  and compute are measured below.

**Recommendation:** don't adopt it, neither as the voice lab's live ear nor for dictation. DF3 at 6 dB stays the
live ear; where other people talk, x7-longcall + DF3 is the candidate (#186). A GPU might fix the speed (not measured),
but not the WER result above.

Inworld's own VIBE board scores it 0.72 (realtime) and 0.77 (offline) against DF3 0.51. Inworld runs that board
on an undisclosed set and scores its own model, with DF3 at full strength rather than the voice lab's 6 dB cap,
so it isn't independent evidence and nothing here relies on it.

## Parakeet Ultra

Δ WER points against DF3 at 6 dB (its own WER in the first row); ▲/▼: the 95 % paired bootstrap interval excludes 0
(▲ worse). 200 clips per synthetic cell, 124 AMI meeting windows, 63 Krisp telephone recordings. The baselines
match #186's to the hundredth (same streams, same seed). Both comparisons in full, with deletions:
[2026-11-inworld-isolator-tables.md](2026-11-inworld-isolator-tables.md).

| candidate | clean | road 5 | road 0 | fan 0 | TV 0 | talker 0 | meet 10 | Krisp tel. |
|---|---|---|---|---|---|---|---|---|
| DF3 6 dB (WER %) | 5.10 | 7.94 | 12.49 | 12.28 | 24.97 | 68.58 | 59.00 | 5.68 |
| today | +0.15 | +0.79 ▲ | +2.84 ▲ | +5.30 ▲ | +7.47 ▲ | +7.06 ▲ | -0.32 | -0.17 |
| **Inworld realtime** | +0.06 | +0.38 | +1.79 ▲ | +2.43 ▲ | +6.54 ▲ | +6.42 ▲ | +11.71 ▲ | -0.41 |
| **Inworld realtime + DF3** | +0.09 | +0.44 | +1.73 ▲ | +2.29 ▲ | +6.51 ▲ | +4.66 | +9.96 ▲ | +0.10 |
| x7-longcall | -0.15 | +3.08 ▲ | +5.19 ▲ | +6.80 ▲ | -0.91 | -3.40 | -33.17 ▼ | +0.80 |
| x7-longcall + DF3 | +0.06 | +1.91 ▲ | +3.22 ▲ | +1.85 ▲ | -4.25 ▼ | -4.28 | -32.43 ▼ | +0.62 ▲ |

Against today's pipeline (today's WER in the first row):

| candidate | clean | road 5 | road 0 | fan 0 | TV 0 | talker 0 | meet 10 | Krisp tel. |
|---|---|---|---|---|---|---|---|---|
| today (WER %) | 5.25 | 8.73 | 15.33 | 17.58 | 32.44 | 75.64 | 58.68 | 5.51 |
| DF3 6 dB | -0.15 | -0.79 ▼ | -2.84 ▼ | -5.30 ▼ | -7.47 ▼ | -7.06 ▼ | +0.32 | +0.17 |
| **Inworld realtime** | -0.09 | -0.41 | -1.06 | -2.87 ▼ | -0.94 | -0.64 | +12.02 ▲ | -0.23 |
| **Inworld realtime + DF3** | -0.06 | -0.35 | -1.11 | -3.02 ▼ | -0.97 | -2.40 | +10.27 ▲ | +0.27 |

### Background words leaked and deleted words (Parakeet Ultra)

| candidate | talker 0: leaked per utterance | meet 10: leaked per minute | deletions % / last word / first word: talker 0 | the same: TV 0 |
|---|---|---|---|---|
| today | 3.14 | 112.9 | 5.6 / 18 / 0 | 7.1 / 18 / 6 |
| DF3 6 dB | 3.09 | 114.9 | 6.8 / 17 / 2 | 5.8 / 10 / 5 |
| **Inworld realtime** | 2.46 | 154.7 | 13.6 / 30 / 6 | 8.4 / 14 / 14 |
| **Inworld realtime + DF3** | 2.31 | 151.7 | 15.0 / 28 / 6 | 7.0 / 12 / 10 |
| x7-longcall + DF3 | 2.29 | 30.3 | 6.4 / 16 / 0 | 6.2 / 13 / 6 |

Talker: the second talker's words in the transcript, per utterance. Meetings: words of Finals inside stretches where
only a colleague speaks, per minute of that audio. Deletions: % of reference words / % of utterances whose last /
first reference word was deleted. With a TV at 0 dB, Inworld loses the user's first word in 14 % of clips (today 6 %).

## Speed and compute

Ryzen AI Max+ 395, float32, PyTorch 2.15.0 (CPU build), pinned to 8 cores; full table in the tables file.

| torch threads | realtime, 20 ms pushes: RTF | push p50 / p95, ms | offline: RTF |
|---|---|---|---|
| 1 | 8.40 | 132 / 259 | 12.93 |
| 2 | 4.96 | 80 / 148 | 7.09 |
| 4 | 3.41 | 55 / 101 | 5.04 |
| 8 | 2.61 | 44 / 75 | 3.63 |

- One pass costs about 240 GMAC per second of audio (FlopCounterMode on a forward pass, 46 band tokens of width
  512 per 10 ms frame through seven blocks). The realtime stream adds a second attention lane over each 2 s
  crossfade (274.8 GMAC/s over 24 s), and the offline model's overlapping 8 s chunks bring it to 320.7. Data-curator's
  estimate from the weights was about 200.
- It's bound by compute: batching six clips per call gave the same output and no speed (RTF 2.20 one at a time,
  2.53 batched, 4 threads).
- The Mamba scan is a per-frame Python loop on CPUs (Inworld's CUDA kernels are optional and NVIDIA-only), but its
  arithmetic is small next to the projections.

## Method

`tools/asr-bench/asrbench/inworld.py`, run by `tools/asr-bench/run_196.sh`; the asr-bench README has the commands.

- **Runtime**: Inworld's `inworld-voice-isolation` 1.0.0 from PyPI with its released weights (revision 9b0285b3,
  sha256 matching the package's registry), float32 on the CPU, in its own venv. No GGUF or ONNX conversion. The
  package resamples our 16 kHz streams to 48 kHz and back (torchaudio, kaiser_best).
- **Candidates**, each after SoftAgc: `inw-rt`, the realtime checkpoint run as a live stream (`mode="streaming"`,
  20 ms look-ahead, the card's setting; its output is aligned with the input, so a live path would hear it 63 ms
  later), also followed by DF3 at 6 dB; `inw-off`, the offline checkpoint (`isolate`, 8 s chunks overlapping by
  2 s), timed but not scored. Baselines: today's pipeline (`softagc`), DF3 at 6 dB (`df3-al6`), x7-longcall int8 live and
  x7-longcall + DF3.
- **Cells** (#186's streams, rebuilt from the same seed): clean (200 clips), road at 5 and 0 dB, fan at 0 dB, TV at
  0 dB, a second talker at 0 dB (200 each), AMI meetings with colleagues 10 dB under (124 windows of 30 s) and
  Krisp's telephone recordings (63). Only the part a WER decode reads is isolated (lead, clip and 1 s); end of
  dictation was out of scope.
- **Engine**: Parakeet Ultra (the shipped 4-bit encoder) through the app's offline loop in the host harness.
- **Scoring**: as #186: WER after the Whisper normaliser, Δ with a 95 % paired bootstrap interval, against today
  and against DF3 at 6 dB; leaked background words.

## Credits and licences

- Inworld Voice Isolator v1 and the `inworld-voice-isolation` package by Inworld AI, Apache-2.0 (NOTICE: Copyright
  2026 Inworld AI). Run from a separate venv on the bench machine only; nothing is bundled or committed.
  Data-curator's vetting (#150): usable-with-conditions; LICENSE and NOTICE must ship with it if it is ever bundled.
- DeepFilterNet3 (Schröter et al.), MIT / Apache-2.0, through the `deep-filter` 0.5.6 binary. voxlock-distill's
  x7-longcall by YamiSukkehirho, Apache-2.0.
- Krisp Voice Isolation Benchmark (Krisp Technologies, CC BY-NC 4.0): evaluation only, kept local and deleted after
  the run, never committed.
- LibriSpeech, AMI (CC BY 4.0), FSD50K (CC0 / CC-BY), People's Speech (CC-BY 4.0), BUT ReverbDB / ADREAM / OK5
  (CC-BY 4.0).
