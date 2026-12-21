"""Store an fp32 ONNX encoder's linear layers as symmetric 4-bit MatMulNBits (#114).

    python quant4.py IN.onnx OUT.onnx [--block 32] [--scales rtn|mse] [--imatrix STATS.npz]
                     [--no-bf16] [--level 4] [--bits 4|2] [--keep REGEX] [--eight REGEX]

Every MatMul whose weight is a 2-D initializer, and every 1-D Conv with kernel 1 and group 1 (a conformer's
pointwise convolutions, rewritten as Transpose → MatMul → Transpose; ONNX Runtime cancels the transposes
against their neighbours), becomes a `com.microsoft` MatMulNBits:

- **Symmetric, no zero-point input** (the default zero point 2^(bits-1)), per block of `--block` weights
  along K, one fp32 scale per block. ONNX Runtime 1.28 packs these for its fast kernels: KleidiAI's 4-bit
  kernels on arm64 (#110), the int8 VNNI ones on x86. `--level 4` (accuracy_level, the default) has it
  quantize the activations to int8 per block (CompInt8), which those kernels need.
- **Scales.** `rtn`: round to nearest with the block's largest-magnitude weight at -8 (llama.cpp's q4_0).
  `mse`: per block, the scale from a grid of clipping ratios (both signs) and its least-squares refit that
  gives the smallest squared error, weighted per input channel by `--imatrix` (the mean square of each
  layer's input over calibration audio, from `calib.py`) when given.
- **bf16 scales** (default): every scale is rounded to bfloat16 before the weights are rounded against it.
  Arm's KleidiAI kernels keep their scales in bf16, so the file then decodes the same on a phone as on
  the host. A weight that is already a few levels times a bf16-exact scale (Moondream's ternary Parakeet
  Redux, `redux.py`) comes out exact either way when `mse` can find that scale.
- `--keep REGEX`: layers whose name matches stay as they are (fp32).
- `--eight REGEX`: layers whose name matches become 8-bit MatMulNBits instead (round to nearest, the block's
  largest-magnitude weight at -128), for a mixed 4/8-bit file (#230: the Cohere Nano's sensitive layers).
- **Positional table.** NeMo's export stores the relative positional encoding as a constant (41 MB of
  fp32 for Parakeet, 10% of a 4-bit file). It becomes the few nodes that compute it (`compute_pos_table`),
  which ONNX Runtime folds back into a constant at load; `--keep-pos-table` leaves it stored.
- `--bits 2`: 2-bit instead (blocks of 32/64/128 only; ORT 1.28's 2-bit kernel is slow on Arm, #110).

Writes OUT.onnx (one file, unless the weights left unquantized pass protobuf's 2 GB limit: then also
OUT.onnx.data) and prints a JSON report: layers quantized, their relative weight error (‖Ŵ - W‖ / ‖W‖
over all quantized weights) and the size of OUT.onnx. Graphs with subgraphs (If, Loop) are refused.
"""

import argparse
import json
import re
import sys
from pathlib import Path

import numpy as np
import onnx
from onnx import helper, numpy_helper

GRID = np.concatenate([np.arange(1.0, 6.0), np.arange(6.0, 9.01, 0.25)])  # |largest weight| / scale


def bf16(x: np.ndarray) -> np.ndarray:
    """Round float32 to the nearest bfloat16 (ties to even), returned as float32."""
    u = np.ascontiguousarray(x, np.float32).view(np.uint32)
    u = (u + 0x7FFF + ((u >> 16) & 1)) & 0xFFFF0000
    return u.view(np.float32)


def quantize(w: np.ndarray, block: int, bits: int, method: str, imp: np.ndarray | None, round_bf16: bool):
    """w: [K, N] fp32 (x @ w). Returns q [N, K//block, block] in [0, 2^bits), scales [N, K//block], ŵ [K, N]."""
    k, n = w.shape
    lo, hi = -(1 << (bits - 1)), (1 << (bits - 1)) - 1
    wb = np.ascontiguousarray(w.T).reshape(n, k // block, block)
    ib = np.ones((1, k // block, block), np.float32) if imp is None else imp.reshape(1, k // block, block).astype(np.float32)
    rnd = (lambda s: bf16(s)) if round_bf16 else (lambda s: s.astype(np.float32))
    # the signed weight of largest magnitude in each block
    idx = np.abs(wb).argmax(-1)[..., None]
    wmax = np.take_along_axis(wb, idx, -1)[..., 0]
    wmax = np.where(wmax == 0, np.float32(1e-30), wmax)

    def fit(s):
        s = rnd(s)
        s = np.where(s == 0, np.float32(1e-30), s)
        q = np.clip(np.rint(wb / s[..., None]), lo, hi)
        err = (((q * s[..., None]) - wb) ** 2 * ib).sum(-1)
        return s, q, err

    best_s, best_q, best_e = fit(wmax / lo)  # rtn: the largest weight lands on the most negative level
    if method == "mse":
        for r in GRID:
            for sign in (1.0, -1.0):
                s, q, e = fit(sign * np.abs(wmax) / r)
                # least-squares scale for these levels, then re-round against it
                num, den = (q * wb * ib).sum(-1), (q * q * ib).sum(-1)
                s2, q2, e2 = fit(np.where(den > 0, num / np.where(den > 0, den, 1), s))
                for s_, q_, e_ in ((s, q, e), (s2, q2, e2)):
                    better = e_ < best_e
                    best_e = np.where(better, e_, best_e)
                    best_s = np.where(better, s_, best_s)
                    best_q = np.where(better[..., None], q_, best_q)
    deq = (best_q * best_s[..., None]).reshape(n, k).T
    return (best_q - lo).astype(np.uint8), best_s.astype(np.float32), deq.astype(np.float32)


def pack(q: np.ndarray, bits: int) -> np.ndarray:
    """[N, blocks, block] values → [N, blocks, block*bits/8] uint8, element 0 in the low bits."""
    per = 8 // bits
    out = np.zeros(q.shape[:-1] + (q.shape[-1] // per,), np.uint8)
    for i in range(per):
        out |= (q[..., i::per] << (bits * i)).astype(np.uint8)
    return out


def conv_to_matmul(g, inits) -> int:
    """Rewrite every 1-D Conv with kernel 1, group 1 and an initializer weight as Transpose → MatMul → Transpose."""
    nodes, n = [], 0
    for node in g.node:
        attrs = {a.name: helper.get_attribute_value(a) for a in node.attribute}
        w = inits.get(node.input[1]) if node.op_type == "Conv" else None
        if w is None or len(w.dims) != 3 or w.dims[2] != 1 or attrs.get("group", 1) != 1 \
                or any(attrs.get("pads", [0])) or any(s != 1 for s in attrs.get("strides", [1])):
            nodes.append(node)
            continue
        tag = node.name
        wt = numpy_helper.to_array(w)[:, :, 0].T.copy()  # [C_in, C_out]
        g.initializer.append(numpy_helper.from_array(wt, f"{tag}/w"))
        inits[f"{tag}/w"] = g.initializer[-1]
        mm_out = f"{tag}/mm"
        nodes += [helper.make_node("Transpose", [node.input[0]], [f"{tag}/xt"], perm=[0, 2, 1], name=f"{tag}/t_in"),
                  helper.make_node("MatMul", [f"{tag}/xt", f"{tag}/w"], [mm_out], name=f"{tag}/MatMul")]
        if len(node.input) > 2 and node.input[2]:
            nodes.append(helper.make_node("Add", [mm_out, node.input[2]], [f"{tag}/b"], name=f"{tag}/bias"))
            mm_out = f"{tag}/b"
        nodes.append(helper.make_node("Transpose", [mm_out], [node.output[0]], perm=[0, 2, 1], name=f"{tag}/t_out"))
        n += 1
    del g.node[:]
    g.node.extend(nodes)
    return n


def fit_pos_table(table: np.ndarray) -> np.ndarray | None:
    """The div term of NeMo's RelPositionalEncoding table [1, 2L-1, d] (rows: positions L-1 … -(L-1); columns
    sin(p·div), cos(p·div) interleaved), or None if `table` isn't one.

    div = exp(-ln(10000)·2i/d) in float32 differs by an ulp between libraries, which moves sin(p·div) by up
    to 5e-4 at p = 5000, so each div is taken from its float32 neighbours as the one that reproduces the
    table's column; the rebuilt table must then match to 1e-6."""
    length, d = (table.shape[1] + 1) // 2, table.shape[2]
    pos = np.arange(length - 1, -length, -1, dtype=np.float32)[:, None]
    div = np.exp(np.arange(0, d, 2, dtype=np.float32) * np.float32(-(np.log(10000.0) / d))).astype(np.float32)
    cands, up, dn = [div], div, div
    for _ in range(4):
        up, dn = np.nextafter(up, np.float32(np.inf)), np.nextafter(dn, np.float32(-np.inf))
        cands += [up, dn]
    cands = np.stack(cands)
    errs = np.stack([np.abs(np.sin(pos * c) - table[0, :, 0::2]).max(0) for c in cands])
    div = cands[errs.argmin(0), np.arange(d // 2)]
    pe = np.empty(table.shape[1:], np.float32)
    pe[:, 0::2], pe[:, 1::2] = np.sin(pos * div), np.cos(pos * div)
    return div if np.abs(pe - table[0]).max() <= 1e-6 else None


def compute_pos_table(g) -> int:
    """Replace a stored relative positional table (NeMo's, 41 MB for Parakeet) by the nodes that compute it.

    ONNX Runtime folds them into the same constant when it loads the model, so only the download shrinks.
    A table is replaced only if `fit_pos_table` can rebuild it (to an ulp: sin and cos differ by about one
    between libraries)."""
    nodes, n = [], 0
    for node in g.node:
        t = node.attribute[0].t if node.op_type == "Constant" and node.attribute[0].name == "value" else None
        if t is None or len(t.dims) != 3 or t.dims[0] != 1 or t.dims[1] % 2 == 0 or t.dims[2] % 2 \
                or t.dims[1] * t.dims[2] < 1 << 20:
            nodes.append(node)
            continue
        table = numpy_helper.to_array(t)
        div = fit_pos_table(table) if table.dtype == np.float32 else None
        if div is None:
            nodes.append(node)
            continue
        length, d = (t.dims[1] + 1) // 2, t.dims[2]
        tag, c = node.name, lambda name, v: helper.make_node("Constant", [], [name], value=numpy_helper.from_array(v, name))
        nodes += [c(f"{tag}/start", np.array(length - 1, np.float32)), c(f"{tag}/limit", np.array(-length, np.float32)),
                  c(f"{tag}/delta", np.array(-1, np.float32)), c(f"{tag}/ax", np.array([1], np.int64)),
                  c(f"{tag}/ax2", np.array([2], np.int64)), c(f"{tag}/div", div[None]),
                  c(f"{tag}/shape", np.array([1, 2 * length - 1, d], np.int64)),
                  helper.make_node("Range", [f"{tag}/start", f"{tag}/limit", f"{tag}/delta"], [f"{tag}/pos"]),
                  helper.make_node("Unsqueeze", [f"{tag}/pos", f"{tag}/ax"], [f"{tag}/pos2"]),
                  helper.make_node("Mul", [f"{tag}/pos2", f"{tag}/div"], [f"{tag}/arg"]),
                  helper.make_node("Sin", [f"{tag}/arg"], [f"{tag}/sin"]),
                  helper.make_node("Cos", [f"{tag}/arg"], [f"{tag}/cos"]),
                  helper.make_node("Unsqueeze", [f"{tag}/sin", f"{tag}/ax2"], [f"{tag}/sin3"]),
                  helper.make_node("Unsqueeze", [f"{tag}/cos", f"{tag}/ax2"], [f"{tag}/cos3"]),
                  helper.make_node("Concat", [f"{tag}/sin3", f"{tag}/cos3"], [f"{tag}/sc"], axis=2),
                  helper.make_node("Reshape", [f"{tag}/sc", f"{tag}/shape"], list(node.output))]
        n += 1
    del g.node[:]
    g.node.extend(nodes)
    return n


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("src", type=Path)
    ap.add_argument("dst", type=Path)
    ap.add_argument("--block", type=int, default=32)
    ap.add_argument("--bits", type=int, choices=(2, 4), default=4)
    ap.add_argument("--scales", choices=("rtn", "mse"), default="mse")
    ap.add_argument("--imatrix", type=Path, help="calib.py's per-layer input mean squares (.npz)")
    ap.add_argument("--no-bf16", action="store_true", help="keep fp32 scales")
    ap.add_argument("--level", type=int, default=4, help="MatMulNBits accuracy_level")
    ap.add_argument("--keep", help="regex: layers to leave fp32")
    ap.add_argument("--eight", help="regex: layers to store as 8-bit instead")
    ap.add_argument("--keep-pos-table", action="store_true", help="leave a stored positional table stored")
    args = ap.parse_args()

    m = onnx.load(str(args.src))
    g = m.graph
    if any(a.type in (onnx.AttributeProto.GRAPH, onnx.AttributeProto.GRAPHS) for nd in g.node for a in nd.attribute):
        raise SystemExit("graphs with subgraphs (If, Loop) aren't supported")
    if next(o.version for o in m.opset_import if o.domain in ("", "ai.onnx")) < 13:
        raise SystemExit("needs opset 13 or later (the computed positional table's Unsqueeze)")
    inits = {i.name: i for i in g.initializer}
    convs = conv_to_matmul(g, inits)
    pos_tables = 0 if args.keep_pos_table else compute_pos_table(g)
    imatrix = dict(np.load(args.imatrix)) if args.imatrix else {}
    nodes, done, kept, eight, err2, ref2 = [], [], [], [], 0.0, 0.0
    for node in g.node:
        w = inits.get(node.input[1]) if node.op_type == "MatMul" else None
        if w is None or len(w.dims) != 2:
            nodes.append(node)
            continue
        if args.keep and re.search(args.keep, node.name):
            kept.append(node.name)
            nodes.append(node)
            continue
        wf = numpy_helper.to_array(w).astype(np.float32)
        k, n = wf.shape
        if k % args.block:
            raise SystemExit(f"{node.name}: K={k} is not a multiple of {args.block}")
        imp = imatrix.get(node.name)
        bits, scales = (8, "rtn") if args.eight and re.search(args.eight, node.name) else (args.bits, args.scales)
        if bits == 8:
            eight.append(node.name)
        q, s, deq = quantize(wf, args.block, bits, scales, imp, not args.no_bf16)
        err2 += float(((deq - wf) ** 2).sum())
        ref2 += float((wf ** 2).sum())
        tag = node.name
        g.initializer.extend([numpy_helper.from_array(pack(q, bits), f"{tag}/q"),
                              numpy_helper.from_array(s.reshape(-1), f"{tag}/scales")])
        nodes.append(helper.make_node("MatMulNBits", [node.input[0], f"{tag}/q", f"{tag}/scales"], list(node.output),
                                      name=f"{tag}/q{bits}", domain="com.microsoft", K=k, N=n, bits=bits,
                                      block_size=args.block, accuracy_level=args.level))
        done.append(tag)
        print(f"{tag} [{k}, {n}] rel err {np.linalg.norm(deq - wf) / np.linalg.norm(wf):.4f}"
              + (" (imatrix)" if imp is not None else ""), file=sys.stderr, flush=True)
    del g.node[:]
    g.node.extend(nodes)
    used = {i for nd in g.node for i in nd.input}  # top-level graph only: main() refuses subgraphs
    keep = [i for i in g.initializer if i.name in used]
    del g.initializer[:]
    g.initializer.extend(keep)
    if not any(o.domain == "com.microsoft" for o in m.opset_import):
        m.opset_import.append(helper.make_opsetid("com.microsoft", 1))
    p = m.metadata_props.add()
    p.key, p.value = "quant4", json.dumps({"bits": args.bits, "block": args.block, "scales": args.scales,
                                           "imatrix": bool(imatrix), "bf16": not args.no_bf16, "level": args.level,
                                           **({"eight": args.eight} if args.eight else {})})
    big = sum(len(i.raw_data) for i in g.initializer) > 1_900_000_000  # protobuf's 2 GB limit (most layers kept)
    Path(str(args.dst) + ".data").unlink(missing_ok=True)  # onnx appends to an existing data file
    onnx.save(m, str(args.dst), save_as_external_data=big, location=args.dst.name + ".data")
    print(json.dumps({"quantized": len(done), "eight_bit": len(eight), "convs_rewritten": convs,
                      "pos_tables_computed": pos_tables, "kept": kept,
                      "imatrix_layers": sum(1 for t in done if t in imatrix),
                      "rel_weight_error": (err2 / ref2) ** 0.5 if ref2 else 0.0,
                      "bytes": args.dst.stat().st_size}, indent=1))


if __name__ == "__main__":
    main()
