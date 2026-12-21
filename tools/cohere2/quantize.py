"""Quantise the fp32 Cohere Transcribe 2 export (encoder and decoder separately) with ONNX Runtime's quantisers (#199).

    # int8 dynamic: encoder per-tensor QUInt8 or per-channel QInt8, decoder per-channel QInt8
    python tools/cohere2/quantize.py encoder --src fp32/encoder.onnx --out int8/encoder.onnx --int8 tensor
    python tools/cohere2/quantize.py decoder --src fp32/decoder.onnx --out int8/decoder.onnx --int8 channel --head int8
    # 4-bit MatMulNBits, symmetric, accuracy_level 4 (int8 activations), block 32 or 64
    python tools/cohere2/quantize.py encoder --src fp32/encoder.onnx --out int4/encoder.onnx --bits 4 --block 32
    python tools/cohere2/quantize.py decoder --src fp32/decoder.onnx --out int4/decoder.onnx --bits 4 --block 32 --head 8

Only MatMuls are quantised (the export turns the conformer's pointwise Conv1d
layers into MatMuls; the subsampling and depthwise convolutions, norms and the
token embedding stay fp32). The LM head is the decoder's one MatMul with a
16384-wide output; `--head` picks its precision separately: fp32, int8 (the
int8 mode's QInt8 per channel), or 8 / 4 bits (MatMulNBits, block 32). The
quantiser's MatMulNBits nodes are checked to carry no zero points (symmetric:
the kernel's implicit 8 / 128), since fp32 zero points make ONNX Runtime 1.28
dequantise the weights on every call. Inputs, outputs and metadata are
unchanged, so sherpa-onnx runs the files as the fp32 ones. A file over 2 GB is
written with its weights in `<out>.data`.

Build-time only (onnx, onnxruntime 1.28.0, numpy).
"""

import argparse
import os
import tempfile
from collections import Counter
from pathlib import Path

os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")

import onnx  # noqa: E402

TWO_GB = 2_000_000_000


def head_node(m: onnx.ModelProto) -> str:
    """The LM head: the MatMul whose weight initializer is [hidden, vocab=16384]."""
    inits = {t.name: t for t in m.graph.initializer}
    heads = [n.name for n in m.graph.node if n.op_type == "MatMul" and n.input[1] in inits
             and list(inits[n.input[1]].dims)[-1] == 16384]
    assert len(heads) == 1, f"expected one LM-head MatMul with a constant weight, found {heads}"
    return heads[0]


def int8(src: Path, out: Path, per_channel: bool, exclude: list[str]) -> None:
    from onnxruntime.quantization import QuantType, quantize_dynamic

    big = src.stat().st_size + sum(p.stat().st_size for p in src.parent.glob(src.name + ".data")) > TWO_GB
    quantize_dynamic(str(src), str(out), op_types_to_quantize=["MatMul"], per_channel=per_channel,
                     weight_type=QuantType.QInt8 if per_channel else QuantType.QUInt8,
                     nodes_to_exclude=exclude, use_external_data_format=big,
                     extra_options={"MatMulConstBOnly": True})


def nbits(m: onnx.ModelProto, bits: int, block: int, include=None, exclude=None) -> onnx.ModelProto:
    from onnxruntime.quantization.matmul_nbits_quantizer import DefaultWeightOnlyQuantConfig, MatMulNBitsQuantizer

    axes = (("MatMul", 0), ("Gather", 1))
    cfg = DefaultWeightOnlyQuantConfig(block_size=block, is_symmetric=True, accuracy_level=4,
                                       op_types_to_quantize=("MatMul",), quant_axes=axes, bits=bits)
    q = MatMulNBitsQuantizer(m, bits=bits, block_size=block, is_symmetric=True, accuracy_level=4,
                             op_types_to_quantize=("MatMul",), quant_axes=axes, algo_config=cfg,
                             nodes_to_include=include, nodes_to_exclude=exclude or [])
    q.process()
    return q.model.model


def save(m: onnx.ModelProto, out: Path) -> None:
    size = sum(t.ByteSize() for t in m.graph.initializer)
    if size > TWO_GB:
        onnx.save_model(m, str(out), save_as_external_data=True, all_tensors_to_one_file=True,
                        location=out.name + ".data", size_threshold=1024)
    else:
        onnx.save_model(m, str(out))


def summary(path: Path) -> None:
    m = onnx.load(str(path), load_external_data=False)
    inits = {t.name: t for t in m.graph.initializer}
    ops = Counter(n.op_type for n in m.graph.node if n.op_type.startswith(("MatMul", "Gather", "Conv", "Dynamic")))
    print(dict(ops))
    for n in m.graph.node:
        if n.op_type == "MatMulNBits":
            assert len(n.input) < 4 or not n.input[3], f"{n.name} has zero points ({n.input[3]}): asymmetric"
    zp = [inits[n.input[3]].data_type for n in m.graph.node
          if n.op_type in ("MatMulInteger",) and len(n.input) > 3 and n.input[3] in inits]
    if zp:
        print("MatMulInteger weight zero-point dtypes:", Counter(onnx.TensorProto.DataType.Name(t) for t in zp))
    files = [path, *path.parent.glob(path.name + ".data")]
    print(f"{path}: {sum(p.stat().st_size for p in files):_} bytes in {len(files)} file(s)")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("part", choices=["encoder", "decoder"])
    ap.add_argument("--src", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--int8", choices=["tensor", "channel"], help="dynamic int8 (MatMulInteger)")
    ap.add_argument("--bits", type=int, choices=[4, 8], help="MatMulNBits weights")
    ap.add_argument("--block", type=int, default=32)
    ap.add_argument("--head", default=None, help="decoder: fp32, int8, 8 or 4 (default: like the rest)")
    a = ap.parse_args()
    assert (a.int8 is None) != (a.bits is None), "pick --int8 or --bits"
    a.out.parent.mkdir(parents=True, exist_ok=True)

    m0 = onnx.load(str(a.src), load_external_data=False)
    meta = [(p.key, p.value) for p in m0.metadata_props]
    io = lambda x: ([(i.name, i.type.tensor_type.elem_type) for i in x.graph.input],
                    [(o.name, o.type.tensor_type.elem_type) for o in x.graph.output])
    io0 = io(m0)
    head = head_node(onnx.load(str(a.src))) if a.part == "decoder" else None
    del m0

    if a.int8:
        if a.part == "decoder" and a.head not in (None, "int8", "fp32"):
            # int8 layers, then the head alone as MatMulNBits
            with tempfile.TemporaryDirectory(dir=a.out.parent) as tmp:
                mid = Path(tmp) / "mid.onnx"
                int8(a.src, mid, a.int8 == "channel", [head])
                m = nbits(onnx.load(str(mid)), int(a.head), 32, include=[head])
                save(m, a.out)
        else:
            int8(a.src, a.out, a.int8 == "channel", [head] if a.head == "fp32" else [])
    else:
        m = onnx.load(str(a.src))
        opsets = {o.domain: o.version for o in m.opset_import}
        exclude = [head] if head else []
        m = nbits(m, a.bits, a.block, exclude=exclude)
        if head and a.head not in ("fp32",):
            hb = int(a.head) if a.head and a.head != "int8" else a.bits
            m = nbits(m, hb, 32, include=[head])
        for o in m.opset_import:  # the quantiser may bump the default opset; it only adds com.microsoft ops
            if o.domain in opsets:
                o.version = opsets[o.domain]
        save(m, a.out)

    m1 = onnx.load(str(a.out), load_external_data=False)
    assert io(m1) == io0, "inputs/outputs changed"
    if [(p.key, p.value) for p in m1.metadata_props] != meta:  # quantize_dynamic keeps them; make sure
        del m1.metadata_props[:]
        for k, v in meta:
            p = m1.metadata_props.add()
            p.key, p.value = k, v
        onnx.save_model(m1, str(a.out))
    summary(a.out)


if __name__ == "__main__":
    main()
