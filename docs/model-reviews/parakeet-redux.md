# Model Ethics Review: Moondream Parakeet Redux (our own 4-bit and 2-bit repacks)

Reviewed 2026-10-24 by claude-code (Opus 5.5), per the `model-ethics-review` skill. This is a **quick review** for issue
#114. Parakeet Redux is Moondream's ternary (1.58-bit) version of NVIDIA's parakeet-tdt-0.6b-v3, released the same day
and in the same post as Parakeet Ultra. Everything shared with Ultra (Moondream's org record, the CC-BY reading, Photon's
missing licence) is in [`parakeet-ultra.md`](parakeet-ultra.md), and everything about the NVIDIA base in
[`parakeet-tdt-0.6b-v3.md`](parakeet-tdt-0.6b-v3.md); neither is repeated here. Scope: ONNX files **we build ourselves**
with `tools/quant4/redux.py` and `quant4.py`, measured on the host and a test phone. Nothing is hosted or shipped.

## Verdict first

**PASS against Max's bar, the same grade as Ultra: v3's grey provenance and NVIDIA org demerit, plus a minor demerit
for undisclosed training data.**

- **Bar #1 (no piracy): no evidence of pirated or paywalled-scraped data.** Redux's `ternary.json` names its source as
  `"teacher": "nvidia/parakeet-tdt-0.6b-v3"`, so it was trained from v3 (quantization-aware, distilled from v3 or both).
  The data used for that training is **not disclosed**: not on the card, in `ternary.json`, or in the release post. As
  for Ultra, that is a minor demerit for a recognition model. The card names MUSAN noise only as an evaluation set (the
  half "not used for training").
- **Bar #2 (impersonation): N/A.** ASR outputs text. The extra `vad_head` outputs a speech/pause signal.
- **License: CC-BY-4.0** (card metadata and prose, "same as the original"; the release post says the same for both
  models). No GPL/LGPL in the weights or our conversion path.

**Blocking issues:** none. #114 recommends not offering Redux (`docs/benchmarks/2026-10-4bit.md`), so no NOTICE entry is
needed now; if that changes, Ultra's NOTICE entry is the template (credit NVIDIA and Moondream, link both, name CC BY 4.0,
say the weights were decoded from Moondream's ternary packing, converted to ONNX without the VAD head and stored as
4-bit or 2-bit `MatMulNBits`).

## Artifact under review

https://huggingface.co/moondream/parakeet-redux at commit `2bf128600aac4b16946f7ed8372e56117fe5e23b` (2026-09-23; the
repo's only commit, "parakeet-redux: weights, config, tokenizer and model card"). Sizes from the HF API, hashes from our
downloads. We use `model.safetensors` and `ternary.json`.

| File | Bytes | sha256 |
|---|---|---|
| `model.safetensors` | 177,774,490 | `78ec25733ee0d0c1586d1346fc86db9d0c2e436e3a8ab1d32a82d1bb8f848d21` |
| `ternary.json` | 57,970 | `1221c6d3ce901ffe09c089da758a8db8b76189f80cff41c5afc244fc61e2051d` |
| `config.json`, `tokenizer.json`, `README.md`, `.eval_results/…yaml` | 12,988 / 1,159,960 / 8,832 / 2,555 | not used |

- **Format.** `ternary.json` documents it (`thrush-ternary-v2`): each of the encoder's 264 linear layers (24 × 11, the
  pointwise convolutions included) is stored as base-3 codes, five per byte, with one fp16 scale per row and group of
  128 inputs; `w = scale · (code − 1)`. Everything else (subsampling, depthwise convolutions, norms, decoder, joint, the
  six `vad_head` tensors) is plain fp16/fp32 under transformers' `ParakeetForTDT` names. 993 tensors: 264 packed
  `qweight` (U8), 356 F16, 349 F32, 24 I64 batch-norm counters.
- **Our conversion** (`tools/quant4/redux.py`): the packing is decoded exactly (each layer's share of zero weights
  matches `ternary.json`'s `zero_fraction`), then Ultra's recipe (v3's `.nemo` graph and tokenizer, a strict 1:1 name
  mapping that must replace all 651 learned weights, `vad_head` dropped, NeMo's export, int8 decoder and joiner).
  `quant4.py` then stores the ternary layers as 4-bit (or 2-bit) `MatMulNBits` with the same scales, losslessly: at
  fp32 activations the 4-bit encoder matches the decoded fp32 encoder to 2e-6. Under CC-BY this is an adaptation of
  Moondream's adaptation of NVIDIA's model. We read only Moondream's published format description; nothing of Photon
  (no licence, all rights reserved) is used.

## Provenance, posture, org record

- **Provenance: v3 (DISCLOSED-SCRAPED, license-filtered) + an OPAQUE training layer**, exactly as Ultra.
- **Community:** two HF discussion threads (a request for Indonesian, a question about streaming), one reply each. 20,231
  downloads in the last month and 302 likes (HF API, 2026-10-24). No complaints about data or licensing found.
- **Org:** Moondream, as in the Ultra review: neutral, with an opacity habit about training data.
- **Claims vs our measurements.** The card's own table puts Redux behind v3 on English (6.55 vs 6.26) and in noise (9.04
  vs 6.72), ahead on FLEURS-25 (10.56 vs 11.62). Our host run agrees in direction: behind our int8 Ultra on English
  and much worse on Google SVQ (phone recordings, with and without background speech), ahead of int8 Ultra but level
  with a 4-bit Ultra on FLEURS.

## Verdict

| Axis | Grade | Basis |
|---|---|---|
| License | **CC-BY-4.0, pass** | Tag, prose and blog agree; consistent with v3 |
| Provenance | **v3 grade + OPAQUE training layer** | Teacher named (v3), data undisclosed |
| Posture | **N/A** | ASR, text only |
| Org record | **Moondream neutral (opacity habit), NVIDIA grey/negative** | As in the Ultra review |
| **Verdict vs Max's bar** | **PASS (grey provenance, minor training-data demerit, NVIDIA org demerit)** | Bar #1: no evidence of piracy. Bar #2: N/A |
