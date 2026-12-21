"""Rewrite the Canary 1B v2 decoder's output projection so it stops dequantizing 16 M weights per token (#115).

    python logits_rewrite.py IN_DECODER OUT_DECODER --mode fp32|int8

`export.py`'s int8 decoder stores the output projection (`log_softmax.mlp.layer0.weight`, 16384 × 1024) as
uint8 behind a Transpose and a DequantizeLinear whose output feeds a plain fp32 MatMul. ONNX Runtime runs that
DequantizeLinear on every decoder step: on a Pixel 6a 6.9 ms per token for the dequantization and 11 ms for
the fp32 product, about a fifth of the decoder's time (docs/benchmarks/2026-10-partial-retrain-spike.md).

- `fp32`: the dequantized weight becomes an fp32 initializer, computed once here with the same formula; the
  logits match within float rounding (6e-5 here; ORT packs a constant weight differently). The uint8 table stays
  for the embedding, so the file grows by 67 MB, and the product stays fp32.
- `int8`: the activation is quantized per step (DynamicQuantizeLinear) and multiplied with the same uint8
  table by MatMulInteger, as every other projection of the file already is, in the table's stored
  orientation ((W · xᵀ)ᵀ), so the file doesn't grow. The logits change by the activation's quantization only.

`--pad-to-source` pads the output to the input's exact size, so the debug benchmark can run it in place of the
installed file (the installer checks sizes).

Everything else in the graph is untouched. Prints the largest logit difference against the input file over a
few decoder steps on random encoder states.
"""

import argparse
from pathlib import Path

import numpy as np
import onnx
from onnx import helper, numpy_helper


def rewrite(model: onnx.ModelProto, mode: str) -> onnx.ModelProto:
    g = model.graph
    inits = {i.name: i for i in g.initializer}
    dq = next(n for n in g.node if n.op_type == "DequantizeLinear" and n.input[1] == "log_softmax.mlp.layer0.weight_scale")
    mm = next(n for n in g.node if n.op_type == "MatMul" and dq.output[0] in n.input)
    assert list(mm.input).index(dq.output[0]) == 1, "weight must be the MatMul's B"
    nodes = list(g.node)
    # The stored weight is (16384, 1024); a Transpose node turns it into the MatMul's (1024, 16384).
    tr = next(n for n in nodes if dq.input[0] in n.output)
    assert tr.op_type == "Transpose" and tr.input[0] in inits, tr
    wq = numpy_helper.to_array(inits[tr.input[0]]).T.copy()
    scale = numpy_helper.to_array(inits[dq.input[1]])
    zp = numpy_helper.to_array(inits[dq.input[2]])
    assert scale.size == 1 and zp.size == 1, "per-tensor quantization only: the int8 path's math assumes it"
    nodes.remove(dq)
    nodes.remove(tr)
    if mode == "fp32":
        w = ((wq.astype(np.int32) - zp.astype(np.int32)) * scale).astype(np.float32)
        g.initializer.append(numpy_helper.from_array(w, dq.output[0]))
    else:
        # logits = x · Wᵀ with W the stored (16384, 1024) uint8 table (shared with the embedding), computed as
        # (W · xᵀ)ᵀ so no transposed copy is stored.
        w_name = tr.input[0]
        x = mm.input[0]
        new = [
            helper.make_node("DynamicQuantizeLinear", [x], [x + "_q", x + "_qs", x + "_qzp"], name="logits_dq"),
            # x is (1, 1, 1024): one token. As a (1024, 1) column, and the (16384, 1) result back to (1, 1, 16384).
            helper.make_node("Reshape", [x + "_q", "logits_col"], [x + "_qT"], name="logits_xT"),
            helper.make_node("MatMulInteger", [w_name, x + "_qT", dq.input[2], x + "_qzp"], ["logits_i32T"],
                             name="logits_matmulinteger"),
            helper.make_node("Reshape", ["logits_i32T", "logits_row"], ["logits_i32"], name="logits_T"),
            helper.make_node("Cast", ["logits_i32"], ["logits_f32"], to=onnx.TensorProto.FLOAT, name="logits_cast"),
            helper.make_node("Mul", [x + "_qs", dq.input[1]], ["logits_scale"], name="logits_scale"),
            helper.make_node("Mul", ["logits_f32", "logits_scale"], [mm.output[0]], name="logits_mul"),
        ]
        g.initializer.extend([numpy_helper.from_array(np.array([-1, 1], np.int64), "logits_col"),
                              numpy_helper.from_array(np.array([1, 1, -1], np.int64), "logits_row")])
        at = nodes.index(mm)
        nodes[at : at + 1] = new
    del g.node[:]
    g.node.extend(nodes)
    if not any(tr.input[0] in n.input for n in nodes):  # the embedding's Gather shares it (tied weights)
        g.initializer.remove(inits[tr.input[0]])
    onnx.checker.check_model(model)
    return model


def pad_to(model: onnx.ModelProto, size: int) -> None:
    """Make the serialized model exactly `size` bytes (the app's installer checks each file's catalog size):
    shorten node names if it is too big, then fill a `pad` metadata entry. A debug-bench aid only."""
    if model.ByteSize() > size - 8:
        for i, n in enumerate(model.graph.node):
            n.name = f"n{i}"
    assert model.ByteSize() <= size - 8, (model.ByteSize(), size)
    entry = model.metadata_props.add()
    entry.key, entry.value = "pad", ""
    entry.value = "x" * (size - model.ByteSize())
    while model.ByteSize() > size:  # the length prefixes grew by a byte or two
        entry.value = entry.value[:-1]
    assert model.ByteSize() == size, (model.ByteSize(), size)


def max_logit_diff(a: Path, b: Path, steps: int = 4) -> float:
    import onnxruntime as ort

    sa, sb = (ort.InferenceSession(str(p), providers=["CPUExecutionProvider"]) for p in (a, b))
    rng = np.random.default_rng(0)
    t = 120
    feeds = {"enc_states": rng.standard_normal((1, t, 1024)).astype(np.float32),
             "enc_mask": np.ones((1, t), bool)}
    mems = [i.name for i in sa.get_inputs() if i.name.startswith("decoder_mems")]
    worst, state = 0.0, {m: np.zeros((1, 0, 1024), np.float32) for m in mems}
    for pos, tok in enumerate([3, 50, 400, 1000][:steps]):
        f = dict(feeds, decoder_input_ids=np.array([[tok, pos]], np.int32), **state)
        oa, ob = sa.run(None, f), sb.run(None, f)
        worst = max(worst, float(np.abs(oa[0] - ob[0]).max()))
        state = dict(zip(mems, oa[1:]))
    return worst


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("src", type=Path)
    ap.add_argument("dst", type=Path)
    ap.add_argument("--mode", choices=["fp32", "int8"], required=True)
    ap.add_argument("--pad-to-source", action="store_true",
                    help="pad the output to the input file's size, so the app's installer takes it in place")
    args = ap.parse_args()
    model = rewrite(onnx.load(str(args.src)), args.mode)
    if args.pad_to_source:
        pad_to(model, args.src.stat().st_size)
    onnx.save(model, str(args.dst))
    print(f"{args.dst}: {args.dst.stat().st_size} bytes, max |logit diff| {max_logit_diff(args.src, args.dst):.3g}")


if __name__ == "__main__":
    main()
