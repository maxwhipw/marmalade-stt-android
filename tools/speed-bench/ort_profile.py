#!/usr/bin/env python3
"""Where a decode's time goes, from the speed benchmark's ONNX Runtime profiles (#115).

    python3 ort_profile.py <dir> [--bench run.json] [--json out.json] [--top 12]

<dir> holds the traces of a `-profile` run (`ort-<graph>_<YYYY-MM-DD_HH-MM-SS_mmm>.json`, sherpa patch 0010:
one file per graph, the name's time is when the session was created). The graphs that loaded together form
one engine turn: an encoder file and the decoder (and joiner) files created within a minute after it.

Per turn it prints:

- every decode (one encoder run, plus the decoder and joiner runs until the next encoder run): feature frames
  (10 ms each), encoder ms, decoder ms and runs, joiner ms and runs; with `--bench` (that run's results JSON)
  also the benchmark's decode time for the same decode, whose remainder is the work outside ONNX Runtime
  (features, search, glue);
- medians per clip length, the warm-up decode left out;
- the encoder's time by part: the subsampling front end (`pre_encode`), each layer, the rest; and by operator;
- the decoder's and joiner's most expensive nodes with the input shape they ran at most often.

Node times are ORT's own kernel timings, which leave out the time between nodes, so their sum is a little below
`model_run`; shares are of the node sum. The profiler itself costs some time: take absolute decode times from
a turn without it.
"""

import argparse
import collections
import datetime as dt
import json
import re
import statistics
from pathlib import Path

NAME = re.compile(r"ort-(?P<graph>[a-z]+)_(?P<time>\d{4}-\d\d-\d\d_\d\d-\d\d-\d\d(?:_\d{3})?)\.json$")
LAYER = re.compile(r"layers\.(\d+)/")


def created(name: str) -> dt.datetime:
    t = NAME.match(name)["time"]
    fmt = "%Y-%m-%d_%H-%M-%S_%f" if t.count("_") == 2 else "%Y-%m-%d_%H-%M-%S"
    return dt.datetime.strptime(t, fmt)


def load(path: Path) -> dict:
    """Runs (absolute start s, duration ms, their nodes) of one trace."""
    events = json.loads(path.read_text())
    t0 = created(path.name).timestamp()
    runs = sorted((e for e in events if e.get("name") == "model_run"), key=lambda e: e["ts"])
    nodes = sorted((e for e in events if e.get("cat") == "Node"), key=lambda e: e["ts"])
    out, i = [], 0
    for r in runs:
        start, end = r["ts"], r["ts"] + r["dur"]
        mine = []
        while i < len(nodes) and nodes[i]["ts"] < end:
            if nodes[i]["ts"] >= start:
                mine.append(nodes[i])
            i += 1
        out.append({"start": t0 + start / 1e6, "ms": r["dur"] / 1e3, "nodes": mine})
    return {"graph": NAME.match(path.name)["graph"], "created": t0, "runs": out}


def frames(run: dict) -> int | None:
    """Feature frames of an encoder run: the first rank-3 input with a 128- or 80-bin axis."""
    for n in run["nodes"][:40]:
        for shp in n["args"].get("input_type_shape", []):
            dims = next(iter(shp.values()))
            if len(dims) == 3 and dims[0] == 1:
                if dims[1] in (128, 80):
                    return dims[2]
                if dims[2] in (128, 80):
                    return dims[1]
    return None


def encoder_parts(runs: list) -> tuple[collections.Counter, collections.Counter]:
    """Kernel µs by part (pre_encode, layer k, other) and by operator, over the given runs."""
    parts, ops = collections.Counter(), collections.Counter()
    for r in runs:
        current = "other"
        for n in r["nodes"]:
            name = n["name"]
            m = LAYER.search(name)
            if m:
                current = f"layer {int(m[1]):02d}"
                part = current
            elif "pre_encode" in name:
                current = part = "pre_encode"
            elif "/" not in name:
                part = current  # fused nodes ORT names without a scope (SkipLayerNormalization, ...)
            else:
                current = part = "other"
            parts[part] += n["dur"]
            ops[n["args"].get("op_name", "?")] += n["dur"]
    return parts, ops


def top_nodes(runs: list, k: int) -> list:
    by, count, shapes = collections.Counter(), collections.Counter(), collections.defaultdict(collections.Counter)
    for r in runs:
        for n in r["nodes"]:
            name = n["name"].removesuffix("_kernel_time")
            by[name] += n["dur"]
            count[name] += 1
            shp = [next(iter(s.values())) for s in n["args"].get("input_type_shape", [])[:2]]
            shapes[name][str(shp)] += 1
    total = sum(by.values()) or 1
    return [{"node": name, "ms": us / 1e3, "pct": 100 * us / total, "runs": count[name],
             "input": shapes[name].most_common(1)[0][0]} for name, us in by.most_common(k)]


def turns(traces: list) -> list:
    """One dict per encoder trace with the decoder/joiner traces created from 2 s before it (Canary creates its
    two sessions at the same moment, 0006, so either may be stamped first) until the next encoder's."""
    encs = sorted((t for t in traces if t["graph"] == "encoder"), key=lambda t: t["created"])
    out = []
    for j, e in enumerate(encs):
        nxt = encs[j + 1]["created"] - 2 if j + 1 < len(encs) else float("inf")
        turn = {"encoder": e}
        for t in traces:
            if t["graph"] != "encoder" and e["created"] - 2 <= t["created"] < min(nxt, e["created"] + 60):
                if t["graph"] in turn:
                    raise SystemExit(f"two {t['graph']} traces for the encoder created at {e['created']}")
                turn[t["graph"]] = t
        out.append(turn)
    return out


def decodes(turn: dict) -> list:
    enc = turn["encoder"]["runs"]
    rows = []
    for i, r in enumerate(enc):
        end = enc[i + 1]["start"] if i + 1 < len(enc) else float("inf")
        row = {"frames": frames(r), "encoder_ms": r["ms"]}
        for g in ("decoder", "joiner"):
            if g in turn:
                mine = [x for x in turn[g]["runs"] if r["start"] <= x["start"] < end]
                row[f"{g}_ms"] = sum(x["ms"] for x in mine)
                row[f"{g}_runs"] = len(mine)
        rows.append(row)
    return rows


def bench_decodes(path: Path | None) -> dict:
    """{(engine, tuning): [decode ms in the order decoded, warm-up first]} from a benchmark results JSON."""
    if not path:
        return {}
    d = json.loads(path.read_text())
    return {(t["engine"], t["tuning"]): [t["warmupMs"]] + [x["decodeMs"] for x in t["decodes"]] for t in d["results"]}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("dir", type=Path)
    ap.add_argument("--bench", type=Path, help="the run's results JSON, for the decode time outside ORT")
    ap.add_argument("--engines", help="engine ids in turn order, to match --bench (default: in file order)")
    ap.add_argument("--json", type=Path, help="write the summary here")
    ap.add_argument("--top", type=int, default=12)
    args = ap.parse_args()

    traces = [load(p) for p in sorted(args.dir.glob("ort-*.json"))]
    bench = bench_decodes(args.bench)
    profiled = [k for k in bench if k[1].endswith("profile")]
    names = args.engines.split(",") if args.engines else None
    summary = []
    for n, turn in enumerate(sorted(turns(traces), key=lambda t: t["encoder"]["created"])):
        engine = names[n] if names else (profiled[n][0] if n < len(profiled) else f"turn {n}")
        rows = decodes(turn)
        totals = next((v for k, v in bench.items() if k[0] == engine and k[1].endswith("profile")), None)
        if totals and len(totals) == len(rows):
            for row, ms in zip(rows, totals):
                row["decode_ms"] = ms
        print(f"\n## {engine}: {len(rows)} decodes ({', '.join(g for g in turn if g != 'encoder')})")
        print("| audio s | encoder ms | decoder ms (runs) | joiner ms (runs) | decode ms | outside ORT ms | encoder share |")
        print("|---|---|---|---|---|---|---|")
        by_len = collections.defaultdict(list)
        for row in rows:
            ort = row["encoder_ms"] + row.get("decoder_ms", 0) + row.get("joiner_ms", 0)
            row["outside_ms"] = row["decode_ms"] - ort if "decode_ms" in row else None
        for row in rows[1:]:
            by_len[round((row["frames"] or 0) / 100)].append(row)
        med_rows = []
        for sec in sorted(by_len):
            rs = by_len[sec]
            # Each column's median over the decodes of this length; "outside ORT" per decode first.
            med = {k: statistics.median(r[k] for r in rs) for k in rs[0] if r_num(rs[0][k])}
            med["audio_s"] = sec
            ort = med["encoder_ms"] + med.get("decoder_ms", 0) + med.get("joiner_ms", 0)
            outside = med.get("outside_ms")
            share = med["encoder_ms"] / (med.get("decode_ms") or ort)
            med["encoder_share"] = share
            med_rows.append(med)
            print(f"| {sec} | {med['encoder_ms']:.0f} | {med.get('decoder_ms', 0):.0f} ({med.get('decoder_runs', 0):.0f}) "
                  f"| {med.get('joiner_ms', 0):.0f} ({med.get('joiner_runs', 0):.0f}) "
                  f"| {med.get('decode_ms', float('nan')):.0f} | {outside if outside is None else round(outside)} "
                  f"| {100 * share:.0f} % |")
        parts, ops = encoder_parts(turn["encoder"]["runs"][1:])
        total = sum(parts.values())
        layers = sorted(k for k in parts if k.startswith("layer"))
        per_layer = [100 * parts[k] / total for k in layers]
        print(f"\nencoder parts: pre_encode {100 * parts['pre_encode'] / total:.1f} %, other {100 * parts['other'] / total:.1f} %, "
              f"{len(layers)} layers {sum(per_layer):.1f} % (each {min(per_layer):.1f}–{max(per_layer):.1f} %)")
        print("encoder ops: " + ", ".join(f"{op} {100 * us / total:.1f} %" for op, us in ops.most_common(8)))
        tops = {}
        for g in ("decoder", "joiner"):
            if g in turn:
                tops[g] = top_nodes(turn[g]["runs"], args.top)
                print(f"\n{g} top nodes:")
                for t in tops[g]:
                    print(f"  {t['ms']:8.0f} ms {t['pct']:5.1f} %  x{t['runs']}  {t['node']}  in {t['input']}")
        summary.append({"engine": engine, "decodes": rows, "by_length": med_rows,
                        "encoder_parts_pct": {k: 100 * v / total for k, v in sorted(parts.items())},
                        "encoder_ops_pct": {k: 100 * v / total for k, v in ops.most_common()},
                        "top_nodes": tops})
    if args.json:
        args.json.write_text(json.dumps(summary, indent=1))


def r_num(v) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool)


if __name__ == "__main__":
    main()
