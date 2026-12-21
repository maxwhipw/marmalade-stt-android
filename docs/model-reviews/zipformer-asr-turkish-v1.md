# Model Ethics Review: zipformer-asr-turkish-v1 (Ömer Aykılıç; streaming 640 ms, int8 sherpa-onnx export)

> **Dropped (#240, Max's ruling 16, 2026-12-19).** Zipformer Turkish left the app before any release:
> its catalog entry, downloads and licence entries are gone, and Whisper turbo stays the Turkish engine.
> This review stays as the record of what was vetted.

Reviewed 2026-11-14 by claude-code (Opus 5.5), per the `model-ethics-review` skill, for #183 (a Turkish engine
in the "other engines" tier; Whisper turbo stays recommended for Turkish). Scope: the four files of
`streaming-640ms/` (`encoder.int8.onnx`, `decoder.int8.onnx`, `joiner.int8.onnx`, `tokens.txt`) of
https://huggingface.co/oayk/zipformer-asr-turkish-v1 at commit `adc8d7e604ee6aabd96ee3d67d7f41332547f478`
(the repo's second and latest commit, "v1: model, ONNX, LM, inference", 2026-11-10). They run on-device to
transcribe the user's own dictation. A recognition model: it writes text and can't imitate a voice. Our
model-vetting record (verdict **usable-with-conditions**, 2026-11-12) is binding; this review adds what that
record didn't cover. Measurements: `docs/benchmarks/2026-11-trending-engines.md` (#175) and
`docs/benchmarks/2026-11-turkish-numbers.md` (#181).

## Verdict first

**PASS for a recognition model. Provenance DISCLOSED-SCRAPED.**

- **Bar #1 (no piracy): no evidence of pirated, paywalled or non-public speech.** The card says the audio is
  "~2.1k hours of Turkish speech from publicly available online videos, labelled automatically". That is an
  honest disclosure of public-web sourcing, with no channel list and no licence for the videos. For a
  recognition model that is a note, not a gate (Max, 2026-09-25 and 2026-11-11).
- **Bar #2 (impersonation): N/A.** Audio in, text out.
- **Bar #3 (recognition models: judge acquisition): passes.** Publicly available video, machine-labelled; the
  weights can't reproduce a speaker or a video.
- **Licence: Apache-2.0** for weights and code (card metadata and prose agree). No riders, no use policy, no NC,
  no GPL/LGPL in what we ship. No LICENSE file in the repo, so the revision is pinned and the licence text is
  bundled by us.

## License

- Card metadata `license: apache-2.0`; prose: "Apache-2.0 for the model weights and code.
  `inference/beam_search_ext.py` is derived from icefall (Apache-2.0)."
  (https://huggingface.co/oayk/zipformer-asr-turkish-v1/blob/adc8d7e604ee6aabd96ee3d67d7f41332547f478/README.md).
  The repo's only Markdown file is `README.md` (file list from
  https://huggingface.co/api/models/oayk/zipformer-asr-turkish-v1/revision/adc8d7e604ee6aabd96ee3d67d7f41332547f478),
  so no sub-card names another licence.
- We use only the int8 ONNX files of `streaming-640ms/`, unchanged. The PyTorch weights, the LSTM LM and the
  `inference/` scripts (the icefall-derived file among them) are not used or shipped.
- The author publishes no copyright line, only "Author: Ömer Aykılıç" at the end of the card. The attribution
  is that name and the repo URL.
- Apache-2.0 §4 for redistribution: a copy of the licence and the attribution go with the files (the engines
  repo release's `LICENSES/` and `NOTICE`, NOTICE.md and the in-app licences screen). The files are unchanged, so
  no change notice applies.
- The files: `encoder.int8.onnx` 23,081,809 B (`a6f846d2…214042c`), `decoder.int8.onnx` 278,030 B
  (`f856a1dc…c8f8e1d`), `joiner.int8.onnx` 163,417 B (`560df254…3a04980`), `tokens.txt` 5,739 B
  (`d76b4d3f…a01557`), as the HF API's LFS digests and our own download agree (full hashes in NOTICE.md and
  `SttEngineCatalog.kt`).

## Provenance: DISCLOSED-SCRAPED

- **Audio:** "~2.1k hours of Turkish speech from publicly available online videos … Train/dev/test are split by
  channel. The data is not released." (card, "Training data"). No source list, no licence named for the videos.
  "Publicly available" rules out paywalled services by the author's own account; we can't verify it
  (UNVERIFIED beyond the card).
- **Labels:** automatic: kept where Whisper and the author's own Turkish CTC model agree, with "LLM and a third
  ASR system as tie-breakers" (card). Whisper is MIT with no terms on its output; the other systems are unnamed.
- **LM text** (optional, not used by us): Turkish Wikipedia, mC4 and transcripts.
- **Augmentation:** MUSAN noise and music, synthetic room impulse responses, street/mall/factory recordings,
  Turkish babble, codec and device simulation (card). MUSAN is CC-BY-4.0; the rest unnamed. None of it is
  speech the model learns to write.
- Training: icefall (Apache-2.0), 29 epochs on one RTX 5080 (card; the author's HF profile lists that GPU).

## Posture

Recognition only. The card's focus is on-device, real-time Turkish dictation; nothing about voices or
anyone's style. The demo is a Space Hugging Face's own team built (upload or record a clip, get text):
https://huggingface.co/spaces/hugging-apps/zipformer-asr-turkish (announced in discussion #1 of the model repo,
the repo's only discussion; resolves, 2026-11-14).

## Org track record

- An individual developer (HF user `oayk`, Ömer Aykılıç, account since 2025-06; one model, no datasets or
  Spaces). No GitHub presence found for this work (a GitHub user `oayk` exists with no public repos; not
  confirmed to be the same person: UNVERIFIED). No paper, press or launch thread found beyond the HF pages.
- Nothing to weigh for or against: no other releases, no licence changes, no disputes. A sole author means
  no one else can relicense, and the Apache grant on this revision can't be withdrawn.

## Feasibility (secondary)

A causal Zipformer2 transducer, the same kind the app's sherpa-onnx streaming path ran for #128's Vosk Bengali
test; sherpa reads the model type from the ONNX metadata, so no app code beyond the catalog entry. Pixel 6a:
RTF 0.06 at 4 threads, 101 MB of its own memory, first live words ~0.45 s in (#175). Output is lower case,
spoken form, no punctuation: the app's Turkish number rules (#181) and Turkish sentence capitals (#182) run on
it because its only language is Turkish.

## Working demo link

https://huggingface.co/spaces/hugging-apps/zipformer-asr-turkish (Hugging Face's Space, record or upload a
Turkish clip; checked that it resolves, 2026-11-14).

## NOTICE entry

> zipformer-asr-turkish-v1 by Ömer Aykılıç (https://huggingface.co/oayk/zipformer-asr-turkish-v1, commit
> `adc8d7e6`), licensed under the Apache License 2.0: the author's streaming 640 ms int8 ONNX export,
> unchanged. Trained with icefall (k2-fsa, Apache-2.0).

## When to re-review

A new revision of the repo (re-pin and re-read the card: the licence is prose only), a different export
(320 ms, full context, fp32, or our own conversion), or any answer from the author about the video sources.
