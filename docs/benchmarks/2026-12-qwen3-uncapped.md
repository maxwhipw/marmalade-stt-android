# Qwen3-ASR measured without the 128-token cap (#305, 2026-12-21)

**Question.** The harness decoded Qwen3-ASR with sherpa-onnx's defaults, at most 128 tokens per decode, while the app
has allowed 16 tokens a second + 30 (at least 128) since #50. #261's full rerun
([2026-12-full-rerun.md](2026-12-full-rerun.md)) set every Qwen3 score that way, and made Qwen3 the Thai
recommendation from them. How many clips did the cap cut, and does any score or pick change without it?

## Answer in short

- **Two languages were wrong: Hindi 29.4 → 21.0 (WER) and Thai 14.6 → 10.9 (CER).** Everywhere else the change is 0.3
  points or less, and nothing at all in the 18 of 23 sets where no clip was cut.
- **Thai's pick stands, on firmer ground.** Qwen3 is now clearly more accurate than Whisper turbo there (10.9 against
  15.5, paired −4.7, 95 % −6.2 … −3.1); with the cap it was "about the same" (−0.9, −5.2 … +6.1).
- **No recommendation moves**: the recommender's snapshot is unchanged, and so is every two-language pick with Thai,
  Hindi, Persian, Turkish or Macedonian in it.
- **One marker changes:** Whisper turbo in Thai, 3 → 1 star. Its 15.5 was lifted to 3 for being close to the best; next
  to 10.9 it no longer is.

## What was wrong

1. **The cap.** Hindi needs about 11 tokens a second, so 128 run out after about 11 s of speech: 31 of the 100
   Hindi clips lost their end. The harness now sets the app's two limits, the output cap per decode and the 896-position cache;
   `tests/test_engines.py` compares both with `SherpaBackends.kt`.
2. **Text after the end token.** sherpa-onnx stops Qwen3 at `<|im_end|>` only. In one Hindi and one Thai clip the model
   wrote `<|endoftext|>` instead and went on making text up until the cap. The app cuts everything from that
   token on (#57), so its users don't see it, but `report_261` scored it as errors. With a higher cap the made-up part gets
   longer. `report_261` now cuts it as the app does (Canary's leaked tokens too). These two decodes are the
   only ones that reach the app's own cap, so the cap no longer cuts any speech in these sets.
   Since #307 (sherpa patch 0015) the decode ends at `<|endoftext|>` too: 195 → 84 tokens in the Hindi clip's decode and
   128 → 35 in the Thai one. Decoded again with it, the other 148 clips of the two sets give the same text and token
   counts, and these two the same text after the app's cut.

## Every Qwen3 cell

Same clips, model files, sherpa-onnx build and scorers as #261. "Clips cut" had a decode of more than 128 tokens.
"Uncut" is the new run scored with the text after the end token left in, as #261 scored it: the step from #261 to it is the
token cap's, the step from it to "now" the end token's.

| Language | Set | Clips cut at 128 | Most tokens in a decode | #261 | Uncut | **Now** | ± (95 %) |
|---|---|---:|---:|---:|---:|---:|---:|
| **hi** | FLEURS | 31 of 100 | 232 | 29.4 | 25.2 | **21.0** | 2.5 |
| **th** | FLEURS | 2 of 50 | 160 | 14.6 | 13.6 | **10.9** | 3.7 |
| fa | FLEURS | 1 of 50 | 152 | 57.9 | 57.6 | 57.6 | 4.7 |
| mk | FLEURS | 3 of 100 | 153 | 71.1 | 71.0 | 71.0 | 6.4 |
| tr | FLEURS, 400 clips | 1 of 400 | 136 | 29.2 | – | 29.2 | 1.5 |
| en | LibriSpeech clean | 0 of 200 | 90 | 2.0 | 2.0 | 2.0 | 0.5 |
| en | LibriSpeech other | 0 of 200 | 75 | 6.2 | 6.2 | 6.2 | 1.2 |
| en | FLEURS | 0 of 200 | 67 | 5.7 | 5.7 | 5.7 | 1.1 |
| en | AMI | 0 of 200 | 38 | 10.7 | 10.7 | 10.7 | 1.8 |
| es | FLEURS | 0 of 50 | 72 | 7.6 | 7.6 | 7.6 | 2.3 |
| de | FLEURS | 0 of 50 | 101 | 8.4 | 8.4 | 8.4 | 1.9 |
| fr | FLEURS | 0 of 50 | 104 | 12.8 | 12.8 | 12.8 | 3.3 |
| ja | FLEURS | 0 of 200 | 73 | 13.5 | 13.5 | 13.5 | 1.6 |
| zh | FLEURS | 0 of 100 | 67 | 9.0 | 9.0 | 9.0 | 2.2 |
| zh | AISHELL-1 | 0 of 200 | 20 | 3.1 | 3.1 | 3.1 | 0.9 |
| ko | FLEURS | 0 of 100 | 90 | 6.6 | 6.6 | 6.6 | 2.1 |
| ko | Zeroth-Korean | 0 of 100 | 72 | 6.1 | 6.1 | 6.1 | 1.2 |
| ar | FLEURS | 0 of 100 | 88 | 24.6 | 24.6 | 24.6 | 3.0 |
| vi | FLEURS | 0 of 100 | 91 | 14.1 | 14.1 | 14.1 | 2.4 |
| yue | FLEURS | 0 of 100 | 68 | 8.5 | 8.5 | 8.5 | 2.1 |
| id | FLEURS | 0 of 100 | 89 | 16.9 | 16.9 | 16.9 | 3.0 |
| fil | FLEURS | 0 of 100 | 104 | 45.6 | 45.6 | 45.6 | 3.7 |
| ms | FLEURS | 0 of 100 | 81 | 28.5 | 28.5 | 28.5 | 2.9 |

Turkish goes through the app's whole cleanup, which cuts the end token itself.

- **Thai rests on 50 clips**, and one made-up tail was worth 2.7 of its 3.7 points. Scored with that tail left in, Qwen3
  minus turbo is −2.0 (−5.8 … +5.0): still about the same or better, so the pick doesn't depend on the scorer change.
- **Hindi** stays Nemotron 3.5's (14.3), and Qwen3 stays at one star there.
- **The other verdicts of #261** (Cantonese better; Indonesian, Filipino, Persian, Malay, Macedonian worse) stand:
  Cantonese, Indonesian, Filipino and Malay didn't change, and Persian and Macedonian moved by 0.3 or less against gaps
  of 27 and 53 points.

## Method

`run_261.sh` with `PHASE=qwen3` (every Qwen3 set, plus Whisper turbo's Thai run for the paired comparison; it gives turbo's
stored 15.5 again), scored by `asrbench.report_305`. CPU only (Ryzen AI Max+ 395), 2 threads per job, at
most 4 jobs at once, `nice -n 19` on half the cores. The two-language picks were compared by listing
`SetupEngineChoices.forLanguages` for every ordered pair with one of the five languages, 1–16 GiB of RAM and 26 speeds, on
the old and the new scores: identical.
