"""Re-package FluidVoice's Fluid Speech Mini ONNX build as sherpa-onnx NeMo transducer files (#107).

    python wrap.py --work DIR

Fluid Speech Mini (https://huggingface.co/FluidVoice-Labs/fluid-speech-mini-onnx, CC-BY-4.0) is Parakeet
Ultra with a fine-tuned, 2/4-bit encoder; its decoder and joint network are Ultra's. FluidVoice ships it
as four ONNX graphs with their own interfaces, run by their `transcribe.py`:

- `frontend.onnx`: the conv subsampling (input_features [1, T, 128], attention_mask [1, T] ->
  hidden_states [1, T/8, 1024]). It is not a feature extractor: transcribe.py computes the log-mel
  features in NumPy, the same features as transformers' ParakeetFeatureExtractor (NeMo's recipe).
- `encoder.onnx` (+ `.data`): the 24 conformer layers (hidden_states, length -> encoder_out
  [1, T/8, 1024]), every linear layer a `com.microsoft` `MatMulNBits` (118 at 2 bits, 146 at 4 bits,
  blocks of 256, accuracy_level 0).
- `decoder.onnx`: the LSTM prediction network with the joint's decoder projection folded in
  (token [1, 1], h_in, c_in -> decoder_out [1, 640], h_out, c_out).
- `joint.onnx`: encoder projection + head (encoder_frame [1, 1024], decoder_out [1, 640] -> logits
  [1, 8198]: 8193 tokens and 5 TDT durations).

sherpa-onnx's NeMo transducer (offline-transducer-nemo-model.cc) wants k2-fsa's export interface instead,
so this wraps each graph in a few glue nodes and changes no weight:

- encoder.onnx: audio_signal [N, 128, T] + length -> transpose and mask, frontend, encoder (with the
  subsampled length, ((T - 1) // 2 + 1) three times, as transcribe.py's `subsampled`), transpose ->
  outputs [N, 1024, T'], encoded_lengths; plus the metadata sherpa reads. sherpa computes its own
  NeMo-style fbank, as it does for every Parakeet; that is what the app would feed.
- decoder.onnx: targets int32 [N, 1], target_length, states.1 (h), onnx::Slice_3 (c) -> outputs
  [N, 640, 1], prednet_lengths, states, 162.
- joiner.onnx: encoder_outputs [N, 1024, 1], decoder_outputs [N, 640, 1] -> outputs [N, 1, 1, 8198].

The decoder and joint stay fp32 as published. tokens.txt is written from `tokenizer.json` and must come
out byte-identical to v3's (and Ultra's).

FluidVoice's MatMulNBits nodes take fp32 zero points (one scale and one zero point per row, expanded per
block at run time), and ONNX Runtime 1.28 (the app's) packs weights for its MLAS kernels only with uint8
or default zero points (and 2-bit only in blocks of 32/64/128). So as published every layer runs
`ComputeBUnpacked`: it dequantizes its whole weight matrix to fp32 on every call, then an fp32 GEMM, on
x86 and on arm64 alike. `out-int8compute/` is a variant for the packed kernels instead (`int8_compute`:
the same weights, rewritten exactly, and accuracy_level 4, which quantizes the activations to int8 per
block, so its output is not bit-exact).

Each output encoder is checked against FluidVoice's two graphs run the way transcribe.py runs them, on
the same random features (`parity` in the report). Inputs are pinned by revision and checked by sha256;
downloads send the User-Agent marmalade-research-bot. Nothing here is uploaded anywhere.
"""

import argparse
import hashlib
import json
import shutil
import urllib.request
from pathlib import Path

REPO = "FluidVoice-Labs/fluid-speech-mini-onnx"
REVISION = "fc592620325027419883cf272e70588d8a788c0a"
FILES = {
    "frontend.onnx": "cdbea06631920f25f6183e1389129e9c37106a766c6e130b7f0389b9531b43b7",
    "encoder.onnx": "f8b3a45e71a33b44179a21ef6d6474779747846c4b01c9fd690abcebb88bea86",
    "encoder.onnx.data": "f865c582bec1bd57aa7f2242f3739f38987b7bf471fee4dca7d5c2714eec0747",
    "decoder.onnx": "9ac7e6c22952c242d56df0992ba19489a05b87a8ed37e23798469b9316099af8",
    "joint.onnx": "2e704908834b9f8cc7db88757b8966bac266e19bc00a527c46e9950281205253",
}
TOKENIZER = "tokenizer.json"  # not LFS, so no pinned hash; the tokens.txt made from it must be v3's
V3_TOKENS_SHA256 = "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"  # Ultra's and v3's tokens.txt
# sherpa-onnx treats a NeMo transducer as TDT only when "tdt" is in the `url` metadata.
V3_URL = "https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3"
USER_AGENT = "marmalade-research-bot"
FEAT_DIM, ENC_DIM, PRED_DIM, PRED_LAYERS, VOCAB = 128, 1024, 640, 2, 8192  # VOCAB: without the blank


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def fetch(name: str, expected: str | None, dest_dir: Path) -> Path:
    dest = dest_dir / name
    if not (dest.is_file() and (expected is None or sha256(dest) == expected)):
        url = f"https://huggingface.co/{REPO}/resolve/{REVISION}/{name}"
        print(f"fetch {url}", flush=True)
        part = dest.with_name(name + ".part")
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(req) as r, part.open("wb") as w:
            shutil.copyfileobj(r, w, 1 << 20)
        got = sha256(part)
        if expected is not None and got != expected:
            part.unlink()
            raise SystemExit(f"sha256 mismatch for {name}: {got}")
        part.rename(dest)
    return dest


def wrap(inner, prefix: str, glue_in: list, glue_out: list, inputs: list, outputs: list, opset: int,
         extra_inits=()):
    """One graph: `glue_in` nodes -> `inner` (every name prefixed) -> `glue_out` nodes."""
    import onnx
    from onnx import compose, helper

    inner = compose.add_prefix(inner, prefix)
    g = inner.graph
    graph = helper.make_graph(list(glue_in) + list(g.node) + list(glue_out), "fluid-speech-mini",
                              inputs, outputs, initializer=list(g.initializer) + list(extra_inits))
    domains = {o.domain: o.version for o in inner.opset_import}
    domains[""] = max(domains.get("", 0), opset)
    model = helper.make_model(graph, opset_imports=[helper.make_opsetid(d, v) for d, v in domains.items()],
                              producer_name="marmalade-stt-android tools/fluid/wrap.py")
    model.ir_version = inner.ir_version
    onnx.checker.check_model(model)
    return model


def merge_encoder(frontend, encoder):
    """frontend + encoder as one model with fresh prefixes, joined at hidden_states."""
    from onnx import compose

    fe = compose.add_prefix(frontend, "fe/")
    enc = compose.add_prefix(encoder, "enc/")
    return compose.merge_models(fe, enc, io_map=[("fe/hidden_states", "enc/hidden_states")],
                                producer_name="merge")


def sherpa_encoder(frontend, encoder):
    from onnx import TensorProto as T
    from onnx import helper as h, numpy_helper
    import numpy as np

    inner = merge_encoder(frontend, encoder)
    c = lambda name, v: numpy_helper.from_array(np.array(v, dtype=np.int64), name)
    consts = [c("g/one", 1), c("g/two", 2), c("g/zero", 0), c("g/ax0", [0]), c("g/ax1", [1])]
    glue_in = [
        h.make_node("Transpose", ["audio_signal"], ["x/input_features"], perm=[0, 2, 1]),
        h.make_node("Shape", ["audio_signal"], ["g/t1"], start=2, end=3),
        h.make_node("Squeeze", ["g/t1"], ["g/t"]),
        h.make_node("Range", ["g/zero", "g/t", "g/one"], ["g/range"]),
        h.make_node("Unsqueeze", ["g/range", "g/ax0"], ["g/range2"]),
        h.make_node("Cast", ["length"], ["g/len"], to=T.INT64),
        h.make_node("Unsqueeze", ["g/len", "g/ax1"], ["g/len2"]),
        h.make_node("Less", ["g/range2", "g/len2"], ["g/maskb"]),
        h.make_node("Cast", ["g/maskb"], ["x/attention_mask"], to=T.INT64),
    ]
    sub = "g/len"
    for i in range(3):  # transcribe.py's subsampled(): floor((x - 1) / 2 + 1) per conv, for x >= 1
        glue_in += [h.make_node("Sub", [sub, "g/one"], [f"g/s{i}a"]),
                    h.make_node("Div", [f"g/s{i}a", "g/two"], [f"g/s{i}b"]),
                    h.make_node("Add", [f"g/s{i}b", "g/one"], [f"g/s{i}"])]
        sub = f"g/s{i}"
    glue_in += [h.make_node("Identity", ["x/input_features"], ["m/fe/input_features"]),
                h.make_node("Identity", ["x/attention_mask"], ["m/fe/attention_mask"]),
                h.make_node("Identity", [sub], ["m/enc/length"])]
    glue_out = [h.make_node("Transpose", ["m/enc/encoder_out"], ["outputs"], perm=[0, 2, 1]),
                h.make_node("Identity", [sub], ["encoded_lengths"])]
    inputs = [h.make_tensor_value_info("audio_signal", T.FLOAT, ["N", FEAT_DIM, "T"]),
              h.make_tensor_value_info("length", T.INT64, ["N"])]
    outputs = [h.make_tensor_value_info("outputs", T.FLOAT, ["N", ENC_DIM, "F"]),
               h.make_tensor_value_info("encoded_lengths", T.INT64, ["N"])]
    return wrap(inner, "m/", glue_in, glue_out, inputs, outputs, 20, consts)


def sherpa_decoder(decoder):
    from onnx import TensorProto as T
    from onnx import helper as h, numpy_helper
    import numpy as np

    glue_in = [h.make_node("Cast", ["targets"], ["d/token"], to=T.INT64),
               h.make_node("Identity", ["states.1"], ["d/h_in"]),
               h.make_node("Identity", ["onnx::Slice_3"], ["d/c_in"])]
    glue_out = [h.make_node("Unsqueeze", ["d/decoder_out", "g/ax2"], ["outputs"]),
                h.make_node("Identity", ["target_length"], ["prednet_lengths"]),
                h.make_node("Identity", ["d/h_out"], ["states"]),
                h.make_node("Identity", ["d/c_out"], ["162"])]
    state = ["S", "N", PRED_DIM]
    inputs = [h.make_tensor_value_info("targets", T.INT32, ["N", 1]),
              h.make_tensor_value_info("target_length", T.INT32, ["N"]),
              h.make_tensor_value_info("states.1", T.FLOAT, [PRED_LAYERS, "N", PRED_DIM]),
              h.make_tensor_value_info("onnx::Slice_3", T.FLOAT, [PRED_LAYERS, "N", PRED_DIM])]
    outputs = [h.make_tensor_value_info("outputs", T.FLOAT, ["N", PRED_DIM, 1]),
               h.make_tensor_value_info("prednet_lengths", T.INT32, ["N"]),
               h.make_tensor_value_info("states", T.FLOAT, state),
               h.make_tensor_value_info("162", T.FLOAT, state)]
    return wrap(decoder, "d/", glue_in, glue_out, inputs, outputs, 17,
                [numpy_helper.from_array(np.array([2], dtype=np.int64), "g/ax2")])


def sherpa_joiner(joint):
    from onnx import TensorProto as T
    from onnx import helper as h, numpy_helper
    import numpy as np

    out_dim = joint.graph.output[0].type.tensor_type.shape.dim[-1].dim_value
    glue_in = [h.make_node("Squeeze", ["encoder_outputs", "g/ax2"], ["j/encoder_frame"]),
               h.make_node("Squeeze", ["decoder_outputs", "g/ax2"], ["j/decoder_out"])]
    glue_out = [h.make_node("Reshape", ["j/logits", "g/shape"], ["outputs"])]
    inputs = [h.make_tensor_value_info("encoder_outputs", T.FLOAT, ["N", ENC_DIM, 1]),
              h.make_tensor_value_info("decoder_outputs", T.FLOAT, ["N", PRED_DIM, 1])]
    outputs = [h.make_tensor_value_info("outputs", T.FLOAT, ["N", 1, 1, out_dim])]
    return wrap(joint, "j/", glue_in, glue_out, inputs, outputs, 17,
                [numpy_helper.from_array(np.array([2], dtype=np.int64), "g/ax2"),
                 numpy_helper.from_array(np.array([-1, 1, 1, out_dim], dtype=np.int64), "g/shape")])


def int8_compute(model, accuracy_level: int = 4) -> dict:
    """In place: every MatMulNBits rewritten for MLAS's packed kernels, with the same weights.

    FluidVoice stores each row n of a weight as w = (q - zp[n]) * s[n]: one fp32 scale and one fp32 zero
    point per row, expanded per block at run time (the `Expand` nodes). MLAS packs only constant uint8 (or
    default) zero points, and 2-bit only in blocks of 32/64/128. So each node becomes a symmetric
    MatMulNBits (no zero-point input: the default d = 2^(bits-1)) on the same q, blocks of 256 split in
    two for 2 bits, constant per-block scales, plus the rank-1 rest of the product:
    x·w^T = x·((q - d)·s)^T + (Σ_k x_k)·(d - zp)·s.
    """
    from onnx import helper, numpy_helper
    import numpy as np

    g = model.graph
    inits = {i.name: i for i in g.initializer}
    producer = {o: n for n in g.node for o in n.output}
    row = lambda name: numpy_helper.to_array(inits[producer[name].input[0]]).reshape(-1)  # Expand(row, shape)
    nodes, added, rewritten = [], [], 0
    for node in g.node:
        if node.op_type != "MatMulNBits":
            nodes.append(node)
            continue
        attrs = {a.name: a for a in node.attribute}
        bits, blk, k, n = (attrs[a].i for a in ("bits", "block_size", "K", "N"))
        if len(node.input) != 4 or producer.get(node.input[2], node).op_type != "Expand" \
                or producer.get(node.input[3], node).op_type != "Expand":
            raise SystemExit(f"{node.name}: not FluidVoice's per-row layout")
        scale, zp = row(node.input[2]), row(node.input[3])
        if scale.shape != (n,) or zp.shape != (n,):
            raise SystemExit(f"{node.name}: expected one scale and zero point per row")
        q = numpy_helper.to_array(inits[node.input[1]])
        new_blk = 128 if bits == 2 and blk == 256 else blk
        blocks = k // new_blk
        d = 2 ** (bits - 1)
        x, y, tag = node.input[0], node.output[0], node.name
        added += [numpy_helper.from_array(q.reshape(n, blocks, new_blk * bits // 8), f"{tag}/q"),
                  numpy_helper.from_array(np.repeat(scale[:, None], blocks, 1).reshape(-1).astype(np.float32),
                                          f"{tag}/scales"),
                  numpy_helper.from_array(((d - zp) * scale).astype(np.float32), f"{tag}/rest"),
                  numpy_helper.from_array(np.array([-1], np.int64), f"{tag}/axis")]
        del node.input[:]
        node.input.extend([x, f"{tag}/q", f"{tag}/scales"])
        node.output[0] = f"{tag}/sym"
        attrs["block_size"].i = new_blk
        attrs["accuracy_level"].i = accuracy_level
        nodes += [node,
                  helper.make_node("ReduceSum", [x, f"{tag}/axis"], [f"{tag}/sumx"], keepdims=1),
                  helper.make_node("Mul", [f"{tag}/sumx", f"{tag}/rest"], [f"{tag}/restx"]),
                  helper.make_node("Add", [f"{tag}/sym", f"{tag}/restx"], [y])]
        rewritten += 1
    # drop the Expand nodes and initializers nothing reads any more
    used = {i for nd in nodes for i in nd.input} | {o.name for o in g.output}
    nodes = [nd for nd in nodes if nd.op_type != "Expand" or any(o in used for o in nd.output)]
    used = {i for nd in nodes for i in nd.input} | {o.name for o in g.output}
    keep = [i for i in g.initializer if i.name in used] + added
    del g.node[:]
    g.node.extend(nodes)
    del g.initializer[:]
    g.initializer.extend(keep)
    return {"rewritten": rewritten, "accuracy_level": accuracy_level}


def add_meta(model) -> None:
    meta = {
        "vocab_size": VOCAB,
        "normalize_type": "per_feature",
        "pred_rnn_layers": PRED_LAYERS,
        "pred_hidden": PRED_DIM,
        "subsampling_factor": 8,
        "model_type": "EncDecRNNTBPEModel",
        "version": "2",
        "model_author": "FluidVoice (Fluid Speech Mini, built on Moondream Parakeet Ultra and NVIDIA "
                        "parakeet-tdt-0.6b-v3)",
        "url": V3_URL,
        "source": f"https://huggingface.co/{REPO}/tree/{REVISION}",
        "comment": "FluidVoice's frontend + encoder graphs, unchanged weights, wrapped for sherpa-onnx by "
                   "marmalade-stt-android tools/fluid/wrap.py",
        "feat_dim": FEAT_DIM,
    }
    del model.metadata_props[:]
    for k, v in meta.items():
        p = model.metadata_props.add()
        p.key, p.value = k, str(v)


def tokens_txt(tokenizer: Path) -> str:
    t = json.loads(tokenizer.read_text(encoding="utf-8"))
    pieces = {i: s for s, i in t["model"]["vocab"].items()}
    for a in t.get("added_tokens", []):
        pieces[a["id"]] = a["content"]
    if sorted(pieces) != list(range(VOCAB + 1)):  # the last id is the blank
        raise SystemExit(f"tokenizer.json has {len(pieces)} ids, not 0..{VOCAB}")
    return "".join(f"{pieces[i]} {i}\n" for i in range(VOCAB)) + f"<blk> {VOCAB}\n"


def parity(frontend: Path, encoder: Path, wrapped: Path) -> float:
    """max |wrapped − FluidVoice's two graphs| / max |FluidVoice's|, encoder output, 6 s of random features."""
    import numpy as np
    import onnxruntime as ort

    so = ort.SessionOptions()
    so.intra_op_num_threads = 4
    sess = lambda p: ort.InferenceSession(str(p), so, providers=["CPUExecutionProvider"])
    rng = np.random.default_rng(107)
    x = rng.standard_normal((1, 601, FEAT_DIM), dtype=np.float32)
    hidden = sess(frontend).run(None, {"input_features": x, "attention_mask": np.ones((1, 601), np.int64)})[0]
    length = np.array([hidden.shape[1]], np.int64)
    ref = sess(encoder).run(None, {"hidden_states": hidden, "length": length})[0]
    got, got_len = sess(wrapped).run(None, {"audio_signal": x.transpose(0, 2, 1).copy(),
                                            "length": np.array([601], np.int64)})
    if int(got_len[0]) != hidden.shape[1]:
        raise SystemExit(f"encoded length {int(got_len[0])}, frontend gave {hidden.shape[1]} frames")
    return float(np.abs(got.transpose(0, 2, 1) - ref).max() / np.abs(ref).max())


def main() -> None:
    import onnx

    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True, help="scratch directory (inputs, ~0.6 GB of outputs)")
    args = ap.parse_args()
    work = args.work.resolve()
    inputs, out, out8 = work / "inputs", work / "out", work / "out-int8compute"
    for d in (inputs, out, out8):
        d.mkdir(parents=True, exist_ok=True)
    paths = {name: fetch(name, digest, inputs) for name, digest in FILES.items()}
    tokens = tokens_txt(fetch(TOKENIZER, None, inputs))
    if hashlib.sha256(tokens.encode("utf-8")).hexdigest() != V3_TOKENS_SHA256:
        raise SystemExit("tokenizer.json's vocabulary is not Parakeet v3's")

    report = {"source": f"https://huggingface.co/{REPO}/tree/{REVISION}"}
    frontend = onnx.load(str(paths["frontend.onnx"]))
    encoder = onnx.load(str(paths["encoder.onnx"]))  # pulls encoder.onnx.data in
    # The rewrite alone must not change the weights: at accuracy_level 0 it computes in fp32, so it should
    # agree with the original to rounding.
    check = sherpa_encoder(frontend, encoder)
    int8_compute(check, accuracy_level=0)
    onnx.save(check, str(work / "rewrite-check.onnx"))
    report["parity_rewrite_level0"] = parity(paths["frontend.onnx"], paths["encoder.onnx"],
                                             work / "rewrite-check.onnx")
    (work / "rewrite-check.onnx").unlink()
    del check
    for d, variant in ((out, False), (out8, True)):
        enc = sherpa_encoder(frontend, encoder)
        if variant:
            report["int8_compute"] = int8_compute(enc)
        add_meta(enc)
        onnx.save(enc, str(d / "encoder.onnx"))
        report["parity" + ("_int8compute" if variant else "")] = parity(
            paths["frontend.onnx"], paths["encoder.onnx"], d / "encoder.onnx")
        onnx.save(sherpa_decoder(onnx.load(str(paths["decoder.onnx"]))), str(d / "decoder.onnx"))
        onnx.save(sherpa_joiner(onnx.load(str(paths["joint.onnx"]))), str(d / "joiner.onnx"))
        (d / "tokens.txt").write_text(tokens, encoding="utf-8")
    print(json.dumps(report, indent=1), flush=True)
    for key in ("parity", "parity_rewrite_level0"):
        if report[key] > 1e-4:
            raise SystemExit(f"{key}: the wrapped encoder differs from FluidVoice's graphs by {report[key]:.2e}")
    for d in (out, out8):
        (d / "wrap-report.json").write_text(json.dumps(report, indent=1))
        files = sorted(p for p in d.iterdir() if p.is_file() and p.name != "SHA256SUMS")
        sums = [f"{sha256(p)}  {p.name}  {p.stat().st_size}" for p in files]
        (d / "SHA256SUMS").write_text("\n".join(sums) + "\n")
        print(f"{d}:\n" + "\n".join(sums), flush=True)


if __name__ == "__main__":
    main()
