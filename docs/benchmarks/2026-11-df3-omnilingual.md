# DeepFilterNet3 at 6 dB on Omnilingual ASR: Tamil, Gujarati, Kannada, Telugu, November 2026 (#169)

#172 set where "Reduce background noise" (DeepFilterNet3, attenuation capped at 6 dB, after SoftAgc
and before Silero) starts on, per language, on the engines the app recommended then
([2026-11-df3-languages.md](2026-11-df3-languages.md)). Tamil came out on, measured on Whisper turbo.
Since #184 the app recommends Omnilingual ASR for Tamil, Gujarati, Kannada and Telugu
([2026-11-omnilingual-engine.md](2026-11-omnilingual-engine.md)), so before the default is wired to
anything, this reruns #172's test for those four languages on Omnilingual. Gujarati, Kannada and
Telugu were not in #172 at all (off, as untested).

Full tables: [2026-11-df3-omnilingual-tables.md](2026-11-df3-omnilingual-tables.md).

**Answers:**

- **Tamil stays on.** On Omnilingual, DF3 was never significantly worse in any cell, lost no first or
  last words and didn't harm the end-of-dictation gate. Road noise at 5 dB improved by 2.9 points.
- **Gujarati is on (new).** Nothing was a loss. Road noise at 0 dB improved by 3.0 points and SVQ traffic by
  4.1.
- **Kannada is off.** SVQ's quiet recordings got worse with DF3: +5.3 WER points [+3.2, +7.4], and
  that survives Holm's correction. SVQ traffic was +2.3 before the correction. Like #172's four
  languages that lost only on SVQ (ja ko id ur), DF3 does well on Kannada's added noise: road 0 dB −4.0.
  Wrong-script output doesn't explain the loss: after the fold, 17 of the 200 DF3 texts are still partly
  in another script, against 14 today.
- **Telugu is off.** Its first run "needed more": the SVQ background-speech cell lost last words
  (+5.5 points, significant only before Holm's correction). As the rule says, that cell was rerun at
  400 clips and judged before the correction. Both its WER (+1.9 [+0.0, +3.8]) and its last-word
  deletions (20 → 24 %) stayed significantly worse. Road noise improved: 0 dB −3.2, 5 dB −2.4.
- **The end-of-dictation gate gets no worse in any of the four.** The one significant rise is Gujarati's
  clean median end delay, 1.24 → 1.26 s, far under the 0.25 s that counts as a loss. As in #172, DF3 ends dictations sooner in steady noise
  (road 5 dB median end delay 1.89 → 1.38 s in Tamil, 2.12 → 1.60 s in Gujarati). Fewer dictations fail
  to end while a TV plays (Gujarati 67 → 46 %), and early ends fall in road noise at 0 dB (Kannada
  14 → 5 %).

**The rule for #169** (`NoiseReduction.DEFAULT_ON_LANGUAGES`): #172's 31 languages (Tamil confirmed)
plus Gujarati. Off: fr de ja tr ko id sk ur kn te, and every language not tested.

| language | verdict | Δ clean | Δ road 0 dB | the loss (raw; * survives Holm; † rerun cell, judged before Holm) |
|---|---|---|---|---|
| Tamil | **on** | +0.6 [−0.9, +2.4] | −1.5 [−3.3, +0.2] | |
| Gujarati | **on** | +0.3 [−0.3, +0.9] | −3.0 [−4.2, −1.9] | |
| Kannada | **off** | −0.2 [−1.0, +0.7] | −4.0 [−5.6, −2.5] | SVQ clean WER +5.25*; SVQ traffic WER +2.34 |
| Telugu | **off** | −0.3 [−1.1, +0.5] | −3.2 [−4.6, −1.9] | SVQ background speech WER +1.93†, its last-word deletions +4.0† |

Scored on the texts as the app shows them: Omnilingual's texts go through the app's Indic script fold
(#184), which `df3_langs` now applies before scoring. Scored on the raw texts, Tamil and Gujarati were on
and Kannada off too (its SVQ-clean loss +5.57 instead of +5.25). Telugu's rerun was scored only on the
folded texts.

## Method

#172's pipeline, cells, scoring and decision rule unchanged (`tools/asr-bench/asrbench/df3_langs.py`,
whose `LANGS` now lists the four languages on Omnilingual ASR; the phases through `run_166.sh`'s queue):

- **Candidates:** today (`softagc`) and DF3 capped at 6 dB after SoftAgc (`df3-al6`, the `deep-filter`
  0.5.6 binary, its delay compensated). Since #176 the harness's SoftAgc is the app's current one
  (0.3 dB/s release, +20 dB ceiling), so both candidates are today's app with and without DF3; #172 ran
  the SoftAgc before #176.
- **Engine:** Omnilingual ASR 300M CTC v2, int8 (the app's files, engines-repo v17), through the app's
  offline loop. Whisper turbo's fallback rows were not rerun (they decide nothing).
- **Cells**, per language, from FLEURS's test split (seed 172): clean and road noise at 0 dB (200 clips
  each), road and kitchen noise at 5 dB and a TV in the language at 5 dB (100 each); SVQ's real phone
  recordings in quiet, with background speech, with media and in traffic (200 each; Tamil's background
  speech cell 400, as #172's rerun left it; Telugu's 400 after its rerun). Tamil's corpus rows are #172's,
  checked row for row.
- **Scoring:** WER after `score.normalise_world` (combining marks kept, so Indic words stay whole) on
  the texts after the app's Indic script fold (`df3_langs.app_rows`),
  Δ = DF3 − today with a 95 % paired bootstrap interval; the share of utterances whose first or last word
  was deleted; and the end-of-dictation gate (Pause 1.2 s): early ends, missed ends and the median end
  delay, against #166's reference and the DF3 reference. Holm's correction per language over all of its
  tests. **On** when nothing is a loss; **off** when a loss survives Holm; **needs more** when a loss is
  significant only before it (#172's rule, stated there before its run).

## Limits

- **FLEURS flatters Omnilingual:** it was trained on FLEURS's train split (#180). The test split's
  sentences are different recordings, and the comparison is paired (the same clips with and without DF3),
  so Δ holds; the absolute error rates are lower than on unseen speech. SVQ is held out.
- **Read speech with added noise, plus SVQ's real recordings;** a desktop x86 CPU, not a phone (int8
  kernels round differently on Arm; the comparison is paired on one CPU). The phone cost is #169 step 1's
  (Pixel 6a: 4–5 % of a core alone, about 8 % next to an engine).
- The end-of-dictation gate doesn't depend on the engine; it was rerun here because the SoftAgc changed.

## Credits and licences

- DeepFilterNet3 (Schröter et al.), MIT / Apache-2.0: the `deep-filter` 0.5.6 binary.
- Omnilingual ASR (Meta), Apache-2.0: k2-fsa's int8 sherpa-onnx export.
- FLEURS (Google, CC BY 4.0); Google Simple Voice Questions (SVQ), CC BY 4.0; FSD50K (CC0 / CC-BY);
  MUSAN music (OpenSLR 17; public domain and CC-BY files only); BUT ReverbDB / ADREAM / OK5 room
  impulse responses (CC-BY 4.0). Evaluation only; no audio is committed.
