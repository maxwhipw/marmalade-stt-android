"""P: pyannote speaker-diarization-community-1 on a recording, from a local copy of its files (#197).

  PYANNOTE_METRICS_ENABLED=0 python pyannote_run.py REC OUT --pipeline-dir DIR [--threads 8]

Writes OUT/p.rttm and OUT/p.meta.json (wall time, peak RSS, speaker count). No speaker-count hint: the
pipeline estimates it, as the other diarisers do.

DIR is a local copy of the gated Hugging Face repo pyannote/speaker-diarization-community-1 (revision
3533c8cf8e369892e6b79ff1bf80f7b0286a54ee): config.yaml, segmentation/pytorch_model.bin,
embedding/pytorch_model.bin, plda/plda.npz and plda/xvec_transform.npz. Only Max can fetch them (the gate
needs his own account); agents never accept it. Nothing is downloaded at run time: HF_HUB_OFFLINE is set.

pyannote.audio 4.x sends usage telemetry by default; this script refuses to run unless
PYANNOTE_METRICS_ENABLED=0 is set before Python starts (setting it inside could be too late).
Set up the venv with setup-pyannote.sh.
"""
from __future__ import annotations

import argparse
import json
import os
import resource
import sys
import time
from pathlib import Path

if os.environ.get("PYANNOTE_METRICS_ENABLED") != "0":
    sys.exit("set PYANNOTE_METRICS_ENABLED=0 (pyannote.audio's telemetry is on by default)")
os.environ["HF_HUB_OFFLINE"] = "1"

NEEDED = ["config.yaml", "segmentation/pytorch_model.bin", "embedding/pytorch_model.bin",
          "plda/plda.npz", "plda/xvec_transform.npz"]


def main(argv=None) -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("rec"), p.add_argument("out")
    p.add_argument("--pipeline-dir", required=True, type=Path)
    p.add_argument("--threads", type=int, default=8)
    a = p.parse_args(argv)
    missing = [f for f in NEEDED if not (a.pipeline_dir / f).is_file()]
    if missing:
        sys.exit(f"missing from {a.pipeline_dir}: {', '.join(missing)}")

    t0 = time.monotonic()
    import numpy as np
    import torch
    from pyannote.audio import Pipeline

    torch.set_num_threads(a.threads)
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    from pilot import SR, load_audio, write_rttm

    x = load_audio(Path(a.rec))
    pipe = Pipeline.from_pretrained(a.pipeline_dir)
    out = pipe({"waveform": torch.from_numpy(x[None]), "sample_rate": SR})
    ann = getattr(out, "speaker_diarization", out)  # 4.x returns an output object; 3.x an Annotation
    turns = sorted((round(seg.start, 3), round(seg.end, 3), str(spk))
                   for seg, _, spk in ann.itertracks(yield_label=True))
    o = Path(a.out)
    o.mkdir(parents=True, exist_ok=True)
    write_rttm(o / "p.rttm", turns)
    (o / "p.meta.json").write_text(json.dumps({
        "wall_s": round(time.monotonic() - t0, 2),
        "peak_rss_mb": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024, 1),
        "audio_s": round(len(x) / SR, 2), "speakers": len({t[2] for t in turns}), "threads": a.threads,
        "turns": len(turns), "mean_turn_s": round(float(np.mean([e - s for s, e, _ in turns])), 2) if turns else 0,
    }, indent=1) + "\n")


if __name__ == "__main__":
    main()
