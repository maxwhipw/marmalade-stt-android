# Whisper turbo's token budget past Hindi: Tamil, Bengali, and the languages turbo can't write (#108, 2026-10-30)

**Question.** Whisper stops a decode at 224 tokens unless the app gives the
language a budget (#54, `docs/benchmarks/2026-10-whisper-token-budget.md`).
Tamil's densest sentences need 19 turbo tokens a second and up to 367
tokens (#104), so long Tamil utterances lost their ends, as Hindi's did
before #54. Which other languages that turbo is offered for are the same?
And a Bengali user reported that turbo "can't write Bengali" (GitHub #15):
what does it write?

**Answer.**

- **Tamil** gets a hint and a budget of 22 tokens a second + 10, with no
  decode cap (since #127 no hint: the budget follows the spoken language). On 200 FLEURS Tamil clips, Whisper's 224 tokens cut 8 short;
  the budget cuts none, and CER goes from 25.4 to 23.9 (−1.5 paired, 95 %
  −2.7 to −0.5). On 50 joined 10–72 s Tamil pairs, 43.0 → 38.7 (−4.3, −7.6
  to −1.5). A 19.5 s decode cap was worse.
- **Bengali: turbo can't write it**, and the app no longer offers turbo
  for it. On auto-detect (what the app did: turbo took no Bengali hint)
  turbo took 121 of 200 FLEURS Bengali clips for Gujarati or Hindi and wrote
  their scripts, CER 80.5 %. Forced to Bengali it writes Bengali script,
  but WER stays 87 % (CER 38 % even with room for every token): it
  misspells nearly every word. No engine in the app covers Bengali now;
  Settings and the setup guide say so.
- Whisper's byte-level BPE is very costly in many South and Southeast Asian
  scripts: in 19 of turbo's languages at least 1 % of FLEURS sentences need
  more than 224 tokens (Burmese 830 of 880, up to 1,203). In most of them
  turbo can't transcribe anyway, hinted or not. Hinted with room for every
  token it writes six of them usably (Armenian, Thai, Kannada, Telugu,
  Marathi, Gujarati; CER 10–27 %), which now get a hint and a budget:
  auto-detect had taken Kannada and Telugu for Tamil (CER 101 → 20 and
  106 → 25 with the hint). Budgets went by the language hint, so they
  applied only when Recognition language was set to the language; since
  #127 they also apply on Auto, by the spoken language
  (`docs/benchmarks/2026-11-turbo-budget-on-auto.md`). In Nepali and Punjabi it spells by
  sound, as in Bengali; in eight (Malayalam, Amharic, Georgian, Khmer, Lao,
  Burmese, Assamese, Sindhi) it writes almost nothing right.
- The x86 emulator now gets ONNX Runtime's exact int8 maths (#104's
  follow-up); Arm builds are unchanged.

Everything below is greedy decoding of the app's int8 turbo files through
the host harness (`tools/asr-bench`: Silero, the 0.6 s pre-roll, the AGC
stand-in, `tail_paddings` 1000, the loop guard, 3 threads, `nice -n 19`,
a venv with patches 0001–0011) on the benchmark host (AMD Ryzen AI Max+
395, AVX-512 VNNI), unless a row says otherwise. Error rates are after
`normalise_world` (NFKC, lower case, punctuation to spaces, marks kept:
the Whisper normaliser turns Indic vowel signs into spaces); CER is over
characters without spaces, so a compound written apart costs nothing.
Differences are paired against the first row of their table, with a 95 %
bootstrap over clips (2000 resamples). Results: `$WORK/results-108/`;
tables from `python -m asrbench.report_108`.

## Tokens per second, every language

`python -m asrbench.token_rate` re-encodes each FLEURS test reference with
turbo's byte-level BPE (the decoder steps the sentence needs) and divides by
its speech: first to last sample above 5 % of the clip's peak, as #54 did.
Where the test audio isn't on disk the whole clip stands in ("clip"), which
holds FLEURS's silence before and after, so the rate reads low. Clips under
2 s are left out of the rates. Flag **sentences**: at least 1 % of the
sentences pass 224 tokens, so ordinary dictation does; **long**: only
continuous speech longer than "224 tokens at p95", inside the app's 28.6 s
decode cap, would.

| Language | span | tokens/s p50 | p95 | p99 | max | most tokens | sentences > 224 | 224 tokens at p95 | flag |
|---|---|---|---|---|---|---|---|---|---|
| my | speech | 37.2 | 50.9 | 56.9 | 63.9 | 1203 | 830 of 880 | 4.4 s | **sentences** |
| ka | speech | 35.8 | 48.1 | 52.0 | 57.0 | 898 | 829 of 979 | 4.7 s | **sentences** |
| lo | speech | 29.9 | 46.2 | 52.0 | 60.6 | 897 | 351 of 405 | 4.9 s | **sentences** |
| gu | speech | 34.5 | 42.3 | 46.4 | 51.2 | 913 | 771 of 1000 | 5.3 s | **sentences** |
| km | speech | 25.4 | 35.8 | 40.4 | 45.3 | 659 | 569 of 771 | 6.3 s | **sentences** |
| as | speech | 22.0 | 34.9 | 37.9 | 43.4 | 671 | 566 of 984 | 6.4 s | **sentences** |
| ml | speech | 23.7 | 32.9 | 36.1 | 37.9 | 801 | 750 of 958 | 6.8 s | **sentences** |
| te | speech | 24.7 | 31.2 | 34.4 | 36.9 | 661 | 227 of 472 | 7.2 s | **sentences** |
| pa | speech | 23.2 | 29.7 | 33.0 | 35.3 | 528 | 287 of 574 | 7.5 s | **sentences** |
| am | speech | 22.0 | 28.7 | 31.5 | 34.9 | 533 | 154 of 516 | 7.8 s | **sentences** |
| bn | speech | 19.5 | 27.0 | 29.6 | 34.3 | 675 | 488 of 920 | 8.3 s | **sentences** |
| kn | speech | 18.4 | 23.1 | 25.1 | 28.3 | 634 | 368 of 838 | 9.7 s | **sentences** |
| hy | speech | 16.7 | 20.1 | 21.3 | 23.6 | 452 | 150 of 932 | 11.1 s | **sentences** |
| ne | speech | 14.0 | 19.1 | 23.2 | 42.7 | 406 | 38 of 726 | 11.7 s | **sentences** |
| hi | speech | 12.5 | 18.5 | 21.2 | 23.8 | 404 | 13 of 418 | 12.1 s | **sentences** |
| ta | speech | 11.9 | 17.7 | 19.9 | 23.9 | 367 | 19 of 591 | 12.7 s | **sentences** |
| mr | speech | 12.1 | 16.3 | 18.0 | 20.4 | 398 | 82 of 1015 | 13.8 s | **sentences** |
| th | speech | 9.7 | 13.8 | 15.8 | 17.3 | 295 | 11 of 1021 | 16.2 s | **sentences** |
| sd | speech | 8.6 | 13.2 | 14.9 | 18.7 | 261 | 13 of 980 | 17.0 s | **sentences** |
| el | speech | 8.9 | 11.9 | 12.9 | 14.3 | 254 | 2 of 650 | 18.9 s | long |
| he | speech | 7.8 | 11.3 | 14.2 | 25.7 | 160 | 0 of 792 | 19.8 s | long |
| mn | clip | 8.4 | 11.0 | 11.8 | 14.6 | 256 | 4 of 949 | 20.3 s | long |
| ur | speech | 8.7 | 10.6 | 11.6 | 11.9 | 201 | 0 of 299 | 21.0 s | long |
| af | clip | 3.9 | 10.2 | 11.4 | 13.3 | 111 | 0 of 264 | 22.0 s | long |
| ps | clip | 7.2 | 10.0 | 10.7 | 12.7 | 243 | 2 of 512 | 22.4 s | long |
| lt | speech | 6.8 | 9.3 | 9.9 | 23.1 | 153 | 0 of 986 | 24.0 s | long |
| bg | speech | 7.1 | 9.1 | 9.9 | 11.8 | 159 | 0 of 658 | 24.7 s | long |
| zh | speech | 6.5 | 8.6 | 9.6 | 11.3 | 140 | 0 of 945 | 26.0 s | long |
| sk | speech | 6.6 | 8.5 | 8.9 | 9.5 | 145 | 0 of 792 | 26.4 s | long |
| ar | speech | 6.4 | 8.4 | 8.9 | 9.7 | 146 | 0 of 428 | 26.8 s | long |
| cs | speech | 6.0 | 8.1 | 9.5 | 11.2 | 162 | 0 of 723 | 27.5 s | long |
| mt | speech | 6.2 | 8.1 | 8.9 | 10.1 | 181 | 0 of 926 | 27.6 s | long |
| uk | speech | 6.2 | 8.0 | 8.8 | 9.8 | 151 | 0 of 750 | 28.1 s | long |
| kk | clip | 5.4 | 7.8 | 8.5 | 8.9 | 245 | 3 of 856 | 28.7 s |  |
| fi | speech | 5.2 | 7.8 | 8.8 | 11.5 | 145 | 0 of 918 | 28.8 s |  |
| hu | speech | 5.7 | 7.7 | 8.4 | 9.6 | 172 | 0 of 905 | 29.0 s |  |
| hr | speech | 5.7 | 7.7 | 8.4 | 9.3 | 141 | 0 of 914 | 29.1 s |  |
| az | clip | 5.3 | 7.7 | 8.3 | 9.4 | 179 | 0 of 923 | 29.1 s |  |
| uz | clip | 5.0 | 7.7 | 8.6 | 10.0 | 148 | 0 of 862 | 29.2 s |  |
| pl | speech | 6.0 | 7.6 | 8.3 | 9.3 | 112 | 0 of 758 | 29.3 s |  |
| nl | speech | 6.0 | 7.6 | 8.7 | 9.6 | 123 | 0 of 364 | 29.6 s |  |
| sr | clip | 5.8 | 7.5 | 8.1 | 8.8 | 184 | 0 of 700 | 29.8 s |  |
| lv | speech | 5.9 | 7.5 | 8.5 | 9.3 | 176 | 0 of 851 | 29.8 s |  |
| fa | speech | 5.7 | 7.5 | 8.3 | 9.1 | 209 | 0 of 871 | 30.0 s |  |
| sl | speech | 5.9 | 7.4 | 8.0 | 8.6 | 137 | 0 of 834 | 30.1 s |  |
| be | clip | 5.2 | 7.4 | 8.7 | 10.5 | 208 | 0 of 967 | 30.2 s |  |
| mk | clip | 5.3 | 7.4 | 8.1 | 9.4 | 186 | 0 of 973 | 30.4 s |  |
| ro | speech | 5.3 | 7.4 | 8.1 | 9.9 | 143 | 0 of 883 | 30.4 s |  |
| da | speech | 5.3 | 7.3 | 8.4 | 9.7 | 122 | 0 of 930 | 30.6 s |  |
| tg | clip | 5.9 | 7.2 | 7.7 | 8.2 | 215 | 0 of 600 | 31.0 s |  |
| fr | speech | 5.5 | 7.2 | 8.1 | 9.6 | 134 | 0 of 676 | 31.2 s |  |
| lb | clip | 5.2 | 7.1 | 8.0 | 9.3 | 156 | 0 of 934 | 31.6 s |  |
| yo | clip | 4.7 | 6.9 | 8.3 | 10.6 | 289 | 5 of 831 | 32.2 s |  |
| vi | speech | 4.6 | 6.5 | 7.4 | 8.8 | 130 | 0 of 857 | 34.2 s |  |
| nb | speech | 5.2 | 6.5 | 7.3 | 7.7 | 112 | 0 of 357 | 34.4 s |  |
| ru | speech | 5.1 | 6.4 | 6.9 | 7.5 | 116 | 0 of 775 | 34.8 s |  |
| sv | speech | 4.4 | 6.4 | 7.2 | 7.8 | 121 | 0 of 759 | 35.0 s |  |
| ko | speech | 4.6 | 6.3 | 7.3 | 9.5 | 120 | 0 of 382 | 35.7 s |  |
| tr | speech | 4.7 | 6.2 | 6.7 | 7.3 | 133 | 0 of 743 | 35.9 s |  |
| so | clip | 4.6 | 6.1 | 8.1 | 12.0 | 149 | 0 of 1019 | 36.6 s |  |
| cy | clip | 3.9 | 6.1 | 6.8 | 11.6 | 152 | 0 of 1021 | 36.7 s |  |
| de | speech | 4.5 | 5.9 | 6.5 | 7.0 | 111 | 0 of 862 | 37.7 s |  |
| et | speech | 4.8 | 5.9 | 6.2 | 6.6 | 141 | 0 of 893 | 37.9 s |  |
| gl | clip | 4.2 | 5.8 | 6.5 | 7.6 | 112 | 0 of 927 | 38.5 s |  |
| ja | speech | 4.1 | 5.7 | 6.5 | 6.9 | 132 | 0 of 650 | 39.3 s |  |
| yue | clip | 3.8 | 5.6 | 6.2 | 6.9 | 117 | 0 of 819 | 39.7 s |  |
| is | clip | 4.7 | 5.6 | 5.7 | 5.8 | 135 | 0 of 46 | 40.1 s |  |
| sn | clip | 4.0 | 5.5 | 6.0 | 6.4 | 159 | 0 of 925 | 41.0 s |  |
| sw | speech | 3.9 | 5.4 | 6.2 | 6.8 | 125 | 0 of 487 | 41.2 s |  |
| es | speech | 4.3 | 5.4 | 5.8 | 6.6 | 116 | 0 of 908 | 41.4 s |  |
| bs | clip | 4.3 | 5.4 | 5.8 | 6.5 | 145 | 0 of 925 | 41.7 s |  |
| ca | clip | 3.7 | 5.2 | 5.8 | 6.1 | 126 | 0 of 940 | 43.3 s |  |
| ms | clip | 4.0 | 5.1 | 5.7 | 5.9 | 112 | 0 of 749 | 43.6 s |  |
| fil | clip | 3.1 | 5.0 | 5.5 | 7.4 | 148 | 0 of 964 | 44.7 s |  |
| it | speech | 3.8 | 5.0 | 5.7 | 6.3 | 128 | 0 of 865 | 45.0 s |  |
| pt | speech | 3.9 | 4.9 | 5.5 | 6.1 | 116 | 0 of 919 | 45.9 s |  |
| jv | clip | 3.5 | 4.7 | 5.3 | 5.7 | 125 | 0 of 728 | 47.2 s |  |
| en | speech | 3.3 | 4.5 | 5.0 | 5.7 | 76 | 0 of 647 | 49.8 s |  |
| id | clip | 3.5 | 4.5 | 4.7 | 5.5 | 104 | 0 of 687 | 50.2 s |  |
| ha | clip | 3.0 | 4.5 | 4.8 | 9.9 | 151 | 0 of 621 | 50.3 s |  |
| mi | clip | 3.1 | 4.1 | 4.5 | 5.1 | 159 | 0 of 1008 | 54.6 s |  |
| oc | clip | 3.2 | 4.1 | 4.4 | 5.2 | 142 | 0 of 998 | 54.7 s |  |
| ln | clip | 2.6 | 3.6 | 3.9 | 4.3 | 131 | 0 of 478 | 62.8 s |  |

Language codes as the app uses them (zh: FLEURS Mandarin, fil: Filipino).
The FLEURS languages Whisper doesn't know (Irish, Igbo, Zulu, …) are left
out. Turbo's own output can be denser or sparser than the reference: in
Bengali it wrote up to 40.8 tokens a second (misspelled words take more
tokens), in the languages it can't write far fewer (Georgian, hinted, at
most 7.6).

The "long" languages (Greek, Hebrew, Mongolian, Urdu, Afrikaans, Pashto,
Lithuanian, Bulgarian, Chinese, Slovak, Arabic, Czech, Maltese, Ukrainian)
reach 224 tokens only in 19–28 s of continuous speech, which the VAD rarely
lets through as one utterance; #54 left Chinese and Arabic as they were for
the same reason, and this doesn't change them either.

## Tamil

Two sets: FLEURS Tamil, 200 clips (`fleurs-ta-200`; #104's 50 are a
different draw), and **Tamil pairs**, the first 100 of them trimmed to
their speech and joined in twos (10–72 s, median 24 s; FLEURS Tamil has
some slow readers with long pauses). "Cut" counts the decodes that used
their whole token limit (or the 443 the decoder holds), counted by
re-encoding the text, so within 2 tokens.

| FLEURS Tamil (200) | Detected | Tamil tokens/s p50 / p95 / max | decodes cut | WER | CER | ΔCER (95 %) | ΔWER (95 %) |
|---|---|---|---|---|---|---|---|
| auto-detect, 224 tokens (before) | ta 199, en 1 | 12.0 / 16.9 / 20.5 | 8 of 211 | 73.0 | 25.4 | | |
| hint `ta`, 224 tokens | | 12.0 / 16.9 / 20.5 | 8 of 211 | 72.7 | 24.7 | −0.7 (−1.7 … +0.0) | −0.2 (−0.6 … +0.0) |
| hint, budget 40/s + 10 | | 12.2 / 16.9 / 20.5 | 0 | 72.6 | 23.9 | −1.5 (−2.7 … −0.5) | −0.4 (−0.9 … +0.0) |
| **hint, budget 22/s + 10 (app)** | | 12.2 / 16.9 / 20.5 | 0 | **72.6** | **23.9** | **−1.5 (−2.7 … −0.5)** | −0.4 (−0.9 … +0.0) |
| hint, budget 22/s + 10, 19.5 s cap | | 12.0 / 16.9 / 20.5 | 0 of 230 | 74.9 | 25.6 | +0.2 (−2.8 … +3.4) | +1.9 (−0.4 … +4.8) |

| Tamil pairs (50) | tokens/s p50 / p95 / max | most tokens | decodes cut | WER | CER | ΔCER (95 %) | ΔWER (95 %) |
|---|---|---|---|---|---|---|---|
| hint, 224 tokens (before) | 8.9 / 13.5 / 17.5 | 225 | 9 of 78 | 78.5 | 43.0 | | |
| **hint, budget 22/s + 10 (app)** | 10.1 / 15.0 / 26.5 | 386 | 2 of 78 | **77.0** | **38.7** | **−4.3 (−7.6 … −1.5)** | −1.5 (−2.7 … −0.5) |
| hint, budget 22/s + 10, 19.5 s cap | 10.7 / 15.8 / 24.0 | 304 | 1 of 102 | 78.6 | 35.7 | −7.3 (−13.9 … +0.2) | +0.1 (−4.5 … +5.8) |

The two budgets gave the same 200 texts: no Tamil decode needed more than
22 a second (the densest real one, a 13.0 s decode, needed 19.4). The two
decodes the budget cut on the pairs were runaways it was meant to stop: a
2.3 s decode looping on one letter ("ட்ட்ட்…", 62 tokens) and a
hallucination on a 0.28 s rest.

**No cap.** 22/s + 10 reaches the 443 tokens a decode holds at 19.7 s, so
like Hindi's a decode cap below that was tried. Against the uncapped budget
it was +1.7 CER and +2.3 WER points on FLEURS Tamil (95 % +0.1 … +5.3 for
WER), and −3.0 CER (−10.2 … +4.9) but +1.6 WER on the pairs: cutting
mid-phrase costs words, as for Hindi (#54), and Tamil turbo writes only
about 12 tokens a second, so few utterances come near 443 (the most in any
decode was 386). Hindi keeps its 21 s cap (#54's pairs, denser,
did need it). With hint and auto-detect alike on Tamil (199 of 200), the
hint is added only so the budget applies: the app keys budgets by the hint.

## Bengali (GitHub #15)

FLEURS Bengali (`bn_in`), 200 clips. "Detected" is the language turbo
decoded each clip's first utterance in; "Script" is the script of each
clip's text (Bengali when at least 80 % of its letters are).

| FLEURS Bengali (200) | Detected | Script | tokens/s p50 / p95 / max | decodes cut | WER | CER | ΔCER (95 %) | ΔWER (95 %) |
|---|---|---|---|---|---|---|---|---|
| auto-detect, 224 tokens (the app before) | gu 88, bn 73, hi 33, sq 3 | Gujarati 91, Bengali 73, Devanagari 33, Latin 3 | 17.9 / 29.1 / 38.9 | 84 of 206 | 98.5 | 80.5 | | |
| hint `bn`, 224 tokens | | Bengali 198, mixed 2 | 18.2 / 26.3 / 30.9 | 89 of 206 | 87.6 | 46.4 | −34.2 (−38.5 … −29.9) | −10.9 (−13.1 … −9.0) |
| hint `bn`, budget 40/s + 10 | | Bengali 198, mixed 2 | 20.8 / 27.7 / 40.8 | 6 of 206 | 86.9 | 37.5 | −43.0 (−47.5 … −38.4) | −11.6 (−14.0 … −9.2) |

What the reporter saw: turbo took most Bengali for Gujarati or Hindi, so
the text came out in those scripts, and with 224 tokens two sentences in
five stopped part-way (83 of 200). Forcing Bengali fixes the script and a budget
fixes the endings, but the words stay wrong: 87 % of them, at a CER of
38 %. Six clips, reference and text (auto-detect / hinted with the budget;
the hint alone gave the same text where nothing was cut):

```
ref:  যদিও, এটি সত্য নয়। তারপরও দলিলের পিছনে কিছু লেখা আছে, এটি কোন গুপ্তধনের মানচিত্র নয়।
auto: জোদিয এটি শতত নাই তার পার দোলিলের পিশন একিছু লেখা আছে এটি কনো গুপ্ত ধনের মান চিত্র নাই
bn:   (the same)

ref:  তরকারি হচ্ছে ভেষজ এবং মশলার সাথে মাংস বা সবজি।
auto: তরকাডি হটচে বেশত এবং মাশলার সাতে মান্শো বা সবজি
bn:   (the same)

ref:  বালুচর এবং সমুদ্রসৈকত তৈরি করার জন্য এই অধঃক্ষেপের প্রয়োজন ছিল, যা বন্যজীবনের বাসস্থান হিসাবে কাজ করে।
auto: ব্বে ব্বে
bn:   (the same)

ref:  সুন্দরবনকে ইউনেস্কোর ওয়ার্ল্ড হেরিটেজ সাইট হিসাবে ঘোষণা করা হয়েছে। ভারতীয় ভূখণ্ডের মধ্যে থাকা বনের অংশটিকে সুন্দরবন জাতীয় উদ্যান বলা হয়।
auto: શુંદારબન્કે યુંએસ્કોર વરટ હેરીટેજ સાઈડ હીશાબે ઘોશુના કરા હેશે ભારોતીઓ ભૂખંદેર મોદે
bn:   শুন্দার বন কে যুনেস্কর ঵র্ট হেরিটেজ সাইড হিশাবে গোশনা করা হোয়ে সে ভারোত্য় বুখন্ডের মদ্ধে থাকা বনের অংশ্টি শুন্দার বন জাত্য় উদ্দান বলা হয়

ref:  1920 এর দশকে, বেশিরভাগ দেশের জনগণ প্রধানত শান্তিবাদী ও বিচ্ছিন্নতাবাদী মনোভাবাপন্ন ছিলেন।
auto: ઉનીશ્શ બીશ એર દશોકે બેશીરબાગ દેશે જાનો ગાન હધાનો તો શાન્થિબાટી ઓ બીચેનો તાબાટી મુનો ભા
bn:   উনিশ্র বিশ এর দশকে বেশ্ির বাক দেশে জনো গন প্ধানোত শান্থি বাতি ও বিচিন্ন্তা বাতি মনোভাপন্নো সিলে।

ref:  প্লিটভাইস লেক-এর মতো উদ্যানটিতে মূলত বিচ, স্প্রস এবং ফার গাছের ঘন বন রয়েছে এবং এতে আলপাইন ও ভূমধ্যসাগরীয় উদ্ভিদের একটি সংমিশ্রণ রয়েছে।
auto: પિલીટ ભાઈસ લેકેનમોતા ઉદાંટીતે મુલોતો બીચ એસ્પ્રાસ એબું ફારગાસેર ઘનબોણ રોયશે એબું એત
bn:   পিলিট ভাইস লেকে ন্মত উদান্টিতে মলোত বিচ এস্পরাস এবং ফারগাসের গনো বন রোয়েশে এবং এতে আলপাইন ও বহুমদ্দ শাগরিয় উদ্ভিদের একটি সাঙ্মিস্রন রোয়েশে
```

The hinted text is a sound-alike spelling ("জোদিয" for যদিও, "শুন্দার বন" for
সুন্দরবন): a Bengali reader might guess the sense, but it isn't text
anyone would send. So the app no longer offers turbo for Bengali
(`EngineLanguages.WHISPER_TURBO_UNUSABLE`), rather than adding a Bengali
hint and budget. No engine in the app covers Bengali now: Settings →
Recognition language no longer lists it, and the setup guide tells a
Bengali phone that no engine transcribes its language and recommends
English's.

**Openly licensed Bengali candidates** for a later issue (not integrated,
not reviewed; each needs the model-ethics review and its own measurement):

| Model | Licence | Size | sherpa-onnx | Notes |
|---|---|---|---|---|
| Vosk small streaming Bengali (`alphacep/vosk-model-small-streaming-bn`, v0.60) | Apache-2.0 (model card) | ~90 MB (encoder 87 MB, int8 not listed) | yes: `sherpa-onnx-streaming-zipformer-bn-vosk-2026-02-09` in sherpa-onnx's `asr-models` release | a streaming Zipformer2 (icefall), the app's streaming-transducer family; its card gives FLEURS WER 20.6, Common Voice 17.9, Kathbath 19.3 |
| AI4Bharat IndicConformer 600M multilingual (`ai4bharat/indic-conformer-600m-multilingual`) | MIT (model card) | 600M parameters; community int8 ONNX exports ~190 MB | community exports only (`meetsync/indic-conformer-onnx-sherpa`, unverified) | 22 Indian languages, CTC and RNNT heads; the Hugging Face repo is gated (accept conditions) |
| Meta Omnilingual ASR CTC 300M (`facebook/omniASR-CTC-300M`) | Apache-2.0 | 1.3 GB fp32 upstream | yes: `csukuangfj/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-2025-11-12` | 1,600+ languages in one CTC model; no per-language figure for Bengali published |

Vosk's is the obvious first try: small, streaming, already in sherpa-onnx's
format, and the only one with published Bengali numbers. Sizes and
figures are from the model cards (fetched 2026-10-30), not measured here.

## The other languages whose sentences pass 224 tokens

FLEURS test, 50 clips each, in the 16 other languages flagged **sentences**
(Hindi has its budget since #54). Two runs each: auto-detect with
Whisper's 224 tokens (the app before), and hinted with room for every token
(a budget of 60/s + 10, so only the 443 a decode holds stops it). "Script":
how many of the 50 texts are in the language's own script (80 % of their
letters), else the main other one. "Cut": clips with a decode that used its
whole limit. CER as above; ΔCER paired.

| Language | auto: detected | auto: own script | auto CER | auto cut | hinted: own script | hinted CER | hinted WER | hinted cut | ΔCER (95 %) | Verdict |
|---|---|---|---|---|---|---|---|---|---|---|
| Armenian (hy) | hy 50 | 50 | 11.1 | 5 | 50 | **10.0** | 48.5 | 0 | −1.2 (−3.1 … +0.0) | usable: budget 24 |
| Thai (th) | th 49, en 1 | 49 | 15.8 | 1 | 50 | **15.7** | (no spaces) | 0 | −0.1 (−0.9 … +0.4) | usable: budget 18 |
| Kannada (kn) | ta 33, gu 13, kn 2 | 2 (Tamil 28) | 101.4 | 9 | 49 | **19.6** | 70.6 | 0 | −81.8 (−88.0 … −74.5) | usable: hint, budget 29 |
| Telugu (te) | ta 39, gu 9 | 1 (Tamil 34) | 106.3 | 4 | 50 | **25.1** | 81.0 | 0 | −81.1 (−86.5 … −75.3) | usable: hint, budget 38 |
| Marathi (mr) | mr 26, hi 19, gu 5 | 45 | 35.4 | 6 | 50 | **26.2** | 88.4 | 0 | −9.2 (−17.4 … −2.2) | usable: hint, budget 20 |
| Gujarati (gu) | gu 25, hi 21, mr 4 | 25 (Devanagari 25) | 75.8 | 17 | 50 | **26.8** | 62.6 | 3 (at 443) | −48.9 (−57.7 … −39.6) | usable: hint, budget 52 |
| Nepali (ne) | gu 35, hi 8, mr 3 | 11 (Gujarati 35) | 86.1 | 16 | 49 | 32.6 | 99.8 | 0 | −53.4 (−61.6 … −44.4) | sound-alike, like Bengali |
| Punjabi (pa) | hi 38, gu 4, en 3 | 0 (Devanagari 42) | 100.4 | 1 | 50 | 49.7 | 87.4 | 0 | −50.6 (−56.6 … −44.0) | sound-alike, worse |
| Malayalam (ml) | ta 45, gu 5 | 0 (Tamil 38) | 105.8 | 3 | 47 | 63.9 | 101.2 | 4 (at 443) | −41.9 (−49.0 … −34.9) | can't write it |
| Amharic (am) | am 32, en 6, ar 3 | 32 | 117.5 | 2 | 50 | 97.7 | 100.6 | 0 | −19.8 (−33.4 … −9.7) | can't write it |
| Georgian (ka) | hy 31, en 6, fa 4 | 0 (Armenian 31) | 101.6 | 3 | 47 | 97.2 | 101.0 | 0 | −4.4 (−6.0 … −3.0) | can't write it |
| Khmer (km) | vi 26, th 13, en 7 | 0 (Latin 37) | 102.9 | 0 | 50 | 98.3 | 100.0 | 0 | −4.6 (−8.1 … −1.6) | can't write it |
| Lao (lo) | th 49, zh 1 | 0 (Thai 48) | 99.7 | 0 | 0 (Thai 31, Latin 19) | 98.2 | 226.3 | 0 | −1.4 (−3.0 … +0.2) | can't write it |
| Burmese (my) | en 35, zh 13 | 0 (Latin 35) | 101.4 | 0 | 19 (Georgian 25) | 99.7 | 100.0 | 0 | −1.7 (−4.2 … +0.0) | can't write it |
| Assamese (as) | gu 24, hi 8, bn 6, th 4 | 7 (Gujarati 28) | 96.6 | 17 | 0 (Gujarati 32, Latin 16) | 101.9 | 101.4 | 0 | +5.2 (+1.3 … +10.1) | can't write it |
| Sindhi (sd) | hi 27, ur 19 | 18 (Devanagari 28) | 85.4 | 1 | 6 (Latin 19, Gujarati 12, empty 9) | 100.7 | 101.5 | 0 | +15.3 (+7.1 … +24.0) | can't write it |

Turbo's auto-detect is badly confused across Indic scripts: it took
Kannada, Telugu and Malayalam for Tamil, and Bengali, Nepali and Assamese
for Gujarati, then wrote those scripts. Hinted, it writes six of these
languages well enough to read (CER 10–27 %), and Tamil with them. Nepali
and Punjabi it spells by sound, as Bengali: readable letters, wrong words
(Nepali's WER is near 100 % mostly because turbo writes postpositions
apart, "क्रम को" for क्रमको; its CER of 33 % is the fairer number). In the
other eight it writes almost nothing right, hinted or not: a letter or two
(Khmer, Georgian, Burmese), another script (Lao as Thai, Assamese as
Gujarati), or a loop (Amharic "የስስስስስስስ ስስስስስ").

**Budgets for the six.** k = 1.1 × the denser of the references' 99th
percentile (the rates table) and turbo's densest decode in its run, rounded
up; c = 10. None of their 50 clips' decodes needed more than its budget, so
greedy decoding gives the hinted run's text exactly: Gujarati at 52/s + 10
gave the same 50 texts as at 60/s + 10. All are hinted now, which is what
moves Kannada, Telugu, Gujarati and Marathi; Armenian and Thai were heard
right already, and got the hint so their budgets applied (until #127: they
detect again, and keep their budgets). No caps: Gujarati's
budget reaches 443 at 8.3 s, and an 8 s cap was worse than none (CER +4.3,
95 % −0.2 … +9.0; WER +5.3, +1.1 … +9.8), as Tamil's was. Gujarati
decodes over about 10 s still lose their ends (3 of 50 clips).

**Not offered.** Bengali is no longer offered (above). The "can't write
it" eight are worse than Bengali, and Nepali and Punjabi spell by sound as
Bengali does. A line at about 30 % CER is a judgement: Gujarati (27) and
Marathi (26) are only a little better than Nepali (33), and every hinted
Indic text here is a rough sound-alike spelling. Turbo is no longer offered
for the eight either, nor for Nepali and Punjabi (`WHISPER_TURBO_UNUSABLE`).

**Auto-detect.** Budgets went by the hint (`offlineStreamOptions` got the
language `languageFor` picks), so on Recognition language "Auto", the
default, turbo detected the language and kept Whisper's 224 tokens in all
of these, as in Hindi since #54; Kannada and Telugu are then still heard as
Tamil. Tamil, Armenian and Thai were hinted only so their budgets applied,
which held a user set to one of them to that language. #127 changed both:
on auto-detect the budget follows the spoken language, and those three
detect again (`docs/benchmarks/2026-11-turbo-budget-on-auto.md`).

## Exact int8 on x86

`OrtTuning.sessionConfig` adds `session.x64quantprecision=1` to every
recognizer session in an x86 process (Android's `os.arch` x86_64, x86 or
i686: the emulator), so an emulator on an x86 CPU without VNNI decodes as
phones and the benchmark host do; #104 found turbo looping on 4 of 6 Hebrew
clips there without it. Arm builds get no new config file. Granite's own
recognizer session takes the same entries; the formatter, Smart Turn and
Silero keep ONNX Runtime's defaults.

## Reproduce

On a host with the harness (`tools/asr-bench/README.md`) and a venv built
with the current patches (`setup.sh`):

```
python -m asrbench.prepare_data --work $WORK fleurs-ta-200 fleurs-ta-pairs fleurs-bn fleurs-gu  # + the other 15
python -m asrbench.token_rate --work $WORK                     # the rates table
python -m asrbench.run --work $WORK --engine whisper-turbo --results results-108 --threads 3 \
    --auto fleurs-bn                                           # and --hint bn, --hint bn --whisper-budget 40,10
python -m asrbench.report_108 --work $WORK --results results-108 --samples 6 \
    --variants '@hint-{lang},@hint-{lang}@budget40-10' fleurs-bn
```

The Tamil pairs are `prepare_data`'s `fleurs-ta-pairs`: the first 100
clips of `fleurs-ta-200`, trimmed to their speech and joined in twos with
no gap, as #54 built Hindi's.
