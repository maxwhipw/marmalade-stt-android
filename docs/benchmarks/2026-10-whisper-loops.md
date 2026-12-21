# Whisper turbo's Hebrew loops, and a loop guard (#104, 2026-10-23)

**Question.** #98 ran Whisper Large v3 Turbo, the only engine that writes
Hebrew, on 30 FLEURS Hebrew clips: 14 fell into a loop, a few right words and
then one word repeated to the token limit ("…שעדן ידוע שעדה עדה עדה עדה…").
Is turbo usable for Hebrew? What stops the loops, and do other
right-to-left and low-resource languages loop the same way?

**Answer.** The loops came from the CPU that ran #98's benchmark, not
from turbo. On an x86 CPU without VNNI (Intel i7-8750H, AVX2), ONNX
Runtime's int8 matrix multiply saturates, and turbo looped on 4 of 6 test
clips; on the same input, the same ONNX Runtime and the same model, the
benchmark host (AMD Ryzen AI Max+ 395, AVX-512 VNNI) and the Pixel 6a
(Arm) looped on none. On 200 FLEURS Hebrew clips turbo didn't loop once, and its
WER is 34.8 % strict, 28.1 % with a light Hebrew normalisation. Turbo stays
the Hebrew engine. Three changes came out of it:

- Hebrew and Urdu are now hint languages for turbo. Auto-detect wrote 12 of
  200 Hebrew clips in Arabic or Persian script (WER +2.5 points), and Urdu's
  WER was 38.9 % against 26.1 % hinted.
- A **loop guard** in Whisper's decoder (sherpa patch 0007, on for every
  Whisper decode): when the output ends in a loop it stops there, keeping one
  copy. Where turbo does loop, that ends the decode seconds sooner and catches
  loops of whole sentences that the app's text cleanup missed. On the sets
  without loops it changed nothing.
- The host harness asks ONNX Runtime for exact int8 maths on x86 CPUs
  without VNNI (`backends.exact_int8`), so a run there measures what phones do.

Everything below is greedy decoding of the app's int8 turbo files
(`csukuangfj/sherpa-onnx-whisper-turbo`) through the host harness
(`tools/asr-bench`: Silero, the 0.6 s pre-roll, the AGC stand-in,
`tail_paddings` 1000, the app's token budgets, 3 threads, `nice -n 19`) on
the benchmark host, unless a row says otherwise. Results:
`$WORK/results-104/whisper-turbo/`; tables from `python -m asrbench.loops`.

## Why #98 saw loops: int8 on x86 without VNNI

`ort_greedy.py` (scratch; a plain ONNX Runtime 1.28.0 greedy decoder with
its own log-mel) decoded the same six FLEURS Hebrew clips, from the same
saved audio, on two CPUs. Tokens: 224 is the limit, a runaway.

| Clip | Ryzen AI Max+ 395 (VNNI) | i7-8750H (AVX2) | i7-8750H, `session.x64quantprecision=1` |
|---|---|---|---|
| 10802447565377436171 | 19 | 19 | 19 (same tokens as VNNI) |
| 14200614441802638343 | 57 | **224**, loops | 57 (same) |
| 17545957858627277804 | 42 | 26 | 42 (same) |
| 2016343060719594102 | 25 | **224**, loops | 25 (same) |
| 3896791539706540034 | 62 | **224**, loops | 62 (differs late) |
| 831366016177804295 | 62 | **224**, loops | 63 (differs late) |

ONNX Runtime documents it (`onnxruntime_session_options_config_keys.h`,
`session.x64quantprecision`): on x64 with SSE4.1, AVX2 or AVX-512 without
VNNI, the U8S8 kernels add pairs of u8 × s8 products into a saturating
int16. With the option the AVX2 CPU decodes as the VNNI one (on the clip both
runs decoded alike, 5.4 s instead of 4.9 s).
Arm phones use dot-product kernels and are exact. The app ships only Arm
ABIs, so no user runs the saturating kernels; an x86_64 emulator on a CPU
without VNNI would.

| The 30 clips of #98 | Loops | WER light (shown) |
|---|---|---|
| i7-8750H (AVX2), #98's run | 14 | 68.5 |
| benchmark host (VNNI) | 0 | 28.1 |
| Pixel 6a, the app's code (debug speed-bench service, 4 threads) | 0 | 28.2 (10 of 30 texts identical to the host's) |

## FLEURS Hebrew, 200 clips

Strict WER: the raw text against the reference, only stripped. Light
(`asrbench.loops.light`): NFKC, lower case, punctuation and symbols to
spaces, Hebrew points dropped, geresh and gershayim (and ASCII quotes)
inside a word dropped, maqaf to a space. "Shown": each Final through the
app's `Phantoms.cutLoops` (ported in `loops.py`). The difference is the
shown light WER against the first row, with a 95 % paired bootstrap.

| Run | Loops | WER strict | WER light | Δ (95 %) | Not in Hebrew script |
|---|---|---|---|---|---|
| hint `he` | 0 | 34.8 | 28.1 | | 0 |
| auto-detect (the app before this change) | 0 | 36.9 | 30.6 | +2.5 (+1.0 … +4.2) | 12 |
| hint `he`, loop guard | 0 | 34.8 | 28.1 | +0.0: all 200 texts identical | 0 |

On auto-detect turbo took 12 clips for Arabic or Persian and wrote them in
Arabic script ("خلق من الكروزين متساينينين برلين…"). Hebrew needs at most 13
turbo tokens a second (p99 11.9, most in one sentence 141), so Whisper's
224 tokens cut nothing and Hebrew needs no token budget.

## Other languages only turbo transcribes

FLEURS test, 50 clips each (Arabic 100), hint against auto-detect:

| Language | Loops (hint / auto) | WER light, hint | auto | Δ (95 %) |
|---|---|---|---|---|
| Persian (fa) | 0 / 0 | 30.8 | 30.8 | −0.1 (−0.3 … +0.0) |
| Urdu (ur) | 0 / 0 | 26.1 | 38.9 | **+12.9 (+5.9 … +21.8)** |
| Swahili (sw) | 0 / 0 | 37.1 | 37.8 | +0.7 (+0.0 … +1.8) |
| Tamil (ta) | 2 / 2 | 80.9 | 80.9 | +0.0 |
| Arabic (ar; hinted in the app since #37) | 0 / 0 | 9.9 | 9.9 | +0.0 |

No language loops but Tamil, on 2 of 50 clips ("…உப்ப்ப்ப்…",
"…/1930/1930/1930…"), and the guard stops both (below). Urdu gets the hint. Tamil's WER is word-level on an agglutinative script; its
densest sentences need 19 turbo tokens a second and up to 367 tokens, past
Whisper's 224, as Hindi's did before #54 (a follow-up, not changed here).

## The loop guard

After every token, sherpa's greedy Whisper decoder now checks whether its
output ends in a loop: a block of 1 to 16 tokens repeated back to back at
least 4 times and over at least 24 tokens (`FindWhisperTailLoop`, patch
0007). If so it stops and keeps the first copy. (#177 later dropped the
longest block: turbo also repeats whole sentences of 18 to 74 tokens,
`2026-11-whisper-sentence-loops.md`.) The app's text cleanup
(`Phantoms.cutLoops`) already cut loops of up to 3 words repeated 6 or more
times from the finished text, but only after the decoder had run to its
limit, and it can't see a repeated sentence.

**Why 24 tokens.** A comma is a token of its own, so "No, no, no, no, no" is
a 2-token block 5 times. A first version needed only 8 tokens and would have
cut that sentence there (found in review); at 24 a comma-and-word block needs
12 copies and a single token 24. A loop runs to Whisper's 224 tokens, so the
wait costs little.

**False positives.** Re-encoded with turbo's tokenizer, the 7,911 distinct
Finals of every turbo benchmark (these runs included) that `loops.find_loop`
calls loop-free: the guard's rule fires on 10, and all 10 are loops the text
counter missed ("... ... ...", whole sentences, "/1930/1930/…").

**Where turbo loops.** These sets loop because the encoder window is cut
short (`--whisper-tail-paddings`, #46), or because of noise, or they hold
#49's Japanese runaway, or Tamil. Shown WER light (CER for Japanese) and
decode seconds summed over the set, without the guard and with it as
shipped (a venv built with patches 0001–0007):

| Set | Off | Stop (shipped) | Notes |
|---|---|---|---|
| AMI ihm, tail 300 (200) | 24.5, 305 s | 24.4 (−0.1, −0.3 … +0.0), 200 s | the one loop that ran to the end stops |
| FLEURS fr, tail 100 (50) | 71.5, 2 runaways | 63.9 (−7.7, −25.2 … +0.4) | runaways 13.6 → 2.6 s and 9.7 → 2.5 s; a repeated sentence cutLoops kept |
| FLEURS es, tail 100 (50) | 41.5, 1 runaway | 41.4 | the runaway 10.8 → 1.4 s |
| FLEURS ta, hint (50) | 80.9, 2 runaways | 73.6 (−7.2, −24.0 … +0.0) | 18.0 → 4.1 s and 15.8 → 1.3 s |
| FLEURS ja, the app's config (200) | CER 6.47, 1 runaway | CER 6.22 (−0.25, −0.76 … +0.00); 199 texts identical | #49's 昆虫学者は… |
| noise, hint `hi`, whole clip (21) | 3 loops, 2 still shown | 0 | longest decode 4.2 → 2.0 s |
| FLEURS he, hint (200) | 28.1 | 28.1: all 200 texts identical | |
| LibriSpeech clean (200) | WER 1.82 | 1.82: all 200 texts identical | the English check |

The set totals also moved with the host's load; the per-clip runaway times
are the measure. Two other ways out were tried with the first (8-token)
version of the rule. "Escape" went back to the end of the first copy and
decoded on with the next-best token there (up to 3 times): it re-entered
the loop or wrote a variant of it ("…le sud de la France libre, avait libéré
le sud de la France libre…"), scored worse than stopping (French 66.7
against 63.9) and decoded longer. A no-repeat-6-gram ban changed loop-free
Hebrew text (+0.2 on 54 clips). Neither shipped.

**On the phone** (Pixel 6a, debug speed-bench service, 4 threads, three
decodes each): the 30 Hebrew clips gave the same 30 texts with the guard
(8-token version) as without. A Hebrew clip decoded with the Japanese hint
(a user with the wrong language set) ran away, "…シシシシ…" to its token
budget, in 19.0, 21.6 and 23.7 s; with the shipped guard it kept one "シ"
and took 16.4, 16.6 and 20.7 s. Its loop began late in the decode, so most
of the steps were real text; a loop that starts early saves more (the
FLEURS es runaway above: 10.8 → 1.4 s on the host).

## Reproduce

On a host with the harness (`tools/asr-bench/README.md`); a venv built with
patches 0001–0007 (`setup.sh`):

```
python -m asrbench.prepare_data --work $WORK fleurs-he fleurs-fa fleurs-ur fleurs-sw fleurs-ta
python -m asrbench.run --work $WORK --engine whisper-turbo --results results-104 --threads 3 \
    --hint he --whisper-option loop_guard=0 fleurs-he      # and --auto, and without the option
python -m asrbench.loops --work $WORK --results results-104 --base @hint-he@loop_guard0 \
    --variants @auto@loop_guard0,@hint-he fleurs-he
```

The off rows came from a first build with the rule's thresholds as stream
options, where off was the default; a venv with the shipped patches gave the
same texts with the guard off (FLEURS es at tail 100, 50 of 50). With the
shipped patch, `run.py` sets `loop_guard=1` as the app does and
`--whisper-option loop_guard=0` turns it off.
