# Whisper turbo's language hint in the DF3 cells, November 2026 (#173)

#172 turned "Reduce background noise" (DeepFilterNet3 at 6 dB) off by default for Indonesian, because on
Google's SVQ recordings with people talking in the background it made Whisper turbo's language
detection take more Indonesian for Icelandic (+9.6 points). The app offered turbo no Indonesian hint,
so turbo always detected the language. #173 adds the hint and reruns #172's Indonesian cells with it.
It also checks Urdu, the other turbo language that is off, on Auto: the app's default setting, which
#172 didn't bench (it ran Urdu hinted).

**Answers:**

- **How the app picks turbo's language.** The hint is the Recognition language the user chose, or a
  calling app's `EXTRA_LANGUAGE` for its request, when turbo lists that language
  (`SpeechPrefs.languageFor`). Indonesian wasn't listed, so it never reached turbo by either route.
  On Recognition language Auto (the default) turbo detects the language, whatever the phone's
  language is: the phone's language never overrides detection. #173 lists Indonesian. Auto is
  unchanged.
- **Indonesian stays off with the hint.** The hint halves DF3's loss on SVQ background speech (+9.6 →
  +4.1 points on #172's 200 clips) but doesn't remove it. #172's rule made that a "needs more" (it
  doesn't survive Holm), and at twice the clips it held: +4.5 [+1.7, +7.4] on 400 (p = 0.002), so by
  the rule (a rerun cell is judged before the correction) Indonesian stays **off**. With the hint, clips with
  Icelandic letters fall from 14 → 31 (today → DF3) to 2 → 3; what DF3 still breaks is a few
  heavy-background clips that come out as gibberish (a few Icelandic-looking words among it), or with
  the question said twice. No other cell got significantly worse.
- **The hint helps Indonesian on real recordings either way:** with the hint, background speech is
  2.4 points better without DF3 and 8.0 better with it, quiet SVQ recordings 1.2 and 1.8 better.
  FLEURS and the added noise don't change (turbo detected Indonesian right there).
- **Urdu on Auto is much worse than hinted, with or without DF3.** Turbo decodes Urdu as Hindi, in
  Devanagari, on 18 % of FLEURS clips and on 29–43 % of SVQ's, and takes more of it for Icelandic in
  noise. FLEURS clean: 34.5 % WER on Auto against 23.7 hinted; SVQ quiet 65.3 against 36.1. DF3
  makes Auto worse on all four SVQ conditions (+3.4 to +12.4). Hinted, #172's Urdu losses stand
  (they were measured hinted). An Urdu phone on Recognition language Auto gets the Auto numbers today.
- **A wrong Indonesian hint barely hurts English.** On 100 FLEURS English clips, turbo hinted
  Indonesian scored 7.4 % against 6.7 on Auto (+0.7 [−0.4, +2.4], not significant): it still writes
  English under the Indonesian token. Other languages under a wrong hint weren't measured.

## Indonesian

WER in %, Whisper turbo; Δ = DF3 − today (SoftAgc) in points with its 95 % paired bootstrap interval
(▲ worse, ▼ better: the interval excludes 0). Auto is #172's run; flips there count clips with ð, þ or
æ (Icelandic letters; #172's rows don't record the decoded language). Same clips in each row.

| cell | n | Auto today | Auto Δ DF3 | Auto: Icelandic, today → DF3 | hinted today | hinted Δ DF3 | hint − Auto, today | hint − Auto, DF3 |
|---|---|---|---|---|---|---|---|---|
| clean | 200 | 7.2 | −0.28 [−0.70, +0.15] | 0 → 0 | 7.2 | −0.28 [−0.70, +0.15] | +0.00 | +0.00 |
| road 0 dB | 200 | 25.9 | −4.69 [−6.64, −2.80] ▼ | 0 → 0 | 25.8 | −4.91 [−6.77, −3.23] ▼ | −0.03 [−0.12, +0.05] | −0.25 [−0.85, +0.07] |
| road 5 dB | 100 | 13.8 | −0.42 [−1.98, +1.11] | 0 → 0 | 14.0 | −0.47 [−2.14, +1.14] | +0.16 [+0.00, +0.49] | +0.10 [+0.00, +0.32] |
| kitchen 5 dB | 100 | 13.7 | −0.93 [−2.31, +0.32] | 0 → 0 | 13.7 | −0.88 [−2.27, +0.38] | +0.00 | +0.05 [+0.00, +0.16] |
| TV 5 dB | 100 | 17.9 | +0.78 [−1.41, +3.01] | 0 → 0 | 17.6 | +0.88 [−1.32, +3.12] | −0.31 [−0.80, +0.00] | −0.21 [−0.65, +0.10] |
| SVQ quiet | 200 | 19.9 | +1.09 [−2.00, +4.41] | 2 → 5 | 18.8 | +0.46 [−2.27, +3.27] | −1.18 [−2.54, −0.18] ▼ | −1.82 [−3.95, −0.18] ▼ |
| SVQ background speech | 200 | 29.8 | +9.59 [+4.83, +14.82] ▲ | 14 → 31 | 27.3 | +4.07 [+0.72, +7.50] ▲ | −2.44 [−4.28, −0.84] ▼ | −7.96 [−11.65, −4.98] ▼ |
| SVQ media | 200 | 20.3 | +1.10 [−2.09, +4.32] | 6 → 6 | 19.0 | +1.93 [−0.98, +4.90] | −1.29 [−2.87, +0.00] | −0.46 [−1.38, +0.45] |
| SVQ traffic | 200 | 31.5 | −0.47 [−3.71, +2.59] | 1 → 3 | 31.5 | +0.47 [−3.13, +4.06] | +0.00 [−1.97, +1.78] | +0.93 [−0.85, +2.86] |

**SVQ background speech at 400 clips, hinted** (#172's 200 plus SVQ's next 200 in its order): today
29.9 %, DF3 34.5 %, Δ +4.54 [+1.70, +7.36] ▲ (p = 0.002); the new 200 alone +5.01 [+0.19, +9.71]. Last
words deleted +1.5 points [−0.3, +3.3], first words −2.5 [−4.3, −1.0] (fewer). #172's rule with the
hint (42 tests: the WER and deletion tests above, #172's end-of-dictation tests): **off**, on this
cell alone (a rerun cell, judged before Holm; it doesn't survive Holm).

## Urdu on Auto

Auto is this rerun (the decoded language recorded per Final); hinted is #172's run.

| cell | n | Auto today | Auto Δ DF3 | Auto: clips decoded in another language (top three), today → DF3 | hinted today | hinted Δ DF3 | hint − Auto, today | hint − Auto, DF3 |
|---|---|---|---|---|---|---|---|---|
| FLEURS clean | 200 | 34.5 | +1.08 [−1.60, +4.15] | 36 (hi 36) → 40 (hi 40) | 23.7 | −0.50 [−1.04, +0.04] | −10.79 [−14.71, −7.29] ▼ | −12.37 [−16.65, −8.47] ▼ |
| SVQ quiet | 200 | 65.3 | +3.44 [+0.30, +6.75] ▲ | 97 (hi 82, is 10, en 2) → 106 (hi 86, is 15, bo 2) | 36.1 | +0.47 [−0.82, +1.77] | −29.19 [−34.33, −24.29] ▼ | −32.17 [−37.19, −27.18] ▼ |
| SVQ background speech | 200 | 67.3 | +4.90 [+1.03, +8.84] ▲ | 102 (hi 58, is 33, en 10) → 116 (hi 68, is 38, en 8) | 39.8 | +2.98 [+0.06, +5.91] ▲ | −27.59 [−32.85, −22.44] ▼ | −29.50 [−34.88, −24.27] ▼ |
| SVQ media | 200 | 64.5 | +12.35 [+4.53, +23.33] ▲ | 94 (hi 66, is 16, en 4) → 112 (hi 71, is 36, ar 2) | 41.3 | +7.16 [+0.84, +17.61] ▲ | −23.12 [−27.89, −18.51] ▼ | −28.31 [−33.49, −23.11] ▼ |
| SVQ traffic | 200 | 94.5 | +3.89 [+0.16, +7.85] ▲ | 172 (hi 75, is 74, en 13) → 180 (is 92, hi 70, en 9) | 58.4 | +4.00 [+1.86, +6.32] ▲ | −36.05 [−40.87, −31.26] ▼ | −35.95 [−40.78, −31.12] ▼ |

Urdu decoded as Hindi is the same speech in another script (Hindi and Urdu are close when spoken), so
every word counts as wrong against the Urdu reference; for a user it is text in a script they didn't
ask for.

## English with an Indonesian hint

100 FLEURS English clean clips (test split, one recording per sentence, shuffled with seed 173), today's
pipeline.

| hint | WER | Δ against Auto |
|---|---|---|
| Indonesian | 7.4 | +0.71 [−0.43, +2.39] |
| Auto | 6.7 | |
| English | 6.7 | +0.00 |

## What this means for the hint on Auto

The phone's language never becomes turbo's hint on Recognition language Auto (rule 3 of
`SpeechPrefs.languageFor`): someone on an Indonesian or Urdu phone who dictates another language would
get a wrong hint. This bench says Auto costs Urdu speakers a lot (11 points on FLEURS, 23–36 on real
phone recordings) and Indonesian speakers a little (1–2 points on real recordings, 8 with DF3), and that
a wrong Indonesian hint costs an English speaker little. Whether the phone's language (or the "Languages
you speak" list of #103/#98) should set turbo's hint on Auto is Max's decision; #173 doesn't change it.

## Method

`tools/asr-bench/asrbench/turbo_hint.py` (corpus, jobs, scoring) on `cleanup.py`'s pipeline, run through
`run_166.sh`'s queue; the asr-bench README has the commands. It takes #172's manifest rows for the
Indonesian and Urdu cells, so `cleanup prep` rebuilds the same streams (high-pass, SoftAgc, DF3 6 dB with
the `deep-filter` 0.5.6 binary, the same noise, TV and SVQ files). As a check, 20 Indonesian
background-speech clips decoded on Auto again matched #172's transcripts exactly (40 of 40 with both
candidates). `cleanup decode --hint` forces a hint (`auto` for detection); Whisper rows record the
language each Final was decoded in. Whisper turbo is the shipped v6 files, one thread per decode. Scoring
is #172's (`df3_langs.wer_tests`, `normalise_world`, 10,000 paired bootstrap resamples), and the hinted
Indonesian run is judged by #172's decision rule: its WER and deletion tests with #172's
end-of-dictation tests (the gate doesn't depend on the engine), under Holm's correction.

## Limits

- **A desktop x86 CPU, not a phone**, as #172. Paired comparisons hold; absolute error rates are not
  the phone's.
- **SVQ is short spoken questions.** Its background-speech condition is the one that decides Indonesian.
- **English is the only wrong-hint case measured.** A code-switching speaker (Indonesian and English in
  one sentence) wasn't tested.
- **Urdu was rerun on Auto only for FLEURS clean and the four SVQ conditions**, the cells where #172 found
  its losses; the added-noise cells weren't.

## Credits and licences

As #172: FLEURS (Google, CC BY 4.0), Google Simple Voice Questions (CC BY 4.0), FSD50K (CC0 / CC-BY),
MUSAN music (public domain and CC-BY files), BUT ReverbDB / ADREAM / OK5 room impulse responses (CC-BY
4.0), DeepFilterNet3 (MIT / Apache-2.0). Evaluation only; no audio is committed.
