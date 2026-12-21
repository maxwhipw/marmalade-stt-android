"""Compute a Canary decoder's cross-attention keys and values once per utterance, in the encoder (#117).

    python cross_kv.py ENCODER DECODER OUT_DIR [--logits int8]

Both Canary engines' int8 decoders (export.py's for Canary 1B v2, k2-fsa's for Canary 180M Flash) take the
encoder states and the encoder mask at every step and project them again to every layer's keys and values:
16 (8 for 180M) int8 projections of a (1, T, 1024) tensor per token, though they depend only on the audio.
On a Pixel 6a that was 42 % of Canary 1B v2's decoder time (docs/benchmarks/2026-10-partial-retrain-spike.md).

This moves them, unchanged, from the decoder graph to the end of the encoder graph:

- the moved part is every decoder node whose inputs come only from `enc_states`, `enc_mask`, weights and
  constants, and that depends on one of the two: the activation quantization of the encoder states, the K and V
  projections, their head reshapes and transposes (and K's scaling), and the mask's attention bias;
- the tensors where that part meets the rest of the decoder become encoder outputs and decoder inputs, named
  `cross_k_<layer>`, `cross_v_<layer>` and `cross_mask`;
- the weights go with the nodes (the decoder shrinks by what the encoder grows), and nothing else changes:
  same nodes, same quantization, same order of operations. The encoder keeps its three outputs first.

The app's sherpa-onnx patch 0011 feeds every decoder input after the cached states from the encoder output
of the same name, so the original files (`enc_states`, `enc_mask`) and these load alike. The outputs are
named after the inputs with `.kv` (`encoder.kv.int8.onnx`, `decoder.kv.int8.onnx`; `encoder.kv.q4.onnx` from
#114's 4-bit encoder, whose moved nodes are the decoder's int8 ones all the same): they need that patch, and
the app keeps the old names for the files phones installed before (SttEngineDescriptor.previousFiles).

`--logits int8` also applies logits_rewrite.py's int8 output projection (MatMulInteger on the stored table).

The moved nodes must mean the same at the encoder's opset (the 180M encoder is opset 14, its decoder 18): each
op's schema at the encoder's opset must accept the node's attributes and inputs, or the script stops. It then
checks the result against the input pair: a greedy decode of a few steps on random features, fed alike to
both, must give the same logits (the largest difference is printed).
"""

import argparse
import shutil
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, defs, helper

SOURCES = ("enc_states", "enc_mask")
PREFIX = "decoder."  # names the moved nodes, weights and tensors get in the encoder graph


def utterance_constant(dec: onnx.GraphProto) -> tuple[list, set]:
    """The decoder nodes that depend on the encoder's outputs and on nothing per step, in graph order,
    and the names of the weights and constants they read."""
    weights = {i.name for i in dec.initializer} | {o for n in dec.node if n.op_type == "Constant" for o in n.output}
    moved, produced, reads = [], set(SOURCES), set()
    for n in dec.node:  # topologically sorted (onnx.checker)
        ins = [i for i in n.input if i]
        if n.op_type != "Constant" and ins and all(i in weights or i in produced for i in ins) \
                and any(i in produced for i in ins):
            moved.append(n)
            produced.update(n.output)
            reads.update(i for i in ins if i in weights)
    return moved, reads


def frontier_names(dec: onnx.GraphProto, moved: list) -> dict:
    """{tensor: new name} for the moved part's outputs that the rest of the decoder reads."""
    moved_ids = {id(n) for n in moved}
    out = set(SOURCES) | {o for n in moved for o in n.output}
    rest = [n for n in dec.node if id(n) not in moved_ids]
    producer = {o: n for n in dec.node for o in n.output}
    crossing = []
    for n in rest:
        crossing += [i for i in n.input if i in out and i not in crossing]
    assert not any(o.name in out for o in dec.output), "a decoder output depends only on the encoder"
    keys, values, masks, other = [], [], [], []
    for t in crossing:
        users = [n for n in rest if t in n.input]
        mm = [n for n in users if n.op_type == "MatMul" and n.input[1] == t]
        if t in SOURCES:
            other.append(t)
        elif mm and len(mm) == len(users):
            # attention: softmax(Q · K) · V, so V's MatMul reads the Softmax
            a = producer.get(mm[0].input[0])
            (values if a is not None and a.op_type == "Softmax" else keys).append(t)
        else:
            masks.append(t)
    assert len(keys) == len(values), (keys, values)
    names = {t: t for t in other}
    names.update({t: f"cross_k_{i}" for i, t in enumerate(keys)})
    names.update({t: f"cross_v_{i}" for i, t in enumerate(values)})
    names.update({t: "cross_mask" if len(masks) == 1 else f"cross_mask_{i}" for i, t in enumerate(masks)})
    return names


def value_type(dec: onnx.ModelProto, name: str) -> onnx.TypeProto:
    known = {v.name: v.type for v in [*dec.graph.value_info, *dec.graph.input, *dec.graph.output]}
    if name not in known:
        inferred = onnx.shape_inference.infer_shapes(dec)
        known.update({v.name: v.type for v in inferred.graph.value_info})
    t = onnx.TypeProto()
    t.CopyFrom(known[name])
    for d in t.tensor_type.shape.dim:  # the decoder's symbolic dims mean nothing in the encoder graph
        if not d.HasField("dim_value"):
            d.dim_param = "T"
    return t


def lower_shape(nodes: list, version: int) -> tuple[list, list]:
    """Shape's start/end attributes are opset 15: below that, Shape then Slice (the same values)."""
    if version >= 15:
        return nodes, []
    out, consts = [], []
    for n in nodes:
        attrs = {a.name: a.i for a in n.attribute}
        if n.op_type != "Shape" or not attrs:
            out.append(n)
            continue
        full, se = n.output[0] + "_full", n.output[0] + "_slice"
        consts += [helper.make_tensor(se + "_starts", TensorProto.INT64, [1], [attrs.get("start", 0)]),
                   helper.make_tensor(se + "_ends", TensorProto.INT64, [1], [attrs.get("end", 2**62)])]
        out += [helper.make_node("Shape", [n.input[0]], [full], name=n.name),
                helper.make_node("Slice", [full, se + "_starts", se + "_ends"], [n.output[0]], name=n.name + "_slice")]
    return out, consts


def check_opset(nodes: list, version: int) -> None:
    for n in nodes:
        assert n.domain in ("", "ai.onnx"), n
        s = defs.get_schema(n.op_type, version)
        extra = {a.name for a in n.attribute} - set(s.attributes)
        assert not extra and len(n.input) <= s.max_input, f"{n.op_type} at opset {version}: {n.name}"


def split(enc: onnx.ModelProto, dec: onnx.ModelProto) -> tuple[onnx.ModelProto, onnx.ModelProto]:
    g, eg = dec.graph, enc.graph
    assert [o.name for o in eg.output][:3] == ["enc_states", "enc_len", "enc_mask"], eg.output
    assert [i.name for i in g.input][-2:] == list(SOURCES), g.input
    moved, reads = utterance_constant(g)
    names = frontier_names(g, moved)
    version = next(o.version for o in enc.opset_import if o.domain in ("", "ai.onnx"))
    nodes, slice_consts = lower_shape(moved, version)
    check_opset(nodes, version)

    # The encoder: the moved nodes (and the constants they read), renamed into the decoder's namespace.
    def rn(t):
        return t if t in SOURCES or not t else PREFIX + t

    consts = [n for n in g.node if n.op_type == "Constant" and n.output[0] in reads]
    for n in [*consts, *nodes]:
        c = onnx.NodeProto()
        c.CopyFrom(n)
        c.name = PREFIX + n.name
        c.input[:] = [rn(i) for i in n.input]
        c.output[:] = [rn(o) for o in n.output]
        eg.node.append(c)
    for w in [*g.initializer, *slice_consts]:
        if w.name in reads or w in slice_consts:
            c = onnx.TensorProto()
            c.CopyFrom(w)
            c.name = PREFIX + w.name
            eg.initializer.append(c)
    new_inputs = []
    for t, name in names.items():
        typ = value_type(dec, t)
        new_inputs.append(helper.make_value_info(name, typ))
        if t not in SOURCES:
            eg.node.append(helper.make_node("Identity", [rn(t)], [name], name=f"{PREFIX}{name}"))
            eg.output.append(helper.make_value_info(name, typ))

    # The decoder: the rest, reading the new inputs; weights nobody reads any more go.
    moved_ids = {id(n) for n in moved}
    rest = [n for n in g.node if id(n) not in moved_ids]
    for n in rest:
        n.input[:] = [names.get(i, i) for i in n.input]
    used = {i for n in rest for i in n.input}
    rest = [n for n in rest if n.op_type != "Constant" or n.output[0] in used]
    del g.node[:]
    g.node.extend(rest)
    keep = [w for w in g.initializer if w.name in used]
    del g.initializer[:]
    g.initializer.extend(keep)
    mems = [i for i in g.input if i.name not in SOURCES]
    del g.input[:]
    g.input.extend([*mems, *new_inputs])
    # Shapes of the tensors that are still there: ORT's Gemm and SkipLayerNormalization fusions need them, and
    # without those the decoder rounds differently from the original.
    alive = {o for n in rest for o in n.output}
    vi = [v for v in g.value_info if v.name in alive]
    del g.value_info[:]
    g.value_info.extend(vi)
    onnx.checker.check_model(enc)
    onnx.checker.check_model(dec)
    return enc, dec


def greedy_logits(enc: Path, dec: Path, feats: np.ndarray, steps: int) -> list:
    """sherpa-onnx's Canary loop, simplified: the decoder inputs after the cached states come from the
    encoder outputs of the same name (what patch 0011 does). Tokens: a few fixed ones, then the argmax."""
    import onnxruntime as ort

    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 4
    se, sd = (ort.InferenceSession(str(p), opts, providers=["CPUExecutionProvider"]) for p in (enc, dec))
    outs = dict(zip([o.name for o in se.get_outputs()],
                    se.run(None, {"x": feats, "x_len": np.array([feats.shape[1]], np.int64)})))
    names = [i.name for i in sd.get_inputs()]
    mems = [n for n in names if n.startswith("decoder_mems_list_")]
    state = {m: np.zeros((1, 0, 1024), np.float32) for m in mems}
    logits, tok = [], 3
    for pos in range(steps):
        r = sd.run(None, {"decoder_input_ids": np.array([[tok, pos]], np.int32), **state,
                          **{n: outs[n] for n in names[1 + len(mems):]}})
        logits.append(r[0])
        state = dict(zip(mems, r[1:]))
        tok = [3, 50, 400, 7][pos] if pos < 4 else int(r[0].argmax())
    return logits


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("encoder", type=Path)
    ap.add_argument("decoder", type=Path)
    ap.add_argument("out", type=Path, help="directory for the two files, named after the inputs with .kv: "
                    "encoder.int8.onnx -> encoder.kv.int8.onnx, encoder.q4.onnx -> encoder.kv.q4.onnx (and tokens.txt)")
    ap.add_argument("--logits", choices=["int8"], help="also rewrite the output projection (logits_rewrite.py)")
    ap.add_argument("--steps", type=int, default=12)
    args = ap.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    enc, dec = split(onnx.load(str(args.encoder)), onnx.load(str(args.decoder)))
    if args.logits:
        from logits_rewrite import rewrite

        dec = rewrite(dec, args.logits)
    e_out, d_out = (args.out / p.name.replace(".", ".kv.", 1) for p in (args.encoder, args.decoder))
    onnx.save(enc, str(e_out))
    onnx.save(dec, str(d_out))
    tokens = args.decoder.with_name("tokens.txt")
    if tokens.is_file():
        shutil.copy(tokens, args.out / "tokens.txt")
    print("moved to the encoder:", [o.name for o in enc.graph.output][3:])
    rng = np.random.default_rng(117)
    feat_dim = int(next(p.value for p in enc.metadata_props if p.key == "feat_dim"))
    feats = rng.standard_normal((1, 600, feat_dim)).astype(np.float32)
    a = greedy_logits(args.encoder, args.decoder, feats, args.steps)
    b = greedy_logits(e_out, d_out, feats, args.steps)
    diff = max(float(np.abs(x - y).max()) for x, y in zip(a, b))
    same = all(int(x.argmax()) == int(y.argmax()) for x, y in zip(a, b))
    print(f"{args.steps} steps on 6 s of random features: max |logit diff| {diff:.3g}, same argmax: {same}")
    for p in (e_out, d_out):
        print(f"{p}: {p.stat().st_size} bytes")


if __name__ == "__main__":
    main()
