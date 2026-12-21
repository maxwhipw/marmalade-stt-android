"""Export Tether's TranscribePsy-250M-EU to int8 sherpa-onnx files for the asr-bench harness (#102).

    python export.py --work DIR [--model eu-sub]

TranscribePsy-250M-EU (https://huggingface.co/qvac/TranscribePsy-250M-EU, Apache-2.0 on top of NVIDIA's
CC-BY-4.0 parakeet-tdt-0.6b-v3) is a pruned and distilled Parakeet v3: a FastConformer-TDT transducer
with a 640-dim, 24-layer encoder and v3's tokenizer. It ships as a NeMo checkpoint plus
`adapters.safetensors`: six residual bottleneck adapters (x + up(gelu(down(x)))) after encoder layers
3, 7, 11, 15, 19 and 23 that every language but English goes through (Tether's `inference.py`, the
CAFE paper, arXiv 2610.19134). English runs on the bare trunk.

So this writes two encoders with one shared decoder and joiner:

- `out/encoder.int8.onnx`: the adapters folded into the graph, for the 24 other languages.
- `out-en/encoder.int8.onnx`: the bare trunk, for English (Tether's English path).

`--model eu-sub` exports TranscribePsy-250M-EU-sub instead (https://huggingface.co/qvac/TranscribePsy-250M-EU-sub,
same licence and architecture, trained on the eight Multilingual LibriSpeech languages): it has no adapters, so
one encoder serves all eight, in `out-sub/`.

The adapters are attached the way Tether's `attach_adapters` does it (forward hooks on the encoder
layers), and NeMo's `.export()` traces through them. Each fp32 export is checked against PyTorch on
random features before quantizing (`parity` in the report). Quantization follows `convert.py` of
tools/parakeet-ultra (k2-fsa's v3 recipe: encoder QUInt8, decoder QInt8) except for the joiner, which
gets QInt8 **per channel**. With v3's per-tensor joiner this model drops runs of words (LibriSpeech
clean, 30 clips, no VAD: 39.9 % WER against 2.2 % with an fp32 joiner, #102), most likely because the
joiner's TDT duration outputs share one weight scale with the 8193 token outputs. Per channel matches
the fp32 joiner (2.2 %).

Inputs are pinned by revision and checked by sha256. Nothing here is uploaded anywhere.
"""

import argparse
import hashlib
import json
import shutil
import urllib.request
from pathlib import Path

# repo, revision, (.nemo, sha256), (adapters, sha256) or None
MODELS = {
    "eu": ("qvac/TranscribePsy-250M-EU", "49d2b21e72018798a755c0cbe5ebb4fefe2384a1",
           ("TranscribePsy-250M-EU.nemo", "84b06a5807e61cac873a85b5f80a1c29573153266d1c31022f2d0448237f9927"),
           ("adapters.safetensors", "c7023d491655c21028a8b09d84b260e7f92ba5051bf900cbfe0e5facb047598b")),
    "eu-sub": ("qvac/TranscribePsy-250M-EU-sub", "ccf70de9ff9848f5cd5975adda1370ce4addf6f1",
               ("TranscribePsy-250M-EU-sub.nemo", "0acdaf1e1ebf09094400263006d134d33b0ebb871ebb064253cfd3a7c528903c"),
               None),
}
# The teacher. sherpa-onnx treats a NeMo transducer as TDT only when "tdt" is in the `url`
# metadata (offline-transducer-nemo-model.cc), so `url` names it and `source` names TranscribePsy.
V3_URL = "https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3"
ADAPTER_LAYERS = (3, 7, 11, 15, 19, 23)  # Tether's inference.py
USER_AGENT = "marmalade-research-bot"


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def fetch(repo: str, revision: str, name: str, expected: str, dest_dir: Path) -> Path:
    dest = dest_dir / name
    if not (dest.is_file() and sha256(dest) == expected):
        url = f"https://huggingface.co/{repo}/resolve/{revision}/{name}"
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


def attach_adapters(model, path: Path) -> int:
    """Tether's `attach_adapters` (inference.py, Apache-2.0), fp32 on the CPU. Returns the rank."""
    import torch.nn as nn
    from safetensors.torch import load_file

    class Bottleneck(nn.Module):
        def __init__(self, dim: int, rank: int):
            super().__init__()
            self.down = nn.Linear(dim, rank)
            self.act = nn.GELU()
            self.up = nn.Linear(rank, dim)

        def forward(self, x):
            return self.up(self.act(self.down(x)))

    from safetensors import safe_open

    with safe_open(str(path), "pt") as f:
        layers = (f.metadata() or {}).get("encoder_layers")
    if layers is not None and tuple(int(x) for x in layers.split(",")) != ADAPTER_LAYERS:
        raise SystemExit(f"adapters are for encoder layers {layers}, not {ADAPTER_LAYERS}")
    sd = load_file(str(path))
    idxs = sorted({int(k.split(".")[1]) for k in sd})
    rank, dim = sd["adapter.0.down.weight"].shape
    if len(idxs) != len(ADAPTER_LAYERS):
        raise SystemExit(f"{len(idxs)} adapters for {len(ADAPTER_LAYERS)} layers")
    mods = []
    for i, layer in zip(idxs, ADAPTER_LAYERS):
        a = Bottleneck(dim, rank)
        a.load_state_dict({p: sd[f"adapter.{i}.{p}"] for p in ("down.weight", "down.bias", "up.weight", "up.bias")})
        # Frozen: the ONNX tracer folds a hook's module weights in as constants, which it refuses
        # for tensors that require grad.
        a.eval().requires_grad_(False)
        mods.append(a)

        def hook(module, inp, out, a=a):
            x = out[0] if isinstance(out, tuple) else out
            if x.dim() != 3 or x.shape[-1] != a.down.in_features:
                raise SystemExit(f"unexpected encoder layer output {tuple(x.shape)}")
            y = x + a(x)
            return (y,) + tuple(out[1:]) if isinstance(out, tuple) else y

        model.encoder.layers[layer].register_forward_hook(hook)
    model._adapters = mods  # keep them alive
    return int(rank)


def parity(model, onnx_path: Path, feat_dim: int) -> float:
    """Largest |ONNX − PyTorch| of the encoder output on 6 s of random features."""
    import numpy as np
    import onnxruntime as ort
    import torch

    torch.manual_seed(102)
    x = torch.randn(1, feat_dim, 600)
    length = torch.tensor([600])
    ref, _ = model.encoder(audio_signal=x, length=length)
    sess = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])
    names = [i.name for i in sess.get_inputs()]
    got = sess.run(None, dict(zip(names, (x.numpy(), length.numpy()))))[0]
    return float(np.abs(got - ref.numpy()).max())


def add_meta_data(path: Path, meta: dict) -> None:
    import onnx

    model = onnx.load(str(path))
    while len(model.metadata_props):
        model.metadata_props.pop()
    for key, value in meta.items():
        p = model.metadata_props.add()
        p.key, p.value = key, str(value)
    onnx.save(model, str(path))


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True, help="scratch directory (inputs, ~3 GB of outputs)")
    ap.add_argument("--model", choices=list(MODELS), default="eu")
    args = ap.parse_args()
    repo, revision, nemo_file, adapters_file = MODELS[args.model]
    work = args.work.resolve()
    inputs, export = work / "inputs", work / "export"
    # encoder export -> output directory, and what its metadata says it is
    outs = ({"other": work / "out", "en": work / "out-en"} if adapters_file else {"en": work / "out-sub"})
    shutil.rmtree(export, ignore_errors=True)
    for d in (inputs, export, *outs.values(), *(o / "fp32" for o in outs.values())):
        d.mkdir(parents=True, exist_ok=True)

    nemo_path = fetch(repo, revision, *nemo_file, inputs)
    adapters_path = fetch(repo, revision, *adapters_file, inputs) if adapters_file else None

    import nemo.collections.asr as nemo_asr
    import torch
    from onnxruntime.quantization import QuantType, quantize_dynamic

    torch.set_grad_enabled(False)
    model = nemo_asr.models.ASRModel.restore_from(restore_path=str(nemo_path), map_location="cpu")
    model.eval()
    cfg = model.cfg
    feat_dim = int(cfg.preprocessor.features)
    report = {
        "source": f"https://huggingface.co/{repo}/tree/{revision}",
        "parameters": sum(p.numel() for p in model.parameters()),
        "encoder": {"d_model": int(cfg.encoder.d_model), "n_layers": int(cfg.encoder.n_layers),
                    "subsampling_factor": int(cfg.encoder.subsampling_factor)},
        "feat_dim": feat_dim, "normalize": str(cfg.preprocessor.normalize),
        "vocab_size": int(model.decoder.vocab_size),
        "tdt_durations": list(cfg.loss.tdt_kwargs.durations),
    }

    tokens = "".join(f"{s} {i}\n" for i, s in enumerate(model.joint.vocabulary))
    tokens += f"<blk> {len(model.joint.vocabulary)}\n"

    model.encoder.export(str(export / "encoder-en.onnx"))
    report["parity_en"] = parity(model, export / "encoder-en.onnx", feat_dim)
    model.decoder.export(str(export / "decoder.onnx"))
    model.joint.export(str(export / "joiner.onnx"))
    if adapters_path:
        report["adapter_rank"] = attach_adapters(model, adapters_path)
        model.encoder.export(str(export / "encoder-other.onnx"))
        report["parity_other"] = parity(model, export / "encoder-other.onnx", feat_dim)
    print(json.dumps(report, indent=1), flush=True)
    for key in [k for k in report if k.startswith("parity")]:
        if report[key] > 1e-3:
            raise SystemExit(f"{key}: ONNX differs from PyTorch by {report[key]}")

    normalize = cfg.preprocessor.normalize
    comments = {"other": "the language adapters folded in (every language but English)",
                "en": "the bare trunk (English)" if adapters_path else "one encoder for its eight languages"}
    for path, out in outs.items():
        comment = comments[path]
        meta = {
            "vocab_size": model.decoder.vocab_size,
            "normalize_type": "" if normalize == "NA" else normalize,
            "pred_rnn_layers": model.decoder.pred_rnn_layers,
            "pred_hidden": model.decoder.pred_hidden,
            "subsampling_factor": report["encoder"]["subsampling_factor"],
            "model_type": "EncDecRNNTBPEModel",
            "version": "2",
            "model_author": "Tether AI Research (pruned and distilled from NVIDIA NeMo parakeet-tdt-0.6b-v3)",
            "url": V3_URL,
            "source": report["source"],
            "comment": f"Transducer with {comment}. Exported by marmalade-stt-android tools/transcribepsy/export.py",
            "feat_dim": feat_dim,
        }
        enc = export / f"encoder-{path}.onnx"
        quantize_dynamic(model_input=str(enc), model_output=str(out / "encoder.int8.onnx"),
                         weight_type=QuantType.QUInt8)
        add_meta_data(out / "encoder.int8.onnx", meta)
        shutil.copy(enc, out / "fp32" / "encoder.onnx")
        add_meta_data(out / "fp32" / "encoder.onnx", meta)
        for m in ("decoder", "joiner"):
            quantize_dynamic(model_input=str(export / f"{m}.onnx"), model_output=str(out / f"{m}.int8.onnx"),
                             weight_type=QuantType.QInt8, per_channel=m == "joiner")
            shutil.copy(export / f"{m}.onnx", out / "fp32" / f"{m}.onnx")
        for d in (out, out / "fp32"):
            (d / "tokens.txt").write_text(tokens, encoding="utf-8")
        (out / "export-report.json").write_text(json.dumps(report, indent=1))
        files = sorted(p for p in out.rglob("*") if p.is_file() and p.name != "SHA256SUMS")
        sums = [f"{sha256(p)}  {p.relative_to(out)}  {p.stat().st_size}" for p in files]
        (out / "SHA256SUMS").write_text("\n".join(sums) + "\n")
        print(f"{out}:\n" + "\n".join(sums), flush=True)
    shutil.rmtree(export)


if __name__ == "__main__":
    main()
