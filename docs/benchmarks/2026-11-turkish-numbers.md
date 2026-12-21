# Turkish numbers as digits for the Turkish Zipformer (#181, 2026-11-14)

**Question.** The oayk Turkish streaming Zipformer ties Whisper turbo on number-free FLEURS clips but spells
every number out, so it lost on all 400 (#175, `2026-11-trending-engines.md`). With the app's new Turkish
number formatting (`textproc` `TurkishItn`, rules in `textproc/README.md`, rule 7), how close does it get?

**Answer.**

- **The number formatting closes most of the gap.** Over all 400 FLEURS Turkish clips the Zipformer goes from
  11.9 to 9.0 word errors per 100 (turbo 7.4), and from 4.4 to 2.7 character errors (turbo 2.9). Against
  turbo the word gap shrinks from +4.6 (95 % +1.6 … +6.7) to +1.7 (−1.1 … +3.4), no longer outside the noise;
  on characters the Zipformer is level (−0.2).
- **On the 79 clips with a digit in the reference it halves the errors**: 30.0 → 15.0 WER, 14.2 → 5.3 CER.
  Turbo makes 8.2 there; what is left is mostly FLEURS style, not missing rules (below).
- **On the 321 clips without digits it costs 0.3 WER (7.2 → 7.5)**, all from numbers FLEURS happens to
  write as words: "on üç koloni", "on yedi kişinin", "yirmiden fazla", "Yirminci yüzyılda", "onuncu
  fırtınası", "on birinci sırada", "yüzde yüz". Each of the 79 clips the rules changed was read by hand:
  every change is a real number, none turned a word that isn't one into digits.
- **Turbo is untouched.** It writes digits itself; the rules changed none of its 400 texts (7.4 / 2.9
  either way), so turning them on for Turkish changes nothing for today's Turkish users.

All runs: the #175 harness and setup (the app's pipeline in `tools/asr-bench`, streaming 640 ms export,
greedy, 2 threads, a desktop CPU with exact int8), FLEURS tr_tr test `fleurs-tr-400`, `score.normalise_world`
with apostrophes joined (`--join-apostrophes`, see #175), paired 95 % bootstrap. "Cleanup" is the app's
text cleanup on the engine's Finals as the app joins them (`commands/Clean.kt`, language `tr`, default
settings) with "Write numbers as digits" off or on.

| Clips | Engine | Cleanup, digits off: WER / CER | Digits on: WER / CER | ΔWER vs turbo, digits on (95 %) | ΔCER vs turbo (95 %) |
|---|---|---|---|---|---|
| all 400 | Whisper turbo | 7.4 / 2.9 | 7.4 / 2.9 | | |
| all 400 | Zipformer 640 ms | 11.9 / 4.4 | **9.0 / 2.7** | +1.7 (−1.1 … +3.4) | −0.2 (−2.7 … +1.2) |
| 79 with digits | Whisper turbo | 8.2 / 2.1 | 8.2 / 2.1 | | |
| 79 with digits | Zipformer 640 ms | 30.0 / 14.2 | **15.0 / 5.3** | **+6.7** (+4.7 … +9.0) | **+3.2** (+2.2 … +4.4) |
| 321 without digits | Whisper turbo | 7.1 / 3.1 | 7.1 / 3.1 | | |
| 321 without digits | Zipformer 640 ms | 7.2 / 1.9 | 7.5 / 2.0 | +0.4 (−3.3 … +2.5) | −1.1 (−4.3 … +0.6) |

Without joining apostrophes, all 400: turbo 8.3, Zipformer 14.7 → 12.1. The Zipformer's raw text (no
cleanup) scores 11.7 / 4.4, as in #175; the cleanup's 0.2 WER on top is its sentence capitalisation writing
"Iki" for "iki" (Turkish capitalises it "İki"; the scorer lowercases Turkish "I" to "ı"), see "What's missing"
(fixed since by #182).

Sample texts (`zip`: the Zipformer's raw text; `itn`: after the app's cleanup with digits on):

```
ref:  Askerlerin gelmesinden önce Haiti 1800'lerden beri hastalıkla ilgili sorunlarla karşılaşmamıştı.
zip:  askerlerin gelmesinden önce haiti bin sekiz yüzlerden beri hastalıkla ilgili sorunlarla karşılaşmamıştı
itn:  Askerlerin gelmesinden önce haiti 1800'lerden beri hastalıkla ilgili sorunlarla karşılaşmamıştı

ref:  Kadınların oturma grubundaki 4 kayakçı koşularını tamamlayamadı ve Dev Slalom'daki toplam 117 kayakçının 45'i yarışta yer alamadı.
itn:  Kadınların oturma grubundaki dört kayakçı koşullarını tamamlayamadı ve dev slallomdaki toplam 117 kayakçının 45'i yarışta yer alamadı

ref:  İtfaiye ekipleri sonunda yangını gece 11:35'te söndürdü.
itn:  Itfaiye ekipleri sonunda yangını gece 11:35'te söndürdü        ("Itfaiye": see What's missing)
```

**What still differs on the digit clips** (the 15.0), by kind:

- FLEURS writes some small numbers as digits ("4 kayakçı", "7 kale", "5 maçlık") and others as words ("yedi
  gemi", "beş dakikasında"). The rules keep one-word numbers below ten as words, as the English rules do.
- Units: FLEURS abbreviates ("70 km'ye", "35 mm'dir"), the rules keep the unit the speaker said ("70
  kilometreye"). A bare "yüz" stays a word ("yüz yıldan", FLEURS "100 yıldan").
- Percent: FLEURS writes "yüzde 20'si", the rules "%20'si" (the decided style, Turkish order).
- Not handled: "on iki sıfır sıfır" (12.00), "üç bölü iki" (3:2), the score "altı altıya" (6-6'ya), a time
  with no "saat" before it ("altı otuz ile yedi otuz", a range to the rules), "f bir" (F1).
- The Zipformer's own mistakes ("beş yüz dakikasında" for "beş dakikasında", "on bira" for "11a").

## What's missing before the Zipformer ships

- **Capitalisation of i** (fixed by #182). The app capitalised a sentence's first letter without Turkish casing,
  so the Zipformer's lower-case "iki" became "Iki", not "İki" (`Words.capitalizeFirst` used `Locale.ROOT`). Every
  Zipformer sentence starting with "i" showed it; turbo writes its own capitals and rarely hit it.
- **Punctuation and capitals** generally: the Zipformer writes none, the app adds only a capital at the start
  of each Final. Names stay lower case (*haiti*) with no apostrophe before their suffix (*afrikadaki*).
- The engine catalog entry itself (a later issue, after #180).

## Reproduce

```sh
cd $WORK/harness-181          # a copy of tools/asr-bench one level under $WORK
../venv/bin/python -m asrbench.fetch_models --work .. zipformer-tr-streaming-640ms whisper-turbo
../venv/bin/python -m asrbench.prepare_data --work .. fleurs-tr-400
printf '%s\n' "--engine zipformer-tr-streaming-640ms fleurs-tr-400" "--engine whisper-turbo fleurs-tr-400" > jobs.txt
WORK=$WORK C=$WORK/results-181 JOBS=jobs.txt MOD=asrbench.queued_run P=2 MEM_BUDGET=8 \
    choom -n 500 -- nice -n 19 ./run_166.sh
commands/build-probe.sh $WORK/cmd-probe
../venv/bin/python -m asrbench.report_181 --work .. --results results-181 --probe $WORK/cmd-probe \
    --engines whisper-turbo,zipformer-tr-streaming-640ms --show fleurs-tr-400
../venv/bin/python -m asrbench.report_175 --work .. --results results-181 --join-apostrophes [--no-digits | --digits-only] \
    --runs whisper-turbo/@clean,whisper-turbo/@itn,zipformer-tr-streaming-640ms/@clean,zipformer-tr-streaming-640ms/@itn \
    fleurs-tr-400
```
