# Model Ethics Review: Cohere Transcribe 2.0 Nano and 2.0 (8-bit, our ONNX conversion)

Reviewed 2026-12-10 by claude-code (Opus 5.5), per the `model-ethics-review` skill, for #202 (the Nano in the
release catalog; the 2B ready behind a switch, off). Scope: our ONNX export and 8-bit quantisation of
`CohereLabs/cohere-transcribe-2.0-nano` at commit `5c711e69110b7a9759876fe2e1ad4d831ab7bdc8` (engines repo
release `v19`) and of `CohereLabs/cohere-transcribe-2.0` at `48365bd792a8542f8a833ee468c261106a9dc80d`
(`v20`), run on-device to transcribe the user's own dictation. A recognition model: it writes text and can't
imitate a voice. The data-curator vetting record `records/models/cohere-transcribe.md` (verdict
**usable-with-conditions**, checked 2026-12-09) is binding; this review applies it to what the app ships.
Measurements: `docs/benchmarks/2026-12-cohere-transcribe-2-tables.md`.

## Verdict first

**PASS for a recognition model. Provenance PARTIAL.**

- **Bar #1 (no piracy): no evidence of pirated, paywalled or non-public speech in its training data.** Cohere
  doesn't name its corpora ("large-scale supervised speech and transcript data in the vein of Whisper and
  OWSM", technical report), so the data is undisclosed (grey). The report does show licence-aware exclusions:
  GigaSpeech, SPGISpeech and TED-LIUM were left out because their terms are non-commercial or research-only,
  and the Earnings-22 test split to avoid leakage. A minor demerit for a recognition model (Max, 2026-09-25
  and 2026-11-11: STT provenance is a note, not a gate).
- **Bar #2 (impersonation): N/A.** Audio in, text out.
- **Bar #3 (recognition models: judge acquisition): passes**, with the opacity above.
- **Licence: Apache-2.0** for the weights (both cards: `license: apache-2.0`, "This model is governed by an
  Apache 2.0 license"). No use policy, no riders, no NC terms. 2.0 and 2.0 Nano are not gated, so no account
  or personal identifier was needed to get them. No GPL/LGPL in what we ship.

## License

- Weights: Apache-2.0 (above). Cohere's repositories hold no LICENSE or NOTICE file and no copyright line, so
  the credit is to "Cohere and Cohere Labs" as creators, with the Apache-2.0 text beside it.
- **Our changes** (Apache §4(b) asks modified files to say so): PyTorch checkpoint → ONNX encoder and decoder
  (`tools/cohere2/export_onnx.py`, our own code; the decoder's cross-attention keys and values are computed
  once in the encoder), then weight-only 8-bit MatMulNBits in blocks of 32 (`tools/cohere2/quantize.py`),
  without retraining. The 2B's encoder weights are split in two files to stay under GitHub's 2 GiB asset limit
  (`tools/cohere2/shard_external.py`, same tensors in order). `tokens.txt` is the model's own vocabulary,
  written out for sherpa-onnx.
- Built from Cohere's own repositories at the pinned commits, not from third-party conversions (record
  condition 2). Source checksum: Nano `model.safetensors` SHA-256
  `4b59b6cec716eb988ac7e2e519293d42c5ddd6c615f58914849508f6d2bedc14`.
- Runtime: sherpa-onnx (Apache-2.0) with our patch `0013-cohere-transcribe-v2.patch`, built from source with
  TTS off (D3).

## Provenance: PARTIAL

From the record and the 2.0 technical report: training data undisclosed (no hours total, no corpora named);
the timestamp heads train on "a small subset of the ASR training data: just 15k hours" (the app doesn't use the
timestamp heads). Nothing in the cards, report, blog or community discussions points to YouTube scraping,
paywalled services or pirated media. Cohere's v1 and Arabic models are gated (username and email shared with
Cohere); we use neither.

## Posture

A dedicated speech recogniser for 14 languages (en fr de it es pt el nl pl zh ja ko vi ar), pitched on accuracy
and speed (top open model on the Open ASR Leaderboard, 4 December 2026). Nothing in its marketing is about
anyone's voice.

## Org track record

Cohere's Command text models aren't part of this review. Nothing found ties a piracy or consent case to this
speech data. The licence-aware exclusions in the report are a positive signal.

## What ships, and the record's conditions

1. **Notice (condition 1):** NOTICE.md has a section "Cohere Transcribe 2.0 Nano (8-bit, our conversion)" with
   Cohere's credit, the source commit and checksum, the change list above and the file table; the in-app
   licences screen (`LicenseCatalog`, component `cohere-transcribe-2-nano`) carries the same credit and change
   line with the shared Apache-2.0 text. The 2B's entries are written and appear only when
   `SttEngineCatalog.OFFER_COHERE_2` is on.
2. **Source (condition 2):** met, as above.
3. **Audio (condition 3):** the app runs it only on the user's own dictation, on-device; audio never leaves the
   phone and isn't written to disk. Silero VAD sits in front (end of speech). The card advises passing the
   language on clips under about 4 s: the app passes it when Settings → Recognition language names one of the
   14, and otherwise runs Cohere's own detection (Auto).
4. **Gated v1 / Arabic (condition 4):** not used.

**Hosting:** our files go on the public `maxwhipw/marmalade-stt-engines` releases (`v19` Nano, `v20` 2B), an
upload that needs Max's yes (D5). *Update 2026-12-19 (#240):* the Nano ships as `v24` instead, the same
checkpoint with a mixed 4/8-bit encoder (#230, `docs/benchmarks/2026-12-nano-quant.md`); nothing here changes
with it (same model, licence and use), and `v19` was never published. Apache-2.0 allows the re-hosting; the release notes should carry the same
change list and credit as NOTICE.md.

**This review:** no change needed unless the files change (a different export or quantisation needs a re-check
of the change notice), or Cohere changes the card's licence terms at a new commit we adopt.
