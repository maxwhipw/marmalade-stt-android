#!/usr/bin/env bash
# Prints the patch record setup.sh writes to $VENV/sherpa-patches: the patch set's hash (16 hex
# digits), then one line per patch, by name (sherpa-onnx/<name>, then kaldi-native-fbank/<name>),
# then the commits both were built from (native-pins.sh), as <name>@<commit>.
#   tools/asr-bench/patch-record.sh <patch root: the dir holding sherpa-onnx/ and kaldi-native-fbank/>
# setup.sh and asrbench.venv_check both use it, so the rule a venv was built with and the rule a
# stale venv is detected with can't drift apart (#250).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/native-pins.sh"
cd "${1:?usage: $0 <patch root>}"
[[ -d sherpa-onnx && -d kaldi-native-fbank ]]
shopt -s nullglob
patches=(sherpa-onnx/*.patch kaldi-native-fbank/*.patch)
# No patches (after a bump past all of them): the hash of empty input, as the old inline rule gave.
{ ((${#patches[@]})) && sha256sum "${patches[@]}" 2>/dev/null || true; } | sha256sum | cut -c1-16
for p in ${patches[@]+"${patches[@]}"}; do
  printf '%s\n' "$p"
done
printf '%s\n' "sherpa-onnx@$SHERPA_COMMIT" "kaldi-native-fbank@$KNF_COMMIT"
