#!/bin/bash
# Build tagger_bench for arm64 Android against the app's ONNX Runtime (onnxruntime-android 1.28.0 AAR).
#   AAR=<onnxruntime-android-1.28.0.aar> NDK=<ndk dir> OUT=<dir> tools/cleanup-tagger/phone/build.sh
set -euo pipefail
: "${AAR:?the onnxruntime-android 1.28.0 AAR}" "${NDK:?the Android NDK}" "${OUT:?output dir}"
HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$OUT/ort"
unzip -o -q "$AAR" 'headers/*' 'jni/arm64-v8a/libonnxruntime.so' -d "$OUT/ort"
cp "$OUT/ort/jni/arm64-v8a/libonnxruntime.so" "$OUT/"
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang++" -O2 -std=c++17 \
  -I"$OUT/ort/headers" "$HERE/tagger_bench.cpp" -L"$OUT" -lonnxruntime -static-libstdc++ -o "$OUT/tagger_bench"
echo "built $OUT/tagger_bench"
