"""NeMo's own transcripts of an asr-bench set: the reference the ONNX export is checked against.

    cd <harness checkout> && python <repo>/tools/canary-1b-v2/nemo_reference.py --work .. \
        --nemo $SCRATCH/canary-1b-v2/inputs/canary-1b-v2.nemo --results results-109 --limit 50 fleurs-lv

Runs Canary 1B v2 in PyTorch fp32 (`EncDecMultiTaskModel.transcribe`, greedy, batch 1) on the first
`--limit` clips of each set, whole clips with no VAD, the set's language as source and target, punctuation
on. Writes harness rows to `<results>/canary-1b-v2-nemo/<set>.jsonl`; report_109.py pairs them with the
harness's `--direct --limit` runs of the same clips. Runs in the export venv (NeMo), not the harness venv, from
the directory the harness runs in: manifest audio paths are relative to it, as for `asrbench.run`.
"""
import argparse
import json
import tempfile
from pathlib import Path

import soundfile as sf
import torch
from nemo.collections.asr.models import EncDecMultiTaskModel


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True, help="the asr-bench scratch directory")
    ap.add_argument("--nemo", type=Path, required=True, help="canary-1b-v2.nemo (export.py's inputs/)")
    ap.add_argument("--results", default="results-109")
    ap.add_argument("--limit", type=int, default=50)
    ap.add_argument("sets", nargs="+")
    args = ap.parse_args()
    torch.set_grad_enabled(False)
    model = EncDecMultiTaskModel.restore_from(str(args.nemo), map_location="cpu").eval()
    for s in args.sets:
        manifest = args.work / "data" / s / "manifest.jsonl"
        rows = [json.loads(x) for x in manifest.read_text().splitlines() if x.strip()][: args.limit]
        lang = rows[0]["lang"]
        with tempfile.TemporaryDirectory() as tmp:
            paths = []
            for i, r in enumerate(rows):
                x, sr = sf.read(r["audio"])
                assert sr == 16000, sr
                paths.append(f"{tmp}/{i}.wav")
                sf.write(paths[-1], x, 16000)
            hyp = model.transcribe(paths, source_lang=lang, target_lang=lang, pnc="yes", batch_size=1)
        out = args.work / args.results / "canary-1b-v2-nemo" / f"{s}.jsonl"
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text("".join(json.dumps({"id": r["id"], "lang": lang, "ref": r["text"], "hyp": h.text},
                                          ensure_ascii=False) + "\n" for r, h in zip(rows, hyp)))
        print(out)


if __name__ == "__main__":
    main()
