"""Pick calibration clips for calib.py (#230): FLEURS test clips in the Cohere languages that no test set uses.

    python tools/cohere2/calib_list.py $WORK [--per-language 8] [--seed 230] > wavs.txt

For each of Cohere Transcribe 2's 14 languages, `--per-language` clips from $WORK/raw/fleurs/<dir>/test/, drawn
(seeded) from those whose sentence (test.tsv's first column: FLEURS records each sentence by several speakers) is
in no harness manifest ($WORK/data/*/manifest.jsonl) of that language. Prints absolute WAV paths, one per line.
"""

import argparse
import json
import random
import sys
from pathlib import Path

FLEURS_DIRS = {
    "ar": "ar_eg", "de": "de_de", "el": "el_gr", "en": "en_us", "es": "es_419", "fr": "fr_fr", "it": "it_it",
    "ja": "ja_jp", "ko": "ko_kr", "nl": "nl_nl", "pl": "pl_pl", "pt": "pt_br", "vi": "vi_vn", "zh": "cmn_hans_cn",
}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("work", type=Path)
    ap.add_argument("--per-language", type=int, default=8)
    ap.add_argument("--seed", type=int, default=230)
    args = ap.parse_args()
    raw = args.work / "raw" / "fleurs"
    used: set[str] = set()  # wav file names any manifest reads
    for manifest in (args.work / "data").glob("*/manifest.jsonl"):
        for line in manifest.read_text(encoding="utf-8").splitlines():
            audio = json.loads(line).get("audio", "")
            if "/fleurs/" in audio:
                used.add(audio.split("/fleurs/", 1)[1])  # <dir>/test/<file>.wav
    rng = random.Random(args.seed)
    for lang, d in FLEURS_DIRS.items():
        rows = [r.split("\t") for r in (raw / d / "test.tsv").read_text(encoding="utf-8").splitlines() if r]
        used_sentences = {r[0] for r in rows if f"{d}/test/{r[1]}" in used}
        free = sorted({r[1] for r in rows if r[0] not in used_sentences})  # a TSV may list a file twice
        if len(free) < args.per_language:
            sys.exit(f"{lang}: only {len(free)} unused clips")
        for name in rng.sample(free, args.per_language):
            print((raw / d / "test" / name).resolve())
        print(f"{lang}: {len(free)} unused clips of {len(rows)}, {len(used_sentences)} sentences in test sets",
              file=sys.stderr)


if __name__ == "__main__":
    main()
