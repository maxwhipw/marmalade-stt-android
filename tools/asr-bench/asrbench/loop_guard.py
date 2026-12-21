"""Whisper's loop guard (sherpa patch 0007, FindWhisperTailLoop) in Python, and a scan of saved Finals (#177).

    python -m asrbench.loop_guard --work $WORK                  # every whisper-turbo Final under results*/
    python -m asrbench.loop_guard --work $WORK --old 16 --new 0 --show 40

The guard (#104) stops a greedy Whisper decode as soon as its output ends in a block of tokens repeated
back to back at least 4 times and over at least 24 tokens, and keeps the first copy. #104 looked for
blocks of 1 to 16 tokens; turbo then repeated a 20-token Turkish sentence to its token limit (#177), and
the longest block went (0 here: no limit).

The scan re-encodes every distinct Final of the Whisper turbo runs saved under `$WORK/results*/` with
turbo's BPE (`token_rate.WhisperBpe`: canonical BPE, a few tokens off what was decoded) and replays the
guard token by token, as the decoder does, with the old and the new longest block. Finals that only the
new rule stops, or stops earlier, are what the change would have cut (the decoder's output up to a stop
doesn't depend on the guard). Saved Finals of runs with the guard on were already stopped by the old rule.
"""
import argparse
import json
from collections import Counter
from pathlib import Path

import numpy as np

from .token_rate import WhisperBpe

# offline-whisper-loop-guard.h
MIN_COPIES = 4
MIN_SPAN = 24
OLD_MAX_PERIOD = 16  # #104


def first_stop(tokens: list[int], max_period: int = 0) -> tuple[int, int, int] | None:
    """Where the decoder emitting [tokens] one by one would stop: (tokens kept, tokens decoded, period),
    or None. [max_period] 0 looks for blocks of any length. As FindWhisperTailLoop run after every token:
    the first prefix that ends in a loop, its shortest qualifying block, the loop's first copy kept."""
    a = np.asarray(tokens)
    n = len(a)
    best = None  # (decoded, period, copies)
    for p in range(1, n // MIN_COPIES + 1):
        if max_period and p > max_period:
            break
        need = max(MIN_COPIES, -(-MIN_SPAN // p))
        eq = a[p:] == a[:-p]  # eq[k]: token k + p repeats the one a block before
        if not eq.any():
            continue
        k = np.arange(len(eq))
        run = k - np.maximum.accumulate(np.where(eq, -1, k))  # matches in a row ending at k
        hits = np.flatnonzero(run >= (need - 1) * p)
        if hits.size:
            decoded = int(hits[0]) + p + 1
            if best is None or decoded < best[0]:  # a tie keeps the shorter period, as the C++ loop does
                best = (decoded, p, int(run[hits[0]]) // p + 1)
    if best is None:
        return None
    decoded, p, copies = best
    return decoded - copies * p + p, decoded, p


def finals(work: Path, pattern: str, engine: str) -> dict[str, tuple[str, str]]:
    """Distinct Finals of [engine]'s saved runs: text -> (language, first file it came from)."""
    out: dict[str, tuple[str, str]] = {}
    for f in sorted(work.glob(f"{pattern}/{engine}/*.jsonl")):
        for line in f.read_text().splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            for t in r.get("finals") or [r.get("hyp", "")]:
                t = t.strip()
                if t and t not in out:
                    out[t] = (r.get("lang", ""), str(f.relative_to(work)))
    return out


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results*", help="glob of results dirs under $WORK")
    ap.add_argument("--engine", default="whisper-turbo")
    ap.add_argument("--old", type=int, default=OLD_MAX_PERIOD, help="the old longest block (0: none)")
    ap.add_argument("--new", type=int, default=0, help="the new longest block (0: none)")
    ap.add_argument("--show", type=int, default=50, help="list at most this many changed Finals")
    args = ap.parse_args()

    bpe = WhisperBpe(args.work / "models" / "whisper-turbo" / "turbo-tokens.txt")
    texts = finals(args.work, args.results, args.engine)
    changed, old_stops, periods = [], 0, Counter()
    for text, (lang, src) in texts.items():
        tokens = bpe.encode(" " + text)  # Whisper's first token carries the space sherpa strips
        old, new = first_stop(tokens, args.old), first_stop(tokens, args.new)
        old_stops += old is not None
        if new is not None and (old is None or new[1] < old[1]):
            changed.append((lang, src, len(tokens), new, text))
            periods[new[2]] += 1
    print(f"{len(texts)} distinct Finals; the old rule (longest block {args.old or 'any'}) stops {old_stops}; "
          f"the new (longest block {args.new or 'any'}) stops {len(changed)} more or earlier")
    print("periods of those:", dict(sorted(periods.items())))
    for lang, src, n, (kept, decoded, p), text in changed[:args.show]:
        print(f"\n[{lang}] {src}: {n} tokens, block {p}, stops at {decoded}, keeps {kept}\n  {text[:400]}")


if __name__ == "__main__":
    main()
