"""Export NVIDIA's Canary 1B v2 to sherpa-onnx Canary files (encoder + decoder + tokens) for asr-bench (#109).

    python export.py --work DIR

Canary 1B v2 (https://huggingface.co/nvidia/canary-1b-v2, CC-BY-4.0) is an attention encoder-decoder:
a 32-layer, 1024-dim FastConformer encoder and an 8-layer Transformer decoder over a 16,384-piece
SentencePiece vocabulary, with the same canary2 prompt as Canary 180M Flash. k2-fsa publishes no export
of it, so this follows sherpa-onnx's `scripts/nemo/canary/export_onnx_180m_flash.py` (Apache-2.0,
Copyright 2025 Xiaomi Corp., Fangjun Kuang), which made the 180M files the app ships, with these changes:

- The decoder takes one cached-state tensor per decoder layer plus two (the embedding output and the
  final layer norm): 10 here, 6 for 180M. The count comes from the model and goes into the
  `num_decoder_layers` metadata sherpa-onnx reads (default 6).
- NeMo 2.7's TransformerDecoder returns (mems, cross-attention scores); the 180M script predates that.
- The fp32 encoder is ~3.4 GB, past ONNX's 2 GB protobuf limit, so it is saved with its weights in
  `encoder.onnx.data` beside it. sherpa-onnx opens models by path, so the fp32 files load as they are.
- Each fp32 export is checked against PyTorch (encoder on random features, decoder logits after the
  prompt) before quantizing (`parity` in the report).
- NeMo's canary2 prompt formatter puts a "▁" token before <|startofcontext|> for this tokenizer (none for
  180M's). It goes into the `prompt_prefix` metadata, which the app's sherpa-onnx patch 0009
  (third_party/patches/sherpa-onnx/0009-canary-nemo-decoder-positions.patch) reads; upstream ignores the key.

Quantization: k2-fsa's 180M recipe is `quantize_dynamic` with QUInt8 weights for both files, per tensor
(`out/`). `--per-channel` also writes `out-pc/` with QInt8 per-channel weights, the fix #102 needed for
TranscribePsy's joiner, to check whether that matters here. `--matmul-only` writes `out-mm/`: the
encoder quantized on its MatMul nodes only (its Conv layers stay fp32, 1.16 GB instead of 857 MB),
the decoder as in `out/`. #109 found the int8 loss is in the encoder, and that this recovers most of it.

sherpa-onnx v1.13.8 (the app's version) maps only en/es/de/fr to language tokens; every other language
silently decodes as English. The app's patch 0008 (third_party/patches/sherpa-onnx/), upstream sherpa-onnx
PR #3962, fixes that, so the other 21 languages get their own token.

Inputs are pinned by revision and checked by sha256. Nothing here is uploaded anywhere.
"""

import argparse
import hashlib
import json
import shutil
import urllib.request
from pathlib import Path

REPO, REVISION = "nvidia/canary-1b-v2", "d455706339a6b32e1aa40f82c713a482a0c938e2"
NEMO_FILE = ("canary-1b-v2.nemo", "ae5ef1bf06812a95a1594a8f5f0ee9c51f35418e5ba96939fa6b98ab00431094")
USER_AGENT = "marmalade-research-bot"


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def fetch(name: str, expected: str, dest_dir: Path) -> Path:
    dest = dest_dir / name
    if not (dest.is_file() and sha256(dest) == expected):
        url = f"https://huggingface.co/{REPO}/resolve/{REVISION}/{name}"
        print(f"fetch {url}", flush=True)
        part = dest.with_name(name + ".part")
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(req) as r, part.open("wb") as w:
            shutil.copyfileobj(r, w, 1 << 20)
        got = sha256(part)
        if got != expected:
            part.unlink()
            raise SystemExit(f"sha256 mismatch for {name}: {got}")
        part.rename(dest)
    return dest


def patch_attention_mask() -> None:
    """k2-fsa's fixed_form_attention_mask: torch.tril on int64, not bool (no Trilu kernel for bool in ORT)."""
    import nemo.collections.common.parts as parts
    import torch
    from nemo.collections.common.parts import NEG_INF

    def fixed_form_attention_mask(input_mask, diagonal=None):
        if input_mask is None:
            return None
        attn_shape = (1, input_mask.shape[1], input_mask.shape[1])
        attn_mask = input_mask.to(dtype=bool).unsqueeze(1)
        if diagonal is not None:
            future_mask = torch.tril(torch.ones(attn_shape, dtype=torch.int64, device=input_mask.device),
                                     diagonal).bool()
            attn_mask = attn_mask & future_mask
        attention_mask = (1 - attn_mask.to(torch.float)) * NEG_INF
        return attention_mask.unsqueeze(1)

    # Before the model modules import it by name.
    parts.form_attention_mask = fixed_form_attention_mask


def wrappers(model):
    import torch

    class EncoderWrapper(torch.nn.Module):
        def __init__(self):
            super().__init__()
            self.encoder = model.encoder
            self.encoder_decoder_proj = model.encoder_decoder_proj

        def forward(self, x, x_len):
            """x: (N, T, C) features. Returns enc_states (N, T', D), enc_len (N,), enc_mask (N, T')."""
            encoded, encoded_len = self.encoder(audio_signal=x.permute(0, 2, 1), length=x_len)
            enc_states = self.encoder_decoder_proj(encoded.permute(0, 2, 1))
            mask = torch.arange(enc_states.shape[1]).expand(x.shape[0], -1) < encoded_len.unsqueeze(1)
            return enc_states, encoded_len, mask

    class DecoderWrapper(torch.nn.Module):
        def __init__(self):
            super().__init__()
            self.decoder = model.transf_decoder
            self.log_softmax = model.log_softmax
            self.log_softmax.mlp.log_softmax = False  # greedy only: argmax of logits

        def forward(self, decoder_input_ids, *rest):
            """decoder_input_ids: (1, 2) int32, [token, position] as sherpa-onnx feeds it;
            rest: the cached states (1, n, D) per layer, then enc_states (1, T, D) and enc_mask (1, T)."""
            *mems, enc_states, enc_mask = rest
            pos = decoder_input_ids[0][-1].item()
            ids = decoder_input_ids[:, :-1]
            hidden = self.decoder.embedding.forward(ids, start_pos=pos)
            out = self.decoder.decoder.forward(hidden, torch.ones_like(ids).float(), enc_states, enc_mask,
                                               list(mems), return_mems=True)
            new_mems = out[0] if isinstance(out, tuple) else out
            logits = self.log_softmax(hidden_states=new_mems[-1][:, -1:])
            return (logits, *new_mems)

    return EncoderWrapper().eval(), DecoderWrapper().eval()


def num_mems(model) -> int:
    d = model.transf_decoder.decoder
    return 1 + len(d.layers) + (d.final_layer_norm is not None)


def export(model, out: Path, n_mems: int, hidden: int) -> None:
    import onnx
    import torch

    enc, dec = wrappers(model)
    x = torch.rand(1, 1000, 128)
    tmp = out / "enc-tmp"
    tmp.mkdir()
    torch.onnx.export(
        enc, (x, torch.tensor([1000])), str(tmp / "encoder.onnx"), dynamo=False, opset_version=17,
        input_names=["x", "x_len"], output_names=["enc_states", "enc_len", "enc_mask"],
        dynamic_axes={"x": {0: "N", 1: "T"}, "x_len": {0: "N"}, "enc_states": {0: "N", 1: "T"},
                      "enc_len": {0: "N"}, "enc_mask": {0: "N", 1: "T"}},
    )
    # The legacy exporter writes one file per tensor past 2 GB; gather them into one.
    m = onnx.load(str(tmp / "encoder.onnx"))
    onnx.save(m, str(out / "encoder.onnx"), save_as_external_data=True, all_tensors_to_one_file=True,
              location="encoder.onnx.data", size_threshold=1024)
    shutil.rmtree(tmp)

    mems = [torch.zeros(1, 10, hidden) for _ in range(n_mems)]
    names = [f"decoder_mems_list_{i}" for i in range(n_mems)]
    # decoder_input_ids is always (1, 2); the cached states grow by one row per step.
    n, t = torch.export.Dim("num_tokens"), torch.export.Dim("T")
    torch.onnx.export(
        dec, (torch.tensor([[1, 10]], dtype=torch.int32), *mems, torch.zeros(1, 100, hidden),
              torch.ones(1, 100).bool()),
        str(out / "decoder.onnx"), dynamo=True, opset_version=18, external_data=False,
        input_names=["decoder_input_ids", *names, "enc_states", "enc_mask"],
        output_names=["logits", *[f"next_decoder_mem_list_{i}" for i in range(n_mems)]],
        dynamic_shapes={"decoder_input_ids": None, "rest": (*({1: n} for _ in names), {1: t}, {1: t})},
    )
    # The dynamo exporter stores each node's Python stack trace (this script's path and line numbers) in
    # its metadata; drop it, so the files' hashes don't change when the script moves or is edited.
    m = onnx.load(str(out / "decoder.onnx"))
    for node in [*m.graph.node, *(x for f in m.functions for x in f.node)]:
        del node.metadata_props[:]
    onnx.save(m, str(out / "decoder.onnx"))


def parity(model, out: Path, n_mems: int, hidden: int, vocab: list[str]) -> dict:
    """Largest |ONNX − PyTorch| of the encoder states on 8 s of random features, and of the decoder
    logits after the German prompt fed one token at a time, sherpa-onnx's way."""
    import numpy as np
    import onnxruntime as ort
    import torch

    torch.manual_seed(109)
    x = torch.randn(1, 800, 128)
    enc, dec = wrappers(model)
    ref_states, _, ref_mask = enc(x, torch.tensor([800]))
    es = ort.InferenceSession(str(out / "encoder.onnx"), providers=["CPUExecutionProvider"])
    got_states, _, got_mask = es.run(None, {"x": x.numpy(), "x_len": np.array([800])})
    report = {"encoder": float(np.abs(got_states - ref_states.numpy()).max())}

    ds = ort.InferenceSession(str(out / "decoder.onnx"), providers=["CPUExecutionProvider"])
    ids = [vocab.index(p) for p in ("<|startofcontext|>", "<|startoftranscript|>", "<|emo:undefined|>", "<|de|>",
                                    "<|de|>", "<|pnc|>", "<|noitn|>", "<|notimestamp|>", "<|nodiarize|>")]
    t_mems = [torch.zeros(1, 0, hidden) for _ in range(n_mems)]
    o_mems = [m.numpy() for m in t_mems]
    worst = 0.0
    for pos, tok in enumerate(ids):
        t_inp = torch.tensor([[tok, pos]], dtype=torch.int32)
        t_logits, *t_mems = dec(t_inp, *t_mems, ref_states, ref_mask)
        o_logits, *o_mems = ds.run(None, {"decoder_input_ids": t_inp.numpy(),
                                          **{f"decoder_mems_list_{i}": m for i, m in enumerate(o_mems)},
                                          "enc_states": got_states, "enc_mask": got_mask})
        worst = max(worst, float(np.abs(o_logits - t_logits.numpy()).max()))
    report["decoder_logits"] = worst
    report["argmax_agrees"] = int(np.argmax(o_logits)) == int(t_logits.argmax())
    return report


def prompt_prefix(model, vocab: list[str]) -> list[int]:
    """The ids NeMo's own canary2 formatter puts before <|startofcontext|> in a transcription prompt."""
    from nemo.collections.common.prompts.canary2 import Canary2PromptFormatter

    slots = {"source_lang": "de", "target_lang": "de", "pnc": "yes", "itn": "no", "timestamp": "no",
             "diarize": "no", "decodercontext": "", "emotion": "<|emo:undefined|>"}
    ids = Canary2PromptFormatter(model.tokenizer).encode_dialog([{"role": "user", "slots": slots}])["context_ids"]
    ids = [int(i) for i in ids]
    return ids[:ids.index(vocab.index("<|startofcontext|>"))]


def add_meta_data(path: Path, meta: dict) -> None:
    import onnx

    model = onnx.load(str(path), load_external_data=False)  # the fp32 encoder's weights stay where they are
    while len(model.metadata_props):
        model.metadata_props.pop()
    for key, value in meta.items():
        p = model.metadata_props.add()
        p.key, p.value = key, str(value)
    onnx.save(model, str(path))


def write_sums(out: Path) -> None:
    files = sorted(p for p in out.rglob("*") if p.is_file() and p.name != "SHA256SUMS")
    sums = [f"{sha256(p)}  {p.relative_to(out)}  {p.stat().st_size}" for p in files]
    (out / "SHA256SUMS").write_text("\n".join(sums) + "\n")
    print(f"{out}:\n" + "\n".join(sums), flush=True)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True, help="scratch directory (~6.4 GB input, ~6 GB outputs)")
    ap.add_argument("--per-channel", action="store_true", help="also write out-pc/ (QInt8 per channel)")
    ap.add_argument("--matmul-only", action="store_true", help="also write out-mm/ (encoder MatMuls int8, Conv fp32)")
    args = ap.parse_args()
    work = args.work.resolve()
    inputs, fp32, out = work / "inputs", work / "out" / "fp32", work / "out"
    for d in (out, work / "out-pc", work / "out-mm"):  # no files left from a run with other flags
        shutil.rmtree(d, ignore_errors=True)
    for d in (inputs, fp32):
        d.mkdir(parents=True, exist_ok=True)
    nemo_path = fetch(*NEMO_FILE, inputs)

    import torch

    patch_attention_mask()
    from nemo.collections.asr.models import EncDecMultiTaskModel
    from onnxruntime.quantization import QuantType, quantize_dynamic

    torch.set_grad_enabled(False)
    model = EncDecMultiTaskModel.restore_from(restore_path=str(nemo_path), map_location="cpu")
    model.eval()
    pre = model.cfg.preprocessor
    assert (pre.sample_rate, pre.normalize, pre.window_size, pre.window_stride, pre.window, pre.features,
            pre.n_fft) == (16000, "per_feature", 0.025, 0.01, "hann", 128, 512), pre
    assert model.cfg.encoder.subsampling_factor == 8
    assert model.cfg.prompt_format == "canary2", model.cfg.prompt_format
    n_mems, hidden = num_mems(model), int(model.cfg.transf_decoder.config_dict.hidden_size)

    # tokens.txt: each id's SentencePiece piece (▁ marks a word start). k2-fsa's 180M script writes
    # ids_to_text([i]) instead, but under NeMo 2.7 that drops the leading space of 8,879 of these pieces
    # ("▁s" -> "s") and turns <unk> into " ⁇ ".
    vocab = []
    for i in range(model.tokenizer.vocab_size):
        s = model.tokenizer.ids_to_tokens([i])[0]
        if not s or any(c.isspace() for c in s):
            raise SystemExit(f"token {i} has no single-field text: {s!r}")
        vocab.append(s)
    tokens = "".join(f"{s} {i}\n" for i, s in enumerate(vocab))
    langs = sorted(s[2:-2] for s in vocab if len(s) == 6 and s.startswith("<|") and s.endswith("|>")
                   and s[2:-2].isalpha() and s[2:-2].islower())

    export(model, fp32, n_mems, hidden)
    report = {
        "source": f"https://huggingface.co/{REPO}/tree/{REVISION}",
        "parameters": sum(p.numel() for p in model.parameters()),
        "encoder": {"d_model": int(model.cfg.encoder.d_model), "n_layers": int(model.cfg.encoder.n_layers)},
        "decoder_layers": len(model.transf_decoder.decoder.layers), "decoder_states": n_mems,
        "vocab_size": len(vocab), "language_tokens": langs, "prompt_prefix": prompt_prefix(model, vocab),
        "parity": parity(model, fp32, n_mems, hidden, vocab),
    }
    print(json.dumps(report, indent=1), flush=True)
    p = report["parity"]
    if p["encoder"] > 1e-2 or p["decoder_logits"] > 1e-2 or not p["argmax_agrees"]:
        raise SystemExit(f"ONNX differs from PyTorch: {p}")

    meta = {
        "vocab_size": len(vocab), "normalize_type": pre.normalize, "subsampling_factor": 8,
        "model_type": "EncDecMultiTaskModel", "version": "1", "model_author": "NeMo",
        "url": f"https://huggingface.co/{REPO}", "feat_dim": pre.features,
        "num_decoder_layers": n_mems, "decoder_hidden_size": hidden,
        "prompt_prefix": ",".join(map(str, report["prompt_prefix"])),
        "comment": "Exported by marmalade-stt-android tools/canary-1b-v2/export.py",
    }
    add_meta_data(fp32 / "encoder.onnx", meta)
    # (directory, weight type, per channel, the encoder's op types to quantize: None = all)
    variants = [(out, QuantType.QUInt8, False, None)]
    if args.per_channel:
        variants.append((work / "out-pc", QuantType.QInt8, True, None))
    if args.matmul_only:
        variants.append((work / "out-mm", QuantType.QUInt8, False, ["MatMul"]))
    for d, wt, pc, ops in variants:
        d.mkdir(exist_ok=True)
        for m in ("encoder", "decoder"):
            quantize_dynamic(model_input=str(fp32 / f"{m}.onnx"), model_output=str(d / f"{m}.int8.onnx"),
                             weight_type=wt, per_channel=pc, op_types_to_quantize=ops if m == "encoder" else None)
        add_meta_data(d / "encoder.int8.onnx", meta)
        (d / "tokens.txt").write_text(tokens, encoding="utf-8")
    (fp32 / "tokens.txt").write_text(tokens, encoding="utf-8")
    for d, *_ in variants:
        (d / "export-report.json").write_text(json.dumps(report, indent=1))
        write_sums(d)


if __name__ == "__main__":
    main()
