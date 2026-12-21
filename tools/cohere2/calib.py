"""Per-layer input statistics of a Cohere Transcribe 2 encoder for quant4.py's `--imatrix` (#230).

    python tools/cohere2/calib.py ENCODER_FP32.onnx WAVS.txt OUT.npz [--threads 8]

tools/quant4/calib.py's counterpart for our Cohere export: it runs the fp32 encoder (`export_onnx.py`'s, whose
pointwise convolutions are MatMuls already) over the calibration audio listed in WAVS.txt (16 kHz mono WAVs,
16-bit or float, one path per line), on the features the app computes (`asrbench.cohere2.features`, the `cohere`
front-end), and stores, for every MatMul with a 2-D weight initializer, the mean square of each input channel
over all rows: how much each weight row matters. `quant4.py --imatrix OUT.npz` then weights each block's squared
error by it.

The calibration audio must not overlap the test sets: `calib_list.py` picks FLEURS test clips that no harness
manifest uses, nor any clip with the same sentence.

Build time only (onnx, onnxruntime 1.28.0, numpy, kaldi-native-fbank).
"""

import argparse
import os
import struct
import sys
from pathlib import Path

import numpy as np

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")

import onnx  # noqa: E402
import onnxruntime as ort  # noqa: E402
from onnx import helper  # noqa: E402

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "asr-bench"))
from asrbench import cohere2 as C  # noqa: E402


def read_wav(path: str) -> np.ndarray:
    """A 16 kHz mono WAV (PCM 16-bit or IEEE float 32-bit, FLEURS's) as float32 samples."""
    b = Path(path).read_bytes()
    assert b[:4] == b"RIFF" and b[8:12] == b"WAVE", path
    pos, fmt, data = 12, None, None
    while pos + 8 <= len(b):
        cid, size = b[pos:pos + 4], struct.unpack("<I", b[pos + 4:pos + 8])[0]
        if cid == b"fmt ":
            fmt = struct.unpack("<HHIIHH", b[pos + 8:pos + 24])
        elif cid == b"data":
            data = b[pos + 8:pos + 8 + size]
        pos += 8 + size + (size & 1)
    tag, channels, rate, _, _, bits = fmt
    if tag == 0xFFFE:  # WAVE_FORMAT_EXTENSIBLE: the sub-format's first two bytes are the tag
        tag = struct.unpack("<H", b[b.index(b"fmt ") + 32:b.index(b"fmt ") + 34])[0]
    assert rate == C.SAMPLE_RATE and channels == 1, path
    if tag == 3 and bits == 32:
        return np.frombuffer(data, "<f4").astype(np.float32)
    assert tag == 1 and bits == 16, (path, tag, bits)
    return np.frombuffer(data, "<i2").astype(np.float32) / 32768


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("encoder", type=Path)
    ap.add_argument("wavs", type=Path)
    ap.add_argument("out", type=Path)
    ap.add_argument("--threads", type=int, default=8)
    args = ap.parse_args()

    m = onnx.load(str(args.encoder))
    inits = {i.name: i for i in m.graph.initializer}
    layers = {n.name: n.input[0] for n in m.graph.node
              if n.op_type == "MatMul" and n.input[1] in inits and len(inits[n.input[1]].dims) == 2}
    for name in sorted(set(layers.values())):
        m.graph.output.append(helper.make_tensor_value_info(name, onnx.TensorProto.FLOAT, None))
    tmp = args.out.with_suffix(".calib.onnx")
    Path(str(tmp) + ".data").unlink(missing_ok=True)  # onnx appends to an existing data file
    onnx.save(m, str(tmp), save_as_external_data=True, location=tmp.name + ".data")
    del m, inits
    so = ort.SessionOptions()
    so.intra_op_num_threads = args.threads
    sess = ort.InferenceSession(str(tmp), so, providers=["CPUExecutionProvider"])
    outs = [o.name for o in sess.get_outputs()]
    feat_in = sess.get_inputs()[0].name  # mel [1, 128, T]
    sums: dict[str, np.ndarray] = {}
    rows: dict[str, int] = {}
    paths = [p for p in args.wavs.read_text().split() if p]
    for i, p in enumerate(paths):
        feats = C.features(read_wav(p))
        res = dict(zip(outs, sess.run(None, {feat_in: np.ascontiguousarray(feats.T[None])})))
        for name in set(layers.values()):
            x = res[name].reshape(-1, res[name].shape[-1]).astype(np.float64)
            sums[name] = sums.get(name, 0) + (x * x).sum(0)
            rows[name] = rows.get(name, 0) + x.shape[0]
        print(f"{i + 1}/{len(paths)} {p}", flush=True)
    np.savez(args.out, **{layer: (sums[inp] / rows[inp]).astype(np.float32) for layer, inp in layers.items()})
    tmp.unlink()
    Path(str(tmp) + ".data").unlink()
    print(f"{len(layers)} layers, {min(rows.values())}–{max(rows.values())} rows per input → {args.out}")


if __name__ == "__main__":
    main()
