#!/usr/bin/env bash
# The same guard as the app's check<Variant>ApkContents (its espeak/piper rule): fails when a sherpa-onnx
# library under <site-packages> holds espeak-ng or piper code, or when there is no library to look at.
#   tools/asr-bench/gpl-guard.sh <site-packages>
set -euo pipefail
strings=$(mktemp)
trap 'rm -f "$strings"' EXIT
# Into a file first: `grep -q` on a pipe stops at the first match, strings dies of SIGPIPE and pipefail
# turned that match into a pass (#304).
find "${1:?usage: $0 <site-packages>}" -path '*sherpa*' -name '*.so*' -exec strings {} + > "$strings"
[ -s "$strings" ] || { echo "GPL guard: no sherpa-onnx library under $1" >&2; exit 1; }
if grep -qiP '(?<![a-z])espeak|piper' "$strings"; then
  echo "GPL guard: espeak/piper strings found in the sherpa-onnx build" >&2
  exit 1
fi
