"""Convert Moondream's Parakeet Redux (ternary Parakeet v3) to sherpa-onnx files (#114).

    python redux.py --work DIR      (in the NeMo environment of tools/parakeet-ultra/setup.sh)
    python quant4.py DIR/out/fp32/encoder.onnx DIR/out-q4/encoder.onnx --block 128 --no-bf16 --keep pre_encode/out

Parakeet Redux (https://huggingface.co/moondream/parakeet-redux, CC-BY-4.0) is parakeet-tdt-0.6b-v3 with
every encoder linear layer (24 × 11, the pointwise convolutions included) ternary: w = s·(c - 1), c in
{0, 1, 2}, one fp16 scale s per row and group of 128 inputs. Moondream stores it in its own packing for its
closed Photon runtime (`ternary.json`, format `thrush-ternary-v2`): five base-3 digits per byte, least
significant first, row-major, rows padded to ceil(in/5) bytes. Everything else is fp16/fp32 tensors under
transformers' ParakeetForTDT names.

This decodes the packing exactly into fp32 (s·(c - 1) is exact), then follows
tools/parakeet-ultra/convert.py's recipe: NVIDIA's v3 `.nemo` gives the graph, preprocessor and tokenizer,
every learned weight is replaced through the same strict 1:1 name mapping (`load_hf_state_into`; Photon's
`vad_head.*` has no place and is left out), NeMo exports encoder, decoder and joiner, and ONNX Runtime
quantizes decoder and joiner to QInt8 as for Ultra.

Then `quant4.py` stores the ternary layers losslessly as 4-bit MatMulNBits in blocks of 128 (q = c + 7,
the same scales; `--no-bf16` keeps them fp32, so the file is exact; Arm's KleidiAI kernels round them to
bf16 at load, 2^-9 relative) or as 2-bit (`--bits 2`, q = c + 1). The subsampling's output layer isn't
ternary in Redux; `--keep pre_encode/out` leaves it fp32.

Inputs are pinned by revision and sha256; downloads send the User-Agent marmalade-research-bot.
"""

import argparse
import importlib.util
import json
import shutil
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("ultra_convert", HERE.parent / "parakeet-ultra" / "convert.py")
U = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(U)

REPO = "moondream/parakeet-redux"
REVISION = "2bf128600aac4b16946f7ed8372e56117fe5e23b"
FILES = {
    "model.safetensors": "78ec25733ee0d0c1586d1346fc86db9d0c2e436e3a8ab1d32a82d1bb8f848d21",
    "ternary.json": "1221c6d3ce901ffe09c089da758a8db8b76189f80cff41c5afc244fc61e2051d",
}
USER_AGENT = "marmalade-research-bot"


def fetch(name: str, dest_dir: Path) -> Path:
    dest, expected = dest_dir / name, FILES[name]
    if not (dest.is_file() and U.sha256(dest) == expected):
        url = f"https://huggingface.co/{REPO}/resolve/{REVISION}/{name}"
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


def unpack_ternary(qweight, scales, in_features: int, group: int):
    """[out, ceil(in/5)] uint8 base-3 codes and [out, in/group] scales → [out, in] fp32 weights."""
    import numpy as np

    digits = np.stack([(qweight.astype(np.int16) // 3 ** i) % 3 for i in range(5)], axis=-1)
    codes = digits.reshape(qweight.shape[0], -1)[:, :in_features]
    if (qweight.astype(np.int16) >= 3 ** 5).any():
        raise SystemExit("byte out of range for five base-3 digits")
    return (codes.astype(np.float32) - 1) * np.repeat(scales.astype(np.float32), group, axis=1)


def hf_state(inputs: Path) -> tuple[dict, dict]:
    """Redux as a transformers ParakeetForTDT state dict (torch, ternary layers decoded), and a report."""
    import numpy as np
    import torch
    from safetensors.numpy import load_file

    raw = load_file(str(fetch("model.safetensors", inputs)))
    spec = json.loads(fetch("ternary.json", inputs).read_text())
    if spec["format"] != "thrush-ternary-v2" or spec["packing"]["elements_per_byte"] != 5:
        raise SystemExit(f"unknown packing {spec['format']}")
    state, zeros = {}, []
    for mod in spec["quantized_modules"]:
        name, k, n, group = mod["name"], mod["in_features"], mod["out_features"], mod["group_size"]
        w = unpack_ternary(raw.pop(f"{name}.qweight"), raw.pop(f"{name}.scales"), k, group)
        if w.shape != (n, k):
            raise SystemExit(f"{name}: {w.shape} != {(n, k)}")
        zeros.append(abs(float((w == 0).mean()) - mod["zero_fraction"]))
        state[f"{name}.weight"] = torch.from_numpy(w[:, :, None] if mod["as_conv1d"] else w)
    for key, value in raw.items():
        state[key] = torch.from_numpy(np.array(value))  # (ascontiguousarray makes 0-d arrays 1-d)
    report = {"ternary_modules": len(spec["quantized_modules"]),
              # checks the decoding: each layer's share of zero weights against ternary.json's
              "zero_fraction_max_diff": max(zeros),
              "dtypes": sorted({str(t.dtype) for t in state.values()})}
    return state, report


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True, help="scratch directory (inputs, ~4 GB of outputs)")
    args = ap.parse_args()
    work = args.work.resolve()
    inputs, out, export = work / "inputs", work / "out", work / "export"
    fp32 = out / "fp32"
    shutil.rmtree(export, ignore_errors=True)
    for d in (inputs, out, fp32, export):
        d.mkdir(parents=True, exist_ok=True)

    state, report = hf_state(inputs)
    v3_path = U.fetch(U.V3_REPO, U.V3_REVISION, "parakeet-tdt-0.6b-v3.nemo", U.V3_NEMO_SHA256, inputs)

    import nemo.collections.asr as nemo_asr
    import torch
    from onnxruntime.quantization import QuantType, quantize_dynamic

    torch.set_grad_enabled(False)
    model = nemo_asr.models.ASRModel.restore_from(restore_path=str(v3_path), map_location="cpu")
    model.eval()
    report = {"source": f"https://huggingface.co/{REPO}/tree/{REVISION}", **report,
              **U.load_hf_state_into(model, state)}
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
        "model_author": "Moondream (ternary, from NVIDIA NeMo parakeet-tdt-0.6b-v3)",
        # sherpa-onnx treats a NeMo transducer as TDT only when "tdt" is in this URL
        "url": f"https://huggingface.co/{U.V3_REPO}",
        "source": report["source"],
        "comment": "Only the transducer branch is exported. Converted by marmalade-stt-android "
                   "tools/quant4/redux.py",
        "feat_dim": 128,
    }
    for m in ("decoder", "joiner"):
        quantize_dynamic(model_input=str(export / f"{m}.onnx"), model_output=str(out / f"{m}.int8.onnx"),
                         weight_type=QuantType.QInt8)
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
