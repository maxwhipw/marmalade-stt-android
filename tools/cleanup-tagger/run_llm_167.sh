#!/bin/bash
# Zero-shot small-LLM cleanup runs (#167) on the benchmark host's CPU: one llama-server container per model
# (llama.cpp server image, -ngl 0 = CPU only, pinned to half the cores), the gold set through llm_zero_shot.py,
# then the container is stopped (--rm removes it).
#   GGUF=<dir with the .gguf files> SET=<gold.jsonl> OUT=<dir> tools/cleanup-tagger/run_llm_167.sh model.gguf ...
set -euo pipefail
: "${GGUF:?gguf dir}" "${SET:?the jsonl set}" "${OUT:?output dir}"
HERE=$(cd "$(dirname "$0")" && pwd)
IMAGE=${IMAGE:-ghcr.io/ggml-org/llama.cpp:server-vulkan-b10853}
PORT=${PORT:-8167}
mkdir -p "$OUT"
for f in "$@"; do
  name=$(basename "$f" .gguf)
  docker run -d --rm --name c167-llm --cpuset-cpus 0-7,16-23 --cpu-shares 256 -p 127.0.0.1:$PORT:8080 \
    -v "$GGUF":/m:ro "$IMAGE" -m "/m/$f" -ngl 0 -t 8 -c 4096 --jinja --host 0.0.0.0 --port 8080 >/dev/null
  trap 'docker stop c167-llm >/dev/null 2>&1 || true' EXIT
  for _ in $(seq 120); do curl -sf "http://127.0.0.1:$PORT/health" >/dev/null && break; sleep 1; done
  python3 "$HERE/llm_zero_shot.py" --port "$PORT" --gold "$SET" --to "$OUT/$name.jsonl"
  docker stop c167-llm >/dev/null
  for _ in $(seq 30); do docker ps -q --filter name=c167-llm | grep -q . || break; sleep 1; done
done
