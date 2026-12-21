"""The #107 report's tables: Underdog Bark 3.0 Pro and Fluid Speech Mini against Ultra and 110M.

    python -m asrbench.report_107 --work .. --results results-107 [--json OUT]

Prints the markdown tables of `docs/benchmarks/2026-10-bark-fluid.md` from `run_107.sh`'s results: WER per
engine and set (as `score.py`: normalised, 95 % bootstrap half-width), paired differences (as `paired.py`, 2000
resamples, bold where the interval excludes 0), errors pooled over the real-speech English sets, the
background-speech sets (with each engine's cost of the other voice: the same utterances clean and mixed), the
noise clips, the controls (Bark Pro and Ultra int8 − fp32, per-channel int8 encoders for both, Fluid
int8-compute − as published, our sherpa wrapping of Fluid − FluidVoice's own pipeline), and the speed and
memory probes. `--json` writes it all.
"""
import argparse
import json
import statistics
from pathlib import Path

from .paired import compare, per_utterance_errors
from .score import wer_stats

BARK, FLUID, ULTRA, P110 = "bark-3-0-pro", "fluid-speech-mini", "parakeet-ultra", "parakeet-tdt-110m-en"
PLUS, BASE, ULTRA_FP32 = "bark-3-0-plus", "bark-3-0", "parakeet-ultra-fp32"
MAIN = [BARK, FLUID, ULTRA, P110]
NAMES = {BARK: "Bark Pro", FLUID: "Fluid", ULTRA: "Ultra", P110: "110M", PLUS: "Bark Plus", BASE: "Bark 3.0"}
REAL = ["ls-clean", "ls-other", "ami-ihm", "ami-long", "fleurs-en", "vox-en"]
EN = REAL + ["dictation"]
CORE = ["ls-clean", "ls-other", "ami-ihm", "fleurs-en", "vox-en"]
MIXED = ["bgspeech-10db", "bgspeech-5db", "bgspeech-0db"]
SVQ = ["svq-clean", "svq-bgspeech"]
NOISE = ["noise", "noise@direct"]
FP32 = ["ls-other", "ami-ihm", "fleurs-en"]
PC = ["ls-clean", "ls-other", "ami-ihm", "ami-long", "fleurs-en", "vox-en", "svq-clean", "svq-bgspeech", "bgspeech-5db"]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-107")
    ap.add_argument("--json", type=Path)
    args = ap.parse_args()
    res = args.work / args.results

    def rows(engine: str, s: str):
        f = res / engine / f"{s}.jsonl"
        return [json.loads(line) for line in f.read_text().splitlines() if line.strip()] if f.exists() else None

    sets = EN + MIXED + SVQ + [f"{s}@int8c" for s in EN + MIXED + SVQ] + \
        [f"{s}@fp32" for s in FP32] + [f"{s}@pc" for s in PC] + \
        [f"{s}@{t}" for s in ("ls-clean", "ls-other", "ami-ihm") for t in ("direct", "fluidref")]
    stats = {e: {s: wer_stats(r, True) for s in sets if (r := rows(e, s))} for e in MAIN + [PLUS, BASE, ULTRA_FP32]}
    pairs: dict[str, dict] = {}

    def cell(e: str, s: str) -> str:
        st = stats[e].get(s)
        return f"{st['wer']:.2f} ±{st['ci95']:.2f}" if st else "–"

    def pair(base: str, var: str, s: str, base_set: str | None = None) -> str:
        a, b = rows(base, base_set or s), rows(var, s)
        if not a or not b:
            return "–"
        c = compare(a, b)
        pairs[f"{var}@{s} − {base}@{base_set or s}"] = {
            k: c[k] for k in ("n", "base", "var", "diff", "lo", "hi", "worse", "better", "changed")}
        bold = "**" if c["lo"] > 0 or c["hi"] < 0 else ""
        return f"{bold}{c['diff']:+.2f}{bold} ({c['lo']:+.2f} … {c['hi']:+.2f})".replace("-", "−")

    def n(s: str) -> int:
        return (stats[ULTRA].get(s) or {}).get("n", 0)

    def table(title: str, cols: list[str], lines: list[list[str]]) -> None:
        print(f"\n### {title}\n\n| " + " | ".join(cols) + " |\n|" + "---|" * len(cols))
        for line in lines:
            print("| " + " | ".join(line) + " |")

    table("English WER", ["Set", "n", *(NAMES[e] for e in MAIN)],
          [[s, str(n(s)), *(cell(e, s) for e in MAIN)] for s in EN])
    table("Paired differences", ["Set", "Bark − Ultra", "Fluid − Ultra", "Fluid − Bark", "Bark − 110M", "Fluid − 110M"],
          [[s, pair(ULTRA, BARK, s), pair(ULTRA, FLUID, s), pair(BARK, FLUID, s), pair(P110, BARK, s),
            pair(P110, FLUID, s)] for s in EN])

    pooled = {}
    for e in MAIN:
        errors = words = 0.0
        for s in REAL:
            if not rows(e, s):
                continue
            err, w = per_utterance_errors(rows(e, s), "en")
            errors, words = errors + err.sum(), words + w.sum()
        pooled[e] = round(float(100 * errors / words), 2)
    print(f"\nPooled over {', '.join(REAL)}: " + ", ".join(f"{NAMES[e]} {v}" for e, v in pooled.items()))

    table("Bark 3.0 Plus and Bark 3.0", ["Set", "n", "Bark Plus", "Bark 3.0", "Bark Pro", "Plus − Pro", "3.0 − Pro",
                                         "Plus − Ultra"],
          [[s, str(n(s)), cell(PLUS, s), cell(BASE, s), cell(BARK, s), pair(BARK, PLUS, s), pair(BARK, BASE, s),
            pair(ULTRA, PLUS, s)] for s in CORE])

    table("Another voice in the room", ["Set", "n", *(NAMES[e] for e in MAIN), "Fluid − Ultra", "Bark − Ultra",
                                        "Fluid − Bark"],
          [[s, str(n(s)), *(cell(e, s) for e in MAIN), pair(ULTRA, FLUID, s), pair(ULTRA, BARK, s),
            pair(BARK, FLUID, s)] for s in MIXED + SVQ])
    table("Cost of the other voice (the same 100 LibriSpeech utterances, mixed − clean)",
          ["Level", *(NAMES[e] for e in MAIN)],
          [[s, *(pair(e, e, s, "ls-clean") for e in MAIN)] for s in MIXED])

    noise = {}
    for e in MAIN:
        for s in NOISE:
            r = rows(e, s)
            if r:
                noise[f"{e}@{s}"] = [x["hyp"] for x in r if x["hyp"].strip()]
    table("Noise clips (6, no speech): clips with any text", ["Engine", "through the VAD", "straight to the model"],
          [[NAMES[e], *(str(len(noise.get(f"{e}@{s}", []))) + (f": {noise[f'{e}@{s}']}" if noise.get(f"{e}@{s}") else "")
                         for s in NOISE)] for e in MAIN])

    table("Fluid int8-compute against Fluid as published and Ultra",
          ["Set", "Fluid", "int8-compute", "int8-compute − Fluid", "int8-compute − Ultra"],
          [[s, cell(FLUID, s), cell(FLUID, f"{s}@int8c"), pair(FLUID, FLUID, f"{s}@int8c", s),
            pair(ULTRA, FLUID, f"{s}@int8c", s)] for s in EN + MIXED + SVQ])
    table("Bark Pro and Ultra: int8 against fp32", ["Set", "Bark int8", "Bark fp32", "Ultra int8", "Ultra fp32",
                                                     "Bark int8 − fp32", "Ultra int8 − fp32", "Bark fp32 − Ultra fp32"],
          [[s, cell(BARK, s), cell(BARK, f"{s}@fp32"), cell(ULTRA, s), cell(ULTRA_FP32, s),
            pair(BARK, BARK, s, f"{s}@fp32"), pair(ULTRA_FP32, ULTRA, s), pair(ULTRA_FP32, BARK, f"{s}@fp32", s)]
           for s in FP32])
    table("Per-channel int8 encoders (pc) against the shipped recipe's per-tensor ones",
          ["Set", "Bark pc", "Ultra pc", "Bark pc − Bark", "Ultra pc − Ultra", "Bark pc − Ultra pc", "Bark pc − Ultra",
           "Fluid − Ultra pc"],
          [[s, cell(BARK, f"{s}@pc"), cell(ULTRA, f"{s}@pc"), pair(BARK, BARK, f"{s}@pc", s),
            pair(ULTRA, ULTRA, f"{s}@pc", s), pair(ULTRA, BARK, f"{s}@pc", f"{s}@pc"),
            pair(ULTRA, BARK, f"{s}@pc", s), pair(ULTRA, FLUID, s, f"{s}@pc")] for s in PC])
    for label, e, tag in (("Bark pc", BARK, "@pc"), ("Ultra pc", ULTRA, "@pc"), ("Fluid int8c", FLUID, "@int8c")):
        errors = words = 0.0
        for s in REAL:
            err, w = per_utterance_errors(rows(e, s + tag), "en")
            errors, words = errors + err.sum(), words + w.sum()
        pooled[label] = round(float(100 * errors / words), 2)
    print(f"\nPooled over the same sets: Bark pc {pooled['Bark pc']}, Ultra pc {pooled['Ultra pc']}, "
          f"Fluid int8c {pooled['Fluid int8c']}")
    lines, identical = [], {}
    for s in ("ls-clean", "ls-other", "ami-ihm"):
        a, b = rows(FLUID, f"{s}@fluidref"), rows(FLUID, f"{s}@direct")
        same = sum(x["hyp"].strip() == y["hyp"].strip() for x, y in zip(
            sorted(a, key=lambda r: r["id"]), sorted(b, key=lambda r: r["id"]))) if a and b else 0
        identical[s] = [same, len(b or [])]
        lines.append([s, cell(FLUID, f"{s}@fluidref"), cell(FLUID, f"{s}@direct"),
                      pair(FLUID, FLUID, f"{s}@direct", f"{s}@fluidref"), f"{same} / {len(b or [])}"])
    table("Fluid in sherpa-onnx − FluidVoice's own pipeline (both without the VAD)",
          ["Set", "FluidVoice's", "sherpa-onnx", "sherpa − theirs", "identical text"], lines)

    speed = {}
    f = res / "speed.jsonl"
    if f.exists():
        for r in map(json.loads, f.read_text().splitlines()):
            speed.setdefault((r["tag"], r["variant"], r["seconds"]), []).append(r["features_s"] + r["model_s"])
        med = {k: statistics.median(v) * 1000 for k, v in speed.items()}
        variants = sorted({k[1] for k in med}, key=lambda v: ["ultra", "bark", "fluid", "fluid-int8c", P110].index(v)
                          if v in ["ultra", "bark", "fluid", "fluid-int8c", P110] else 9)
        lines = []
        for v in variants:
            line = [v]
            for t in ("t2", "t4"):
                ms = [med.get((t, v, L)) for L in (5.0, 10.0, 20.0)]
                ult = [med.get((t, "ultra", L)) for L in (5.0, 10.0, 20.0)]
                line.append(" / ".join(f"{m:.0f}" if m else "–" for m in ms))
                line.append(" / ".join(f"{m / u:.2f}" if m and u else "–" for m, u in zip(ms, ult)))
            lines.append(line)
        table("Decode time, ms per utterance (features + model), median", ["Variant", "2 threads: 5 / 10 / 20 s",
              "× Ultra", "4 threads: 5 / 10 / 20 s", "× Ultra"], lines)
    mem = []
    f = res / "memory.jsonl"
    if f.exists():
        # the directory's name only: the full path is the benchmark host's
        mem = [{**r, "dir": Path(r["dir"]).name if r["dir"] else None}
               for r in map(json.loads, f.read_text().splitlines())]
        table("Memory, one 27 s utterance, 2 threads (MB above the process baseline)",
              ["Engine", "dir", "arena", "load", "peak"],
              [[r["engine"], r["dir"] or "", "on" if r["arena"] else "off",
                str(r["load_mb"]), str(r["peak_mb"])] for r in mem])

    if args.json:
        args.json.write_text(json.dumps({"wer": stats, "paired": pairs, "pooled_real_english": pooled,
                                         "noise_texts": noise, "fluid_identical_to_fluidvoice": identical,
                                         "speed_median_ms": {
                                             f"{t}|{v}|{L:g}": round(statistics.median(x) * 1000, 1)
                                             for (t, v, L), x in speed.items()},
                                         "memory": mem}, indent=1, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
