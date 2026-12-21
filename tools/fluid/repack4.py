"""#110: the int8-compute Fluid encoder with every 2-bit MatMulNBits stored as 4-bit, exactly.

Symmetric 2-bit q in [0, 3] with default zero point 2 is w = (q - 2)·s; as 4-bit with default zero point 8
the same w is (q + 6 - 8)·s, so q4 = q + 6 with the same per-block scales. Then every layer can take
ONNX Runtime's 4-bit CompInt8 kernels (KleidiAI on arm64) instead of the 2-bit ones.
Usage: python repack4.py <int8c encoder.onnx> <out encoder.onnx> [--level N] [--keep2: only set the level]
"""
import sys
import numpy as np
import onnx
from onnx import numpy_helper

src, dst = sys.argv[1], sys.argv[2]
level = int(sys.argv[sys.argv.index("--level") + 1]) if "--level" in sys.argv else None
m = onnx.load(src)
inits = {i.name: i for i in m.graph.initializer}
n2 = n4 = 0
for node in m.graph.node:
    if node.op_type != "MatMulNBits":
        continue
    attrs = {a.name: a for a in node.attribute}
    if level is not None:
        attrs["accuracy_level"].i = level
    if attrs["bits"].i != 2 or "--keep2" in sys.argv:
        n4 += 1
        continue
    assert len(node.input) == 3, node.name  # symmetric: no zero-point input
    init = inits[node.input[1]]
    q = numpy_helper.to_array(init)  # [N, blocks, blk/4] uint8
    n, blocks, blob = q.shape
    vals = np.stack([(q >> (2 * i)) & 3 for i in range(4)], axis=-1).reshape(n, blocks, blob * 4)
    v4 = (vals + 6).astype(np.uint8)
    packed = (v4[..., 0::2] | (v4[..., 1::2] << 4)).astype(np.uint8)  # [N, blocks, blk/2]
    init.CopyFrom(numpy_helper.from_array(packed, init.name))
    attrs["bits"].i = 4
    n2 += 1
onnx.save(m, dst)
print(f"repacked {n2} 2-bit layers to 4-bit, {n4} already 4-bit, accuracy_level={level}")
