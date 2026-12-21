"""VoxLock (target-speaker extraction) on ONNX Runtime, for the #165 bench, and its distilled students (#186).

A port of the streaming loop in VoxLock 1.3.0's `voxlock/core.py` (Copyright Arbaz Siddiqui,
Apache-2.0, https://github.com/arbazsiddiqui/voxlock), so the bench needs only the ONNX model files
(HF arbazsiddiqui/voxlock at 1df3074a, `onnx/v2/enroll.onnx` + `chunk_int8.onnx`) and the harness's
own onnxruntime, not the package. `tests/test_cleanup.py` checks the live-mode frame rule;
`cleanup.py voxlock-parity` checks the output against the package on real audio.

#186 adds YamiSukkehirho/voxlock-distill's students (HF revision 5fe7d0f2, Apache-2.0, plain ONNX from
each student's `onnx/` folder, never the `.ort` files): `x7-longcall-fd64x4-h256` (int8 and q8-mlp, 256-sample
hop) and `x5-fd64x4-h128` (int8). A model folder holds `enroll.onnx` and the chunk file; `CHUNKS` pins each
chunk file with its own enrol graph and hop. The hop-256 loop follows the student's
`code/voxlock_core_hop256.patch` (the hop read from the model, whole frames over the last samples in `flush`).

- `Stream(model, sample)`: locked to the voice in a 3 s sample from the first chunk.
- `LiveStream(model)`: passes the audio through until it has heard 3 s of "speech" (10 ms frames
  at least 10 dB above the quietest frame of the last 2 s), takes those frames as the sample, warms
  the stream up on everything heard so far (up to 30 s, output dropped) and fades the isolated
  audio in over 10 ms. It records which input samples formed the sample (`sample_frames`), so the
  bench can tell whose voice it locked onto.

Both are causal: 512-point frames, a 128-sample hop (256 for the hop-256 students), the output
time-aligned with the input and 24 ms (16 ms) behind it.
"""

from collections import deque
from pathlib import Path

import numpy as np

SR, HOP, NFFT, PAD = 16000, 128, 512, 256
SAMPLE = 3 * SR  # the network takes a voice sample of exactly 3 s
WIN2 = (0.5 - 0.5 * np.cos(2 * np.pi * np.arange(NFFT) / NFFT)).astype(np.float32) ** 2
GAIN = -0.5  # the network returns the voice at about -2x; this restores the input level
FRAME = 160  # live mode's 10 ms speech frames
PRECISIONS = {"int8": "chunk_int8.onnx", "fp32": "chunk.onnx", "q8-mlp": "chunk_q8_mlp.onnx"}
# Pinned chunk files by sha256: (model, the sha256 of its enroll.onnx, hop). VoxLock's at HF arbazsiddiqui/voxlock
# 1df3074a; the students' from their onnx/ folders at HF YamiSukkehirho/voxlock-distill 5fe7d0f2.
VL_ENROLL = "81f305c9b7a32f13d1401f53bb4c6301826a607c9e807e60912f36ef1b9fae29"
X7LC_ENROLL = "88b7ed5f9d85a525dfb22f439d31421cc36e9e0a72074f8a07671bb22814ca77"
CHUNKS = {
    "c50ffdc8d723fd4f91cb08889f3d0143491f95967b705f35c444a0b4afe88172": ("voxlock int8", VL_ENROLL, 128),
    "11093eda6001794ffa03cd018dc343b12848fc739a2f151e26530e0a66f9659a": ("voxlock fp32", VL_ENROLL, 128),
    "16c5082074588407a846636d78a85fee0d0f3b45fdaabd6dd59f2b5bdf5b9779": ("x7-longcall int8", X7LC_ENROLL, 256),
    "87bf46400b83ef25433bd014753e978e8e24d5327cfd92c9d760267af6b8514a": ("x7-longcall q8-mlp", X7LC_ENROLL, 256),
    "d845264dd9133b8e9381d056547d4d8f7cc8514daf2953ba3212bbd7c5b076ea": (
        "x5 int8", "518c9166b7324afc02b8f4d47e474db2bbf77792410fd3184c38f3bc3a6c3356", 128),
}


def loud_sample(x: np.ndarray, sec: float = 3.0, within: float = 15.0) -> np.ndarray:
    """The loudest `sec` seconds in the first `within` seconds (core.loud_sample)."""
    seg = np.asarray(x, np.float32)[: int(within * SR)]
    n, w = len(seg) // FRAME, int(sec * SR / FRAME)
    if n <= w:
        return seg
    e = (seg[: n * FRAME].reshape(n, FRAME) ** 2).mean(1)
    st = int(np.convolve(e, np.ones(w), "valid").argmax()) * FRAME
    return seg[st: st + int(sec * SR)]


class Model:
    """The two ONNX sessions. `precision`: "int8" (chunk_int8.onnx, the default the app would ship),
    "fp32" (chunk.onnx) or "q8-mlp" (chunk_q8_mlp.onnx, a student's). `hop`: the model's frame hop."""

    def __init__(self, model_dir: Path, precision: str = "int8", threads: int = 1):
        import hashlib

        import onnxruntime as ort

        chunk = PRECISIONS[precision]
        pin = CHUNKS.get(hashlib.sha256((model_dir / chunk).read_bytes()).hexdigest())
        if pin is None:
            raise SystemExit(f"{model_dir / chunk}: not a pinned VoxLock or student file")
        if hashlib.sha256((model_dir / "enroll.onnx").read_bytes()).hexdigest() != pin[1]:
            raise SystemExit(f"{model_dir / 'enroll.onnx'}: not the enrol graph of {pin[0]}")
        self.name, self.hop = pin[0], pin[2]
        so = ort.SessionOptions()
        so.intra_op_num_threads = threads
        so.inter_op_num_threads = 1
        so.add_session_config_entry("session.x64quantprecision", "1")  # exact int8 on x86 without VNNI (#104)
        if threads != 1:
            so.add_session_config_entry("session.intra_op.allow_spinning", "0")
        self.enroll = ort.InferenceSession(str(model_dir / "enroll.onnx"), so, providers=["CPUExecutionProvider"])
        self.chunk = ort.InferenceSession(str(model_dir / chunk), so, providers=["CPUExecutionProvider"])
        self.state = tuple(next(i.shape for i in self.chunk.get_inputs() if i.name == "h"))


class Stream:
    """core.Stream: isolation locked to `sample` (3 s at 16 kHz) from the first chunk."""

    def __init__(self, model: Model, sample: np.ndarray):
        s = np.asarray(sample, np.float32)
        if len(s) < SAMPLE:
            raise ValueError(f"the voice sample must be at least 3 s, got {len(s) / SR:.2f} s")
        s = s if len(s) == SAMPLE else loud_sample(s, within=30.0)[:SAMPLE]
        self.m = model
        self.voice = dict(zip(("enroll_n", "k", "v"), model.enroll.run(None, {"enroll": s[None]})))
        self.h = np.zeros(model.state, np.float32)
        self.c = np.zeros_like(self.h)
        self.head = np.zeros(0, np.float32)  # first samples, until the start padding can be built
        self.buf = None  # padded input not yet consumed by a frame
        self.ola = np.zeros(NFFT, np.float32)
        self.env = np.zeros(NFFT, np.float32)
        self.dropped = 0  # leading padded samples still to drop from the output
        self.n_in = self.n_out = 0

    def _run(self, frames_per_run: int) -> np.ndarray:
        out = []
        HOP = self.m.hop
        while self.buf is not None and len(self.buf) >= NFFT:
            k = min(frames_per_run, 1 + (len(self.buf) - NFFT) // HOP)
            seg = self.buf[: (k - 1) * HOP + NFFT]
            fr, self.h, self.c = self.m.chunk.run(None, {"wav": seg[None], **self.voice, "h": self.h, "c": self.c})
            ola = np.concatenate([self.ola, np.zeros(k * HOP, np.float32)])
            env = np.concatenate([self.env, np.zeros(k * HOP, np.float32)])
            for j in range(k):
                ola[j * HOP: j * HOP + NFFT] += fr[0, j]
                env[j * HOP: j * HOP + NFFT] += WIN2
            done = k * HOP  # samples no later frame will touch
            y = ola[:done] / np.where(env[:done] > 1e-11, env[:done], 1.0)
            self.ola, self.env = ola[done:], env[done:]
            self.buf = self.buf[done:]
            cut = min(self.dropped, len(y))
            self.dropped -= cut
            out.append(y[cut:] * GAIN)
        return np.concatenate(out) if out else np.zeros(0, np.float32)

    def push(self, chunk: np.ndarray, frames_per_run: int = 100) -> np.ndarray:
        chunk = np.asarray(chunk, np.float32)
        self.n_in += len(chunk)
        if self.buf is None:
            self.head = np.concatenate([self.head, chunk])
            if len(self.head) <= PAD:
                return np.zeros(0, np.float32)
            self.buf = np.concatenate([self.head[1: PAD + 1][::-1], self.head])  # reflect padding, as torch.stft
            self.dropped = PAD
        else:
            self.buf = np.concatenate([self.buf, chunk])
        y = self._run(frames_per_run)
        self.n_out += len(y)
        return y

    def flush(self) -> np.ndarray:
        if self.buf is None:
            return np.zeros(0, np.float32)
        HOP = self.m.hop
        x = np.concatenate([self.buf, self.buf[-PAD - 1: -1][::-1]])
        # hop 256 (the students' patch): whole frames over the last samples
        nfr = 1 + (len(x) - NFFT) // HOP if HOP == 128 else 1 - (-(len(x) - NFFT) // HOP)
        self.buf = np.pad(x, (0, max(0, (nfr - 1) * HOP + NFFT - len(x))))
        y = self._run(100)
        y = np.concatenate([y, self.ola / np.where(self.env > 1e-11, self.env, 1.0) * GAIN])
        y = y[: max(0, self.n_in - self.n_out)]
        self.n_out += len(y)
        self.buf = None
        return y


class SpeechFrames:
    """LiveStream's rule for which 10 ms frames are speech: at least `margin` dB above the quietest of
    the last 2 s of frames (frames below -90 dBFS, digital silence, are left out of that floor), once
    20 frames have been seen."""

    FLOOR = 200

    def __init__(self, margin: float = 10.0):
        self.margin = margin
        self.energy = deque(maxlen=self.FLOOR)

    def voiced(self, frame: np.ndarray) -> bool:
        e = 10 * np.log10(float((frame.astype(np.float32) ** 2).mean()) + 1e-10)
        if e > -90:
            self.energy.append(e)
        return len(self.energy) >= 20 and e >= min(self.energy) + self.margin


class LiveStream:
    """core.LiveStream: pass-through until `sec` s of speech frames, then a Stream locked to them.

    `locked_at`: input samples heard when it locked (None until then). `sample_frames`: the input
    sample index of each 10 ms frame that formed the voice sample. `print_sample` (#187): a stored
    3 s voice sample to lock to instead, at the same moment (pass-through until then, as live)."""

    WARM, FADE = 30 * SR, 160

    def __init__(self, model: Model, sec: float = 3.0, print_sample: np.ndarray | None = None):
        self.m, self.need = model, int(sec * SR / FRAME)
        self.print_sample = print_sample
        self.stream = None
        self.rule = SpeechFrames()
        self.voiced: list[np.ndarray] = []
        self.sample_frames: list[int] = []
        self.rest = np.zeros(0, np.float32)
        self.recent: list[np.ndarray] = []
        self.n_recent = 0
        self.n_in = 0
        self.skip = 0
        self.after = np.zeros(0, np.float32)
        self.faded = 0
        self.locked_at: int | None = None

    def _out(self, y: np.ndarray) -> np.ndarray:
        cut = min(self.skip, len(y))
        self.skip -= cut
        y = y[cut:]
        if self.faded < self.FADE and len(y):
            n = min(len(y), self.FADE - self.faded)
            r = (np.arange(self.faded, self.faded + n, dtype=np.float32) + 1) / self.FADE
            y = y.copy()
            y[:n] = r * y[:n] + (1 - r) * self.after[self.faded: self.faded + n]
            self.faded += n
            if self.faded >= self.FADE:
                self.after = np.zeros(0, np.float32)
        return y

    def _isolated(self, chunk: np.ndarray, frames_per_run: int) -> np.ndarray:
        if self.faded < self.FADE:
            self.after = np.concatenate([self.after, chunk])
        return self._out(self.stream.push(chunk, frames_per_run))

    def push(self, chunk: np.ndarray, frames_per_run: int = 100) -> np.ndarray:
        chunk = np.asarray(chunk, np.float32)
        if self.stream is not None:
            self.n_in += len(chunk)
            return self._isolated(chunk, frames_per_run)
        start = self.n_in - len(self.rest)  # input index of x[0]
        self.n_in += len(chunk)
        self.recent.append(chunk)
        self.n_recent += len(chunk)
        while self.n_recent - len(self.recent[0]) >= self.WARM:
            self.n_recent -= len(self.recent.pop(0))
        x = np.concatenate([self.rest, chunk])
        n = len(x) // FRAME
        for j, f in enumerate(x[: n * FRAME].reshape(n, FRAME)):
            if self.rule.voiced(f):
                self.voiced.append(f)
                self.sample_frames.append(start + j * FRAME)
        self.rest = x[n * FRAME:]
        if len(self.voiced) >= self.need:
            heard = np.concatenate(self.voiced[: self.need])
            self.stream = Stream(self.m, heard if self.print_sample is None else self.print_sample)
            self.sample_frames = self.sample_frames[: self.need]
            self.voiced = []
            self.locked_at = self.n_in
            warm = np.concatenate(self.recent)[-self.WARM:]
            self.recent, self.n_recent = [], 0
            self.skip = len(warm)
            y = self.stream.push(warm, frames_per_run)  # warm-up over the call so far; its output is dropped
            self.skip -= min(self.skip, len(y))
        return chunk

    def flush(self) -> np.ndarray:
        return self._out(self.stream.flush()) if self.stream is not None else np.zeros(0, np.float32)


def run_live(model: Model, x: np.ndarray, hop: int = 1600,
             print_sample: np.ndarray | None = None) -> tuple[np.ndarray, "LiveStream"]:
    """`x` through a LiveStream in `hop`-sample pushes (the app's 100 ms hops); same length out."""
    s = LiveStream(model, print_sample=print_sample)
    y = np.concatenate([s.push(x[i:i + hop]) for i in range(0, len(x), hop)] + [s.flush()])
    return np.pad(y, (0, max(0, len(x) - len(y))))[: len(x)].astype(np.float32), s


def lock_point(x: np.ndarray, sec: float = 3.0, hop: int = 1600) -> int | None:
    """#187: where a LiveStream fed `x` in `hop`-sample pushes would lock (its `locked_at`), without the
    model: the input samples heard by the push in which `sec` s of speech frames were complete. None if
    it never locks."""
    rule, need, n = SpeechFrames(), int(sec * SR / FRAME), 0
    for j in range(len(x) // FRAME):
        if rule.voiced(x[j * FRAME:(j + 1) * FRAME]):
            n += 1
            if n >= need:
                return min(((j + 1) * FRAME - 1) // hop * hop + hop, len(x))
    return None


def run_sample(model: Model, x: np.ndarray, sample: np.ndarray, hop: int = 1600) -> np.ndarray:
    """`x` through a Stream locked to `sample`, in `hop`-sample pushes; same length out."""
    s = Stream(model, sample)
    y = np.concatenate([s.push(x[i:i + hop]) for i in range(0, len(x), hop)] + [s.flush()])
    return np.pad(y, (0, max(0, len(x) - len(y))))[: len(x)].astype(np.float32)
