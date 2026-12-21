# On-device cleanup pass for "Automatic formatting", November 2026 (#167)

STT 1.0's second setup preset, **Automatic formatting**, should turn raw dictation into clean text
on the phone: drop fillers ("uh", "like", "I mean"), keep only the corrected part of a
self-correction ("Tuesday, no, Wednesday" → "Wednesday"), drop false starts and repeats, and
punctuate and capitalise. This spike asked which model can do that on a phone, how well, and how
fast. Tools: `tools/cleanup-tagger/` (README there).

**Answers:**

- **Only one kind of model fits the phone: a token tagger.** We built one, the #33 Granite
  formatter with a fourth label per word (delete), fine-tuned on rule-injected disfluencies. On
  the Pixel 6a it takes **1.2 ms per utterance** (median, one thread; 24 ms worst case for a
  256-token passage). That is about 400 times inside the 500 ms limit.
- **Its quality is in the same range as the best published cleanup LLM, with clear gaps.** On the
  150-item gold set from home-quant-lab #10, at the threshold picked on a separate dev set:
  - disfluency F1 0.73 (S1-mini 0.74–0.76);
  - self-correction F1 **0.77**, the best of every system measured;
  - content damage 8 %, the same as S1-mini;
  - **0 % hallucination**: it can only delete words and set case and punctuation, so it can't
    add a word or a fact;
  - WER against the clean text 12.2 % (raw 26.5 %, `:textproc` 23.4 %, S1-mini 11.3–11.9 %).
  
  Its gaps: clean text stays untouched only 71 % of the time (S1-mini 83 %), it can't format
  lists (0/7), and it misses corrections said without an editing term ("the top shelf the
  bottom shelf").
- **Small LLMs don't fit.** Off the shelf, zero-shot, the four small instruction models tried
  (Gemma 3 270M, SmolLM2 360M, Granite 4.0 350M, Qwen3 0.6B) are worse than doing nothing: they
  damage 49–91 % of utterances, add words in 21–90 %, and answer questions instead of
  transcribing them. Only fine-tuned ones work, and the smallest published fine-tune (S1-mini,
  0.6B) takes 0.8 s per utterance on the 6a (#10). A fine-tune of a 270–360M model would land at
  roughly 0.2–0.3 s for a short utterance and 0.4–0.6 s for a 20–60-token one on the 6a
  (estimated from measured token rates). It would also need a new native runtime in the app and
  a guard against lost words.
- **Recommendation (Max decides):**
  1. Build the tagger into a shippable cleanup pass. Run it on each Final, not only at the end
     of the dictation. It is cheap enough to re-run over the whole dictation at the end too, for
     corrections that span utterances.
  2. **Don't ship this prototype as the default yet.** It loses a content word in about one
     utterance in twelve, and it rewrites a quarter of clean sentences. The fix is training
     data that looks like real dictation, plus a real test set; see "Next steps".
  3. No LLM on the phone for 1.0. Revisit only if the tagger can't close the restraint gap. A
     fine-tuned 350M model is the candidate then (Granite 4.0 350M or SmolLM2-360M; not Gemma,
     whose terms data-curator rules out).
  4. Until the tagger ships, the preset uses what #133 planned: the engine's own punctuation plus
     the filler list.

## Candidates

Licence verdicts are data-curator's (its #64, 2026-11-11: `REGISTRY.md` and
`research/small-llm-formatting-2026-11.md` in that repo); they bind. Latency is per utterance on
the Pixel 6a (Tensor G1) CPU. "Short" is the gold set's median utterance (about 22 tokens in and
14 out); "20–60" is #10's band of 20–60-token utterances (about 30 tokens out).

| Candidate | Kind | File | 6a latency | Gold quality (F1 / damage / halluc) | Licence (data-curator) |
|---|---|---|---|---|---|
| **Cleanup tagger** (ours, this spike) | 7.4M token tagger, ONNX Runtime 1.28 | 7.5 MB int8, plus Granite's 1.1 MB `tokenizer.json` | **1.2 ms** median, p90 2.1 ms (measured) | 0.73 / 8 % / 0 % | MIT (ours); training text CC BY 2.0 FR, CC0, CC BY 4.0, as #33 (reviewed) |
| `:textproc` rules (today) | rules | – | µs | 0.25 / 1 % / 0 % | ours |
| S1-mini (Superwhisper) | Qwen3-0.6B fine-tune | 462 MB Q4_K_M | 792 ms p50, 20–60 (measured, #10) | 0.74 / 8 % / 6 % (6a run) | usable with conditions: Apache-2.0 + a naming rider that binds fine-tunes |
| Muesli v12 | Qwen3.5-0.8B fine-tune | Q4_K_M | 1.2 s p50, 20–60 (measured, #10) | 0.75 / 19 % / 3 % | usable with conditions (Apache by tag only; data generator unnamed) |
| SimpleWords v3 | Qwen3.5-2B fine-tune | Q4_K_M | 3.0 s p50, 20–60 (measured, #10) | 0.74 / 20 % / 1 % | usable with conditions (same) |
| Qwen3-0.6B, zero-shot | instruct LLM | 639 MB Q8_0 | ~470 ms short, ~920 ms 20–60 (est.) | 0.49 / 49 % / 21 % | usable with conditions (thinking off) |
| Granite 4.0 Nano 350M, zero-shot | instruct LLM | 378 MB Q8_0 | ~280 ms short, ~550 ms 20–60 (est.) | 0.52 / 53 % / 38 % | usable with conditions |
| SmolLM2-360M-Instruct, zero-shot | instruct LLM | 386 MB Q8_0 | ~300 ms short, ~580 ms 20–60 (est.) | 0.42 / 71 % / 75 % | usable with conditions (English only; most transparent data) |
| Gemma 3 270M-it, zero-shot | instruct LLM | 292 MB Q8_0 | ~200 ms short, ~410 ms 20–60 (est.) | 0.37 / 91 % / 90 % | **licence trap: evaluation only.** Never ship or distil from it |
| LFM2-350M | instruct LLM | – | not run | – | licence trap (US$10M revenue cap, binds fine-tunes) |
| Flan-T5-small | 77M seq2seq | – | not run | – | usable with conditions |

"MIT (ours)" was the project's licence when this was measured; the project is Apache-2.0 since 1.3.0 (#263).

- **The LLM latencies marked est.** come from llama-bench on the 6a (llama.cpp b11096, the build
  #10 used, CPU, 4 threads, Q8_0): prefill and decode token rates, multiplied out for 22 tokens in
  and 14 or 30 out. Measured rates (tok/s, prefill / decode): Gemma 3 270M 919 / 78, SmolLM2 360M
  434 / 56, Granite 350M 487 / 60, Qwen3 0.6B 270 / 36. The Qwen3 0.6B decode rate matches #10's
  measured S1-mini rate (37 tok/s), so the estimates line up with that measurement. They leave out
  server and request overhead, which #10's measured wall times include. A 4-bit file would decode somewhat faster, since decode here is limited by memory bandwidth.
- **Pixel 8a (estimated, not measured; it is Max's phone).** Tensor G3's big cores are about
  1.5–2× faster than G1's for this. The tagger would stay under 1 ms; a fine-tuned 350M LLM would
  take about 0.15–0.4 s.
- **Flan-T5-small wasn't trained or timed.** A seq2seq model writes every output token, like an
  LLM, at about a fifth of the 350M models' size: likely about 0.1–0.2 s per utterance on the 6a
  (estimated). Trained on the same injected pairs as the tagger, it could only learn the same
  deletions, but with a decoder free to invent words. It only earns a place with training data
  that needs rewriting (numbers, implicit corrections).

## Quality on the gold set

The gold set and scorer are home-quant-lab #10's (`data/cleanup-gold/`, `scripts/cleanup/score.py`),
unchanged:
- 50 AMI meeting acts with human disfluency annotations;
- 50 Disfl-QA test questions;
- 12 real clean items;
- 38 constructed cases: self-corrections with and without an editing term, spoken lists, numbers,
  tricky clean text, and dictated instructions.

The raw input is lower case with no punctuation; the tagger strips any engine's case and
punctuation first, so a punctuating engine's text gives nearly the same result: identical on all
240 dev items, and on 148 of 150 gold items (the other two keep "T(n)" and "yes/no" as one token). The #10 rows are re-scored from that bake-off's saved outputs and
reproduce its table exactly.

| system | disfl P / R / F1 | corr F1 | restraint | damage | halluc | WER | punct F1 | list EM | exact |
|---|---|---|---|---|---|---|---|---|---|
| raw input | 0.00 / 0.00 / 0.00 | 0.00 | 100% | 0% | 0% | 26.5% | 0.00 | 0/7 | 20% |
| `:textproc` rules | 0.92 / 0.14 / 0.25 | 0.15 | 96% | 1% | 0% | 23.4% | 0.00 | 0/7 | 31% |
| tagger, threshold 0.5 | 0.79 / 0.71 / 0.74 | 0.80 | 67% | 21% | 0% | 13.0% | 0.71 | 0/7 | 47% |
| **tagger, threshold 0.8 (picked on dev)** | 0.89 / 0.62 / **0.73** | **0.77** | 71% | **8%** | **0%** | 12.2% | 0.71 | 0/7 | 49% |
| tagger, threshold 0.9 | 0.91 / 0.52 / 0.67 | 0.70 | 75% | 5% | 0% | 14.1% | 0.71 | 0/7 | 45% |
| S1-mini Q4_K_M, Pixel 6a (#10) | 0.88 / 0.65 / 0.74 | 0.70 | 79% | 8% | 6% | 11.9% | 0.82 | 6/7 | 65% |
| S1-mini Q4_K_M, host GPU (#10) | 0.88 / 0.68 / 0.76 | 0.73 | 83% | 8% | 5% | 11.3% | 0.82 | 6/7 | 66% |
| Muesli Q8_0 (#10) | 0.77 / 0.73 / 0.75 | 0.76 | 79% | 19% | 3% | 12.2% | 0.66 | 7/7 | 53% |
| SimpleWords Q8_0 (#10) | 0.75 / 0.72 / 0.74 | 0.76 | 62% | 20% | 1% | 11.6% | 0.86 | 3/7 | 51% |
| Qwen3-0.6B Q8_0, zero-shot | 0.43 / 0.57 / 0.49 | 0.52 | 46% | 49% | 21% | 33.8% | 0.78 | 1/7 | 22% |
| Granite 4.0 350M Q8_0, zero-shot | 0.42 / 0.68 / 0.52 | 0.54 | 33% | 53% | 38% | 36.3% | 0.70 | 0/7 | 21% |
| SmolLM2-360M Q8_0, zero-shot | 0.30 / 0.69 / 0.42 | 0.48 | 29% | 71% | 75% | 135.4% | 0.61 | 0/7 | 12% |
| Gemma 3 270M Q8_0, zero-shot | 0.25 / 0.74 / 0.37 | 0.45 | 4% | 91% | 90% | 112.9% | 0.35 | 1/7 | 3% |

The metrics are the scorer's (definitions in `score.py`'s docstring): **damage** is the share of
utterances that lose or change a content word every reference keeps; **halluc** is the share with
a word in neither the input nor any reference; **restraint** is the share of the 24 clean items
left word for word as they were.

**Exact match by category:**

| category (n) | `:textproc` | tagger 0.8 | S1-mini (6a) | Muesli | SimpleWords |
|---|---|---|---|---|---|
| AMI meeting speech (50) | 18 | 22 | **38** | 24 | 15 |
| Disfl-QA question restarts (50) | 0 | 23 | 17 | 22 | **27** |
| self-correction with an editing term (8) | 0 | 5 | 7 | 6 | **8** |
| self-correction without one (5) | 0 | 0 | 3 | 3 | 3 |
| spoken list (7) | 1 | 0 | **7** | 1 | 2 |
| numbers (6) | 5 | **6** | **6** | 5 | 6 |
| clean: AMI 8 + Disfl-QA 4 + tricky 8 + instructions 4 (24) | 23 | 17 | 19 | 19 | 15 |

What the outputs show (gold items; constructed ones are CC0, written for that set):

| input | tagger 0.8 | S1-mini |
|---|---|---|
| please book the table for seven no wait eight people | Please book the table for eight people. | Please book the table for 8 people. |
| my flight lands in denver no sorry in dallas at noon | My flight lands in Dallas at noon. | My flight lands in Dallas at noon. |
| for how long were no wait how were huguenot settlers assimilated into north american society at large | How were huguenot settlers assimilated into North American society at large. | How long were the Huguenot settlers assimilated … (keeps the wrong start) |
| we need two hundred no three hundred chairs for the event | We need two three hundred chairs … (half the wrong number stays) | We need 300 chairs for the event. |
| put it on the top shelf the bottom shelf | Put it on the top shelf. The bottom shelf. (no editing term: not resolved) | Put it on the bottom shelf. |
| there are no wait times at the new clinic | There are no times at the new clinic. (damage) | unchanged |
| my shopping list first eggs second milk third bread | My shopping list first second milk third bread. (no lists; drops "eggs") | a numbered list |

- **The tagger is strongest where an editing term marks the repair**, and on question restarts,
  where it beats S1-mini (23 vs 17 exact).
- **It is weakest on conversational meeting speech** (22 vs 38 exact): it deletes too little of
  long restarts and, at times, a content word next to a real disfluency.
- **"Scratch that"** isn't in its training; `:textproc` already handles it as a command.

## Latency on the Pixel 6a

`tools/cleanup-tagger/phone/tagger_bench` (C++, the app's ONNX Runtime 1.28 from the Maven AAR), the
trained `tagger.int8.onnx`, on the gold set's token sequences (median 15 tokens, max 33), five reps
after a warm-up. The long set joins 3, 6 or 12 gold utterances (up to 256 tokens), the length of a
long dictation re-run at the end. On the charger, screen awake, battery at 34 °C.

| input | 1 thread median / p90 / max | 2 threads median / p90 / max |
|---|---|---|
| gold utterances (all) | 1.21 / 2.07 / 2.73 ms | 0.88 / 1.45 / 1.88 ms |
| ≤ 16 tokens | 0.98 / 1.28 / 1.39 ms | 0.76 / 0.91 / 1.02 ms |
| 17–32 tokens | 1.60 / 2.23 / 2.56 ms | 1.16 / 1.54 / 1.76 ms |
| long: 33–64 tokens | 4.13 / 4.87 / 5.34 ms | 2.80 / 3.31 / 3.87 ms |
| long: 65–256 tokens | 8.85 / 18.97 / 24.48 ms | 5.81 / 11.91 / 15.54 ms |

Session load: 42 ms. The shipped formatter, which has the same graph shape, measured the same
within 10 % on the previous evening.

## How the tagger was built

- **Input:** any engine's text, lower-cased and stripped of punctuation (apostrophes and in-word
  hyphens kept), so it works after every engine, not only Granite. Words are encoded with
  Granite's byte-level BPE, as the formatter does.
- **Labels per word:** delete, case, and the mark after it. Case and mark losses count only on
  words that stay.
- **Model:** the #33 formatter (4 layers, d 256, 7.42M parameters) with two more outputs, starting
  from the formatter's weights.
- **Data (no language-model text or labels):** the #33 corpora (Tatoeba, Common Voice
  sentence-collector, CC BY news), sentences with digits or symbols left out. A rule-based
  injector (`tagger_data.py`) inserts speech noise in front of clean words and labels every
  inserted word delete:
  - fillers;
  - repeats;
  - false starts and abandoned restarts;
  - corrections, a wrong word of the same class (day, number, colour, place word …) then an
    optional editing term ("no wait", "sorry", "I mean", …).

  About a third of the examples stay clean. 16.2M tokens; every gold and dev text is excluded.
- **Training:** one epoch, AdamW, lr 5e-4, on the benchmark host's CPU (4 threads, shared). The
  host went down at step 2,200 of 2,466; the step-2,000 checkpoint (validation loss still falling
  slowly, learning rate at 9 % of peak) is the reported model. On injected validation data it
  finds 81 % of the inserted words at 91 % precision.
- **Threshold:** a word is deleted when its delete probability is above 0.8, picked on the dev set
  (below) for the lowest damage at an F1 close to the best. The gold set was scored once per
  threshold shown, after the choice.
- **Dev set** (`dev_set.py`): 240 items, disjoint from the gold set: Disfl-QA's dev split and AMI
  acts from speakers the gold set doesn't use. Dev numbers at 0.8: F1 0.76, damage 8 %,
  restraint 88 %.
- **A second round didn't help.** It fine-tuned the first for half an epoch on data with half the
  examples clean, no random-word corrections and an unweighted delete loss. On dev it scored the
  same (threshold 0.8: F1 0.74, damage 7 %, restraint 88 %), so it wasn't run on the gold set.
  The over-deletions on real speech don't come from those injector choices. They come from
  injected text being unlike real conversation.

## Next steps, if Max wants the tagger

1. **Real disfluent training text.** The gap on AMI meeting speech is the biggest one.
   - AMI's annotations of meetings outside the test sets are CC BY 4.0, but data-curator cleared
     them for testing; training use needs its verdict.
   - Disfl-QA is a SQuAD derivative (CC BY-SA), so it stays test-only.
   - A local open-licence generator writing disfluent versions of clean text is already allowed
     (Max, 2026-10-30): home-quant-lab #7/#8 benchmarked generators for exactly this tagger.
2. **Max's own dictations as the test set.** The gold set's slot for them is still empty, so
   nothing here yet says how the tagger handles the way he speaks.
3. **List labels** (line break before, item start), from spoken cues ("first", "bullet point",
   "new line").
4. **Shipping questions:**
   - Bundle the tagger (7.5 MB) and Granite's 1.1 MB `tokenizer.json`, or train it on a smaller
     vocabulary of its own.
   - Licence entries, and an update to the formatter's model review for the new data.
   - A Kotlin port of `apply` (the formatter's `FormatLabels` already does most of it).

## Limits and unverified

- **English only.** The tagger, the injector and the gold set are English. Other languages would
  need their own text and test sets.
- **The gold set is small and partly synthetic.** It has 150 items with a median of 12 words; the
  38 constructed items were written by an agent for #10. Its ± is several points: the tagger and
  S1-mini are tied within noise on F1 and damage.
- **Text in, not audio in.** Every row starts from reference-shaped text, not from an engine's
  transcript of the audio, so recognition errors aren't in play.
- **The reported model stopped at step 2,000 of 2,466** when the host went down. A finished run
  might do slightly better.
- **The 6a run measured the tagger and llama-bench token rates, not an LLM server end to end.**
  The LLM latencies are arithmetic on those rates. The 8a is estimated throughout.
- **Zero-shot LLMs used one prompt** (marmalade-stt-cli's polish prompt plus two short examples),
  greedy, thinking off. Another prompt might do better; it won't close a gap of this size.

## Reproduce

```sh
# benchmark host; $WORK = the asr-bench scratch dir with format-33/; $HQL = the home-quant-lab checkout
python3 tools/cleanup-tagger/dev_set.py --cleanup-tools $HQL/scripts/cleanup \
  --gold $HQL/data/cleanup-gold/gold.jsonl --out data/dev.jsonl
cp $HQL/data/cleanup-gold/gold.jsonl data/
DATA=data WORK=$WORK OUT=runs/r1 tools/cleanup-tagger/run_167.sh data train export eval
python3 tools/cleanup-tagger/tagger_model.py run --out runs/r1/model --tokenizer $WORK/format-33/tiny-256x4-news/tokenizer.json \
  --onnx runs/r1/model/tagger.int8.onnx --gold data/gold.jsonl --threshold 0.8 --to runs/r1/gold-t0.8.jsonl
python3 tools/cleanup-tagger/score_set.py --cleanup-tools $HQL/scripts/cleanup data/gold.jsonl runs/r1/gold-t0.8.jsonl --by-category
# zero-shot LLMs (GGUF files and revisions: tools/cleanup-tagger/README.md)
GGUF=gguf SET=data/gold.jsonl OUT=runs/llm tools/cleanup-tagger/run_llm_167.sh Qwen3-0.6B-Q8_0.gguf ...
# Pixel 6a: phone/build.sh (tagger_bench), phone/build_llama.sh (llama-bench), then see the README
```
