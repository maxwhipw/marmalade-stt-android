"""The #109 report's tables: Canary 1B v2 against Parakeet Ultra, Canary 180M Flash and Whisper turbo.

    python -m asrbench.report_109 --work .. --results results-109 [--json OUT]

Prints the markdown tables of `docs/benchmarks/2026-10-canary-1b-v2.md` from `run_109.sh`'s results (the
main grid, then the FIX=1 pass): WER per engine and set (as `score.py`: normalised, 95 % bootstrap
half-width), paired differences (as `paired.py`, 2000 resamples, bold where the interval excludes 0), errors
pooled over the 25 FLEURS sets, NVIDIA's own FLEURS numbers beside ours, what the decoder-position fix changes
for both Canary models, Greek with `<unk>` counted and with `<unk>` read as `ς`, loops (`loops.find_loop`) and
runaways (`score.wer_stats`), the int8 controls and which half loses, the export's fidelity to NeMo, and the
speed and memory probes.

"Canary 1B v2" in the comparison tables is the fixed decoder (`@nemopos` runs: sherpa-onnx with
patch 0009, NeMo's decoder positions), what an integration would ship; "sherpa" is v1.13.8's own
decoder (with only the language patch, 0008). Canary 180M is the app's build unless marked fixed.
`--json` writes every run's per-set statistics, the pairs, the pooled figures, Greek and the loop counts.
"""
import argparse
import json
import statistics
from pathlib import Path

from .loops import find_loop
from .paired import compare, per_utterance_errors
from .score import wer_stats

C1B, ULTRA, C180, TURBO = "canary-1b-v2", "parakeet-ultra", "canary-180m-flash", "whisper-turbo"
FIX = "@nemopos"
# label -> (engine directory, tag after the set name; "hint" = turbo's @hint-<lang>)
RUNS = {"c1b": (C1B, FIX), "c1b_sherpa": (C1B, ""), "ultra": (ULTRA, ""), "c180": (C180, ""),
        "c180_fix": (C180, FIX), "turbo": (TURBO, "hint")}
EN = ["ls-clean", "ls-other", "ami-ihm", "fleurs-en", "vox-en"]
CANARY_ML = ["fleurs-es", "fleurs-de", "fleurs-fr", "vox-es", "vox-de", "vox-fr"]
OTHER_EU = ["fleurs-it", "fleurs-pt", "vox-it", "fleurs-pl", "fleurs-nl", "fleurs-sv", "fleurs-cs", "fleurs-uk",
            "fleurs-ru", "fleurs-fi", "fleurs-ro", "fleurs-el", "fleurs-hu", "fleurs-bg", "fleurs-hr", "fleurs-da",
            "fleurs-et", "fleurs-lv", "fleurs-lt", "fleurs-mt", "fleurs-sk", "fleurs-sl"]
ALL = EN + CANARY_ML + OTHER_EU
FLEURS25 = [s for s in ALL if s.startswith("fleurs-")]
CONTROL = ["ls-other", "fleurs-de", "fleurs-lv"]
# NVIDIA's FLEURS test WER for canary-1b-v2 (model-index of the card at d4557063; mean 8.40).
CARD = {"bg": 9.25, "cs": 7.86, "da": 11.25, "de": 4.4, "el": 9.21, "en": 4.5, "es": 2.9, "et": 12.55, "fi": 8.59,
        "fr": 5.02, "hr": 8.29, "hu": 12.9, "it": 3.07, "lt": 12.36, "lv": 9.66, "mt": 18.31, "nl": 6.12, "pl": 6.64,
        "pt": 4.39, "ro": 6.61, "ru": 6.9, "sk": 5.74, "sl": 13.32, "sv": 9.57, "uk": 10.5}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-109")
    ap.add_argument("--json", type=Path)
    args = ap.parse_args()
    res = args.work / args.results
    cache: dict[str, list | None] = {}

    def rows(label: str, s: str, extra: str = ""):
        engine, tag = RUNS[label]
        tag = f"@hint-{s.split('-', 1)[1]}" if tag == "hint" else tag
        # --variant puts the variant after the set name: <set>@fp32@nemopos for a fixed fp32 control.
        f = res / engine / f"{s}{extra}{tag}.jsonl"
        if str(f) not in cache:
            cache[str(f)] = ([json.loads(x) for x in f.read_text().splitlines() if x.strip()]
                             if f.exists() else None)
        return cache[str(f)]

    stats: dict[str, dict] = {}
    for label in RUNS:
        stats[label] = {}
        for s in ALL:
            if r := rows(label, s):
                stats[label][s] = wer_stats(r, True)
        for s in CONTROL:
            for v in ("@fp32", "@pc"):
                if label in ("c1b", "c1b_sherpa") and (r := rows(label, s, v)):
                    stats[label][s + v] = wer_stats(r, True)
    pairs: dict[str, dict] = {}

    def cell(label: str, s: str) -> str:
        st = stats[label].get(s)
        return f"{st['wer']:.2f} ±{st['ci95']:.2f}" if st else "–"

    def diff(a: list | None, b: list | None, name: str) -> str:
        if not a or not b:
            return "–"
        c = compare(a, b)
        pairs[name] = {k: c[k] for k in ("n", "base", "var", "diff", "lo", "hi", "runaways")}
        bold = "**" if c["lo"] > 0 or c["hi"] < 0 else ""
        return f"{bold}{c['diff']:+.2f}{bold} ({c['lo']:+.2f} … {c['hi']:+.2f})"

    def pair(base: str, var: str, s: str) -> str:
        return diff(rows(base, s), rows(var, s), f"{var} − {base} @ {s}")

    def n(s: str) -> int:
        return (stats["c1b"].get(s) or stats["ultra"].get(s) or {}).get("n", 0)

    print("## English\n\n| Set | n | Canary 1B v2 | Ultra | Canary 180M | turbo | 1B v2 − Ultra | 1B v2 − 180M |\n"
          "|---|---|---|---|---|---|---|---|")
    for s in EN:
        print(f"| {s} | {n(s)} | {cell('c1b', s)} | {cell('ultra', s)} | {cell('c180', s)} | {cell('turbo', s)} | "
              f"{pair('ultra', 'c1b', s)} | {pair('c180', 'c1b', s)} |")
    print("\n## es / de / fr\n\n| Set | n | Canary 1B v2 | Ultra | Canary 180M | turbo | 1B v2 − Ultra | "
          "1B v2 − 180M | 1B v2 − turbo |\n|---|---|---|---|---|---|---|---|---|")
    for s in CANARY_ML:
        print(f"| {s} | {n(s)} | {cell('c1b', s)} | {cell('ultra', s)} | {cell('c180', s)} | {cell('turbo', s)} | "
              f"{pair('ultra', 'c1b', s)} | {pair('c180', 'c1b', s)} | {pair('turbo', 'c1b', s)} |")
    print("\n## The other 21 languages (22 sets)\n\n| Set | n | Canary 1B v2 | NVIDIA card | Ultra | turbo | "
          "1B v2 − Ultra | 1B v2 − turbo |\n|---|---|---|---|---|---|---|---|")
    for s in OTHER_EU:
        card = CARD.get(s.split("-", 1)[1]) if s.startswith("fleurs-") else None
        print(f"| {s} | {n(s)} | {cell('c1b', s)} | {card if card is not None else '–'} | {cell('ultra', s)} | "
              f"{cell('turbo', s)} | {pair('ultra', 'c1b', s)} | {pair('turbo', 'c1b', s)} |")

    pooled: dict[str, dict] = {}
    for name, sets in (("fleurs25", FLEURS25), ("fleurs24_no_el", [s for s in FLEURS25 if s != "fleurs-el"])):
        pooled[name], pooled[name + "_mean_of_sets"] = {}, {}
        for label in ("c1b", "c1b_sherpa", "ultra", "turbo"):
            if not all(s in stats[label] for s in sets):
                continue
            errors = words = 0.0
            for s in sets:
                r = rows(label, s)
                err, w = per_utterance_errors(r, r[0]["lang"])
                errors, words = errors + err.sum(), words + w.sum()
            pooled[name][label] = round(float(100 * errors / words), 2)
            pooled[name + "_mean_of_sets"][label] = round(statistics.mean(stats[label][s]["wer"] for s in sets), 2)
    print(f"\nPooled errors / words, and the mean of per-set WERs: {json.dumps(pooled)}")
    print(f"NVIDIA card FLEURS mean: {statistics.mean(CARD.values()):.2f}")

    print("\n## What the decoder fix changes\n\n| Set | 1B v2 sherpa | 1B v2 fixed | fixed − sherpa | 180M (app) | "
          "180M fixed | fixed − app |\n|---|---|---|---|---|---|---|")
    for s in ALL:
        if s not in stats["c1b_sherpa"] and s not in stats["c180"]:
            continue
        print(f"| {s} | {cell('c1b_sherpa', s)} | {cell('c1b', s)} | {pair('c1b_sherpa', 'c1b', s)} | "
              f"{cell('c180', s)} | {cell('c180_fix', s)} | {pair('c180', 'c180_fix', s)} |")

    # Greek: <unk> as the user sees it, and Canary's <unk> read as the final sigma it can't write.
    greek: dict[str, dict] = {}
    for label in ("c1b", "c1b_sherpa", "ultra", "turbo"):
        if r := rows(label, "fleurs-el"):
            greek[label] = {"clips_with_unk": sum("<unk>" in x["hyp"] for x in r),
                            "unk": sum(x["hyp"].count("<unk>") for x in r), "wer": stats[label]["fleurs-el"]["wer"]}
    if r := rows("c1b", "fleurs-el"):
        sigma = [{**x, "hyp": x["hyp"].replace("<unk>", "ς")} for x in r]
        st = wer_stats(sigma, True)
        greek["c1b <unk>→ς"] = {"wer": st["wer"], "ci95": st["ci95"], "clips_with_unk": 0}
        for base in ("c1b", "ultra", "turbo"):
            b = rows(base, "fleurs-el")
            greek[f"c1b <unk>→ς − {base}"] = {"cell": diff(b, sigma, f"c1b <unk>→ς − {base} @ fleurs-el")}
    print(f"\n## Greek\n\n{json.dumps(greek, indent=1, ensure_ascii=False)}")
    unk = {label: {s: k for s in ALL if (r := rows(label, s)) and (k := sum("<unk>" in x["hyp"] for x in r))}
           for label in ("c1b", "ultra")}
    print(f"\nClips with <unk> per set: {json.dumps(unk)}")
    special = {label: {s: k for s in ALL if (r := rows(label, s)) and (k := sum("<|" in x["hyp"] for x in r))}
               for label in ("c1b", "c1b_sherpa", "c180", "c180_fix")}
    print(f"Clips with a <|special|> token in the text: {json.dumps(special)}")

    print("\n## Loops (find_loop) and runaways (hypothesis > 2 × reference + 4 words)\n")
    loops = {}
    for label in RUNS:
        per = {}
        for s in ALL:
            if not (r := rows(label, s)):
                continue
            found = [find_loop(x["hyp"]) for x in r]
            per[s] = {"loops": sum(f for f, _ in found), "ends_in_loop": sum(a for _, a in found),
                      "runaway": stats[label][s]["runaway"], "n": len(r)}
        loops[label] = per
        tot = {k: sum(v[k] for v in per.values()) for k in ("loops", "ends_in_loop", "runaway", "n")}
        print(f"- {label}: {tot}; " + ", ".join(f"{s} {v['loops']}/{v['runaway']}" for s, v in per.items()
                                                if v["loops"] or v["runaway"]))

    print("\n## int8 controls (Canary 1B v2)\n\n| Build | Set | int8 (k2-fsa recipe) | fp32 | int8 per channel | "
          "int8 − fp32 | per channel − fp32 |\n|---|---|---|---|---|---|---|")
    for label in ("c1b", "c1b_sherpa"):
        for s in CONTROL:
            fp = rows(label, s, "@fp32")
            print(f"| {label} | {s} | {cell(label, s)} | {cell(label, s + '@fp32')} | {cell(label, s + '@pc')} | "
                  f"{diff(fp, rows(label, s), f'{label} int8 − fp32 @ {s}')} | "
                  f"{diff(fp, rows(label, s, '@pc'), f'{label} pc − fp32 @ {s}')} |")
    # Which half loses: one file int8 and the other fp32 (run_109.sh's SPLIT dirs), and the encoder
    # quantized on its MatMuls only (QUInt8 per tensor, the Conv layers left fp32).
    split = {"@encint8": "int8 encoder, fp32 decoder", "@decint8": "fp32 encoder, int8 decoder",
             "@encmm": "MatMul-only int8 encoder, int8 decoder"}
    print("\n| Set | fp32 | " + " | ".join(split.values()) + " |\n|---|---|" + "---|" * len(split))
    for s in CONTROL:
        fp = rows("c1b", s, "@fp32")
        cells = []
        for v in split:
            r = rows("c1b", s, v)
            if r:
                stats["c1b"][s + v] = wer_stats(r, True)
            cells.append(f"{cell('c1b', s + v)}: {diff(fp, r, f'c1b {v[1:]} − fp32 @ {s}')}" if r else "–")
        print(f"| {s} | {cell('c1b', s + '@fp32')} | " + " | ".join(cells) + " |")

    # Export fidelity: NeMo in PyTorch against the harness on the same clips, whole clips without VAD
    # (tools/canary-1b-v2/nemo_reference.py; run.py --direct --limit, tagged <set>@direct...).
    fidelity: dict[str, dict] = {}
    for f in sorted((res / f"{C1B}-nemo").glob("*.jsonl")):
        s = f.stem
        nemo = [json.loads(x) for x in f.read_text().splitlines() if x.strip()]
        ref = {x["id"]: x["hyp"].strip() for x in nemo}
        print(f"\n## Export fidelity ({s}, first {len(nemo)} clips, no VAD)\n\n"
              "| Run | WER | − NeMo | Same text as NeMo |\n|---|---|---|---|")
        st = wer_stats(nemo, True)
        print(f"| NeMo, PyTorch fp32 | {st['wer']:.2f} ±{st['ci95']:.2f} | – | – |")
        fidelity[s] = {"nemo": st}
        for name, tag in (("sherpa fixed, int8", "@direct@nemopos"), ("sherpa fixed, fp32", "@direct@fp32@nemopos"),
                          ("sherpa v1.13.8, int8", "@direct")):
            p = res / C1B / f"{s}{tag}.jsonl"
            if not p.exists():
                continue
            r = [json.loads(x) for x in p.read_text().splitlines() if x.strip()]
            st = wer_stats(r, True)
            same = sum(ref.get(x["id"]) == x["hyp"].strip() for x in r)
            fidelity[s][name] = {**st, "same_as_nemo": same}
            print(f"| {name} | {st['wer']:.2f} ±{st['ci95']:.2f} | {diff(nemo, r, f'{name} − nemo @ {s}')} | "
                  f"{same}/{len(r)} |")

    # speed-mm / memory-mm: the MatMul-only encoder (run_109.sh with C1B_MM), its own turns with Ultra.
    for speed in (res / "speed.jsonl", res / "speed-mm.jsonl"):
        if not speed.exists():
            continue
        t: dict[tuple, list[float]] = {}
        for line in speed.read_text().splitlines():
            d = json.loads(line)
            t.setdefault((d["threads"], d["variant"], d["seconds"]), []).append(d["features_s"] + d["model_s"])
        lengths = sorted({k[2] for k in t})
        variants = list(dict.fromkeys(k[1] for k in t))
        print(f"\n## Decode time on the host, {speed.name} (median ms, features + model; the engines take turns)\n\n"
              "| Threads | Engine | " + " | ".join(f"{L:g} s" for L in lengths) + " | vs Ultra |\n"
              "|---|---|" + "---|" * len(lengths) + "---|")
        for th in sorted({k[0] for k in t}):
            for v in variants:
                if (th, v, lengths[0]) not in t:
                    continue
                med = [statistics.median(t[(th, v, L)]) * 1000 for L in lengths]
                ratio = [statistics.median(t[(th, v, L)]) / statistics.median(t[(th, "ultra", L)]) for L in lengths]
                print(f"| {th} | {v} | " + " | ".join(f"{m:.0f}" for m in med) +
                      f" | {min(ratio):.2f}–{max(ratio):.2f} |")
    for mem in (res / "memory.jsonl", res / "memory-mm.jsonl"):
        if not mem.exists():
            continue
        print(f"\n## Host memory, {mem.name}: 27 s utterance, 2 threads (MB above the process baseline)\n\n"
              "| Engine | Arena | Load | Peak |\n|---|---|---|---|")
        for line in mem.read_text().splitlines():
            d = json.loads(line)
            print(f"| {d['engine']} | {'on' if d['arena'] else 'off (lean)'} | {d['load_mb']} | {d['peak_mb']} |")

    if args.json:
        args.json.write_text(json.dumps({"runs": {k: f"{e}/<set>{t}" for k, (e, t) in RUNS.items()}, "wer": stats,
                                         "paired": pairs, "pooled": pooled, "greek": greek, "unk_clips": unk,
                                         "special_token_clips": special, "loops": loops, "fidelity": fidelity,
                                         "card_fleurs": CARD},
                                        indent=1, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
