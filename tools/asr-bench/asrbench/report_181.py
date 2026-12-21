"""#181: the app's text cleanup on saved Finals, with and without its number formatting (Turkish here).

    commands/build-probe.sh $WORK/cmd-probe
    python -m asrbench.report_181 --work .. --results results-181 --probe $WORK/cmd-probe \\
        --engines whisper-turbo,zipformer-tr-streaming-640ms [--show] fleurs-tr-400

Next to each `<engine>/<set>.jsonl` it writes `<set>@clean.jsonl` (cleanup with "Write numbers as digits" off)
and `<set>@itn.jsonl` (on), each clip's text replaced by its Finals joined through the app's TextPipeline
(`commands/Clean.kt`, the set's language, the default settings otherwise). `--show` prints every clip whose
text the number formatting changed. Score them with report_175, e.g.

    python -m asrbench.report_175 --work .. --results results-181 --join-apostrophes [--no-digits | --digits-only] \\
        --runs whisper-turbo/@clean,zipformer-tr-streaming-640ms/@clean,zipformer-tr-streaming-640ms/@itn fleurs-tr-400
"""
import argparse
import json
import subprocess
from pathlib import Path

from .commands import _esc, _unesc

CLEAN_MAIN = "app.marmalade.stt.textproc.CleanKt"


def clean(probe_dir: Path, rows: list[dict], lang: str, numbers: bool) -> list[str]:
    """Each row's Finals through the app's cleanup, in order."""
    cp = f"{probe_dir / 'probe.jar'}:{probe_dir / 'kotlin-stdlib.jar'}"
    stdin = "".join(
        "\t".join([str(n), lang, "1" if numbers else "0", *(_esc(f) for f in r["finals"])]) + "\n"
        for n, r in enumerate(rows)
    )
    out = subprocess.run(["java", "-cp", cp, CLEAN_MAIN], input=stdin, capture_output=True, text=True, check=True)
    texts = []
    for n, line in enumerate(out.stdout.splitlines()):
        i, text = line.split("\t")
        assert int(i) == n, line
        texts.append(_unesc(text))
    if len(texts) != len(rows):
        raise RuntimeError(f"cleanup answered {len(texts)} of {len(rows)} clips")
    return texts


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", required=True)
    ap.add_argument("--probe", type=Path, required=True, help="build-probe.sh's output")
    ap.add_argument("--engines", required=True,
                    help="comma-separated engine ids, each optionally /<tag> for a tagged run (#245: kulak-tdt/@gain1)")
    ap.add_argument("--show", action="store_true", help="print the clips the number formatting changed")
    ap.add_argument("sets", nargs="+")
    args = ap.parse_args()
    for spec in args.engines.split(","):
        engine, _, tag = spec.partition("/")
        for s in args.sets:
            f = args.work / args.results / engine / f"{s}{tag}.jsonl"
            rows = [json.loads(x) for x in f.read_text().splitlines() if x.strip()]
            lang = s.split("-")[1]
            plain, itn = clean(args.probe, rows, lang, False), clean(args.probe, rows, lang, True)
            for clean_tag, texts in (("@clean", plain), ("@itn", itn)):
                out = f.with_name(f"{s}{tag}{clean_tag}.jsonl")
                out.write_text("".join(json.dumps({**r, "hyp": t}, ensure_ascii=False) + "\n" for r, t in zip(rows, texts)))
            changed = [(r, a, b) for r, a, b in zip(rows, plain, itn) if a != b]
            print(f"{spec} {s}: numbers changed {len(changed)} of {len(rows)} clips")
            for r, a, b in changed if args.show else []:
                print(f"  ref:   {r['ref']}\n  plain: {a}\n  itn:   {b}\n")


if __name__ == "__main__":
    main()
