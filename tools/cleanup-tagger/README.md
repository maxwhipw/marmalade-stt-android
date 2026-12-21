# Cleanup tagger spike (#167)

Tools for the "Automatic formatting" research spike: can a phone remove fillers, self-corrections and false
starts from dictation, and punctuate it, without sending text anywhere? Results and the recommendation:
`docs/benchmarks/2026-11-cleanup-pass.md`. Nothing here is in the app.

| file | what |
|---|---|
| `tagger_data.py` | Clean sentence → messy dictation pair. Rule-based disfluency injector (fillers, repeats, false starts, restarts, corrections with and without an editing term) over the #33 formatter's corpora; labels per word: delete, case, mark. No language model writes any text or label. |
| `tagger_model.py` | The cleanup tagger: the #33 formatter's Transformer with a delete label, fine-tuned from the formatter's weights. `train`, `export` (ONNX + int8), `run` (a jsonl set → outputs), `dump-ids` (input for the phone bench). |
| `dev_set.py` | A development set disjoint from the gold set: Disfl-QA's dev split and AMI acts from speakers the gold set doesn't use. Thresholds and injector changes are judged here. |
| `llm_zero_shot.py`, `run_llm_167.sh` | Small instruction LLMs as the cleanup pass, zero-shot, through a llama-server container on the host CPU. |
| `score_set.py` | Scores outputs with #10's scorer (also on the dev set, which has no lists) and counts exact matches per category. |
| `run_167.sh` | The host run: data, train, export, eval. |
| `phone/` | `tagger_bench` (C++, the app's ONNX Runtime 1.28) times one forward pass per utterance on a phone; `build_llama.sh` cross-compiles llama-bench (llama.cpp, MIT, evaluation only) for the LLM token rates. |
| `test_tagger_data.py` | Unit tests for the labelling and the injector (stdlib only): `python3 -m unittest test_tagger_data`. |

## The test sets

The final score is on the 150-item cleanup gold set from home-quant-lab #10 (`data/cleanup-gold/`, its scorer
`scripts/cleanup/score.py`): AMI meeting speech (CC BY 4.0) and Disfl-QA test questions (a SQuAD derivative: treat as CC BY-SA), plus constructed
cases. Using the same set and scorer makes the tagger's row directly comparable with that bake-off's LLM rows
(S1-mini, Muesli, SimpleWords). Every gold and dev text is excluded from training (`--exclude`).

## Reproduce

```sh
# on the benchmark host; $WORK = the asr-bench scratch dir with format-33/ (the #33 corpora and formatter)
python3 tools/cleanup-tagger/dev_set.py --cleanup-tools <home-quant-lab>/scripts/cleanup \
  --gold <home-quant-lab>/data/cleanup-gold/gold.jsonl --out data/dev.jsonl
DATA=data WORK=$WORK OUT=runs/r1 tools/cleanup-tagger/run_167.sh data train export eval
python3 <home-quant-lab>/scripts/cleanup/score.py data/gold.jsonl runs/r1/gold-raw.jsonl

# the phone (Pixel 6a, under the shared bench lock)
AAR=<onnxruntime-android-1.28.0.aar> NDK=<ndk> OUT=phone tools/cleanup-tagger/phone/build.sh
python3 tools/cleanup-tagger/tagger_model.py dump-ids --tokenizer tokenizer.json --gold data/gold.jsonl --to ids.txt
adb push phone/tagger_bench phone/libonnxruntime.so runs/r1/model/tagger.int8.onnx ids.txt /data/local/tmp/t/
adb shell 'cd /data/local/tmp/t && LD_LIBRARY_PATH=. ./tagger_bench tagger.int8.onnx ids.txt --threads 1'
```

The zero-shot LLM files (Q8_0 GGUF, each checked against Hugging Face's sha256):

| repo @ revision | file | sha256 |
|---|---|---|
| `Qwen/Qwen3-0.6B-GGUF` @ `23749fefcc72` | `Qwen3-0.6B-Q8_0.gguf` | `9465e63a…bb031` |
| `ggml-org/gemma-3-270m-it-GGUF` @ `e7647be17ae1` | `gemma-3-270m-it-Q8_0.gguf` | `0ef57d2c…068e3` |
| `HuggingFaceTB/SmolLM2-360M-Instruct-GGUF` @ `593b5a2e04c8` | `smollm2-360m-instruct-q8_0.gguf` | `48ab3034…50201` |
| `ibm-granite/granite-4.0-350m-GGUF` @ `b8208a86a584` | `granite-4.0-350m-Q8_0.gguf` | `9595dafb…6cd36` |

Gemma 3 is under the Gemma Terms: evaluation only, never shipped or used to make training data
(data-curator #64).

Licences of what these tools use at build time: the `tools/asr-bench/granite/format-requirements.txt` venv
(no GPL or LGPL). llama.cpp (MIT) runs the LLM comparison only.
