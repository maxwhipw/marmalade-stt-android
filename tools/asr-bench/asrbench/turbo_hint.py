"""Whisper turbo's language hint in #172's DF3 cells (#173).

    python -m asrbench.turbo_hint corpus --work $WORK --out $C --c172 $C172 [--speech N]
    python -m asrbench.cleanup prep --work $WORK --out $C --cands softagc,df3-al6 --deep-filter <deep-filter 0.5.6>
    python -m asrbench.turbo_hint jobs --work $WORK --out $C [--speech N] > jobs.txt   # then run_166.sh
    python -m asrbench.turbo_hint score --out $C --c172 $C172 > report.md

#172 ran turbo as the app did: Indonesian on Auto (the app offered no Indonesian hint), Urdu hinted. This
reruns, on #172's clips (its manifest rows, so prep rebuilds the same streams):
- Indonesian, every cell, hinted (`engine_hint` gives "id" since #173), today and DF3, against #172's Auto;
- Urdu's FLEURS clean and SVQ cells on Auto (`--hint auto`), today and DF3, against #172's hinted run:
  the app's path on Recognition language Auto, where the phone's language never sets the hint;
- 100 FLEURS English clean clips, today only, hinted "id", on Auto and hinted "en": what a wrong
  hint costs someone who speaks English on a phone whose language gives the hint.
A first job decodes `CHECK_N` Indonesian background-speech clips on Auto again: their transcripts must
match #172's, or the rebuilt streams differ from the ones #172 decoded. Decodes record the language turbo
decoded each Final in (`langs`), so Auto's flips are counted.
`--speech 400` extends Indonesian's background-speech cell past #172's 200 clips (SVQ's next clips in its
order), as #172's rule asks of a "needs more"; jobs then run that cell once per candidate.
Scoring as #172's (`df3_langs.wer_tests`, `tokens`): WER, paired bootstrap intervals.
"""

import argparse
import csv
import json
import random
from collections import Counter
from pathlib import Path

from . import df3_langs as D
from .run import read_jsonl

TURBO = D.TURBO
ID_CELLS = [*D.FLEURS_CELLS, *D.SVQ_CELLS]
UR_CELLS = ["clean", *D.SVQ_CELLS]
EN_N = 100
EN_HINTS = ("id", "auto", "en")
CHECK_N = 20
# #172's Icelandic flips (its "Why the eight are off"): letters Indonesian never writes.
ICELANDIC = set("ðþæ")


def ur_cell(cell: str) -> bool:
    return cell == "ur-clean" or cell.startswith("ur-svq-")


def corpus(args) -> None:
    """#172's id and ur rows, plus EN_N FLEURS English clean clips (shuffled, seed 173)."""
    from .run import load_audio

    rows = [r for r in read_jsonl(args.c172 / "corpus" / "manifest.jsonl")
            if r["cell"].startswith("id-") or ur_cell(r["cell"])]
    root = args.work / "raw" / "fleurs" / "en_us"
    seen, en = set(), []
    with (root / "test.tsv").open() as f:
        for x in csv.reader(f, delimiter="\t", quoting=csv.QUOTE_NONE):
            if x[0] not in seen:  # one recording per sentence
                seen.add(x[0])
                en.append(x)
    en.sort(key=lambda x: x[1])
    random.Random("173-en").shuffle(en)
    for x in en[:EN_N]:
        src = root / "test" / x[1]
        rows.append({"id": f"en-clean/fleurs-en-{src.stem}", "cell": "en-clean", "set": "fleurs-en", "lang": "en",
                     "src": str(src), "text": x[2], "clip": len(load_audio(src)), "cond": {"kind": "clean"}})
    if args.speech > D.SVQ_N:
        raw = args.out / "svq-raw"
        if not raw.exists():
            raw.symlink_to(args.c172 / "svq-raw")
        for r in D.svq_rows(args.out, "id", "id_id", D.SVQ_CELLS["svq-speech"], args.speech)[D.SVQ_N:]:
            rows.append({"id": f"id-svq-speech/{r['set']}-{r['id']}", "cell": "id-svq-speech", "set": r["set"],
                         "lang": "id", "src": r["src"], "text": r["text"], "clip": len(load_audio(r["src"])),
                         "cond": {"kind": "clean", "real": True}})
    dst = args.out / "corpus" / "manifest.jsonl"
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows))
    print(dict(Counter(r["cell"] for r in rows)))


def jobs(args) -> None:
    """run_166.sh job lines, one per cell and hint (turbo is slow), the background-speech cells first."""
    base = f"decode --engine {TURBO} --model-dir {args.work / D.MODEL_DIRS[TURBO]}"
    both = f"--cands {','.join(D.CANDS)}"
    if args.speech > D.SVQ_N:  # the extended cell's new clips, one job per candidate
        for cand in D.CANDS:
            print(f"{base} --cands {cand} --cells '^id-svq-speech$'")
        return
    print(f"{base} {both} --hint auto --limit {CHECK_N} --cells '^id-svq-speech$'")
    order = sorted(range(len(ID_CELLS)), key=lambda i: ID_CELLS[i] != "svq-speech")
    for i in order:
        print(f"{base} {both} --cells '^id-{ID_CELLS[i]}$'")
    for c in sorted(UR_CELLS, key=lambda c: c != "svq-speech"):
        print(f"{base} {both} --hint auto --cells '^ur-{c}$'")
    for h in EN_HINTS:
        print(f"{base} --cands {D.CANDS[0]} --hint {h} --cells '^en-clean$'")


def wer(rows: list[dict]) -> float:
    from . import cleanup as C

    st = [C.utt_stats(r, D.tokens) for r in rows]
    return 100 * sum(s["err"] for s in st) / max(sum(s["n"] for s in st), 1)


def flips(rows: list[dict], lang: str) -> str:
    """Clips with a Final decoded in another language (from `langs`), else with Icelandic letters."""
    if rows and all("langs" in r for r in rows):
        n = sum(any(x != lang for x in r["langs"]) for r in rows)
        other = Counter(x for r in rows for x in set(r["langs"]) if x != lang)
        top = ", ".join(f"{k} {v}" for k, v in other.most_common(3))
        return f"{n}" + (f" ({top})" if top else "")
    return f"{sum(any(ch in ICELANDIC for ch in r['hyp']) for r in rows)} ðþæ"


def verdict_line(c172: Path, hinted: dict[str, dict], n_cell: dict[str, int]) -> str:
    """#172's decision rule for Indonesian with the hinted decodes: their WER and deletion tests, and #172's
    gate tests (the gate doesn't depend on the engine), under Holm's correction."""
    ref_df3 = {x["id"]: x["ref"] for x in read_jsonl(c172 / "turn" / "_ref_df3.jsonl")}
    gate = {c: D.gate_tests(read_jsonl(c172 / "turn" / D.CANDS[0] / f"id-{c}.jsonl"),
                            read_jsonl(c172 / "turn" / D.CANDS[1] / f"id-{c}.jsonl"), ref_df3) for c in D.FLEURS_CELLS}
    missing = [c for c in ID_CELLS if not hinted.get(c) or hinted[c]["wer"]["n"] < n_cell.get(c, 0)]
    rerun = {c for c, t in hinted.items() if t and t["wer"]["n"] > {**D.FLEURS_CELLS, **dict.fromkeys(D.SVQ_CELLS, D.SVQ_N)}[c]}
    v = D.verdict("id", {TURBO: hinted}, gate, {TURBO: missing}, rerun)["engines"][TURBO]
    losses = "; ".join(f"{x['test']} {x['diff']:+.2f} [{x['lo']:+.2f}, {x['hi']:+.2f}] on {x['n']}"
                       f"{'*' if x['holm'] else ''}{' (rerun cell)' if x['rerun'] else ''}"
                       for x in v["losses"]) or "none"
    return (f"#172's rule with the hint: **{v['verdict']}** ({v['tests']} tests; losses, * survives Holm: "
            f"{losses}).")


def score(args) -> None:
    from . import cleanup as C

    def res(root: Path, engine: str, cand: str, cell: str) -> list[dict]:
        return read_jsonl(root / "results" / engine / cand / f"{cell}.jsonl")

    a, b = D.CANDS
    print("# Whisper turbo's language hint in #172's DF3 cells (#173)\n")
    print("WER in %; Δ in points with its 95 % paired bootstrap interval (▲ worse, ▼ better: the interval "
          "excludes 0). Flips: clips with a Final turbo decoded in another language (Auto) or, where the "
          "run didn't record it (#172's), clips with ð, þ or æ.\n")
    for lang, cells, auto_root, auto_eng, hint_root, hint_eng in (
            ("id", ID_CELLS, args.c172, TURBO, args.out, TURBO),
            ("ur", UR_CELLS, args.out, f"{TURBO}@hint-auto", args.c172, TURBO)):
        print(f"## {lang}: Auto against the {lang} hint\n")
        print("| cell | n | Auto today | Auto Δ DF3 | Auto flips today → DF3 | hinted today | hinted Δ DF3 "
              "| hint − Auto, today | hint − Auto, DF3 |")
        print("|---|---|---|---|---|---|---|---|---|")
        hinted: dict[str, dict] = {}
        for c in cells:
            cell = f"{lang}-{c}"
            au = {k: res(auto_root, auto_eng, k, cell) for k in (a, b)}
            hi = {k: res(hint_root, hint_eng, k, cell) for k in (a, b)}
            ids = set.intersection(*({r["id"] for r in x} for x in (*au.values(), *hi.values())))
            if not ids:
                print(f"| {c} | 0 | | | | | | | |")
                continue
            # The verdict takes every hinted clip, also those #172 didn't run on Auto (a --more cell).
            hinted[c] = D.wer_tests(*(res(hint_root, hint_eng, k, cell) for k in (a, b)))
            au = {k: [r for r in v if r["id"] in ids] for k, v in au.items()}
            hi = {k: [r for r in v if r["id"] in ids] for k, v in hi.items()}
            t_au, t_hi = D.wer_tests(au[a], au[b]), D.wer_tests(hi[a], hi[b])
            g_a, g_b = D.wer_tests(au[a], hi[a]), D.wer_tests(au[b], hi[b])
            print(f"| {c} | {len(ids)} | {wer(au[a]):.1f} | {D.fmt(t_au['wer'])} | {flips(au[a], lang)} → "
                  f"{flips(au[b], lang)} | {wer(hi[a]):.1f} | {D.fmt(t_hi['wer'])} | {D.fmt(g_a['wer'])} "
                  f"| {D.fmt(g_b['wer'])} |")
        print()
        if lang == "id":
            n_cell = Counter(r["cell"].split("-", 1)[1] for r in C.load_manifest(args.out, "^id-"))
            print(verdict_line(args.c172, hinted, n_cell), "\n")
    same = total = 0
    for k in (a, b):
        old = {r["id"]: r["hyp"] for r in res(args.c172, TURBO, k, "id-svq-speech")}
        new = res(args.out, f"{TURBO}@hint-auto", k, "id-svq-speech")
        total += len(new)
        same += sum(old.get(r["id"]) == r["hyp"] for r in new)
    print(f"Rebuilt streams: {same} of {total} Auto transcripts match #172's (id-svq-speech, both candidates).\n")
    print("## English with another language's hint (today, FLEURS clean)\n")
    runs = {h: res(args.out, f"{TURBO}@hint-{h}", a, "en-clean") for h in EN_HINTS}
    ids = set.intersection(*({r["id"] for r in v} for v in runs.values())) if all(runs.values()) else set()
    runs = {h: [r for r in v if r["id"] in ids] for h, v in runs.items()}
    print("| hint | n | WER | Δ against Auto | Finals decoded as |")
    print("|---|---|---|---|---|")
    for h in EN_HINTS:
        if not ids:
            break
        d = "" if h == "auto" else D.fmt(D.wer_tests(runs["auto"], runs[h])["wer"])
        langs = Counter(x for r in runs[h] for x in r.get("langs", []))
        print(f"| {h} | {len(ids)} | {wer(runs[h]):.1f} | {d} | "
              f"{', '.join(f'{k} {v}' for k, v in langs.most_common(3))} |")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["corpus", "jobs", "score"])
    ap.add_argument("--work", type=Path)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--c172", type=Path, help="#172's output directory (its manifest and results)")
    ap.add_argument("--speech", type=int, default=D.SVQ_N, help="corpus: clips in id-svq-speech; jobs: run only its new clips")
    args = ap.parse_args()
    {"corpus": corpus, "jobs": jobs, "score": score}[args.cmd](args)


if __name__ == "__main__":
    main()
