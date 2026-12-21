# auden_206: export AudenAI's Chinese Zipformer transducers for the asr-bench harness (#206)

AudenAI publishes [auden-asr-zh-stream](https://huggingface.co/AudenAI/auden-asr-zh-stream)
(streaming, Chinese) and [auden-asr-zh-en](https://huggingface.co/AudenAI/auden-asr-zh-en)
(offline, Chinese and English) as PyTorch checkpoints only, both Apache-2.0. `export.py` turns them
into sherpa-onnx transducer files (fp32 and an int8 copy) and checks the ONNX decode against PyTorch.
How it works is in its docstring. Evaluation only: the app doesn't ship these, and nothing here is hosted.

## Inputs

- The model repo files (`config.json`, `model.safetensors`, `tokenizer.json`, `tokenizer_config.json`),
  pinned in `SOURCES`: auden-asr-zh-stream at `60c031ae7be9b3219ebc22388fd22a65ab069c7f`
  (`model.safetensors` sha256 `a4334d4c…4bf7e9320`), auden-asr-zh-en at
  `ffaa81cfb7c70bc51e897c8eb27b971257ad54ba` (`df7787fd…a948978a`). The script checks the hash.
- A checkout of [Auden](https://github.com/AudenAI/Auden) (Apache-2.0) at
  `d02ac3f47be35a9f7dc38903d5c93fbada43fad3`; pass its `src/` as `--auden`. k2 and transformers are not
  needed.
- Python with torch, onnx, onnxruntime 1.28, numpy, safetensors, tokenizers, kaldi-native-fbank and
  soundfile.

## Run it

```sh
git clone https://github.com/AudenAI/Auden auden && git -C auden checkout d02ac3f47be35a9f7dc38903d5c93fbada43fad3
python tools/asr-bench/auden_206/export.py stream --auden auden/src --model SRC-STREAM --out $WORK/models \
    --chunk 16 --left-context 128 CLIP.wav ...
python tools/asr-bench/auden_206/export.py offline --auden auden/src --model SRC-ZH-EN --out $WORK/models CLIP.wav ...
```

`--check-only` re-runs the parity check on files already exported.

## Output

One directory per engine id under `--out`, each with `encoder.onnx`, `decoder.onnx`, `joiner.onnx` and
`tokens.txt`:

| mode | fp32 | int8 (`../int8_206.py`) |
|---|---|---|
| `stream`, chunk 16, left context 128 | `auden-asr-zh-streaming-320ms` | `auden-asr-zh-int8-streaming-320ms` |
| `offline` | `auden-asr-zh-en` | `auden-asr-zh-en-int8` |

A streaming id's chunk is 20 ms x `--chunk` (sherpa-onnx's `decode_chunk_len` / 100 s); a left context
other than 128 adds `-left<N>` to the id. The script prints each file's sha256 and size for the engine
entries in `asrbench/engines.py`.

The parity check prints, per clip, the PyTorch greedy decode and the ONNX Runtime decodes of the fp32
and int8 files, and exits 1 unless every fp32 decode has PyTorch's exact tokens.
