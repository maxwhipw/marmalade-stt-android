"""Compare two NeMo encoder ONNX files on the same features (#114).

    python parity.py A.onnx B.onnx [--frames 1000] [--seed 0] [--threads 4]

Feeds both the same random log-mel-like features ([1, 128, frames], or [1, frames, 128] for an encoder that
takes them that way, as Canary's; length = frames) and prints the
relative difference of the encoder outputs, ‖b - a‖ / ‖a‖, and the largest absolute one.
"""

import argparse

import numpy as np
import onnxruntime as ort


def run(path: str, x: np.ndarray, threads: int) -> np.ndarray:
    so = ort.SessionOptions()
    so.intra_op_num_threads = threads
    s = ort.InferenceSession(path, so, providers=["CPUExecutionProvider"])
    feats, length = (i.name for i in s.get_inputs())  # audio_signal/length (Parakeet), x/x_len (Canary)
    frames = np.array([x.shape[2]], np.int64)
    if s.get_inputs()[0].shape[-1] == 128:  # Canary: [N, T, 128]
        x = x.transpose(0, 2, 1).copy()
    return s.run(None, {feats: x, length: frames})[0]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("a")
    ap.add_argument("b")
    ap.add_argument("--frames", type=int, default=1000)
    ap.add_argument("--seed", type=int, default=0)
    ap.add_argument("--threads", type=int, default=4)
    args = ap.parse_args()
    x = np.random.default_rng(args.seed).standard_normal((1, 128, args.frames)).astype(np.float32)
    a, b = run(args.a, x, args.threads), run(args.b, x, args.threads)
    print(f"relative {np.linalg.norm(b - a) / np.linalg.norm(a):.3g}  max abs {np.abs(b - a).max():.3g}  "
          f"shape {a.shape}")


if __name__ == "__main__":
    main()
