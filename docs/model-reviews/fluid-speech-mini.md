# Model Ethics Review: FluidVoice Fluid Speech Mini

Reviewed 2026-10-23 by claude-code (Opus 5.5), per the `model-ethics-review` and `copyright-licensing` skills, for
issue #107. Fluid Speech Mini is a low-bit, distilled encoder trained by FluidVoice on top of NVIDIA's
parakeet-tdt-0.6b-v3 and Moondream's Parakeet Ultra, with Ultra's decoder and joint network unchanged. Ultra is reviewed
in [`parakeet-ultra.md`](parakeet-ultra.md) and the NVIDIA base in [`parakeet-tdt-0.6b-v3.md`](parakeet-tdt-0.6b-v3.md);
neither is repeated here. Scope: **our own re-packaging of FluidVoice's ONNX files** (graph surgery to fit sherpa-onnx's
encoder/decoder/joiner interfaces, weights unchanged), used only to transcribe the user's own English dictation
on-device, possibly re-hosted on `maxwhipw/marmalade-stt-engines` with NOTICE credit as Ultra is. We would not use
FluidVoice's app, its `transcribe.py`, its Core ML or GGUF builds, or its FluidAudio fork.

## Verdict first

**PASS against Max's bar, with a minor demerit for undisclosed training data. The developer's record is clean; the
only notes are small (a default-on analytics setting in its app, one wrong claim about Ultra's precision).**

- **Bar #1 (no piracy): no evidence of pirated or paywalled data, but no corpus is named.** FluidVoice describes the
  *method* (a noise-robust teacher, then a 3-bit student distilled from it, "the teacher heard the clean recording
  while the student heard the same clip with noise, reverberation or a second speaker mixed in") but not the clips,
  the noise sources or the hours (https://fluidvoice.com/labs/fluid-speech-mini). Under bar #3 that is a minor demerit,
  stacked on Ultra's own undisclosed post-training.
- **Benchmark honesty: plausible, unverifiable.** The headline background-speech test, Google SVQ, has **no train
  split**; Google releases it whole as an evaluation set. Training on it would contaminate the headline. Nothing
  suggests FluidVoice did: its recipe mixes in a second speaker synthetically. VoxPopuli shows the same large drop
  as Underdog Bark (1.76 % against Ultra's 3.16 %), which fits fine-tuning on VoxPopuli's CC0 train split. Neither
  point can be checked without a data disclosure.
- **Bar #2 (impersonation): N/A.** ASR outputs text.
- **License: CC-BY-4.0**, consistent with Ultra and v3. The NOTICE names both upstreams, links them, says which parts
  are Ultra's, and gives a credit line. No GPL/LGPL in the weights. FluidVoice's macOS **app** is GPL-3.0, a separate
  codebase we must not copy from; it has no bearing on the weights.

**Blocking issues:** none. Our own held-out test (FLEURS, our TTS clips, and SVQ, which is open; see below) is the
check on the numbers.

## Artifact under review

https://huggingface.co/FluidVoice-Labs/fluid-speech-mini-onnx at commit `fc592620325027419883cf272e70588d8a788c0a`
(2026-10-13, "Fluid Speech Mini", by `ALTICDEV`; the repo's only commit). Sizes and sha256 from the HF tree API.

| File | Bytes | sha256 |
|---|---|---|
| `encoder.onnx` | 426,102 | `f8b3a45e71a33b44179a21ef6d6474779747846c4b01c9fd690abcebb88bea86` |
| `encoder.onnx.data` | 253,429,760 | `f865c582bec1bd57aa7f2242f3739f38987b7bf471fee4dca7d5c2714eec0747` |
| `frontend.onnx` | 8,697,130 | `cdbea06631920f25f6183e1389129e9c37106a766c6e130b7f0389b9531b43b7` |
| `decoder.onnx` | 24,461,296 | `9ac7e6c22952c242d56df0992ba19489a05b87a8ed37e23798469b9316099af8` |
| `joint.onnx` | 11,840,320 | `2e704908834b9f8cc7db88757b8966bac266e19bc00a527c46e9950281205253` |
| `mel_filters.npy` | 131,712 | `ce607f7ae1ce68fd01c02e1177fb1d11ee209c6176d35e47011917ca7d9cd4f2` |
| `tokenizer.json`, `config.json`, `LICENSE`, `NOTICE`, `README.md`, `transcribe.py` | 1,159,959 / 508 / 18,657 / 507 / 4,630 / 13,137 | git blobs (not LFS) |

- **Layout:** `frontend.onnx` is the encoder's convolutional subsampling front end, split out ("+ frontend.onnx when
  the conv front end is split out", `transcribe.py` docstring), not a mel extractor. `encoder.onnx` holds the 24
  conformer layers with weights packed at 2 and 4 bits (ONNX Runtime `MatMulNBits`, per the card).
- **The decoder and joint are Ultra's, bit for bit.** I compared `decoder.onnx` and `joint.onnx` initializers with
  Ultra's `model.safetensors` (commit `73175eb7`, range reads): `decoder.embedding.weight`, both LSTM layers' input and
  hidden weights, `decoder.decoder_projector.weight`, `encoder_projector.weight` (the joint's encoder projection),
  `joint.head.weight` and `joint.head.bias` are all identical. This confirms the card's "The decoder and joint network
  are Parakeet Ultra's". Only the encoder is FluidVoice's work.
- **The ONNX weights are a further fine-tune of the Core ML model**, "so that every packed row stores exactly in this
  format". The card reports 4.53 % (ONNX) against 4.54 % (Core ML) on eight English sets, and identical transcripts to
  the reference PyTorch model on all 5,559 LibriSpeech test utterances.
- **Siblings, not used:** `fluid-speech-mini-gguf` at `490bcd5de891f5efd0e732434dfb0a4b0899aead`
  (`fluid-speech-mini-q2k-q4k.gguf`, 347,357,184 B, sha256
  `f0796bf40274cc49d3db58563c23cd024b52ca7e2ae4749ccf27af85841726b5`); `fluid-speech-mini-coreml` at
  `d81c3160dfe5a5e1f8f7267164a07d30617a3a1a` (the "native" 253 MB, about 3-bit build). The Core ML NOTICE also credits
  FluidInference's Parakeet v3 Core ML preprocessor (CC BY 4.0); the ONNX build does not contain it.
- **Our use:** rewire the graphs to sherpa-onnx's NeMo transducer interfaces (merge front end and encoder, match input
  and output names and shapes) without changing any weight. Under CC-BY that is still a modification to indicate.

## License

- **Card:** metadata `license: cc-by-4.0`, `base_model: [nvidia/parakeet-tdt-0.6b-v3, moondream/parakeet-ultra]`.
  Prose: "CC BY 4.0. If you use the model, please credit it as **Fluid Speech Mini by FluidVoice**. Built on NVIDIA
  Parakeet TDT 0.6B v3 and Moondream Parakeet Ultra, both CC BY 4.0." The labs page repeats this.
- **`NOTICE`:** "Fluid Speech Mini / Copyright (c) 2026 FluidVoice. Licensed under CC BY 4.0 (see LICENSE)", then both
  upstreams with links, licence and owner ("NVIDIA Corporation", "Moondream"), "The decoder and joint network are
  Parakeet Ultra's", and: `Attribution for use: "Fluid Speech Mini by FluidVoice. Built on NVIDIA Parakeet TDT 0.6B v3
  and Moondream Parakeet Ultra."`
- **`LICENSE`** is the unmodified CC BY 4.0 legal code (18,657 B, the same bytes as Conway's copy, which matches
  https://creativecommons.org/licenses/by/4.0/legalcode.txt).
- **Attribution chain: complete**, and better than its upstreams': FluidVoice states its own copyright, says which
  parts it did not change, and supplies a ready credit line. CC-BY has no share-alike, so its choice of CC-BY for its
  encoder is the clean case.
- **The app's licence does not reach the weights.** The FluidVoice macOS app (https://github.com/altic-dev/FluidVoice,
  12.4k stars) is GPL-3.0 "from 2026-02-23 onward", Apache-2.0 before that (README "License"). The weights are published
  separately on Hugging Face under CC-BY-4.0. We would use only the weights and our own conversion code. **Guardrail:**
  never copy code from the FluidVoice app repo or from `altic-dev`'s GPL projects (FluidVoice, FluidFold). The HF repo's
  `transcribe.py` has no licence header and sits under the repo's CC-BY tag; we don't need it.
- **If we host the re-packaged files publicly** (CC-BY §3(a)), we must:
  - use FluidVoice's credit line, and credit **NVIDIA** and **Moondream** with links;
  - keep FluidVoice's copyright notice;
  - name CC BY 4.0 and link its text;
  - say the files are modified and how: graphs rewired for sherpa-onnx, weights unchanged;
  - keep the disclaimer; add no restricting terms.

## Provenance / training data: **inherits v3 + Ultra's OPAQUE layer, plus an OPAQUE-method-disclosed layer**

- **Method disclosed, data not.** From https://fluidvoice.com/labs/fluid-speech-mini ("How we built it"):
  - a full-size teacher trained "for noisy rooms" from v3 and Ultra (4.38 % on the eight sets);
  - the student distilled from it, with clean audio to the teacher and the same clip plus "noise, reverberation or a
    second speaker mixed in" to the student;
  - the student trained at about 3 bits throughout ("there was never a full-size version to round down");
  - "The whole recipe trains on a single RTX 5090."

  No dataset, noise corpus, speech source for the second voice, or hours are named anywhere: not in the three cards,
  the labs page, or the app's GitHub repo.
- **Nobody has asked.** All three HF repos have zero discussions. A search of the app's GitHub issues for "training
  data" and "dataset" finds nothing about the model (2026-10-23). Moondream has not answered the same question about
  Ultra (https://huggingface.co/moondream/parakeet-ultra/discussions/3, open since 2026-10-21).
- **The numbers** (FluidVoice's own runs of the Open ASR Leaderboard code on eight English sets, "not entries on the
  public board"): Fluid Speech Mini 4.54 % average against Ultra 4.56 % and v3 4.86 %. Set by set, Mini against Ultra:
  AMI 8.34 / 8.39, Earnings-22 6.29 / 5.68, GigaSpeech 7.67 / 7.64, LibriSpeech 1.45 / 1.41 and 3.25 / 2.99, SPGISpeech
  3.56 / 3.35, Monsoon 3.96 / 3.84, **VoxPopuli 1.76 / 3.16**.
  - **VoxPopuli is the only set where Mini clearly beats Ultra**, and by a lot. Underdog Bark 3.0 shows the same jump
    (1.70 %). Fine-tuning on VoxPopuli's CC0 English train split would explain it and is legitimate. Test leakage is
    **UNVERIFIED** either way.
  - Everywhere else Mini is level with Ultra or slightly worse (Earnings-22 is worse), which is what a compressed
    student of Ultra should look like. No other anomaly.
- **SVQ, the background-speech headline** (10.9 % against v3's 20.4 %): see the next section. Training on SVQ would
  break the headline because SVQ has no train split. The recipe describes synthetic mixing instead, so there is no sign
  of it, but this is **UNVERIFIED**.
- **Piracy check (bar #1):** no evidence of pirated or paywalled content. With nothing named there is nothing specific
  to check.

## Google SVQ (for our own testing)

- **Open, no account needed.** https://huggingface.co/datasets/google/svq, commit
  `74f17ec92f0654860c160029d3542199626f63ef` (2026-09-24), `gated: false`, licence **CC-BY-4.0**. Cite the MSEB paper
  (Heigold et al., NeurIPS 2025 Datasets and Benchmarks).
- **What it is:** "Simple Voice Questions", short spoken questions from about 700 speakers in 26 locales and 17
  languages, recorded on their own phones in four conditions: clean, background speech ("audio from sources like
  podcasts, talk radio, or YouTube plays on a separate device"), traffic noise and media noise. The question text comes
  from the validation and test sets of XTREME-UP (TyDi QA, XOR QA).
- **No splits:** "released in its entirety as an undivided evaluation set." Fine for us, since we only evaluate.
- **English background-speech files** (Parquet, 16 kHz audio plus text), per locale `en_au`, `en_gb`, `en_in`, `en_ph`,
  `en_us`, in two versions, `1.0.0/audio/` and `2.0.0/`. For example
  https://huggingface.co/datasets/google/svq/resolve/74f17ec92f0654860c160029d3542199626f63ef/2.0.0/utts_en_us_background_speech.parquet
  (199,512,897 B). The five 2.0.0 files total about 0.93 GB. Which version FluidVoice used is not stated, and neither
  is how its "28,004 phone recordings" figure was counted.

## Posture: **N/A for impersonation**

ASR only; text out. The labs page frames the model around privacy ("There is no server to send audio to, no account
to attach it to"). Training it to ignore a second voice is a dictation feature, not surveillance. Our use is the
benign case.

## Org record

- **Who:** FluidVoice is the dictation app and model brand of **ALTIC**, a small independent macOS developer
  (https://altic.dev: FluidVoice, an MCP server, Pilot, PeekX). GitHub `altic-dev` (created 2025-08-05; Twitter
  `@FluidVoiceApp`); HF org `FluidVoice-Labs` (1 member, `ALTICDEV`, who also belongs to an `altic-dev` HF org). No
  person, company registration or location is named. **It is the same FluidVoice as the open-source macOS app**: the card
  links fluidvoice.com and `@FluidVoiceApp`, the Core ML card points to `altic-dev/FluidAudio`, and fluidvoice.com says
  "On Mac, Fluid Speech Mini handles transcription".
- **The app:** free, 350,000+ downloads claimed, GPL-3.0 since 2026-02-23 (Apache-2.0 before). Its text-cleanup model
  Fluid-1 is closed ("a separate, privately maintained local AI runtime", app README).
  - **Telemetry:** the README discloses one anonymous daily activity signal, uploaded weekly with no off switch, and
    detailed anonymous analytics on by default with an opt-out. A competitor's review criticises both the default and
    the closed Fluid-1 (https://www.getvoibe.com/resources/is-fluidvoice-safe/; a rival product, so read with that in
    mind).
  - None of this touches the weights. We run them without the app, and nothing phones home.
- **Accuracy of its own claims:** mostly careful. It reports where it loses (traffic noise, Earnings-22), says the numbers
  are self-run, and calls rival models "impressive engineering". One error: the labs page says "Parakeet Ultra's 1.26 GB
  file stores its weights at 32 bits"; our Ultra review read the header and found fp16 weight matrices.
- **Other models:** `FluidVoice-Labs/Qwen3.5-9B-4bit` (Apache-2.0, Qwen base credited) and `ALTICDEV/FLUID-1`.
- **Controversy:** none found about its data or conduct. The one public incident is someone else's: an impersonator site,
  fluidvoice.org, that FluidVoice warns against on its site and README (https://x.com/FluidVoiceApp/status/2109730415821115731).
  Web search on 2026-10-23, not exhaustive.
- **Moondream and NVIDIA (upstream):** as in the Ultra and v3 reviews.

## Feasibility (secondary)

Checked in #107 (`tools/fluid/wrap.py`, `docs/benchmarks/2026-10-bark-fluid.md`). The decoder and joint are Ultra's, so
the sherpa side matches what we already run; the wrapping merges `frontend.onnx` into the encoder and adapts the input
and output names and shapes, weights unchanged. ONNX Runtime 1.28 (the app's) runs `MatMulNBits` at 2 and 4 bits on x86
and arm64, but FluidVoice's float per-row zero points keep every layer off MLAS's packed kernels: each call dequantizes
the weight matrix to fp32 first. The vocabulary is byte-identical to v3's `tokens.txt`. Mini is about 300 MB against
our int8 Ultra's 670 MB (`SttEngineCatalog`), which is why it is interesting.

## Working demo

No hosted demo. FluidVoice's Mac app (and an iPhone TestFlight) runs it. Our own host benchmark is the check.

## Verdict

| Axis | Grade | Basis |
|---|---|---|
| License | **CC-BY-4.0, pass** | Tag, NOTICE, card and labs page agree; full chain with a ready credit line; app GPL is separate |
| Provenance | **v3 grade + Ultra's OPAQUE layer + FluidVoice's layer (method disclosed, data not)** | No corpus named; VoxPopuli gain plausible from its CC0 train split; SVQ has no train split |
| Posture | **N/A** | ASR, text only |
| Org record | **FluidVoice/ALTIC neutral-positive** (default-on app analytics, one wrong claim about Ultra); Moondream neutral; NVIDIA grey | No controversy about data or conduct |
| **Verdict vs Max's bar** | **PASS (minor undisclosed-data demerit)** | Bar #1: no evidence of piracy. Bar #2: N/A |

## NOTICE entry (draft, only if the model is ever offered)

```
Fluid Speech Mini
Fluid Speech Mini by FluidVoice. Built on NVIDIA Parakeet TDT 0.6B v3 and Moondream Parakeet Ultra.
Copyright (c) 2026 FluidVoice. https://huggingface.co/FluidVoice-Labs/fluid-speech-mini-onnx (commit fc592620).
Built on NVIDIA's parakeet-tdt-0.6b-v3, https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3, and Moondream's
Parakeet Ultra, https://huggingface.co/moondream/parakeet-ultra; the decoder and joint network are Parakeet Ultra's.
License: Creative Commons Attribution 4.0 International (CC BY 4.0),
https://creativecommons.org/licenses/by/4.0/legalcode
Modified: Marmalade rewired FluidVoice's ONNX graphs to sherpa-onnx's interfaces (front end merged into the encoder,
inputs and outputs renamed and reshaped) and re-stored the encoder's weights for ONNX Runtime's fast kernels (each
layer's zero point as a separate term, the 2-bit layers in 4-bit form). The weight values are unchanged.
Provided as-is, without warranties; see Section 5 of the license.
```

## Evidence log

All fetched 2026-10-23 with User-Agent `marmalade-research-bot`; no logins, nothing gated.

- https://huggingface.co/api/models/FluidVoice-Labs/fluid-speech-mini-onnx?blobs=true — commit, sizes, sha256 above;
  not gated; created 2026-10-13; 0 discussions.
- …/resolve/fc592620…/README.md, NOTICE, LICENSE, config.json, transcribe.py — licence, credit line, "decoder and joint
  network are Parakeet Ultra's", ONNX-is-a-port note, numbers, SVQ description; `transcribe.py` has no licence header.
- …/decoder.onnx and …/joint.onnx (36 MB, downloaded) compared with Ultra's `model.safetensors` header and tensors
  (range reads, commit `73175eb7`) — all decoder, joint and encoder-projection weights identical.
- https://huggingface.co/FluidVoice-Labs/fluid-speech-mini-coreml (`d81c3160`) and -gguf (`490bcd5d`) — same card text;
  Core ML NOTICE adds FluidInference's preprocessor; Core ML card points to `altic-dev/FluidAudio`.
- https://fluidvoice.com/labs/fluid-speech-mini — "How we built it" (method, no data), eight-set table including Ultra
  and v3 VoxPopuli, SVQ figures, the "32 bits" claim about Ultra, credit line.
- https://fluidvoice.com and https://fluidvoice.com/labs — the app uses Fluid Speech Mini on Mac; GPLv3; impersonator
  warning.
- https://github.com/altic-dev/FluidVoice (API and README) — GPL-3.0 since 2026-02-23, Apache-2.0 before; Fluid-1
  closed; analytics section; `@FluidVoiceApp`.
- https://api.github.com/search/issues?q=repo:altic-dev/FluidVoice+… — no issues about the model's training data.
- https://api.github.com/users/altic-dev and https://altic.dev — ALTIC's profile and product list.
- https://huggingface.co/api/users/ALTICDEV/overview — sole uploader; member of `altic-dev` and `FluidVoice-Labs`.
- https://huggingface.co/datasets/google/svq (`74f17ec9`) — CC-BY-4.0, ungated, no splits, collection method, English
  background-speech files and sizes.
- https://www.getvoibe.com/resources/is-fluidvoice-safe/ — competitor's critique of analytics defaults and closed
  Fluid-1.
- https://huggingface.co/moondream/parakeet-ultra/discussions/3 — training-data question to Moondream, unanswered.
