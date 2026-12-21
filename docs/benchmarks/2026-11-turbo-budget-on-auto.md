# Whisper turbo's token budgets on Auto; Tamil, Armenian and Thai detect again (#127, 2026-11-12)

**Question.** #108 gave seven languages a token budget past Whisper's 224
(`docs/benchmarks/2026-10-whisper-token-rates.md`), but budgets went by the
language hint, so on Recognition language Auto, the default, every language
kept 224. And Tamil, Armenian and Thai, which auto-detect already heard right,
became hints only so their budgets applied, holding a user set to one of them
to that language. If the budget follows the language the user speaks instead,
and those three detect again, what does it cost them, and what does it save?

**Answer.**

- The budget now goes by the hint when there is one, and on auto-detect by the
  spoken language (`SpeechPrefs.budgetLanguageFor`: Recognition language, else
  the phone's language), only where that passes 224
  (`whisperMaxNewTokens`). Hindi's 21 s decode cap follows the same language.
- **Tamil, Armenian and Thai detect again.** Detected or hinted, turbo
  decodes these with the same language token in nearly every clip, so the text
  is the same: identical in all 50 Armenian clips, in 49 of 50 Thai and in 197
  of 200 Tamil. Tamil pays a little: CER +0.7 on 200 FLEURS clips (95 %
  +0.0 to +1.7) and +0.7 on the 50 long pairs (−0.1 to +2.0). Thai −0.2
  (−0.5 to +0.0). Every difference is a segment that detection took for
  English (once Welsh) and wrote in Latin letters: a short later segment of a
  long clip, or a sentence that opens with English names.
- **English under those hints is much worse.** On 100 FLEURS English clips,
  turbo on auto-detect makes 6.1 % word errors; hinted Thai 91 % (91 clips
  written in Thai script), Tamil 44 % (21 in Tamil script, 16 in Greek),
  Armenian 9.6 %. So a Thai or Tamil user who says an English sentence lost
  it under the hint; on detection they keep it.
- **On Auto, the budget now applies.** Every decode that needed more than 224
  tokens was cut there on Auto before: 9 of 211 in FLEURS Tamil, 9 of 78 in
  the long pairs, 5 of 50 in Armenian, 1 of 55 in Thai. With the spoken
  language's budget they get the hinted run's room, and none ran out. The
  budget never cuts below 224 on Auto, so short segments keep
  Whisper's 224 where the hint's budget would stop them sooner (two Tamil
  tail segments of 0.3 and 2.3 s used their whole 17 and 62 hinted).

Greedy decoding of the app's int8 turbo files through the host harness
(`tools/asr-bench`: Silero, the 0.6 s pre-roll, the AGC stand-in,
`tail_paddings` 1000, the loop guard and restart trim, 3 threads, `nice -n
19`, a venv with patches 0001–0012) on the benchmark host (AMD Ryzen AI Max+
395, AVX-512 VNNI). Error rates after `normalise_world` (marks kept); CER
without spaces. Paired 95 % intervals: 2000 bootstrap resamples over clips,
seed 14. Thai is written without spaces between words, so its WER says
little; read its CER.

## Hinted against Auto with the spoken language's budget

The baseline is the app before #127 for a user set to the language (the hint,
its budget); the variant is the app since #127 (auto-detect, the language's
budget where it passes 224). "Over 224": decodes that wrote more than 224
tokens, which Auto cut there before #127.

| Set | Run | n | Detected | Decodes over 224 / all | Used whole limit | WER | CER | ΔCER (95 %) | ΔWER (95 %) |
|---|---|---|---|---|---|---|---|---|---|
| FLEURS Tamil (200) | hint `ta` | 200 | | 9 / 211 | 0 | 72.6 | 23.9 | | |
| | Auto, budget `ta` | 200 | ta 199, en 1 | 9 / 211 | 0 | 72.8 | 24.6 | +0.7 (+0.0 … +1.7) | +0.2 (+0.0 … +0.6) |
| Tamil pairs, 10–72 s (50) | hint `ta` | 50 | | 9 / 78 | 2 | 77.0 | 38.7 | | |
| | Auto, budget `ta` | 50 | ta 50 | 9 / 78 | 0 | 77.6 | 39.4 | +0.7 (−0.1 … +2.0) | +0.6 (+0.0 … +1.5) |
| FLEURS Armenian (50) | hint `hy` | 50 | | 5 / 50 | 0 | 48.5 | 10.0 | | |
| | Auto, budget `hy` | 50 | hy 50 | 5 / 50 | 0 | 48.5 | 10.0 | +0.0 | +0.0 |
| FLEURS Thai (50) | hint `th` | 50 | | 1 / 55 | 0 | 103.2 | 15.7 | | |
| | Auto, budget `th` | 50 | th 49, en 1 | 1 / 55 | 0 | 107.0 | 15.5 | −0.2 (−0.5 … +0.0) | +3.8 (+0.0 … +10.9) |

The hinted rows match #108's (Tamil 23.9 and 38.7 CER). "Detected" is the
first decode's language. Turbo detects per decode, so a long clip cut into
segments can switch. In FLEURS Tamil: a 0.3 s segment written as "them"; a
1.4 s segment and the Latin species names after it ("Geospiza fortis")
written in English ("The car is not bad …"); and a sentence that opens with
"USA Gymnastics, United States Olympic Committee", which detection took for
English and turbo then wrote entirely in English, where the hint wrote the
names in Latin letters and the rest in Tamil. The Thai clip that differs ends
in the same species names, written in Latin letters on detection, as its
reference has them. "Used whole limit": decodes within 2 tokens of their
budget; the two hinted are short Tamil tail segments (above).

## English under a hint

The other side of a hint (as #173 measured for Indonesian): 100 FLEURS
English clean clips (the set's first 100), hinted with each language and on
auto-detect. Word error rate, paired against auto-detect.

| Run | WER | Δ (95 %) | Worse / better | Text in |
|---|---|---|---|---|
| Auto | 6.1 | | | Latin 100 |
| hint `hy` | 9.6 | +3.5 (+0.4 … +7.7) | 14 / 5 | Latin 97, Armenian 2, Tibetan 1 |
| hint `ta` | 44.3 | +38.2 (+28.6 … +47.7) | 48 / 5 | Latin 62, Tamil 21, Greek 16, Cyrillic 1 |
| hint `th` | 91.3 | +85.3 (+78.6 … +90.9) | 94 / 1 | Thai 91, Latin 9 |

Under the Thai hint "The Internet combines elements of both mass and
interpersonal communication." came out as Thai syllables repeating 「มัน」;
under the Tamil hint a 40-word sentence came out as one Tamil word.

## Reproduce

On a host with the harness (`tools/asr-bench/README.md`), a venv built with
the current patches (`setup.sh`) and `fleurs-ta-200`, `fleurs-ta-pairs`,
`fleurs-hy`, `fleurs-th` and `fleurs-en` prepared (`prepare_data`):

```
R="--engine whisper-turbo --results results-127 --threads 3"
python -m asrbench.run --work $WORK $R fleurs-ta-200 fleurs-ta-pairs fleurs-hy fleurs-th   # hinted, as before #127
python -m asrbench.run --work $WORK $R --auto --spoken fleurs-ta-200 fleurs-ta-pairs fleurs-hy fleurs-th
python -m asrbench.report_108 --work $WORK --results results-127 --base '' --variants @auto@spoken \
    fleurs-ta-200 fleurs-ta-pairs fleurs-hy fleurs-th
python -m asrbench.run --work $WORK $R --limit 100 --auto fleurs-en      # and --hint ta, --hint hy, --hint th
python -m asrbench.paired --work $WORK --results results-127 --engine whisper-turbo --base @auto \
    --variants @hint-ta,@hint-hy,@hint-th fleurs-en
```

`--spoken` (#127) runs `--auto` with the set's language as the spoken
language: its budget and decode cap, as `SpeechPrefs.budgetLanguageFor` gives
them on Auto.
