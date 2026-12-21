# Inworld Voice Isolator v1 bench: full tables (#196)

Companion to [2026-11-inworld-isolator.md](2026-11-inworld-isolator.md). Inworld's official PyTorch package
(`inworld-voice-isolation` 1.0.0) and weights (Hugging Face `inworld/voice-isolator` at 9b0285b3, sha256 checked
against the package's registry), float32 on the CPU, PyTorch 2.15.0 (CPU build). Candidate names: `inw-rt` the
realtime checkpoint streamed with 20 ms look-ahead; `inw-off` the offline checkpoint (speed and compute only: not scored, see the write-up); `softagc` today's pipeline;
`df3-al6` DeepFilterNet3 capped at 6 dB; `x7-live` voxlock-distill x7-longcall int8, locked on the first 3 s of
speech; `a+b`: b on a's output.

## Speed (Ryzen AI Max+ 395)

`asrbench.inworld speed --seconds 12`: 12 s of audio, pinned to 8 cores (16 threads), nice 19, nothing else running
on those cores. Realtime: the stream fed 48 kHz audio in 20 ms pushes, as a microphone delivers it (resampling
not timed). RTF is wall time over audio time (below 1 keeps up); CPU s per audio s counts every torch thread.
A push has 20 ms before the next one arrives.

| torch threads | realtime: RTF | realtime: CPU s per audio s | realtime: push p50 / p95 / max, ms | offline `isolate`: RTF |
|---|---|---|---|---|
| 1 | 8.40 | 8.40 | 132 / 259 / 331 | 12.93 |
| 2 | 4.96 | 9.92 | 80 / 148 / 193 | 7.09 |
| 4 | 3.41 | 13.60 | 55 / 101 / 138 | 5.04 |
| 8 | 2.61 | 20.76 | 44 / 75 / 111 | 3.63 |

Under the bench's own load (8 workers of 2 threads on the same 16 threads), each worker ran at RTF about 12, so
the machine made about 0.6–0.66 s of audio a second.

Batching (`isolate_many`, 6 streams of 3.6 s, 4 threads): realtime RTF 2.20 one at a time against 2.53 batched,
offline 4.17 against 4.13; outputs identical (max difference 1.8e-7 realtime, 0 offline). It is bound by compute.

## Compute (FlopCounterMode)

`asrbench.inworld macs`: one forward pass on noise (the cost doesn't depend on the content). Matmuls,
convolutions and attention are counted; the selective scan's elementwise recurrence and the STFT are not.

| checkpoint | parameters | GMAC per audio s, 8 s clip | GMAC per audio s, 24 s clip | largest ops, 24 s (GMAC/s) |
|---|---|---|---|---|
| realtime (streamed) | 58.2 M | 255.4 | 274.8 | addmm 168.9, mm 67.6, bmm 24.7, attention 10.3 |
| offline | 64.0 M | 240.5 | 320.7 | addmm 175.9, mm 77.3, bmm 45.9, attention 21.3 |

The 24 s figures include each mode's overlap: the offline model's 8 s chunks overlap by 2 s, and the realtime
stream runs a second attention lane over the 2 s crossfade before each 6 s window boundary. One pass over a
frame costs about 240 GMAC per second of audio either way.

The WER tables below are `asrbench.cleanup score --engines parakeet-ultra` against today's pipeline and with `--base df3-al6`. The host-cost table it prints is left out: its Inworld rows time only the DF3 step (the Inworld prep keeps its own stats); the speed table above is the measured cost.

## Parakeet Ultra: Δ WER points against `softagc` (today)

| candidate | clean | road-5 | road-0 | tv-0 | fan-0 | talker-0 | krisp-phone_calls | meet-10 |
|---|---|---|---|---|---|---|---|---|
| softagc (WER %) | 5.25 | 8.73 | 15.33 | 32.44 | 17.58 | 75.64 | 5.51 | 58.68 |
| df3-al6 | -0.15 | -0.79 ▼ | -2.84 ▼ | -7.47 ▼ | -5.30 ▼ | -7.06 ▼ | +0.17 | +0.32 |
| x7-live | -0.29 ▼ | +2.29 ▲ | +2.34 ▲ | -8.38 ▼ | +1.49 ▲ | -10.46 ▼ | +0.97 | -32.85 ▼ |
| x7-live+df3-al6 | -0.09 | +1.11 | +0.38 | -11.72 ▼ | -3.46 ▼ | -11.34 ▼ | +0.80 ▲ | -32.11 ▼ |
| inw-rt | -0.09 | -0.41 | -1.06 | -0.94 | -2.87 ▼ | -0.64 | -0.23 | +12.02 ▲ |
| inw-rt+df3-al6 | -0.06 | -0.35 | -1.11 | -0.97 | -3.02 ▼ | -2.40 | +0.27 | +10.27 ▲ |

### deletions (% of reference words) and clipped ends (% of utterances whose last / first reference word was deleted)

| candidate | clean | road-5 | road-0 | tv-0 | fan-0 | talker-0 | krisp-phone_calls | meet-10 |
|---|---|---|---|---|---|---|---|---|
| softagc | 1.5 / 2 / 2 | 3.8 / 7 / 4 | 9.2 / 15 / 10 | 7.1 / 18 / 6 | 10.6 / 20 / 12 | 5.6 / 18 / 0 | 1.7 / 0 / 10 | 3.9 / 6 / 3 |
| df3-al6 | 1.4 / 2 / 2 | 3.0 / 6 / 2 | 5.4 / 10 / 4 | 5.8 / 10 / 5 | 5.1 / 12 / 4 | 6.8 / 17 / 2 | 1.6 / 3 / 6 | 3.5 / 6 / 5 |
| x7-live | 1.4 / 2 / 2 | 5.9 / 8 / 4 | 11.4 / 16 / 10 | 6.4 / 14 / 6 | 11.8 / 23 / 12 | 6.9 / 18 / 2 | 2.7 / 6 / 10 | 5.6 / 13 / 3 |
| x7-live+df3-al6 | 1.3 / 2 / 2 | 4.7 / 8 / 2 | 8.5 / 12 / 4 | 6.2 / 13 / 6 | 6.8 / 16 / 3 | 6.4 / 16 / 0 | 1.8 / 2 / 8 | 5.2 / 15 / 5 |
| inw-rt | 1.4 / 2 / 2 | 2.7 / 6 / 2 | 5.0 / 14 / 4 | 8.4 / 14 / 14 | 5.2 / 14 / 7 | 13.6 / 30 / 6 | 1.3 / 0 / 10 | 3.8 / 6 / 10 |
| inw-rt+df3-al6 | 1.5 / 3 / 2 | 2.4 / 6 / 1 | 4.8 / 13 / 4 | 7.0 / 12 / 10 | 5.0 / 13 / 6 | 15.0 / 28 / 6 | 1.3 / 2 / 3 | 3.3 / 3 / 10 |

Each cell: deletions % / last word deleted % / first word deleted %.

### background words leaked

| candidate | talker-0 | krisp-phone_calls | meet-10 |
|---|---|---|---|
| softagc | 3.14 | 23.5 | 112.9 |
| df3-al6 | 3.09 | 0.0 | 114.9 |
| x7-live | 2.26 | 21.5 | 34.4 |
| x7-live+df3-al6 | 2.29 | 0.0 | 30.3 |
| inw-rt | 2.46 | 0.0 | 154.7 |
| inw-rt+df3-al6 | 2.31 | 0.0 | 151.7 |

talker cells: inserted words the second talker said, per utterance. Krisp and meet: words of Finals whose segment lies in a secondary-only stretch, per minute of that audio.

## Parakeet Ultra: Δ WER points against `df3-al6`

| candidate | clean | road-5 | road-0 | tv-0 | fan-0 | talker-0 | krisp-phone_calls | meet-10 |
|---|---|---|---|---|---|---|---|---|
| df3-al6 (WER %) | 5.10 | 7.94 | 12.49 | 24.97 | 12.28 | 68.58 | 5.68 | 59.00 |
| softagc | +0.15 | +0.79 ▲ | +2.84 ▲ | +7.47 ▲ | +5.30 ▲ | +7.06 ▲ | -0.17 | -0.32 |
| x7-live | -0.15 | +3.08 ▲ | +5.19 ▲ | -0.91 | +6.80 ▲ | -3.40 | +0.80 | -33.17 ▼ |
| x7-live+df3-al6 | +0.06 | +1.91 ▲ | +3.22 ▲ | -4.25 ▼ | +1.85 ▲ | -4.28 | +0.62 ▲ | -32.43 ▼ |
| inw-rt | +0.06 | +0.38 | +1.79 ▲ | +6.54 ▲ | +2.43 ▲ | +6.42 ▲ | -0.41 | +11.71 ▲ |
| inw-rt+df3-al6 | +0.09 | +0.44 | +1.73 ▲ | +6.51 ▲ | +2.29 ▲ | +4.66 | +0.10 | +9.96 ▲ |

Deletions and leaked words are the same as in the table against today (each candidate's own figures).
