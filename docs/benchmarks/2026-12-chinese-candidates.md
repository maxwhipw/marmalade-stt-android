# Chinese candidates against Cohere Nano and Qwen3-ASR 0.6B (#206, 2026-12-15)

**Question.** Nothing the app ships is both fast and accurate for Chinese: Qwen3-ASR 0.6B is accurate but slow,
Cohere Transcribe 2.0 Nano is fast but less accurate. data-curator vetted the open candidates
(`research/asr-zh-and-trending-2026-12.md` §1 in the data-curator repo; every model here is
usable-with-conditions, Apache-2.0). Measured on our own scorer: which one, if any, should become the Chinese
engine?

## Answers first

- **Recommendation: X-ASR-zh-en (960 ms, our int8 copy) as the Chinese engine, with Auden zh-en as the
  alternative if Max prefers the slightly more accurate offline model.** Both are as accurate as Qwen3-ASR 0.6B
  on FLEURS once numbers are set aside (paired: +0.3 and +0.0 points, neither significant) and clearly better
  than Cohere Nano (−1.5 and −1.7, significant). On the Pixel 6a both are several times faster than Qwen3: the
  Final arrives 1.5 s after speech ends with X-ASR at any length (Qwen3: 4 / 19 / 28 s for 5 / 16 / 27 s of
  speech), with live text about a second behind the voice, in 240 MB of memory against Qwen3's 2.7 GB and
  Nano's 1.2 GB. X-ASR runs on the app's existing streaming path (no new native code) and writes commas;
  Auden needs a small new engine family, writes no punctuation, and its Final grows with the utterance
  (1.9 / 3.7 / 5.1 s), but it is the most accurate candidate and decodes at a tenth of real time on the phone.
- **What both lack against Qwen3 and Nano: sentence punctuation and digits.** X-ASR writes commas (F1 77, as
  good as Qwen3's 79) but almost never a full stop; Auden writes no marks at all. Both write numbers as
  characters (二零一一年), which is why their full-FLEURS CER is about 2 points behind Qwen3 (11.2 and 10.7
  against 9.0). A Chinese punctuation model and number normaliser would close most of that; until then the
  choice is between fast, light and live, and punctuated but slow.
- **Dolphin-CN-Dialect small is the third that comes close** (no digits +0.6 against Qwen3 in fp32, +1.1 in
  int8) but is larger (274 MB in int8 against 199) and half as fast; it was not run on the phone. Its
  strength, Chinese dialects, is not measured here.
- **Paraformer-zh-streaming is worse on both sets** and drops the last character of 12 % of AISHELL-1
  utterances inside sherpa-onnx's streaming Paraformer (extra padding doesn't fix it). Not a candidate.
- **The FireRedASR2 CTC-only build is no ceiling:** without its attention decoder it scores 14.1 / 4.6, worse
  than Qwen3, at Qwen3's cost on the host. Not run on the phone (the brief's condition: only if the host numbers
  made it worth it).
- **Dolphin base (streaming or not) is weak on Mandarin** (FLEURS 15.6–16.7); its small model is good on
  AISHELL-1 but that set is in its training data.

## Host accuracy and speed

`tools/asr-bench` with the app's session (Silero VAD, pre-roll, gain), the set's language for the engines that
take one, CER by `asrbench/cer.py` (NFKC, Traditional → Simplified, punctuation and spaces removed); paired
differences with 95 % bootstrap intervals (`*`: the interval excludes 0; positive = worse). Every engine at 2
ONNX Runtime threads on the benchmark CPU (Ryzen AI Max+ 395); RTF and peak RSS are relative only. All in one
run of today's harness, baselines included. `python -m asrbench.report_206` prints these tables.

### FLEURS zh (100 clips, punctuated, numbers as digits)

| Engine | Kind | CER | no digits (n=73) | vs Qwen3 0.6B | vs Nano | no digits: vs Qwen3 / vs Nano | RTF | peak RSS MB |
|---|---|---|---|---|---|---|---|---|
| Qwen3-ASR 0.6B (today) | offline | 9.0 ±2.2 | 6.6 | – | −1.2* | – | 0.166 | 2565 |
| Cohere Nano 8-bit (today) | offline | 10.2 ±2.2 | 8.3 | +1.2* | – | +1.8* / – | 0.060 | 1212 |
| **Auden zh-en, int8 encoder** | offline | 10.7 ±2.4 | **6.6** | +1.7* | +0.4 | +0.0 / −1.7* | **0.009** | 581 |
| Auden zh-en, fp32 | offline | 10.9 ±2.4 | 6.9 | +1.9* | +0.7 | +0.3 / −1.4* | 0.023 | 1040 |
| **X-ASR-zh-en 960 ms, int8 (ours)** | streaming | 11.2 ±2.4 | **6.9** | +2.2* | +0.9 | +0.3 / −1.5* | 0.031 | 383 |
| X-ASR-zh-en 960 ms, fp32 | streaming | 11.3 ±2.4 | 7.0 | +2.3* | +1.1 | +0.5 / −1.3* | 0.050 | 909 |
| Dolphin-CN-Dialect small, fp32 | offline | 11.3 ±2.5 | 7.1 | +2.3* | +1.1 | +0.6 / −1.2* | 0.033 | 1342 |
| Dolphin-CN-Dialect small, int8 | offline | 11.7 ±2.4 | 7.7 | +2.7* | +1.4* | +1.1 / −0.6 | 0.019 | 701 |
| Auden zh-stream 320 ms, fp32 | streaming | 11.7 ±2.4 | 7.7 | +2.7* | +1.4* | +1.1 / −0.6 | 0.091 | 691 |
| Auden zh-stream 320 ms, int8 | streaming | 12.6 ±2.6 | 8.1 | +3.5* | +2.3* | +1.6* / −0.2 | 0.064 | 331 |
| FireRedASR2 CTC-only, int8 | offline | 14.1 ±2.5 | 10.2 | +5.1* | +3.9* | +3.6* / +1.8* | 0.169 | 1214 |
| Paraformer-zh-streaming, int8 | streaming | 15.4 ±2.6 | 11.1 | +6.4* | +5.2* | +4.5* / +2.7* | 0.078 | 499 |
| Dolphin base, full context, int8 | offline | 15.6 ±2.6 | 11.7 | +6.6* | +5.4* | +5.1* / +3.3* | 0.009 | 454 |
| Dolphin base streaming 640 ms, int8 | streaming | 16.7 ±2.6 | 12.8 | +7.7* | +6.5* | +6.3* / +4.5* | 0.021 | 301 |

### AISHELL-1 (200 clips, no punctuation, numbers spelled out)

| Engine | CER | vs Qwen3 0.6B | vs Nano | RTF |
|---|---|---|---|---|
| Qwen3-ASR 0.6B (today) | 3.1 ±0.9 | – | −4.6* | 0.170 |
| Cohere Nano 8-bit (today) | 7.7 ±1.5 | +4.6* | – | 0.052 |
| Dolphin small, fp32 / int8 ⚑ | 1.8 / 2.2 | −1.3* / −0.8* | −5.9* / −5.4* | 0.040 / 0.024 |
| Auden zh-en, fp32 / int8 encoder ⚑ | 2.0 / 2.0 | −1.0* / −1.1* | −5.6* / −5.7* | 0.027 / 0.012 |
| Auden zh-stream, fp32 / int8 ⚑ | 2.6 / 3.0 | −0.5 / −0.1 | −5.1* / −4.6* | 0.124 / 0.079 |
| X-ASR, fp32 / int8 | 3.6 / 3.8 | +0.5 / +0.7 | −4.0* / −3.9* | 0.092 / 0.057 |
| Dolphin base, full context / streaming, int8 ⚑ | 4.2 / 4.9 | +1.1* / +1.9* | −3.5* / −2.7* | 0.011 / 0.031 |
| FireRedASR2 CTC-only, int8 | 4.6 | +1.5* | −3.0* | 0.190 |
| Paraformer-zh-streaming, int8 | 4.8 | +1.8* | −2.8* | 0.070 |

⚑ AISHELL-1's training split is in the model's published training data (Auden's card lists it; Dolphin's paper
names "AISHELL"). Read FLEURS for these.

**How to read the columns.**
- **No digits** keeps the 73 FLEURS utterances where neither the reference nor any engine's text has a digit.
  The candidates write 二零一一年 where FLEURS writes 2011, and CER counts every such character, so the full
  column overstates their gap to Qwen3 and Nano, which write digits. An inverse text normaliser for Chinese
  numbers would recover most of it; the app has none today.
- **Punctuation on FLEURS** (F1 over marks; commas; sentence ends): Qwen3 82 / 79 / 84, Nano 80 / 74 / 85,
  X-ASR 53 / 77 / 3 (commas, a space after each, no sentence end on any of 100), Auden, Dolphin and Paraformer
  0 (none written). Without a punctuation model the app would type unpunctuated Chinese with these engines.
- **Qwen3's AISHELL-1** is 3.1 in today's run against 2.7 in `EngineRatings` (an older run of the harness);
  the comparison above is on today's run for every engine. The cause of the 0.4 was not looked into.

### Quantisation and export parity

- **X-ASR:** the authors publish fp32 files only (encoder 593 MB). Our int8 copy (`tools/asr-bench/int8_206.py`,
  icefall's recipe: dynamic MatMul QInt8, metadata kept) is 155 MB and changes nothing significantly: −0.11
  (−0.27 … +0.03) on FLEURS, +0.17 (−0.03 … +0.46) on AISHELL-1.
- **Auden** (`tools/asr-bench/auden_206/`): the exports give PyTorch's exact tokens on 12 of 12 clips (zh-en,
  zh-stream fp32) and 11 of 12 (zh-stream int8). zh-en's int8 decoder and joiner end every decode after a
  character or two, so its int8 set keeps those two in fp32 (41 MB) and quantises only the encoder (614 →
  158 MB): −0.21 (−0.49 … +0.00) and −0.07 (−0.30 … +0.19) against fp32. zh-stream's int8 costs +0.9 and +0.4
  (both significant).
- **Dolphin** (`tools/asr-bench/dolphin_206/`): plain WeNet checkpoints; ONNX Runtime matches PyTorch to
  < 1e-4 in log-probability, and the streaming export, which carries E-Branchformer's merge-conv cache, decodes
  to PyTorch's text on 8 of 8 clips inside sherpa-onnx too. int8 costs the small model +0.4 (significant on both sets),
  the base model nothing.
- **Paraformer**: its dropped last characters (10 of 100 FLEURS, 23 of 200 AISHELL-1 utterances) stay with 1.2,
  1.6 and 2.4 s of zeros before `input_finished` (2.4 s: 9 and 20), so they come from sherpa-onnx's streaming
  Paraformer, not from the session's padding. Not diagnosed further.

### Host latency (streaming engines, AISHELL-1, host decode time)

`asrbench.latency --engine <id> --set aishell1 --lang zh`: end of speech → Final 0.8–0.9 s median for both
X-ASR int8 and Paraformer (the VAD's end-of-speech wait dominates); first visible text 1.1 s after the onset
for X-ASR (its 960 ms chunk) and 0.2 s for Paraformer.

## Pixel 6a

Pixel 6a (Tensor G1, Android 14), 2026-12-15, on USB power. The app's own code (sherpa-onnx with the shipped
patches, ONNX Runtime 1.28.0) in a debug build with its own package (`.c206`), the candidates as `DebugEngines`;
Cohere Nano and Qwen3-ASR 0.6B are the catalog's files (engines repo v19 and v11). `tools/speed-bench`'s service,
4 threads, `--es language zh`, `--ei repeats 1 --ez shuffleClips true` (every timed decode is the first of its
length), six Chinese clips played in real time through live sessions as well: two AISHELL-1 test clips (~4.6 s)
and four FLEURS cmn_hans_cn test clips, alone (~16 s) or two joined (~26.6 s), silence trimmed and levelled.
Medians over two runs, engine order shuffled per run; `python3 tools/speed-bench/zh_summary.py --refs <clips>
docs/benchmarks/2026-12-chinese-candidates-6a/*.json`. The bench service runs on cores 0–5, not the big cores
dictation gets in front, so absolute times are slower than in use; the ratios hold.

| Engine | Kind | Download | Load s | RTF ~5 / 16 / 27 s | End of speech → Final, s | First partial, s | Own memory MB |
|---|---|---|---|---|---|---|---|
| Qwen3-ASR 0.6B | offline, no live text | 988 MB | 5.5 | 0.76 / 0.62 / 0.76 | 4.1 / 19.0 / 27.6 | – | 2,732 |
| Cohere Nano 8-bit | offline, live partials | 568 MB | 5.1 | 0.20 / 0.18 / 0.22 | 1.9 / 4.2 / 7.4 | 0.3 | 1,180 |
| **X-ASR-zh-en 960 ms int8** | streaming | 168 MB | 9.6 | 0.21 / 0.13 / 0.15 | **1.5 / 1.6 / 1.6** | 0.8–1.2 | **240** |
| **Auden zh-en, int8 encoder** | offline, live partials | 199 MB | 4.4 | **0.12 / 0.10 / 0.10** | 1.9 / 3.7 / 5.1 | 0.2 | 596 |
| Paraformer-zh-streaming int8 | streaming | 237 MB | 2.8 | 0.18 / 0.16 / 0.17 | 1.4 / 1.5 / 1.5 | 0.3 | 306 |

- **Qwen3** has one clean turn: both of its turns in run 2 reached thermal status 2 (moderate) and are left out
  (with them: RTF 0.76 / 0.65 / 0.81, Final after 27 s of speech 31 s). A third run was refused for the same
  reason after Qwen3 heated the phone and was not repeated; every other engine has two clean turns.
- **Streaming engines' RTF** is decode time over audio for a whole clip fed at once; in a session they decode as
  the audio arrives, so their Final waits only for the last chunk. X-ASR's 9.6 s load is its 155 MB streaming
  graph's ONNX Runtime set-up; a pre-optimised ORT-format file (as Qwen3's) would likely cut it.
- **Ids:** the phone's `xasr-zh-en-streaming-960ms` is the int8 set, which the harness calls
  `xasr-zh-en-int8-streaming-960ms` (the harness's plain id is the authors' fp32 files).
- **Text on the phone** (the session Finals against the clips' references, a sanity check only): Qwen3 9.7 %,
  Auden 11.1 %, X-ASR 12.7 %, Nano 13.2 %, Paraformer 19.1 % (the long clips' digits count against all but Qwen3
  and Nano). On the phone X-ASR writes 「， 」 with a space after the comma, an occasional 「。」 mid-turn, and spaced
  Latin letters (「T M Z」); Auden writes no marks and a space after Latin words (「tmz 了解到」).

## What shipping would need

For X-ASR-zh-en (and the same list for Auden zh-en):
- **Vetting:** data-curator's record is usable-with-conditions; a `model-ethics-review` is still needed (Apache-2.0
  by tag, card and GitHub, but no LICENSE file on HF; about a million hours of "open-source and collected"
  speech, the collected part undisclosed). Auden: an anonymous "open research initiative", 117,651 h in-house
  data, no LICENSE file on HF either.
- **Licence entries:** NOTICE.md and the in-app licenses screen: Apache-2.0, crediting GilgameshWind / X-ASR,
  stating our int8 conversion, pinned to `689ff18c`.
- **Files:** our int8 set (encoder 154.9 MB, decoder 10.5 MB, joiner 2.6 MB, tokens; hashes in
  `DebugEngines.kt` and `asrbench/engines.py`) uploaded to a new engines-repo tag: Max's yes.
- **App:** a catalog entry in the existing `STREAMING_TRANSDUCER` family (chunk 960 ms), languages zh (and en:
  its English is unmeasured), EngineRatings and recommender rows for Chinese, and a text fix for the space it
  writes after Chinese commas. Auden instead needs the debug-only `TRANSDUCER` family promoted (its code lands with
  this branch), a 199 MB set (int8 encoder, fp32 decoder and joiner) and our export code kept for re-exports.
- **Worth doing with either:** a Chinese punctuation model (sherpa-onnx has an offline punctuation runtime; a
  model would need data-curator vetting) and a Chinese number normaliser in `:textproc`.

## Not done or not verified

- **AISHELL-1 overlap:** Auden and Dolphin list AISHELL in their training data, X-ASR's mix is undisclosed;
  read FLEURS (100 clips) as the main comparison. Its 95 % intervals are about ±2.4 points.
- **Dialects, accents, noise, long-form and code-switching** were not measured; neither was any candidate's
  English.
- **Qwen3 on the phone** rests on one clean turn (above); its AISHELL-1 CER is 3.1 today against 2.7 in
  `EngineRatings`, cause not looked into.
- **Paraformer's dropped last characters** were traced to sherpa-onnx's streaming Paraformer but not fixed.
- **FireRedASR2's attention decoder** (the published 0.57 AISHELL-1) was not run; the CTC-only export is what
  fits a phone, and it isn't good enough.
- **Dolphin small and the Auden/Dolphin streaming exports** ran only on the host.
- **VoxNexus-ASR-zh-28M** is not in this round (its Hugging Face gate shares Max's name and email; his call).
- The 6a ran on USB power (100 %, charging slowly or holding); runs 1–2 only.

## Reproduce

Host: `tools/asr-bench/run_206.sh` (phases `base cand extra`), then `python -m asrbench.report_206`; exports:
`tools/asr-bench/auden_206/README.md`, `tools/asr-bench/dolphin_206/README.md`, `tools/asr-bench/int8_206.py`.
The harness README's "Chinese candidates (#206)" section lists the engine ids. Phone: see the phone section.
