# Zipformer Turkish: "şöhrete" becomes "hrete" from the chunk phase, not the front end (#185, 2026-11-14)

**Question.** #183's emulator smoke of Zipformer Turkish (640 ms streaming export, `zipformer-tr-streaming-640ms`)
on Dictate wrote "... limanı bu talihsiz **hrete** kavuşturmuş oldu" twice, exactly, where a plain sherpa-onnx
decode of the same clip writes "**şöhrete**". Is the cause the app's front end (high-pass, SoftAgc, Silero
segmenting, the 1 s pre-roll, the tail), the x86 emulator's int8 path, or the model?

**Answer.** The model. The 640 ms export decodes in fixed 640 ms chunks counted from the first sample of its
stream, and its text depends on where the speech falls on that grid. On this sentence, 2 or 3 of every 64
positions (10 ms apart) give "hrete". The app starts each stream 1 s before Silero's onset, so the onset
decides the grid position, and on #183's clip it happened to land on one of the bad ones. Over 400 FLEURS Turkish clips the grid
position changes the text of about 6 clips in 10 but not the WER, and the app's session is no worse than a plain
decode. Nothing in the front end changes the outcome except by moving the grid. **No fix.**

## Reproduction

The clip: three FLEURS tr_tr test recordings, each levelled (the harness's AGC stand-in: RMS to −25 dBFS), joined
with 1.8 s of zeros: 15182004746603886788 ("İtfaiye ekipleri sonunda yangını gece 11:35'te söndürdü."),
16155864639905200201 ("İki kaşık kuru tozu karıştırın, ...") and 2902358066553848839 ("1889'da bu limanda ...
böylece limanı bu talihsiz şöhrete kavuşturmuş oldu.").

| Where | int8 kernels | Front end | Text |
|---|---|---|---|
| x86_64 emulator, Dictate, ClipMic (#183) | x86 | the app's | **hrete** (twice) |
| Pixel 6a (Tensor G1), Dictate, ClipMic, debug build of main 935a0e1a | Arm, exact | the app's (no platform AGC, so SoftAgc on; 3 Finals) | **hrete** |
| desktop CPU (AMD Zen 5, AVX-512 VNNI), `session.online_session` | x86 VNNI, exact | the mirror, with and without SoftAgc | **hrete** |
| same CPU, whole clip in one stream | x86 VNNI, exact | none | şöhrete |
| same CPU, sentence 3 alone in one stream | x86 VNNI, exact | none | şöhrete |

The same text on an Arm phone and on an x86 CPU with exact int8 rules out the emulator's int8 path
(ONNX Runtime's U8S8 saturation on x86 without VNNI, #104). The flip also depends on which recording of
sentence 2 comes before it: with 4916234171313648417 instead, the session writes "şöhrete". A stream is
created fresh for each utterance, so sentence 2 can only matter through where Silero puts sentence 3's onset.

## The chunk grid

Sentence 3 alone, decoded in one stream (with the app's tail padding) after L ms of leading zeros, L = 0 to
1990 ms in 10 ms steps:

| L (ms) | Text |
|---|---|
| 600–620 | hrete |
| 1250–1260 | hrete |
| 1880–1900 | hrete |
| the other 192 | şöhrete |

The bad positions repeat every ~640 ms, the export's chunk. −70 dBFS noise instead of zeros gives the same
positions (one extra "höhrete" at 1910 ms): the level and the kind of lead-in don't matter, only the
position.

In the app's session (the mirror, fed as ClipMic feeds the app: 300 ms of zeros, then the clip), sentence 3's
stream starts so that its first sample sits at 616 ms of the 640 ms grid: inside the 600–620 band. Shifting
the whole clip by d ms of zeros moves the onset with it, and the grid position follows within Silero's 32 ms
window:

| Shift d | Grid position (ms of 640) | Mirror | Pixel 6a |
|---|---|---|---|
| 0 ms | 616 | hrete | hrete |
| 14–16 ms | 630–632 | şöhrete | şöhrete (16 ms) |
| 32 ms | 616 | hrete | hrete |

(This sweep has SoftAgc on, as on the 6a, in 2 ms steps: "hrete" at 602–626 ms, "höhrete" at 628,
"şöhrete" at 630–634.) The phone and the mirror agree run for run, so the mirror explains the app's text.

## Does the front end cost Turkish accuracy?

FLEURS tr_tr test, 400 clips (`fleurs-tr-400`), levelled as `run.py` does, WER with `score.normalise_world`
(apostrophes not joined, numbers as the model writes them: spelled out). Each clip decoded whole in one stream
after L ms of zeros, for 8 positions across one chunk, and through the session mirror (`run.py`'s defaults:
0.5 s of −70 dBFS noise first, 1 s after). Paired against L = 0, 95 % bootstrap over clips:

| Run | WER | vs L = 0 | worse / better clips | clips with other text |
|---|---|---|---|---|
| L = 0 | 14.38 | | | |
| L = 80 | 14.56 | +0.18 (−0.14 … +0.52) | 46 / 36 | 132 |
| L = 160 | 14.69 | +0.31 (−0.03 … +0.67) | 51 / 41 | 139 |
| L = 240 | 14.47 | +0.10 (−0.24 … +0.44) | 50 / 44 | 142 |
| L = 320 | 14.46 | +0.08 (−0.21 … +0.38) | 47 / 41 | 144 |
| L = 400 | 14.28 | −0.10 (−0.41 … +0.21) | 43 / 47 | 144 |
| L = 480 | 14.52 | +0.14 (−0.21 … +0.47) | 44 / 42 | 137 |
| L = 560 | 14.38 | +0.00 (−0.28 … +0.29) | 42 / 42 | 134 |
| **session (the app)** | **14.54** | **+0.17 (−0.16 … +0.49)** | 47 / 40 | 149 |

- **The grid position is noise, not bias.** Only 157 of the 400 clips have the same text at all 8 positions;
  on average 0.7 words per clip differ between a clip's best and worst position. But the 8 WERs lie within
  14.28–14.69 (sd 0.13), and no position is significantly better than another.
- **The session sits inside that spread.** Its +0.17 against a plain decode is the size of a grid shift and
  not significant. Together, the high-pass, Silero's segmenting, the pre-roll and the tail cost nothing
  measurable.
- Picking each clip's best position after the fact would give 12.93, its worst 17.06. That spread is the
  model's, and no fixed choice of start position recovers it: the bad positions differ from word to word.

## What could change it, and why not now

- **Nothing in the front end is wrong**, so there is nothing to fix there. Moving the pre-roll or the onset
  only moves the grid and trades one clip's flip for another's.
- Decoding at two grid positions and keeping the better text would double the decode cost and needs a rule
  to tell which text is better. The 12.93 above is an oracle over 8 decodes, not something a known rule
  reaches. Not proposed.
- The full-context export (`zipformer-tr-offline`, not shipped) has no chunk grid; #175 found it a little more
  accurate (6.2 against 7.0 WER on clips without numbers, within the noise).

## Reproduce

Bench host scripts for this report were throwaway probes on `tools/asr-bench` at main 935a0e1a: the model
files from oayk/zipformer-asr-turkish-v1 at commit adc8d7e604ee6aabd96ee3d67d7f41332547f478 (the same sha256
as the catalog's v16 assets) in `$WORK/models/zipformer-tr-streaming-640ms/`, `prepare_data fleurs-tr-400`,
then `backends.StreamingRecognizer` with `session.online_session` (the session) or one stream fed L ms of zeros,
the clip and `recognizer.tail` before `input_finished` (the grid sweep), scored with `paired.compare`. The
phone run used a debug build (`-PdebugIdSuffix`), the four files staged through `SpeedBenchmarkService
install`, and the clip played by ClipMic on Dictate.
