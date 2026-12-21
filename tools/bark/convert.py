"""Convert Conway Research's Underdog Bark 3.0 models to int8 sherpa-onnx files for the asr-bench harness (#107).

    python convert.py --work DIR [--model pro|plus|base|clean]

Bark 3.0 (https://huggingface.co/ConwayResearch, CC-BY-4.0) is Parakeet Ultra post-trained for English
by Conway Research: parakeet-tdt-0.6b-v3's architecture and tokenizer with new weights, like Ultra.

- `pro` (Underdog-Bark-3.0-Pro): a transformers `ParakeetForTDT` checkpoint, bf16, 1.25 GB.
- `plus` and `base` (Underdog-Bark-3.0-Plus, Underdog-Bark-3.0): `model.bark`, Conway's own entropy-coded
  low-bit format (180 / 163 MB). `clean` (Underdog-Bark-3.0-Clean, #110): Plus post-trained to drop fillers,
  false starts and repeats, the same format (179 MB, `bark-levels-v3`, with its own loader). Their `bark_loader.py` decodes it exactly into the same transformers
  state dict; it is downloaded pinned by sha256 and imported from the scratch directory (CC-BY-4.0, not
  copied into this repo), and needs `constriction` (MIT OR Apache-2.0 OR BSL-1.0; `--pylib DIR` adds a directory
  holding it to the import path).

From there it is tools/parakeet-ultra/convert.py's recipe: NVIDIA's v3 `.nemo` gives the graph,
preprocessor and tokenizer; every learned weight is replaced through the same strict 1:1 name mapping
(`load_hf_state_into`); NeMo's `.export()` writes encoder, decoder and joiner; ONNX Runtime quantizes
them to int8 (encoder QUInt8, decoder QInt8) except that the joiner is QInt8 **per channel**, as #102
found necessary for a TDT joiner (tools/transcribepsy/export.py). The bf16 and decoded weights are cast
to fp32 exactly.

Inputs are pinned by revision and checked by sha256; downloads send the User-Agent marmalade-research-bot.
Nothing here is uploaded anywhere.
"""

import argparse
import importlib.util
import json
import shutil
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("ultra_convert", HERE.parent / "parakeet-ultra" / "convert.py")
U = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(U)

# id -> (repo, revision, weights file, sha256)
MODELS = {
    "pro": ("ConwayResearch/Underdog-Bark-3.0-Pro", "4b5c51e04aa8d16dda9ecdff71bc29f7360149e4",
            "model.safetensors", "6f84b33e63ebd1851e910e8b2fe299d29f5e0efc6f57e84d92d2f79af464e0e5"),
    "plus": ("ConwayResearch/Underdog-Bark-3.0-Plus", "d4fab2f8b95681e5ad3cfb4e8c5f4e0c009b3deb",
             "model.bark", "fdd9f1052e4fdead07d71e8cd2138813eb0c209fd6ff8b1b6f47737e1e501857"),
    "base": ("ConwayResearch/Underdog-Bark-3.0", "85db2ad18ab41e534a222ee253c29191d77ed919",
             "model.bark", "c18de9418d73cbeb80b8c1287b392d480a56e191ef4a81d1baaa1b02e66d92ed"),
    "clean": ("ConwayResearch/Underdog-Bark-3.0-Clean", "6d34ed8639b2b9a33e764acf06748519bbb950cf",
              "model.bark", "b67ca90d94b79a36af4616f1cb3f241884925de7aa9f3e673a8d5c6c4cfd3436"),
}
# Each .bark repo's bark_loader.py: plus and base share one file; clean's also reads bark-levels-v3.
BARK_LOADER_SHA256 = {
    "plus": "e86b7f130bec1a8fa14dd315cfce95785b890dbd30000f6ceb2597fdd4312b02",
    "base": "e86b7f130bec1a8fa14dd315cfce95785b890dbd30000f6ceb2597fdd4312b02",
    "clean": "97ee639ccfc9359a2ea8d9e9d253a630149932e9da629ce0d1363b9b44ec21ba",
}
USER_AGENT = "marmalade-research-bot"


def fetch(repo: str, revision: str, name: str, expected: str, dest_dir: Path) -> Path:
    dest = dest_dir / name
    if not (dest.is_file() and U.sha256(dest) == expected):
        import urllib.request

        url = f"https://huggingface.co/{repo}/resolve/{revision}/{name}"
        print(f"fetch {url}", flush=True)
        part = dest.with_name(name + ".part")
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(req) as r, part.open("wb") as w:
            shutil.copyfileobj(r, w, 1 << 20)
        got = U.sha256(part)
        if got != expected:
            part.unlink()
            raise SystemExit(f"sha256 mismatch for {name}: {got}")
        part.rename(dest)
    return dest


def hf_state(model_id: str, inputs: Path) -> dict:
    """The checkpoint as a transformers ParakeetForTDT state dict of torch tensors."""
    import torch

    repo, revision, name, digest = MODELS[model_id]
    inputs = inputs / model_id  # the .bark repos all name theirs model.bark
    inputs.mkdir(exist_ok=True)
    path = fetch(repo, revision, name, digest, inputs)
    if name.endswith(".safetensors"):
        from safetensors.torch import load_file

        return load_file(str(path))
    fetch(repo, revision, "bark_loader.py", BARK_LOADER_SHA256[model_id], inputs)
    sys.path.insert(0, str(inputs))
    import bark_loader

    sd, _ = bark_loader.load_state_dict(str(path), as_numpy=True)
    return {k: torch.from_numpy(v) for k, v in sd.items()}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True, help="scratch directory (inputs, ~3 GB of outputs)")
    ap.add_argument("--model", choices=list(MODELS), default="pro")
    ap.add_argument("--pylib", type=Path, help="extra import path (for constriction)")
    args = ap.parse_args()
    if args.pylib:
        sys.path.append(str(args.pylib.resolve()))
    repo, revision, _, _ = MODELS[args.model]
    work = args.work.resolve()
    inputs, out, export = work / "inputs", work / f"out-{args.model}", work / "export"
    fp32 = out / "fp32"
    shutil.rmtree(export, ignore_errors=True)
    for d in (inputs, out, fp32, export):
        d.mkdir(parents=True, exist_ok=True)

    state = hf_state(args.model, inputs)
    v3_path = U.fetch(U.V3_REPO, U.V3_REVISION, "parakeet-tdt-0.6b-v3.nemo", U.V3_NEMO_SHA256, inputs)

    import nemo.collections.asr as nemo_asr
    import torch
    from onnxruntime.quantization import QuantType, quantize_dynamic

    torch.set_grad_enabled(False)
    model = nemo_asr.models.ASRModel.restore_from(restore_path=str(v3_path), map_location="cpu")
    model.eval()
    report = {"source": f"https://huggingface.co/{repo}/tree/{revision}",
              "dtypes": sorted({str(t.dtype) for t in state.values()}), **U.load_hf_state_into(model, state)}
    del state
    print(json.dumps(report, indent=1), flush=True)

    tokens = "".join(f"{s} {i}\n" for i, s in enumerate(model.joint.vocabulary))
    tokens += f"<blk> {len(model.joint.vocabulary)}\n"
    model.encoder.export(str(export / "encoder.onnx"))
    model.decoder.export(str(export / "decoder.onnx"))
    model.joint.export(str(export / "joiner.onnx"))

    normalize = model.cfg.preprocessor.normalize
    meta = {
        "vocab_size": model.decoder.vocab_size,
        "normalize_type": "" if normalize == "NA" else normalize,
        "pred_rnn_layers": model.decoder.pred_rnn_layers,
        "pred_hidden": model.decoder.pred_hidden,
        "subsampling_factor": 8,
        "model_type": "EncDecRNNTBPEModel",
        "version": "2",
        "model_author": "Conway Research (post-trained from Moondream Parakeet Ultra and NVIDIA NeMo "
                        "parakeet-tdt-0.6b-v3)",
        # sherpa-onnx treats a NeMo transducer as TDT only when "tdt" is in this URL
        "url": f"https://huggingface.co/{U.V3_REPO}",
        "source": report["source"],
        "comment": "Only the transducer branch is exported. Converted by marmalade-stt-android "
                   "tools/bark/convert.py",
        "feat_dim": 128,
    }
    for m in ("encoder", "decoder", "joiner"):
        quantize_dynamic(model_input=str(export / f"{m}.onnx"), model_output=str(out / f"{m}.int8.onnx"),
                         weight_type=QuantType.QUInt8 if m == "encoder" else QuantType.QInt8,
                         per_channel=m == "joiner")
    U.add_meta_data(out / "encoder.int8.onnx", out / "encoder.int8.onnx", meta, external=False)
    U.add_meta_data(export / "encoder.onnx", fp32 / "encoder.onnx", meta, external=True)
    for name in ("decoder.onnx", "joiner.onnx"):
        shutil.copy(export / name, fp32 / name)
    for d in (out, fp32):
        (d / "tokens.txt").write_text(tokens, encoding="utf-8")
    shutil.rmtree(export)
    (out / "conversion-report.json").write_text(json.dumps(report, indent=1))
    files = sorted(p for p in out.rglob("*") if p.is_file() and p.name != "SHA256SUMS")
    sums = [f"{U.sha256(p)}  {p.relative_to(out)}  {p.stat().st_size}" for p in files]
    (out / "SHA256SUMS").write_text("\n".join(sums) + "\n")
    print("\n".join(sums))


if __name__ == "__main__":
    main()
