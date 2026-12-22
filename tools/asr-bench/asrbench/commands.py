"""How reliable are the spoken commands (#153)? False fires on speech nobody meant as a command,
and misses when a command is said.

    commands/build-probe.sh $WORK/cmd-probe                    # the app's textproc + Probe.kt (no Gradle)
    python -m asrbench.commands corpus --work $WORK            # reference transcripts → data/cmd-text/
    python -m asrbench.commands prepare --work $WORK           # TTS clips of commands.tsv → data/cmd-miss/
    python -m asrbench.run --work $WORK --results results-153 --engine <id> cmd-miss <sets...>
    python -m asrbench.commands falsefires --work $WORK --runs parakeet-ultra@q4,parakeet-tdt-110m-en,whisper-turbo
    python -m asrbench.commands misses --work $WORK --runs parakeet-ultra@q4,parakeet-tdt-110m-en,whisper-turbo

Every judgement comes from the app's own code: `commands/Probe.kt` is compiled with `:textproc`'s
sources and runs `Commands.split` and `TextPipeline.process` with the commands off, with the app's
default (editing commands on, spoken punctuation off), and with both on. A command fired when
turning it on changed the text. This module only finds which phrase it was (`PHRASES`, mirrored
from `Commands.kt` and checked against it by `tests/test_commands.py`) and where it sat in the
utterance.

`corpus` writes one JSONL per source, `{id, text}`: every LibriSpeech test-clean and test-other
transcript, FLEURS en_us train/dev/test (each sentence once; FLEURS has several readers per
sentence), VoxPopuli English (the `original_text` of every train, dev and test segment, CC0; not
the ones it marks invalid) and the whole AMI corpus's
manual transcripts (one line per annotated segment). No audio.

`prepare` reads `commands.tsv`: each of the 13 spoken commands alone (after text already in the
field, `before`), at the end of an utterance and twice inside one, read by two Pocket TTS and two
Kitten voices (208 clips). **Synthetic**: TTS says each command clearly, with no pause before it.

`falsefires` counts commands in the reference texts and in the engines' Finals (`--runs`, from
`run.py` on the real-speech sets) where nobody said a command, per 10k utterances: anywhere (the
app's rule), at the start or end of the utterance, and as the whole utterance. It also counts
near misses, phrases a word away from a command that don't fire today.

`misses` runs each clip's Finals through the app's pipeline in order, starting from the row's
`before` text, with the command's switch on, and counts per engine and command whether the
command fired, whether the engine wrote the mark itself instead (spoken punctuation), or neither.
"""

from __future__ import annotations

import argparse
import csv
import gzip
import json
import os
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile
from collections import Counter, defaultdict
from pathlib import Path

from .prepare_data import FLEURS_REV, HF, download
from .run import read_jsonl
from .vocab_bench import KITTEN, POCKET

HERE = Path(__file__).resolve().parent.parent
TEXT_DIR = "cmd-text"
MISS_SET = "cmd-miss"
PROBE_MAIN = "app.marmalade.stt.textproc.ProbeKt"
VOXPOPULI_EN_TSV = "https://dl.fbaipublicfiles.com/voxpopuli/annotations/asr/asr_en.tsv.gz"

# Commands.kt's table: phrase → the token it makes. tests/test_commands.py keeps them in step.
EDITING = {"new line": "NL", "newline": "NL", "next line": "NL", "new paragraph": "NP", "next paragraph": "NP",
           "scratch that": "SCR"}
PUNCTUATION = {"period": "P.", "full stop": "P.", "comma": "P,", "question mark": "P?", "exclamation mark": "P!",
               "exclamation point": "P!", "colon": "P:", "semicolon": "P;"}
PHRASES = {**EDITING, **PUNCTUATION}
_W = r"[^\W_]"  # a letter or digit (Kotlin's Words.W also counts combining marks; English text has none)
_PHRASE = re.compile(
    rf"(?<!{_W})(?<!{_W}['’])(" + "|".join(r"\s+".join(map(re.escape, p.split()))
                                           for p in sorted(PHRASES, key=len, reverse=True)) + rf")(?!{_W}|['’])",
    re.IGNORECASE)

# Near misses: a word away from a command, and not one today. A mishearing or a looser rule could
# make them fire; today they are text.
NEAR = {
    "new lines / next lines": r"\b(?:new|next)[\s-]+lines\b",
    "new-line / next-line": r"\b(?:new|next)-line\b",
    "scratch this/it/the": r"\bscratch(?:es|ed|ing)?\s+(?:this|it|the)\b",
    "scratched/scratching that": r"\bscratch(?:es|ed|ing)\s+that\b",
    "new/next paragraphs": r"\b(?:new|next)\s+paragraphs\b",
    "periods": r"\bperiods\b",
    "full-stop / full stops": r"\bfull(?:-stop|\s+stops)\b",
    "commas": r"\bcommas\b",
    "semi-colon / semi colon": r"\bsemi[\s-]colons?\b",
    "colons": r"\bcolons\b",
    "question marks": r"\bquestion[\s-]+marks\b|\bquestion-mark\b",
    "exclamation marks/points": r"\bexclamation[\s-]+(?:marks|points)\b",
}
_NEAR = {k: re.compile(v, re.IGNORECASE) for k, v in NEAR.items()}


def phrases_in(text: str) -> list[str]:
    """The command phrases in [text], in order, lower case with single spaces."""
    return [" ".join(m.group(1).lower().split()) for m in _PHRASE.finditer(text)]


# ---------------------------------------------------------------------------------------------
# the probe


def _esc(s: str) -> str:
    return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")


def _unesc(s: str) -> str:
    return re.sub(r"\\(.)", lambda m: {"t": "\t", "n": "\n"}.get(m.group(1), m.group(1)), s)


def probe(probe_dir: Path, rows: list[tuple[str, str, int]]) -> list[dict]:
    """Runs (before, text, start) rows through Probe.kt; start is where the listening session's text starts in
    before ("scratch that" stops there, #164). Returns, in order, each row's tokens, none, commands, all."""
    cp = f"{probe_dir / 'probe.jar'}:{probe_dir / 'kotlin-stdlib.jar'}"
    # Kotlin counts UTF-16 units: an emoji is two.
    stdin = "".join(f"{n}\t{_esc(b)}\t{_esc(t)}\t{len(b[start:].encode('utf-16-le')) // 2}\n"
                    for n, (b, t, start) in enumerate(rows))
    out = subprocess.run(["java", "-cp", cp, PROBE_MAIN], input=stdin, capture_output=True, text=True, check=True)
    res = []
    for n, line in enumerate(out.stdout.splitlines()):
        i, tokens, none, cmd, all_ = (_unesc(c) for c in line.split("\t"))
        assert int(i) == n, line
        res.append({"tokens": tokens.split(), "none": none, "commands": cmd, "all": all_})
    if len(res) != len(rows):
        raise RuntimeError(f"probe answered {len(res)} of {len(rows)} rows")
    return res


# ---------------------------------------------------------------------------------------------
# corpus


def _write(path: Path, rows: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows))
    print(f"{path.name}: {len(rows)}", flush=True)


def corpus_librispeech(work: Path) -> list[dict]:
    rows = []
    for part in ("test-clean", "test-other"):
        for trans in sorted((work / "raw" / "librispeech" / "LibriSpeech" / part).rglob("*.trans.txt")):
            for line in trans.read_text().splitlines():
                uid, text = line.split(" ", 1)
                rows.append({"id": uid, "text": text})
    return rows


def corpus_fleurs(work: Path) -> list[dict]:
    seen, rows = set(), []
    for split in ("train", "dev", "test"):
        tsv = download(f"{HF}/google/fleurs/resolve/{FLEURS_REV}/data/en_us/{split}.tsv",
                       work / "raw" / "fleurs" / "en_us" / f"{split}.tsv")
        with tsv.open(newline="") as f:
            for row in csv.reader(f, delimiter="\t", quoting=csv.QUOTE_NONE):
                if row[2] not in seen:
                    seen.add(row[2])
                    rows.append({"id": f"{split}-{row[0]}", "text": row[2]})
    return rows


def corpus_voxpopuli(work: Path) -> list[dict]:
    path = download(VOXPOPULI_EN_TSV, work / "raw" / "voxpopuli" / "asr_en.tsv.gz")
    with gzip.open(path, "rt", encoding="utf-8", newline="") as f:
        return [{"id": r["id_"], "text": r["original_text"]}
                for r in csv.DictReader(f, delimiter="|", quoting=csv.QUOTE_NONE)
                if r["split"] in ("train", "dev", "test") and r["original_text"].strip()]


_HREF = re.compile(r"#id\(([^)]+)\)(?:\.\.id\(([^)]+)\))?")
_NITE_ID = "{http://nite.sourceforge.net/}id"


def corpus_ami(work: Path) -> list[dict]:
    """One row per annotated segment of every meeting: its words, punctuation attached."""
    from .ami_words import fetch

    z = zipfile.ZipFile(fetch(work))
    words: dict[str, tuple[list[str], dict[str, int]]] = {}

    def word_file(name: str):
        if name not in words:
            root = ET.fromstring(z.read(f"words/{name}"))
            elems = list(root)
            words[name] = (elems, {e.get(_NITE_ID): i for i, e in enumerate(elems)})
        return words[name]

    rows = []
    for name in sorted(n for n in z.namelist() if n.startswith("segments/") and n.endswith(".segments.xml")):
        root = ET.fromstring(z.read(name))
        for seg in root.iter("segment"):
            parts = []
            for child in seg:
                m = _HREF.search(child.get("href", ""))
                if not m:
                    continue
                elems, index = word_file(child.get("href").split("#")[0])
                lo, hi = index[m.group(1)], index[m.group(2) or m.group(1)]
                for e in elems[lo:hi + 1]:
                    if e.tag != "w" or not (e.text or "").strip():
                        continue
                    if e.get("punc") == "true" and parts:
                        parts[-1] += e.text.strip()
                    elif e.get("punc") != "true":
                        parts.append(e.text.strip())
            if parts:
                rows.append({"id": seg.get(_NITE_ID), "text": " ".join(parts)})
    return rows


CORPORA = {"librispeech": corpus_librispeech, "fleurs-en": corpus_fleurs, "voxpopuli-en": corpus_voxpopuli,
           "ami": corpus_ami}


# ---------------------------------------------------------------------------------------------
# prepare


def read_table(path: Path) -> list[dict]:
    with path.open(newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE))


def prepare(work: Path, tts: str, table: Path) -> None:
    out = work.resolve() / "data" / MISS_SET  # absolute: the TTS daemon has its own cwd
    (out / "audio").mkdir(parents=True, exist_ok=True)
    manifest = []
    for i, r in enumerate(read_table(table)):
        v = i + i // 4  # rows come in fours (alone, end, mid, mid): each position still meets every voice
        voices = [("pocket", POCKET[v % len(POCKET)]), ("pocket", POCKET[(v + 3) % len(POCKET)]),
                  ("kitten", KITTEN[v % len(KITTEN)]), ("kitten", KITTEN[(v + 4) % len(KITTEN)])]
        for engine, voice in voices:
            wav = out / "audio" / f"{r['id']}-{engine}-{voice}.wav"
            if not wav.exists():
                subprocess.run([tts, engine, "--voice", voice, "--no-preprocessing", "--no-effects", "--quiet",
                                "--no-play", "--out", str(wav), "--text", r["say"]], check=True)
            manifest.append({"id": f"{r['id']}-{engine}-{voice}", "audio": str(wav), "text": r["say"], "lang": "en",
                             "row": r["id"], "voice": f"{engine}:{voice}"})
    (out / "manifest.jsonl").write_text("".join(json.dumps(m, ensure_ascii=False) + "\n" for m in manifest))
    print(f"{MISS_SET}: {len(manifest)} clips", flush=True)


# ---------------------------------------------------------------------------------------------
# false fires


def _family(token: str) -> str:
    return "punctuation" if token.startswith("P") else "editing"


def where(tokens: list[str], i: int) -> str:
    """Where the command at tokens[i] sits: whole (nothing else wordy), edge (first or last) or mid."""
    if all(t != "T" for t in tokens):
        return "whole"
    return "edge" if i == 0 or i == len(tokens) - 1 else "mid"


def count_fires(utterances: list[tuple[str, str]], probe_dir: Path) -> dict:
    """Commands that fire in [utterances] (id, text), each on its own with nothing before it."""
    res = probe(probe_dir, [("", t, 0) for _, t in utterances])
    fires, examples, mismatch, near = [], defaultdict(list), [], Counter()
    for (uid, text), r in zip(utterances, res):
        cmd_idx = [k for k, t in enumerate(r["tokens"]) if t != "T"]
        names = phrases_in(text)
        if len(names) != len(cmd_idx) or any(PHRASES[n] != r["tokens"][k] for n, k in zip(names, cmd_idx)):
            mismatch.append(uid)
            continue
        # Ground truth: the app's text changes when the family's switch is turned on.
        fired = {"editing": r["commands"] != r["none"], "punctuation": r["all"] != r["commands"]}
        for n, k in zip(names, cmd_idx):
            if fired[_family(PHRASES[n])]:
                pos = where(r["tokens"], k)
                fires.append((n, pos))
                if len(examples[n]) < 6 and text not in examples[n]:
                    examples[n].append(text)
        for k, rx in _NEAR.items():
            near[k] += len(rx.findall(text))
    return {"n": len(utterances), "words": sum(len(t.split()) for _, t in utterances), "fires": fires, "examples": dict(examples), "mismatch": mismatch, "near": near}


def per10k(count: int, n: int) -> str:
    return f"{1e4 * count / n:.1f}" if n else "–"


def falsefires(args) -> None:
    sources: dict[str, list[tuple[str, str]]] = {}
    for name in CORPORA:
        path = args.work / "data" / TEXT_DIR / f"{name}.jsonl"
        sources[f"ref:{name}"] = [(r["id"], r["text"]) for r in read_jsonl(path)]
    for run in filter(None, args.runs.split(",")):
        engine, _, variant = run.partition("@")
        utts = []
        for s in args.sets.split(","):
            path = args.work / args.results / engine / f"{s}{'@' + variant if variant else ''}.jsonl"
            for r in read_jsonl(path):
                utts += [(f"{s}/{r['id']}/{k}", f) for k, f in enumerate(r.get("finals") or [r["hyp"]]) if f.strip()]
        sources[f"hyp:{run}"] = utts

    results = {name: count_fires(utts, args.probe) for name, utts in sources.items()}
    out = {"sources": {}}
    print("## False fires per 10k utterances (anywhere in the utterance: the app's rule)\n")
    phrases = list(PHRASES)
    print("| source | utterances | words | " + " | ".join(phrases) + " | editing total | punctuation total |")
    print("|---|---:|---:|" + "---:|" * (len(phrases) + 2))
    for name, r in results.items():
        c = Counter(n for n, _ in r["fires"])
        ed = sum(v for k, v in c.items() if k in EDITING)
        pu = sum(v for k, v in c.items() if k in PUNCTUATION)
        cells = [f"{per10k(c[p], r['n'])} ({c[p]})" if c[p] else "0" for p in phrases]
        print(f"| {name} | {r['n']} | {r['words']} | " + " | ".join(cells) + f" | {per10k(ed, r['n'])} ({ed}) | {per10k(pu, r['n'])} ({pu}) |")
        out["sources"][name] = {"n": r["n"], "fires": [list(f) for f in r["fires"]], "examples": r["examples"],
                                "mismatch": r["mismatch"], "near": dict(r["near"])}
    print("\n## Where the false fires sat (all sources pooled per kind)\n")
    print("| kind | phrase | anywhere | at start or end | whole utterance |")
    print("|---|---|---:|---:|---:|")
    for kind in ("ref", "hyp"):
        rs = [r for name, r in results.items() if name.startswith(kind)]
        n = sum(r["n"] for r in rs)
        c = Counter(f for r in rs for f in r["fires"])
        for p in phrases:
            any_ = sum(v for (q, _), v in c.items() if q == p)
            if not any_:
                continue
            edge, whole = c[(p, "edge")], c[(p, "whole")]
            print(f"| {kind} ({n}) | {p} | {per10k(any_, n)} ({any_}) | {per10k(edge + whole, n)} ({edge + whole}) "
                  f"| {per10k(whole, n)} ({whole}) |")
    print("\n## Near misses per 10k utterances (don't fire today)\n")
    print("| source | " + " | ".join(NEAR) + " |")
    print("|---|" + "---:|" * len(NEAR))
    for name, r in results.items():
        print(f"| {name} | " + " | ".join(per10k(r["near"][k], r["n"]) if r["near"][k] else "0" for k in NEAR) + " |")
    bad = {name: len(r["mismatch"]) for name, r in results.items() if r["mismatch"]}
    print(f"\nPort check: phrase attribution disagreed with Commands.split on {bad or 'no'} utterances.")
    if args.json:
        Path(args.json).write_text(json.dumps(out, ensure_ascii=False, indent=1))


# ---------------------------------------------------------------------------------------------
# misses


def misses(args) -> None:
    table = {r["id"]: r for r in read_table(args.table)}
    manifest = read_jsonl(args.work / "data" / MISS_SET / "manifest.jsonl")
    out, details = {}, []
    for run in filter(None, args.runs.split(",")):
        engine, _, variant = run.partition("@")
        path = args.work / args.results / engine / f"{MISS_SET}{'@' + variant if variant else ''}.jsonl"
        hyps = {r["id"]: r for r in read_jsonl(path)}
        row_of = {m["id"]: m["row"] for m in manifest}
        # Each Final goes through the pipeline after the field the previous one left, as in the app: one
        # session, which starts after the row's `before` (#164).
        state = {m["id"]: {"field": table[m["row"]]["before"], "start": len(table[m["row"]]["before"]), "tokens": [],
                           "finals": hyps[m["id"]].get("finals") or []}
                 for m in manifest}
        k = 0
        while todo := [(cid, s) for cid, s in state.items() if k < len(s["finals"])]:
            res = probe(args.probe, [(s["field"], s["finals"][k], s["start"]) for _, s in todo])
            for (cid, s), r in zip(todo, res):
                row = table[row_of[cid]]
                col = "commands" if _family(row["expect"].split()[0]) == "editing" else "all"
                # A line break or spoken mark may replace the end of `before`: the session's text starts there then.
                s["start"] = min(s["start"], len(os.path.commonprefix([s["field"], r[col]])))
                s["field"] = r[col]
                s["tokens"] += [t for t in r["tokens"] if t != "T"]
            k += 1
        for m in manifest:
            row, s = table[m["row"]], state[m["id"]]
            want = Counter(row["expect"].split())
            fam = _family(row["expect"].split()[0])
            got = Counter(t for t in s["tokens"] if _family(t) == fam)
            word = row["cmd"].split()[0]
            if not s["finals"]:
                outcome = "nothing heard"
            elif not want - got:
                outcome = "fired"
            elif (fam == "punctuation"
                  and s["field"].count(row["expect"][1]) >= row["before"].count(row["expect"][1]) + sum(want.values())
                  and not re.search(rf"\b{word}\b", s["field"], re.IGNORECASE)):
                outcome = "engine wrote the mark"
            else:
                outcome = "missed"
            extra = sum((got - want).values())
            out.setdefault(run, []).append((row["id"], row["cmd"], row["position"], m["voice"], outcome, extra))
            details.append({"run": run, "clip": m["id"], "cmd": row["cmd"], "position": row["position"],
                            "outcome": outcome, "extra": extra, "finals": s["finals"], "field": s["field"]})

    runs = list(out)
    cmds = list(dict.fromkeys(r["cmd"] for r in table.values()))
    print("## Misses: share of clips where the command worked (fired, or the engine wrote the mark)\n")
    print("| command | position | " + " | ".join(runs) + " |")
    print("|---|---|" + "---:|" * len(runs))
    for c in cmds:
        for pos in ("alone", "end", "mid"):
            cells = []
            for run in runs:
                rs = [o for o in out[run] if o[1] == c and o[2] == pos]
                ok = sum(o[4] in ("fired", "engine wrote the mark") for o in rs)
                wrote = sum(o[4] == "engine wrote the mark" for o in rs)
                cells.append(f"{ok}/{len(rs)}" + (f" ({wrote} mark)" if wrote else ""))
            print(f"| {c} | {pos} | " + " | ".join(cells) + " |")
    print("\n## Totals\n")
    print("| engine | clips | fired | engine wrote the mark | missed | nothing heard | extra command fires |")
    print("|---|---:|---:|---:|---:|---:|---:|")
    for run in runs:
        c = Counter(o[4] for o in out[run])
        print(f"| {run} | {len(out[run])} | {c['fired']} | {c['engine wrote the mark']} | {c['missed']} "
              f"| {c['nothing heard']} | {sum(o[5] for o in out[run])} |")
    print("\n## By family: worked / clips\n")
    print("| family | position | " + " | ".join(runs) + " |")
    print("|---|---|" + "---:|" * len(runs))
    for fam, members in (("editing", EDITING), ("punctuation", PUNCTUATION)):
        for pos, label in ((("alone",), "alone"), (("end", "mid"), "in a sentence")):
            cells = []
            for run in runs:
                rs = [o for o in out[run] if o[1] in members and o[2] in pos]
                ok = sum(o[4] in ("fired", "engine wrote the mark") for o in rs)
                cells.append(f"{ok}/{len(rs)} ({100 * ok / len(rs):.0f} %)")
            print(f"| {fam} | {label} | " + " | ".join(cells) + " |")
    failed = [{d["clip"] for d in details if d["run"] == run and d["outcome"] not in ("fired", "engine wrote the mark")}
              for run in runs]
    every = sorted(set.intersection(*failed)) if failed else []
    print(f"\nFailed on every engine (likely the TTS clip, not the engine): {len(every)}: {', '.join(every)}")
    print("\n## Missed clips\n")
    for d in details:
        if d["outcome"] not in ("fired", "engine wrote the mark") or d["extra"]:
            print(f"- {d['run']} `{d['clip']}` ({d['outcome']}{', extra ' + str(d['extra']) if d['extra'] else ''}): "
                  f"{' | '.join(d['finals']) or '∅'} → {d['field']!r}")
    if args.json:
        Path(args.json).write_text(json.dumps(details, ensure_ascii=False, indent=1))


# ---------------------------------------------------------------------------------------------


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("corpus")
    p.add_argument("--work", type=Path, required=True)
    p.add_argument("sources", nargs="*", default=list(CORPORA))
    p = sub.add_parser("prepare")
    p.add_argument("--work", type=Path, required=True)
    p.add_argument("--tts", default="marmalade-tts")
    p.add_argument("--table", type=Path, default=HERE / "commands.tsv")
    for name in ("falsefires", "misses"):
        p = sub.add_parser(name)
        p.add_argument("--work", type=Path, required=True)
        p.add_argument("--probe", type=Path, help="build-probe.sh's output (default: $WORK/cmd-probe)")
        p.add_argument("--results", default="results-153")
        p.add_argument("--runs", default="", help="engine[@variant],... from run.py")
        p.add_argument("--table", type=Path, default=HERE / "commands.tsv")
        p.add_argument("--sets", default="ls-clean,ls-other,fleurs-en,ami-ihm,ami-long,vox-en,svq-clean,disfl")
        p.add_argument("--json")
    args = ap.parse_args()
    if getattr(args, "probe", "x") is None:
        args.probe = args.work / "cmd-probe"
    if args.cmd == "corpus":
        for name in args.sources:
            _write(args.work / "data" / TEXT_DIR / f"{name}.jsonl", CORPORA[name](args.work))
    elif args.cmd == "prepare":
        prepare(args.work, args.tts, args.table)
    elif args.cmd == "falsefires":
        falsefires(args)
    else:
        misses(args)


if __name__ == "__main__":
    main()
