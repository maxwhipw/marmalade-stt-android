# Model Ethics Review: 3D-Speaker CAM++ VoxCeleb (the owner check for voice enrolment)

Reviewed 2026-11-20 by claude-code (Opus 5.5), per the `model-ethics-review` skill, for #189. **Draft:** the
engine-side wiring is in the app, but nothing ships the model until the engines-repo upload, which is Max's call.

Scope: sherpa-onnx's fp32 ONNX export `3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx` (29,596,979 bytes,
SHA-256 `98daf9bc…a88bb5`, release `speaker-recongition-models`) of 3D-Speaker's CAM++ speaker-verification model
`iic/speech_campplus_sv_en_voxceleb_16k`, used unmodified. Picked in #187's round 3
(`docs/benchmarks/2026-11-speaker-check.md`).

What the app does with it: with a voice recorded at setup, each English dictation that runs voice isolation computes
one embedding of the audio heard up to the isolator's lock point (about 3 s of speech) and compares it, by cosine,
with the embedding stored from the setup recording. At 0.29 or more it locks to the stored voice print; otherwise it
learns the live voice, so someone else using the phone keeps their words. Output is a number, never audio. No
generation, no cloning, no identification of anyone: one comparison with the phone owner's own recording.

The evidence sweep is data-curator's `records/models/modelscope-3d-speaker-campplus.md` (checked 2026-11-19: the
ModelScope card, file list and tags, the 3D-Speaker repo at `065629c3`, the paper) and
`records/models/k2-fsa-sherpa-onnx-speaker-models.md` (the release and its `checksum.txt`). Verdict there:
**usable-with-conditions; PASS with a consent demerit** (VoxCeleb). This review checked the file's size and SHA-256
against that record and the harness's pin (`tools/asr-bench/asrbench/speaker_check.py`), and found nothing newer.

## Verdict first

1. **Licence and credit:** Apache-2.0 (model card, 3D-Speaker repo, sherpa-onnx). No NOTICE file upstream. Credited in
   `NOTICE.md` ("3D-Speaker CAM++ VoxCeleb") and `LicenseCatalog` (`3dspeaker-campplus-voxceleb`) with the 3D-Speaker
   team and sherpa-onnx's export.
2. **The record's conditions, met by the design:**
   - the voice ID stays on the phone, is never uploaded or shared, and is never used to identify anyone else
     (`VoicePrintStore`: app-private `noBackupFilesDir`, no network path; `OwnerCheck` compares only with the stored
     owner);
   - credit when the weights ship (above);
   - the exact file is pinned by SHA-256 (`SpeakerCheck.SHA256`, NOTICE); nothing checks it until the download
     exists (the debug knob loads any file), so the download must verify it, as the engine installer does.
3. **Consent demerit:** trained on VoxCeleb2, YouTube celebrity interviews collected without the speakers being told.
   For a recognition model that only checks the owner's own voice, the record treats this as a demerit, not a block
   (data-curator AGENTS.md, Max 2026-11-11). The same demerit sits on x7's WeSpeaker encoder
   (`docs/model-reviews/voxlock-distill-x7.md`).
4. **Dual use:** a speaker-verification model can identify people. The app gives it no such path: one stored
   embedding, the owner's, deletable in Settings; nothing is logged but the verdict and score.

## Known weaknesses worth telling users about (from #187 round 3)

- About 3 % of other people's dictations are let through to the owner's print (their words may then be quieted), and
  about 4 % of the owner's dictations miss it and learn live instead.
- Look-alike voices (close relatives), children, accents and voice change over time were not tested; re-recording
  covers a changed voice.
- English read and meeting speech only.
