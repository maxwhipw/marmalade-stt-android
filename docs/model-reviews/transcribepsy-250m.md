# Model Ethics Review: Tether TranscribePsy-250M-EU

Reviewed 2026-10-23 by claude-code (Opus 5.5), per the `model-ethics-review` and `copyright-licensing` skills, for
issue #102 (from public GitHub #6). TranscribePsy is a pruned and distilled NVIDIA parakeet-tdt-0.6b-v3. Everything
about the NVIDIA teacher (Granary, NVIDIA's org record) is in [`parakeet-tdt-0.6b-v3.md`](parakeet-tdt-0.6b-v3.md) and
is not repeated here. Scope: int8 ONNX files **we would build ourselves** from Tether's checkpoint, used only to
transcribe the user's own dictation on-device. We would not use Tether's `qvac-fabric-speech.cpp` engine, GGUF or
Core ML builds, or the QVAC SDK.

## Verdict first

**PASS against Max's bar. Provenance is better than its teacher's. The demerits are the developer's financial record,
which has nothing to do with its AI data, and the teacher's (NVIDIA's) grey record, which it inherits as v3 did.**

- **Bar #1 (no piracy): no evidence of pirated or paywalled data, and the data is fully named.** The CAFE paper lists all
  ten training corpora with hours per language. All are public research datasets (VoxPopuli, YODAS, MLS, Common Voice
  v25, Libri-Light, NSC, Europarl-ASR, LibriSpeech, AMI, VCTK). Tether **dropped** the two teacher sources with
  redistribution risk, YouTube-Commons and the paid LDC corpus Fisher, "because we plan to release our model".
- **Bar #2 (impersonation): N/A.** ASR outputs text.
- **License: Apache-2.0 for Tether's contribution, on top of NVIDIA's CC-BY-4.0.** The student is initialized by
  structured pruning of the teacher's weights, so it is an **adaptation** of parakeet-tdt-0.6b-v3. Both obligations
  apply (see License). No GPL/LGPL in the weights or in our conversion path.
- **Org: Tether is a stablecoin issuer with two 2021 regulatory settlements for misrepresenting its reserves**, and the
  UN has named USDT a money-laundering vehicle of choice in Southeast Asia. That is a real demerit on honesty in its
  finance business. Its AI unit (QVAC) has a good open-data record so far, and nothing found concerns its AI data.

**Blocking issues:** none. The head's desk note said the card lists no data source; that is only half right. The card's
"Licensing" section names the corpora, and the paper's Appendix C gives the full breakdown.

## Artifact under review

https://huggingface.co/qvac/TranscribePsy-250M-EU at commit `49d2b21e72018798a755c0cbe5ebb4fefe2384a1` (2026-10-15,
"update links and citation"; the only other commit is `100886fa8c`, "Initial release", 2026-10-13). Sizes and sha256
from the HF tree API; they match the repo's own `SHA256SUMS`.

| File | Bytes | sha256 |
|---|---|---|
| `TranscribePsy-250M-EU.nemo` | 1,016,791,040 | `84b06a5807e61cac873a85b5f80a1c29573153266d1c31022f2d0448237f9927` |
| `adapters.safetensors` | 1,985,152 | `c7023d491655c21028a8b09d84b260e7f92ba5051bf900cbfe0e5facb047598b` |
| `model.safetensors` | 1,015,921,896 | `4e3483bba93de01f09407d0d631cbcd8a5a43685d0da0f5e095e5725b4d7a014` (same weights as the .nemo; not used) |
| `language_gate.safetensors` | 1,982,388 | `9049ac1cbbd484a85388184682ce3fd56d56d5c7a4b779c14b743d97c7970d18` (English/other gate; not used) |
| `inference.py`, `inference_gated.py`, `eval/`, `ATTRIBUTIONS.md`, `README.md` | | Apache-2.0 scripts and docs |

- **Format:** a NeMo FastConformer-TDT checkpoint: 24 encoder layers at 640 dims (the teacher has 1024), the same
  transducer decoder and joiner shape, float32. The card counts 254.45M parameters with 0.50M of adapters; NeMo
  reports 253.92M for the checkpoint without them (our export report).
- **Two paths (CAFE).** English runs through the bare trunk. Every other language adds six small residual bottleneck
  adapters (`x + up(gelu(down(x)))`) after encoder layers 3, 7, 11, 15, 19 and 23. They ship in `adapters.safetensors`
  and are attached at inference by forward hooks in `inference.py`. The paper says English output is bit-identical
  without them. The optional `language_gate` picks the path when the language is unknown.
- **Our conversion** (`tools/transcribepsy/export.py`, #102): NeMo restores the `.nemo`, the adapters are folded into the
  encoder graph for the non-English export, and the transducer is exported with NeMo's `.export()` and int8-quantized
  as k2-fsa quantizes v3, except that the joiner is quantized per channel (v3's per-tensor joiner makes this model
  drop words). Under CC-BY that is a further adaptation.

## License

- **Card:** metadata `license: apache-2.0`. The "Licensing" prose: "This model … is licensed by Tether Data, S.A. de C.V.
  under the Apache 2.0 license. … this model is a version of the parakeet-tdt-0.6b-v3 … which is licensed under the
  CC-BY-4.0 license", and "the parakeet-tdt-0.6b-v3 model was used as a teacher model". `ATTRIBUTIONS.md` repeats this
  and reproduces the license texts. The GitHub engine repo `tether-ai-research/qvac-transcribepsy` is Apache-2.0 (GitHub
  API). The repo has no LICENSE or NOTICE file and no "Copyright …" line; the licensor is named as Tether Data, S.A. de
  C.V.
- **Is Apache-2.0 allowed on a CC-BY adaptation?** Yes. CC-BY-4.0 has no share-alike. §3(b) lets an adapter apply its
  own license to its contribution as long as it does not stop recipients complying with CC-BY; Apache-2.0 does not.
  But the CC-BY obligations toward NVIDIA **survive**: the pruned weights descend from NVIDIA's. Tether credits NVIDIA,
  links v3 and names CC-BY-4.0, which meets the minimum. Its "indicate modifications" is "pruned and trained".
- **What we would owe if we hosted converted files** (as with Ultra, #39):
  - **CC-BY-4.0 (NVIDIA):** credit NVIDIA and link v3; name CC BY 4.0 and link its text; say the files are modified and
    how (pruned and distilled by Tether; converted by us to ONNX with the adapters folded in, and quantized to int8);
    keep the disclaimer; add no restricting terms.
  - **Apache-2.0 (Tether):** include the Apache-2.0 text, state our changes (§4(b)), keep Tether's attribution. There is
    no upstream NOTICE file to pass through (§4(d)).
- **Dataset licences** listed by Tether: YODAS-Granary CC-BY-3.0, Granary CC-BY-4.0, VoxPopuli CC0, Libri-Light MIT,
  MLS CC-BY-4.0, AMI CC-BY-4.0, LibriSpeech CC-BY-4.0, NSC Singapore Open Data Licence 1.0, VCTK ODC-BY 1.0,
  Europarl-ASR CC-BY-4.0 with European Parliament reuse terms, Common Voice 25 CC0. None is NC or share-alike. A model
  trained on them is not generally a copy of them, but a NOTICE entry should point at Tether's `ATTRIBUTIONS.md` for
  that list.
- **The paper** (arXiv 2610.19134) is itself CC BY 4.0 (arXiv licence field).
- **GPL/LGPL: none** in the weights or the export path (NeMo, onnx and onnxruntime are Apache-2.0/MIT).

## Provenance: **DISCLOSED-SCRAPED (license-filtered), a cleaner subset of v3's data**

The card's Licensing section names the corpora. The CAFE paper (Liu et al., Tether AI Research, 2026-10-13,
https://arxiv.org/abs/2610.19134, §6 "Setup" and Appendix C, Tables 7–8) gives the breakdown: 116.9M utterances,
564,101.6 h, 25 languages, 10 corpora.

| Corpus | Hours | Share | Notes |
|---|---|---|---|
| VoxPopuli | 373,686 | 66.2% | European Parliament recordings, CC0. Mostly the unlabelled part, labelled with Granary pseudo-labels |
| YODAS (via YODAS-Granary) | 104,306 | 18.5% | YouTube videos filtered to Creative Commons at download; Granary pseudo-labels. See the v3 review for YODAS's withheld video IDs |
| MLS | 50,686 | 9.0% | LibriVox audiobooks, CC-BY-4.0 |
| Libri-Light | 23,735 | 4.2% | LibriVox, MIT; Granary pseudo-labels |
| Common Voice v25 | 6,492 | 1.2% | Consenting volunteers, CC0. Train split enlarged with validated clips, then deduplicated against test by clip, speaker and transcript |
| NSC, Europarl-ASR, LibriSpeech, AMI, VCTK | 5,193 | 0.9% | English-only. Licences as listed above |

- **Labels:** VoxPopuli, YODAS and Libri-Light use Granary's pseudo-labels (machine transcripts; per the v3 review,
  Whisper large-v3 based). The student is also distilled from the teacher's output distributions (KL on labels and
  durations) and, for non-English, from its features (CKA through the adapters).
- **Left out on purpose:** "Because we plan to release our model, and to avoid commercial-use and redistribution risks,
  we leave out YouTube-Commons and Fisher" (Appendix C). That removes the paid LDC corpus that was the teacher's main
  licensing grey.
- **Test hygiene:** "No development or test data is used for training … we follow the official splits" (Appendix C).
  FLEURS is not in the training data. AMI and LibriSpeech *train* splits are, so their test sets are in-domain, as they
  are for v3.
- **Nobody has asked yet.** The HF community tab has 0 discussions; the GitHub repo has 0 issues (2026-10-23). The model
  is ten days old.
- **Teacher influence:** knowledge distillation transfers the teacher's behaviour, so the student also inherits
  whatever v3 learned from its own data (including YouTube-Commons and NeMo ASR Set 3.0). v3 passed with a grey demerit;
  this student cannot be cleaner than that in spirit, but its own training set is.

**Piracy check (Max's bar #1):** no evidence of pirated or paywalled content. YouTube CC flags are uploader-declared, so
mislabelled re-uploads inside YODAS are possible and **UNVERIFIED**, as for v3.

## Posture: **N/A for impersonation**

ASR only; text out. The card's intended use is "voice notes, dictation, meeting capture, accessibility captioning", and
the release post stresses on-device privacy ("the audio never leaves the device"). It has a copyright-complaint
contact (data-apps@tether.io) and a "not for safety-critical use" limitation. Our use is the benign case.

## Org track record

- **Tether (Tether Holdings / Tether Data, S.A. de C.V.): negative on financial honesty, unrelated to AI data.**
  - CFTC, October 2021: $41M penalty for "untrue or misleading statements" that USDT was fully backed by fiat; reserves
    were sufficient on only 27.6% of days in a 26-month sample
    (https://www.ledgerinsights.com/cftc-fines-tether-stablecoin-41m-for-misrepresentation/,
    https://fortune.com/2021/10/15/tether-crypto-stablecoin-fined-reserves).
  - New York Attorney General, February 2021: $18.5M settlement (no admission) over moving funds to cover an $850M
    Bitfinex loss and misrepresenting reserves; barred from trading with New Yorkers
    (https://www.cnbc.com/2021/02/23/tether-bitfinex-reach-settlement-with-new-york-attorney-general.html).
  - UNODC, January 2024: USDT on Tron is "a preferred choice for regional cyber fraud operations and money launderers"
    in East and Southeast Asia. Tether disputed the report and points to its address freezes
    (https://www.forbes.com/sites/roberthart/2024/01/15/tether-cryptocurrency-becoming-preferred-choice-among-money-launderers-and-scammers-un-warns/,
    https://cointelegraph.com/news/tether-challenges-report-illicit-activity-usdt).
- **QVAC (its AI unit): positive so far.** Its releases are Apache-2.0 and mostly publish their data: the TranslatePsy
  African translation models ship "plus training data", and Genesis III is an open 191B-token synthetic corpus
  (GitHub `tether-ai-research`, repo descriptions; https://huggingface.co/qvac). This release names every corpus and
  dropped the risky ones. No lawsuits, retractions or scraping reports about QVAC found (quick sweep, not exhaustive).
- **What this means for us:** we would run Tether's weights, not its software, SDK or wallet products, and nothing
  phones home. The demerit is reputational: Marmalade would credit "Tether" in its NOTICE and licenses screen. Max
  decides whether that association matters.

## Feasibility (secondary)

Same FastConformer-TDT transducer as Parakeet, so sherpa-onnx runs it as a NeMo transducer. The one wrinkle is the
adapters: non-English needs an encoder with them folded in, while Tether routes English around them. The benchmark
(`docs/benchmarks/2026-10-transcribepsy.md`) measures what English loses through the adapter encoder (a lot: AMI
23.5 vs 11.7 % WER), so one encoder can't serve both.

## Working demo

No first-party hosted demo. Tether's numbers are self-reported (Open ASR Leaderboard protocol; the GGUF EU-sub build on
six phones). Our own host benchmark is the check.

## Verdict

| Axis | Grade | Basis |
|---|---|---|
| License | **Apache-2.0 (Tether) on CC-BY-4.0 (NVIDIA), pass** | Tag and prose agree; teacher credited; both sets of obligations apply to redistribution |
| Provenance | **DISCLOSED-SCRAPED (license-filtered), all corpora named** | 10 public corpora with hours; YouTube-Commons and Fisher deliberately excluded; pseudo-labels from Granary |
| Posture | **N/A** | ASR, text only |
| Org track record | **Tether negative (financial misrepresentation, 2021 settlements); QVAC positive; NVIDIA grey (teacher)** | Nothing found about Tether's AI data |
| **Verdict vs Max's bar** | **PASS (org demerit)** | Bar #1: no evidence of piracy, cleaner than v3. Bar #2: N/A |

## NOTICE entry (draft, only if the model is ever offered)

```
TranscribePsy-250M-EU
Created by Tether AI Research (Tether Data, S.A. de C.V.), https://huggingface.co/qvac/TranscribePsy-250M-EU
(commit 49d2b21e), licensed under the Apache License 2.0.
It is a pruned and distilled version of NVIDIA's parakeet-tdt-0.6b-v3,
https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3, licensed under Creative Commons Attribution 4.0
International (CC BY 4.0), https://creativecommons.org/licenses/by/4.0/legalcode.
No copyright notice is supplied with either model. Training-data attributions: see ATTRIBUTIONS.md in Tether's repo.
Modified: Marmalade converted the model to ONNX, folding Tether's language adapters into the encoder,
and quantized it to int8.
Provided as-is, without warranties; see Section 5 of CC BY 4.0 and Sections 7–8 of the Apache License 2.0.
```
