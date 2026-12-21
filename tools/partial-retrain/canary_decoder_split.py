#!/usr/bin/env python3
"""Split a Canary decoder's phone profile by role, and project caching the cross-attention K/V (#115).

    python3 canary_decoder_split.py <dir with one ort-encoder_*.json and one ort-decoder_*.json>

Reads the traces of one Canary turn of the speed benchmark's `-profile` tuning (sherpa patch 0010) and puts
every decoder node into one role by its operator and input shape:

- cross K/V: the int8 projections (and their activation quantization) whose input is the encoder states,
  `(1, T, 1024)` with the same T at every step of a decode: recomputed at every step although they depend
  only on the audio;
- logits: the output projection over the vocabulary (16,384 pieces; Canary 180M's 5,248): the fp32 MatMul and
  the DequantizeLinear feeding it in export.py's files, or the MatMulInteger path of logits_rewrite.py
  `--mode int8`;
- self K/V: int8 projections over the tokens so far, `(1, n, 1024)` with n growing by one per step;
- one-token projections: the other int8 projections, `(1, 1, 1024)`;
- other: attention products, softmax, layer norms, reshapes, ...

Per decode it prints the decoder's model_run time, the role sums, and a projection with the cross K/V
computed once per utterance instead of at every step (the decode's mean per-step cross K/V time paid once).
"""

import argparse
import collections
import statistics
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "speed-bench"))
import ort_profile as P  # noqa: E402

INT8 = {"MatMulIntegerToFloat", "DynamicQuantizeMatMul", "MatMulInteger"}
VOCAB = {16384, 5248}  # Canary 1B v2, Canary 180M Flash


def role(node: dict, cross_names: set) -> str:
    name, op = node["name"], node["args"].get("op_name", "")
    shapes = [next(iter(s.values())) for s in node["args"].get("input_type_shape", [])]
    first = shapes[0] if shapes else []
    if any(d in VOCAB for s in shapes for d in s):  # the vocabulary: the output projection (any variant)
        return "logits"
    if name in cross_names:
        return "cross K/V"
    if op in INT8 and len(first) == 3 and first[1] > 1:
        return "self K/V"
    if op in INT8:
        return "one-token projections"
    return "other"


def cross_names(runs: list) -> set:
    """Nodes of one decode whose (1, n, 1024) input keeps one n > 1 at every step: the encoder states.
    The self-attention's grow by a token per step."""
    seen = collections.defaultdict(set)
    for x in runs:
        for n in x["nodes"]:
            if n["args"].get("op_name") in INT8 | {"DynamicQuantizeLinear"}:
                shapes = [next(iter(s.values())) for s in n["args"].get("input_type_shape", [])]
                if shapes and len(shapes[0]) == 3:
                    seen[n["name"]].add(shapes[0][1])
    return {k for k, v in seen.items() if len(v) == 1 and min(v) > 1 and len(runs) > 2}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("dir", type=Path)
    args = ap.parse_args()
    traces = [P.load(p) for p in sorted(args.dir.glob("ort-*.json"))]
    turn = P.turns(traces)[0]
    enc = turn["encoder"]["runs"]
    print("| audio s | steps | decoder ms | cross K/V | logits | self K/V | one-token proj. | other | "
          "decoder with cross K/V once |")
    print("|---|---|---|---|---|---|---|---|---|")
    totals, per_len = collections.Counter(), collections.defaultdict(list)
    steps_all = 0
    for i, r in enumerate(enc):
        end = enc[i + 1]["start"] if i + 1 < len(enc) else float("inf")
        runs = [x for x in turn["decoder"]["runs"] if r["start"] <= x["start"] < end]
        c, cross = collections.Counter(), cross_names(runs)
        for x in runs:
            for n in x["nodes"]:
                c[role(n, cross)] += n["dur"] / 1e3
        dec = sum(x["ms"] for x in runs)
        projected = dec - c["cross K/V"] + c["cross K/V"] / max(len(runs), 1)
        if i:  # the warm-up decode is left out
            totals.update(c)
            steps_all += len(runs)
            per_len[round((P.frames(r) or 0) / 100)].append((len(runs), dec, c, projected))
    for sec, rows in sorted(per_len.items()):
        med = lambda f: statistics.median(f(x) for x in rows)  # noqa: E731
        print(f"| {sec} | {med(lambda x: x[0]):.0f} | {med(lambda x: x[1]):.0f} | {med(lambda x: x[2]['cross K/V']):.0f} "
              f"| {med(lambda x: x[2]['logits']):.0f} | {med(lambda x: x[2]['self K/V']):.0f} "
              f"| {med(lambda x: x[2]['one-token projections']):.0f} | {med(lambda x: x[2]['other']):.0f} "
              f"| {med(lambda x: x[3]):.0f} |")
    total = sum(totals.values())
    print("\nper step over all decodes: " + ", ".join(
        f"{k} {v / steps_all:.1f} ms ({100 * v / total:.0f} %)" for k, v in totals.most_common()))


if __name__ == "__main__":
    main()
