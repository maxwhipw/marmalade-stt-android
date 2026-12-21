#!/usr/bin/env bash
# Self-test of the merge gate's step selection (#250): in a throwaway clone of this repo, makes one kind
# of change at a time on top of main and checks what `test-gate.sh --plan` says it would run. Light (git
# only, no build), so it runs anywhere. Uses this checkout's gate script and path list, edits included.
#   tools/dev/gate-plan-selftest.sh
set -euo pipefail
repo=$(cd "$(dirname "$0")/../.." && pwd)
tmp=$(mktemp -d "${TMPDIR:-/tmp}/gate-plan.XXXXXX")
trap 'rm -rf "$tmp"' EXIT
git clone -q --shared "$repo" "$tmp/c"
cd "$tmp/c"
main=$(git -C "$repo" rev-parse main)
failures=0

check() {  # <description> <asr-bench line regex> <native line regex> (whole lines) -- <change command...>
  local what=$1 want_asr=$2 want_native=$3
  shift 4
  git checkout -q --detach "$main"
  git reset -q --hard && git clean -qfd
  cp "$repo/tools/dev/test-gate.sh" "$repo/tools/dev/asr-bench-paths.txt" tools/dev/
  "$@"
  local out
  out=$(tools/dev/test-gate.sh --plan)
  if grep -qxE "asr-bench suite: $want_asr" <<<"$out" && grep -qxE "Native build: $want_native" <<<"$out"; then
    echo "ok   $what"
  else
    echo "FAIL $what:"; sed 's/^/       /' <<<"$out"
    failures=$((failures + 1))
  fi
}
commit() { git add -A && git -c user.name=t -c user.email=t@t commit -qm t; }
snapshot() { echo "# changed" >>app/src/test/resources/recommender-snapshot.txt && commit; }
docs() { echo "changed" >>docs/ARCHITECTURE.md && commit; }
untracked_harness() { echo "x = 1" >tools/asr-bench/asrbench/new_module.py; }
patches() { echo "# changed" >>"$(ls third_party/patches/sherpa-onnx/*.patch | head -1)" && commit; }
catalog() { echo "// changed" >>app/src/main/java/app/marmalade/stt/install/EngineRecommender.kt; }
textproc() { echo "// changed" >>textproc/src/main/kotlin/app/marmalade/stt/textproc/Commands.kt && commit; }
nothing() { :; }

check "recommender snapshot only" "runs \(changed: app/src/test/resources/recommender-snapshot.txt\)" skipped -- snapshot
check "docs only" skipped skipped -- docs
check "uncommitted EngineRecommender.kt" "runs \(changed: app/src/main/java/app/marmalade/stt/install/EngineRecommender.kt\)" skipped -- catalog
check "new untracked harness file" "runs \(changed: tools/asr-bench/asrbench/new_module.py\)" skipped -- untracked_harness
check "textproc" "runs \(changed: textproc/[^ ]+\)" skipped -- textproc
check "a sherpa patch" "runs \(changed: third_party/patches/[^ ]+\)" "runs \(changed: third_party/patches/[^ ]+\)" -- patches
GATE_ASRBENCH=1 check "GATE_ASRBENCH=1, no change" "runs \(forced\)" skipped -- nothing
GATE_ASSEMBLE=1 check "GATE_ASSEMBLE=1, no change" skipped "runs \(forced\)" -- nothing

((failures == 0)) && echo "gate plan self-test passed" || { echo "gate plan self-test: $failures failed" >&2; exit 1; }
