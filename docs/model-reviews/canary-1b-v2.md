# Model Ethics Review: NVIDIA Canary 1B v2

Reviewed 2026-10-23 by claude-code (Opus 5.5), per the `model-ethics-review` and `copyright-licensing` skills, for
issue #109. Canary 1B v2 and Parakeet TDT 0.6B v3 come from the same NVIDIA tech report, and v3 was trained on the
ASR subset of Canary 1B v2's training set. So the Granary analysis, the NeMo ASR Set 3.0 corpus table and NVIDIA's
org record are in [`parakeet-tdt-0.6b-v3.md`](parakeet-tdt-0.6b-v3.md) and are not repeated here. This review covers
what Canary 1B v2 adds. Scope: int8 ONNX files **we would build ourselves** with `tools/canary-1b-v2/export.py`
(k2-fsa publishes no export), used only to transcribe the user's own dictation on-device. Canary 1B v2 can also
translate between English and the other 24 languages. That isn't in scope; the files would be the same.

## Verdict first

**PASS against Max's bar, with the same grey provenance and NVIDIA org demerits as Parakeet v3 (and so as Parakeet
Ultra, the default engine), plus one undisclosed layer of its own.**

- **Bar #1 (no piracy): no evidence of pirated or paywalled-and-scraped data in this model.** Its ASR data is v3's:
  Granary (YouTube videos marked Creative Commons, European Parliament recordings, LibriVox audiobooks) plus NeMo ASR
  Set 3.0 (named corpora, one paid and licensed LDC corpus, Fisher). The rest is translation data built from the same
  audio.
- **Bar #2 (impersonation): N/A.** ASR and speech translation output text.
- **License: CC-BY-4.0**, in the card's metadata and prose since the first commit (2025-08-08), unchanged since. The
  checkpoint we convert (`canary-1b-v2.nemo`) has been byte-identical since 2025-08-10. Our int8 conversion is an
  adaptation: attribution, a licence link and a modification notice are required (NOTICE entry below). No GPL/LGPL in
  the weights or the conversion path.
- **The v1 NC history doesn't carry over.** The original `nvidia/canary-1b` (2024-02) is CC-BY-NC-4.0 and was trained
  on the 85k-hour mix whose 54k Suno and in-house hours were never disclosed (see `canary-180m-flash.md`). Canary 1B v2
  is a new model, not a fine-tune of canary-1b: the tech report says training "was initialized from a FastConformer
  Hybrid RNN-T/CTC checkpoint that had been trained on four languages (English, Spanish, German, and French) for ASR".

**Caveats. Read these before calling this model "clean" anywhere:**

1. **The initial checkpoint is unnamed.** The four-language FastConformer it started from is not identified anywhere
   (card, tech report, NeMo docs). If it is one of NVIDIA's earlier multilingual checkpoints, it may have seen the same
   undisclosed Suno and in-house hours that put Canary 180M Flash at GREY. Its weights were then trained for 265,000
   steps on 1.7M hours, so any inheritance is in initialization only. **UNVERIFIED** either way. Canary 180M Flash,
   which the app already offers, has the same or worse exposure (its whole training mix is that 85k-hour set).
2. **Every Granary transcript was written by Whisper large-v3 and re-punctuated by Qwen-2.5-7B**, as for v3. Canary 1B
   v2 also learned translation from **EuroLLM-9B's machine translations** of those transcripts (Granary card,
   "Translation: EuroLLM-9B for X→English"; tech report §3.1: the 480,000-hour En→X set was made "by sampling a subset
   of the Granary English corpus and generating translations" the same way). None of it matters for transcription
   except as label noise, but it is one more model's opaque web data in the label chain.
3. **The tokenizer can't write the Greek final sigma (ς).** Its 16,384 pieces contain `σ` but no `ς`, so every word-final
   sigma becomes `<unk>` (or, about a third of the time, is dropped with no mark: #112). Reported on the model page by a Greek user (discussion #26, 2026-06-10, open, no NVIDIA reply:
   "ο κύριος Αντώνης" → "ο κύριο Σαντώνη"), and confirmed in our `tokens.txt`. This is a quality issue, not an ethics
   one; the benchmark report measures it (`docs/benchmarks/2026-10-canary-1b-v2.md`).
4. **NVIDIA's privacy table overstates it, as on v3:** "Personal data used to create this model? None", "Is there
   provenance for all datasets used in training? Yes", while conceding that removal requests are "not possible with
   externally-sourced data". The Bias table answers "None" to both "participation considerations from adversely
   impacted groups" and "measures taken to mitigate against unwanted bias".

Blocking issues: **none** for offering it as a user engine. The demerits are the ones Max already accepted for Ultra.

## Artifact under review

| Field | Value | Evidence |
|---|---|---|
| Upstream | https://huggingface.co/nvidia/canary-1b-v2 at commit `d455706339a6b32e1aa40f82c713a482a0c938e2` (2026-08-31, "Add native Transformers weights and usage") | HF API commit list https://huggingface.co/api/models/nvidia/canary-1b-v2/commits/main |
| File converted | `canary-1b-v2.nemo`, 6,358,958,080 B, sha256 `ae5ef1bf06812a95a1594a8f5f0ee9c51f35418e5ba96939fa6b98ab00431094`. Same LFS oid at `cc46424723` ("update .nemo", 2025-08-10), `87bc52657a` and the pinned head. The first upload (`a298b18ba6`, 2025-08-08) was a different file (`e8f734fc…`), replaced two days later | HF tree API at each commit; we downloaded it and ran `sha256sum` |
| Inside the `.nemo` | `model_weights.ckpt` (the model) and `timestamps_asr_model_weights.ckpt` (a separate CTC model for timestamps, 2.5 GB, not exported), the canary2 SentencePiece tokenizer (16,384 pieces), `model_config.yaml`. tar members are owned by `msekoyan` (an author of the tech report) | `tar -tvf`; the timestamp model's purpose: NVIDIA's reply in discussion #7 |
| Architecture | Attention encoder-decoder: 32-layer FastConformer encoder (1024 dims, 8× subsampling, 128 mel bins), 8-layer Transformer decoder (1024 dims), canary2 prompt format. NeMo counts 962M parameters with the timestamp model attached at load | `model_config.yaml`; our export report |
| Our conversion | `tools/canary-1b-v2/export.py`: k2-fsa's `scripts/nemo/canary/export_onnx_180m_flash.py` (Apache-2.0, Copyright 2025 Xiaomi Corp.) adapted to 10 decoder states, NeMo 2.7 and a >2 GB fp32 encoder; fp32 ONNX checked against PyTorch, then int8 dynamic quantization (encoder and decoder QUInt8, per tensor, k2-fsa's 180M recipe). int8 files: encoder 857,210,672 B, decoder 152,955,046 B, tokens 208,022 B (hashes in `tools/asr-bench/asrbench/engines.py`) | `#109` branch |

Third-party exports exist on Hugging Face (e.g. `Sarphix/canary-1b-v2-sherpa-onnx-int8`, used in sherpa-onnx issue
#3961, `YaroslavGor/…`, `fussraider/…`). None is from k2-fsa or NVIDIA, so we don't pin one: an unknown converter adds
a provenance layer for no gain.

## License

- **Weights: CC-BY-4.0.** Card metadata `license: cc-by-4.0`; prose "GOVERNING TERMS: Use of this model is governed by
  the CC-BY-4.0 license", "ready for commercial/non-commercial use", "Released under a permissive CC BY 4.0 license",
  and under Safety, "Use Case Restrictions: Abide by CC-BY-4.0 License". The same terms are in the first README
  (`b77a1354be`, 2025-08-08) and at the pinned head. No rider.
- **No copyright notice is supplied** (no LICENSE file, no "Copyright" line in the card). Credit goes to **NVIDIA** as
  creator, with no invented notice, as for v3.
- **What CC-BY-4.0 asks** (§3(a)(1), legal code bundled as `app/src/main/assets/licenses/CC-BY-4.0.txt`): identify the
  creator, keep supplied notices, link the material, **indicate modifications**, name the licence. Our ONNX conversion
  and int8 quantization change the weights, so the modification notice is required. If the files were hosted on our
  engines repo (as for Ultra), we would be the sharer; the NOTICE entry below covers it.
- **Tokenizer:** NVIDIA's SentencePiece model and vocabulary, part of the CC-BY model.
- **Dataset licences:** Granary is CC-BY-4.0 (YODAS-Granary CC-BY-3.0 in its body), audio under the source licences;
  none NC or SA (details in the v3 review). The EuroLLM-9B translations inherit nothing: EuroLLM is Apache-2.0, and a
  model's outputs used as labels carry no licence to our files.
- **Export script:** our own code, adapted from Apache-2.0 sherpa-onnx code (credited in its docstring). It runs on the
  build machine only.
- **sherpa-onnx language patch** (`third_party/patches/sherpa-onnx/0008-canary-vocab-languages-3962.patch` since
  #111): upstream sherpa-onnx PR #3962 (Apache-2.0, same licence as the sherpa-onnx we ship), covered by the existing
  sherpa-onnx licence entry and NOTICE.md.
- **sherpa-onnx decoder-position patch** (`third_party/patches/sherpa-onnx/0009-canary-nemo-decoder-positions.patch`
  since #111): our own
  change to sherpa-onnx's Apache-2.0 Canary decoder loop (NeMo's token positions, and the `prompt_prefix` metadata
  `export.py` writes), modelled on NeMo's Apache-2.0 greedy generator, not copied from it. Same licence entry.
- **GPL/LGPL: none** in the weights, tokens, export path or patch. The NeMo build environment pulls in soxr (LGPL-2.1)
  and text-unidecode (GPLv2+) at arm's length, as `tools/parakeet-ultra/setup.sh` notes; nothing from it is shipped.

## Provenance (training data)

The card ("Training Dataset") and the tech report (https://arxiv.org/abs/2509.14128, §3, Table 10) give 1.7M hours:

| Task | Hours | Source | Grade |
|---|---|---|---|
| ASR | 660,000 | Granary (YODAS, YouTube-Commons, VoxPopuli, LibriLight; Whisper large-v3 labels) + NeMo ASR Set 3.0 | as v3: **DISCLOSED-SCRAPED (license-filtered)**, fine-tune layer **PARTIAL** |
| X→En translation | 360,000 | Granary AST (EuroLLM-9B translations of the Granary transcripts, quality-filtered) + NeMo ASR Set 3.0 AST | same audio; labels machine-made |
| En→X translation | 690,000 | ~480,000 h made by translating a sample of Granary English the same way, + NeMo ASR Set 3.0 | same audio; labels machine-made |
| Non-speech | 36,000 | audio "extracted during Granary pipeline filtration steps", paired with empty targets | same sources |
| Initialization | (unknown) | "a FastConformer Hybrid RNN-T/CTC checkpoint … trained on four languages (English, Spanish, German, and French)" | **UNDISCLOSED** (caveat 1) |

NeMo ASR Set 3.0 here is 227,000 hours "covering all three tasks across all 25 languages" (§3.1): AMI, FLEURS, Common
Voice, MLS, Golos (Russian, custom Sber licence) and the corpora listed in v3's review, including LDC Fisher (paid,
licensed). The set itself is not public (HF returns 401). FLEURS and VoxPopuli *train* splits are in the training data,
as they are for v3 and Ultra; our benchmark uses their test splits.

**Overall provenance grade: DISCLOSED-SCRAPED (license-filtered), PARTIAL fine-tune layer, plus an undisclosed
initial checkpoint.** About equal to v3/Ultra; better than Canary 180M Flash (64 % undisclosed hours).

**Piracy check (bar #1):** no evidence of pirated or paywalled-scraped content. YouTube CC-flag misuse by uploaders is
possible and **UNVERIFIED** (as for v3).

## Posture: **N/A for impersonation. Surveillance dual-use not discouraged.**

Text output only; no speaker identification. The card's ethics section is NVIDIA's generic "Trustworthy AI is a shared
responsibility" text, with no caution against transcribing people without consent (same small demerit as v3). The
translation feature is also benign in our use. Our use is the benign case: the user's own dictation, on-device, audio
never stored or sent.

## Org track record

**NVIDIA: grey, unchanged from the v3 review** (Books3 / Anna's Archive lawsuit pending; Cosmos YouTube and Netflix
scraping; the speech team's Granary practice markedly better). Nothing new found that concerns Canary 1B v2 or Granary.
The model's community tab (27 threads, https://huggingface.co/nvidia/canary-1b-v2/discussions) has no provenance or
licensing question. One thread (#13, 2025-09-24) complains that CC-BY-4.0 is not "open" enough; it is a permissive
licence, so that changes nothing for us. Threads are technical otherwise: the Greek final sigma (#26, open), Turkish and
Arabic requests, a Hungarian failure past one minute (#12; the app decodes at most ~28 s at a time), and the bundled
timestamp model (#7, answered).

## Feasibility (secondary)

About 1.01 GB of int8 files (Ultra: 671 MB), offline, 25 European languages with an explicit language token (no
automatic detection in this prompt format: the app must pass the user's language, as it does for Canary 180M).
**sherpa-onnx v1.13.8 needs the language patch**: without it, every language but en/es/de/fr is decoded with the English
token, and the model *translates* into English (checked on FLEURS-lv). Its Canary decoder also feeds generated tokens
at the wrong positions; the position patch fixes that (and Canary 180M's loops). Measurements:
`docs/benchmarks/2026-10-canary-1b-v2.md`.

## Working demo link

https://huggingface.co/spaces/nvidia/canary-1b-v2 (NVIDIA's own Space, full-precision NeMo model, not our int8 export).

## Verdict

| Axis | Grade | Basis |
|---|---|---|
| License (weights) | **CC-BY-4.0, pass** | Tag and prose agree since the first commit; no riders; attribution + modification notice required |
| Provenance | **DISCLOSED-SCRAPED (license-filtered); fine-tune PARTIAL; initial checkpoint UNDISCLOSED** | As v3, plus machine-translated AST labels (EuroLLM-9B) and an unnamed four-language init |
| Posture | **N/A for impersonation; no surveillance caution** | Text output only |
| Org track record | **NVIDIA grey (serious, unrelated allegations)** | Unchanged from the v3 review |
| **Verdict vs Max's bar** | **PASS (grey provenance demerit, org demerit)** | Bar #1: no evidence of piracy; Fisher licensed; YouTube CC-flag accuracy and the init checkpoint UNVERIFIED. Bar #2: N/A |

## NOTICE entry (if it ships)

```
NVIDIA Canary 1B v2
Creator: NVIDIA (https://huggingface.co/nvidia/canary-1b-v2). No copyright notice is supplied with the model.
License: Creative Commons Attribution 4.0 International (CC BY 4.0),
https://creativecommons.org/licenses/by/4.0/legalcode
Modified: converted from NeMo to ONNX (speech recognition model only, without the bundled timestamp model) and
quantized to 8-bit for this app by the Marmalade STT project (tools/canary-1b-v2/export.py), from
canary-1b-v2.nemo at commit d4557063.
Provided as-is, without warranties; see Section 5 of the license.
```

The app's NOTICE.md row and in-app licences screen entry would follow the canary-180m-flash pattern. Neither is
changed in #109 (no catalog change). **Shipped in #112:** the app offers it with `export.py --matmul-only`'s files
(the encoder's Conv layers kept fp32), hosted as release `v12` of `maxwhipw/marmalade-stt-engines`; NOTICE.md, the
licences screen (`LicenseCatalog`, key `canary-1b-v2`) and the engines repo's NOTICE carry this entry, adjusted for
the 8-bit scope (the encoder's MatMul layers and the decoder).
