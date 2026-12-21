"""Alkove Focus (alkove-focus-1-preview) through Alkove's Python SDK, for the #186 bench.

Focus is a causal voice isolator (16 kHz, 256-sample hops, 16 ms late) on Alkove's own Rust engine, not
ONNX. The SDK (`alkove` 0.4.0, Apache-2.0, built from github.com/alkove-ai/alkove at 270a7d38) is not in the
harness's requirements: build its wheel and put it on PYTHONPATH (README, "Voice isolation"). Model files,
checked by sha256 here and by the SDK: alkove-focus-1-preview (HF revision 53aedb9b), alkove-timbre-1-preview
(726086ad) for prints, and alkove-cue-1-preview (0e1f3038), the speech detector the SDK's `Chain` needs: it
tells the learner when the user is talking and lets Focus sleep in long silences (the SDK's default).

Three modes, each on a fresh `Chain` per stream (no level normalising: SoftAgc already ran):
- `none`: no print, Focus keeps the closest voice from the first hop.
- `learn`: the web SDK's `learn: true`, ported from the core's `Pipeline.tap_learn` and `Coach.window`
  (crates/core/src/pipeline.rs): while Cue hears speech, 1.5 s windows of Focus's output, one every 0.5 s,
  cleared after 1 s without speech; the learner takes at most one every 1.5 s, above -46 dBFS RMS, and needs 4
  that sound alike (about 6 s of the user); the print goes to the chain, which applies it at the next silence.
  The print lives in memory for the stream only.
- `print`: a print from up to 8 s of the same speaker taken elsewhere (Timbre.embed), held in memory.

The output is time-aligned with the input (Focus's 256-sample delay removed), same length.
"""

from pathlib import Path

import numpy as np

SR, HOP = 16000, 256
FILES = {
    "alkove-focus-1-preview.alk": "a63cda32e023b8d76089f4c3df0cc2c69ba36017b8f6cdea1da1094ef8022b6a",
    "alkove-timbre-1-preview.alk": "d498a7dd8b20528d783052b1e1d49e54ab7ee4e47aa12712d04f3d43edc68bd8",
    "alkove-cue-1-preview.alk": "19e8b6c66ee9ce23bba3b8011f03827c5ba4bb2fe8bec25fe07558a78950190a",
}
# The web SDK's learning rule (pipeline.rs, learner.rs)
WINDOW = 24000  # Timbre's 1.5 s window
WINDOW_HOP = 8000
WINDOW_RESET = 16000
LEARN_GAP = int(1.5 * SR)
LEVEL = 0.005
RESEND = 0.98


class Models:
    def __init__(self, model_dir: Path):
        import hashlib

        import alkove

        for name, sha in FILES.items():
            if hashlib.sha256((model_dir / name).read_bytes()).hexdigest() != sha:
                raise SystemExit(f"{model_dir / name}: not the pinned Alkove file")
        self.sdk = alkove
        self.models = alkove.Models.load(["focus", "cue", "timbre"], dir=str(model_dir))

    def chain(self, voiceprint=None):
        return self.sdk.Chain(self.models, gate=False, normalize=False, voiceprint=voiceprint)

    def embed(self, pcm: np.ndarray):
        return self.sdk.Timbre(self.models).embed(pcm)


class Learning:
    """tap_learn + Coach.window for one stream: feed each hop of Focus's output with Cue's state;
    returns a print's embedding when the chain should get a new one."""

    def __init__(self, m: Models):
        self.learner = m.sdk.VoiceprintLearner(m.models, source="focus")
        self.buf = np.zeros(0, np.float32)
        self.fresh = self.silent = 0
        self.at = -10 ** 9
        self.sent = None
        self.windows: list[int] = []  # output sample index where each accepted window starts
        self.ready_at: int | None = None

    def hop(self, out: np.ndarray, speaking: bool, t: int):
        """`t`: output samples so far, this hop included."""
        if not speaking:
            self.silent += len(out)
            if self.silent >= WINDOW_RESET:
                self.buf, self.fresh = self.buf[:0], 0
            return None
        self.silent = 0
        self.buf = np.concatenate([self.buf, out])[-WINDOW:]
        self.fresh += len(out)
        if self.fresh < WINDOW_HOP or len(self.buf) < 0.9 * WINDOW:
            return None
        self.fresh = 0
        if t - self.at < LEARN_GAP or float(np.sqrt(np.mean(np.square(self.buf, dtype=np.float64)))) < LEVEL:
            return None
        self.at = t
        # one window, as the Coach does (the SDK's public offer() would cut its own windows)
        r = self.learner._l.learn(self.learner._t, np.ascontiguousarray(self.buf, dtype="<f4").tobytes())
        if not r["accepted"]:
            if r.get("restarted"):
                self.windows = []
            return None
        self.windows.append(t - len(self.buf))
        p = self.learner.voiceprint
        if p is None:
            return None
        e = p.embedding
        if self.sent is not None and float(np.dot(e, self.sent)) >= RESEND:
            return None
        self.sent = e
        if self.ready_at is None:
            self.ready_at = t
        return e


def run(m: Models, x: np.ndarray, mode: str, sample: np.ndarray | None = None) -> tuple[np.ndarray, dict]:
    """`x` (16 kHz float32) through Focus in `mode` ("none", "learn", "print" with `sample`); same length out.
    Stats: for `learn`, when the first print was ready (`print_s`, None if never) and the input sample index of
    each 10 ms frame of the accepted windows (`frames`, for whose voice it learned). Each window counts as a full
    1.5 s from its start; the first one may hold only 0.9 of that, so up to 0.15 s after it is counted too."""
    vp = m.embed(sample) if mode == "print" else None
    c = m.chain(vp)
    d = c.delay
    n = len(x)
    xp = np.concatenate([x.astype(np.float32), np.zeros(d + (-(n + d)) % HOP, np.float32)])
    learn = Learning(m) if mode == "learn" else None
    out = []
    for i in range(0, len(xp), HOP):
        y, _ = c.step(xp[i:i + HOP])
        out.append(y)
        if learn is not None:
            e = learn.hop(y, c.speaking, i + HOP)
            if e is not None:
                c.set_voiceprint(e)
    y = np.concatenate(out)[d:d + n].astype(np.float32)
    stats: dict = {}
    if learn is not None:
        stats["print_s"] = None if learn.ready_at is None else round((learn.ready_at - d) / SR, 3)
        stats["frames"] = [f for w in learn.windows for f in range(max(0, w - d), max(0, w - d) + WINDOW, 160)]
    return y, stats
