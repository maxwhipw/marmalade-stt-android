"""Disfluency removal: what an engine drops from conversational speech, and what it shouldn't (#110).

    python -m asrbench.disfluency prepare --work ..        # data/disfl/ from DisfluencySpeech's test split
    python -m asrbench.disfluency score --work .. --results results-107 ENGINE[@VARIANT] ...
    python -m asrbench.disfluency fillers --work .. --results results-107 --set ami-ihm ENGINE[@VARIANT] ...

DisfluencySpeech (amaai-lab/DisfluencySpeech, Apache-2.0, open without an account; Wang & Herremans 2024,
arXiv 2406.08820): one speaker re-performing Switchboard utterances, fillers and false starts included, in
studio quality. Its test split has 250 clips, each with Switchboard's disfluency annotation:
`{F uh,}` filled pauses, `{D you know,}` discourse markers, `{E I mean,}` editing terms, `{C but}`
conjunctions, `[ reparandum + repair ]` false starts and repeats, `<laughter>` events.

`prepare` writes the clips as 16 kHz WAVs (`raw/disfl/`) and a manifest whose reference is transcript A (every
word spoken, events dropped), plus each clip's annotation.

`score` aligns each hypothesis (words lower-cased, punctuation dropped) with the annotated word sequence and
counts, per kind of word, how many the engine dropped:
- `F` filled pauses, `D`/`E` discourse markers and editing terms, `R` reparanda (the false start or the first
  copy of a repeat): a cleanup engine should drop these;
- `content`: every other word (what DisfluencySpeech's transcript C keeps). Dropping these is an error; a
  verbatim engine drops a few too, so compare against one.
It also prints WER against transcript A (verbatim) and C (cleaned), and the same with the app's rule-based
"Remove filler words" (textproc's `Fillers`, `TextProcConfig.DEFAULT_FILLER_WORDS`) applied first, as
`ENGINE+fillers`.

`fillers` is the out-of-domain check for any set whose references keep fillers (AMI's do: real meetings, other
speakers than DisfluencySpeech's one actor, whose train split a cleanup model may have seen): fillers (the app's
filler words) and immediate word repeats in the references and in each engine's output, and WER with the fillers
taken out of both, so it counts only the other words (removed repeats still count, as the references keep them).
"""

import argparse
import re
from pathlib import Path

from .prepare_data import write_manifest
from .run import read_jsonl

REPO = "amaai-lab/DisfluencySpeech"
REVISION = "b7da294fe3a70dd96df6640893f2a5dfc2c87638"
TEST_PARQUET = ("data/test-00000-of-00001.parquet",
                "e78837be393206fc0ae6a0cefb4ec8c942c3e26401640eb8af67cf0dac21b4b0")
USER_AGENT = "marmalade-research-bot"
# textproc's TextProcConfig.DEFAULT_FILLER_WORDS (whole words, lower case or capitalised)
APP_FILLERS = {"um", "umm", "ummm", "uhm", "uh", "uhh", "uhhh", "er", "erm", "ah", "ahh", "hm", "hmm", "hmmm"}
KINDS = ("F", "D", "E", "R", "content")


def words(text: str) -> list[str]:
    text = re.sub(r"[^\w' ]+", " ", text.lower().replace("’", "'"))
    return [w.strip("'") for w in text.split() if w.strip("'")]


def annotated_words(annotation: str) -> list[tuple[str, str]]:
    """(word, kind) for every spoken word of a Switchboard-style annotation."""
    out, braces, depth_r = [], [], [0]
    text = re.sub(r"<[^>]*>", " ", annotation)
    for tok in re.findall(r"\{[A-Z]|\}|\[|\+|\]|[^\s{}\[\]+]+", text):
        if tok.startswith("{"):
            braces.append(tok[1])
        elif tok == "}":
            braces and braces.pop()
        elif tok == "[":
            depth_r.append(1)  # inside a reparandum until "+"
        elif tok == "+":
            depth_r[-1] = 0
        elif tok == "]":
            len(depth_r) > 1 and depth_r.pop()
        else:
            for w in words(tok):
                kind = next((b for b in reversed(braces) if b in "FDE"), None)
                out.append((w, kind or ("R" if any(depth_r[1:]) else "content")))
    return out


def align(ref: list[tuple[str, str]], hyp: list[str]) -> list[str]:
    """Per annotated ref word: 'ok', 'sub' or 'del' on a minimum-edit alignment.

    Deleting a disfluency (any kind but content) costs a hair less than deleting a content word, so where a
    substitution and a deletion tie, the deletion lands on the disfluency: "papyrus, you know" heard as
    "pepperice" is papyrus misheard and "you know" dropped, not the other way round.
    """
    def dele(kind: str) -> float:
        return 1.0 if kind == "content" else 0.999

    n, m = len(ref), len(hyp)
    d = [[0.0] * (m + 1) for _ in range(n + 1)]
    for i in range(1, n + 1):
        d[i][0] = d[i - 1][0] + dele(ref[i - 1][1])
    for j in range(m + 1):
        d[0][j] = float(j)
    for i in range(1, n + 1):
        w, kind = ref[i - 1]
        for j in range(1, m + 1):
            d[i][j] = min(d[i - 1][j] + dele(kind), d[i][j - 1] + 1, d[i - 1][j - 1] + (w != hyp[j - 1]))
    ops, i, j = [], n, m
    while i > 0:
        w, kind = ref[i - 1]
        if j > 0 and d[i][j] == d[i - 1][j - 1] + (w != hyp[j - 1]):
            ops.append("ok" if w == hyp[j - 1] else "sub")
            i, j = i - 1, j - 1
        elif d[i][j] == d[i - 1][j] + dele(kind):
            ops.append("del")
            i -= 1
        else:
            j -= 1
    return ops[::-1]


def edits(ref: list[str], hyp: list[str]) -> int:
    prev = list(range(len(hyp) + 1))
    for i, x in enumerate(ref, 1):
        cur = [i]
        for j, y in enumerate(hyp, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (x != y)))
        prev = cur
    return prev[-1]


def prepare(work: Path) -> None:
    import hashlib
    import urllib.request

    import numpy as np
    import pyarrow.parquet as pq

    from .make_synthetic import write_wav
    from .backends import SAMPLE_RATE

    raw = work / "raw" / "disfl"
    raw.mkdir(parents=True, exist_ok=True)
    name, digest = TEST_PARQUET
    path = raw / Path(name).name
    if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != digest:
        url = f"https://huggingface.co/datasets/{REPO}/resolve/{REVISION}/{name}"
        req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        path.write_bytes(urllib.request.urlopen(req).read())
        if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
            raise SystemExit(f"sha256 mismatch for {name}")
    import miniaudio
    from scipy.signal import resample_poly

    rows = []
    for i, r in enumerate(pq.read_table(path).to_pylist()):
        d = miniaudio.decode(r["audio"]["bytes"], output_format=miniaudio.SampleFormat.FLOAT32, nchannels=1)
        x = np.asarray(d.samples, dtype=np.float32)
        if d.sample_rate != SAMPLE_RATE:
            g = np.gcd(d.sample_rate, SAMPLE_RATE)
            x = resample_poly(x, SAMPLE_RATE // g, d.sample_rate // g).astype(np.float32)
        wav = raw / f"disfl-{i:03d}.wav"
        write_wav(wav, x)
        rows.append({"id": f"disfl-{i:03d}", "audio": str(wav), "text": r["transcript_a"], "lang": "en",
                     "clean": r["transcript_c"], "annotated": r["transcript_annotated"]})
    write_manifest(work / "data" / "disfl", rows)


def score(work: Path, results: str, engines: list[str]) -> None:
    manifest = {r["id"]: r for r in read_jsonl(work / "data" / "disfl" / "manifest.jsonl")}
    total = {k: 0 for k in KINDS}
    for r in manifest.values():
        for _, kind in annotated_words(r["annotated"]):
            total[kind] += 1
    print(f"DisfluencySpeech test, {len(manifest)} clips; annotated words: "
          + ", ".join(f"{k} {total[k]}" for k in KINDS))
    print("| Engine | WER vs verbatim (A) | WER vs cleaned (C) | Fillers (F) dropped | Discourse/editing (D, E) dropped "
          "| False starts, repeats (R) dropped | Content words dropped | App filler words left |")
    print("|---|---|---|---|---|---|---|---|")
    for spec in engines:
        engine, _, variant = spec.partition("@")
        hyps = {h["id"]: h["hyp"] for h in read_jsonl(work / results / engine / f"disfl{'@' + variant if variant else ''}.jsonl")}
        for rule in (False, True):
            dropped = {k: 0 for k in KINDS}
            ea = ec = na = nc = left = 0
            for uid, r in manifest.items():
                hyp = words(hyps.get(uid, ""))
                if rule:
                    hyp = [w for w in hyp if w not in APP_FILLERS]
                left += sum(w in APP_FILLERS for w in hyp)
                ann = annotated_words(r["annotated"])
                for (_, kind), op in zip(ann, align(ann, hyp)):
                    dropped[kind] += op == "del"
                a, c = words(r["text"]), words(r["clean"])
                ea, na, ec, nc = ea + edits(a, hyp), na + len(a), ec + edits(c, hyp), nc + len(c)
            pct = lambda k: f"{100 * dropped[k] / max(total[k], 1):.{1 if k == 'content' else 0}f} %"
            de = 100 * (dropped["D"] + dropped["E"]) / max(total["D"] + total["E"], 1)
            print(f"| {spec}{'+fillers' if rule else ''} | {100 * ea / na:.2f} | {100 * ec / nc:.2f} | {pct('F')} | "
                  f"{de:.0f} % | {pct('R')} | {pct('content')} | {left} |")


def repeats(ws: list[str]) -> int:
    return sum(a == b for a, b in zip(ws, ws[1:]))


def fillers(work: Path, results: str, set_name: str, engines: list[str]) -> None:
    refs = {r["id"]: words(r["text"]) for r in read_jsonl(work / "data" / set_name / "manifest.jsonl")}
    print(f"{set_name}, {len(refs)} utterances: {sum(w in APP_FILLERS for r in refs.values() for w in r)} fillers and "
          f"{sum(repeats(r) for r in refs.values())} immediate repeats in the references")
    print("| Engine | Fillers written | Repeats written | WER without fillers |")
    print("|---|---|---|---|")
    for spec in engines:
        engine, _, variant = spec.partition("@")
        hyps = {h["id"]: words(h["hyp"])
                for h in read_jsonl(work / results / engine / f"{set_name}{'@' + variant if variant else ''}.jsonl")}
        errs = n = 0
        for uid, ref in refs.items():
            content = [w for w in ref if w not in APP_FILLERS]
            hyp = [w for w in hyps.get(uid, []) if w not in APP_FILLERS]
            errs, n = errs + edits(content, hyp), n + len(content)
        print(f"| {spec} | {sum(w in APP_FILLERS for h in hyps.values() for w in h)} | "
              f"{sum(repeats(h) for h in hyps.values())} | {100 * errs / n:.2f} |")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=("prepare", "score", "fillers"))
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results")
    ap.add_argument("--set", default="ami-ihm", help="for fillers")
    ap.add_argument("engines", nargs="*")
    args = ap.parse_args()
    if args.cmd == "prepare":
        prepare(args.work)
    elif args.cmd == "score":
        score(args.work, args.results, args.engines)
    else:
        fillers(args.work, args.results, args.set, args.engines)


if __name__ == "__main__":
    main()
