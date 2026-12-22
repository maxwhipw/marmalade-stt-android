"""What an ONNX file's bytes are: stored tensors by type and by the operator that reads them (#267).

    python inventory.py FILE.onnx [FILE.onnx ...]      # one JSON line per file

Tensors come from initializers and Constant nodes; external data is counted from the tensor's shape, not read.
A tensor read through DequantizeLinear, Identity, Transpose, Reshape or Cast is booked under that operator.
"""
import json
import sys
from collections import Counter
from pathlib import Path

import onnx
from onnx import TensorProto

BITS = {TensorProto.FLOAT: 32, TensorProto.FLOAT16: 16, TensorProto.BFLOAT16: 16, TensorProto.DOUBLE: 64,
        TensorProto.INT8: 8, TensorProto.UINT8: 8, TensorProto.INT4: 4, TensorProto.UINT4: 4, TensorProto.BOOL: 8,
        TensorProto.INT16: 16, TensorProto.UINT16: 16, TensorProto.INT32: 32, TensorProto.INT64: 64}


def size(t) -> int:
    n = 1
    for d in t.dims:
        n *= d
    return n * BITS[t.data_type] // 8


def graphs(g):
    yield g
    for node in g.node:
        for a in node.attribute:
            for sub in ([a.g] if a.type == onnx.AttributeProto.GRAPH else a.graphs):
                yield from graphs(sub)


def inventory(path: Path) -> dict:
    m = onnx.load(str(path), load_external_data=False)
    tensors, readers, ops, nbits = {}, {}, Counter(), Counter()
    for g in graphs(m.graph):
        for t in g.initializer:
            tensors[t.name] = t
        for node in g.node:
            ops[node.op_type] += 1
            if node.op_type == "MatMulNBits":
                bits = next(a.i for a in node.attribute if a.name == "bits")
                nbits[node.input[1]] = bits
            if node.op_type == "Constant":
                for a in node.attribute:
                    if a.name == "value":
                        tensors[node.output[0]] = a.t
            for i in node.input:
                readers.setdefault(i, node.op_type)
    by = Counter()
    for name, t in tensors.items():
        kind = f"{nbits[name]}-bit" if name in nbits else TensorProto.DataType.Name(t.data_type).lower()
        by[f"{readers.get(name, 'unread')}:{kind}"] += size(t)
    total = sum(by.values())
    return {"file": path.name, "bytes": path.stat().st_size, "tensor_mb": round(total / 1e6, 1),
            "mb": {k: round(v / 1e6, 1) for k, v in by.most_common() if v >= 5e5},
            "opset": next(o.version for o in m.opset_import if o.domain in ("", "ai.onnx")),
            "ops": {k: v for k, v in ops.most_common() if k.startswith(("MatMul", "DynamicQ", "Conv", "Gemm", "Gather"))}}


if __name__ == "__main__":
    for p in sys.argv[1:]:
        print(json.dumps(inventory(Path(p))), flush=True)
