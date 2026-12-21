"""Per-layer input statistics for quant4.py's `--imatrix` (#114).

    python calib.py ENCODER_FP32.onnx NEMO WAVS.txt OUT.npz    (in the NeMo environment)

Runs the fp32 encoder (with quant4's pointwise-convolution rewrite, so layer names match) over the
calibration audio listed in WAVS.txt (16 kHz mono WAVs, one path per line) and stores, for every linear
layer, the mean square of each input channel over all frames: how much each weight row matters to the
output. quant4.py then weights each block's squared error by it (llama.cpp's "importance matrix").
NEMO is the base model's `.nemo` (parakeet-tdt-0.6b-v3 for Ultra, canary-1b-v2 for Canary): its
preprocessor makes the log-mel features the encoder was trained on.

The calibration audio must not overlap the test sets: #114 used FLEURS test utterances the harness
manifests leave out.
"""

import sys
import wave
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
from onnx import helper

sys.path.insert(0, str(Path(__file__).resolve().parent))
from quant4 import conv_to_matmul  # noqa: E402


def main() -> None:
    src, nemo, wavs, dst = sys.argv[1:5]
    import nemo.collections.asr as nemo_asr
    import torch

    torch.set_grad_enabled(False)
    pre = nemo_asr.models.ASRModel.restore_from(restore_path=nemo, map_location="cpu").preprocessor.eval()

    m = onnx.load(src)
    inits = {i.name: i for i in m.graph.initializer}
    conv_to_matmul(m.graph, inits)
    layers = {n.name: n.input[0] for n in m.graph.node
              if n.op_type == "MatMul" and n.input[1] in inits and len(inits[n.input[1]].dims) == 2}
    for name in sorted(set(layers.values())):
        m.graph.output.append(helper.make_tensor_value_info(name, onnx.TensorProto.FLOAT, None))
    tmp = Path(dst).with_suffix(".calib.onnx")
    onnx.save(m, str(tmp), save_as_external_data=True, location=tmp.name + ".data")
    so = ort.SessionOptions()
    so.intra_op_num_threads = 4
    sess = ort.InferenceSession(str(tmp), so, providers=["CPUExecutionProvider"])
    outs = [o.name for o in sess.get_outputs()]
    feat_in, len_in = (i.name for i in sess.get_inputs())  # audio_signal/length (Parakeet), x/x_len (Canary)
    time_last = sess.get_inputs()[0].shape[-1] != 128  # Parakeet [N, 128, T], Canary [N, T, 128]
    sums: dict[str, np.ndarray] = {}
    rows: dict[str, int] = {}  # per input: the relative-position projections see 2T - 1 rows, the rest T
    paths = [p for p in Path(wavs).read_text().split() if p]
    for i, p in enumerate(paths):
        with wave.open(p) as w:
            assert w.getframerate() == 16000 and w.getnchannels() == 1, p
            a = np.frombuffer(w.readframes(w.getnframes()), "<i2").astype(np.float32) / 32768
        feats, flen = pre(input_signal=torch.from_numpy(a)[None], length=torch.tensor([len(a)]))
        feats = feats.numpy() if time_last else feats.numpy().transpose(0, 2, 1).copy()
        res = dict(zip(outs, sess.run(None, {feat_in: feats, len_in: flen.numpy()})))
        for name in set(layers.values()):
            x = res[name].reshape(-1, res[name].shape[-1]).astype(np.float64)
            sums[name] = sums.get(name, 0) + (x * x).sum(0)
            rows[name] = rows.get(name, 0) + x.shape[0]
        print(f"{i + 1}/{len(paths)} {p}", flush=True)
    np.savez(dst, **{layer: (sums[inp] / rows[inp]).astype(np.float32) for layer, inp in layers.items()})
    tmp.unlink()
    Path(str(tmp) + ".data").unlink()
    print(f"{len(layers)} layers, {min(rows.values())}–{max(rows.values())} rows per input → {dst}")


if __name__ == "__main__":
    main()
