"""Re-quantize Parakeet Ultra's joiner from the fp32 export, one int8 scale per output column (#106).

    python joiner.py --fp32 WORK/out/fp32/joiner.onnx --out DIR [--per-tensor]

`convert.py` quantizes the joiner the way k2-fsa's v3 export does: `quantize_dynamic` with QInt8 and one
scale for each whole weight matrix. Ultra's joiner has three: the encoder projection (1024 × 640), the
prediction-network projection (640 × 640) and the output layer (640 × 8198: the 8193 tokens with blank,
then TDT's 5 durations). One column of the prediction projection reaches 22 while the median column's
largest weight is 0.48, so its single scale (0.174) leaves most columns only a few int8 levels: their
weights come back with about 48 % error. `per_channel=True` gives every output column its own scale.

Writes `DIR/joiner.int8.onnx`, the name the app and the harness load, and prints its sha256 and size.
With `--per-tensor` it writes convert.py's joiner instead: with the versions in `setup.sh` (ONNX Runtime
1.23.2) that is byte-identical to release v1's `parakeet-ultra-joiner.int8.onnx` (sha256 8ba94c69…),
which checks that the fp32 input is the one v1 was quantized from. Takes a second; no NeMo needed, only
`onnxruntime` and `onnx` from the same environment.
"""

import argparse
import hashlib
from pathlib import Path

from onnxruntime.quantization import QuantType, quantize_dynamic


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--fp32", type=Path, required=True, help="convert.py's out/fp32/joiner.onnx")
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--per-tensor", action="store_true", help="convert.py's recipe (release v1's joiner)")
    args = ap.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    dest = args.out / "joiner.int8.onnx"
    quantize_dynamic(model_input=str(args.fp32), model_output=str(dest), weight_type=QuantType.QInt8,
                     per_channel=not args.per_tensor)
    print(f"{hashlib.sha256(dest.read_bytes()).hexdigest()}  {dest.name}  {dest.stat().st_size}")


if __name__ == "__main__":
    main()
