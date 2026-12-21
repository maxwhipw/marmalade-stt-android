#!/bin/bash
# Cross-compile llama-bench (llama.cpp, CPU only, MIT) for the Pixel 6a (Tensor G1: armv8.2-a + dotprod + fp16),
# at the build home-quant-lab #10 timed its cleanup LLMs with (b11096), so the numbers line up. Evaluation only:
# llama.cpp is not in the app.
#   NDK=<ndk dir> CMAKE_BIN=<dir with cmake + ninja> SRC=<scratch dir> tools/cleanup-tagger/phone/build_llama.sh
set -euo pipefail
: "${NDK:?the Android NDK}" "${SRC:?a scratch dir for the source}"
TAG=${TAG:-b11096}
[ -n "${CMAKE_BIN:-}" ] && export PATH="$CMAKE_BIN:$PATH"
if [ ! -f "$SRC/CMakeLists.txt" ]; then
  mkdir -p "$SRC"
  curl -sfL -A "marmalade-research-bot" "https://github.com/ggml-org/llama.cpp/archive/refs/tags/$TAG.tar.gz" \
    | tar -xz -C "$SRC" --strip-components=1
fi
cd "$SRC"
cmake -B build -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-31 -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
  -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16 -DGGML_OPENMP=OFF \
  -DLLAMA_CURL=OFF -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF >/dev/null
cmake --build build -j "${JOBS:-8}" --target llama-bench
ls -la build/bin/llama-bench
