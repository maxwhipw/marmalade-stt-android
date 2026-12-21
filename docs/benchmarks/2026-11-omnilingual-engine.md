# Omnilingual ASR 300M as an engine: Pixel 6a against Whisper turbo, accuracy per turbo language (#180, 2026-11-14)

**Question (2026-11-13).** Meta's Omnilingual ASR 300M CTC v2 is to become the engine for the nine languages the
app covers with nothing (Malayalam, Nepali, Punjabi, Assamese, Sindhi, Amharic, Georgian, Burmese, Khmer) plus
Gujarati, Kannada, Tamil and Telugu. How much faster than Whisper turbo is it on a Pixel 6a, and how do the error
rates compare in the languages turbo is recommended for? Turbo is too heavy for many phones, so Omnilingual could
replace it as the recommended engine where its accuracy holds up, and a multilingual speaker might be better
served by one engine for all their languages than by one that handles only one of them. This is stage 1: the
engine runs in debug builds (`DebugEngines`, `EngineFamily.OMNILINGUAL_CTC`), and these are the numbers for
deciding stage 2.

## Answer in short

- **Stage 2 (#184): shipped** as a user engine for ml ne pa as sd am ka my km and gu kn ta te, with every
  other Indic script folded into the user's (Gujarati SVQ CER 34.1 → 14.0 on the host, 26.3 → 14.2 on the
  Pixel 6a). See "Stage 2: shipped" for the fold, the phone check, the SpeedBudget row and a per-language table
  of the languages where turbo is still the pick.
- **On the Pixel 6a it is 4–23× faster than Whisper turbo on the Indic clips (2.6× on English) and needs under
  half its memory.** Decode time over audio time 0.39–0.61 against turbo's 2.1–8.9 on the Indic clips (Gujarati:
  3.7 s against 91 s for the same 10 s clip), about 0.7–1.0 GB of its own memory against turbo's 1.5–1.9 GB, and
  live text from 0.3–2.9 s into an utterance (turbo shows nothing until the end). End of speech → Final takes
  2–10 s, longest after long utterances (turbo: 10 s in English, 15–100 s on the Indic clips).
- **It is far more accurate than turbo in Gujarati, Kannada, Tamil, Telugu and Marathi**, and better in Armenian
  and Swahili: a quarter to three quarters of turbo's character errors on FLEURS (a quarter to a half in the
  first four), and still ahead in Kannada and Tamil (clearly) and Telugu (on words; characters at the edge of
  significance) on SVQ recordings outside FLEURS. Persian is a tie.
- **Its one real weakness is the script.** It takes no language, so in close language pairs some texts come out
  in the neighbour's script: on SVQ, 24 of 100 Gujarati recordings in Devanagari (which cancels its lead there:
  CER 34.1 against turbo's 31.9) and 20 of 100 Urdu ones in Devanagari. For Gujarati, mapping Devanagari letters
  onto the parallel Gujarati block (one fixed offset) brings its SVQ CER to 14.4. Worth building in stage 2.
- **Turbo stays the better engine for Turkish, Norwegian, Hebrew, Urdu, Thai and Indonesian** (all clearly), and
  Nemotron 3.5 for Hindi. Omnilingual writes lower case with no punctuation and spells numbers out everywhere.
- **For bilingual users, Omnilingual is never the best single engine for a pair with English**: its English WER
  is 20 (Parakeet Ultra 5.6, turbo 5.9). It wins only where the other language's engine is weak (Tamil + English:
  mean WER 35.5 against turbo's 39.8, all from its Tamil). The real finding there: **an engine set to Hindi or Urdu
  wrecks English** (Nemotron set to Hindi: English WER 99.9; turbo set to Urdu: 93, both writing English in the
  other script), while **Nemotron on auto-detect does both well** (Hindi 14.6, English 11.1).
- **FLEURS flatters it**: its training data includes FLEURS's train split (paper §3.3), so the SVQ rows are the
  fairer check. They agree in direction everywhere but Gujarati, where the script problem shows up (and Hindi,
  where neither difference is significant).

| Language | Recommendation | Why (one line) |
|---|---|---|
| ml ne pa as sd am ka my km | **Fallback: the only engine** | FLEURS CER 7–23 where the app has nothing; Sindhi texts sometimes in another script (8 of 50) |
| gu | **Recommended over turbo**, with a script fix | FLEURS CER 6.9 vs 26.8; SVQ ties unless Devanagari output is mapped to Gujarati (14.4 vs 31.9); 23× faster on the 6a |
| kn te ta | **Recommended over turbo** | CER a third to a half of turbo's on FLEURS, 55–80 % on SVQ; 5–11× faster on the 6a, half the memory |
| mr | **Recommended over turbo** (new: not in A1) | FLEURS CER 15.6 vs 26.2, WER 49 vs 88; turbo is hinted Marathi today |
| hy sw | **Recommended over turbo** (new) | FLEURS CER 6.1 vs 10.0 and 8.5 vs 11.4, WER 27 vs 49 and 24 vs 38; no SVQ check for these |
| fa | **Tie: either** (the app's cost rule would pick Omnilingual) | FLEURS CER 8.1 vs 8.9 (not significant), WER 29 vs 31; turbo punctuates |
| tr nb he ur th id | **Turbo stays**; Omnilingual only on phones too small for turbo | Turbo clearly ahead: CER +4 to +18 for Omnilingual (Urdu in Devanagari, Thai full of `<unk>` gaps); Indonesian ties on characters but Omnilingual makes 19 more word errors per 100 |
| hi | **Nemotron 3.5 stays** | Nemotron CER 6.5 / 7.4 (FLEURS / SVQ) vs Omnilingual 14.8 / 17.9 |
| en es | **No** | Parakeet Ultra 5.6 / 2.5 WER vs 20.0 / 11.0 |
| lo | **No** | Writes mostly Thai script (#175) |

Phone fit: Omnilingual's own peak at the 28 s utterance cap was 1.0 GB (`ls28-1`), so with the app's 180 MB
baseline it needs a phone with about 3 GB of RAM by the recommender's 40 % rule, where turbo (2.27 GB) needs
5.5 GB. Speed is the tighter limit: at 0.4–0.6 of real time on the 6a, a phone half its speed would decode at
about real time and wait twice as long for each Final. Every phone that can run turbo runs it easily.

## Method

- **App backend.** `EngineFamily.OMNILINGUAL_CTC` builds sherpa-onnx's `OfflineOmnilingualAsrCtcModelConfig` from
  the model file (`FileRole.ENCODER`) and `tokens.txt`, no language, no tail padding (as `tools/asr-bench`
  runs it), the same offline session as Whisper with live partials. The vendored sherpa-onnx already builds the
  model and its JNI; no native change. The engine is a `DebugEngines` candidate (debug builds only, files pushed
  over adb, listed in `-PlistDebugEngines` builds) with the two pinned files of
  `sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-v2-int8-2026-02-05.tar.bz2`.
- **Pixel 6a.** A debug build with its own package (`-PdebugIdSuffix`), the speed-bench service
  (`tools/speed-bench`), 4 threads (the service's threads run on cores 0–5), screen held awake, on the charger,
  ONNX Runtime's default tuning (arena on). One run per language, the same clips for every engine in it: three
  FLEURS test clips of 5–17 s each in Gujarati, Kannada, Tamil, Telugu, Hindi and English, nine for Malayalam,
  Nepali and Amharic together (Omnilingual only), plus `ls28-1` (27 s, LibriSpeech) in the English run for memory
  at the utterance cap. Whisper turbo ran hinted with the clips' language (`--es language`), as a user who picked
  it; Hindi also ran Nemotron 3.5 (the app's Hindi engine), English Parakeet TDT_CTC 110M (the lightest
  English engine). The first clip of each language also played through a live session in real time
  (`--es sessionClips`, new in this issue): first text and end of speech → Final. Two passes: the clips as
  FLEURS recorded them (−13 to −63 dBFS; two near-silent ones gave the VAD nothing), then levelled like the host
  harness's AGC stand-in (−25 dBFS, at most +30 dB). The tables are pass 2; pass 1 agreed on the order
  everywhere (Omnilingual RTF 0.37–0.50, turbo 1.27–8.39, leaving out the near-silent Kannada clip neither
  decoded). Omnilingual read 10–50 % slower in pass 2: the levelled clips give the VAD more speech, and each run
  kept one engine order, so read differences under that as noise.
- **Host accuracy.** `tools/asr-bench` through the app's pipeline (AGC stand-in, Silero VAD, offline session,
  greedy, 2 threads) on a desktop CPU with AVX-512 VNNI, so int8 is exact. Whisper turbo runs as the app runs it:
  hinted where the app offers a hint (tr nb he ur kn te gu mr hi id), on auto-detect with the language as the
  spoken one where it doesn't (fa sw th hy ta: `@auto@spoken`, its token budget applies). WER and CER after
  `score.normalise_world` (CER without spaces), differences with a 95 % paired bootstrap over clips
  (`asrbench.report_175`), the script of every text (`script_class`), `asrbench.report_180` for the pairs.
  Sets: FLEURS test (50–200 clips) for every language Whisper turbo is recommended for that has a FLEURS set on
  the bench host (13 of them), and **SVQ** (Google's Simple Voice Questions, clean condition, 100 recordings each,
  new sets `svq-<lang>`) for Gujarati, Kannada, Telugu, Tamil, Urdu, Hindi and Indonesian.

## Pixel 6a: speed and memory

Pass 2 (levelled clips). RTF is decode time over audio time over the run's clips; own memory is peak − baseline
RSS of the turn; first text and end → Final are the two plays of the session clip; the error rates are over the
run's three clips (a few dozen words: read them as a sanity check, the host tables below are the measurement).

| Clips | Engine | Load | Own memory | RTF | Decode per clip (s) | First text (s) | End of speech → Final (s) | CER / WER |
|---|---|---|---|---|---|---|---|---|
| Gujarati (7, 14, 10 s) | **Omnilingual** | 1.9 s | 674 MB | **0.39** | 2.5 / 5.6 / 3.7 | 1.10 / 0.92 | 2.2 / 3.7 | 8 / 33 |
| | Whisper turbo (gu) | 4.3 s | 1,611 MB | 8.88 | 32.2 / 147.4 / 90.6 | – | 39.4 / 35.9 | 26 / 66 |
| Kannada (17, 8, 13 s) | **Omnilingual** | 3.1 s | 823 MB | **0.57** | 9.4 / 4.1 / 8.0 | 0.31 / 0.34 | 9.6 / 7.5 | 5 / 31 |
| | Whisper turbo (kn) | 3.1 s | 1,855 MB | 5.59 | 97.6 / 44.4 / 69.2 | – | 79.5 / 99.7 | 19 / 71 |
| Tamil (6, 13, 13 s) | **Omnilingual** | 3.1 s | 686 MB | **0.52** | 3.3 / 6.3 / 7.0 | 0.43 / 0.32 | 3.3 / 3.9 | 15 / 62 |
| | Whisper turbo (ta) | 4.1 s | 1,545 MB | 2.76 | 16.8 / 26.1 / 45.3 | – | 17.3 / 23.3 | 22 / 81 |
| Telugu (8, 8, 12 s) | **Omnilingual** | 2.9 s | 681 MB | **0.61** | 5.1 / 4.8 / 7.6 | 1.69 / 1.41 | 3.5 / 3.1 | 9 / 40 |
| | Whisper turbo (te) | 2.9 s | 1,572 MB | 6.74 | 61.2 / 51.5 / 79.3 | – | 41.3 / 47.1 | 31 / 98 |
| Hindi (9, 5, 12 s) | Omnilingual | 2.5 s | 676 MB | 0.47 | 3.7 / 2.5 / 5.9 | 0.37 / 0.35 | 3.2 / 2.7 | 14 / 39 |
| | **Nemotron 3.5** (hi) | 3.6 s | 1,299 MB | **0.28** | 2.3 / 1.7 / 3.3 | 1.64 / 1.58 | 1.1 / 0.8 | 6 / 11 |
| | Whisper turbo (hi) | 3.9 s | 1,552 MB | 2.09 | 15.0 / 14.9 / 24.2 | – | 15.3 / 18.1 | 16 / 41 |
| English (6, 16, 7 s + 27 s) | Omnilingual | 2.6 s | 993 MB | 0.50 | 1.9 / 6.7 / 2.8 / 16.7 | 1.27 / 1.26 | 4.2 / 4.4 | 4 / 9 |
| | **Parakeet 110M** | 1.5 s | 372 MB | **0.05** | 0.2 / 0.7 / 0.4 / 1.3 | 0.97 / 1.01 | 1.2 / 1.2 | 1 / 2 |
| | Whisper turbo (en) | 3.3 s | 1,847 MB | 1.28 | 8.9 / 21.6 / 11.7 / 29.9 | – | 9.5 / 9.9 | 1 / 2 |
| Malayalam, Nepali, Amharic (9 clips, 6–15 s) | Omnilingual | 2.5 s | 803 MB | 0.39 | 2.4–6.7 | 0.29–2.85 | 2.3–6.5 | 6 / 36 |

- **Turbo's cost is the text it writes**: Gujarati and Telugu need the most tokens and run 7–9× slower than real
  time; English 1.3×. Omnilingual's CTC head writes every token in one pass, so its cost is the encoder's, about
  the same in every language.
- **Omnilingual's decode time grows somewhat faster than the audio at the long end**: in the English run, RTF
  0.33–0.41 on the 6–16 s clips and 0.62 on the 27 s one (a wav2vec 2.0 encoder attends over the whole
  utterance); across languages the clip-to-clip spread (0.35–0.62) is wider than any trend. End of speech → Final
  is one more decode of the whole utterance, so long utterances wait longest (9.6 s after a 17 s one). Stage 2 may
  want a shorter utterance cap for it, or to drop live partials on slow phones (each partial is a decode too).
- **Memory**: 0.7–0.8 GB on these clips, 1.0 GB at the 27 s cap; turbo 1.5–1.9 GB; Nemotron 1.3 GB.
- Raw results: `2026-11-omnilingual-engine-6a/` (`c180-p1-*` as recorded, `c180-p2-*` levelled). Per-turn table:
  `PYTHONPATH=tools/asr-bench python3 tools/speed-bench/per_turn.py <clip dir> <json>…`.

## Accuracy in every language turbo is recommended for (FLEURS)

Whisper turbo as the app runs it against Omnilingual, same clips. Bold differences have a 95 % interval clear of
0; negative is Omnilingual better. ⚑ Omnilingual trained on FLEURS's train split.

| Language | n | Turbo | Turbo WER / CER | Omnilingual ⚑ WER / CER | ΔCER (95 %) | ΔWER (95 %) | Omnilingual texts in another script |
|---|---|---|---|---|---|---|---|
| Turkish | 100 | hinted | 7.3 / 1.9 | 27.5 / 6.1 | **+4.3** (+3.1 … +5.5) | **+20.2** (+17.7 … +22.9) | 0 |
| Norwegian | 100 | hinted | 9.0 / 2.7 | 25.7 / 6.5 | **+3.8** (+3.1 … +4.5) | **+16.7** (+14.4 … +19.1) | 0 |
| Hebrew | 200 | hinted | 28.0 / 11.0 | 49.3 / 16.4 | **+5.3** (+4.4 … +6.2) | **+21.4** (+18.8 … +23.7) | 1 (Arabic) |
| Urdu | 50 | hinted | 26.1 / 10.3 | 41.3 / 23.5 | **+13.2** (+5.5 … +22.3) | **+15.2** (+8.1 … +23.4) | 8 (Devanagari) |
| Persian | 50 | auto | 30.8 / 8.9 | 29.0 / 8.1 | −0.8 (−2.0 … +0.2) | −1.8 (−4.9 … +1.6) | 0 |
| Swahili | 50 | auto | 37.8 / 11.4 | 23.8 / 8.5 | **−2.9** (−4.7 … −1.2) | **−14.1** (−17.6 … −10.1) | 0 |
| Thai | 50 | auto | 107 / 15.5 | 288 / 22.9 | **+7.4** (+5.3 … +9.8) | (Thai has no spaces: read CER) | 6 mixed; many `<unk>` gaps |
| Armenian | 50 | auto | 48.5 / 10.0 | 27.3 / 6.1 | **−3.9** (−5.2 … −2.4) | **−21.2** (−25.3 … −16.8) | 0 |
| Tamil | 50 | auto | 73.6 / 24.1 | 51.1 / 10.8 | **−13.3** (−21.3 … −7.9) | **−22.6** (−26.4 … −18.9) | 1 mixed |
| Telugu | 50 | hinted | 81.0 / 25.1 | 44.6 / 11.3 | **−13.8** (−16.4 … −11.3) | **−36.4** (−42.1 … −30.9) | 0 |
| Kannada | 50 | hinted | 70.6 / 19.6 | 33.7 / 6.1 | **−13.5** (−18.7 … −9.6) | **−36.9** (−42.5 … −31.3) | 0 |
| Gujarati | 50 | hinted | 62.6 / 26.8 | 27.2 / 6.9 | **−19.9** (−25.9 … −14.7) | **−35.4** (−40.8 … −30.4) | 0 |
| Marathi | 50 | hinted | 88.4 / 26.2 | 49.0 / 15.6 | **−10.6** (−13.8 … −6.5) | **−39.3** (−44.7 … −33.7) | 2 (Gujarati, Gurmukhi) |
| Hindi (Nemotron's) | 100 | hinted | 30.8 / 11.7 | 30.6 / 14.8 | +3.1 (−0.9 … +8.0) | −0.2 (−4.2 … +4.3) | 7 (6 Arabic, 1 Latin) |

- **Numbers**: FLEURS writes them as digits and Omnilingual spells them out. On the clips without a digit the
  picture is the same (`--no-digits`): Persian's CER difference becomes significant (−1.2, −2.5 … −0.2), the rest
  move by under 2 points.
- **Turbo on auto-detect** is how the app runs Persian, Swahili, Thai, Armenian and Tamil (no hint offered since
  #127). On Hindi and Urdu, auto-detect loses a lot to the hint (16 Hindi clips in Arabic script, 11 Urdu ones
  in Devanagari), which matters for the bilingual table below.
- **Turbo on these clips, for the record**: WER 63–88 in the five Indic languages it is offered for, so even the
  "recommended" engine there is weak; Omnilingual roughly halves the word errors.
- **The other turbo languages** (about 45 of Whisper's: Catalan, Malay, Filipino, Azerbaijani, Kazakh, Serbian…)
  have no FLEURS set on the bench host, and each is a 0.5–1.5 GB download: not measured. Indonesian is on SVQ.
- The languages no engine covers (Omnilingual only, unchanged from #175): Malayalam CER 9.1, Nepali 13.7, Punjabi
  14.2, Assamese 15.4, Sindhi 21.1 (8 of 50 in Devanagari or Gurmukhi), Amharic 11.6, Georgian 7.1, Burmese 15.0,
  Khmer 22.9.

## Outside FLEURS: SVQ

Google's Simple Voice Questions (CC-BY-4.0, 2025): short spoken queries recorded by crowd speakers, clean
condition, 100 per language. Omnilingual's paper doesn't list it; FLEURS it trained on.

| Language | Turbo | Turbo WER / CER | Omnilingual WER / CER | ΔCER (95 %) | ΔWER (95 %) | Omnilingual texts in another script |
|---|---|---|---|---|---|---|
| Gujarati | hinted | 78.2 / 31.9 | 57.4 / 34.1 | +2.2 (−6.4 … +10.5) | **−20.8** (−28.3 … −14.1) | 24 Devanagari, 1 Latin |
| Gujarati, Devanagari mapped to Gujarati | | | 48.2 / 14.4 | | | 1 |
| Kannada | hinted | 76.5 / 26.5 | 51.1 / 18.6 | **−7.9** (−12.3 … −3.3) | **−25.5** (−31.3 … −20.0) | 7 (3 Latin, 2 Telugu, 2 Tamil) |
| Telugu | hinted | 87.8 / 29.0 | 56.7 / 22.7 | −6.3 (−12.7 … +0.0) | **−31.1** (−38.3 … −23.7) | 11 (5 Kannada, 3 Latin, 3 Devanagari) |
| Tamil | auto | 62.3 / 21.1 | 48.5 / 11.4 | **−9.7** (−13.9 … −6.3) | **−13.8** (−18.5 … −9.0) | 0 |
| Urdu | hinted | 33.5 / 13.2 | 49.4 / 31.1 | **+17.9** (+10.4 … +25.6) | **+15.9** (+9.7 … +22.1) | 20 Devanagari, 1 Gurmukhi |
| Hindi | hinted | 40.4 / 18.5 | 42.0 / 17.9 | −0.6 (−5.8 … +3.9) | +1.6 (−3.8 … +6.7) | 10 (7 Arabic, 2 Gujarati, 1 Gurmukhi) |
| Hindi: Nemotron 3.5 | hinted | 17.6 / 7.4 | | | | |
| Indonesian | hinted | 17.1 / 6.1 | 35.8 / 5.6 | −0.6 (−4.0 … +2.3) | **+18.7** (+12.6 … +24.8) | 0 |

- **SVQ is harder for everyone** (short, informal queries, varied phones), and Omnilingual's lead shrinks, but in
  Kannada, Telugu and Tamil it holds.
- **Gujarati is where the missing language option bites**: a quarter of the recordings came out in Devanagari
  (Hindi's script, or Marathi's), each costing nearly every character. Gujarati and Devanagari sit in parallel
  Unicode blocks, so adding 0x180 to every Devanagari letter (U+0901–U+097F but the dandas; a few lines,
  tried on the saved texts) recovers them: CER 14.4 against turbo's 31.9, and nothing changes on FLEURS
  Gujarati (no Devanagari there). The other Brahmic pairs with parallel blocks (Telugu ↔ Kannada, Devanagari ↔
  Gurmukhi or Bengali) should take the same mapping (not tried); Urdu ↔ Hindi can't (Arabic script). Stage 2 could apply it
  when the user's language is known (settings or the caller's hint).
- **Indonesian**: characters tie, but turbo's words are far better (Omnilingual splits and joins words).

## Bilingual users: one engine for two languages (FLEURS)

What a speaker of two languages gets from one engine, on clips of both. Mean WER is the plain mean of the two
languages' WER. "Another script" counts texts not in the clips' language's script.

| Pair | Setup | Other language: WER (CER), texts in another script | English: WER, another script | Mean WER |
|---|---|---|---|---|
| Hindi + English | Omnilingual | 30.6 (14.8), 7 of 100 | 20.0, 0 of 200 | 25.3 |
| | Whisper turbo, auto-detect | 44.4 (27.8), 18 of 100 | 5.9, 0 | 25.2 |
| | Whisper turbo, set to Hindi | 30.8 (11.7), 0 | 89.8, 176 of 200 | 60.3 |
| | **Nemotron 3.5, auto-detect** | **14.6 (6.9)**, 1 | **11.1**, 0 | **12.9** |
| | Nemotron 3.5, set to Hindi (the app's Hindi engine) | 14.3 (6.5), 0 | 99.9, 196 of 200 | 57.1 |
| | Parakeet Ultra (English only) | – | 5.6, 0 | – |
| Tamil + English | **Omnilingual** | **51.1 (10.8)**, 0 | 20.0, 0 | **35.5** |
| | Whisper turbo, auto-detect (the app's Tamil engine) | 73.6 (24.1), 0 | 5.9, 0 | 39.8 |
| | Parakeet Ultra (English only) | – | 5.6, 0 | – |
| Spanish + English | Omnilingual | 11.0 (2.9), 0 | 20.0, 0 | 15.5 |
| | Whisper turbo, auto-detect | 2.0 (0.6), 0 | 5.9, 0 | 4.0 |
| | **Parakeet Ultra** (the app's engine for both) | 2.5 (0.9), 0 | 5.6, 0 | **4.0** |
| Urdu + English | Omnilingual | 41.3 (23.5), 8 of 50 | 20.0, 0 | 30.7 |
| | **Whisper turbo, auto-detect** | 37.7 (24.9), 11 of 50 | 5.9, 0 | **21.8** |
| | Whisper turbo, set to Urdu (the app's Urdu engine) | 26.1 (10.3), 0 | 93.0, 184 of 200 | 59.6 |
| | Parakeet Ultra (English only) | – | 5.6, 0 | – |

- **Omnilingual's English (WER 20, three times Ultra's) keeps it from being the one engine for anyone who also
  speaks English**, except where the other language's engine is weak: Tamil + English is the only pair where it
  leads, and it leads on Tamil alone (CER 10.8 against 24.1) while giving up English (20.0 against 5.9). A
  Tamil-first speaker who uses English sometimes is better off with it; an English-first one isn't.
- **An engine set to one language writes English in that language's script.** Turbo set to Hindi or Urdu
  translates or transliterates English (89.8 and 93.0 WER), and so does Nemotron set to Hindi (99.9). Auto-detect
  keeps English right on both. So for Hindi + English, **Nemotron 3.5 on auto-detect is the best single engine
  by far** (12.9 mean WER), and nearly as good on Hindi as when set to Hindi (14.6 against 14.3). For stage 2 or
  a follow-up: the app's language setting could default bilingual users to auto-detect; worth a look beyond
  this issue.
- Spanish + English: Parakeet Ultra already serves both (4.0); Omnilingual is far behind.

## Wrong-script check per clip

Every text's script, per set, is in the tables above (`script_class`: at least 80 % of the letters in the
language's script). Omnilingual put texts in another script in Urdu (8 / 50 FLEURS, 20 / 100 SVQ, Devanagari),
Hindi (7 / 100, 10 / 100, mostly Urdu script), Sindhi (8 / 50), Gujarati on SVQ (24 / 100, Devanagari), Telugu and
Kannada on SVQ (11 and 7 / 100, mostly each other's script or Latin), Marathi (2 / 50), Hebrew (1 / 200); none in
Turkish, Norwegian, Persian, Swahili, Armenian, Tamil, Kannada and Gujarati on FLEURS, Indonesian, or English.
Thai is a special case: its texts are full of `<unk>` (characters its vocabulary lacks), which the app's cleanup would delete, leaving gaps.

## What stage 2 needs

Done in #184: see "Stage 2: shipped" below.


- **Catalog**: a user engine (not developer) for the languages above, an `EngineLanguages.BY_ENGINE` row,
  `EngineQuality.SCORES` rows (FLEURS, flagged as in-domain; SVQ where measured), `SpeedBudget.REFERENCE` from a
  `summarize.py --kotlin` run with the shuffled first-decode protocol (#47, not done here), and
  `EngineRecommender.preference` placed before turbo; `RULES_VERSION` bump. Recommender rule: Omnilingual where it
  is recommended above, turbo elsewhere.
- **Licence and notices** (`docs/model-reviews/omnilingual-asr-300m.md`): NOTICE.md and `LicenseCatalog` entries
  (Apache-2.0, Meta; k2-fsa's export with the conversion noted as a change), Meta's `LICENSE` beside the files.
- **Hosting**: re-host `model.int8.onnx` and `tokens.txt` byte for byte on the engines repo under a new tag.
- **Script fix**: map output to the user's script for Brahmic pairs with parallel blocks (Gujarati first).
- **Text**: lower case, no punctuation, numbers in words. Granite's formatter is English only; Omnilingual's
  output would need the same kind of help per language, or the card says so. `lowerCaseLatin` (acronyms in
  capitals) is unset in the debug entry; decide it with the text handling.
- **Privacy note**: nothing new (on-device like every engine).
- **Long utterances**: its decode grows with the utterance; consider a shorter cap or no live partials on slow
  phones.

## Stage 2: shipped (#184, 2026-11-14)

Omnilingual ASR is a user engine since #184 (`SttEngineCatalog.OMNILINGUAL`, files re-hosted as engines-repo
release `v17`), offered and recommended for ml ne pa as sd am ka my km and gu kn ta te (Max's A1). Marathi,
Armenian and Swahili were measured and staged, not offered. Marathi and Swahili are offered and recommended
since #264 (2026-12-20, a stopgap until a punctuation restorer, #266); Armenian went to GigaAM Multilingual (#208).

### Script fold: every Indic block, not only Devanagari

The cleanup moves letters of any other Indic block into the script of the language the user speaks
(`textproc` `IndicScripts`, on for engines with `foldsIndicScripts`). #184 reran Omnilingual through the app's
pipeline on the same sets (the texts reproduce #180's to the digit) and scored the fold on the saved texts, CER
and WER after `normalise_world`, 95 % paired bootstrap:

| Set | n | Texts in another script | CER before → after (Δ, 95 %) | WER before → after | Texts changed |
|---|---|---|---|---|---|
| SVQ Gujarati | 100 | 24 Devanagari, 1 Latin, 1 mixed | 34.1 → **14.0** (−20.1, −27.4 … −13.4) | 57.4 → 48.1 | 28 |
| SVQ Telugu | 100 | 5 Kannada, 3 Devanagari, 2 Tamil, 3 Latin, 1 mixed | 22.7 → **16.2** (−6.5, −10.9 … −3.0) | 56.7 → 54.5 | 13 |
| SVQ Kannada | 100 | 2 Telugu, 2 Tamil, 1 Devanagari, 1 Gurmukhi, 3 Latin, 1 Thaana | 18.6 → **14.8** (−3.7, −7.5 … −0.8) | 51.1 → 49.6 | 7 |
| SVQ Tamil | 100 | 0 | 11.4 → 11.4 | 48.5 → 48.5 | 0 |
| FLEURS Marathi | 50 | 1 Gujarati, 1 Gurmukhi | 15.6 → 13.4 (−2.2, −5.8 … +0.0) | 49.0 → 48.1 | 2 |
| FLEURS Assamese | 50 | 1 mixed | 15.4 → 15.0 (−0.5, −1.1 … −0.0) | 50.8 → 50.2 | 4 |
| FLEURS Tamil | 50 | 1 mixed | 10.8 → 10.7 | 51.1 → 50.9 | 1 |
| FLEURS gu, kn, te, ml, ne, pa | 50 each | 0 | unchanged (6.9, 6.1, 11.3, 9.1, 13.7, 14.2) | unchanged | 0 |

Mapping only Devanagari (#180's idea) gave Gujarati 14.4 but left Telugu at 21.0 and Kannada at 17.5; every block
does better everywhere and worse nowhere. A run of one script's letters (a word, or the part of one in that
script) moves only as a whole and only when every letter in it has a counterpart in the target block (Tamil lacks most
aspirates, so a Devanagari खाना stays as it is on Tamil); only the offsets all the scripts share move, so a word with
one script's own letter (Bengali's khanda ta, Telugu's tsa, Malayalam's chillus, the tippi) stays whole, Malayalam's
0x3C moves neither way, Assamese ra and wa go to its own letters, the dandas stay and the result is NFC. (That
rule came out of #184's reviews after the scoring above; the 300 phone texts below fold identically under the
first and the final rule.) Urdu and Sindhi (Arabic script) can't be folded, which is one
reason they aren't offered. The `EngineQuality` rows use the folded figures.

### Text

No change beyond the fold: Omnilingual writes lower case and no punctuation, and spells numbers out. Its
languages have no capitals (Georgian's Mkhedruli title-cases to itself, tested), so the cleanup's sentence capital
does nothing there; `lowerCaseLatin` stays off (its acronym rule runs only on Japanese text). The card says "It
writes no punctuation."

### Where Whisper turbo is still the pick: Omnilingual against it

Every language both engines cover where the app recommended Whisper turbo before #184 and a test set exists on
the bench host (#180's FLEURS and SVQ runs, turbo as the app runs it). Speed is decode time on the Pixel 6a, turbo's
over Omnilingual's, measured on three FLEURS clips per language in #180 (gu kn ta te) and else not measured:
turbo's cost grows with the tokens it writes, so expect about 2.6x (its English) to 4.5x (its Hindi) there.
Omnilingual needs a phone with about 3 GB of RAM, turbo 5.5 GB. Errors: CER, then WER, turbo → Omnilingual,
bold where the 95 % paired interval is clear of 0. The recommendations in these languages are unchanged: offering
Omnilingual in more of them is a product decision.

| Language | Status | 6a speed vs turbo | FLEURS CER | FLEURS WER | SVQ CER | Omnilingual on phones too slow or small for turbo? |
|---|---|---|---|---|---|---|
| Gujarati | Omnilingual (A1) | 23x | **26.8 → 6.9** | **62.6 → 27.2** | **31.9 → 14.0** (folded) | done: recommended on every phone |
| Kannada | Omnilingual (A1) | 10x | **19.6 → 6.1** | **70.6 → 33.7** | **26.5 → 14.8** | done |
| Telugu | Omnilingual (A1) | 11x | **25.1 → 11.3** | **81.0 → 44.6** | **29.0 → 16.2** | done |
| Tamil | Omnilingual (A1) | 5x | **24.1 → 10.7** (folded) | **73.6 → 50.9** | **21.1 → 11.4** | done |
| Marathi | turbo (staged) | not measured (≈4x, as Hindi) | **26.2 → 13.4** (folded) | **88.4 → 48.1** | – | yes, on every phone: clearly better |
| Armenian | turbo (staged) | not measured | **10.0 → 6.1** | **48.5 → 27.3** | – | yes, on every phone |
| Swahili | turbo (staged) | not measured | **11.4 → 8.5** | **37.8 → 23.8** | – | yes, on every phone |
| Persian | turbo | not measured | 8.9 → 8.1 (tie) | 30.8 → 29.0 (tie) | – | yes: a tie on errors (turbo also punctuates) |
| Indonesian | turbo | not measured | – | – | 6.1 → 5.6 (tie); WER **17.1 → 35.8** | maybe: letters right, words split and joined |
| Norwegian | turbo | not measured | **2.7 → 6.5** | **9.0 → 25.7** | – | as a last resort only (a quarter of words wrong) |
| Turkish | turbo | not measured | **1.9 → 6.1** | **7.3 → 27.5** | – | no: Zipformer Turkish (#183, WER 12.1, 24 MB) is the better light Turkish engine |
| Hebrew | turbo | not measured | **11.0 → 16.4** | **28.0 → 49.3** | – | as a last resort only (half the words wrong) |
| Urdu | turbo | not measured | **10.3 → 23.5** | **26.1 → 41.3** | **13.2 → 31.1** | no: a fifth of texts in Devanagari, which can't be folded into Arabic script |
| Thai | turbo | not measured | **15.5 → 22.9** | (no spaces) | – | no: `<unk>` gaps the cleanup deletes |

Where turbo fits neither memory nor speed, the app recommends it anyway today in these languages (it is the only
candidate: `MAY_BE_SLOW` or `LOW_MEMORY`). Offering Omnilingual in Marathi, Armenian, Swahili and Persian would
make it the pick on every phone there (better or tied); a "light fallback" in Norwegian, Hebrew or Indonesian
would need a new recommender rule (a candidate only where turbo doesn't fit), which the app doesn't have.

### On the phone: the same texts and the same gain

The int8 model's script choice is fragile: one Gujarati SVQ recording came out in Devanagari on the host, half
Devanagari, half Arabic script on an x86_64 emulator, and in Arabic (Sindhi) script on the Pixel 6a, so phone
figures need the phone. All 300 SVQ recordings of Gujarati, Telugu and Kannada, levelled as the host's AGC
stand-in does, decoded on the Pixel 6a through the speed bench (raw texts), then scored before and after the fold
(`c184-svq-*.json`):

| Set | Texts in another script on the 6a | CER before → after fold (Δ, 95 %) | WER before → after | Host after fold |
|---|---|---|---|---|
| SVQ Gujarati | 14 Devanagari, 2 Arabic, 1 Gurmukhi, 1 mixed | 26.3 → **14.2** (−12.1, −18.2 … −6.9) | 54.0 → 48.5 | 14.0 |
| SVQ Telugu | 4 Kannada, 3 Devanagari, 2 Malayalam, 1 Arabic, 3 Latin | 21.8 → **16.2** (−5.5, −9.7 … −2.2) | 55.1 → 52.9 | 16.2 |
| SVQ Kannada | 2 Telugu, 1 each Devanagari, Gurmukhi, Tamil, Arabic, 4 Latin | 17.8 → **14.0** (−3.8, −7.8 … −0.7) | 48.9 → 47.6 | 14.8 |

The phone writes fewer texts in Devanagari than the host (14 against 24 in Gujarati) and a few in Arabic script,
which nothing can fold back (Arabic script isn't parallel to the Indic blocks); after the fold both land on the
same error rates, still half of turbo's.

### Pixel 6a: SpeedBudget row

Two runs of the first-decode protocol (#47: every LibriSpeech clip decoded once, shuffled, after a warm-up on
silence; `ls28-*` for memory at the utterance cap), 4 threads, screen off, on the charger, ONNX Runtime's arena on
and off, against Parakeet Ultra's 4-bit files in the same run (`c184-s1-*`, `c184-s2-*`):

| Run | Omnilingual first-decode RTF ÷ Ultra's | Own memory, arena on / off | Ultra's own memory, on / off | Lean cost factor |
|---|---|---|---|---|
| seed 1 | 2.98 | 1060 / 730 MB | 980 / 740 MB | 1.22 |
| seed 2 | 3.13 | 1060 / 720 MB | 940 / 670 MB | 1.15 |
| pooled | 3.06 | | | 1.19 |

`SpeedBudget.REFERENCE`: cost 3.06 × Ultra's 0.94 = **2.88**; memory scaled to the table's worst-case arena by
Ultra's row as the #112 and #114 rows were (the larger run): **1580 MB**, **1080 MB lean**. So it fits a Pixel 8a's
budget (4.46) and a phone at 0.7 of its speed, and a 4 GB phone with the arena, a 3 GB one without it; turbo
(9.79, 2270 MB) needs 5.5 GB and over twice a Pixel 8a's speed. Omnilingual's RTF on these English clips (0.42 with
the arena) matches #180's Indic runs (0.39–0.61): its cost is the encoder's, whatever the language.

## Reproduce

```sh
cd $WORK/harness-180   # a copy of tools/asr-bench one level under $WORK
../venv/bin/python -m asrbench.fetch_models --work .. omnilingual-300m-ctc-v2
../venv/bin/python -m asrbench.prepare_data --work .. svq-gu svq-kn svq-ta svq-te svq-ur svq-hi svq-id
WORK=$WORK PHASE='turbo omni svq pairs' choom -n 500 -- nice -n 19 ./run_180.sh
../venv/bin/python -m asrbench.report_175 --work .. --results results-180 [--no-digits] \
    --runs 'whisper-turbo/,whisper-turbo/@auto@spoken,nemotron-3-5-streaming-1120ms/,omnilingual-300m-ctc-v2/' \
    fleurs-tr fleurs-nb fleurs-he fleurs-ur fleurs-fa fleurs-sw fleurs-th fleurs-hy fleurs-ta fleurs-te fleurs-kn \
    fleurs-gu fleurs-mr fleurs-hi svq-gu svq-kn svq-te svq-ta svq-ur svq-hi svq-id
../venv/bin/python -m asrbench.report_180 --work .. --results results-180
```

Pixel 6a: build with `-PabiFilters=arm64-v8a -PdebugIdSuffix=.<name>`, push the clips (`<lang>-<n>.wav` + `.txt`)
and the engines' files (`push-models.sh omnilingual-300m-ctc-v2 whisper-turbo`; Nemotron and Parakeet 110M through
`--es cmd install --ez download true`), then per language:
`run.sh --es language gu --es engines omnilingual-300m-ctc-v2,whisper-turbo --es clips gu-1,gu-2,gu-3
--es sessionClips gu-1 --ez screenOk true` with the screen held awake (`svc power stayon ac`).

Stage 2 (#184): the fold on the host's texts, then on the phone's.

```sh
../venv/bin/python -m asrbench.run --work .. --results results-184 --engine omnilingual-300m-ctc-v2 \
    svq-gu svq-kn svq-te svq-ta fleurs-gu fleurs-kn fleurs-te fleurs-ta fleurs-ml fleurs-mr fleurs-ne fleurs-pa \
    fleurs-as fleurs-sd
../venv/bin/python -m asrbench.report_184 --work .. --results results-184 svq-gu svq-te svq-kn svq-ta fleurs-gu ...
# Pixel 6a: the SVQ clips levelled (session.agc) as <lang><n>.wav + .txt in files/bench-audio, then
run.sh --es engines omnilingual-300m-ctc-v2 --es clips gu001,...,kn100 --ez sessions false --ei repeats 1
../venv/bin/python -m asrbench.report_184 --bench c184-svq-*.json --refs <clip dir> --langs gu,te,kn
# SpeedBudget row: two seeds of
run.sh --es engines parakeet-ultra,omnilingual-300m-ctc-v2 --es threads 4 --es tunings cpu,cpu-noarena \
    --ez shuffleClips true --ei repeats 1 --ez sessions false --es clips ls02-1,...,ls28-2 --el seed <n>
python3 tools/speed-bench/summarize.py c184-s*.json --kotlin
```

