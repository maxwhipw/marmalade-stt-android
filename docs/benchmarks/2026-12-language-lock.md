# Holding engines to the languages the user speaks (#247)

**Question.** The setup guide knows which languages someone speaks. Which engines can be held to them, one or several,
and is that at least as accurate as letting them detect freely?

## Answers first

- **One language: tell the engine, wherever it can be told.** Nowhere in our data does that cost accuracy, and on
  phrases of a second or two it helps most where detection is weakest: 30 dB quieter, Whisper turbo found 101 Hindi
  words told and 50 detecting. Nemotron 3.5 and Qwen3-ASR gain too.
- **Qwen3-ASR has to write the language itself.** Put in its prompt, as before, a told language cost accuracy: 20.9 %
  against 13.7 % of characters wrong in Cantonese.
- **Several: Cohere Transcribe 2 Nano, Whisper turbo and Qwen3-ASR can choose among them**, in the same decode
  (sherpa-onnx patch 0018). It is mostly better than free detection and rarely worse. For the Nano with English as the
  second language it is nearly as good as being told.
- **The Nano needs a correction for that.** Hearing little, it leans to English. One number per language, measured on
  noise alone, takes that back; it held on eight languages it wasn't tried on.
- **Nemotron 3.5 and GigaAM Multilingual can't be limited to a set.** They take the language and never write one.
- **Parakeet Ultra takes no language, and it does drift:** at a normal level 5 % (Czech) to 34 % (Croatian) of short
  phrases came out in another language. Canary 1B v2, told the language, does so in 1 of 398.

## Method

`tools/asr-bench` on a Ryzen AI Max+ 395, 2 threads a process, with the app's own files, session and gain control
(`run.py --no-agc --soft-agc`), sherpa-onnx v1.13.8 with patches 0001 to 0018. Sets from the FLEURS test splits, the
first 40 clips per language, made by `asrbench/quiet_sets.py` as in #204:

- **short phrases:** each clip cut at its pauses into pieces of 0.6 to 3 s, at a phone's normal level (`c0`), 30 and
  40 dB quieter (`c30`, `c40`), and pseudo-whispered (`v0`, `v30`);
- **full sentences** at normal level and 30 dB quieter (`q0`, `q30`).

Pieces have no reference text of their own. Two measures stand in:

- **against the told text** (the Nano): the error against what the same decode writes when told the right language. It
  shows only what choosing the language costs. WER, CER in Japanese and Chinese.
- **words found and wrong** (the other engines): a piece's words that are in the sentence it was cut from, and those
  that aren't. It favours no engine. Pairs of letters in Thai, Chinese, Cantonese and Japanese.

## Cohere Transcribe 2 Nano

Its prompt ends with the language, or `<|unklang|>` for auto-detect. The decoder, given the prompt up to there, also
predicts the language token: right on 280 of 280 full sentences (20 in each of its 14 languages), with all of the
probability on language tokens. So patch 0018 stops the prompt one token short, takes the best of the user's languages
and goes on: one decoder step more, no second decode.

**It leans to English.** On audio with no speech in it, English's score is 2.1 to 4.0 above the other languages'. On a
quiet phrase that lean decides. `tools/cohere2/language_prior.py` measures it on 40 clips of synthetic noise (standard
error 0.02 at most) and the app adds the difference back (`COHERE_NANO_LANGUAGE_BONUS`). No speech goes into the
numbers. They were first tried on Polish, German, Greek, Spanish and Japanese; the other eight languages were decoded
only after they were fixed.

Error against the told text, in brackets the share of decodes that got a wrong language:

| Spoken, and the set | Decodes | Free | Best of the set | With the bonus (the app) |
|---|---|---|---|---|
| **8 languages not looked at before** (fr it pt nl ko vi zh ar), set with English: normal | 806 | 9.4 | 5.0 (8 %) | **1.4** (2 %) |
| … 30 dB quieter | 807 | 12.1 | 8.6 (12 %) | **2.3** (4 %) |
| … whispered | 799 | 26.7 | 22.6 (22 %) | **5.3** (7 %) |
| … full sentences | 337 | 0.2 | 0.0 | **0.0** |
| The same 8, set with one other language: normal | 1612 | 9.4 | 4.1 (7 %) | **3.7** (6 %) |
| … 30 dB quieter | 1614 | 12.1 | 4.5 (8 %) | **4.0** (7 %) |
| … whispered | 1598 | 26.7 | 10.5 (15 %) | **9.7** (14 %) |
| The same 8, four languages: normal | 806 | 9.4 | 6.6 (11 %) | **5.7** (10 %) |
| … 30 dB quieter | 807 | 12.1 | 9.6 (14 %) | **6.8** (11 %) |
| … whispered | 799 | 26.7 | 23.3 (26 %) | **15.3** (20 %) |
| … full sentences | 337 | 0.2 | 0.0 | **0.0** |
| English spoken, set with one other: normal | 1144 | 2.4 | 0.2 (1 %) | **1.0** (3 %) |
| … 30 dB quieter | 1040 | 3.3 | 0.0 | **0.3** (1 %) |
| … whispered | 1131 | 3.4 | 0.0 | **0.9** (2 %) |
| The first 5 (pl de el es ja), set with English: normal | 395 | 9.5 | 6.2 (12 %) | **1.1** (3 %) |
| … 30 dB quieter | 393 | 17.0 | 15.1 (21 %) | **4.0** (7 %) |
| … whispered | 395 | 27.1 | 20.5 (25 %) | **6.0** (10 %) |

The three middle blocks pair each language with hard neighbours (Italian with French and Portuguese, Korean with
Japanese and Chinese). Of the 199 cells behind this table the bonus is worse than free detection in three, all
English speech: held to nine languages at once (2.8 against 2.4, whispered 4.4 against 3.4), and whispered with Arabic
(4.4 against 3.4). Two languages that are both not English gain little from the bonus, as it moves them alike.

**Through the app's own decoder** (sherpa-onnx with patch 0018; the table above is the same choice made in Python).
Phrases, words found / wrong (Chinese: pairs of letters), and WER of full sentences (Chinese CER):

| Language | Phrases | Told | With English | Detecting | Sentences, told | With English |
|---|---|---|---|---|---|---|
| Polish, normal | 174 | 342 / 95 | 342 / 95 | 329 / 108 | | |
| French, 30 dB quieter | 106 | 289 / 88 | 290 / 88 | | 4.91 | 4.91 |
| Korean, 30 dB quieter | 169 | 216 / 119 | 215 / 126 | | 11.50 | 11.50 |
| Arabic, 30 dB quieter | 92 | 174 / 67 | 173 / 68 | | 4.16 | 4.30 |
| Chinese, 30 dB quieter | 127 | 401 / 98 | 401 / 113 | | 7.58 | 7.65 |

**Changing language between phrases.** Sessions of six pieces that alternate between two languages (three in the
last), each piece a Final of its own (`language_sessions.py switch`): Polish and English 24 of 24 Finals in their
piece's language, Korean and English 36 of 36, French, English and German 34 of 36. A wrong pick never carried over:
nothing is kept between decodes. (74 sessions whose Finals didn't match their pieces one to one, because a pause
inside or between pieces ended a phrase elsewhere, are left out.)

**The live text** is decoded again and again while someone speaks, so its language can change between two partials.
Words taken back per utterance, as told / detecting / among the set: Korean sentences 5.50 / 5.70 / 5.85, English 5.00
/ 4.85 / 4.95; Italian phrases 30 dB quieter 1.87 detecting and 1.93 among the set, Polish 4.07 and 3.43. That is no
more flicker than today.

**On a phone** (Pixel 6a, Dictate, the clip fed in as the mic, a debug build). Sessions that change between Polish and
English at every pause, 1.2 to 3.2 s a phrase:

- Clear phrases, six a session: every one of 18 came out in its own language with the set, and also with free detection
  and when told the wrong language. The Nano follows what it hears clearly, whatever it is told.
- Seven phrases that are hard to place show the choice at work. The name "Raju" in an
  English sentence: "ラーシュ。" free, "Rahu." with the set. Polish "cząstki zwane atomami", 30 dB quieter:
  "Qui se voit na automobile." free, "Kiedy one a to mały?" with the set: wrong words, but Polish. With only Polish on
  the list, the session's texts were the same as when told Polish.
- The extra decoder step doesn't show. Over 30 pairs of the same phrase, a decode took 291 ms on
  average with the set and 294 ms told, and single pairs differed by up to 64 ms either way.

## Whisper Large v3 Turbo

Whisper scores its 100 language tokens after the first decoder step; patch 0018 takes the best of the user's.

Phrases, words found / wrong (Thai and Cantonese: pairs of letters). "Told" is the hint, or a set of one:

| Language | Phrases | Told | With English | Detecting |
|---|---|---|---|---|
| Polish, normal | 174 | 333 / 129 | 324 / 142 | 315 / 149 |
| Hindi, 30 dB quieter | 60 | 101 / 77 | 83 / 95 | 50 / 118 |
| German, 30 dB quieter | 60 | 127 / 73 | 128 / 77 | 127 / 78 |
| Japanese, 30 dB quieter | 60 | 130 / 21 | 130 / 21 | 130 / 21 |
| Czech, normal | 60 | 98 / 71 | 93 / 82 | 86 / 86 |
| Hungarian, normal | 60 | 94 / 45 | 83 / 59 | 83 / 59 |
| Croatian, normal | 60 | 49 / 75 | 37 / 96 | 32 / 100 |
| Bulgarian, normal | 60 | 94 / 101 | 78 / 132 | 80 / 122 |
| Slovak, normal | 53 | 73 / 52 | 73 / 47 | 70 / 55 |
| Thai, normal | 60 | 475 / 127 | 466 / 170 | 461 / 153 |
| Cantonese, normal, as `yue` | 60 | 68 / 185 | 31 / 485 | 98 / 121 |
| Cantonese, normal, as `zh` (the app) | 60 | 98 / 83 | 98 / 107 | 98 / 121 |
| English, 30 dB quieter (sets with Polish, Hindi) | 60 | | 99 / 30 | 99 / 30 |

**Cantonese goes as Chinese.** Turbo knows a `yue` token but hears Cantonese as `zh`. Held to `yue` it did worse than
detecting, and held to `yue` and English it wrote English translations. So the app names Chinese for it
(`WHISPER_LANGUAGE_CODES`).

**With English in the set, turbo leans to English on short phrases,** as the Nano does, so in Bulgarian and Thai the set
is no better than detecting, and in Croatian only a little. It has no correction (turbo is recommended for no language,
#264).

Full FLEURS sentences: telling it made no language significantly worse in 26 languages, counting earlier runs (#37, #77,
#104, #105, #108), where most differ by nothing. Vietnamese, checked again with today's loop guard on 100 clips: 10.3
told, 10.1 detecting (+0.2, 95 % 0.0 to 0.6), 3 clips differ, no runaway. It gains where detection takes the language
for a neighbour, and there a set with English is enough. WER or CER on 20 clips, detecting → with English: Telugu 110 →
54, Kannada 101 → 34, Gujarati 79 → 51, Marathi 43 → 30. Belarusian told: 70 → 53.

## Qwen3-ASR

It begins its answer with `language Polish<asr_text>`, or `language None` where it hears no speech. Until that is
written, patch 0018 lets only the user's languages and `None` compete.

**One language is written that way too.** Until now a told language went into the prompt, and there it cost accuracy: in
Cantonese it did clearly worse than detecting. The tokens are the same either way. We
think the int8 decoder rounds more coarsely over a whole prompt than over single steps, but didn't check. Full FLEURS
sentences, 40 clips, CER for Cantonese, Chinese and Thai, WER for the others:

| Language | In the prompt | Written (now) | Detecting | Written − in the prompt (95 %) |
|---|---|---|---|---|
| Cantonese | 20.9 | 13.7 | 13.7 | −7.3 (−12.3 to −2.3) |
| Macedonian | 72.0 | 46.1 | 79.2 | −25.9 (−35.3 to −16.6) |
| Malay | 27.3 | 23.7 | 27.5 | −3.6 (−6.6 to −0.4) |
| Filipino | 46.0 | 44.6 | 44.6 | −1.5 (−3.9 to +0.9) |
| Thai | 13.8 | 12.7 | 13.1 | −1.2 (−3.2 to +0.4) |
| Korean | 17.5 | 16.3 | 16.3 | −1.2 (−3.4 to +0.9) |
| Chinese | 7.3 | 6.9 | 6.9 | −0.4 (−0.9 to +0.2) |

It takes the steps detection always took, a few tokens a phrase.

Phrases (80 a language), words found / wrong (Thai, Cantonese, Japanese and Chinese: pairs of letters):

| Language | Told, in the prompt | Told, written (now) | With English | Detecting |
|---|---|---|---|---|
| Polish, normal | 109 / 107 | 106 / 105 | 106 / 105 | 90 / 113 |
| Korean, normal | 92 / 56 | 92 / 59 | 90 / 62 | 89 / 60 |
| Thai, normal | 681 / 112 | 674 / 121 | 675 / 127 | 652 / 134 |
| Cantonese, normal | 120 / 93 | 124 / 89 | 124 / 89 | 121 / 84 |
| Polish, 30 dB quieter | 85 / 130 | 80 / 136 | 80 / 148 | 67 / 144 |
| German, 30 dB quieter | 167 / 78 | 163 / 86 | 158 / 90 | 152 / 89 |
| Thai, 30 dB quieter | 541 / 133 | 567 / 121 | 567 / 120 | 522 / 148 |
| Japanese, 30 dB quieter | 159 / 42 | 161 / 43 | 161 / 43 | 157 / 55 |
| Korean, 30 dB quieter | 84 / 72 | 83 / 70 | 83 / 75 | 81 / 73 |
| Chinese, 30 dB quieter | 292 / 30 | 293 / 31 | 293 / 31 | 293 / 31 |
| English, 30 dB quieter (sets with Polish; Chinese) | | | 142 / 36; 142 / 34 | 142 / 34 |

"With English" and "detecting" are from the build before a told language was written. That change doesn't touch them:
the 80 quiet Polish phrases with English came out the same on both builds.

Its live text rewrites itself a lot whatever it is told: 52.6 words taken back per utterance told, 51.6 detecting and
49.2 among Polish and English (5 Polish sentences, 61 partials).

## Nemotron 3.5 and GigaAM Multilingual

Both are transducers that take the language as an input and never write one, so there is no choice to limit: they can
be told one language, or detect freely.

Phrases 30 dB quieter, Nemotron 3.5 (1120 ms), words found and wrong:

| Language | Told | Detecting |
|---|---|---|
| Hindi (106) | 187 / 35 | 172 / 33 |
| Vietnamese (91) | 161 / 50 | 156 / 49 |
| Arabic (92) | 158 / 64 | 157 / 64 |

GigaAM Multilingual was measured in #208: short Uzbek came out in Cyrillic 29 times in 697 on auto, never when told.

## Parakeet Ultra: how often it drifts

It takes no language and writes none. #204 measured this for Polish; here are the five languages where it is the
recommendation and Canary 1B v2 is about as accurate on FLEURS, with Polish beside them. "Another language" counts a
text with a letter the language doesn't write (Cyrillic in Croatian, Latin in Bulgarian) or one that lingua calls
English; Canary 1B v2 is told the language.

Phrases clearly in another language, of those with any words, Ultra · Canary 1B v2:

| Language | Normal | 30 dB quieter | 40 dB quieter | Whispered | Whispered, 30 dB quieter |
|---|---|---|---|---|---|
| Bulgarian | 21/100 · 0/100 | 22/100 · 0/101 | 33/75 · 0/75 | 38/96 · 0/99 | 47/93 · 0/97 |
| Croatian | 28/82 · 0/81 | 22/77 · 0/77 | 15/27 · 0/29 | 32/79 · 0/79 | 30/74 · 0/75 |
| Hungarian | 12/104 · 0/117 | 15/103 · 0/104 | 8/54 · 0/57 | 18/98 · 0/109 | 19/102 · 0/105 |
| Czech | 3/60 · 1/65 | 7/58 · 0/59 | 3/21 · 1/23 | 10/55 · 1/59 | 12/51 · 0/56 |
| Slovak | 2/35 · 0/35 | 4/37 · 0/36 | 6/23 · 0/25 | 5/35 · 0/37 | 10/38 · 0/37 |
| Polish | 3/116 · 0/118 | 11/117 · 0/115 | 8/62 · 0/75 | 13/110 · 1/117 | 23/116 · 0/118 |

Words found + wrong, the same way:

| Language | Normal | 30 dB quieter | 40 dB quieter | Whispered | Whispered, 30 dB quieter |
|---|---|---|---|---|---|
| Bulgarian | 218+101 · 215+120 | 197+121 · 199+131 | 82+143 · 98+126 | 141+168 · 175+182 | 104+210 · 157+184 |
| Croatian | 119+132 · 144+112 | 103+144 · 127+128 | 13+62 · 23+76 | 63+195 · 98+185 | 54+192 · 87+179 |
| Hungarian | 229+124 · 236+132 | 222+136 · 228+135 | 102+69 · 107+103 | 164+189 · 176+228 | 163+193 · 177+212 |
| Czech | 141+54 · 148+57 | 116+75 · 128+74 | 33+37 · 32+58 | 90+98 · 109+99 | 62+110 · 82+105 |
| Slovak | 68+40 · 78+35 | 60+52 · 71+43 | 27+40 · 38+42 | 45+65 · 71+47 | 38+82 · 51+81 |
| Polish | 349+81 · 340+102 | 309+120 · 313+140 | 129+104 · 137+133 | 264+157 · 263+197 | 220+221 · 210+272 |

At a normal level Ultra strays in a fifth of the Bulgarian phrases and a third of the Croatian, a tenth of the
Hungarian, and one in twenty of the Czech and Slovak: Croatian "vaterpolo" became "Ватер полу", Hungarian "Köszönöm."
"Как на разные.". Quieter, it strays more. Canary 1B v2, told the language, finds more of the words in 23 of the 25
cells of those five languages; the two it loses are Bulgarian at a normal level (215 against 218) and Czech at −40 dB
(32 against 33). It also writes more, so on whispers and at −40 dB its wrong words are often more too. The sets are
small, 53 to 163 phrases from the first 40 sentences of each language.
