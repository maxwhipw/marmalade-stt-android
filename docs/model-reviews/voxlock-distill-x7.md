# Model Ethics Review: VoxLock x7-longcall (voice isolation, YamiSukkehirho/voxlock-distill)

Reviewed 2026-11-19 by claude-code (Opus 5.5), per the `model-ethics-review` skill, for #188. **Draft:** the
engine-side wiring is in the app, but nothing ships the model until the engines-repo upload, which is Max's call.

Scope: the `x7-longcall-fd64x4-h256` student's plain ONNX files (`onnx/enroll.onnx`, `onnx/chunk_int8.onnx`) at
Hugging Face `YamiSukkehirho/voxlock-distill` revision `5fe7d0f2`, used unmodified. The app runs it on the user's own
microphone audio, on the device, after SoftAgc and before DeepFilterNet3, on English dictation: it keeps the voice
that speaks first and quiets other people talking (#186, #187; on by default for English, Max 2026-11-18). No
generation, no cloning, no identification. Audio never leaves the phone and is never stored; the voice it locks onto
(the enrol graph's output) lives in memory for one session, unless the user recorded their voice at setup (#189,
below). #187's round 2 found that print about as revealing
as the 3 s of speech it came from, so the app treats it as audio.

The evidence sweep is data-curator's `records/models/yamisukkehirho-voxlock-distill.md` (checked 2026-11-14: card,
NOTICE, file list, commit history) and its parents `records/models/arbazsiddiqui-voxlock.md`,
`records/models/real-tse-wesep-baselines.md` and `records/models/wespeaker-voxceleb-ecapa-tdnn512.md`. This review
re-read the card, `LICENSE` and `NOTICE` at the pinned revision (2026-11-19) and checked the two files' sizes and
SHA-256 against the revision's tree (they match the harness's pins in `tools/asr-bench/asrbench/voxlock.py`).

## Verdict first

**PASS against Max's bar, with a consent demerit** (the record's verdict, usable-with-conditions, which binds).

- **Bar #1 (no piracy): no pirated or paywalled data.** The students were distilled on LibriSpeech (LibriVox
  readings, public domain; CC BY 4.0 corpus) and AMI headsets (consented research recordings, CC BY 4.0). The
  teacher's lineage: REAL-TSE's baseline trained by Ke Zhang on clean Libri2Mix, released under Apache-2.0 (VoxLock's
  NOTICE). Krisp's benchmark (CC BY-NC) was used only to evaluate, not to train.
- **The demerit:** the speaker encoder inside the enrol graph is WeSpeaker's VoxCeleb ECAPA. VoxCeleb was collected
  from YouTube celebrity interviews without asking the speakers. Accepted by precedent (the SpeechBrain ECAPA record)
  for a non-generative filter that runs on the device: nothing of VoxCeleb is recoverable from the weights.
- **Bar #2 (impersonation): not applicable.** An extractor's output is the input with other voices removed. It can't
  produce a voice or imitate anyone.
- **Bar #3 (weight by output):** a transformative audio-cleanup model, judged on acquisition ethics.

Blocking issues: **none.** Provenance **DISCLOSED** (teacher, data, distillation code and results published).
Posture: neutral.

## Licence

- Card `license: apache-2.0`; `LICENSE` is the Apache License 2.0; `NOTICE` is VoxLock's ("Copyright 2026 Arbaz
  Siddiqui", the REAL-TSE attribution). Passed through in `NOTICE.md` and the in-app licenses screen
  (`LicenseCatalog`: "VoxLock x7-longcall").
- The ECAPA part: WeSpeaker's statements conflict (Apache-2.0 on its Hugging Face card, CC BY 4.0 in
  `docs/pretrained.md`). The app follows CC BY 4.0, which satisfies both, with its own catalog entry ("WeSpeaker
  VoxCeleb ECAPA-TDNN512") and the change noted (fine-tuned, exported inside `enroll.onnx`).
- No GPL or LGPL anywhere: the app runs the files on its own ONNX Runtime 1.28 (MIT); the streaming loop is the
  harness's Apache-2.0 port of VoxLock's, rewritten in Kotlin.

## Conditions (from the record) and how the app meets them

1. **Credits when the weights ship:** Apache-2.0, VoxLock's NOTICE, REAL-TSE / Ke Zhang, WeSpeaker under CC BY 4.0
   with the change, and the distillation by YamiSukkehirho: `NOTICE.md` "Voice isolation" and both `LicenseCatalog`
   entries.
2. **Only the device owner's own audio; any voice sample stays on the phone, in memory by default; never used to
   identify anyone:** the app takes its sample from the session's own first 3 s of speech and keeps the print in
   memory for that session (`VoiceIsolator`, `LiveVoxLock`). Enrolment at setup was approved by Max on
   2026-11-18, and on 2026-11-19 he approved storing its print as a stated exception to "audio is never written to
   disk": app-private storage, never sent, deleted when the user deletes it (PRIVACY.md and the project rules). It
   is treated as a stored voice recording. #189 builds it (`VoiceEnrolment`, `VoicePrintStore`; not shipped): the
   print is used only when the owner check (CAM++, `docs/model-reviews/campplus-voxceleb.md`) finds the dictation's
   voice is the user's. The print is never compared with anyone else's and never leaves the phone.
3. **Ship only the chosen student's files, pinned to `5fe7d0f2`:** two files, sizes and SHA-256 in `NOTICE.md`; the
   `.ort` files (built with ORT 1.31) are not used.

## Known weaknesses worth telling users about (from #186)

- It can lock onto the wrong voice when a second person is as loud as the user (53 % of such clips). Users are
  usually the loudest voice near the phone (200 of 200 right in the near-talker cell, #187).
- It never locks on short dictations (under about 3 s of speech): those pass through unchanged.
- English only: other languages lost with road noise.
