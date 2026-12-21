# Model Ethics Review: Meta Omnilingual ASR 300M CTC v2 (int8, k2-fsa's sherpa-onnx export)

Reviewed 2026-11-14 by claude-code (Opus 5.5), per the `model-ethics-review` skill, for #180 (stage 1: a debug
engine and measurements). Scope: `sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-v2-int8-2026-02-05.tar.bz2`
from sherpa-onnx's `asr-models` GitHub release (`model.int8.onnx` + `tokens.txt`), run on-device to transcribe the
user's own dictation. A recognition model: it writes text and can't imitate a voice. Our model-vetting record
(verdict **usable-with-conditions**, 2026-11-12) is binding; this review adds what that record didn't cover.
Measurements: `docs/benchmarks/2026-11-omnilingual-engine.md`.

## Verdict first

**PASS for a recognition model. Provenance PARTIAL.**

- **Bar #1 (no piracy): no evidence of pirated, paywalled or non-public speech in its training data.** The named
  sources are open speech corpora, licensed commercial packs (IARPA Babel) and recordings Meta paid local
  partners and speakers for. The largest blocks (an "internal" set of publicly available recordings, and the
  unlabelled pre-training audio) aren't itemised: a minor demerit for a recognition model (Max, 2026-09-25 and
  2026-11-11: STT provenance is a note, not a gate).
- **Bar #2 (impersonation): N/A.** Audio in, text out.
- **Bar #3 (recognition models: judge acquisition): passes**, with the opacity above.
- **Licence: Apache-2.0** for weights and code (Meta), Apache-2.0 for k2-fsa's export script. No riders, no use
  policy, no NC, no GPL/LGPL in what we'd ship. `kenlm` (LGPL) is a dependency of Meta's Python package only; the
  ONNX export doesn't need or contain it.
- **One fact that matters for the numbers, not the ethics:** FLEURS's train split is in its training data (paper
  §3.3, "FLEURS-102" in the AllASR mix), so its FLEURS test scores are in-domain. The benchmark checks it on SVQ.

## License

- Weights and code: Apache-2.0. Repo `LICENSE` at `81f51e2` is the short Apache notice ("Copyright 2025 (c) Meta
  Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0"), README: "Omnilingual ASR code
  and models are released under the Apache 2.0" (https://github.com/facebookresearch/omnilingual-asr). HF cards
  `license: apache-2.0`. The released corpus is CC-BY-4.0 (an earlier CC-BY-NC file in the repo was fixed within a
  day: https://github.com/facebookresearch/omnilingual-asr/issues/13).
- The export: k2-fsa's workflow copies Meta's `LICENSE` and `README.md` into every tarball
  (https://github.com/k2-fsa/sherpa-onnx/blob/master/.github/workflows/export-omnilingual-asr-to-onnx.yaml); the
  v2 int8 tarball's first members are `LICENSE` (581 B, Meta's notice), four test WAVs and `model.int8.onnx`
  (365,841,453 B). Export script: "Copyright 2025 Xiaomi Corp.", Apache-2.0
  (https://github.com/k2-fsa/sherpa-onnx/blob/master/scripts/omnilingual-asr/export-onnx.py).
- **Changes from Meta's checkpoint** (Apache §4(b) asks redistributed modified files to say so): PyTorch → ONNX
  (opset 14), ONNX metadata replaced, dynamic int8 quantisation of the MatMuls (QUInt8). Ship only
  `model.int8.onnx`, `tokens.txt` and `LICENSE`; the four test WAVs' source is undocumented (UNVERIFIED), so they
  stay out.

## Provenance: PARTIAL

From the paper (arXiv 2511.09690, §3.3 and Table 3: https://arxiv.org/html/2511.09690):

- **Named open corpora:** ALFFA, LibriSpeech, van Niekerk et al. 2017, Kjartansson 2018 / Sodimana 2018 / He
  2020, CSS10, FOSD, Zeroth Korean, Burmese Speech Corpus, Common Voice v22, VoxPopuli, VoxLingua-107, RuLS, Kokoro
  Speech Dataset, MLS, Samrómur, Kazakh Speech Corpus, iMaSC, ParlaSpeech-HR, NPSC, FLEURS, NaijaVoices. MMS's
  labelled data (readings of publicly available religious texts, https://arxiv.org/abs/2305.13516) is in it too.
- **Licensed and commissioned:** "a number of commercially-available licensed datasets including the 17 language
  packs from the IARPA Babel program"; Meta-funded collections (African Next Voices, Mozilla's Open Multilingual
  Speech Fund, Lanfrica/NaijaVoices) and the commissioned Omnilingual ASR Corpus, recorded by "local
  organizations that recruited and compensated native speakers"
  (https://ai.meta.com/blog/omnilingual-asr-advancing-automatic-speech-recognition/), released CC-BY-4.0.
- **Not itemised:** "an internal dataset of publicly available speech recordings paired with transcriptions"
  (the largest labelled row, "LTPP, internal & licensed", 150,100 h) and the pre-training audio, "a large-scale
  internal collection of unlabeled speech" (3.84M h in 1,239 languages plus 460K h unlabelled). Table 3's rows
  sum to 177,700 h against a stated 120,710 h total; issue #82 asks about it and has no answer from Meta
  (https://github.com/facebookresearch/omnilingual-asr/issues/82).
- Nothing in the paper, cards, blog or issues points to YouTube scraping, paywalled services or pirated media.

## Posture

Recognition only, 1,600+ languages, Meta's framing is access for under-served languages. The demos are a
language globe (https://aidemos.atmeta.com/omnilingualasr) and an upload-your-own transcription Space
(https://huggingface.co/spaces/facebook/omniasr-transcriptions); neither showcases anything about anyone's voice.

## Org track record

- Meta's LLaMA training used Books3/LibGen; in *Kadrey v. Meta* the court ruled for Meta on fair use
  (2025-06-25) and left the torrent-distribution claim open (https://www.bakerlaw.com/kadrey-v-meta/). That is the
  canonical case of Max's piracy redline in the maintainer's training-ethics notes ("hard disqualification unless
  the lab settles and repents"), but it concerns Meta's **text** models. Nothing found ties it to this speech
  data, and Max has since ruled STT provenance a note, not a gate (2026-11-11). Max chose this model
  (2026-11-13) knowing it is Meta's; recorded here so the org note isn't lost.
- Predecessor MMS (2023) was CC-BY-NC; Omnilingual's Apache-2.0 is a step to a more open licence, and it reuses
  MMS's labelled data.

## Feasibility (secondary)

sherpa-onnx's vendored build already compiles the Omnilingual CTC model and JNI (no native change); the app adds a
family and one config branch. Numbers in the benchmark doc.

## What stage 2 needs (shipping it to users)

- **NOTICE.md entry**, e.g.:

  > Omnilingual ASR 300M CTC v2, Copyright (c) Meta Platforms, Inc. and affiliates, licensed under the Apache
  > License 2.0 (https://github.com/facebookresearch/omnilingual-asr). The int8 ONNX export is by k2-fsa
  > (sherpa-onnx, Apache-2.0), converted from Meta's checkpoint: ONNX conversion and int8 quantisation of the
  > matrix multiplications.

- **In-app licenses screen** (`LicenseCatalog`): the same component, Apache-2.0 full text (already in the
  catalog for other components), the upstream name "Omnilingual ASR 300M CTC v2 (int8, sherpa-onnx)".
- **Hosting:** re-host `model.int8.onnx` and `tokens.txt` byte for byte on the engines repo (D5) next to Meta's
  `LICENSE`, under a new tag; the release notes say what changed from Meta's checkpoint (the conversion above).
- **Privacy note:** none new. It runs on-device like every engine; audio never leaves the phone. The engine card
  should say it has no language setting and writes lower case without punctuation (UI copy is stage 2).
- **This review:** no change needed for stage 2 unless the files change (a different export or quantisation
  needs a re-check of the export's licence and the change notice).

## Stage 2: shipped as a user engine (#184, 2026-11-14)

Nothing in the verdict changes. What ships: `model.int8.onnx` and `tokens.txt`, extracted from the
tarball above and re-hosted byte for byte on our engines repo (release `v17`, D5), with Meta's
`LICENSE` notice beside them; the four test recordings stay out. Offered (Max's A1) for Malayalam,
Nepali, Punjabi, Assamese, Sindhi, Amharic, Georgian, Burmese and Khmer, which no other engine
writes, and Gujarati, Kannada, Tamil and Telugu, where it beats Whisper turbo also on SVQ, outside its
FLEURS training data. NOTICE.md and the licences screen carry Meta's copyright line and k2-fsa's
conversion as the change (Apache §4(b)).
