# DeepFilterNet3 at 6 dB across languages, November 2026 (#172)

Can "Reduce background noise" (DeepFilterNet3, attenuation capped at 6 dB, after SoftAgc and before
Silero) be on by default in the app's other languages? #166 showed it safe and useful for English,
and mixed on 50 clips per cell in Spanish, German, French and Italian. This bench ran 38 languages
on the engines the app recommends for each, with at least 200 clips for clean speech and road noise
at 0 dB, under a decision rule fixed before any result (posted on #172; stated under Method). Full
per-language tables: [2026-11-df3-languages-tables.md](2026-11-df3-languages-tables.md).

Since #202 the app recommends Cohere Transcribe 2.0 Nano in most of its 14 languages; #203 reran this test on it
([2026-12-df3-nano.md](2026-12-df3-nano.md)).

**Answers:**

- **On by default in 30 languages:** Spanish, Portuguese, Russian, Italian, Chinese, Hindi, Arabic,
  Vietnamese, Polish, Dutch, Ukrainian, Thai, Persian, Swedish, Romanian, Greek, Czech, Hungarian,
  Hebrew, Finnish, Danish, Norwegian, Bulgarian, Croatian, Lithuanian, Slovenian, Latvian, Estonian,
  Maltese and Tamil (plus English, from #166). On their recommended engines DF3 was never
  significantly worse on clean speech or in any noise cell, and lost no first or last words. It
  didn't harm the end-of-dictation gate either.
- **Off by default in 8:** French, German, Japanese, Turkish, Korean, Indonesian, Slovak and Urdu.
  Each has a loss that either survives Holm's correction or held up when its cell was rerun with
  twice the clips (see "Why the eight are off").
- **Where it helps, it helps a lot.** With road noise at 0 dB, DF3 cuts the error rate
  significantly on 35 of the 50 language–engine pairs: German −5.0 points on Ultra, Russian −4.7,
  Indonesian −4.7 (turbo), Romanian −4.7, Vietnamese −4.1 (Nemotron), Ukrainian −4.0, Czech −3.9,
  Thai −3.7 CER (turbo), French −3.0 (Canary 1B v2's bigger drops, Danish −12.8 and Finnish
  −10.9, come with very wide intervals: see Notes). On clean speech no language changes significantly except
  Slovak (+0.39), one of the eight.
- **It also shortens the wait at the end of a dictation in steady noise**, as in English: with
  road noise at 5 dB the median end delay falls in all 38 languages, by 0.41 s at the median
  (0.09–0.92 s; Italian 1.82 → 1.30 s), and a TV playing blocks fewer ends (Italian 46 → 29 % never
  ending on their own).
- **The off verdicts are narrow.** Three of the eight (French, German, Turkish) rest only on the
  gate ending a dictation early more often with road noise at 5 dB (fr 1.5 → 4.5 %, de 6.5 → 10.5 %,
  tr 3.5 → 7.5 % of clips), while DF3 cuts their road 0 dB error rate by 3–5 points. That rise holds
  against both end-of-speech references; no last words were lost in those cells' transcripts.
  Smaller rises in the same cell elsewhere (Danish 1 → 4 %, Polish and Dutch 1 → 3 %, Maltese
  7 → 10 %, 100 clips, not significant) suggest this is DF3's effect on the gate in moderate road
  noise generally, caught where the cell was rerun bigger. Four
  (Japanese, Korean, Indonesian, Urdu) lose on real phone recordings (SVQ), not on the added noise:
  DF3 does well on synthetic road and kitchen noise there.

## The default rule for #169

On by default where the app's language is one of:
`en es pt ru it zh hi ar vi pl nl uk th fa sv ro el cs hu he fi da nb bg hr lt sl lv et mt ta`.
Off by default for `fr de ja tr ko id sk ur` and for every language this bench didn't test. The
setting stays available everywhere; the user's choice overrides the default.

Since #184 the app recommends Omnilingual ASR for Tamil, Gujarati, Kannada and Telugu. #169 reran this
test on it ([2026-11-df3-omnilingual.md](2026-11-df3-omnilingual.md)): Tamil stays on, Gujarati is on,
Kannada and Telugu are off.

## Verdicts

Δ = DF3 − today in error-rate points (WER; CER for Japanese, Chinese, Korean and Thai), with its 95 %
paired-bootstrap interval, on the engines the app recommends. Clips: 200 clean and 200 road 0 dB per
language, 100 in the other cells, twice that in a rerun cell.

| language | engine | verdict | Δ clean | Δ road 0 dB | the loss (raw; * survives Holm; † rerun cell, judged before Holm) |
|---|---|---|---|---|---|
| Spanish | Parakeet Ultra | **on** | +0.1 [−0.1, +0.3] | −1.5 [−2.5, −0.6] | |
| Spanish | Canary 180M | **on** | +0.3 [−0.1, +0.7] | −1.5 [−3.1, −0.1] | |
| Portuguese | Parakeet Ultra | **on** | −0.0 [−0.2, +0.2] | −2.6 [−4.0, −1.2] | (clean +0.28 in the first 200 clips; gone at 400) |
| French | Parakeet Ultra | **off** | −0.4 [−0.8, +0.0] | −3.0 [−4.3, −1.7] | road 5 dB early ends +3.0 points† |
| French | Canary 180M | **off** | −0.4 [−0.8, +0.0] | −1.2 [−4.9, +4.4] | road 5 dB early ends +3.0† |
| German | Parakeet Ultra | **off** | +0.2 [+0.0, +0.4] | −5.0 [−7.2, −3.0] | road 5 dB early ends +4.0† |
| German | Canary 180M | **off** | +0.0 [−0.5, +0.6] | −4.1 [−6.7, −1.7] | road 5 dB early ends +4.0† |
| Russian | Parakeet Ultra | **on** | −0.2 [−0.5, +0.1] | −4.7 [−7.0, −2.6] | |
| Japanese | Parakeet ja | **off** | −0.1 [−0.4, +0.1] | −2.5 [−4.4, −0.8] | SVQ traffic CER +0.85†, its last-word deletions +2.3†; clean early ends +3.3† |
| Italian | Parakeet Ultra | **on** | +0.0 [−0.2, +0.2] | −1.7 [−2.5, −0.9] | |
| Turkish | Whisper turbo | **off** | +0.4 [−0.2, +1.1] | −3.5 [−8.9, +0.0] | road 5 dB early ends +4.0*† |
| Korean | Qwen3-ASR 0.6B | **off** | −0.0 [−0.5, +0.5] | −0.4 [−1.7, +0.9] | SVQ traffic CER +1.31† |
| Chinese | Qwen3-ASR 0.6B | **on** | −0.2 [−0.8, +0.5] | −2.9 [−4.3, −1.5] | |
| Hindi | Nemotron 3.5 | **on** | −0.3 [−0.8, +0.1] | −2.7 [−4.3, −1.2] | |
| Arabic | Nemotron 3.5 | **on** | +0.1 [−0.4, +0.6] | −2.5 [−4.0, −1.1] | |
| Indonesian | Whisper turbo (Auto) | **off** | −0.3 [−0.7, +0.2] | −4.7 [−6.6, −2.8] | SVQ background speech +9.59* |
| Vietnamese | Nemotron 3.5 | **on** | −0.2 [−0.7, +0.3] | −4.1 [−5.8, −2.5] | |
| Polish | Parakeet Ultra | **on** | +0.1 [−0.2, +0.5] | −1.9 [−3.2, −0.6] | |
| Dutch | Canary 1B v2 | **on** | −0.3 [−0.7, +0.1] | −5.6 [−12.2, +0.2] | |
| Dutch | Parakeet Ultra | **on** | +0.1 [−0.3, +0.5] | −1.6 [−2.9, −0.5] | |
| Ukrainian | Parakeet Ultra | **on** | −0.1 [−0.4, +0.3] | −4.0 [−5.9, −2.4] | |
| Thai | Whisper turbo | **on** | −0.2 [−1.4, +0.6] | −3.7 [−5.3, −2.0] | |
| Persian | Whisper turbo (Auto) | **on** | +0.2 [−1.0, +1.9] | −0.7 [−2.2, +0.7] | |
| Swedish | Canary 1B v2 | **on** | +0.0 [−0.6, +0.6] | +4.7 [−10.4, +22.3] | |
| Swedish | Parakeet Ultra | **on** | +0.4 [−0.1, +0.9] | −2.9 [−5.2, −0.9] | |
| Romanian | Canary 1B v2 | **on** | +0.4 [−0.2, +1.0] | −4.8 [−18.2, +8.5] | (kitchen 5 dB +24.7 in the first 100 clips; +12.2 [−0.2, +28.5] at 200) |
| Romanian | Parakeet Ultra | **on** | +0.4 [−0.1, +0.9] | −4.7 [−7.1, −2.6] | |
| Greek | Canary 1B v2 | **on** | +1.3 [−5.3, +10.5] | +1.9 [−5.0, +8.8] | |
| Greek | Parakeet Ultra | **on** | −0.2 [−0.8, +0.5] | −1.9 [−3.4, −0.4] | |
| Czech | Parakeet Ultra | **on** | +0.3 [−0.3, +1.0] | −3.9 [−5.8, −2.2] | |
| Hungarian | Parakeet Ultra | **on** | +0.1 [−0.3, +0.6] | −1.6 [−2.9, −0.3] | |
| Hebrew | Whisper turbo | **on** | −0.5 [−1.5, +0.5] | −1.2 [−3.0, +0.7] | |
| Finnish | Canary 1B v2 | **on** | +0.2 [−0.4, +0.8] | −10.9 [−24.8, −2.1] | |
| Finnish | Parakeet Ultra | **on** | +0.2 [−0.3, +0.8] | −0.7 [−2.3, +0.8] | |
| Danish | Canary 1B v2 | **on** | −0.4 [−1.1, +0.4] | −12.8 [−27.2, −3.0] | |
| Danish | Parakeet Ultra | **on** | −0.5 [−1.0, +0.0] | −1.8 [−3.2, −0.5] | |
| Norwegian | Whisper turbo | **on** | +0.1 [−0.3, +0.6] | −1.1 [−2.5, +0.1] | (road 5 dB early ends in the first 100 clips; gone at 200) |
| Bulgarian | Parakeet Ultra | **on** | +0.3 [−0.1, +0.8] | −2.1 [−3.3, −1.0] | |
| Slovak | Parakeet Ultra | **off** | +0.4 [+0.1, +0.7] | −1.3 [−2.4, −0.2] | clean +0.39 (400 clips)† |
| Croatian | Parakeet Ultra | **on** | +0.3 [−0.2, +0.7] | −2.4 [−3.8, −1.0] | |
| Lithuanian | Canary 1B v2 | **on** | +0.9 [+0.0, +1.7] | +1.5 [−13.6, +18.4] | |
| Lithuanian | Parakeet Ultra | **on** | +0.5 [−0.2, +1.2] | −1.2 [−2.5, +0.0] | |
| Slovenian | Canary 1B v2 | **on** | −0.1 [−1.5, +1.0] | −5.5 [−9.1, −2.6] | |
| Slovenian | Parakeet Ultra | **on** | +0.6 [−0.1, +1.3] | −1.9 [−3.6, −0.4] | |
| Latvian | Canary 1B v2 | **on** | +0.2 [−0.6, +1.0] | −3.2 [−9.7, +4.0] | |
| Latvian | Parakeet Ultra | **on** | +0.1 [−0.5, +0.6] | −3.0 [−4.4, −1.7] | |
| Estonian | Parakeet Ultra | **on** | +0.3 [−0.2, +0.8] | −2.5 [−4.0, −1.2] | |
| Maltese | Parakeet Ultra | **on** | −0.3 [−0.9, +0.2] | −1.9 [−3.2, −0.7] | |
| Urdu | Whisper turbo | **off** | −0.5 [−1.0, +0.0] | −1.7 [−3.0, −0.5] | SVQ background speech +2.98, media +7.16, traffic +4.00* |
| Tamil | Whisper turbo | **on** | +1.2 [−0.6, +3.1] | −1.6 [−3.8, +0.8] | (SVQ background speech +3.84 in the first 200 clips; +1.98 [−0.5, +4.8] at 400) |

**Where the verdict depends on the correction.** No "on" verdict does: an "on" language has no
loss even before the correction. Two "off" verdicts survive Holm in the first run: Indonesian and
Urdu. The other six (French, German, Japanese, Korean, Slovak, Turkish) were "needs more" under
Holm and turned off because their loss stayed significant when the cell was rerun with twice the
clips, judged before the correction as the rule says; Turkish's rerun loss survives Holm as well. Four languages were cleared by their rerun
(Portuguese, Romanian, Norwegian, Tamil). The gate rises the FLEURS reference explains (reported,
not counted) were clean-cell missed or early ends in Japanese, Ukrainian, Persian, Croatian and
Maltese.

## Why the eight are off

- **French, German, Turkish: early ends with road noise at 5 dB.** With Pause 1.2 s the gate closed
  before the last stretch of speech began on more clips: French 1.5 → 4.5 % (Ultra and Canary 180M
  share the gate), German 6.5 → 10.5 %, Turkish 3.5 → 7.5 % (200 clips each after the rerun). The
  rise is the same against the reference taken after DF3, so it isn't the FLEURS breath artefact,
  and it doesn't show at road 0 dB, in kitchen noise or with the TV. The WER runs, which don't use
  the gate, lose no last words in those cells. Spanish, the one road 5 dB early-end loss in #166
  (1 → 5 of 50), shows none here (0 → 0 of 100).
- **Japanese: real traffic recordings and clean early ends.** SVQ traffic CER +0.85 [+0.20, +1.51]
  and last-word deletions 7 → 10 % (400 clips); clean-speech early ends 12 → 16 % (400 clips), up
  against both references (12.2 → 15.5 %).
- **Korean: real traffic recordings.** SVQ traffic CER +1.31 [+0.47, +2.15] on Qwen3-ASR (400
  clips); the same model improves on the TV cell (−3.5) and Chinese is on.
- **Indonesian: Whisper turbo's language detection.** The app offers turbo no Indonesian hint, so
  it detects the language. On SVQ's recordings with background speech, DF3 makes the detection
  flip to Icelandic on roughly twice as many clips (15 → about 35 of 200), +9.6 points. With road
  noise it helps (−4.7). #173 added the Indonesian hint and reran these cells: the hint halves the
  loss but it holds at 400 clips (+4.5 [+1.7, +7.4]), so Indonesian stays off
  ([2026-11-turbo-id-hint.md](2026-11-turbo-id-hint.md)).
- **Urdu: real recordings on Whisper turbo.** Synthetic noise improves Urdu (road 0 dB −1.7, road
  5 dB −1.2), but all three noisy SVQ conditions get worse: traffic +4.0 (survives Holm), media
  +7.2 (one clip loops into a repeated phrase) and background speech +3.0. Turbo also writes more
  Urdu clips in Latin-script gibberish with DF3 (media 1 → 6 of 200). These runs were hinted, as for
  a user who picks Urdu; on Recognition language Auto turbo writes much of Urdu as Hindi and does worse
  still, with or without DF3 (#173).
- **Slovak: clean speech, +0.39 points** [+0.08, +0.73] on 400 clips. Small, but it held at twice
  the clips, and the rule counts it.

## Notes

- **Canary 1B v2 loops in noise, with and without DF3.** Its decoder repeats a phrase until the cap
  on some noisy clips ("de ziua de ziua de ziua …"), which throws a single clip's error count into
  the hundreds. That makes its noisy-cell intervals very wide (Swedish road 5 dB −11.1 [−34.4,
  +1.3], Finnish SVQ traffic −23.9 [−61.0, +0.5]). Its "on" verdicts mean no loss was detected, with
  little power in noise; Parakeet Ultra, recommended for the same languages on smaller phones, has
  tight intervals and is on everywhere Canary 1B is.
- **Whisper turbo barely works in Tamil** (71 % WER on clean FLEURS, 85–89 % in road noise). "On" there
  only says DF3 doesn't make it worse.
- **Borderline cells that passed:** German Ultra clean +0.20 [+0.00, +0.43] and Lithuanian Canary
  1B clean +0.85 [+0.00, +1.74] have intervals that touch 0 without excluding it.

## Whisper turbo as the fallback (decides nothing)

The issue asked for turbo as the fallback alongside each recommended engine, on the first 100 clips
of clean and road 0 dB. These rows decide nothing and were queued last. Only seven languages got
them: the ones rerun for a needs-more, whose rerun queue carried their fallback rows. The other 23
languages' rows weren't run (the bench machine's time went to the verdict cells; the rows can be run
later with `run_172.sh`'s jobs, which resume).

| language | turbo Δ clean | turbo Δ road 0 dB |
|---|---|---|
| Portuguese | −0.6 [−4.5, +2.7] | −3.3 [−5.5, −1.4] |
| French | +0.3 [−0.4, +1.1] | +0.0 [−1.8, +1.8] |
| German | −0.8 [−3.1, +0.5] | −4.9 [−8.3, −1.8] |
| Japanese (CER) | +0.1 [−0.8, +0.8] | −5.5 [−9.3, −2.3] |
| Korean (CER) | −0.0 [−0.2, +0.2] | −1.9 [−4.1, −0.1] |
| Romanian | +1.0 [−0.6, +2.8] | −0.4 [−3.0, +2.2] |
| Slovak | +0.1 [−0.6, +0.9] | −1.4 [−3.6, +0.6] |

Nothing is significantly worse; French on turbo, #166's worst case (+0.8 clean, +3.4 road on 50
clips), is flat here on 100.

## Method

`tools/asr-bench/asrbench/df3_langs.py` (corpus, references, job plan, scoring) and `run_172.sh` (the
phases, each through `run_166.sh`'s queue, paused while a game ran); the asr-bench README has the
commands. The pipeline is #166's (`cleanup.py`): each clip becomes a mic stream (0.5 s before the
speech, 1 s after it for the WER runs, 5 s for the end-of-dictation runs), the noise covers the
whole stream, the stream is high-passed and goes through SoftAgc, then through DF3 or not, then
through the app's offline loop (Silero, the utterance cap, Finals; Nemotron through the streaming
loop) and its end-of-dictation gate (Silero and Smart Turn).

- **Candidates:** today (`softagc`, the app on a Pixel) and DF3 with its attenuation capped at 6 dB
  after SoftAgc (`df3-al6`, the `deep-filter` 0.5.6 binary, its 40 ms delay compensated). Nothing
  else.
- **Engines:** the ones the app's setup guide recommends per language (`EngineRecommender`, checked
  against `recommender-snapshot.txt` by the tests), plus Whisper turbo as the fallback:
  - Parakeet Ultra (the shipped 4-bit encoder, v15): the 24 European languages;
  - Canary 180M Flash for Spanish, German and French (recommended on phones too small for Ultra):
    the v4 files, because v13's release assets are unpublished (as in #166);
  - Canary 1B v2 for Dutch, Swedish, Romanian, Greek, Finnish, Danish, Lithuanian, Slovenian and
    Latvian (recommended on a Pixel 8a-class phone, Ultra on smaller ones): #109's int8 files (the
    k2-fsa recipe's encoder, v12's decoder), because v14's are unpublished;
  - Parakeet TDT_CTC 0.6B ja (v3) for Japanese; Nemotron 3.5 1120 ms (v5) for Hindi, Arabic and
    Vietnamese; Qwen3-ASR 0.6B (v8) for Chinese and Korean;
  - Whisper turbo (v6) where it is recommended (Turkish, Indonesian, Thai, Persian, Hebrew,
    Norwegian, Urdu, Tamil), every cell; elsewhere as the fallback, on the first 100 clips of clean
    and road 0 dB only. Turbo runs with the language as its hint where the app offers one and with
    Auto (detection) where it doesn't (Indonesian, Persian and the Ultra languages outside its hint
    list), as the app does.
- **Cells**, per language, from FLEURS's test split (shuffled, seed 172):
  - clean (200 clips) and road/car noise at 0 dB (200);
  - road noise at 5 dB, kitchen noise at 5 dB (100 each, the first 100 of the same clips);
  - a TV in the speaker's own language at 5 dB (100): other FLEURS speakers of the language, never
    the target sentence, back to back with short gaps, a music bed 12 dB under them, through a
    room impulse response (the TV across the room, the speaker at the phone). #166's TV was English
    speech under every language;
  - Google's Simple Voice Questions (SVQ) where it has the language (Arabic, Finnish, Hindi,
    Indonesian, Japanese, Korean, Russian, Tamil, Urdu): real phone recordings of short spoken
    questions in quiet, with background speech, with media playing and in traffic (200 each).
  - Noise: FSD50K eval clips (road, kitchen) and test RIRs, as #166; the music is MUSAN's
    licence-filtered test files.
- **Scoring:** WER after `score.normalise_world` (lower case, punctuation removed, combining marks
  kept so Indic and Arabic words stay whole), CER over characters for Japanese, Chinese, Korean and
  Thai (the spacing traps of the CJK notes: CER ignores spaces). Δ = DF3 − today with a 95 % paired
  bootstrap interval (10,000 resamples) and a two-sided p. The same for the share of utterances
  whose last or first reference word (character, for CER languages) was deleted. End of dictation
  with Pause 1.2 s, the app's default: early ends (the gate closed before the last stretch of
  speech began), missed ends (it didn't close within 5 s after the speech) and the median end
  delay, against #166's reference (Silero's segments of the clean clip through today's pipeline)
  and, to separate the FLEURS artefact, against Silero's segments of the clean clip after DF3.
- **The decision rule**, fixed before the run (posted on #172 before any result): a language gets
  DF3 on by default when, on every engine the app recommends for it, nothing is a loss. A loss is a
  WER/CER cell whose interval lies above 0; a last- or first-word deletion rate significantly up;
  early or missed ends significantly up against #166's reference, unless the rise vanishes against
  the DF3 reference and the cell's last-word deletions don't rise (the FLEURS artefact: reported,
  not counted); or a median end delay at least 0.25 s later and significant. Holm's correction runs
  per language and recommended engine over all its WER, deletion and gate tests. Off: a loss
  survives Holm. Needs more: a loss is significant only before the correction (rerun with more
  clips; the bigger cell is judged before the correction). On: otherwise.

## Limits

- **Not every file is the shipped one.** Canary 180M Flash ran on its v4 files and Canary 1B v2 on
  #109's int8 files, because the shipped versions' release assets (v13, v14) are unpublished. A
  verdict for those two engines holds for the files tested; the shipped files are the same models
  in a different export.
- **Mostly read speech with added noise.** FLEURS is read Wikipedia sentences; road, kitchen and TV
  are mixed in. SVQ's real phone recordings cover only nine of the languages, and its "clean"
  condition is quiet rooms, not studio speech. Common Voice was left out: it needs an account.
- **A desktop CPU, not a phone.** Every run is on an x86 desktop CPU. ONNX Runtime's int8 kernels round
  differently on Arm, so single transcripts can differ on a phone. Both candidates ran on the
  same CPU and the comparison is paired, so the Δ holds; the absolute error rates are not the
  phone's.
- **Whisper turbo with Auto.** Where the app offers turbo no hint (Indonesian, Persian), it runs
  with language detection, as the app does; a flipped detection costs a whole utterance.
- **The end-of-dictation reference.** As in #166, Silero's segments of the clean clip are the
  reference, and FLEURS's trailing breaths and clicks make any denoiser look like it ends early
  there. The second reference (the clean clip after DF3) separates that from real early ends.
- **Reruns** judged their larger cells before Holm's correction, as fixed in advance: a loss that
  stayed significant there turned the language off.
- **No phone runs.** The phone cost is #166's (Pixel 6a: 4–8 % of a big core, 7–17 % next to an
  engine).

## Credits and licences

- DeepFilterNet3 (Schröter et al.), MIT / Apache-2.0: the `deep-filter` 0.5.6 binary.
- FLEURS (Google, CC BY 4.0); Google Simple Voice Questions (SVQ), CC BY 4.0; FSD50K (CC0 / CC-BY);
  MUSAN music (OpenSLR 17; public domain and CC-BY files only); BUT ReverbDB / ADREAM / OK5 room
  impulse responses (CC-BY 4.0). Evaluation only; no audio is committed.
