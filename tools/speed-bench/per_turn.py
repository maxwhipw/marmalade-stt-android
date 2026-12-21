#!/usr/bin/env python3
"""One row per turn (#180): load, own memory (peak - baseline), decode RTF over the turn's clips, each clip's
decode time, first text and end of speech -> Final of each session play (the warmed cold play and the runs), and
WER / CER against the clips' .txt references, scored with the host harness's normaliser (CER without spaces).
A clip named `<lang>-<n>` is scored in that language, `ls*` in English. Clips the VAD found no speech in
(decodeMs 0) and clips without a reference are left out and counted.

Usage: PYTHONPATH=tools/asr-bench python3 tools/speed-bench/per_turn.py <dir with the .txt> <run.json>...
"""
import json
import sys
from pathlib import Path

import jiwer

from asrbench.score import normalise_world

refs_dir = Path(sys.argv[1])


def errs(ref, hyp, lang, chars):
    r, h = normalise_world(ref, lang), normalise_world(hyp, lang)
    if chars:
        r, h = " ".join(r.replace(" ", "")), " ".join(h.replace(" ", ""))
    o = jiwer.process_words(r, h)
    return o.substitutions + o.deletions + o.insertions, len(r.split())


print("| Run | Engine | Load s | Own MB | RTF | per clip decode s | first text s | end→Final s | WER | CER |")
print("|---|---|---|---|---|---|---|---|---|---|")
for f in sys.argv[2:]:
    d = json.load(open(f))
    for t in d["results"]:
        decs = [x for x in t["decodes"] if x["decodeMs"] > 0 and (refs_dir / f"{x['clip']}.txt").is_file()]
        skipped = len(t["decodes"]) - len(decs)
        rtf = sum(x["decodeMs"] for x in decs) / sum(x["audioMs"] for x in decs)
        ew = nw = ec = nc = 0
        for x in decs:
            lang = x["clip"].split("-")[0] if not x["clip"].startswith("ls") else "en"
            ref = (refs_dir / f"{x['clip']}.txt").read_text().strip()
            a, b = errs(ref, x["text"], lang, False)
            ew, nw = ew + a, nw + b
            a, b = errs(ref, x["text"], lang, True)
            ec, nc = ec + a, nc + b
        s = t.get("sessions") or {}
        runs = s.get("runs", []) + ([s["coldWarmed"]] if s.get("coldWarmed") else [])
        fp = [r["firstPartialMs"] / 1000 for r in runs if r.get("firstPartialMs") is not None]
        ef = [r["endToFinalMs"] / 1000 for r in runs if r.get("endToFinalMs") is not None]
        per = " / ".join(f"{x['decodeMs'] / 1000:.1f}" for x in decs)
        print(f"| {d['tag']} | {t['engine']} | {t['loadMs'] / 1000:.1f} | {t['peakRssMb'] - t['baselineRssMb']} "
              f"| {rtf:.3f} | {per} | {' / '.join(f'{v:.2f}' for v in fp) or '–'} "
              f"| {' / '.join(f'{v:.1f}' for v in ef) or '–'} | {100 * ew / nw:.0f} | {100 * ec / nc:.0f} |"
              + (f" ({skipped} clips left out)" if skipped else ""))
