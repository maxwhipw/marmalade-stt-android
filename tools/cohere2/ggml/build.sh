#!/bin/bash
# Fetch transcribe.cpp at the pinned commit and build what the measurements used:
#   build-native   host CPU, -march=native, with transcribe-quantize, cohere2_bench and cohere2_serve
#   build-avx2     host CPU, AVX2/FMA/F16C/BMI2 only (AVX-512 and AVX-VNNI off), to stand in for an older x86 CPU
#   build-android  Android arm64-v8a, release, CPU only, shared libraries (sizes are reported stripped)
# usage: build.sh WORK_DIR [native|avx2|android|android-vulkan ...]   (default: native avx2 android)
# Env: ANDROID_NDK (for the android builds), JOBS (default 8).
# android-vulkan is a build-configuration check only; it also fetches Vulkan-Headers and SPIRV-Headers.
set -euo pipefail
TRANSCRIBE_CPP_COMMIT=fcdf11ce393741db1bf7a84c9d3b6d74c6684866   # release 0.6.0, "Add Cohere Transcribe 2 (cohere_v2)"
HERE=$(cd "$(dirname "$0")" && pwd)
W=$(realpath "$1"); shift
targets=${*:-native avx2 android}
JOBS=${JOBS:-8}
SRC=$W/src-transcribe.cpp

if [ ! -d "$SRC" ]; then
    git clone https://github.com/handy-computer/transcribe.cpp "$SRC"
fi
git -C "$SRC" checkout -q "$TRANSCRIBE_CPP_COMMIT"

host() {   # $1 = build dir, rest = cmake args
    local B=$W/$1; shift
    cmake -S "$SRC" -B "$B" -G Ninja -DCMAKE_BUILD_TYPE=Release -DTRANSCRIBE_BUILD_TOOLS=ON \
        -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_EXAMPLES=ON "$@"
    cmake --build "$B" -j"$JOBS"
    for tool in cohere2_bench cohere2_serve; do   # cohere2_serve: the asr-bench harness's GGUF backend
        g++ -O2 -x c "$HERE/$tool.c" -x none -I "$SRC/include" "$B/src/libtranscribe.a" \
            "$B/ggml/src/libggml.a" "$B/ggml/src/libggml-cpu.a" "$B/ggml/src/libggml-base.a" \
            -lpthread -lm -ldl -o "$B/bin/$tool"
    done
}

android() {   # $1 = build dir, rest = cmake args
    local B=$W/$1; shift
    : "${ANDROID_NDK:?set ANDROID_NDK}"
    cmake -S "$SRC" -B "$B" -G Ninja -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 \
        -DTRANSCRIBE_BUILD_SHARED=ON -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_EXAMPLES=OFF \
        -DTRANSCRIBE_BUILD_TOOLS=OFF -DTRANSCRIBE_INSTALL=OFF -DGGML_NATIVE=OFF \
        -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16 "$@"
    cmake --build "$B" -j"$JOBS"
    local strip=$ANDROID_NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip
    for so in $(find "$B" -name '*.so'); do
        "$strip" --strip-unneeded -o "$so.stripped" "$so"
        echo "$(basename "$so"): $(stat -c %s "$so.stripped") bytes stripped"
    done
}

for t in $targets; do
    case $t in
        native) host build-native -DGGML_NATIVE=ON ;;
        avx2) host build-avx2 -DTRANSCRIBE_BUILD_TOOLS=OFF -DGGML_NATIVE=OFF -DGGML_SSE42=ON -DGGML_AVX=ON \
                -DGGML_AVX2=ON -DGGML_FMA=ON -DGGML_F16C=ON -DGGML_BMI2=ON -DGGML_AVX_VNNI=OFF -DGGML_AVX512=OFF \
                -DGGML_AVX512_VBMI=OFF -DGGML_AVX512_VNNI=OFF -DGGML_AVX512_BF16=OFF ;;
        android) android build-android ;;
        android-vulkan)
            [ -d "$W/src-vulkan-headers" ] || git clone --depth 1 -b vulkan-sdk-1.4.341.0 \
                https://github.com/KhronosGroup/Vulkan-Headers "$W/src-vulkan-headers"
            [ -d "$W/src-spirv-headers" ] || git clone --depth 1 -b vulkan-sdk-1.4.341.0 \
                https://github.com/KhronosGroup/SPIRV-Headers "$W/src-spirv-headers"
            cmake -S "$W/src-spirv-headers" -B "$W/build-spirv" -DCMAKE_INSTALL_PREFIX="$W/vk-prefix" \
                -DSPIRV_HEADERS_ENABLE_TESTS=OFF && cmake --install "$W/build-spirv"
            sr=$ANDROID_NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot
            android build-android-vulkan -DTRANSCRIBE_VULKAN=ON \
                -DVulkan_INCLUDE_DIR="$W/src-vulkan-headers/include" \
                -DVulkan_LIBRARY="$sr/usr/lib/aarch64-linux-android/28/libvulkan.so" \
                -DVulkan_GLSLC_EXECUTABLE="$ANDROID_NDK/shader-tools/linux-x86_64/glslc" \
                -DSPIRV-Headers_DIR="$W/vk-prefix/share/cmake/SPIRV-Headers" ;;
        *) echo "unknown target $t" >&2; exit 2 ;;
    esac
done
