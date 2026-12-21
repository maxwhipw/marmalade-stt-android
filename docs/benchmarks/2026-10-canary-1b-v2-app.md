# Canary 1B v2 in the app, October 2026 (#112)

#112 adds NVIDIA's Canary 1B v2 as a user engine (Max, 2026-10-24: "do canary 1B for those 13 languages"),
recommended for the 13 languages where #109 found it clearly more accurate than Parakeet Ultra
(`2026-10-canary-1b-v2.md`). The app ships `tools/canary-1b-v2/export.py --matmul-only`'s files (the encoder
quantized on its MatMul nodes only, its Conv layers fp32; release `v12` of the engines repo), which #109 had
measured on three sets only. This run measures them on all of #109's sets, with the app's sherpa-onnx patches
0001–0009, on the host harness (`tools/asr-bench`: the app's session pipeline, VAD and sherpa-onnx build), and
on a Pixel 6a: the speed bench and Latvian and Greek clips through the app's decode path. Tables from
`python -m asrbench.report_112` (`tools/asr-bench/run_112.sh`), which also wrote `2026-10-canary-1b-v2-app.json`
next to this file; the phone's result files are in `2026-10-canary-1b-v2-app/`.

## Result

**The shipped files are better than #109's everywhere it matters**: pooled over FLEURS in all 25 languages
(errors / words, Greek with ς) 11.95 % against 13.25 % for #109's k2-fsa-recipe files and 16.28 % for Ultra.
Better than the k2-fsa files on 12 sets (bold), worse on one (FLEURS-it, +0.85). Against Ultra they are
clearly better in the 13 languages #109 named and now also in **Polish (−2.0), Hungarian (−6.3) and
Bulgarian (−2.0)**, which the app does not recommend it for (the list is Max's decision; the head's call
whether to ask). Still worse than Ultra: Ukrainian (+5.7), Russian (+1.2), Italian (+1.7), and AMI's meeting
English (+3.2). The loops #109 saw are gone (1 in 3,550 clips, AMI; runaways are the normaliser's
parenthesis cases, as in #109, plus one FLEURS-hr).

| Set | n | shipped (MatMul-only) | k2-fsa recipe | Ultra | shipped − k2-fsa | shipped − Ultra | Loops | Runaways | `<unk>` clips |
|---|---|---|---|---|---|---|---|---|---|
| ls-clean | 200 | 1.51 ±0.45 | 1.56 | 1.43 | -0.05 (-0.31 … +0.23) | +0.07 (-0.27 … +0.41) | 0 | 0 | 0 |
| ls-other | 200 | 3.86 ±0.87 | 4.51 | 4.61 | **-0.65** (-1.30 … -0.06) | -0.74 (-1.65 … +0.09) | 0 | 0 | 0 |
| ami-ihm | 200 | 12.33 ±1.88 | 13.49 | 9.09 | **-1.16** (-2.31 … -0.11) | **+3.24** (+1.96 … +4.51) | 1 | 0 | 0 |
| fleurs-en | 200 | 6.41 ±1.21 | 6.39 | 6.88 | +0.02 (-0.45 … +0.52) | -0.47 (-1.09 … +0.14) | 0 | 0 | 0 |
| vox-en | 100 | 5.44 ±1.41 | 5.62 | 5.76 | -0.19 (-0.90 … +0.56) | -0.33 (-1.50 … +0.58) | 0 | 0 | 0 |
| fleurs-es | 50 | 3.85 ±1.59 | 4.35 | 3.60 | -0.50 (-1.84 … +0.74) | +0.25 (-0.71 … +1.27) | 0 | 0 | 0 |
| fleurs-de | 50 | 5.88 ±2.21 | 6.72 | 6.21 | -0.84 (-2.30 … +0.44) | -0.34 (-1.50 … +0.84) | 0 | 0 | 0 |
| fleurs-fr | 50 | 7.16 ±3.33 | 7.86 | 8.09 | -0.69 (-1.80 … +0.41) | -0.92 (-2.36 … +0.46) | 0 | 1 | 0 |
| vox-es | 100 | 6.06 ±1.98 | 6.13 | 6.39 | -0.07 (-1.04 … +0.92) | -0.33 (-1.41 … +0.71) | 0 | 0 | 0 |
| vox-de | 100 | 9.97 ±2.03 | 9.80 | 9.97 | +0.17 (-0.95 … +1.36) | +0.00 (-1.38 … +1.43) | 0 | 0 | 0 |
| vox-fr | 100 | 8.47 ±2.51 | 8.51 | 8.24 | -0.04 (-0.86 … +0.85) | +0.24 (-0.54 … +1.16) | 0 | 0 | 0 |
| fleurs-it | 100 | 5.58 ±1.54 | 4.73 | 3.92 | **+0.85** (+0.16 … +1.70) | **+1.66** (+0.69 … +2.70) | 0 | 0 | 0 |
| fleurs-pt | 100 | 6.23 ±2.26 | 6.53 | 6.58 | -0.31 (-0.87 … +0.22) | -0.35 (-1.09 … +0.31) | 0 | 0 | 0 |
| vox-it | 100 | 14.62 ±3.89 | 15.43 | 16.30 | -0.81 (-1.70 … +0.10) | **-1.68** (-2.65 … -0.81) | 0 | 0 | 0 |
| fleurs-pl | 100 | 8.10 ±1.94 | 9.72 | 10.10 | **-1.62** (-2.67 … -0.57) | **-2.00** (-3.39 … -0.51) | 0 | 0 | 0 |
| fleurs-nl | 100 | 8.29 ±1.90 | 8.96 | 10.33 | **-0.67** (-1.28 … -0.04) | **-2.04** (-3.04 … -1.03) | 0 | 0 | 0 |
| fleurs-sv | 100 | 13.99 ±2.87 | 14.92 | 18.31 | -0.93 (-2.02 … +0.14) | **-4.32** (-6.15 … -2.67) | 0 | 0 | 0 |
| fleurs-cs | 100 | 12.29 ±2.54 | 13.17 | 18.21 | **-0.88** (-1.58 … -0.16) | **-5.92** (-8.33 … -3.71) | 0 | 0 | 0 |
| fleurs-uk | 100 | 14.43 ±2.30 | 15.45 | 8.69 | -1.02 (-2.30 … +0.22) | **+5.74** (+3.66 … +7.81) | 0 | 0 | 1 |
| fleurs-ru | 100 | 10.88 ±2.37 | 11.63 | 9.68 | -0.75 (-1.74 … +0.20) | **+1.20** (+0.05 … +2.37) | 0 | 0 | 3 |
| fleurs-fi | 100 | 10.92 ±2.61 | 11.87 | 16.04 | -0.95 (-2.27 … +0.51) | **-5.11** (-6.94 … -3.27) | 0 | 0 | 0 |
| fleurs-ro | 100 | 8.98 ±1.97 | 11.01 | 16.43 | **-2.03** (-2.97 … -1.15) | **-7.45** (-9.18 … -5.91) | 0 | 0 | 0 |
| fleurs-el | 100 | 19.16 ±3.35 | 18.61 | 38.22 | +0.54 (-2.81 … +2.91) | **-19.07** (-21.95 … -16.34) | 0 | 0 | 0 |
| fleurs-hu | 100 | 15.88 ±3.18 | 27.69 | 22.15 | **-11.81** (-27.95 … -3.28) | **-6.27** (-8.57 … -4.07) | 0 | 0 | 0 |
| fleurs-bg | 100 | 10.50 ±2.08 | 11.08 | 12.49 | -0.58 (-1.46 … +0.25) | **-1.98** (-3.74 … -0.24) | 0 | 0 | 0 |
| fleurs-hr | 100 | 11.67 ±3.10 | 12.41 | 16.42 | -0.74 (-1.96 … +0.47) | **-4.75** (-6.97 … -2.55) | 0 | 1 | 0 |
| fleurs-da | 100 | 15.94 ±3.30 | 17.70 | 24.06 | **-1.76** (-3.08 … -0.54) | **-8.12** (-10.34 … -5.98) | 0 | 0 | 0 |
| fleurs-et | 100 | 14.99 ±2.59 | 16.89 | 20.69 | **-1.90** (-3.07 … -0.79) | **-5.69** (-7.87 … -3.35) | 0 | 0 | 0 |
| fleurs-lv | 100 | 17.03 ±3.21 | 19.93 | 30.71 | **-2.90** (-4.72 … -1.16) | **-13.67** (-16.27 … -11.03) | 0 | 0 | 0 |
| fleurs-lt | 100 | 17.06 ±2.54 | 18.08 | 26.21 | -1.02 (-2.54 … +0.29) | **-9.15** (-12.13 … -6.39) | 0 | 0 | 0 |
| fleurs-mt | 100 | 30.69 ±4.43 | 33.11 | 32.03 | -2.42 (-5.64 … +0.74) | -1.34 (-5.36 … +2.49) | 0 | 1 | 0 |
| fleurs-sk | 100 | 10.25 ±2.93 | 11.06 | 14.21 | -0.81 (-1.93 … +0.10) | **-3.96** (-5.70 … -2.25) | 0 | 0 | 0 |
| fleurs-sl | 100 | 13.85 ±2.33 | 14.98 | 30.60 | -1.13 (-2.84 … +0.19) | **-16.75** (-20.83 … -13.29) | 0 | 0 | 0 |

WER %, normalised (Whisper's normaliser), raw engine output except Greek, where every word-final `<unk>` after a
Greek letter is ς, as the app's transcriber writes it (`unkAsFinalSigma`); ± the 95 % bootstrap half-width;
differences paired over utterances (2000 resamples, bold where the interval excludes 0). "k2-fsa recipe" is
#109's fixed-decoder run of the k2-fsa recipe's files (`@nemopos`), Ultra #109's run of the app's files. FLEURS
50 clips for es/de/fr, 100 elsewhere.

## The app's quality data

`EngineQuality.SCORES` (`app/src/main/java/app/marmalade/stt/install/EngineRatings.kt`) gets Canary 1B v2's row
in all 25 languages and, in the 21 beyond en/es/de/fr where it had none, Ultra's. The error of the text the app
shows (each Final through `Phantoms.cutLoops`, `loops.shown`; Greek with ς):

| Language | Sets | Canary 1B v2 | Ultra (new rows only) |
|---|---|---|---|
| en | ls-clean, ls-other, fleurs-en, ami-ihm | 1.5, 3.9, 6.4, 12.3 (mean 6.03) | – |
| es | fleurs-es | 3.8 | – |
| de | fleurs-de | 5.9 | – |
| fr | fleurs-fr | 7.2 | – |
| it | fleurs-it | 5.6 | 3.9 |
| pt | fleurs-pt | 6.2 | 6.6 |
| pl | fleurs-pl | 8.1 | 10.1 |
| nl | fleurs-nl | 8.3 | 10.3 |
| sv | fleurs-sv | 14.0 | 18.3 |
| cs | fleurs-cs | 12.3 | 18.2 |
| uk | fleurs-uk | 14.4 | 8.7 |
| ru | fleurs-ru | 10.9 | 9.7 |
| fi | fleurs-fi | 10.9 | 16.0 |
| ro | fleurs-ro | 9.0 | 16.4 |
| el | fleurs-el | 19.2 | 38.2 |
| hu | fleurs-hu | 15.9 | 22.2 |
| bg | fleurs-bg | 10.5 | 12.5 |
| hr | fleurs-hr | 11.7 | 16.4 |
| da | fleurs-da | 15.9 | 24.1 |
| et | fleurs-et | 15.0 | 20.7 |
| lv | fleurs-lv | 17.0 | 30.7 |
| lt | fleurs-lt | 17.1 | 26.2 |
| mt | fleurs-mt | 30.7 | 32.0 |
| sk | fleurs-sk | 10.2 | 14.2 |
| sl | fleurs-sl | 13.9 | 30.6 |

Ultra's English, Spanish, German and French rows stay as they were (#15's runs). Whisper turbo gets no rows in
the 21: #109 hinted it in every language, the app offers it a hint in only five of them (`WHISPER_TURBO_HINTS`).

What the rows change in the app:

- **The recommendation** (`EngineRecommender`): Canary 1B v2 is a candidate only in
  `CANARY_1B_V2_RECOMMENDED` (sl lv el lt da ro cs fi hr et sv sk nl), where it leads the preference, so it wins
  on every phone it fits. The margin (`EngineQuality.nearBest`) alone would pick it in 12 of the 13 and in
  Hungarian, but not in Dutch (8.3 against 10.3, inside 2 points), where the paired test shows a real lead; and
  it cannot tell Dutch's lead from Polish's or Bulgarian's, hence the list. `RULES_VERSION` 3: phones in those
  languages get a new recommendation at startup.
- **The quality markers:** Ultra's cards in the 21 languages now rate it in the user's language instead of
  showing its English marker, as `EngineQuality.stars` scores them: 1 star (Basic) in sl, lv, el, lt, da, ro,
  cs, fi, hr, et, sv and hu; 2 in sk; 3 in nl, pl, bg, mt, uk and ru; 4 in pt; 5 in it. In those 21 Canary 1B
  v2 gets 3 wherever it is the best or near it (#80's floor), 4 in it and pt, 2 in uk; 5 in en and es, 4 in de
  and fr.
- **#103's ranking lab** reads the same rows, so it ranks Canary 1B v2 without hand-tuning: its quality term is
  best ÷ own error, 1 in the 19 languages where it has the lowest error of the user engines (the 13, Polish,
  Hungarian and Bulgarian, and French, Portuguese and Maltese, where it ties or edges Ultra); whether it ranks
  first there depends on the lab's speed and size terms. Today's recommender keeps Ultra outside the 13.

## Greek: what the ς rule catches

The tokenizer has no ς. In FLEURS-el (shipped files, app pipeline) the references have 383 words ending in ς.
The hypothesis has the stem plus `<unk>` for 219 of them, which the app now writes with ς, and the bare stem,
with no `<unk>`, for 124: the model sometimes drops the letter outright, and nothing marks those. The 19.2 above
counts them. On the same clip the choice depends on the input: the Pixel's first Greek clip (below, decoded
whole) dropped all five of its sigmas, and the host gave the same text from the same 16-bit file, whole; the
harness's session pipeline (0.5 s lead-in, gain) wrote `<unk>` for them.

## Pixel 6a

The debug speed bench (`tools/speed-bench`, `SpeedBenchmarkService`, a `-PdebugIdSuffix=.c112` build of this
branch) on the 6a on the charger, screen off, 4 threads. The files were pushed over adb and installed by the
app's installer, which checked every SHA-256 against the catalog: the bytes of the v12 draft release, whose
GitHub digests match.

**Speed and memory** (`c112-20261024-033141.json`): 8 LibriSpeech clips of 5–27 s, shuffled, each engine's first
decode of each length, with and without ONNX Runtime's arena, against Ultra in the same run, as #109 did.
Device probe 282 ms.

| Engine | RTF 5 s | 10 s | 20 s | 28 s | All | × Ultra | Load | Own peak (arena / lean) | WER, 8 clips |
|---|---|---|---|---|---|---|---|---|---|
| Parakeet Ultra | 0.185 | 0.143 | 0.144 | 0.150 | 0.150 | 1.00 | 4.7 s | 1230 / 870 MB | 3.2 |
| Canary 1B v2 | 0.472 | 0.515 | 0.611 | 0.639 | 0.596 | **3.97** | 6.1 s | 2010 / 1530 MB | 4.4 |

- **Cost: 3.97× Ultra** (#109's k2-fsa files: 4.13), 1.46× more without the arena (#109: 1.28; one turn each,
  so the lean factor is the shakier number).
- **Catalog entry** (`SpeedBudget.REFERENCE`): `EngineSpeed(3.97, 2680, LeanMode(1940, 1.46))`, its own peak
  scaled by Ultra's catalog peak over Ultra's own peak in the same run, + 180 MB, as #60 and #109 scaled theirs.
  The MatMul-only encoder costs about 500 MB more than #109's estimate for the k2-fsa files (2318).
- **Which phones:** within a Pixel 8a's budget (3.97 against 3.57 × 1.25 = 4.46) and 8 GB of RAM (40 % of the
  7.4 GB an 8 GB phone reports: 3031 MB). A 6 GB phone runs it lean only (1940 of 2253 MB) at 5.8 units: only a
  phone about 30 % faster than an 8a. The 6a itself (probe 282 ms, budget 2.5) gets Ultra. Not measured on an
  8a: the ratio to Ultra held between #109's 6a and the host, as it has for every engine so far.

**Latvian and Greek through the app's decode path** (`c112-lv-…json`, `c112-el-…json`, language hint `lv` /
`el`, FLEURS test clips as 16-bit WAV, VAD and the app's take pipeline, the text as the transcriber returns it):

| Clip | s | Decode | Text on the phone | Reference |
|---|---|---|---|---|
| fl-lv-1 | 9.5 | 4.0 s | Šajā Eiropas vēstures periodā katoļu baznīca, kura bija kļuvusi bagāta un ietekmīga, nonāca zem lūpas. | … nonāca zem lupas. |
| fl-lv-2 | 18.2 | 9.7 s | Parastie paziņojumi metro tiek veikti tikai katalāniešu valodā, taču par neplānotiem pārrāvumiem automatizēta sistēma ziņo daudzās dažādās valodās - to starp spāņu, angļu, franču, arābu un japāņu. | … valodās, tostarp spāņu, … |
| fl-el-1 | 10.8 | 5.9 s | Από την άλλη πλευρά, οι συνθήκε πάγου και χιονιού είναι φυσιολογικέ σε πολλέ χώρε όπου η κυκλοφορία συνεχίζεται όσο επιτοπλίστων χωρί διακοπέ όλο το χρόνο. | … οι συνθήκες … φυσιολογικές σε πολλές χώρες, … ως επί το πλείστον χωρίς διακοπές … |
| fl-el-2 | 21.8 | 17.8 s | Οι περισσότερες ερμηνείες του τεχνολογικού δετερμινισμού μοιράζονται δύο κεντρικές ιδέες. Ότι καθεαυτή η ανάπτυξη της τεχνολογίας ακολουθεί μια πορεία σε μεγάλο βαθμό μακριά από την πολιτισμική και πολιτική επιρροή και πως η τεχνολογίας ασκεί με τη σειρά της επιρροή σε κοινωνίες εγγενού χαρακτήρα παρά σε κοινωνίες προσαρμοσμένες στο σήμερα. | … ντετερμινισμού … και πως η τεχνολογία ασκεί … εγγενούς χαρακτήρα … |

Both languages come out in their own script and language, not translated into English (patch 0008's language
tokens work on the phone). Latvian: one and two words wrong. Greek: the second clip has all ten of its final
sigmas, from `<unk>` (and one ς too many, "η τεχνολογίας"); the first lost all five, the dropped case above.

## Reproduce

```sh
# Host: the shipped files in $C1B_MM (encoder 3415ee5b…, decoder f16dee4e…, tokens 2c9efe61…), the repo's venv.
cd $WORK/harness-112 && WORK=$WORK C1B_MM=<dir> ./run_112.sh
../venv-111/bin/python -m asrbench.report_112 --work .. --results results-112 --r109 results-109 \
    --json 2026-10-canary-1b-v2-app.json
# Pixel 6a (ANDROID_SERIAL set), a debug build in its own package, under the shared phone lock:
./gradlew -PabiFilters=arm64-v8a -PdebugIdSuffix=.c112 :app:assembleFdroidDebug && adb install -r <apk>
export PKG=app.marmalade.stt.c112
tools/speed-bench/push-audio.sh <dir with ls05-1 … ls28-2 and fl-lv-1, fl-lv-2, fl-el-1, fl-el-2>
MODEL_SRC=<local dir with canary-1b-v2/ and parakeet-ultra/> tools/speed-bench/push-models.sh canary-1b-v2 parakeet-ultra
tools/speed-bench/run.sh --es tag c112 --es engines canary-1b-v2,parakeet-ultra \
    --es clips ls05-1,ls05-2,ls10-1,ls10-2,ls20-1,ls20-2,ls28-1,ls28-2 --ez sessions false \
    --ez shuffleClips true --ei repeats 1 --es tunings cpu,cpu-noarena
for l in lv el; do tools/speed-bench/run.sh --es tag c112-$l --es engines canary-1b-v2 --es clips fl-$l-1,fl-$l-2 \
    --ez sessions false --ei repeats 1 --es language $l --ei cooldown 10; done
python3 tools/speed-bench/summarize.py docs/benchmarks/2026-10-canary-1b-v2-app/c112-20261024-033141.json --kotlin
```

The FLEURS clips are test-split ids 17830664462553465110 and 16493916410844968284 (lv), 14176680741442489969 and
12672313105086745422 (el). Over USB the 6a went offline twice during the 1.3 GB stream from the benchmark host
(`push-models.sh` with an ssh `MODEL_SRC`); pushing from a local copy, and `adb push` + `run-as cp` for the
last two files, worked.
