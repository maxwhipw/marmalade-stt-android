# Canary 1B v2 among the languages the user speaks (#316)

**Question.** Canary 1B v2 has to be told a language. Since #247 other engines choose among the languages someone
speaks ([2026-12-language-lock.md](2026-12-language-lock.md)). Can Canary, is that as good as being told, and whom
would it help? The app does it since #316 (sherpa patch 0019).

## Answers first

- **Told the wrong language, Canary translates.** Told Slovenian, it writes spoken English in Slovenian: "And to
  re-establish." became "In da bi ga znova vzpostavili." The app told it the first of the user's languages, so that
  is what people got who speak Danish, Latvian or Slovenian and a second language: Canary is their recommendation
  (Parakeet Ultra is rated too low in those three to serve a pair).
- **It can choose among a set, at no cost in time.** In full sentences it chose right every time. In short phrases of
  2.5 s and more it goes wrong in about 1 of 100, in shorter ones often. Three or four languages are harder than two.
- **The live text of Danish and Slovenian often starts in the wrong language** and corrects itself.
- **English is safe.** With one of the ten languages Canary leads in beside it, 1 % of short English phrases were taken
  for the other one, 3 % in European Parliament recordings.
- **It needs a correction for its lean to some languages, as the Nano does,** and the same kind works: measured on
  noise alone. One fitted on speech did better on the recordings it came from and failed on others.
- **Next to Parakeet Ultra it is not a clear gain** for people who get Ultra today (Estonian, Finnish, Lithuanian,
  Romanian or Swedish with a second language): 9 % more of the words in short phrases of their own language, slightly
  fewer mistakes in sentences, slightly worse English, for twice the decoding time and a 666 MB download instead of
  402 MB.

## Method

The app's Canary files (`v14`), on a Ryzen AI Max+ 395, 2 threads a process, through the app's session and gain control.
The study behind the rule, `tools/asr-bench/asrbench/canary_set_study.py`, runs the recogniser's steps in Python, so
that one decode shows what every rule and pair would write. Told Slovenian and Swedish it finds as many words as
sherpa-onnx does (146 and 158 against 146 and 159; wrong 90 and 73 against 87 and 72); 52 of 60 Slovenian phrases have
the very same text. "Against before" and the tables of words after it are sherpa-onnx with patch 0019, the app's
decoder.

Canary's prompt names the language after four tokens that are always the same. Once it has read those, its decoder
scores the language tokens from the audio. They are fed one at a time anyway, so taking the best of the set is no
decoder step more than being told.

Sets as in #247, from the first 40 FLEURS test sentences a language: short phrases of 0.6 to 3 s at normal level
(`c0`), 30 dB quieter (`c30`) and pseudo-whispered (`v0`); 25 full sentences (`q0`). Romanian and Greek have few short
phrases (32 and 59). A phrase counts by its words that are in the sentence it was cut from ("found") and those that
aren't ("wrong").

## Does it choose right?

Decodes that got the wrong one of two languages, in brackets the error that causes against the text when told. Ten
languages: da el et fi lt lv nl ro sl sv.

| Speech | Decodes | With English | … with the correction | With a neighbour | … with the correction |
|---|---|---|---|---|---|
| Short, normal | 930 | 29 % (20.8) | **13 % (8.0)** | 30 % (19.3) | 25 % (14.7) |
| Short, 30 dB quieter | 915 | 33 % (26.8) | **17 % (12.4)** | 33 % (22.8) | 27 % (16.9) |
| Short, whispered | 917 | 50 % (52.5) | **32 % (30.2)** | 43 % (36.4) | 36 % (29.3) |
| Full sentences | 230 | 0 | **0** | 0 | 0 |

The Nano, with the same kind of correction, had errors of 1.4, 2.3 and 5.3 on short phrases. Canary is clearly weaker.

- **By language,** with English, corrected, normal level: Slovenian 35 %, Romanian 21 %, Lithuanian 18 %, Danish 17 %,
  Swedish and Latvian 11 %, Greek 8 %, Estonian 7 %, Finnish 4 %, Dutch 3 %.
- **By length,** the same way (with 0.6 s of lead-in; without Greek): 2.5 s and more, 5 wrong of 395; under 2 s, 86 of 254.
- **Neighbours** are harder: Slovenian with Italian 54 % and with Croatian 46 %, Estonian with Finnish 48 %,
  Lithuanian with Russian 41 %.
- **All 25 at once** is wrong in 43 %, so free detection is no option for this engine: on "Detect automatically"
  the app has it choose among the user's languages too.

**The correction.** On 40 clips of noise (`canary_set_study.py prior`, the Nano's method) English scores 0.5 to 2.8
above the others (standard error up to 0.4); that is added back. One number a language fitted on speech, on FLEURS sentences 41 to 80, did better
on the FLEURS test phrases, but took VoxPopuli's English for the other language far too often:

| Wrong choices with English | Ten languages, FLEURS | English, FLEURS | English, VoxPopuli | Romanian, VoxPopuli |
|---|---|---|---|---|
| None | 26 % | 0 % | 1 % | 20 % |
| From noise | 14 % | 1 % | **3 %** | 10 % |
| Fitted on speech | 6 % | 5 % | 12 % (Slovenian 25 %) | 5 % |
| Fitted, halved | 14 % | 1 % | 3 % | 13 % |

## Against before

sherpa-onnx with patch 0019, the app's decoder. Words found + wrong with English as the second language. The English
phrases are the same 125 for every language (100 in the second group), so they are counted once per language. In bold
what people get now; "before" is what the first group got until #316.

| Who | Speech | Parakeet Ultra | Canary, among the two | Canary, told right | Canary, told the other |
|---|---|---|---|---|---|
| da, lv, sl (Canary) | their own, short, all three kinds | 1242 + 1467 | **1402 + 1686** | 1501 + 1439 (before) | |
| | English, short, all three kinds | 2043 + 438 | **1987 + 565** | 1995 + 567 | 68 + 1855 (before) |
| | their own, sentences | 1175 + 240 | **1240 + 177** | 1240 + 177 (before) | |
| | English, sentences | 1680 + 72 | **1689 + 60** | 1689 + 60 | 84 + 1491 (before) |
| et, fi, lt, ro, sv (Ultra) | their own, short, normal level | **547 + 335** | 570 + 332 | 577 + 305 | |
| | English, short, normal level | **915 + 180** | 905 + 255 | 905 + 255 | |
| | their own, sentences | **2117 + 302** | 2149 + 264 | 2149 + 264 | |
| | English, sentences | **2800 + 120** | 2815 + 100 | 2815 + 100 | |

- For the first group the set costs 7 % of the words in short phrases of the first language and brings the second
  language back. Not one full sentence came out in the wrong language, in either group.
- A wrong choice shows as a text that differs from the one written when told right: 251 of 1,152 short phrases in the
  first group (22 %), 13 of 1,125 English ones.
- In the second group, in all three kinds of short phrases (the study's Python copy), Lithuanian gains most (623 → 747
  words found; Ultra wrote 179 of 675 phrases with letters Lithuanian doesn't have), Estonian a little (569 → 613).
  Finnish and Swedish hardly differ.
- Other second languages favour Ultra in full FLEURS sentences (#261): Ukrainian 5.6 against 13.1 % WER, Russian 5.8
  against 8.2, Italian 2.3 against 4.2, English 4.3 against 4.5.

| | Parakeet Ultra | Canary 1B v2 |
|---|---|---|
| Download | 402 MB | 666 MB |
| Decoding time (Pixel 6a) | 1 | 2.0 |
| Peak memory, app estimate | 1.4 GB (1.0 lean) | 1.9 GB (1.3 lean) |

## Three and four languages

Wrong choices, over ten first languages (those above) with English and one or two of de fr es it ru pl sv fi hr nl
(`canary_set_study.py sets`):

| Speech | Decodes | With English | … and a third | … and a fourth | English spoken: two | three | four |
|---|---|---|---|---|---|---|---|
| Short, normal | 948 | 14 % | 22 % | 27 % | 1 % | 2 % | 3 % |
| Short, 30 dB quieter | 930 | 18 % | 26 % | 31 % | 1 % | 3 % | 4 % |
| Short, whispered | 939 | 32 % | 41 % | 46 % | 0 % | 1 % | 1 % |
| Full sentences | 230 | 0 | 0 | 0 | 0 | 0 | 0 |

What a wrong choice costs is less than the count suggests: many are single words and names. Short phrases at normal
level, words found + wrong through sherpa-onnx (up to 100 a set; no wrong choice in any of the 25 sentences each):

| Among | Spoken | Wrong choices | Told | Among them |
|---|---|---|---|---|
| da en de | Danish | 15 of 100 | 205 + 102 | 200 + 103 |
| | English | 4 of 100 | 181 + 51 | 180 + 51 |
| | German | 12 of 100 | 239 + 80 | 237 + 78 |
| sl en de | Slovenian | 31 of 89 | 146 + 87 | 131 + 114 |
| | English | 4 of 100 | 181 + 51 | 180 + 51 |
| | German | 8 of 100 | 239 + 80 | 239 + 79 |
| lv en ru | Latvian | 19 of 100 | 123 + 84 | 113 + 92 |
| | English | 1 of 100 | 181 + 51 | 181 + 51 |
| | Russian | 5 of 100 | 161 + 68 | 160 + 69 |
| da en de sv | Danish | 19 of 100 | 205 + 102 | 197 + 105 |
| | English | 4 of 100 | 181 + 51 | 180 + 51 |

## Dutch with Danish, Latvian or Slovenian

Dutch alone gets Cohere Transcribe 2 Nano, which writes none of these three. Words found + wrong, short phrases at
normal level (up to 100) and 25 sentences; Canary among the two, the Nano told Dutch:

| Spoken | Nano, short | Canary, short | Nano, sentences | Canary, sentences |
|---|---|---|---|---|
| Dutch, with Danish | 297 + 26 | 280 + 44 | 563 + 24 | 561 + 27 |
| Dutch, with Latvian or Slovenian | 297 + 26 | 285 + 40 | 563 + 24 | 561 + 27 |
| Danish | 19 + 282 | 197 + 105 | 40 + 440 | 429 + 66 |
| Latvian | not run | 115 + 99 | not run | 384 + 66 |
| Slovenian | not run | 129 + 122 | not run | 427 + 45 |
## Changing language, and the live text

**Changing language between phrases** (`language_sessions.py switch`, six pieces a session in turn): with full
sentences 102 of 102 Finals came out in their piece's language for Slovenian and English and 84 of 84 for Danish and
English; with short phrases 16 of 18. Sessions whose Finals didn't match their pieces one to one are left out (3, 6 and
17 of 20).

**The live text** chooses again at every partial, and Canary does so on less audio than a Final has. Words taken back
per utterance, and clips whose live text or Final was decoded in more than one language of the set
(`language_sessions.py partials`; the Python copy of Canary; a fast phone's pace for Canary, a Pixel 6a's for the Nano):

| Engine, set | Clips | Told | Among them | Clips with both languages |
|---|---|---|---|---|
| Canary, sl en | Slovenian sentences | 8.19 | 8.08 | 18 of 25 |
| | Slovenian phrases | 2.85 | 3.74 | 40 of 80 |
| Canary, da en | Danish sentences | 9.59 | 10.37 | 15 of 25 |
| | Danish phrases | 2.12 | 2.22 | 37 of 80 |
| | English sentences | 5.32 | 5.32 | 0 of 25 |
| Canary, da de en | Danish sentences | 9.59 | 10.19 | 16 of 25 |
| Canary, en nl | Dutch sentences | 4.48 | 4.48 | 0 of 25 |
| | Dutch phrases | 2.12 | 2.18 | 5 of 80 |
| Nano, en nl | Dutch sentences | 6.32 | 6.32 | 0 of 25 |
| | Dutch phrases | 1.69 | 1.77 | 5 of 80 |

In Dutch and English, Canary is as steady as the Nano. In Slovenian and Danish the live text often starts in English
and turns when there is more to hear. In sentences that adds little to the words taken back (up to 8 %), in Slovenian
phrases a third.
## On a phone

Pixel 6a, Dictate, a debug build, clips fed in as the mic: sessions of six phrases of 2.2 to 3.3 s that change between
Danish and English at every pause.

| | English phrases | Danish phrases |
|---|---|---|
| Danish and English on the list | 9 of 9 in English | 8 of 9 in Danish; one came out in English ("Pamela Ferguson from University of") |
| Told Danish (as before, and with Danish as the recognition language) | 8 translated into Danish, 1 lost | 9 of 9 in Danish |

With only English on the list, spoken Danish came out in English. The choice costs no time: the same eight Danish
phrases, twice each, took 541 ms a decode among the two and 559 ms told Danish.

## Not measured

The other languages Canary writes as someone's first language; the keyboard and other apps' speech input on a phone.
