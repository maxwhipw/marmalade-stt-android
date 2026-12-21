# Cohere Transcribe 2.0 and 2.0 Nano: runtimes, our own quants, accuracy, Pixel 6a speed (#199, 2026-12-08)

**Question.** Cohere Transcribe 2.0 (2B parameters) and 2.0 Nano (450M), released 2026-12-04 under Apache-2.0,
transcribe 14 languages (en fr de it es pt el nl pl zh ja ko vi ar), detect the language, and give verbatim or
clean transcripts. Which Android runtimes can run them, how much do our own quants cost in accuracy, how fast are
they on the benchmark CPU and a Pixel 6a, and should the app offer either? The 2B's desktop speed also goes to
the Marmalade voice loop. Every number below is a row in `2026-12-cohere-transcribe-2-tables.md` (accuracy),
`2026-12-cohere-transcribe-2-6a/README.md` (phone), `tools/cohere2/README.md` (export, quants, host speed) or
`tools/cohere2/RUNTIMES.md` (runtimes, GGUF).

## Answers first

- **Recommendation for the app: the Nano, 8-bit, through the app's existing sherpa-onnx path.** It is the
  first engine that is good in all 14 of its languages at Parakeet Ultra's speed on a Pixel 6a. Offer it as a
  user engine and recommend it where it is clearly better than today's pick: **Greek, Arabic, Vietnamese,
  Japanese, Korean, Dutch and French**. Keep Parakeet Ultra for English, Spanish, German, Italian, Portuguese
  and Polish (ties, and Ultra shows live text and is smaller), and Qwen3-ASR for Chinese (Nano is worse). This
  waits on data-curator's verdict and model-ethics-review (data-curator #214, open) and on Max's decision.
- **The 2B is the most accurate engine we have measured, but too heavy for most phones.** On the 6a it decodes
  at 0.6 of real time (4× Ultra's time), waits 16.5 s for the Final after a 27 s utterance, needs 3.3 GB of its
  own memory and a 2.47 GB download. It ran without the low-memory killer stopping it, so it could be an opt-in
  "most accurate" engine for large phones; not a default anywhere. Max's call.
- **Does it beat today's defaults?** The 2B (8-bit) beats today's recommended engine significantly in 14 of 16
  sets and ties the other two (Chinese, LibriSpeech clean). The Nano beats it significantly in 7, ties in 7, and
  is significantly worse in Chinese (CER +1.2) and LibriSpeech other (WER +0.5).
- **What shipping the Nano would cost:** a 568 MB download (Ultra: 402 MB), **no new native code** (one
  sherpa-onnx patch, `0013`, on the libraries we ship), Apache-2.0 notices (NOTICE.md and the licenses screen;
  drafts in `tools/cohere2/PACKAGING.md`), and an upload to a new engines-repo tag (v19, Max's yes). Its own
  memory on the 6a is 1.19 GB against Ultra's 0.97.
- **Quants:** 8-bit is lossless for both models (mean change −0.01 points over 16 sets, no set worse); 4-bit
  costs 0.1–0.2 points on average and is significantly worse in one to two sets. Plain dynamic int8 (ONNX
  Runtime's usual recipe) breaks the encoder; weight-only 8-bit MatMulNBits is the one to use.
- **The 2B's host speed for the voice loop** (Ryzen AI Max+ 395, 8 threads): 12× real time with ONNX Runtime
  8-bit, 25× with transcribe.cpp Q4_K_M; estimated 6–8× (Q8_0) and 8–11× (Q4_K_M) real time on the
  i7-8750H at 6 threads. Details under "Voice loop".

| Language | Pick | Why (one line) |
|---|---|---|
| el | **Nano** (2B on large phones) | WER 8.7 against Canary 1B v2's 27.9 and Ultra's 34.5 |
| ar, vi | **Nano** | WER 5.1 / 6.5 against Nemotron 3.5's 10.6 / 14.9 |
| ja, ko | **Nano** | CER 3.7 / 4.7 against Parakeet ja's 5.4 / Qwen3-ASR's 6.6 |
| nl, fr | **Nano** | WER 6.9 / 6.0 against Canary 1B v2's 8.3 / Ultra's 7.4 (both significant) |
| en es de it pt pl | **Ultra stays** | Nano ties (differences −0.04 to −0.76, none significant); the 2B is 1–3.7 points better |
| zh | **Qwen3-ASR stays** | Nano CER +1.2 (significant); the 2B ties |

## Runtimes

| Runtime | Runs v2? | Licence | Android cost | Verdict |
|---|---|---|---|---|
| **ONNX Runtime 1.28 through sherpa-onnx v1.13.8 + patch 0013** | Yes: our export fits sherpa's existing Cohere (v1) encoder/decoder layout | Apache-2.0 (sherpa), MIT (ORT) | nothing new: a patch on what ships | **Use** |
| transcribe.cpp 0.6.0 (ggml) | Yes (`src/arch/cohere_v2/`) | MIT, whole tree | 5.2 MB stripped arm64 `.so`, system libs only | Second runtime if memory matters: half the Nano's memory |
| CrispASR | Yes | MIT core; optional espeak-ng (GPL) loaded at run time, one submodule's licence unclear | not built | Only with care |
| llama.cpp | PR #34034, not merged | MIT | – | Watch |
| LiteRT-LM | one language baked into each file, no timestamps | Apache-2.0 | Bazel, Dawn | Not a fit today |
| sherpa-onnx upstream | No release supports v2 (issue k2-fsa/sherpa-onnx #4418 open) | – | – | Our patch instead |
| whisper.cpp, NeMo-Speech.cpp, MNN, MLC, ExecuTorch | No | – | – | No |

Patch 0013 (`third_party/patches/sherpa-onnx/`): v2's six-token prompt chosen by the model's `model_type`,
an empty language means auto-detect, a verbatim/clean stream option, the head size read from the decoder's
cache (grouped-query attention), a token budget of 10 a second (v1's 6 cut Greek, which runs at 6.8), special
tokens dropped from the text, and Cohere's own front-end (sherpa's v1 front-end changed the text on 4–5 of 28
clips). Version 1 behaves as before. With it, the patched sherpa-onnx gives the harness's text on 216 of 224
host decodes (the rest are front-end rounding on near-tie clips) and the phone gives the host's text on 110 of
112.

## Accuracy

Method: `tools/asr-bench` with the app's session (Silero VAD, pre-roll, gain), the language set to the test
set's unless noted, verbatim mode, FLEURS seeded subsets (50–200 clips) in all 14 languages plus LibriSpeech
test-clean and test-other (200 each); WER, CER for zh/ja/ko; differences are paired with 95 % bootstrap
intervals. Today's engines were decoded in the same run, except Canary 1B v2 (#117's rows of its shipped files).

**Quant ladder** (tables 1, 1b, 2): mean change against each model's fp32 export over the 16 sets.

| | ONNX 8-bit | ONNX 4-bit | GGUF Q8_0 | GGUF Q4_K_M |
|---|---|---|---|---|
| 2B | −0.01, no set worse | +0.10, fr worse | +0.05, no set worse | −0.00, no set worse |
| Nano | −0.01, no set worse | +0.18, el and vi worse | −0.01, no set worse | +0.07, zh and ls-other worse |

**Against today's recommended engine** (table 4; negative = Cohere better, `*` significant):

| Set | Today | Today's error | 2B 8-bit | Nano 8-bit |
|---|---|---|---|---|
| en | Ultra | 6.16 | 5.13 (−1.03*) | 6.01 (−0.16) |
| fr | Ultra | 7.40 | 4.55 (−2.85*) | 6.01 (−1.39*) |
| pl | Ultra | 8.59 | 4.91 (−3.67*) | 8.15 (−0.43) |
| nl | Canary 1B v2 | 8.25 | 5.10 (−3.15*) | 6.87 (−1.37*) |
| el | Canary 1B v2 | 27.94 | 5.93 (−22.0*) | 8.70 (−19.3*) |
| ar | Nemotron 3.5 | 10.55 | 3.87 (−6.7*) | 5.14 (−5.4*) |
| vi | Nemotron 3.5 | 14.90 | 5.09 (−9.8*) | 6.54 (−8.4*) |
| ja (CER) | Parakeet ja | 5.40 | 2.67 (−2.7*) | 3.74 (−1.7*) |
| ko (CER) | Qwen3-ASR | 6.64 | 4.07 (−2.6*) | 4.68 (−2.0*) |
| zh (CER) | Qwen3-ASR | 9.01 | 8.80 (−0.2) | 10.22 (+1.2*) |
| ls-other | Ultra | 3.59 | 2.72 (−0.87*) | 4.11 (+0.53*) |

es, de, it, pt: the 2B is 1.2–1.7 points better (significant), the Nano 0.04–0.76 better (not significant).
ls-clean: ties. On phones too small for Canary 1B v2, Ultra is the pick for Dutch and Greek: 9.8 and 34.5.
Our absolute numbers are higher than the model card's (normaliser and subsets differ; Ultra moves the same way:
card 4.18, ours 6.16 on English); the per-language shape matches (table 5).

**Language detection survives quantisation** (tables 3, 3b): auto against the language set changed nothing
significantly for fp32, 8-bit and 4-bit of either model, except the Nano 4-bit's English (+0.13), and not one of
1,450 auto texts per engine came out in another language. For a bilingual user this is the real news: one
engine on auto covers all 14 languages without the cross-language damage #180 found for engines set to one
language.

**Word timestamps survive 8-bit** (table 7): word boundaries from the quantised alignment encoders against
PyTorch fp32 on 156 clips: 8-bit within 20 ms for 99.97 % (2B) and 99.72 % (Nano) of 6,800 boundaries, worst 60
and 240 ms; 4-bit 99.66 % and 99.43 %, worst 150 and 400 ms. The app doesn't use timestamps; the files above
don't include the alignment outputs.

## Speed

**Pixel 6a** (Tensor G1; the app's own code in a debug build; 4 threads; medians of two runs; the bench service
runs on cores 0–5, so dictation in front is faster and the ratios hold):

| Engine | Download | Load | RTF ~5 s / ~27 s | End of speech → Final ~5 s / ~27 s | Own memory |
|---|---|---|---|---|---|
| Parakeet Ultra | 402 MB | 4.2 s | 0.16 / 0.14 | 2.3 / 6.5 s | 970 MB |
| Nano 8-bit | 568 MB | 4.6 s | 0.16 / 0.17 | 1.6 / 5.0 s | 1,188 MB |
| 2B 8-bit | 2.47 GB | 17–30 s | 0.63 / 0.58 | 3.8 / 16.5 s | 3,280 MB |

The Cohere engines run without live partials (as Whisper does), so the user sees no text until the Final;
Ultra's Final waits on its in-flight partials, so the latencies aren't strictly comparable. At the Nano's RTF,
live partials would cost what they cost Ultra; that is the first thing to build if it ships. #201 built them and
measured foreground dictation: `2026-12-cohere-partials-6a.md`.

transcribe.cpp on the 6a (through `adb shell`, 4 threads): Nano Q8_0 RTF 0.14 at 665 MB peak, Nano Q4_K_M 0.16 at
481 MB, 2B Q4_K_M 0.69 at 1.49 GB: the same speed as the app's Nano at about half the memory, and the 2B at half
the memory but slower.

**Benchmark CPU** (Ryzen AI Max+ 395, 28 FLEURS clips, 488 s of audio; RTF):

| Model | Runtime and quant | 1 thread | 4 threads | 8 threads | Peak RSS |
|---|---|---|---|---|---|
| 2B | PyTorch fp32 | 0.573 | 0.270 | 0.200 | 13.0 GB |
| 2B | ONNX Runtime fp32 | 0.296 | 0.119 | 0.102 | 8.9 GB |
| 2B | ONNX Runtime 8-bit | 0.214 | 0.081 | 0.071 | 3.5 GB |
| 2B | ONNX Runtime 4-bit | 0.227 | 0.083 | 0.068 | 3.1 GB |
| 2B | transcribe.cpp Q8_0 | 0.377 | 0.114 | 0.083 | 2.4 GB |
| 2B | transcribe.cpp Q4_K_M | 0.167 | 0.057 | 0.040 | 1.6 GB |
| Nano | ONNX Runtime 8-bit | 0.059 | 0.028 | 0.026 | 1.4 GB |
| Nano | transcribe.cpp Q8_0 | 0.094 | 0.031 | 0.026 | 0.7 GB |

## Voice loop (the 2B on a desktop)

1. **Rolling chunks / streaming.** The model is offline: each decode encodes the whole utterance. Encoder time
   grows linearly with length (2B 8-bit, ONNX Runtime, 8 threads: 70 ms for 1 s, 184 ms for 5 s, 338 ms for
   10 s, 676 ms for 20 s, 1,031 ms for 30 s), so re-encoding the growing audio every ~1 s keeps up only for the
   first ~10 s of a turn on the 2B (about 30 s on the Nano). The latency after the turn ends is one encode of
   the whole turn plus ~8 ms per output token: about 0.6 s for a 10 s turn (~30 tokens) on the benchmark CPU,
   roughly 1.5–2× that on the i7-8750H. Decoding chunk by chunk and joining the texts would bound it, at the usual cost
   of words split at chunk edges; this was not measured.
2. **Disfluencies** (table 6). Verbatim mode (the default) keeps fillers: on DisfluencySpeech the 2B writes 2.46
   per 100 words against the reference's 2.44 (Parakeet Ultra 2.26). Clean mode drops 83 % of the filled pauses
   but only 27 % of false starts and repeats (Bark 3.0 Clean: 99 % and 81 %). On AMI the 2B's verbatim WER is
   8.3 against Ultra's 11.3.
3. **Runtime and Vulkan.** transcribe.cpp: a C library, CLI and Python wheels, no Docker, and a Vulkan backend
   for this architecture (its authors measured 9.7× real time on Vulkan against 5.6× on CPU on a Ryzen 4750U);
   speech.cpp also has Vulkan; ONNX Runtime has none. No GPU work was run here; the i7-8750H machine's GTX 1060
   with NVIDIA's Vulkan driver is the thing to try first.
4. **Benchmark CPU against the i7-8750H** (estimate; nothing was run on it): from an AVX2-only build of
   transcribe.cpp on the benchmark CPU, encoder time scaled by the clock ratio (×1.25–1.62) and decoder time by
   ×1.25–2.0 (it is limited by DDR4-2666 bandwidth): 2B Q8_0 1.4–1.8× real time at 1 thread, 4.4–5.9× at 4,
   5.9–7.9× at 6; Q4_K_M 2.0–2.6×, 5.9–8× and 8–11×. The fp16 2B (12.6 GB) won't fit beside the rest of that
   machine's load; use Q8_0 (2.4 GB) or Q4_K_M (1.6 GB). The 2B's measured benchmark-CPU numbers are in the
   speed table above.

## Clean mode in the app? (#205)

The app runs the Nano verbatim. Would clean mode (`transcript_mode` "clean", patch 0013) be the better choice when
Settings → Text cleanup → Remove filler words is on? Rerun on the same machine (Nano 8-bit, 8 threads, language
set), DisfluencySpeech and AMI as in table 6, plus FLEURS read speech in three of its languages:

| Set | Verbatim | Verbatim + the app's filler rule | Clean |
|---|---|---|---|
| DisfluencySpeech, WER against the cleaned reference (C) | 16.50 | 13.90 | 9.28 |
| DisfluencySpeech, filled pauses / discourse markers / false starts dropped | 1 % / 0 % / 3 % | 83 % / 0 % / 5 % | 83 % / 66 % / 28 % |
| DisfluencySpeech, content words dropped | 0.6 % | 0.7 % | 0.9 % |
| AMI headset, WER without fillers (references keep repeats) | 9.35 | | 10.83 |
| FLEURS pl / de / es, WER (100 / 50 / 50 clips) | 8.15 / 4.70 / 2.85 | | 7.99 / 4.70 / 2.85 |

- In English, clean mode gives cleaner text than the app's rule (9.28 against 13.90 on the cleaned reference) at a
  small cost in real words (0.9 % dropped against 0.7 %). It also drops two thirds of "you know" and "I mean" and
  a quarter of false starts and repeats, which "Remove filler words" doesn't promise.
- On fluent read speech in Polish, German and Spanish it changes almost nothing (3 of 200 texts, all for the
  better), so it doesn't eat words there. We have no disfluent speech in those languages, so what it removes
  there is unmeasured.
- Built in #209 (below): clean mode is the app's default for the Cohere engines.

Reproduce: `python -m asrbench.run --work .. --results results-205 --threads 8 --engine cohere-transcribe-2-nano
[--transcript-mode clean] disfl ami-ihm fleurs-pl fleurs-de fleurs-es`, then `asrbench.disfluency score` and
`fillers --set ami-ihm`, and `asrbench.paired --base '' --variants @clean` on the FLEURS sets.

## Clean mode by default (#209)

Max (2026-12-18): keep cleanup on wherever an engine has it. Since #209 every Cohere decode, Finals and live
partials alike, runs in clean mode. It runs verbatim only when the user has turned Settings → Text cleanup →
Remove filler words off while the text cleanup works in English, the one language that switch applies to (it is
greyed out for the others). Changing the switch reloads a Cohere engine and no other
(`SpeechPrefs.cohereVerbatimFor`).

Safety check on fluent read speech in six more of the Nano's languages, plus English (same CPU, Nano 8-bit,
8 threads, language set, the first 50 FLEURS clips of each). "Lost / won" counts the reference words (characters
for ja/zh/ko) that verbatim got right and clean doesn't, and the other way round. Read speech has nothing to
clean, so a loss there would be real words dropped:

| Set | Verbatim | Clean | Difference (95 %) | Texts changed | Lost / won (of) | Runaways |
|---|---|---|---|---|---|---|
| FLEURS zh, CER | 7.33 | 7.27 | −0.06 (−0.17 … 0.00) | 1 | 0 / 1 (1,747) | 0 → 0 |
| FLEURS ja, CER | 3.45 | 3.45 | 0.00 | 0 | 0 / 0 (2,375) | 0 → 0 |
| FLEURS ko, CER | 5.42 | 5.42 | 0.00 | 0 | 0 / 0 (2,603) | 0 → 0 |
| FLEURS ar, WER | 4.63 | 4.63 | 0.00 | 0 | 0 / 0 (863) | 0 → 0 |
| FLEURS fr, WER | 6.01 | 6.09 | +0.08 (0.00 … +0.23) | 1 | 1 / 0 (1,298) | 0 → 0 |
| FLEURS el, WER | 7.95 | 7.95 | 0.00 | 0 | 0 / 0 (1,119) | 0 → 0 |
| FLEURS en, WER | 3.91 | 4.08 | +0.17 (0.00 … +0.55) | 1 | 2 / 0 (1,151) | 0 → 0 |

- Three texts of 350 changed. French: "mais les anciennes versions" became "et les anciennes versions" (a
  conjunction swapped, not dropped). English: "Xi'an" became "Xion". Chinese: one character fixed. No words went
  missing in any language.
- No runaways and no empty texts either way. On the noise and short-noise sets (27 clips of silence, noise and
  clicks), both modes wrote nothing at all, so clean mode adds no phrases in silence.
- DisfluencySpeech reproduces #205's numbers (verbatim 16.50, verbatim + the app's rule 13.90, clean 9.28 against
  the cleaned reference). The app's filler rule after clean mode: clean leaves 4 of its filler words (of 134), and
  the rule changes 2 texts of 250, both "Uh huh." at the start, which loses its "Uh" (9.36 against the cleaned
  reference). Verbatim writes the same "Uh huh." there, so that comes from the rule, not from clean mode. The rule
  doesn't run on the other languages.
- Still unmeasured: what clean mode removes from disfluent speech outside English (no such test set).

Reproduce: `python -m asrbench.run --work .. --results results-209 --threads 8 --engine cohere-transcribe-2-nano
[--transcript-mode clean] --limit 50 fleurs-zh fleurs-ja fleurs-ko fleurs-ar fleurs-fr fleurs-el fleurs-en`, the
same without `--limit` on `disfl noise noise-short`, then `python -m asrbench.report_209 --work .. --results
results-209 --engine cohere-transcribe-2-nano <sets>` and `asrbench.disfluency score`.

## Not done or not verified

- Vetting: data-curator #214 (record update and model-ethics-review) has no answer yet. Nothing ships before it.
- No chunked decode for long turns. (Live partials came in #201: `2026-12-cohere-partials-6a.md`.)
- The 2B 4-bit file set wasn't run on the phone (the 8-bit never hit the low-memory killer).
- Phone runs were on USB power, plugged in but not charging (74 → 73 %).
- The i7-8750H numbers are estimates.

## Reproduce

Export and quants: `tools/cohere2/README.md`. GGUFs and runtime survey: `tools/cohere2/RUNTIMES.md`,
`tools/cohere2/ggml/`. Accuracy: `tools/asr-bench/run_199.sh`, then `python -m asrbench.report_199`. Phone:
`2026-12-cohere-transcribe-2-6a/README.md`. Packaging draft: `tools/cohere2/PACKAGING.md`.
