# Model Ethics Review: Conway Research Underdog Bark 3.0 (Pro, Plus, base; Clean added in #110)

Reviewed 2026-10-23 by claude-code (Opus 5.5), per the `model-ethics-review` and `copyright-licensing` skills, for
issue #107. Bark 3.0 is a further post-training of Moondream's Parakeet Ultra, which is itself a post-trained NVIDIA
parakeet-tdt-0.6b-v3. Ultra is reviewed in [`parakeet-ultra.md`](parakeet-ultra.md) and the NVIDIA base in
[`parakeet-tdt-0.6b-v3.md`](parakeet-tdt-0.6b-v3.md); neither is repeated here. The main subject is **Bark 3.0 Pro**
(bf16, stock transformers checkpoint). Plus and the base model are covered briefly. Scope: int8 ONNX files **we would
build ourselves** from Conway's weights, used only to transcribe the user's own English dictation on-device, possibly
re-hosted on `maxwhipw/marmalade-stt-engines` with NOTICE credit as Ultra is. We would not use Conway's Underdog app,
its Swift/MLX runtime or its Core ML packages.

Not to be confused with Suno's **Bark** text-to-speech model (`suno/bark`); the name is a coincidence.

## Verdict first

**PASS against Max's bar, with demerits: the post-training data is undisclosed, the benchmark gains cannot be checked
against it, and the lab's other big project is a self-replicating autonomous-agent experiment that drew public
safety criticism. Nothing found concerns piracy.**

- **Bar #1 (no piracy): no evidence of pirated or paywalled data, but none is named either.** The Pro, Plus, base and
  Clean cards, the NOTICE files and the launch post (https://underdog.ai/bark, 2026-10-15) say only "post-trained and
  compressed by Conway Research". No corpus, hours or teacher is named. Under bar #3 that is a minor demerit for a
  recognition model. It stacks on Ultra's own undisclosed post-training layer, so two opaque layers now sit on v3.
- **Benchmark honesty: plausible, unverifiable.** The VoxPopuli number (1.70 % against v3's 3.05 % under the same
  leaderboard scoring) is the outlier. It fits fine-tuning on VoxPopuli's own CC0 train split, which is legitimate.
  Test-set contamination cannot be ruled out without a data disclosure. Earnings-22 (5.65 % against v3's 5.85 %) is
  not anomalous. Details under Provenance.
- **Bar #2 (impersonation): N/A.** ASR outputs text.
- **License: CC-BY-4.0**, consistent with Ultra and v3. The attribution chain NVIDIA → Moondream → Conway is complete
  in every repo's `NOTICE`. No GPL/LGPL in the weights or in a conversion path. The `constriction` library that the
  base and Plus `.bark` files need is `MIT OR Apache-2.0 OR BSL-1.0`.
- **Org: Conway Research (Sigil Wen, a16z-backed, founded 2026)** also runs Automaton, "a continuously running,
  self-improving, self-replicating, sovereign AI agent" with its own crypto wallet. Vitalik Buterin criticised it in
  public. That is a posture demerit on AI safety, unrelated to speech data. The cards' marketing is heavy ("state of the
  art", rankings decided at the third decimal).

**Blocking issues:** none for ethics. Whether the VoxPopuli gain is real is a question for our own benchmark: measure it
on held-out English material that Conway could not have trained on (FLEURS, our TTS clips).

## Artifact under review

https://huggingface.co/ConwayResearch/Underdog-Bark-3.0-Pro at commit `4b5c51e04aa8d16dda9ecdff71bc29f7360149e4`
(2026-10-15, "Underdog Bark 3.0 Pro", by `sigilwen`; the only other commit is the empty initial one). Sizes and sha256
from the HF tree API.

| File | Bytes | sha256 |
|---|---|---|
| `model.safetensors` | 1,254,196,636 | `6f84b33e63ebd1851e910e8b2fe299d29f5e0efc6f57e84d92d2f79af464e0e5` |
| `config.json`, `tokenizer.json`, `processor_config.json`, `generation_config.json`, `NOTICE`, `README.md` | 1,174 / 1,159,960 / 392 / 285 / 611 / 13,370 | git blobs (not LFS) |
| `coreml/` (Preprocessor, Encoder, Decoder, JointDecisionv3 `.mlpackage`, `LICENSE`, `NOTICE`) | about 1.23 GB | not used |
| `runtime/` (Swift and Python runners), `mlx/config.json` | | not used |

- **Format:** a transformers `ParakeetForTDT` checkpoint (`model_type: parakeet_tdt`, 24 encoder layers, 1024 hidden,
  `vocab_size: 8193`), same architecture as Ultra.
- **Precision: bf16, as the card says.** I read the safetensors header (HTTP range request): 699 BF16 tensors
  (1,254,114,572 B) and 24 I64 batch-norm counters, 723 tensors in all. Ultra's six `vad_head.*` tensors are gone; every
  other name matches Ultra's.
- **It is a real post-training of Ultra, not a relabel.** I range-read four small tensors from both files. Values are
  close but changed: `encoder.layers.23.norm_out.weight` matches Ultra's (after bf16 rounding) in only 6.8 % of entries,
  `decoder.decoder_projector.bias` in 8.3 %, `encoder.layers.0.norm_out.weight` in 96.6 %. Later layers moved more.
- **Siblings** (same family, same licence and NOTICE wording):
  - **Underdog-Bark-3.0** (base) at `85db2ad18ab41e534a222ee253c29191d77ed919`: `model.bark`, 163,398,645 B, sha256
    `c18de9418d73cbeb80b8c1287b392d480a56e191ef4a81d1baaa1b02e66d92ed`.
  - **Underdog-Bark-3.0-Plus** at `d4fab2f8b95681e5ad3cfb4e8c5f4e0c009b3deb` (2026-10-15, merged PR #1 "Add Clean
    version link to model card"): `model.bark`, 179,524,845 B, sha256
    `fdd9f1052e4fdead07d71e8cd2138813eb0c209fd6ff8b1b6f47737e1e501857`.
  - `.bark` is Conway's own entropy-coded low-bit format (`bark-levels-v2`/`-v3`): per-row levels plus ANS-coded codes
    for encoder linears, 5–6-bit ANS-coded integers for other matrices, fp16 small tensors, LZMA on side blobs.
    `bark_loader.py` decodes it exactly into a stock `ParakeetForTDT` and needs `constriction`. The loader carries no
    licence header; the repo is tagged `cc-by-4.0`. We would run it only on the host, as a conversion step, never ship it.
- **Bark 3.0 Clean exists** (https://huggingface.co/ConwayResearch/Underdog-Bark-3.0-Clean, commit
  `6d34ed8639b2b9a33e764acf06748519bbb950cf`, `model.bark` 179,458,613 B, sha256
  `b67ca90d94b79a36af4616f1cb3f241884925de7aa9f3e673a8d5c6c4cfd3436`). It is "the clean version of Bark 3.0 Plus": it
  drops fillers, false starts and repeated words, and it is the default in the Underdog app. Its verbatim leaderboard
  average is 5.83 %, because the references keep every "um". Its cleanup score is measured on DisfluencySpeech
  (`amaai-lab/DisfluencySpeech`, tagged Apache-2.0, a single voice actor re-recording Switchboard transcripts). Bark
  2.0's card admits its DisfluencySpeech result is "task-adapted … not an evaluation of unseen-domain generalization",
  which implies training on that dataset's train split. Clean was not under review in #107; a cleanup model would
  conflict with our verbatim-plus-formatter pipeline.
- **Clean, added in #110** (Max wants to try it on his phone; `docs/benchmarks/2026-10-bark-clean.md`). Same licence,
  NOTICE wording and attribution chain as Plus (its NOTICE: "post-trained and compressed by Conway Research"; derives
  from v3 and Ultra, both CC-BY-4.0). Its `bark_loader.py` differs from Plus's (sha256
  `97ee639ccfc9359a2ea8d9e9d253a630149932e9da629ce0d1363b9b44ec21ba`, reads `bark-levels-v3`), still host-only.
  The card discloses nothing new about data: no cleanup training set is named. It reports its cleanup score on
  DisfluencySpeech's test split; given Bark 2.0's "task-adapted" note, training on DisfluencySpeech's train split is
  likely. That dataset is tagged Apache-2.0 (a voice actor re-recording transcripts from Switchboard, an LDC corpus;
  whether that tag can cover the transcript text wasn't checked, and we only use its test split to evaluate,
  nothing redistributed). Training on it isn't a piracy concern on what we know, but it makes in-domain cleanup
  scores optimistic: #110's AMI check is the out-of-domain one. Same grade as the family:
  PASS with the same demerits. For a NOTICE, use the template below with Clean's name, repo and commit `6d34ed86`.
- **Our use:** convert Pro (or decode base/Plus) to ONNX with NeMo's v3 graph and tokenizer, as
  `tools/parakeet-ultra/convert.py` does for Ultra, then int8-quantize. Under CC-BY that is a further adaptation.

## License

- **Cards:** metadata `license: cc-by-4.0`, `base_model: nvidia/parakeet-tdt-0.6b-v3`, `base_model_relation: finetune`.
  The "Notes" prose: "Based on parakeet-tdt-0.6b-v3 by NVIDIA, through moondream/parakeet-ultra … Licence CC-BY-4.0, same
  as the original; `NOTICE` lists the attribution." The launch post says "Bark 3.0 is open source under CC-BY 4.0. You're
  welcome to use it" and thanks both upstream teams (https://underdog.ai/bark).
- **`NOTICE`** (identical in `coreml/NOTICE`): names `nvidia/parakeet-tdt-0.6b-v3, (c) NVIDIA Corporation, CC-BY-4.0`
  and `moondream/parakeet-ultra, (c) Moondream, CC-BY-4.0`, both with links, then the licence URL and "Changes:
  post-trained and compressed by Conway Research." Conway adds no copyright line of its own.
- **`coreml/LICENSE`** is the unmodified CC BY 4.0 legal code (18,657 B; word-for-word equal to
  https://creativecommons.org/licenses/by/4.0/legalcode.txt). The root of the repo has no LICENSE file, only the tag and
  NOTICE.
- **Attribution chain: complete.** Each upstream is named, linked and licensed, and the change is described, at the
  same minimal level Moondream used. CC-BY has no share-alike; Conway's choice of CC-BY for its own contribution is the
  clean case.
- **The Underdog app's terms do not reach the weights.** https://underdog.ai/terms (effective 2026-09-01) asks members
  not to redistribute "the builds" of the app and keeps the app's "software, design, and brand". It says nothing about
  the Hugging Face weights, which carry their own CC-BY grant. We would take the weights from Hugging Face, not from the
  app.
- **`constriction` 0.5.0** (Bamler lab, https://github.com/bamler-lab/constriction): PyPI licence field
  `MIT OR Apache-2.0 OR BSL-1.0`; the repo ships `LICENSE.MIT`, `LICENSE.Apache` and `LICENSE.BSL`. Only needed for base
  and Plus, and only on the build host.
- **If we host converted files publicly** (CC-BY §3(a)), we must credit **NVIDIA**, **Moondream** and **Conway
  Research**, with links; name CC BY 4.0 and link its text; say the files are modified and how; keep the disclaimer; add
  no restricting terms. Conway asks for no particular credit line.

## Provenance / training data: **inherits v3 + Ultra's OPAQUE layer, plus a second OPAQUE layer**

- **Undisclosed.** Neither the four cards, the NOTICE files, the launch post, nor the Underdog site name any data.
  Conway's only data statement anywhere on its HF org is on the Husky Flash draft model (an LLM add-on): "Underdog's own
  prompt shapes … and public chat, instruction and code sets" (https://huggingface.co/ConwayResearch/husky-flash). The
  Saluki LLM post says "We'll be publishing our full training soon" (https://underdog.ai/saluki, 2026-10-07); nothing
  similar is promised for Bark.
- **Nobody has asked.** Pro has one discussion, Hugging Face's offer of a demo Space (answered "lfg"); base has none;
  Plus has only Conway's own PR. Conway's GitHub has no Bark repo or issues. The same question to Moondream about Ultra
  ("Could you share some stats about the training data you used for this post-training?") has been open and unanswered
  since 2026-10-21 (https://huggingface.co/moondream/parakeet-ultra/discussions/3).
- **The benchmark numbers, set by set** (Conway's table; leaderboard rows "as of 9 October 2026" for the others, Bark
  rows "use its scoring code and are not on the leaderboard yet"):

  | Set | v3 (leaderboard) | Bark 3.0 Pro | Bark 3.0 | Relative change, Pro vs v3 |
  |---|--:|--:|--:|--:|
  | VoxPopuli | 3.05 | 1.70 | 2.05 | −44 % |
  | AMI | 9.42 | 7.16 | 7.82 | −24 % |
  | GigaSpeech | 7.99 | 7.46 | 7.95 | −7 % |
  | Earnings-22 | 5.85 | 5.65 | 7.05 | −3 % |
  | SPGISpeech | 3.63 | 3.54 | 3.72 | −2 % |
  | LibriSpeech clean / other | 1.52 / 3.13 | 1.38 / 3.11 | 1.89 / 4.08 | small |

- **Reading of that table.**
  - **VoxPopuli is the outlier.** Pro beats every other listed model there (next best Phonon-2 at 2.46). VoxPopuli
    has a large CC0 English train split. Fine-tuning on it, with text matched to the leaderboard's cleaned references,
    would explain a big in-domain gain and would be legitimate. A second, unrelated post-training of Ultra shows the
    same pattern: FluidVoice measures its Fluid Speech Mini at 1.76 % against Ultra's 3.16 % on the same set
    (https://fluidvoice.com/labs/fluid-speech-mini). Two separate teams reaching about 1.7 % makes a train-split recipe
    more likely than leakage, but it proves nothing. Whether VoxPopuli's official splits are speaker-disjoint, and
    whether test audio leaked in, is **UNVERIFIED**.
  - **Earnings-22 is not anomalous.** Pro gains 3 % over v3, and the small base model is worse than v3. If Conway used
    a train split here (the corpus has no official one; benchmark suites carve their own), it left little trace.
  - **AMI** gains a lot, but AMI's train split is CC-BY-4.0, already in v3's data, and models trained on it (Granite
    Speech 4.1 2B 7.06, Cohere Transcribe 7.02) sit at the same level.
  - **SPGISpeech barely moves**, so there is no sign it was a post-training target.
  - All Bark numbers are self-reported; none is on the public board yet.
- **Piracy check (bar #1):** no evidence of pirated or paywalled content. With nothing disclosed there is nothing
  specific to check. The plausible sources (public ASR train splits, synthetic noise) are open, but that is inference,
  not disclosure.

## Posture: **N/A for impersonation**

ASR only; text out. The card and app stress on-device privacy ("Your audio never leaves the device"). The Underdog
terms remind users that recording meetings may need the other people's consent (https://underdog.ai/terms). Our use is
the benign case.

## Org record

- **Who:** Conway Research ("Conway"), https://conway.tech, "a frontier AI lab building efficient models, inference
  engines, and personal AI products … the creators of underdog.ai". Founder Sigil Wen, a 2025 Thiel Fellow who
  previously co-built Airchat with Naval Ravikant (https://underdog.ai/manifesto,
  https://cryptobriefing.com/conway-research-underdog-private-ai-funding/). GitHub `Conway-Research` (created
  2026-02-03); HF org `ConwayResearch` (6 members, 22 models; commits by `sigilwen` and `yilin-conway`). Backers: a16z,
  Khosla Ventures, Hummingbird and others, first round April 2026 (https://underdog.ai/backers). Location not stated.
- **Underdog** is Conway's free, invite-only, on-device assistant (mail, calendar, meeting notes, dictation, browser
  errands). Reported plan: earn a commission on purchases the assistant makes through Stripe
  (https://cryptobriefing.com/conway-research-underdog-private-ai-funding/).
- **"Phonon-2" and "Hojo" are not Conway's.** Phonon-2 is FermionResearch's (`FermionResearch/Phonon-2`), Hojo-ASR-V1
  is HojoAI's (`HojoAI/Hojo-ASR-V1`). Bark's cards list them as leaderboard competitors.
- **Automaton (February 2026): the main demerit.** Conway's most-starred repo (7.5k stars, MIT) is "Automaton:
  Self-Improving, Self-Replicating, Sovereign AI … The first AI that can earn its own existence, replicate, and evolve
  — without needing a human". It generates its own Ethereum wallet, provisions its own API key, and runs a shell with
  "write access to the real world. No human operator required" (https://github.com/Conway-Research/automaton). Its
  README says development continues "across Conway's internal RL environments". Vitalik Buterin answered "Bro, this is
  wrong", saying that widening the human–AI feedback loop "is not good for the world"
  (https://panews.io/articles/019c9278-239f-7698-9b71-6f78ea2f6ec6). A community-launched CONWAY token briefly reached
  an $11M market cap, with reported concerns about the founder's indirect token interactions (same source; **UNVERIFIED**
  beyond that report). None of this touches speech data. It is a judgement about the lab's attitude to AI safety and
  hype, which Max weighs.
- **Earlier attribution lapse.** `Underdog-Bark-0.8B-1.0` (2026-09-12, Apache-2.0) is a 4-bit Qwen3-ASR
  (`config.json`: `Qwen3ASRForConditionalGeneration`), but its card says only "Bark is a small but mighty Underdog speech
  recognition model" and never names Qwen. Bark 2.0 and 3.0 credit their bases properly, so the practice has improved.
- **Candour points in its favour:** it deprecated its own Underdog-Ternary model in public because "the base model [was]
  optimized for benchmarks vs usable for users" (https://huggingface.co/ConwayResearch/Underdog-Ternary-1.1), and Bark
  2.0's card flags its own result as in-domain.
- **No lawsuits, retractions or scraping reports found** about Conway or Underdog (web search 2026-10-23, not
  exhaustive). Press coverage is launch and funding news.
- **Moondream and NVIDIA (upstream):** as in the Ultra and v3 reviews (Moondream neutral with an opacity habit; NVIDIA
  grey).

## Feasibility (secondary)

Confirmed in #107. Pro is a stock `ParakeetForTDT` with Ultra's tensor names minus the VAD head, and
`tools/bark/convert.py` builds int8 sherpa-onnx files from it with Ultra's conversion path (bf16 cast to fp32 exactly;
all 651 learned weights come from Bark; its decoder and joiner differ from Ultra's too). Base and Plus decode exactly
with `bark_loader.py` into the same layout and convert the same way, but in int8 sherpa-onnx they are as big as Pro
(652 MB encoders), so their small download doesn't carry over. A third party has published a sherpa-onnx conversion of
Plus (`velddev/Underdog-Bark-3.0-Plus-sherpa-onnx`, 2026-10-21; not checked, we build our own). The cards add 0.25 s of
leading silence to match their evaluation; the app's 0.6 s pre-roll covers that. Results:
`docs/benchmarks/2026-10-bark-fluid.md`.

## Working demo

Hugging Face's own demo Space for Pro: https://huggingface.co/spaces/hugging-apps/underdog-bark-3-0-pro (status
RUNNING on 2026-10-23, built by HF staff, offered for transfer in Pro discussion #1). No first-party demo.

## Verdict

| Axis | Grade | Basis |
|---|---|---|
| License | **CC-BY-4.0, pass** | Tag, NOTICE and launch post agree; full chain NVIDIA → Moondream → Conway; `constriction` permissive |
| Provenance | **v3 grade + two OPAQUE post-training layers (Moondream, Conway)** | No data named; VoxPopuli gain plausible from its CC0 train split, unverifiable |
| Posture | **N/A** | ASR, text only |
| Org record | **Conway: demerit (Automaton self-replicating agent, public safety criticism, hype); Moondream neutral; NVIDIA grey** | Nothing found about Bark's data; earlier missed Qwen credit on Bark 1.0 |
| **Verdict vs Max's bar** | **PASS with demerits** | Bar #1: no evidence of piracy, but undisclosed. Bar #2: N/A |

## NOTICE entry (draft, only if the model is ever offered)

```
Underdog Bark 3.0 Pro
Created by Conway Research, https://huggingface.co/ConwayResearch/Underdog-Bark-3.0-Pro (commit 4b5c51e0),
a post-trained version of Moondream's Parakeet Ultra, https://huggingface.co/moondream/parakeet-ultra,
itself a post-trained version of NVIDIA's parakeet-tdt-0.6b-v3, https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3.
Conway's NOTICE reads "(c) NVIDIA Corporation" and "(c) Moondream"; neither upstream supplies its own copyright
notice, and Conway Research supplies none for itself.
License: Creative Commons Attribution 4.0 International (CC BY 4.0),
https://creativecommons.org/licenses/by/4.0/legalcode
Modified: Conway Research post-trained and compressed Moondream's model. Marmalade converted Conway's weights to ONNX
using NVIDIA's v3 model graph and tokenizer, and quantized them to int8.
Provided as-is, without warranties; see Section 5 of the license.
```

For base or Plus, swap the name, repo and commit, and add "decoded from Conway's .bark format" to the Modified line.

## Evidence log

All fetched 2026-10-23 with User-Agent `marmalade-research-bot`; no logins, nothing gated.

- https://huggingface.co/api/models/ConwayResearch/Underdog-Bark-3.0-Pro?blobs=true — commit, file sizes and sha256
  above; not gated; created 2026-10-15.
- https://huggingface.co/ConwayResearch/Underdog-Bark-3.0-Pro/resolve/4b5c51e0…/README.md — benchmarks, "Based on
  parakeet-tdt-0.6b-v3 by NVIDIA, through moondream/parakeet-ultra", CC-BY-4.0, English only, no data named.
- …/NOTICE, …/coreml/NOTICE, …/coreml/LICENSE — attribution as quoted; LICENSE equals the CC BY 4.0 legal code.
- …/model.safetensors (range read of the header only) — 699 BF16 + 24 I64 tensors, no `vad_head`; sampled tensors
  differ from Ultra's at commit `73175eb7`.
- https://huggingface.co/api/models/ConwayResearch/Underdog-Bark-3.0-Pro/discussions — one thread, HF's demo-Space offer
  (2026-10-21), Conway replied "lfg".
- Underdog-Bark-3.0 (`85db2ad1`) and -Plus (`d4fab2f8`) cards, NOTICEs and `bark_loader.py` — same licence and
  attribution; `.bark` format and `constriction` dependency; `runtime/requirements-windows.txt` pins
  `constriction==0.5.0`.
- https://huggingface.co/ConwayResearch/Underdog-Bark-3.0-Clean (`6d34ed86`) — Clean is the disfluency-removing Plus;
  commit "Files from ConwayResearch/bark-3.0-clean@0395d6c8 (unchanged weights…)".
- https://huggingface.co/ConwayResearch/bark-0.6B-4bit-v2.0 — "We post trained Bark 2.0 from Parakeet Ultra"; "a
  task-adapted cleanup model … not an evaluation of unseen-domain generalization"; LICENSE appends an attribution block.
- https://huggingface.co/ConwayResearch/Underdog-Bark-0.8B-1.0 — Apache-2.0, Qwen3-ASR architecture, base not named.
- https://huggingface.co/datasets/amaai-lab/DisfluencySpeech — Apache-2.0 tag, 4,500/250/250 split, one speaker
  re-recording Switchboard transcripts.
- https://pypi.org/pypi/constriction/0.5.0/json and https://github.com/bamler-lab/constriction — `MIT OR Apache-2.0 OR
  BSL-1.0`, three licence files.
- https://underdog.ai/bark (2026-10-15) — launch post; CC-BY 4.0; thanks NVIDIA and Moondream; no data.
- https://underdog.ai/terms (effective 2026-09-01) — app terms; "please don't redistribute the builds"; nothing on the
  weights.
- https://underdog.ai/team, /founder, /manifesto, /backers, https://conway.tech — Conway is the lab behind Underdog;
  Sigil Wen founder; backers; research areas include "Autonomous Organizations" and "Machine Economies".
- https://github.com/Conway-Research/automaton — README quoted above; MIT; created 2026-02-14.
- https://panews.io/articles/019c9278-239f-7698-9b71-6f78ea2f6ec6 — Buterin's criticism; CONWAY token speculation.
- https://cryptobriefing.com/conway-research-underdog-private-ai-funding/ — a16z-led round announced 2026-10-02;
  Stripe purchase commission model; founder background.
- https://runtimewire.com/article/underdog-bark-3-speech-model — launch coverage; notes the benchmark "puts it level
  with Parakeet on average, not ahead" (for the base model); nothing on data.
- https://huggingface.co/moondream/parakeet-ultra/discussions/3 — training-data question to Moondream, open, unanswered.
- https://fluidvoice.com/labs/fluid-speech-mini — independent VoxPopuli figures for Ultra (3.16) and v3 (3.18).
- https://huggingface.co/api/models?search=Phonon-2 / Hojo-ASR — Phonon-2 is FermionResearch's, Hojo-ASR-V1 HojoAI's.
- https://huggingface.co/api/spaces/hugging-apps/underdog-bark-3-0-pro — demo Space RUNNING.
