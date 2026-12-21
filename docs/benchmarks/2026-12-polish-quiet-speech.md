# Quiet Polish on Parakeet Ultra: why it writes other languages (#204)

**Question.** GitHub #36 and #37 (Marmalade STT 1.2.3, Android 14): with the recognition language set to
Polish and Parakeet Ultra as the engine, quiet speech (at night, someone asleep nearby) often comes out in
Hungarian, Slovak, English or Russian. What causes it, does main's new engine fix it, and does locking the
language help?

## Answers first

- **Reproduced, but the trigger is short phrases, not quietness alone.** Ultra wrote no other language on 100
  full FLEURS sentences (about 10 s each) at any level down to −40 dB, and none when they were pseudo-whispered.
  When the same speech was cut into the short phrases of someone dictating a few words at a time (0.6–3 s),
  Ultra wrote Hungarian, Slovak, Russian or English on 2 % of them at normal level, 3–10 % when quiet
  (−30 dB), up to 17 % at −40 dB and 9–17 % when whispered. Examples: "Chociaż még bajem beszélnég lúgyó.", "Может не рассказать?",
  "sportných chránic", "Is that good?". Those are the four languages in the report.
- **Cause: Ultra guesses the language from the audio of each utterance, and the app's language setting can't
  steer it.** Parakeet TDT v3 has no language input. In the app, Ultra has no language options, so
  `SpeechPrefs.languageFor` gives it nothing; the Polish setting only picks the text cleanup's language (and
  with it the noise-reduction default) and the recommended engine. A few quiet or breathy words give the model too little to tell Polish from its other 24
  languages. The gain (SoftAgc), the VAD and the phantom filter don't cause it: decoding each short phrase whole,
  with no VAD and no gain at all, switches as often (4 and 10 of 116, against 2 and 11 through the session),
  and the phantom filter only ever removes text.
- **Main's release fixes it for Polish, as long as the language is set.** Cohere Transcribe 2.0 Nano with Polish
  set wrote no other language in any condition (0 of 116; at −40 dB one "W tej preview." counts as English). Its WER matches or
  beats Ultra's. On auto-detect the Nano is **worse** than Ultra on short phrases (7–38 of 116), so what fixes it
  is the set language, not the engine change. The reporter has Polish set, so the Nano would get it. But
  someone already on Ultra keeps Ultra after the update until they pick the Nano (#202's pinning), so the
  reply has to tell them to switch.
- **Locking the language in Canary 1B v2 works too:** 0 of 116 in every condition but one (a word with one
  Cyrillic letter in a whispered phrase). Canary 1B v2 needs a phone with plenty of memory (#112).
- **A Polish-only Parakeet isn't worth vetting now.** The Nano with Polish set already removes the switching at
  Ultra's accuracy. The fine-tune's published numbers can't be compared with ours (see the last section).
- **The setting's wording is misleading for engines that ignore it.** "Picks the recommended engine and the
  language it listens for. Some engines work the language out themselves" doesn't tell a Parakeet Ultra user
  that Polish isn't locked in. It is a small app change, outside this issue's scope.

## Method

`tools/asr-bench` on a Ryzen AI Max+ 395 with the app's offline session (Silero VAD, pre-roll, 1.2 s minimum
silence) and the app's own gain control (`run.py --no-agc --soft-agc`: a phone without a platform AGC). Sets
come from FLEURS Polish test (100 clips), made by `asrbench/quiet_sets.py`:

- **q (turned down):** each clip at a phone's normal level (RMS −25 dBFS), turned down by 0, 20, 30 or 40 dB,
  with pink room noise at −70 dBFS. Our Pixel 8a measured speech at −34 to −49 dBFS raw, so −30 and −40 here
  (−55, −65 dBFS) are a quiet voice at night.
- **w (pseudo-whispered):** each frame's spectral envelope (LPC, order 18) over noise instead of the voice, then
  turned down the same way. A proxy: real whispers also shift formants up. We know of no openly licensed
  whispered Polish set and didn't search further for this issue.
- **c and v (short phrases, plain and whispered):** each clip cut at its pauses (≥ 0.1 s) into the phrases
  between them, 0.6–3 s, 174 pieces. On 58 pieces the VAD found no speech even at normal level; the tables
  count the other 116. Pieces have no reference text of their own, so their WER is against the Nano's (Polish
  set) text of the same piece at normal level, and the Nano's own row reads 0 there.

Engines: **Ultra 1.2.3** is what the reporter runs: the int8 encoder (engines v1; the 4-bit encoder of #119 is
in no release yet) with SoftAgc as released up to 1.2.3 (+30 dB, 3 dB/s, `--soft-agc-1-2-3`; #176 lowered both).
**Ultra (main)** is the 4-bit encoder with today's SoftAgc. **Nano** is Cohere Transcribe 2.0 Nano 8-bit
(engines v19) with Polish set or on auto. **Canary 1B v2** is engines v14 with Polish set.

**Clearly not Polish** counts texts with a letter Polish doesn't write (Cyrillic, ő, é, ý, č, …) or that lingua
(lingua-language-detector 2.1.1, Apache-2.0) calls English. Lingua's other verdicts aren't counted: on short
texts it calls one Polish phrase in ten something else ("Tak." as Maori), while it called all 100 reference
sentences Polish.

## Results

Short phrases, clearly not Polish (of 116), and WER against the Nano's text at normal level:

| Engine | normal | −30 dB | −40 dB | whispered | whispered −30 dB |
|---|---|---|---|---|---|
| Ultra 1.2.3 | 2 (29.0) | 3 (42.4) | 20 (69.4) | 10 (62.6) | 14 (74.6) |
| Ultra (main) | 2 (24.7) | 11 (34.7) | 8 (76.9) | 13 (44.2) | 20 (60.5) |
| Nano, Polish set | 0 | 0 (25.4) | 1 (78.2) | 0 (43.3) | 0 (59.4) |
| Nano, auto | 7 (16.6) | 19 (33.6) | 27 (84.6) | 26 (48.3) | 38 (72.6) |
| Canary 1B v2, Polish set | 0 (27.2) | 0 (35.6) | 0 (77.6) | 1 (49.4) | 0 (70.3) |

At −40 dB most of every engine's pieces come out empty or nearly so (Ultra (main) 54 of 116 empty), which is
why its count there falls below −30 dB's. Of the 20 for Ultra 1.2.3 at −40 dB, 5 are Cyrillic and 11 English.

Full sentences (100 clips), clearly not Polish, and WER:

| Engine | normal | −20 dB | −30 dB | −40 dB | whispered | whispered −20 dB | whispered −30 dB |
|---|---|---|---|---|---|---|---|
| Ultra 1.2.3 | 0 (10.6) | 0 (11.2) | 0 (13.7) | 0 (27.9) | 1 (28.0) | 0 (29.5) | 0 (37.7) |
| Ultra (main) | 0 (8.4) | 0 (8.7) | 0 (10.1) | 2 (28.6) | 0 (14.8) | 0 (15.5) | 0 (20.2) |
| Nano, Polish set | 0 (8.4) | 0 (7.6) | 0 (8.9) | 0 (25.8) | 0 (14.0) | 0 (15.5) | 0 (19.1) |
| Nano, auto | 0 (8.0) | 0 (7.3) | 0 (8.8) | 2 (26.1) | 0 (13.9) | 0 (15.3) | 0 (19.2) |
| Canary 1B v2, Polish set | 0 (9.2) | | | 0 (31.5) | | | 0 (25.2) |

On full sentences the Nano with Polish set beats Ultra (main) by 1.3 points at −30 dB and 3.1 at −40 dB (95 %
paired bootstrap intervals [−2.6, −0.0] and [−5.3, −0.9]). It ties at normal level (−0.4) and at −20 dB (−1.3).
Ultra 1.2.3's int8 encoder is 2.1 points worse than main's 4-bit one at normal level, as #114 measured, and
nearly twice as bad on whispered speech (28.0 against 14.8).

**Where the switch comes from** (Ultra (main), short phrases, clearly not Polish of 116):

| Path | normal | −30 dB | whispered −30 dB |
|---|---|---|---|
| App session, SoftAgc (as above) | 2 | 11 | 20 |
| App session, platform-AGC stand-in (gain to −25 dBFS per piece) | 4 | 10 | 16 |
| No VAD, no gain: each piece whole into the model | 4 | 10 | 20 |

The same counts with or without the session around the model: the switch is the model's.

## The Polish-only Parakeet (GitHub #37)

`yuriyvnv/parakeet-tdt-0.6b-polish` (CC-BY-4.0) is Parakeet TDT 0.6B v3 fine-tuned on Common Voice 15,
M-AILABS and Minds14 Polish. Its card reports 6.07 % WER on its validation split and 11.81 % on Common Voice
17.0 test, on raw text with no normalisation. That can't be set beside our numbers: a different test set,
unnormalised text, no base-model figure on the same split, and Common Voice 15 train and 17.0 test may share
sentences (not checked). A Polish fine-tune would probably switch less, but it keeps v3's 25-language
vocabulary and still has no language input, so nothing guarantees Polish. With the Nano (Polish set) already at
zero switches and Ultra's accuracy or better, it isn't worth data-curator's vetting unless the Nano falls through
for Polish users.

## Reproduce

```sh
cd $WORK/harness-204   # tools/asr-bench, one level under $WORK
python -m asrbench.quiet_sets --work .. fleurs-pl --levels 0 20 30 40
python -m asrbench.quiet_sets --work .. --whisper fleurs-pl --levels 0 20 30
python -m asrbench.quiet_sets --work .. --chunks fleurs-pl --levels 0 30 40
python -m asrbench.quiet_sets --work .. --chunks --whisper fleurs-pl --levels 0 30
S="fleurs-pl-q0 fleurs-pl-q20 fleurs-pl-q30 fleurs-pl-q40 fleurs-pl-w0 fleurs-pl-w20 fleurs-pl-w30
   fleurs-pl-c0 fleurs-pl-c30 fleurs-pl-c40 fleurs-pl-v0 fleurs-pl-v30"
R="python -m asrbench.run --work .. --results results-204 --no-agc"
$R --soft-agc --engine parakeet-ultra $S
$R --soft-agc --engine cohere-transcribe-2-nano $S
$R --soft-agc --engine cohere-transcribe-2-nano --auto $S
$R --soft-agc --engine canary-1b-v2 $S
$R --soft-agc-1-2-3 --engine parakeet-ultra-int8 --model-dir ../models/parakeet-ultra --variant v1 $S
python -m asrbench.run --work .. --results results-204 --engine parakeet-ultra fleurs-pl-c0 fleurs-pl-c30 fleurs-pl-v30
$R --direct --engine parakeet-ultra fleurs-pl-c0 fleurs-pl-c30 fleurs-pl-v30
$LID_VENV/bin/python -m asrbench.report_204 label --work ..
python -m asrbench.report_204 table --work .. --kind c --runs parakeet-ultra cohere-transcribe-2-nano \
    cohere-transcribe-2-nano/@auto@noagc@softagc canary-1b-v2 parakeet-ultra-int8/@noagc@softagc123@v1
```

Canary 1B v2 ran only on the short-phrase sets and on full sentences at normal level, −40 dB and whispered −30 dB.
