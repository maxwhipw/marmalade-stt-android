# Canary 180M Flash with sherpa-onnx's decoder fixed, October 2026 (#111)

#109 found two bugs in sherpa-onnx v1.13.8's Canary decoder while testing Canary 1B v2
(`2026-10-canary-1b-v2.md`, "sherpa-onnx's Canary decoder"). #111 ships both fixes as the app's sherpa-onnx
patches (`third_party/patches/sherpa-onnx/README.md`):

- **0008**, upstream PR #3962 (commit `1d04ac4d`): Canary reads its language tokens from `tokens.txt` instead
  of knowing only en/es/de/fr. Canary 180M's vocabulary has exactly those four, so its prompt doesn't change.
- **0009**, ours: the decoder gets the i-th generated token at position prompt length + i − 1, as NeMo feeds it,
  instead of at i, where a prompt token already sits; and an optional `prompt_prefix` from the model's metadata
  (Canary 1B v2's "▁"; Canary 180M's files have none). Upstream master still feeds i (2026-10-24); someone
  reported it as k2-fsa/sherpa-onnx #4096 the same day.

This run measures what the two patches change for the Canary 180M Flash the app ships, with its own files
(the catalog's SHA-256s), on the host harness (`tools/asr-bench`: the app's session pipeline, VAD and sherpa-onnx
build) and on a Pixel 6a. Numbers come from `python -m asrbench.report_111`, which also wrote
`2026-10-canary-decoder-fix.json` next to this file.

## Result

**Ship it.** Canary 180M makes a sixth fewer errors in English, and its repetition loops are gone: 6 in 1,350
clips before, none after. Its Spanish, German and French FLEURS scores don't move. 0008 alone changes nothing for
it: the text is the same on all 1,350 clips.

| Set | n | app (0001–0007) | fixed (0001–0009) | fixed − app | Worse / better | Changed | Loops | Runaways |
|---|---|---|---|---|---|---|---|---|
| ls-clean | 200 | 7.75 ±8.53 | 1.73 ±0.48 | **-6.03** (-17.14 … -0.18) | 5 / 15 | 46 | 2 → 0 | 2 → 0 |
| ls-other | 200 | 4.76 ±1.13 | 4.30 ±0.97 | -0.46 (-1.15 … +0.03) | 4 / 7 | 45 | 0 → 0 | 0 → 0 |
| ami-ihm | 200 | 17.26 ±7.03 | 11.24 ±1.80 | **-6.02** (-14.00 … -1.66) | 4 / 37 | 77 | 2 → 0 | 1 → 0 |
| fleurs-en | 200 | 12.49 ±7.65 | 7.89 ±1.38 | -4.60 (-13.98 … +0.14) | 10 / 14 | 51 | 1 → 0 | 1 → 0 |
| vox-en | 100 | 5.39 ±1.35 | 5.06 ±1.25 | -0.33 (-0.71 … +0.05) | 3 / 8 | 16 | 0 → 0 | 0 → 0 |
| fleurs-es | 50 | 7.45 ±2.87 | 7.62 ±2.95 | +0.17 (-0.27 … +0.72) | 2 / 2 | 9 | 0 → 0 | 0 → 0 |
| fleurs-de | 50 | 8.73 ±2.62 | 8.65 ±2.62 | -0.08 (-0.78 … +0.54) | 4 / 5 | 17 | 0 → 0 | 0 → 0 |
| fleurs-fr | 50 | 11.71 ±3.96 | 11.56 ±3.95 | -0.15 (-0.66 … +0.39) | 3 / 6 | 13 | 0 → 0 | 1 → 1 |
| vox-es | 100 | 8.05 ±3.06 | 6.76 ±2.03 | **-1.29** (-2.85 … -0.23) | 7 / 17 | 33 | 1 → 0 | 0 → 0 |
| vox-de | 100 | 12.73 ±2.50 | 12.56 ±2.47 | -0.17 (-1.33 … +1.03) | 6 / 6 | 41 | 0 → 0 | 0 → 0 |
| vox-fr | 100 | 8.86 ±2.52 | 8.47 ±2.47 | -0.39 (-1.17 … +0.24) | 5 / 7 | 26 | 0 → 0 | 0 → 0 |

WER %, normalised (Whisper's normaliser), raw engine output, ± the 95 % bootstrap half-width; the difference is
paired over utterances (2000 resamples, bold where its 95 % interval excludes 0). Loops are `loops.find_loop`
(a repeated block), runaways a hypothesis longer than twice its reference plus 4 words. The one runaway left is the
normaliser's, not the engine's: that FLEURS-fr reference puts half the sentence in parentheses, which Whisper's
normaliser deletes with their content, so every engine that transcribes it is flagged (#109). No clip has a
`<|special|>` token in its text, before or after.

- **The wide intervals before are the loops.** Four of the six run to the decoder's cap: "E E E …" 169 times for
  "Each day has its own great grief or its little care" (LibriSpeech 4507-16021-0046), "H E E E …" for "Hedge a
  fence" (121-121726-0005), "A A A …" for an AMI sentence, "R L L A D O N D O N …" for "Rolando Mendoza fired
  his M16 rifle". The other two are shorter: "er er er er er ergonomics" (AMI) and "señorías" 25 times
  (VoxPopuli-es). Fixed, the five English ones come out right or nearly; the Spanish one is still wrong (a
  plenary-session greeting instead of the speech), but no longer loops.
- **The fix improves clips that never looped too:** AMI is better on 37 utterances and worse on 4, VoxPopuli-es
  17 / 7, LibriSpeech other 7 / 4 (AMI's 37 include its two loops; LibriSpeech other had none).
- **The loops depend on the exact samples.** Decoding the two looping LibriSpeech clips whole, without the app's
  VAD, 0.5 s lead-in and gain, gave no loop; nor did the looping segments saved as 16-bit WAV ("H. OFFFENCE." and
  an uncapitalised "each day …", both still wrong). The same segments saved as 32-bit float loop every time,
  at 1, 2 and 4 threads, and decode correctly with 0009. Which clips loop is chaotic; that some do is not.
- **Reproducibility:** the app column gives #109's "Canary 180M (app)" text on all 1,350 clips, and the fixed
  column #109's `@nemopos` text on all 1,350. #109 ran 0001–0007 plus harness copies of the two fixes, so the
  shipped patch files decode exactly as #109 measured, and 0008 (in #109's app build, not in this run's) changes
  nothing for Canary 180M.
- **Host decode time** over the 1,350 clips: 877 s before, 858 s after (four jobs in parallel, so the 2 % is
  noise); the fix changes the position a token is fed at, not the work per step, and the loops it removes ran
  to the cap.

## The app's quality data

`EngineQuality.SCORES` (`app/src/main/java/app/marmalade/stt/install/EngineRatings.kt`) holds the error of the
text the app shows, each Final through `Phantoms.cutLoops` (#18). Canary 180M's rows, as the harness scores
that text (`loops.shown`):

| Language | Sets | Before #111 (in the app) | Re-measured, 0001–0007 | 0001–0009 (now in the app) |
|---|---|---|---|---|
| en | LibriSpeech clean, other, FLEURS-en, AMI | 2.3, 4.9, 9.2, 17.0 (mean 8.35) | 2.3, 4.8, 9.1, 13.9 (7.53) | **1.7, 4.3, 7.9, 11.2 (6.28)** |
| es | FLEURS | 8.0 | 7.4 | 7.6 |
| de | FLEURS | 8.4 | 8.7 | 8.6 |
| fr | FLEURS | 11.7 | 11.7 | 11.6 |

The old rows were #15's run (`2026-09-host-wer.md`) with #18's loop cut applied by hand. AMI's 17.0 had missed
it (14.9 with it), and the harness's session pipeline has changed since, hence the re-measured column. With 0009 the
loop cut changes no Canary 180M text on these sets.

What the markers and the recommendation do with the new rows:

- **English: 3 → 5 stars** (mean 6.28; the English scale gives 5 at ≤ 7.0). Canary 180M is now inside
  `EngineQuality.nearBest`'s margin of Parakeet Ultra in English (5.5 + 2), between Parakeet 110M (6.9) and
  Qwen3-ASR (6.7) in `nearBest`'s list. The recommendation still never picks Canary for English (its own rule:
  110M is lighter and faster, and now about as accurate), so no phone's recommendation changes and
  `RULES_VERSION` stays.
- **Spanish, German, French:** 4, 3 and 2 stars, as before (FLEURS scale: ≤ 8, ≤ 11, ≤ 15). None is within the
  margin of the best engine there (turbo 3.1, turbo 5.8, Ultra 7.9), as before.

## Pixel 6a

The debug speed bench (`tools/speed-bench`, decode only, no playback) on a Pixel 6a on the charger, Canary 180M
at the app's 4 threads, 8 LibriSpeech clips of 5–27 s, 3 timed decodes each. Two debug APKs built from this
branch, one without 0008/0009, in a package of their own, swapped in place with `adb install -r` and run
before, after, before, after. Result files: `2026-10-canary-decoder-fix/pixel6a-c111-*.json`; table from
`tools/speed-bench/builds.py`.

| Clip | s | before 1 | after 1 | before 2 | after 2 | Text |
|---|---|---|---|---|---|---|
| ls05-1 | 5.0 | 1103 | 986 | 1341 | 1176 | one word worse |
| ls05-2 | 5.5 | 1389 | 1643 | 1418 | 1266 | same |
| ls10-1 | 11.0 | 3658 | 3444 | 4437 | 3263 | same |
| ls10-2 | 9.7 | 2725 | 3311 | 3135 | 3108 | same |
| ls20-1 | 19.6 | 9476 | 8107 | 7107 | 6545 | same |
| ls20-2 | 20.1 | 9260 | 9100 | 9124 | 6816 | one word better |
| ls28-1 | 27.2 | 10310 | 10489 | 11087 | 9599 | same |
| ls28-2 | 27.1 | 12984 | 13284 | 17086 | 12315 | punctuation |

Median decode ms of the three decodes; every decode of a clip gave the same text within a build.

- **Text: as good, not identical.** The same text on 5 of 8 clips. ls05-1 lost a word ("fruits and coined gold"
  → "fruits in coined gold"), ls20-2 gained one ("the the theatre" → "the theatre"), ls28-2 starts a sentence
  ("Rudolpho. For the rich" for "Rudolpho for the rich"). 6 errors in 301 words before and after (WER 1.99).
  No clip loops in either build; on the host, 15 LibriSpeech-clean clips got better and 5 worse, so a mixed
  handful on 8 clips is what a better decoder looks like.
- **Speed: no regression.** After/before, the geometric mean over the clips is 1.01 in the first pair and 0.84 in
  the second, whose before run had the slower phone (CPU probe 336 ms against 285–296 in the other three). Peak
  RSS 969–995 MB in all four, load 2.0–2.4 s.

## Reproduce

```sh
# Two harness venvs (run_111.sh's header): venv-111a with patches 0001-0007, venv-111 with the repo's set.
cd $WORK/harness-111 && WORK=$WORK ./run_111.sh
../venv-111/bin/python -m asrbench.report_111 --work .. --results results-111 --r109 results-109 \
    --json 2026-10-canary-decoder-fix.json
```

The gtests (`offline-recognizer-canary-impl-test.cc`: v1.13.8's 7, plus 0008's 3 and 0009's 1) pass on v1.13.8
with 0001–0009, built against googletest 1.11.
