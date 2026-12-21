"""A development set for the cleanup tagger (#167), disjoint from the #10 gold set it is finally scored on.

Thresholds and injector changes are judged here, never on the gold set. Same item format and sources as
the gold set (home-quant-lab `scripts/cleanup/build_gold.py`, whose functions this reuses):

- Disfl-QA **dev** split (the gold set uses the test split): disfluent questions recoverable by deletion,
  plus original questions as clean items.
- AMI manual annotations 1.6.2: dialogue acts from meeting-speaker files the gold set doesn't use.

    python dev_set.py --cleanup-tools <home-quant-lab>/scripts/cleanup --gold gold.jsonl --out dev.jsonl
"""

import argparse
import json
import sys
import urllib.request
from pathlib import Path

UA = "marmalade-research-bot"
DQA_COMMIT = "1f0c16171c77b3d3408be92c485f11b8998a9189"
DQA_DEV = f"https://raw.githubusercontent.com/google-research-datasets/Disfl-QA/{DQA_COMMIT}/dev.json"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--cleanup-tools", type=Path, required=True, help="home-quant-lab scripts/cleanup")
    ap.add_argument("--gold", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--cache", type=Path, default=Path.home() / ".cache" / "cleanup-gold")
    args = ap.parse_args()
    sys.path.insert(0, str(args.cleanup_tools))
    import build_gold as bg

    gold = [json.loads(line) for line in args.gold.read_text().splitlines() if line.strip()]
    gold_files = {it["meta"].get("meeting_agent") for it in gold} - {None}
    gold_qids = {it["meta"].get("squad_id") for it in gold} - {None}

    dev_json = args.cache / f"disfl-qa-{DQA_COMMIT[:7]}-dev.json"
    if not dev_json.exists():
        req = urllib.request.Request(DQA_DEV, headers={"User-Agent": UA})
        dev_json.write_bytes(urllib.request.urlopen(req, timeout=60).read())
    dq, dq_clean = bg.dqa_items(dev_json)
    corr, other, clean = bg.ami_items(args.cache / "ami_public_manual_1.6.2.zip")
    off_gold = lambda items: [it for it in items if it["meta"]["meeting_agent"] not in gold_files]  # noqa: E731
    ma = lambda it: it["meta"]["meeting_agent"]  # noqa: E731
    groups = [
        ("dev-ami", bg.sample(off_gold(corr), 50, ma) + bg.sample(off_gold(other), 50, ma)),
        ("dev-amiclean", bg.sample(off_gold(clean), 20, ma)),
        ("dev-dqa", bg.sample([it for it in dq if it["meta"]["squad_id"] not in gold_qids], 100)),
        ("dev-dqaclean", bg.sample([it for it in dq_clean if it["meta"]["squad_id"] not in gold_qids], 20)),
    ]
    with open(args.out, "w") as f:
        n = 0
        for prefix, items in groups:
            for i, it in enumerate(items, 1):
                it["id"] = f"{prefix}-{i:03d}"
                it["meta"]["split"] = "dev" if prefix.startswith("dev-dqa") else "ami"
                f.write(json.dumps(it, ensure_ascii=False) + "\n")
                n += 1
    print(f"{n} items -> {args.out}", file=sys.stderr)


if __name__ == "__main__":
    main()
