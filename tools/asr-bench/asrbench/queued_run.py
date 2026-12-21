"""`asrbench.run` through run_166.sh's queue (#175): the queue appends `--work W --out C`; `--out` becomes
`--results C` (an absolute directory works: run.py writes to `W / C`).

    WORK=$WORK C=$WORK/results-175 JOBS=jobs.txt MOD=asrbench.queued_run tools/asr-bench/run_166.sh
"""
import sys

from . import run


def argv_for_run(argv: list[str]) -> list[str]:
    argv = list(argv)
    i = argv.index("--out")
    out = argv[i + 1]
    del argv[i:i + 2]
    return [*argv, "--results", out]


if __name__ == "__main__":
    sys.argv = [sys.argv[0], *argv_for_run(sys.argv[1:])]
    run.main()
