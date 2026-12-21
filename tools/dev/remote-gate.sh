#!/usr/bin/env bash
# Runs the merge gate (tools/dev/test-gate.sh) on another machine's checkout of this repo, over ssh,
# for a ref already pushed to origin (a branch name or a commit hash):
#   tools/dev/remote-gate.sh <ssh-host> <ref> <clone-dir> [<asr-bench venv>] && git push origin main
# <clone-dir> is the remote's clone of this repo, relative to its home directory, with
# local.properties (sdk.dir) set. <asr-bench venv> (relative to the remote's home, or absolute) is the
# venv tools/asr-bench/setup.sh built there: the gate runs the asr-bench suite in it when the harness
# or a file it mirrors changed (#250), and fails without it then.
# One run at a time per remote (its own lock), so parallel sessions queue instead of switching the
# checkout under each other. The gate runs on half the remote's physical cores (with their SMT
# siblings) at nice 19, so it can run while the machine is in use, games included, without taking
# every core, and under `choom -n 500`, so in a memory shortage the kernel kills the gate before the
# desktop (ssh sessions start at oom_score_adj -900). The exit status is the gate's.
# GATE_ASSEMBLE=1 and GATE_ASRBENCH=1 are passed on (they force the native build and the asr-bench suite).
set -euo pipefail
[[ $# -eq 3 || $# -eq 4 ]] || { echo "usage: $0 <ssh-host> <ref> <clone-dir> [<asr-bench venv>]" >&2; exit 2; }
# ssh joins its arguments into one command line, where an empty one would vanish and shift the rest: quote each.
ssh "$1" "bash -s -- $(printf '%q ' "$2" "$3" "${GATE_ASSEMBLE:-}" "${GATE_ASRBENCH:-}" "${4:-}")" <<'EOF'
set -euo pipefail
mkdir -p ~/.cache
exec 9>~/.cache/stt-remote-gate.lock
flock 9
cd "$HOME/$2"
git fetch -q --tags origin
git checkout -q --detach "origin/$1" 2>/dev/null || git checkout -q --detach "$1"
git submodule update --init --recommend-shallow -q
echo "Gating $(git log --oneline -1)"
# Half the physical cores: every logical CPU whose core id is in the lower half.
cores=$(lscpu -p=CORE | grep -v '^#' | sort -un | wc -l)
cpus=$(lscpu -p=CPU,CORE | grep -v '^#' | awk -F, -v h=$((cores / 2 > 0 ? cores / 2 : 1)) '$2 < h {print $1}' | paste -sd,)
echo "On CPUs $cpus"
GATE_ASSEMBLE="${3:-}" GATE_ASRBENCH="${4:-}" ASRBENCH_VENV="${5:-}" \
  choom -n 500 -- taskset -c "$cpus" nice -n 19 tools/dev/test-gate.sh
EOF
