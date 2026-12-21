# New engines from the November screen: Shruti, a Turkish Zipformer, Orukeet, Omnilingual ASR (#175, 2026-11-12)

**Question.** Four openly licensed models came out of a screen of trending speech models (all
usable-with-conditions in the vetting records): Udgam Labs' **Shruti** (small per-language Indic models),
**oayk zipformer-asr-turkish-v1** (a streaming Turkish Zipformer), **Orukeet** (a Parakeet TDT 0.6B v3
post-train) and **Omnilingual ASR 300M CTC v2** (Meta, 1,600 languages, a long-tail fallback). Should any of
them become an engine, and for which languages? Bench only: nothing here changes the app.

All runs go through the app's pipeline in `tools/asr-bench` (high-pass, the AGC stand-in, Silero VAD, the
offline or streaming session, greedy search, 2 threads), on a desktop CPU (AMD Zen 5, AVX-512 VNNI, so int8
is exact). WER and CER are scored with `score.normalise_world` (CER without spaces), the paired differences
are a 95 % bootstrap over clips (`asrbench.report_175`). Run it with `run_175.sh` (below).

**Answer in short.**

| Model | Recommendation |
|---|---|
| **Turkish Zipformer** (oayk) | **Add as an other-engine (not recommended) Turkish choice**, the light and streaming one, once Turkish numbers can be written as digits. As accurate as Whisper turbo on words, with ~8× less decode time and ~11× less memory, but it spells numbers out and writes no punctuation. Turbo stays the recommended Turkish engine. |
| **Omnilingual ASR 300M CTC v2** (Meta) | **Add as the fallback for languages no engine covers**: Malayalam, Nepali, Punjabi, Assamese, Sindhi, Amharic, Georgian, Burmese, Khmer (CER 7–23 where the app has nothing), and consider it over turbo for Gujarati, Kannada, Tamil and Telugu (a quarter to a half of turbo's character errors). Not Lao, not Hindi/Urdu (wrong script), not where Ultra or turbo is good. |
| **Shruti** (Udgam Labs) | **Needs more data / don't add for now.** Better than nothing in the same languages, but Omnilingual is as good or better on characters in most and covers far more; Shruti needs a new Moonshine backend in the app and one ~54 MB model per language. Worth a second look only for Hinglish (English words in Latin script), which FLEURS doesn't test. |
| **Orukeet** (Oruk AI) | **Don't add.** Worse than the Parakeet Ultra we ship on all 33 sets; only a small step up from plain Parakeet v3. |

## Turkish: the Zipformer ties Whisper turbo on words, loses on numbers

**Answer.**

- **On sentences without numbers it is as accurate as Whisper turbo**, the app's Turkish engine today. On
  the 321 of 400 FLEURS Turkish clips whose reference has no digit, the 640 ms streaming export makes 7.0
  word errors per 100 against turbo's 7.1 (paired −0.1, 95 % −3.8 … +2.0), and fewer character errors
  (1.9 against 3.1). The full-context export is a little better again (6.2 / 1.7), the 320 ms export a
  little worse (7.6 / 2.1); none of the differences is outside the noise.
- **It spells numbers out, and FLEURS writes them as digits.** "70 km" comes out as *yetmiş kilometre*,
  "1800'lerden" as *bin sekiz yüzlerden*. 79 of the 400 references hold a digit, and over all 400 clips that
  is the whole gap: WER 11.7 against turbo's 7.4 (apostrophes joined, see below; +4.4, 95 % +1.5 … +6.5),
  CER 4.4 against 2.9 (+1.4, not significant). The app's number formatting is English-only, so a Turkish
  user would get the words, not the digits. (#181 added Turkish number formatting: with it the Zipformer makes 9.0 against
  turbo's 7.4, see `2026-11-turkish-numbers.md`.)
- **It writes lower case with no punctuation**; turbo writes both. No capitals on names (*barcelonanın*)
  and no apostrophe before a name's suffix (*afrikadaki* for FLEURS's *Afrika'daki*).
- **It is far lighter.** Peak memory of the whole harness process, VAD included: 217 MB against turbo's
  2.4 GB. Decode time over audio time on a quiet machine, 2 threads: 0.025 against 0.190, about 8× less
  (full context 0.005). On a Pixel 6a it decodes at 0.06 of real time with 101 MB of its own memory, live
  words half a second in (see "Speed and memory").
- **Its text streams.** The 640 ms and 320 ms exports are causal: the app could show live words as for
  Nemotron, instead of turbo's re-decoded partials.
- **Turbo ran away once.** On one short clip ("Kayak rotasını, yürüyüş rotasının bir benzeri olarak
  düşünün.") turbo wrote the sentence over and over until its token limit, and the loop guard didn't stop
  it (details under "Whisper turbo runaway" below). That one clip is most of turbo's CER on the number-free
  clips; without it the two tie on characters too. The Zipformer had no runaways and no empty texts.

**Apostrophes.** FLEURS writes Turkish suffixes on names after an apostrophe ("Afrika'daki"). The
normaliser turns punctuation into spaces, so that reference has two words, and the Zipformer's whole word
costs a substitution and an insertion. `--join-apostrophes` deletes apostrophes in both texts instead; it
helps turbo too (8.3 → 7.4), less than the Zipformer (14.5 → 11.7). CER ignores spaces and doesn't change.
The model card's FLEURS 6.80 (greedy, int8, 640 ms) is scored with its own Turkish normaliser on the whole
test split, so it isn't comparable with these numbers.

FLEURS Turkish (tr_tr test), 400 clips: the seeded 100 of `fleurs-tr` plus 300 more (`fleurs-tr-400`).
Apostrophes joined:

| Clips | Engine | WER | CER | ΔWER vs turbo (95 %) | ΔCER vs turbo (95 %) | RTF | Peak RSS |
|---|---|---|---|---|---|---|---|
| all 400 | Whisper turbo (Turkish set) | 7.4 | 2.9 | | | 0.318 | 2,642 MB |
| all 400 | Zipformer, streaming 640 ms | 11.7 | 4.4 | **+4.4** (+1.5 … +6.5) | +1.4 (−1.3 … +3.1) | 0.044 | 216 MB |
| all 400 | Zipformer, streaming 320 ms | 12.3 | 4.5 | **+4.9** (+2.0 … +7.1) | +1.6 (−1.1 … +3.2) | 0.063 | 210 MB |
| all 400 | Zipformer, full context (offline) | 11.0 | 4.2 | **+3.6** (+0.7 … +5.8) | +1.2 (−1.5 … +2.9) | 0.012 | 475 MB |
| 321 without digits | Whisper turbo | 7.1 | 3.1 | | | | |
| 321 without digits | Zipformer, streaming 640 ms | 7.0 | 1.9 | −0.1 (−3.8 … +2.0) | −1.3 (−4.5 … +0.4) | | |
| 321 without digits | Zipformer, streaming 320 ms | 7.6 | 2.1 | +0.5 (−3.2 … +2.7) | −1.1 (−4.3 … +0.6) | | |
| 321 without digits | Zipformer, full context | 6.2 | 1.7 | −0.9 (−4.6 … +1.2) | −1.4 (−4.7 … +0.3) | | |

Without joining apostrophes, all 400: turbo 8.3, Zipformer 640 ms 14.5, 320 ms 15.0, full context 13.8.
The first 100 clips alone (`fleurs-tr`, the set behind the app's Turkish rating) gave the same picture:
turbo 6.7, Zipformer 640 ms 10.4 with apostrophes joined; 5.7 against 5.5 without digits.

Sample texts (reference, turbo, Zipformer 640 ms):

```
ref:   Yerkabuğu yakın tarafta yaklaşık 70 km, uzak tarafta ise 100 km kalınlığındadır.
turbo: Yer kabuğu yakın tarafta yaklaşık 70 km, uzak tarafta ise 100 km kalınlığındadır.
zip:   yer kabuğu yakın tarafta yaklaşık yetmiş kilometre uzak tarafta ise yüz kilometre kalınlığındadır

ref:   Afrika'daki en ucuz Dağ Gorili izleme yollarından bazılarına sahip olan şehir, Nyiragongo volkanına tırmanmak isteyenler için de bir üs konumundadır.
zip:   afrikadaki en ucuz dağ goreli izleme yollarından bazılarına sahip olan şehir nira gongo volkanına tırmanmak isteyenler için de bir üst konumundadır

ref:   Schengen bölgesi, bu anlamda az çok tek bir ülke gibi işliyor.
zip:   jen gen bölgesi bu anlamda az çok tek bir ülke gibi işliyor
```

Foreign names are its typical real errors (*Schengen* → *jen gen*, *Nyiragongo* → *nira gongo*).

The 640 ms export's text also depends on where the speech falls on its 640 ms chunk grid: a word can flip
with a shift of a few milliseconds, which changes the WER by no more than noise (#185,
`2026-11-zipformer-tr-chunk-phase.md`).

## Indic languages: Shruti and Omnilingual ASR

**Answer.**

- **Where the app has no engine, both are a big step up from nothing.** Assamese, Malayalam, Nepali and
  Punjabi (and Bengali, where #128's Vosk model is waiting): Whisper turbo can't write them (#108), and
  Shruti and Omnilingual ASR both write the right script with 9–22 character errors per 100.
- **Omnilingual ASR makes fewer character errors than Shruti in most of them**: Gujarati 6.9 against 12.7,
  Kannada 6.1 / 12.1, Malayalam 9.1 / 16.9, Tamil 10.8 / 15.9, Telugu 11.3 / 16.9, Nepali 13.7 / 21.4,
  Punjabi 14.2 / 21.9, Bengali 11.4 / 14.9. Assamese and Marathi tie. Word error rates are closer (Omnilingual
  splits and joins more words).
- **Much of Shruti's gap is English words written in English.** Shruti writes English words in Latin script
  (*television report में plant से …*, *complex సంచులలోని*), as its cards say it does for code-mixed speech;
  3–12 % of its words. FLEURS writes them in the language's script, so each costs every character. On the
  clips where Shruti wrote no Latin letter (21–117 per language), the two are level: Shruti is ahead on
  Assamese, Bengali, Marathi, Hindi and Urdu, Omnilingual on Kannada, Nepali, Tamil and Punjabi. For a user
  who writes English words in Latin anyway (common in Indian chat), Shruti's habit may be a feature.
- **Neither beats what the app already offers where that is good.** Hindi: Nemotron 3.5 (the app's pick)
  6.5 CER against Shruti's 15.6 and Omnilingual's 14.8. Urdu: turbo 10.3 against 20.0 and 23.5.
- **Where turbo is offered but weak, both beat it clearly**: Gujarati, Kannada, Marathi, Tamil and Telugu,
  where hinted turbo makes 20–27 character errors per 100 and 63–88 word errors (Shruti 12–17 / 25–40,
  Omnilingual 6–16 / 27–51). Turbo is also 5–15× slower than either on this text.
- **Bengali: Vosk is still the best**, CER 7.2 against Omnilingual's 11.4 and Shruti's 14.9 (#128's run,
  same 200 clips, an older harness build), and it streams.
- **Omnilingual can pick the wrong script.** It has no language option: 6 of 100 Hindi clips came out in
  Urdu script and 8 of 50 Urdu clips in Devanagari (*उननेस सौचहततर तक माथू पीछी …* for an Urdu sentence).
  It also spells numbers out, and writes no punctuation or capitals.
- **Shruti can't serve Sindhi in Arabic script**: its Sindhi model writes Devanagari only (its card says
  so), and FLEURS Sindhi is Arabic script, so every character is wrong. Omnilingual writes Sindhi in Arabic
  script at CER 21.1.
- **Shruti's Hindi model trained on FLEURS's train split** (⚑ below); the other Shruti cards say they
  didn't. FLEURS test speakers and sentences are held out either way.
- **Omnilingual ASR trained on FLEURS's train split too** (found in #180: its paper, arXiv 2511.09690 §3.3,
  lists "FLEURS-102" in the training mix), so its FLEURS numbers here are in-domain, not marked ⚑ in the
  tables below. `2026-11-omnilingual-engine.md` checks it on SVQ recordings outside FLEURS.

Character error rates on FLEURS (CER without spaces; WER in brackets). Shruti's own cards report FLEURS WERs
of about 20 for Kannada and Assamese where we get 33 and 37: they score their own way on the whole test
split, and Dravidian words are long, so one wrong suffix costs a whole word. Turbo is the app's run with the
language set; for languages turbo isn't offered for, it's #108's run (hinted, budget 60/s + 10).

| Language | n | App today | Turbo (hinted) | Nemotron 3.5 | Vosk bn (#128) | Shruti | Omnilingual 300M |
|---|---|---|---|---|---|---|---|
| Hindi | 100 | Nemotron 3.5 | 11.7 (30.8) | **6.5** (14.3) | | 15.6 (21.8) ⚑ | 14.8 (30.6) |
| Urdu | 50 | turbo | **10.3** (26.1) | | | 20.0 (30.1) | 23.5 (41.3) |
| Gujarati | 50 | turbo | 26.8 (62.6) | | | 12.7 (24.9) | **6.9** (27.2) |
| Kannada | 50 | turbo | 19.6 (70.6) | | | 12.1 (33.2) | **6.1** (33.7) |
| Marathi | 50 | turbo | 26.2 (88.4) | | | 16.0 (33.7) | 15.6 (49.0) |
| Tamil | 50 | turbo | 24.1 (73.6) | | | 15.9 (39.6) | **10.8** (51.1) |
| Telugu | 50 | turbo | 25.1 (81.0) | | | 16.9 (36.6) | **11.3** (44.6) |
| Bengali | 200 | nothing | 37.5 (86.9) | | **7.2** (20.7) | 14.9 (29.6) | 11.4 (37.7) |
| Assamese | 50 | nothing | 101.9 (101.4) | | | 15.6 (37.0) | 15.4 (50.8) |
| Malayalam | 50 | nothing | 63.9 (101.2) | | | 16.9 (39.9) | **9.1** (39.3) |
| Nepali | 50 | nothing | 32.6 (99.8) | | | 21.4 (46.9) | **13.7** (49.3) |
| Punjabi | 50 | nothing | 49.7 (87.4) | | | 21.9 (33.7) | **14.2** (38.4) |
| Sindhi | 50 | nothing | 100.7 (101.5) | | | 121.3 (110.1), Devanagari | **21.1** (46.0) |

Bold: the best, where its paired interval against the next excludes 0 (`report_175`; the full tables with
intervals, scripts and empty counts come from the command under Reproduce). Odia has no FLEURS set on the
bench host and wasn't run.

Sample texts:

```
Gujarati
ref:     સ્વતંત્રતા માટેના સંઘર્ષ દરમિયાન માઓ દ્વારા કરવામાં આવેલ આંદોલનમાં શહેરમાં એક શાંતિપૂર્ણ સંમેલન યોજવામાં આવેલ, …
turbo:   સ્વતંતરતા માટેના સંગર્સદરમેયાન માઓ દવારા કરવામાં આવેલ અંદોલાનમા શહેરમા એક શાંતી પોણા સંમેલન યોજવામાં આવેલ …
shruti:  સ્વતંત્રતા માટેના સંઘર્ષ દરમિયાન માહો દ્વારા કરવામાં આવેલ આંદોલનમાં શહેરમાં એક શાંતિપૂર્ણ સંમેલન યોજવામાં આવેલ …
omni:    સ્વતંત્રતા માટેના સંગર્ષ દરમિયાન માઓ દ્વારા કરવામાં આવેલ આનદોલનમાં શહેરમાં એક શાંતિપૂર્ણ સં્મેલન યોજવામાં આવેલ …

Telugu
ref:     పర్యాటకులకు వాస్తవంగా అవి ఎలా ఉండేవో ఒక ఆలోచన ఇవ్వడానికి కాంప్లెక్స్ అంచులలోని చాలా భవనాలు పునర్నిర్మించబడ్డాయి.
shruti:  పర్యాటకులకు వాస్తవంగా ఎలా ఉండేవో ఒక ఆలోచన ఇవ్వటానికి complex సంచులలోని చాలా భవనాలు పునర్నిర్మించబడ్డాయి
omni:    పర్యటగులకు వాస్తవంగా ఎలా ఉండేవో ఒక ఆలోచన ఇవ్వడానికి కాంప్లెక్స్ అంచులలోని చాలా భవనాలు పునర్ణినిమించబడ్డాయి

Sindhi
ref:     هڪ ڪري جڙي ٻوٽين ۽ مصالحن تي ٻڌل هڪ ڊش آهي، جنهن ۾ گڏ گوشت يا ڀاڄيون پونديون آهن.
omni:    هڪ ڪري جڙي ٻوٽن ۽ مسالن تي ٻدل هڪ ڊش آهي جنهن ۾ ڳڏگوش ريا ڀاڄيون پونڌيون آهن
shruti:  हिकु करे जड़ी ॿूटनि ऐं मसालनि ते बदल हिकु dish आहे …
```

## The long tail: Omnilingual ASR beyond the Indic languages

**Answer.**

- **Amharic, Georgian, Burmese and Khmer: usable**, where the app has nothing (turbo writes nothing right
  in them even hinted, #108): CER 11.6, 7.1, 15.0 and 22.9. Burmese and Khmer are written without spaces
  between words, so their WER (171, 416) only measures the spaces Omnilingual puts in; read the CER.
- **Lao: not usable.** It writes mostly Thai script with `<unk>` gaps (CER 59).
- **Far behind the app's engines where the app is good**: Turkish CER 6.1 against turbo's 1.9 (WER 26.0
  against 6.7, apostrophes joined). It's a fallback, not a replacement.
- **No language option**: close pairs come out in the wrong script (Hindi/Urdu above). Output is lower
  case, unpunctuated, numbers in words. The app's VAD segments (at most 28.6 s) are all under the 40 s its
  pipeline accepts.

| Language | n | Turbo hinted (#108) | Omnilingual 300M |
|---|---|---|---|
| Amharic | 50 | 97.7 (100.6) | **11.6** (43.6) |
| Georgian | 50 | 97.2 (101.0) | **7.1** (33.5) |
| Burmese | 50 | 99.7 (100.0) | **15.0** (171) |
| Khmer | 50 | 98.3 (100.0) | **22.9** (416) |
| Lao | 50 | 98.2 (226), Thai script | 59.0 (491), mostly Thai script |
| Turkish | 100 | **1.9** (7.3), the app's run | 6.1 (27.5) |

Where the app is strong, Omnilingual is far behind (FLEURS, all clips; WER with numbers spelled out costs it
too, so the number-free clips are given as well):

| Set | App's engine | Omnilingual 300M | Number-free clips: app / Omnilingual |
|---|---|---|---|
| English (200) | Parakeet Ultra 5.6 WER, 2.9 CER | 20.0 WER, 8.0 CER | 4.6 / 17.4 WER (154 clips) |
| Spanish (50) | Parakeet Ultra 2.5 WER, 0.9 CER | 11.0 WER, 2.9 CER | 2.2 / 9.3 WER (38 clips) |
| Turkish (100) | Whisper turbo 7.3 WER, 1.9 CER | 27.5 WER, 6.1 CER | |

## European languages: Orukeet against Parakeet Ultra

**Answer: don't add it.** Orukeet makes more errors than the Parakeet Ultra we ship on all 33 sets
(significantly on 28) and in every pooled group; it beats only plain Parakeet v3, and by less than its card
says.

- **Against the shipped Ultra (its 4-bit encoder, #119)**: FLEURS in the 24 other languages 21.4 against
  13.4 word errors per 100 (+8.0, 95 % +7.4 … +8.6), English (5 sets) 5.8 against 4.8 (+1.0), VoxPopuli
  de/es/fr/it 10.9 against 10.1 (+0.8). Ultra is ahead on every FLEURS set; the worst gaps are Slovenian
  (59.4 against 23.3), Maltese (51.0 / 19.5), Greek (42.2 / 24.0) and Latvian (36.2 / 24.3).
- **Not just its quantisation.** Orukeet ships only an int8 export made the way Ultra's first int8 was, and
  #114 found that recipe costs Ultra 4 WER on FLEURS. Against Ultra's own int8 files (the same recipe),
  Orukeet is still behind: FLEURS-24 +4.6 (+4.1 … +5.2), English +0.5 (+0.3 … +0.8), VoxPopuli +0.4 (not
  significant).
- **Against Parakeet v3 it is a small step up**: FLEURS-24 −0.8, English −0.8, VoxPopuli −0.6 (all
  significant), with big gains in Latvian (−16), Lithuanian, Estonian, Danish and Czech (−4 to −6), and
  losses in Slovenian (+12), Maltese (+5), Ukrainian (+2.5) and Portuguese (+1.2). The card's FLEURS-25
  pooled 11.01 → 9.85 is measured its own way (other normaliser, full test sets, unquantised weights).
- **It trained on FLEURS's train split** (its NOTICE lists FLEURS among the adaptation data), and its
  LibriSpeech test-other was used to pick the checkpoint (card), so those numbers flatter it if anything.
- **Same size and speed class as Ultra**: 671 MB of files, 1.5 GB peak on the host, decode RTF 0.024
  against Ultra's 0.031 (the quiet pass below).
- **Licence**: its weights are CC-BY-SA-4.0. Since it isn't recommended, what ShareAlike would mean for a
  converted copy is moot; for the record, it would bind the weights file we redistribute (and any
  re-quantised version of it) to CC-BY-SA, not the app's code.

WER per set (`asrbench.report_114`: normalised, paired bootstrap over utterances; Greek word-final `<unk>`
read as ς for every engine, as the app does). Base: Parakeet Ultra as shipped (4-bit encoder).

| Set | n | Ultra (shipped) | Orukeet | Parakeet v3 | Orukeet − Ultra (95 %) |
|---|---|---|---|---|---|
| ls-clean | 200 | 1.26 | 1.51 | 1.63 | +0.24 (−0.14 … +0.61) |
| ls-other | 200 | 3.59 | 4.95 | 4.88 | **+1.36** (+0.73 … +2.09) |
| ami-ihm | 200 | 8.91 | 9.58 | 12.96 | +0.67 (−0.22 … +1.58) |
| fleurs-en | 200 | 6.16 | 7.87 | 7.87 | **+1.70** (+1.10 … +2.31) |
| vox-en | 100 | 5.30 | 6.33 | 7.73 | **+1.03** (+0.30 … +2.08) |
| fleurs-es | 50 | 3.51 | 6.36 | 4.77 | **+2.85** (+1.45 … +4.31) |
| fleurs-de | 50 | 5.46 | 7.89 | 7.05 | **+2.43** (+0.75 … +4.39) |
| fleurs-fr | 50 | 7.40 | 9.86 | 10.17 | **+2.47** (+0.74 … +4.39) |
| vox-es | 100 | 6.09 | 6.79 | 6.72 | +0.70 (−0.26 … +1.65) |
| vox-de | 100 | 9.68 | 10.36 | 11.77 | +0.68 (−0.54 … +1.90) |
| vox-fr | 100 | 8.00 | 8.86 | 8.98 | **+0.86** (+0.04 … +1.71) |
| fleurs-it | 100 | 3.76 | 5.78 | 5.98 | **+2.02** (+1.34 … +2.76) |
| fleurs-pt | 100 | 5.87 | 8.11 | 6.93 | **+2.24** (+1.38 … +3.15) |
| vox-it | 100 | 15.69 | 16.53 | 17.50 | +0.84 (−0.23 … +1.83) |
| fleurs-pl | 100 | 8.59 | 12.20 | 12.42 | **+3.62** (+2.09 … +5.16) |
| fleurs-nl | 100 | 9.76 | 11.84 | 11.53 | **+2.08** (+0.96 … +3.30) |
| fleurs-sv | 100 | 16.56 | 21.09 | 21.40 | **+4.53** (+3.15 … +6.03) |
| fleurs-cs | 100 | 14.15 | 17.72 | 22.93 | **+3.57** (+1.40 … +5.71) |
| fleurs-uk | 100 | 7.77 | 11.74 | 9.20 | **+3.96** (+1.93 … +5.85) |
| fleurs-ru | 100 | 8.68 | 11.53 | 11.38 | **+2.84** (+1.57 … +4.13) |
| fleurs-fi | 100 | 13.19 | 17.93 | 18.24 | **+4.73** (+2.81 … +6.57) |
| fleurs-ro | 100 | 13.21 | 19.77 | 21.34 | **+6.56** (+4.97 … +8.18) |
| fleurs-el | 100 | 23.96 | 42.16 | 42.12 | **+18.21** (+15.18 … +21.37) |
| fleurs-hu | 100 | 16.25 | 27.27 | 28.42 | **+11.02** (+8.16 … +13.97) |
| fleurs-bg | 100 | 10.45 | 12.58 | 14.47 | **+2.13** (+1.11 … +3.14) |
| fleurs-hr | 100 | 13.15 | 17.37 | 19.01 | **+4.22** (+2.60 … +6.08) |
| fleurs-da | 100 | 20.98 | 26.50 | 30.90 | **+5.53** (+3.57 … +7.48) |
| fleurs-et | 100 | 17.69 | 21.85 | 26.99 | **+4.16** (+2.29 … +6.04) |
| fleurs-lv | 100 | 24.33 | 36.15 | 52.49 | **+11.82** (+9.21 … +14.73) |
| fleurs-lt | 100 | 19.27 | 28.37 | 34.11 | **+9.10** (+6.60 … +11.52) |
| fleurs-mt | 100 | 19.49 | 51.03 | 45.65 | **+31.54** (+26.18 … +36.87) |
| fleurs-sk | 100 | 10.76 | 16.24 | 17.55 | **+5.48** (+3.74 … +7.35) |
| fleurs-sl | 100 | 23.28 | 59.43 | 47.59 | **+36.15** (+29.55 … +42.60) |

| Pooled | Ultra (shipped) | Ultra int8 (pre-#119) | Orukeet | Parakeet v3 |
|---|---|---|---|---|
| English (5 sets, 16,783 words) | **4.82** | 5.34 | 5.84 | 6.61 |
| FLEURS, 24 other languages (45,717 words) | **13.43** | 16.79 | 21.43 | 22.20 |
| VoxPopuli de/es/fr/it (10,126 words) | **10.13** | 10.51 | 10.91 | 11.47 |

## Speed and memory

A desktop CPU (AMD Zen 5) with nothing else running, one engine at a time, 2 threads pinned to 2 cores, the
first 20 clips of one FLEURS set per engine through the app's pipeline (`run.py --limit 20`). RTF is decode
time over audio time (the VAD isn't timed); peak RSS is the whole harness process, VAD and Python included
(`/usr/bin/time`). The per-run figures in the tables above came from a shared, busy machine; these don't.

| Engine | Files | Set | RTF | Load | Peak RSS |
|---|---|---|---|---|---|
| Whisper turbo (app) | 1,036 MB | fleurs-tr / fleurs-hi / fleurs-ta | 0.190 / 0.392 / 0.393 | 0.7 s | 2.2–2.4 GB |
| Nemotron 3.5 1120 ms (app, Hindi) | | fleurs-hi | 0.100 | 0.7 s | 1.06 GB |
| Parakeet Ultra, 4-bit (app) | 402 MB | fleurs-de | 0.031 | 1.1 s | 1.24 GB |
| Parakeet v3 int8 | 671 MB | fleurs-de | 0.027 | 1.0 s | 1.36 GB |
| Orukeet int8 | 671 MB | fleurs-de | 0.024 | 1.1 s | 1.53 GB |
| Turkish Zipformer, streaming 640 ms | 24 MB | fleurs-tr | 0.025 | 0.7 s | 217 MB |
| Turkish Zipformer, streaming 320 ms | 24 MB | fleurs-tr | 0.036 | 0.7 s | 209 MB |
| Turkish Zipformer, full context | 29 MB | fleurs-tr | 0.005 | 0.4 s | 455 MB |
| Shruti (per language) | ~54 MB | fleurs-hi / fleurs-ta | 0.046 / 0.057 | 0.7 s | 385–395 MB |
| Omnilingual 300M CTC v2 | 366 MB | fleurs-hi / ta / tr | 0.054–0.063 | 0.4 s | 1.0–1.2 GB |

Whisper turbo's time grows with the text it writes, so it is 2× slower on Hindi and Tamil than on Turkish;
the CTC and transducer models barely care. Omnilingual peaks at about three times its file size; whether
the app's lean mode (arena off) trims that is untested.

**Pixel 6a (Turkish Zipformer against Whisper turbo).** Through the app's own code (`tools/speed-bench`, the
debug-only bench service) from a throwaway debug build with the Zipformer as a debug engine (not committed),
on the charger, 4 threads, one turn each, the standard LibriSpeech clips plus three FLEURS Turkish clips:

| | Zipformer 640 ms | Whisper turbo |
|---|---|---|
| Load | 5.6 s | 4.5 s |
| Own memory (peak − baseline) | 101 MB | 1,989 MB |
| RTF, LibriSpeech (5 / 10 / 20 / 28 s clips) | 0.097 / 0.062 / 0.087 / 0.061 | 1.83 / 1.48 / 1.80 / 1.64 |
| RTF, the three Turkish clips | 0.057 | 1.72 |
| Turkish clips (16 / 28 / 8 s): decode | 0.85 / 1.62 / 0.46 s | 30.8 / 41.3 / 16.7 s |
| First partial, live session (5 / 10 / 20 / 28 s) | 0.49 / 0.45 / 0.45 / 0.46 s | – (no partials) |
| End of speech → Final, live session (5 / 10 / 20 / 28 s) | 1.44 / 0.97 / 1.02 / 1.41 s | 12.9 / 15.6 / 25.3 / 45.5 s |

Read it as a worst case for both: the screen was off for both turns, so the bench service ran on cores 0–5
only (with the screen held on, turbo was about real time on this phone in `2026-10-speed-audit.md`). The
Zipformer's 5 and 20 s rows include one slow clip each (RTF 0.15); the rest sit at 0.06. Its Turkish text was
right (WER 25 %, 6 % and 9 % on the three clips, raw, numbers and all). The live-session rows come from the
English LibriSpeech clips, where a Turkish model writes little (6 of the 14 runs gave no text at all), so they
show timing only. With the decode at 0.06 of real time, most of the second from end of speech to Final is the
wait for the end of speech to be confirmed. The run set no language, so turbo ran with the bench's default
English hint and translated the Turkish clips into English (*"The Schengen region is a single country."*): its
Turkish row is the speed of that translation, not of hinted Turkish. Since #178 each turn records its language;
`--es language tr` times Turkish as users run it. On a 6a
the Zipformer runs at about a sixteenth of real time, with live words half a second in. Raw result: `2026-11-trending-engines-6a/`.

**Turbo hinted, on the same 6a (#178).** The bench now takes `--es language` / `--es budgetLanguage` and
records both per turn. Same three Turkish clips plus two FLEURS Hindi ones (12 and 18 s), 4 threads, whole-clip
decodes only, one turn per run, the screen awake (the service's threads still ran on cores 0–5):

| Run | Language / budget | Turkish RTF (WER per clip) | Hindi RTF (WER per clip) |
|---|---|---|---|
| No extra (as #175) | en (translates) | 0.99 (1.30 / 1.00 / 0.09) | 1.10 (0.94 / 1.00) |
| Hinted | tr / hi | 1.26 (0.20 / 0.19 / 0.18) | 2.00 (0.38 / 0.05) |
| Auto-detect | auto / – | 1.27 (0.20 / 0.19 / 0.18) | 1.66 (0.38 / 1.00) |
| Auto-detect, Hindi budget | auto / hi | – | 1.60 (0.38 / 1.00) |

Writing Turkish costs about a quarter more than translating it into English, and hinted or detected gave the
same Turkish text at the same speed. On auto-detect turbo wrote the 18 s Hindi clip in Urdu script (WER 1.00);
hinted it was right, and slower, since Devanagari takes more tokens. The Hindi budget changed no text: neither
clip reached Whisper's default 224 tokens. The phone warmed from 33 to 37 °C over the runs, which ran in the
table's order, so the first (English) row had the coolest phone. Five clips, one turn each: read the
differences of a quarter or more, not the second decimal. Raw results: `2026-11-trending-engines-6a/c178-*.json`.

**Not measured on a phone:** Shruti (the app has no Moonshine backend; it would need one first),
Omnilingual (not asked for in this round; a CTC model of its size should sit between Parakeet and turbo, but
measure before adopting), Orukeet (not recommended).

## Whisper turbo runaway (for a follow-up issue)

- Set `fleurs-tr-400` (and `fleurs-tr`), clip id `9877595235399869111` (FLEURS tr_tr test,
  `9877595235399869111.wav`), 5.46 s with the harness's lead-in and tail; reference "Kayak rotasını, yürüyüş
  rotasının bir benzeri olarak düşünün."
- One VAD segment, one decode of 3.66 s; the decode used its whole token limit (224 of 224: Turkish has no
  per-language token budget, so the default applies), and sherpa reported no loop (`loops_stopped` 0), so
  `Phantoms.cutRestart` didn't run.
- Text: "Kayak rotasını yürüyüş rotasının bir benzeri olarak düşünün." eleven times and a cut-off twelfth
  (682 characters). Whisper turbo, Turkish hint, loop guard on, `results-175/whisper-turbo/fleurs-tr-400.jsonl`.
- Why the loop guard missed it: patch 0007 stops a decode that ends in a block of 1 to 16 tokens repeated at
  least 4 times; this sentence is 20 tokens (turbo's BPE, re-encoded), so its repeats are a longer period
  than the guard looks for. Raising the guard's longest block past a sentence (say 32 tokens), or a Turkish
  token budget (as #54 gave Hindi and others), would have caught it. Fixed in #177: the guard now takes
  blocks of any length (`2026-11-whisper-sentence-loops.md`).

## What shipping each would take

| Model | Licence and notice | Ethics review | App work |
|---|---|---|---|
| Turkish Zipformer | Apache-2.0 (card prose; no LICENSE file: pin the revision). NOTICE: "zipformer-asr-turkish-v1, Copyright Ömer Aykılıç, Apache-2.0", plus icefall (Apache-2.0) for its inference code lineage. | `model-ethics-review` before shipping (the screen notes ~2,100 h of scraped online video, labelled by Whisper). | Catalog entry as a streaming transducer (the app runs Zipformer2 already, #128's Vosk), engines-repo upload, a Turkish number formatter if digits are wanted. |
| Omnilingual 300M CTC v2 | Apache-2.0 (Meta's LICENSE ships in the tarball). NOTICE: "Omnilingual ASR, Copyright Meta Platforms, Inc., Apache-2.0", k2-fsa's export. | `model-ethics-review` before shipping (data-curator's record: usable-with-conditions, a screen). | A new engine family: sherpa-onnx's Omnilingual CTC config (in the vendored Kotlin API already), a language list for routing, and a script check or warning for Hindi/Urdu-style pairs. |
| Shruti | Apache-2.0; ship the NOTICE crediting Udgam Labs and Cactus Compute. | Per-language card check (the Hindi model trained on AI4Bharat Shrutilipi, scraped radio). | A Moonshine backend in the app, one catalog entry per language. |
| Orukeet | CC-BY-SA-4.0 weights (ShareAlike binds the weights file and any re-quantised copy, not the app code). | — | Not recommended. |

## Reproduce

```sh
cd $WORK/harness-175          # a copy of tools/asr-bench one level under $WORK
../venv/bin/python -m asrbench.fetch_models --work .. zipformer-tr-streaming-640ms zipformer-tr-streaming-320ms \
    zipformer-tr-offline orukeet omnilingual-300m-ctc-v2 shruti-as shruti-bn ...   # every shruti-<lang>
../venv/bin/python -m asrbench.prepare_data --work .. fleurs-tr-400
WORK=$WORK PHASE='tr tr400 indic omni eu' choom -n 500 -- nice -n 19 ./run_175.sh
# Parakeet Ultra as shipped (4-bit encoder) and as before #119 (int8), each from its own file set:
../venv/bin/python -m asrbench.run --work .. --results results-175 --engine parakeet-ultra \
    --model-dir <4-bit files> --variant q4 fleurs-en ... vox-it
../venv/bin/python -m asrbench.report_175 --work .. --results results-175 --join-apostrophes [--no-digits] \
    --runs whisper-turbo/,zipformer-tr-streaming-640ms/,zipformer-tr-streaming-320ms/,zipformer-tr-offline/ fleurs-tr-400
../venv/bin/python -m asrbench.report_175 --work .. --results results-175 \
    --runs 'whisper-turbo/,nemotron-3-5-streaming-1120ms/,shruti-{lang}/,omnilingual-300m-ctc-v2/' fleurs-hi fleurs-gu ...
../venv/bin/python -m asrbench.report_114 --work .. --results results-175 --engine parakeet-ultra --base q4 \
    --variants orukeet/,parakeet-tdt-0-6b-v3/
```

The #108 turbo runs (languages turbo isn't offered for) and #128's Vosk Bengali run were read from their own
result directories, on the same clips.
