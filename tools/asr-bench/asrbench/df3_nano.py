"""DeepFilterNet3 at 6 dB under Cohere Transcribe 2.0 Nano (#203): do the noise-cleanup defaults still hold?

    python -m asrbench.df3_nano corpus --work $WORK --out $C --noise-root $NOISE --svq <dir of SVQ parquets> [--more CELL=N]
    python -m asrbench.df3_nano jobs --out $C > jobs.txt            # one `cell` job per cell, for run_166.sh
    python -m asrbench.df3_nano cell --work $WORK --out $C --cell es-road0 --deep-filter <deep-filter 0.5.6>
    python -m asrbench.df3_nano score --work $WORK --out $C > tables.md       # and $C/score.json

(`run_203.sh` runs them in turn.) #172 (`df3_langs`) set the defaults on the engines the app recommended then; the
Nano has been the pick in most of its 14 languages since #202. Same two candidates (`softagc`, today; `df3-al6`), same
pipeline (`cleanup.prep`, `decode`, `turn`), clips, noise and decision rule, on the Nano's shipped files through the
venv's own sherpa-onnx, told the language, in clean mode (`cohere2.NativeCohere2Transcriber`).

**Cells.** `<lang>-<cell>`: `df3_langs`'s FLEURS cells (the same clips and noise: the seeds are its own) and SVQ cells,
plus `quiet`: the clean clips at `cleanup.QUIET_DBFS` over the mic floor. English, which #172 left to #166, gets the
FLEURS cells too and the mix #166/#186 used, as `mix-<cell>` (`MIX`: LibriSpeech, AMI and dictation, 200 clips a cell;
AMI meetings; SVQ quiet and with a podcast or TV playing). Real recordings and meetings get no end-of-dictation runs.

**Disk.** A cell's cleaned streams are up to 0.7 GB, all of them about 60: each `cell` job works in `$C/cells/<cell>/`,
makes its streams, decodes them, runs the gate and deletes them. A stopped job picks up where it was.

**Scoring** and the rule are `df3_langs`'s (`verdict`: Holm over a language's tests; a loss only before the correction
"needs more": rerun with `--more CELL=N`, judged before it; `mix-` cells grow together, `--more mix=2`). `MIX_FIXED`
cells can't grow. Added: the clean and quiet cells pooled over the languages (`pooled`), since a small cost in a quiet
room is under what one language's 200 clips can show.
"""

import argparse
import json
import os
import random
import shutil
import sys
from pathlib import Path
from types import SimpleNamespace

import numpy as np

from . import cleanup as C
from . import df3_langs as D

ENGINE = "cohere-transcribe-2-nano"
# The Nano's languages: today's default-on ones first (NoiseReduction.DEFAULT_ON_LANGUAGES), then the four that are off.
DEFAULT_ON = ("en", "es", "pt", "it", "ar", "vi", "pl", "nl", "el", "zh")
DEFAULT_OFF = ("fr", "de", "ja", "ko")
LANGS = (*DEFAULT_ON, *DEFAULT_OFF)
SOURCES = {"en": ("en_us", None), **{x: D.BY_LANG[x][1:3] for x in LANGS if x != "en"}}
CELLS = {"clean": 200, "quiet": 200, **{c: n for c, n in D.FLEURS_CELLS.items() if c != "clean"}}
MIX = ("clean", "quiet", "road-5", "road-0", "fan-0", "kitchen-0", "tv-5", "tv-0", "talker-10", "talker-0", "room",
       "room-road10", "meet-10", "meet-20", "svq-clean", "svq-bg")
MIX_FIXED = ("mix-meet-10", "mix-meet-20")


def language(cell: str) -> str:
    return "en" if cell.startswith("mix-") else cell.split("-", 1)[0]


def name_in_language(cell: str) -> str:
    """The cell's name inside its language: `road0` for es-road0, the whole name for the mix."""
    return cell if cell.startswith("mix-") else cell.split("-", 1)[1]


def has_gate(cell: str) -> bool:
    return "svq" not in cell and "meet" not in cell


def default_size(cell: str) -> int | None:
    """#203's first-run size; None: whatever the mix gives (`--more mix=K` multiplies it)."""
    return None if cell.startswith("mix-") else CELLS.get(name_in_language(cell), D.SVQ_N)


# ─── corpus ──────────────────────────────────────────────────────────────────

def fleurs_cells(lang: str, rows: list[dict], sizes: dict[str, int], length, pools, rirs, music) -> list[dict]:
    """`df3_langs.corpus`'s rows for one language, plus `quiet`. A cell asked for more clips than lie outside the TV's
    pool takes the pool's too (never the TV cell itself, whose TV speaks them)."""
    k = D.tv_pool_size(len(rows))
    targets, pool = rows[:-k], rows[-k:]
    out = []
    for cell, n0 in CELLS.items():
        n_cell = sizes.get(f"{lang}-{cell}", n0)
        clips = targets if cell == "tv5" else [*targets, *pool]
        if n_cell > len(clips):
            raise SystemExit(f"{lang}-{cell}: {n_cell} clips asked, FLEURS has {len(clips)}")
        for r in clips[:n_cell]:
            prng = random.Random(f"{D.SEED}-{lang}-{r['id']}-{cell}")
            n = C.stream_len(length(r["src"]))
            if cell == "clean":
                cond = {"kind": "clean"}
            elif cell == "quiet":
                cond = {"kind": "level", "dbfs": C.QUIET_DBFS}
            elif cell == "tv5":
                cond = D.tv_spec(pool, r["text"], n, prng, music, rirs, length)
            else:
                kind = cell.rstrip("0123456789")
                f = prng.choice(pools[kind])
                cond = {"kind": "noise", "snr": int(cell[len(kind):]), "file": f,
                        "start": prng.randrange(0, max(1, length(f) - n))}
            out.append({"id": f"{lang}-{cell}/{r['set']}-{r['id']}", "cell": f"{lang}-{cell}", "set": r["set"],
                        "lang": lang, "src": r["src"], "text": r["text"], "clip": length(r["src"]), "cond": cond})
    return out


def mix_cells(rows: list[dict]) -> list[dict]:
    """`cleanup.corpus`'s rows for the cells in MIX, renamed `mix-<cell>`."""
    return [{**r, "id": "mix-" + r["id"], "cell": "mix-" + r["cell"]} for r in rows if r["cell"] in MIX]


def corpus(args) -> None:
    from .run import load_audio

    length = C.Lengths()
    pools, rirs = C.noise_pools(args.noise_root), C.rir_pool(args.noise_root)
    music = sorted(str(p) for p in (args.noise_root / "backgrounds_test" / "music").glob("*.wav"))
    assert pools["road"] and pools["kitchen"] and rirs and music
    sizes = D.cell_sizes(args.more)
    args.out.mkdir(parents=True, exist_ok=True)
    link = args.out / "svq-raw"
    if not link.exists():
        link.symlink_to(args.svq.resolve())
    rows: list[dict] = []
    for lang in LANGS:
        config, locale = SOURCES[lang]
        fl = D.fleurs_rows(args.work, args.out, lang, config)
        rows += fleurs_cells(lang, fl, sizes, length, pools, rirs, music)
        for cell, cond in (D.SVQ_CELLS if locale else {}).items():
            for r in D.svq_rows(args.out, lang, locale, cond, sizes.get(f"{lang}-{cell}", D.SVQ_N)):
                rows.append({"id": f"{lang}-{cell}/{r['set']}-{r['id']}", "cell": f"{lang}-{cell}", "set": r["set"],
                             "lang": lang, "src": r["src"], "text": r["text"], "clip": length(r["src"]),
                             "cond": {"kind": "clean", "real": True}})
        levels = [20 * np.log10(C.rms(load_audio(r["src"]))) for r in fl[:CELLS["clean"]]]
        print(f"{lang}: clean clips' level, median {np.median(levels):.0f} dBFS RMS", file=sys.stderr, flush=True)
    mix = args.out / "mix"
    C.corpus(SimpleNamespace(work=args.work, out=mix, noise_root=args.noise_root, krisp=None,
                             ami=args.work / "raw" / "ami", scale=sizes.get("mix", 1)))
    rows += mix_cells(C.load_manifest(mix))
    by_cell: dict[str, list[dict]] = {}
    for r in rows:
        by_cell.setdefault(r["cell"], []).append(r)
    for cell, rs in by_cell.items():
        d = args.out / "cells" / cell / "corpus"
        d.mkdir(parents=True, exist_ok=True)
        tmp = d / "manifest.tmp"
        tmp.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rs))
        tmp.replace(d / "manifest.jsonl")
    print(f"{len(rows)} clips in {len(by_cell)} cells", file=sys.stderr)


def cells_of(out: Path) -> list[str]:
    """Every cell, in the languages' order, English's mix after its FLEURS cells."""
    names = [p.parent.parent.name for p in (out / "cells").glob("*/corpus/manifest.jsonl")]
    order = [f"{x}-{c}" for x in LANGS for c in (*CELLS, *D.SVQ_CELLS)]
    mix = [f"mix-{c}" for c in MIX]
    order[order.index("es-clean"):order.index("es-clean")] = mix
    return sorted(names, key=order.index)


# ─── one cell ────────────────────────────────────────────────────────────────

def complete(d: Path, cell: str) -> bool:
    """Both candidates decoded on every clip of the manifest, and the gate run where the cell has one."""
    from .run import read_jsonl

    ids = {r["id"] for r in C.load_manifest(d)}
    paths = [d / "results" / ENGINE / c / f"{cell}.jsonl" for c in D.CANDS]
    if has_gate(cell):
        paths += [d / "turn" / c / f"{cell}.jsonl" for c in D.CANDS]
    return all(ids <= {r["id"] for r in read_jsonl(p)} for p in paths)


def cell(args) -> None:
    d = args.out / "cells" / args.cell
    if complete(d, args.cell):
        print(f"{args.cell}: already complete")
        return
    a = SimpleNamespace(work=args.work, out=d, cells="", cands=",".join(D.CANDS), workers=args.threads,
                        deep_filter=args.deep_filter, noise_root=None, voxlock=None, students=None, alkove=None,
                        gtcrn=None, engine=ENGINE, model_dir=None, hint=None, threads=args.threads, limit=args.limit)
    if args.limit:  # a smoke test: the first clips only
        path = d / "corpus" / "manifest.jsonl"
        path.write_text("".join(x + "\n" for x in path.read_text().splitlines()[:args.limit]))
    C.prep(a)
    if args.cell.endswith("-clean") and has_gate(args.cell):
        D.refs(a)  # the end-of-speech reference after DF3, which every cell of these clips is scored against
    C.decode(a)
    if has_gate(args.cell):
        C.TURN_MODES[:] = [D.GATE_MODE]  # the one mode the rule scores
        C.turn(a)
    if not complete(d, args.cell):
        raise SystemExit(f"{args.cell}: clips missing after the run")
    shutil.rmtree(d / "prep")
    shutil.rmtree(d / "tmp", ignore_errors=True)


def jobs(args) -> None:
    for c in cells_of(args.out):
        if not complete(args.out / "cells" / c, c):
            print(f"cell --cell {c} --deep-filter {args.deep_filter} --threads {args.threads}")


# ─── score ───────────────────────────────────────────────────────────────────

def tokens(text: str, lang: str) -> str:
    """`df3_langs.tokens`, with Whisper's English normaliser for English (numbers, contractions), as #166 scored it."""
    from .score import normalise

    return normalise(text, lang) if lang == "en" else D.tokens(text, lang)


def pooled(cells: list[tuple[np.ndarray, np.ndarray, np.ndarray]], reps: int = D.BOOT) -> dict:
    """The mean over languages of (b - a) / n in points: each language counts once, its clips resampled within it.
    cells: per language (errors today, errors DF3, reference words) per clip."""
    rng = np.random.default_rng(14)
    diffs, points, base = [], [], []
    for a, b, n in cells:
        idx = rng.integers(0, len(a), (reps, len(a)))
        diffs.append((b[idx].sum(1) - a[idx].sum(1)) / np.maximum(n[idx].sum(1), 1) * 100)
        points.append(100 * (b.sum() - a.sum()) / n.sum())
        base.append(100 * a.sum() / n.sum())
    d = np.mean(diffs, axis=0)
    lo, hi = np.percentile(d, [2.5, 97.5])
    return {"langs": len(cells), "base": float(np.mean(base)), "diff": float(np.mean(points)), "lo": float(lo), "hi": float(hi)}


def score(args) -> None:
    from .run import read_jsonl

    root = args.out / "cells"
    cells = cells_of(args.out)
    ref_df3 = {D.clip_key(x["id"]): x["ref"] for c in cells for x in read_jsonl(root / c / "turn" / "_ref_df3.jsonl")}
    first = json.loads((args.out / "first-sizes.json").read_text())
    langs = {x: {"wer": {}, "gate": {}, "missing": [], "rerun": set()} for x in LANGS}
    per_clip: dict[str, tuple] = {}
    for c in cells:
        d, lang, name = root / c, language(c), name_in_language(c)
        L = langs[lang]
        n = len(C.load_manifest(d))
        res = [read_jsonl(d / "results" / ENGINE / x / f"{c}.jsonl") for x in D.CANDS]
        t = D.wer_tests(*res, tok=tokens)
        if t:
            L["wer"][name] = t
            b = {r["id"]: r for r in res[1]}
            st = [(C.utt_stats(r, tokens), C.utt_stats(b[r["id"]], tokens)) for r in res[0] if r["id"] in b]
            per_clip[c] = tuple(np.array(v, float) for v in zip(*[(x["err"], y["err"], x["n"]) for x, y in st]))
        if has_gate(c):
            turns = [read_jsonl(d / "turn" / x / f"{c}.jsonl") for x in D.CANDS]
            g = D.gate_tests(*turns, {x["id"]: ref_df3.get(D.clip_key(x["id"])) for x in turns[1]})
            if g:
                L["gate"][name] = g
        if not complete(d, c):
            L["missing"].append(name)
        if n > first[c]:
            L["rerun"].add(name)
    verdicts = {x: D.verdict(x, {ENGINE: L["wer"]}, L["gate"], {ENGINE: L["missing"]}, L["rerun"], rec=(ENGINE,))
                for x, L in langs.items() if L["wer"]}
    pools = {}
    for kind in CELLS:
        for label, group in (("WER", [x for x in LANGS if x not in D.CER_LANGS]),
                             ("CER", [x for x in LANGS if x in D.CER_LANGS])):
            have = [per_clip[f"{x}-{kind}"] for x in group if f"{x}-{kind}" in per_clip]
            if have:
                pools[f"{kind} {label}"] = pooled(have)
    json.dump({"verdicts": verdicts, "pooled": pools,
               "langs": {x: {"wer": L["wer"], "gate": L["gate"], "rerun": sorted(L["rerun"])} for x, L in langs.items()}},
              (args.out / "score.json").open("w"), indent=1)
    print_tables(langs, verdicts, pools)


def print_tables(langs: dict, verdicts: dict, pools: dict) -> None:
    print("# DF3 at 6 dB under Cohere Transcribe 2.0 Nano: tables (#203)\n")
    print("Δ = DF3 6 dB − today (SoftAgc) in points, [95 % paired bootstrap interval]; ▲ / ▼: the interval excludes 0 "
          "(▲ worse); (rerun): a cell made bigger after a needs-more, judged before Holm's correction.\n")
    print("## Pooled over the languages (each counts once)\n")
    print("| cell | languages | today % | Δ |\n|---|---|---|---|")
    for k, p in pools.items():
        print(f"| {k} | {p['langs']} | {p['base']:.2f} | {D.fmt(p)} |")
    print("\n## Verdicts\n\n| language | default today | verdict | losses (* survives Holm) | explained by the FLEURS reference |")
    print("|---|---|---|---|---|")
    for x, v in verdicts.items():
        e = v["engines"][ENGINE]
        ls = "; ".join(f"{y['test']} {y['diff']:+.2f} [{y['lo']:+.2f}, {y['hi']:+.2f}]{'*' if y['holm'] else ''}"
                       f"{' (rerun)' if y['rerun'] else ''}" for y in e["losses"]) or "–"
        if e["missing"]:
            ls += f" (not fully run: {', '.join(e['missing'])})"
        print(f"| {x} | {'on' if x in DEFAULT_ON else 'off'} | **{e['verdict']}** | {ls} | {', '.join(v['artefacts']) or '–'} |")
    for x, L in langs.items():
        if not L["wer"]:
            continue
        m = "CER" if x in D.CER_LANGS else "WER"
        print(f"\n## {x}\n\n| cell | clips | {m} today % | Δ {m} | last word deleted % | first word deleted % | early ends % "
              "| missed ends % | median end delay s |\n|" + "---|" * 9)
        for c, t in L["wer"].items():
            g = L["gate"].get(c, {})

            def pair(v: dict | None, f: str = ".1f") -> str:
                return f"{v['base']:{f}} → {v['var']:{f}}{' ▲' if D.worse(v) else ' ▼' if v['hi'] < 0 else ''}" if v else "–"

            print(f"| {c}{' (rerun)' if c in L['rerun'] else ''} | {t['wer']['n']} | {t['wer']['base']:.2f} | {D.fmt(t['wer'])} | "
                  f"{pair(t['last_del'])} | {pair(t['first_del'])} | {pair(g.get('early'))} | {pair(g.get('missed'))} | "
                  f"{pair(g.get('delay'), '.2f')} |")


def sizes(args) -> None:
    """first-sizes.json, once, after the first corpus: what a rerun's cells are bigger than."""
    path = args.out / "first-sizes.json"
    if not path.exists():
        path.write_text(json.dumps({c: len(C.load_manifest(args.out / "cells" / c)) for c in cells_of(args.out)}, indent=1))


def main() -> None:
    os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["corpus", "sizes", "jobs", "cell", "score"])
    ap.add_argument("--work", type=Path)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--noise-root", type=Path)
    ap.add_argument("--svq", type=Path, help="corpus: the dir with SVQ's utts_<locale>_<condition>.parquet (#172's)")
    ap.add_argument("--more", action="append", default=[], help="corpus: <lang>-<cell>=N, or mix=K (K times the clips); "
                    "repeat every earlier rerun's")
    ap.add_argument("--cell")
    ap.add_argument("--deep-filter", type=Path)
    ap.add_argument("--threads", type=int, default=4, help="cell: decode threads and prep workers")
    ap.add_argument("--limit", type=int, help="cell: cut the cell to its first N clips (a smoke test)")
    args = ap.parse_args()
    {"corpus": corpus, "sizes": sizes, "jobs": jobs, "cell": cell, "score": score}[args.cmd](args)


if __name__ == "__main__":
    main()
