"""The #77 report's tables: Whisper turbo's stray tails, and what the two fixes change.

    python -m asrbench.report_77 restart --work .. --results results-77 fleurs-hi fleurs-ja ...
    python -m asrbench.report_77 rests --work .. --results results-77r --tag @allrests fleurs-hi-pairs ...

`restart`: runs made with `--no-restart-trim` (or before #77: the model's text), each Final put
through `restart.cut_restart` without the app's condition that the loop guard stopped the decode
(sherpa patch 0012): an upper bound on what the app trims. Per set: Finals, Finals changed, and the error
rate before and after with a 95 % paired bootstrap (2000 resamples over clips, seed 14); CER for
ja/zh/ko (and every set with `--cer`), WER otherwise, both after `score.normalise_world` (CER
without spaces, as #108); the changed Finals are listed.

`rests`: runs made with `--decode-all-rests`. Per set: the cut rests, how many the rule before #77
decoded (a VAD window or more, not near-silent) and how many it decodes now (also its loudest window
no more than `session.REST_MAX_DROP_DB` below the loudest window of the 1.5 s before the cut), the
decoded rests' level against that (min / median / max dB), and the error rate before and after with
the same bootstrap; every rest the level drop rules out is listed with its text.
"""
import argparse
import json
from pathlib import Path

import jiwer
import numpy as np

from .restart import cut_restart
from .score import _chunk_errors, normalise_world

CJK = {"ja", "zh", "ko"}


def _errors(rows: list[dict], chars: bool) -> tuple[np.ndarray, np.ndarray]:
    lang = rows[0]["lang"]
    norm = (lambda t: " ".join(normalise_world(t, lang).replace(" ", ""))) if chars else \
        (lambda t: normalise_world(t, lang))
    out = jiwer.process_words([norm(r["ref"]) or "-" for r in rows], [norm(r["hyp"]) for r in rows])
    return (np.array([sum(map(_chunk_errors, a)) for a in out.alignments], float),
            np.array([len(r) for r in out.references], float))


def paired(base: list[dict], var: list[dict], chars: bool) -> str:
    ea, n = _errors(base, chars)
    eb, _ = _errors(var, chars)
    rng = np.random.default_rng(14)
    boot = [(eb[s].sum() - ea[s].sum()) / n[s].sum() * 100
            for s in (rng.integers(0, len(n), len(n)) for _ in range(2000))]
    lo, hi = np.percentile(boot, [2.5, 97.5])
    return (f"{100 * ea.sum() / n.sum():.2f} | {100 * eb.sum() / n.sum():.2f} | "
            f"{100 * (eb.sum() - ea.sum()) / n.sum():+.2f} ({lo:+.2f} … {hi:+.2f})")


def read(path: Path) -> list[dict]:
    return [json.loads(line) for line in path.read_text().splitlines() if line.strip()]


def chars(lang: str, args) -> bool:
    return lang in CJK or args.cer


def restart(args) -> None:
    print("| Set | Clips | Finals | Changed | Error | Before | After | Difference (95 %) |")
    print("|---|---|---|---|---|---|---|---|")
    changed = []
    for s in args.sets:
        base = read(args.work / args.results / args.engine / f"{s}{args.tag}.jsonl")
        var, n_finals, n_changed = [], 0, 0
        for r in base:
            finals = [cut_restart(f) for f in r["finals"]]
            n_finals += len(finals)
            for a, b in zip(r["finals"], finals):
                if a != b:
                    n_changed += 1
                    changed.append((s, r["id"], a[len(b):].strip(), a[-60:]))
            var.append({**r, "hyp": " ".join(f for f in finals if f)})
        lang = base[0]["lang"]
        print(f"| {s} | {len(base)} | {n_finals} | {n_changed} | {'CER' if chars(lang, args) else 'WER'} | "
              f"{paired(base, var, chars(lang, args))} |")
    for s, i, cut, end in changed:
        print(f"- {s} {i}: cut 「{cut}」 from …{end}")


def _at_positions(r: dict) -> list[int]:
    """Where each rest ruled out by the level drop would sit among the Finals: the Finals decoded before
    it. run.py's "decodes" are in decode order and include those rests' own decodes (no pre-roll: their
    length is the rest's)."""
    probes = [x for x in r.get("rests", []) if not x[3] and x[4]]
    out, finals, k = [], 0, 0
    for seconds, _, tokens, _ in r.get("decodes", []):
        if k < len(probes) and abs(seconds - probes[k][0] / 16000) < 0.002:
            out.append(finals)
            k += 1
        elif tokens > 0:
            finals += 1
    return out + [finals] * (len(probes) - len(out))


def rests(args) -> None:
    print("| Set | Clips | Rests | Decoded before | Decoded now | Rest − before the cut, dB (min / median / max) | Error | "
          "Before | After | Difference (95 %) |")
    print("|---|---|---|---|---|---|---|---|---|---|")
    ruled_out = []
    for s in args.sets:
        now = read(args.work / args.results / args.engine / f"{s}{args.tag}.jsonl")
        before, total, dec_before, dec_now, gaps = [], 0, 0, 0, []
        for r in now:
            finals = list(r["finals"])
            probes = [x for x in r.get("rests", []) if not x[3] and x[4]]
            for x, at in sorted(zip(probes, _at_positions(r)), key=lambda p: -p[1]):
                finals.insert(at, x[4])
                ruled_out.append((s, r["id"], x))
            for samples, db, cut_db, decoded, text in r.get("rests", []):
                total += 1
                dec_now += decoded
                dec_before += decoded or bool(text)
                if decoded:
                    gaps.append(db - cut_db)
            before.append({**r, "hyp": " ".join(finals)})
        lang = now[0]["lang"]
        g = f"{min(gaps):+.1f} / {np.median(gaps):+.1f} / {max(gaps):+.1f}" if gaps else "–"
        print(f"| {s} | {len(now)} | {total} | {dec_before} | {dec_now} | {g} | {'CER' if chars(lang, args) else 'WER'} | "
              f"{paired(before, now, chars(lang, args))} |")
    for s, i, (samples, db, cut_db, _, text) in ruled_out:
        print(f"- {s} {i}: {samples / 16000:.2f} s, {cut_db - db:.1f} dB below the speech before the cut: 「{text}」")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("table", choices=["restart", "rests"])
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", required=True)
    ap.add_argument("--engine", default="whisper-turbo")
    ap.add_argument("--tag", default="", help="the runs' file tag, e.g. '@auto'")
    ap.add_argument("--cer", action="store_true", help="CER for every set, not only ja/zh/ko")
    ap.add_argument("sets", nargs="+")
    args = ap.parse_args()
    (restart if args.table == "restart" else rests)(args)


if __name__ == "__main__":
    main()
