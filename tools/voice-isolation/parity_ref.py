"""The reference for the app's voice isolation parity test (#188, `VoiceIsolationParityTest`).

Runs a 16 kHz mono clip through the harness's live x7-longcall stream (`asrbench/voxlock.py`'s `run_live`, itself
parity-checked against the voxlock package) in the app's 1600-sample hops, and writes what the Kotlin test reads:

    python3 -I parity_ref.py <harness dir> <model dir> <clip.wav> <out dir>

<model dir> holds x7-longcall's `enroll.onnx` and `chunk_int8.onnx` (HF YamiSukkehirho/voxlock-distill at 5fe7d0f2,
plain `onnx/` files; the harness checks their sha256). <out dir> gets `input.f32` (the clip), `expected.f32` (the
stream's output, time-aligned with the input), `meta.json` (`locked_at`, `samples`) and copies of the two model files.
Run it on the machine that runs the test: int8 results differ a little between CPUs. Then
`VOXLOCK_PARITY_DIR=<out dir> ./gradlew :app:testFdroidDebugUnitTest --tests '*VoiceIsolationParityTest*'`.
"""

import json
import shutil
import sys
import wave
from pathlib import Path

harness, model_dir, clip, out = (Path(a) for a in sys.argv[1:5])
sys.path.insert(0, str(harness))

import numpy as np  # noqa: E402
from asrbench import voxlock  # noqa: E402

with wave.open(str(clip)) as w:
    assert (w.getframerate(), w.getnchannels(), w.getsampwidth()) == (16000, 1, 2), "16 kHz mono 16-bit PCM only"
    sr = w.getframerate()
    x = np.frombuffer(w.readframes(w.getnframes()), "<i2").astype(np.float32) / 32768
model = voxlock.Model(model_dir, "int8")
assert model.hop == 256, model.name
y, live = voxlock.run_live(model, x, hop=1600)
assert live.locked_at is not None, "the clip never locked"
out.mkdir(parents=True, exist_ok=True)
x.astype("<f4").tofile(out / "input.f32")
y.astype("<f4").tofile(out / "expected.f32")
(out / "meta.json").write_text(json.dumps({"locked_at": int(live.locked_at), "samples": len(x), "clip": clip.name}))
for f in ("enroll.onnx", "chunk_int8.onnx"):
    shutil.copy(model_dir / f, out / f)
print(f"{clip.name}: {len(x) / sr:.2f} s, locked at {live.locked_at / sr:.2f} s, "
      f"output rms {float(np.sqrt((y ** 2).mean())):.4f} vs input {float(np.sqrt((x ** 2).mean())):.4f}")
