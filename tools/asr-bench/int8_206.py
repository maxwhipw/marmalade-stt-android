"""#206: int8 copies of X-ASR-zh-en's streaming ONNX files, the way icefall quantises its Zipformer exports.

X-ASR's authors publish only fp32 files. icefall's export-onnx-streaming.py makes its int8 files with ONNX
Runtime's dynamic quantisation of MatMul weights to signed 8-bit; this does the same for the encoder, decoder
and joiner, checks the model metadata sherpa-onnx reads survives (chunk size, cache shapes), and copies tokens.txt.

    python int8_206.py <fp32 dir> <out dir>     # needs onnx and onnxruntime (any venv with both)

Then compare the two on the same clips with asrbench.run and asrbench.paired (fp32 vs int8 parity).
"""
import hashlib
import shutil
import sys
from pathlib import Path

import onnx
from onnxruntime.quantization import QuantType, quantize_dynamic


def main() -> None:
    src, out = Path(sys.argv[1]), Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    for f in sorted(src.glob("*.onnx")):
        dst = out / f.name
        quantize_dynamic(model_input=f, model_output=dst, op_types_to_quantize=["MatMul"],
                         weight_type=QuantType.QInt8)
        before = {p.key: p.value for p in onnx.load(f, load_external_data=False).metadata_props}
        after = {p.key: p.value for p in onnx.load(dst, load_external_data=False).metadata_props}
        # The quantiser adds its own `onnx.infer` tag; every key sherpa-onnx reads must survive unchanged.
        assert after.items() >= before.items(), f"{f.name}: metadata changed"
    shutil.copy(src / "tokens.txt", out / "tokens.txt")
    for f in sorted(out.iterdir()):
        print(f"{f.name} {hashlib.sha256(f.read_bytes()).hexdigest()} {f.stat().st_size}")


if __name__ == "__main__":
    main()
