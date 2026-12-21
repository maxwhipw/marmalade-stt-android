#!/usr/bin/env python3
"""Parity of the stateful DF3 export (export.py) against two references, on whole clips (#169).

    python parity.py --onnx df3_stream.onnx --model-dir DeepFilterNet3 --deep-filter deep-filter \
        --clips 'C/prep/softagc/clean/*.npy' ... [--limit 10] [--atten 6]

Each clip (a 16 kHz float32 .npy, e.g. the cleanup bench's SoftAgc streams) is resampled to 48 kHz
once, and that same 48 kHz signal goes to:

- the `deep-filter` 0.5.6 binary (tract, the bench's DF3), `-D -a <atten>`, from a float WAV. It
  writes 16-bit WAVs (`(x * 32767) as i16`), so the export's output is quantised the same way and
  compared in LSBs, after the same 1440-sample delay cut;
- DeepFilterNet's own PyTorch model over the whole clip (`DfNet.forward` on libDF's STFT and
  features, the attenuation limit mixed in as libDF does, libDF's synthesis), in float. Its output
  isn't delayed by the two look-ahead frames, so the export's is compared 960 samples later. This
  reference has no silent-frame rule, so the export runs here without it too. Expect it to differ at
  the start of each clip: the offline forward drops the first two feature frames for its look-ahead,
  where a stream (tract, this export) runs its GRUs two frames earlier from zero state. The gap
  decays to float level within about a minute of audio (#169: 45-60 dB below the signal in the first
  seconds, 100-133 dB after 90 s on a 192 s stream), and `deep-filter`, streaming too, matches
  from the first sample.

Prints one line per clip and a summary.
"""

import argparse
import glob
import os
import subprocess
import tempfile

import numpy as np

from export import DELAY, HOP, STATE_SIZE

SKIP_MS = 1e-7  # libDF: a frame with mean square below this gives zeros and keeps every state


def stream(sess, x: np.ndarray, atten: float, skip_silent: bool = True, frames_per_call: int = 10) -> np.ndarray:
    """The export run as the app runs it: ten 10 ms frames per call, silent frames left out."""
    n = len(x) // HOP * HOP
    y = np.zeros(len(x), np.float32)
    state = np.zeros(STATE_SIZE, np.float32)
    lim = np.array([atten], np.float32)
    for i in range(0, n, frames_per_call * HOP):
        f = x[i:min(n, i + frames_per_call * HOP)].reshape(-1, HOP)
        keep = (f.astype(np.float64) ** 2).mean(1) >= SKIP_MS if skip_silent else np.ones(len(f), bool)
        if not keep.any():
            continue
        out, state, _ = sess.run(None, {"audio": f[keep].reshape(-1), "state": state, "atten_lim_db": lim})
        o = np.zeros_like(f)
        o[keep] = out.reshape(-1, HOP)
        y[i:i + o.size] = o.reshape(-1)
    return y


def deep_filter(binary: str, x48: np.ndarray, atten: float) -> np.ndarray:
    from scipy.io import wavfile

    with tempfile.TemporaryDirectory(prefix="c169df-") as d:
        wavfile.write(os.path.join(d, "in.wav"), 48_000, x48.astype(np.float32))
        subprocess.run([binary, "-D", "-a", str(atten), "-o", os.path.join(d, "o"), os.path.join(d, "in.wav")],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                       env={**os.environ, "RUST_LOG": "error"})
        _, y = wavfile.read(os.path.join(d, "o", "in.wav"))
    return y.astype(np.int32)


def quantise(y: np.ndarray) -> np.ndarray:
    """hound's write in deep-filter: (x * i16::MAX) as i16, which truncates and saturates."""
    return np.clip(np.trunc(y.astype(np.float32) * np.float32(32767)), -32768, 32767).astype(np.int32)


class TorchRef:
    def __init__(self, model_dir: str):
        import torch

        from export import load_df3

        self.model, self.df = load_df3(model_dir)

    def __call__(self, x48: np.ndarray, atten: float) -> np.ndarray:
        import torch
        from libdf import erb, erb_norm, unit_norm

        spec = self.df.analysis(x48[None].astype(np.float32))  # [1, T, F] complex
        erb_feat = torch.as_tensor(erb_norm(erb(spec, self.df.erb_widths()), 0.99))[:, None]
        spec_feat = torch.view_as_real(torch.as_tensor(unit_norm(spec[..., :96], 0.99)))[:, None]
        spec_t = torch.view_as_real(torch.as_tensor(spec))[:, None]
        with torch.no_grad():
            enh = self.model(spec_t.clone(), erb_feat, spec_feat)[0]
        lim = 10 ** (-atten / 20)
        enh = enh * (1 - lim) + spec_t * lim
        enh = torch.view_as_complex(enh[:, 0].contiguous()).numpy()
        return self.df.synthesis(enh)[0]


def main() -> None:
    os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")
    import onnxruntime as ort
    from scipy.signal import resample_poly

    ap = argparse.ArgumentParser()
    ap.add_argument("--onnx", required=True)
    ap.add_argument("--model-dir", required=True)
    ap.add_argument("--deep-filter", required=True)
    ap.add_argument("--clips", nargs="+", required=True, help="globs of 16 kHz .npy clips")
    ap.add_argument("--limit", type=int, default=10, help="clips per glob")
    ap.add_argument("--atten", type=float, default=6.0)
    args = ap.parse_args()

    so = ort.SessionOptions()
    so.intra_op_num_threads = 1
    sess = ort.InferenceSession(args.onnx, so, providers=["CPUExecutionProvider"])
    ref = TorchRef(args.model_dir)
    rows = []
    for pattern in args.clips:
        for path in sorted(glob.glob(pattern))[:args.limit]:
            x48 = resample_poly(np.load(path).astype(np.float64), 3, 1).astype(np.float32)
            # deep-filter: same silent-frame rule, 16-bit output, delay cut.
            ours = quantise(stream(sess, x48, args.atten)[DELAY:])
            df = deep_filter(args.deep_filter, x48, args.atten)
            n = min(len(ours), len(df))
            lsb = np.abs(ours[:n] - df[:n])
            # PyTorch: float, no silent-frame rule, the look-ahead's 960 samples apart.
            ys = stream(sess, x48, args.atten, skip_silent=False)
            yt = ref(x48, args.atten)
            m = min(len(ys) - 2 * HOP, len(yt)) - 4 * HOP  # the reference pads its last frames
            diff = ys[2 * HOP:2 * HOP + m] - yt[:m]
            snr = 10 * np.log10(np.sum(yt[:m].astype(np.float64) ** 2) / max(np.sum(diff.astype(np.float64) ** 2), 1e-30))
            row = {"clip": os.path.basename(path), "s": len(x48) / 48_000, "lsb_max": int(lsb.max()),
                   "lsb_exact": float((lsb == 0).mean()), "lsb_le1": float((lsb <= 1).mean()),
                   "torch_max": float(np.abs(diff).max()), "torch_snr_db": float(snr)}
            rows.append(row)
            print(f"{row['clip']:28s} {row['s']:5.1f} s  deep-filter: max {row['lsb_max']} LSB, "
                  f"{100 * row['lsb_exact']:.2f} % exact, {100 * row['lsb_le1']:.3f} % within 1 LSB  |  "
                  f"torch: max {row['torch_max']:.2e}, diff {row['torch_snr_db']:.1f} dB below", flush=True)
    secs = sum(r["s"] for r in rows)
    print(f"\n{len(rows)} clips, {secs:.0f} s at 48 kHz")
    print(f"deep-filter: worst {max(r['lsb_max'] for r in rows)} LSB; exact {100 * np.mean([r['lsb_exact'] for r in rows]):.2f} %, "
          f"within 1 LSB {100 * min(r['lsb_le1'] for r in rows):.3f} % (worst clip)")
    print(f"torch: worst max |diff| {max(r['torch_max'] for r in rows):.2e}, "
          f"diff at least {min(r['torch_snr_db'] for r in rows):.1f} dB below the signal")


if __name__ == "__main__":
    main()
