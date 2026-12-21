# Dolphin CN-Dialect as sherpa-onnx WeNet CTC models (#206)

`export.py` turns Dataocean AI's Dolphin CN-Dialect checkpoints (Apache-2.0) into the WeNet CTC ONNX files
sherpa-onnx v1.13.8 runs: `OnlineWenetCtcModelConfig` for streaming, `OfflineWenetCtcModelConfig` otherwise.
Only the encoder and its CTC head are exported. The attention decoder (and the small model's hotword
context module) are dropped.

| Source (Hugging Face, revision) | Checkpoint | Encoder | Exports |
|---|---|---|---|
| `DataoceanAI/dolphin-cn-dialect-base-streaming` @ `73b8a58a` | `base.cn.streaming.pt` | E-Branchformer, 6 × 512, causal, dynamic-chunk trained | streaming, and full context |
| `DataoceanAI/dolphi-cn-dialect-small` @ `6a9c336e` | `small.cn.pt` | E-Branchformer, 12 × 768, full context | full context |

The checkpoints are plain WeNet: every encoder and CTC tensor loads into WeNet's own classes with
`strict=True`. Dolphin's pip package (which needs funasr and modelscope) isn't used; it runs the
"streaming" model in full context anyway. The script checks each checkpoint's sha256 against the Dolphin
package's model registry.

## Setup

The bench's `venv-206` (Python 3.14, torch 2.11.0+cpu, torchaudio 2.11, onnx 1.22.0, onnxruntime 1.28.0,
numpy, pyyaml, kaldi-native-fbank) has everything. WeNet (Apache-2.0) is a clone at a pinned commit, not a
pip install. The script imports it without running `wenet/__init__.py`, which loads WeNet's whole CLI, and
stubs the one openai-whisper import it doesn't need.

    git clone https://github.com/wenet-e2e/wenet $WORK/wenet
    git -C $WORK/wenet checkout be6ad97fdb512589df113042f7ff3a29d392fb38

## Run

    PY=$WORK/venv-206/bin/python; X=tools/asr-bench/dolphin_206/export.py; M=$WORK/models; W="--wenet $WORK/wenet"
    BASE=$M/dolphin-cn-dialect-base-streaming-src; SMALL=$M/dolphin-cn-dialect-small-src
    $PY $X export $W --src $BASE --out $M/dolphin-cn-base-streaming-640ms --streaming
    $PY $X export $W --src $BASE --out $M/dolphin-cn-base
    $PY $X export $W --src $SMALL --out $M/dolphin-cn-small
    $PY tools/asr-bench/int8_206.py $M/dolphin-cn-base-streaming-640ms $M/dolphin-cn-base-int8-streaming-640ms
    $PY tools/asr-bench/int8_206.py $M/dolphin-cn-base $M/dolphin-cn-base-int8
    $PY tools/asr-bench/int8_206.py $M/dolphin-cn-small $M/dolphin-cn-small-int8
    CLIPS=$(ls $WORK/raw/aishell1/test/*.wav | head -8)
    $PY $X parity $W --src $BASE --model $M/dolphin-cn-base-streaming-640ms $CLIPS   # and each other dir

Each output directory holds `model.onnx` and `tokens.txt`. `export` ends with a self-check of ONNX
Runtime against PyTorch on random features. `parity` prints, per clip, five texts:

- `torch`: WeNet in PyTorch, CTC greedy.
- `onnx`: the export, driven the way sherpa-onnx drives it.
- `onnx+knf`: the export on sherpa-onnx's features.
- `torch full` (streaming only): full context.
- `wenet sim` (streaming only): WeNet's own chunk-by-chunk path.

## What the export does

- **Streaming chunk: 16 frames (640 ms), 16 chunks of left context (10.24 s).** These are arguments
  (`--chunk-size`, `--left-chunks`), and the bench and app must pass the same values to
  `OnlineWenetCtcModelConfig`. The file has fixed shapes, so a mismatch fails loudly. 16 is WeNet's and
  sherpa-onnx's usual chunk and inside the 1–25 frames the model was trained on. Training never limited the
  left context, so the cache is generous: utterances up to 10 s see all of it.
- **E-Branchformer streaming, three changes from sherpa-onnx's script:**
  1. WeNet's `forward_chunk` zero-pads the merge module's causal conv every chunk, where training let it see
     the frames before. The export keeps a cache for that conv, so a chunked decode matches WeNet's
     chunk-masked full-utterance decode (`torch` in parity).
  2. sherpa-onnx's conv cache is `(blocks, 1, output_size, cnn_module_kernel - 1)`. The two conv caches per
     block (cgMLP 1024 × 30, merge 1024 × 30) are packed into it, and the metadata's `cnn_module_kernel` is
     121.
  3. sherpa-onnx starts `offset` at the cache size. The graph subtracts it, so frame t keeps positional
     encoding t (WeNet's relative attention has no rel_shift, so positions act as absolute).
- **Metadata** (what sherpa-onnx reads):
  - Both kinds: `model_type=wenet_ctc`, `vocab_size`, `subsampling_factor`.
  - Streaming also: `head`, `num_blocks`, `output_size`, `cnn_module_kernel`, `right_context`, plus
    `chunk_size` and `left_chunks` for reference.
- **Inputs and outputs:**
  - Streaming: `x, offset, required_cache_size, attn_cache, conv_cache, attn_mask` →
    `log_probs, next_att_cache, next_conv_cache`.
  - Full context: `x, x_lens` → `log_probs, log_probs_lens` (int64).
  - Global CMVN is inside the graph.
- **Tokens:** `units.txt` is already sherpa-onnx's `symbol id` format, with `<blank>` 0. Its English BPE
  pieces start with `▁`, which sherpa-onnx turns into a space.
- **Features** differ slightly between WeNet and sherpa-onnx; parity's `onnx+knf` line measures the effect.
  Both use Kaldi fbank, 80 bins, 25/10 ms, int16-scale samples. WeNet (torchaudio) uses `snip_edges` on and
  an 8000 Hz top mel edge. sherpa-onnx uses `snip_edges` off and 7600 Hz (`high_freq -400`). sherpa-onnx's
  offline WeNet recognizer also forces dither 1 (one int16 step of noise).
