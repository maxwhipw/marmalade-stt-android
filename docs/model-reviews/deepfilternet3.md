# Model Ethics Review: DeepFilterNet3 (noise reduction, stateful ONNX export for this app)

Reviewed 2026-11-11 by claude-code (Opus 5.5), per the `model-ethics-review` skill, for #169. **Draft:** the
feature ships only after Max approves its design lab; nothing DF3 is in the APK or the Engines catalog yet.

Scope: DeepFilterNet3's released checkpoint (`models/DeepFilterNet3.zip` of DeepFilterNet v0.5.6,
`model_120.ckpt.best`), re-exported by `tools/df3-export/export.py` as one stateful ONNX graph. The app would run it
on the user's own microphone audio, on the device, before the voice detector and the speech model, with its
attenuation capped at 6 dB ("Reduce background noise", #166, #169). No generation, no cloning, no speaker
identification. Audio never leaves the phone and is never stored.

The evidence sweep is the data-curator record `records/models/rikorose-deepfilternet.md` (checked 2026-11-06: the
repo, its issues and commits, both papers, Microsoft's DNS Challenge repo and papers). This review re-read the
licence files at the tag we export from and adds what is specific to this app's use.

## Verdict first

**PASS against Max's bar, with one item Max has already ruled on provisionally.**

- **Bar #1 (no piracy): no evidence of pirated or paywalled data.** DF3 trains on Microsoft's DNS Challenge 4 data:
  clean speech from LibriVox (public domain), VCTK, VocalSet, CREMA-D, PTDB-TUG and volunteer-read multilingual
  corpora (Spoken Wikipedia, M-AILABS, OpenSLR); noise from AudioSet and Freesound (CC0 only) and DEMAND; room
  impulse responses from OpenSLR 26/28. A few multilingual sub-corpora's own licences are UNVERIFIED (the record
  lists them).
- **The open item:** AudioSet's noise clips are audio extracted from public YouTube videos (Google's CC BY 4.0
  covers the labels, not the audio). Speech was filtered out; the clips serve only as background noise. **Max gave a
  provisional OK on 2026-11-10** ("For now, let's say I'm okay with that": the use is deeply transformative), which
  lifts his 2026-10-18 deferral for now. The same treatment as RE-USE's DNS5 data.
- **Bar #2 (impersonation): not applicable.** A denoiser's output is the input voice with noise removed. It can't
  produce a voice, imitate anyone or reproduce its training audio.
- **Bar #3 (weight by output):** a highly transformative audio-cleanup model, judged on acquisition ethics, as the
  recognition models are.

Blocking issues: **none.** Provenance grade **PARTIAL** (DNS4 is well documented; some sub-corpus licences and the
AudioSet audio's status are loose). Posture: neutral (nothing to misuse). Adoption is Max's decision, through the
#169 design lab.

## Artifact under review

| Field | Value | Evidence |
|---|---|---|
| Checkpoint | `DeepFilterNet3/checkpoints/model_120.ckpt.best` (8,714,073 bytes) and `config.ini` in `models/DeepFilterNet3.zip` (SHA-256 `49c52edc8947ae1f9bf50d81530beaf3a2c3245aeaf34b6f31ff535cd22284d2`) | https://github.com/Rikorose/DeepFilterNet/tree/v0.5.6/models (tag v0.5.6, commit `978576aa`) |
| Our file | `df3_stream.onnx`: the same weights in one stateful graph (STFT, features, the three networks, deep filtering, the attenuation limit, inverse STFT). No retraining, no change to any weight. Size and SHA-256 in the #169 report; hosting is Max's call | `tools/df3-export/export.py` |
| Paper | Schröter et al., "DeepFilterNet: Perceptually Motivated Real-Time Speech Enhancement" (the title as the v0.5.6 README gives it) | https://arxiv.org/abs/2305.08227 |

## License

- **Code and weights: MIT OR Apache-2.0**, at our option. `LICENSE` at v0.5.6: "Licensed under either of Apache
  License, Version 2.0 … MIT license … at your option." `LICENSE-MIT`: "Copyright (c) 2021 Hendrik Schröter".
  https://github.com/Rikorose/DeepFilterNet/blob/v0.5.6/LICENSE
- **The weights grant:** until 2026-11-06 the README's grant covered "All code"; the author's commit `7b14b895` made
  it "All code and model weights in this repository", and he closed four issues that asked (#697, #700, #709, #715)
  as fixed by it. The commit is on `main`, after the v0.5.6 tag, and covers the same `models/` files.
  https://github.com/Rikorose/DeepFilterNet/commit/7b14b895fe7fc42cab72b4a4c1e49c982bd6404b
- We take **MIT**, ship its text with "Copyright (c) 2021 Hendrik Schröter", and cite `7b14b895` (NOTICE.md
  draft, "DeepFilterNet3 noise reduction").
- **No GPL or LGPL.** The export uses DeepFilterNet's Python package (MIT OR Apache-2.0) and PyTorch at build time
  only; the graph runs on the app's ONNX Runtime 1.28.0 (MIT). libDF's Rust code isn't compiled into anything.
- Outputs: MIT/Apache put no terms on the cleaned audio.

## Provenance

PARTIAL. Speech and noise sources are named by Microsoft (DNS Challenge 4 repo at `5582dcf5`, the DNS3/DNS4
papers), and the record walks each folder: https://github.com/microsoft/DNS-Challenge/blob/5582dcf5ba43155621de72a035eb54a7d233af14/README.md.
Consented or volunteer-public speech throughout; no VoxCeleb in the main-track files; Freesound noise filtered to
CC0. Loose ends: the German forschergeist podcast part and a few M-AILABS licences (UNVERIFIED), DEMAND's licence
listed two ways (CC BY-SA 3.0 by Microsoft, CC BY 4.0 on Zenodo), and the AudioSet audio (above).

## Posture

Neutral: a noise suppressor has nothing to showcase or misuse in Max's sense. The author answered the weights
question only after months of silence, but answered it explicitly.

## Org track record

A university researcher's project (FAU Erlangen-Nürnberg, with WS Audiology co-authors). Last release v0.5.6
(2023-08-31); low activity since. No lawsuits, retractions or licence reversals found (record, 2026-11-06). A dormant
project is a maintenance note, not an ethics one: the weights are frozen, MIT, and our export is self-contained.

## Feasibility (secondary)

#166's bench: at 6 dB it was never significantly worse on English on any engine and helped in heavy noise; the phone
costs 4–8 % of a big core (`docs/benchmarks/2026-11-audio-cleanup.md`). The stateful export's parity and phone cost
are in the #169 report.

## Working demo

The bench's audio isn't public. Upstream's README (v0.5.6) links a video of the DF3 demo,
https://youtu.be/EO7n96YwnyE, and a DeepFilterNet2 Hugging Face space. Not opened tonight: UNVERIFIED that they still
resolve.
