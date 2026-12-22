# Does Omnilingual's int8 file lose accuracy? No (#267, stage 2, 2026-12-22)

**Question.** Omnilingual ASR 300M ships as `quantize_dynamic` int8, one scale per weight tensor. That recipe cost Parakeet Ultra
4 points outside English and Nemotron 3.5 about half a point ([`2026-12-quant-audit.md`](2026-12-quant-audit.md)). Would a finer 8-bit
build win anything back here? The 32-bit original (fp32) is the most any build can reach, so it was scored first.

## Answer

**There is nothing to win back.** Over 1,250 clips in 14 languages fp32 makes 0.07 points fewer character errors than the shipped
file (−0.07 (−0.14 … +0.01)), and Swahili, scored on words, isn't better either. No finer 8-bit build was made.

The rule, posted on #267 before the download, asked for one of:

| Condition | Result |
|---|---|
| pooled character error at least 0.5 lower with fp32, interval wholly below 0 | −0.07 (−0.14 … +0.01): no |
| at least two languages at least 1.0 better, each interval wholly below 0 | none; the best are Tamil −0.24 and Georgian −0.20: no |

## Per set

Error rates in percent on the texts the app shows: characters, except Swahili (words). Differences are fp32 minus shipped, with 95 %
paired intervals. The shipped file's numbers match the app's accuracy bars
(`EngineQuality.SCORES`), except Tamil's, whose bar comes from a smaller set of 50 clips.

| Set | Clips | Shipped int8 | fp32 | Difference (95 %) | Texts changed |
|---|---|---|---|---|---|
| svq-ta | 100 | 11.41 | 11.58 | +0.17 (−0.15 … +0.49) | 39 |
| svq-te | 100 | 16.23 | 16.32 | +0.09 (−0.40 … +0.55) | 38 |
| svq-kn | 100 | 14.84 | 14.77 | −0.07 (−0.40 … +0.20) | 29 |
| svq-gu | 100 | 13.98 | 14.16 | +0.18 (−0.28 … +0.65) | 41 |
| fleurs-ta-200 | 200 | 14.66 | 14.42 | −0.24 (−0.41 … −0.08) | 144 |
| fleurs-te | 50 | 11.31 | 11.25 | −0.06 (−0.31 … +0.20) | 28 |
| fleurs-kn | 50 | 6.11 | 6.09 | −0.02 (−0.17 … +0.14) | 18 |
| fleurs-gu | 50 | 6.93 | 6.95 | +0.02 (−0.13 … +0.17) | 21 |
| fleurs-mr | 50 | 13.42 | 13.23 | −0.19 (−0.55 … +0.14) | 38 |
| fleurs-ml | 50 | 9.07 | 8.94 | −0.13 (−0.33 … +0.05) | 26 |
| fleurs-ne | 50 | 13.66 | 13.77 | +0.11 (−0.10 … +0.32) | 33 |
| fleurs-pa | 50 | 14.21 | 14.15 | −0.06 (−0.44 … +0.30) | 39 |
| fleurs-as | 50 | 15.01 | 14.97 | −0.04 (−0.30 … +0.20) | 37 |
| fleurs-sd | 50 | 20.69 | 20.88 | +0.19 (−0.62 … +1.23) | 36 |
| fleurs-am | 50 | 11.61 | 11.68 | +0.07 (−0.21 … +0.36) | 27 |
| fleurs-my | 50 | 14.95 | 14.91 | −0.04 (−0.32 … +0.23) | 44 |
| fleurs-km | 50 | 22.91 | 22.94 | +0.03 (−0.26 … +0.33) | 44 |
| fleurs-ka | 50 | 7.06 | 6.86 | −0.20 (−0.38 … −0.03) | 27 |
| fleurs-sw | 50 | 23.86 | 24.06 | +0.20 (−0.61 … +1.02) | 18 |
| **pooled, characters** | 1,250 | 13.45 | 13.38 | −0.07 (−0.14 … +0.01) | |

Empty texts and runaways are the same in both; one more Sindhi text comes out in another script with fp32 (6 of 50 instead of 5).

## What is left for this engine

**Size only.** Its linear layers in 4 bits would bring the 366 MB download to roughly 220 to 250 MB (an estimate, not built). It is
the pick on every phone already, so no phone would newly get it. A 4-bit build can only keep or lose accuracy.

## Next: GigaAM Multilingual, for memory

It is the pick for Kazakh, Kyrgyz, Uzbek, Belarusian, Tajik, Azerbaijani and Armenian on every phone, and the largest file of any
engine recommended that widely (809 MB). Accuracy isn't the reason either: fp32 and int8 were within 0.1 points in Russian, Kazakh and Uzbek
in #207's parity check (50 clips each). But at 1,460 MB it fits only phones that report 3.6 GiB or more. Calibrated 4-bit blocks, as
Parakeet Ultra has, would take the file to about 500 MB and its memory to about 1,170 MB by the weights saved, which fits from
2.9 GiB. Both are estimates.

## Not measured

Speed and memory (nothing was built), a phone, and languages the app doesn't offer the engine for. FLEURS's train split is in the
model's training data; the four SVQ sets are not, and they show the same.

## Reproduce

fp32: `sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-v2-2026-02-05.tar.bz2` from sherpa-onnx's `asr-models` GitHub release, sha256
`946fed5734d1e3bc633c61ed3227139948a5356dac446379d4bc4ec27ed3cd1b`; its `model.onnx`
`32432a0afa53180d08553de33baec1a36a43141bded193a26bcf2bed0bcd9c13`, its `tokens.txt` the shipped one. Link them as
`fp32/model.int8.onnx` and `fp32/tokens.txt`. CPU: Ryzen AI Max+ 395 (AVX-512 VNNI), ONNX Runtime 1.28.0.

```sh
E=omnilingual-300m-ctc-v2
python -m asrbench.run --work .. --results results-267 --engine $E <sets>
python -m asrbench.run --work .. --results results-267 --engine $E --model-dir fp32 --variant fp32 <sets>
python -m asrbench.report_267 --work .. --results results-267 --engine $E --variants fp32 \
  --characters ta,te,kn,gu,mr,ml,ne,pa,as,sd,am,my,km,ka --json OUT <sets>
```
