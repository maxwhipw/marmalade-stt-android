# Patches to kaldifst v1.8.0

kaldifst is kaldi-decoder's FST and I/O library, compiled into
`libsherpa-onnx-jni.so`. The `third_party/kaldifst` submodule stays at the
v1.8.0 tag, unmodified. As for sherpa-onnx (`../sherpa-onnx/README.md`), the
app's build applies every `*.patch` here, in file-name order, with
`patch -p1`: `app/src/main/cpp/CMakeLists.txt` (`patched_copy`) copies the
sources into the CMake build tree at configure time, patches the copy and
points kaldi-decoder's `FetchContent` at it.

The host benchmark (`tools/asr-bench/setup.sh`) builds kaldifst unpatched:
these patches change no transcript.

kaldifst is Apache-2.0. Our patches say so in their header, and each added
line is marked "Marmalade STT".

| Patch | Upstream | What it fixes | Drop when |
|---|---|---|---|
| `0001-no-pipe-io.patch` | none: ours (#129) | kaldi-io.cc opened a filename like `"gunzip -c x.gz \|"` or `"\| gzip > x.gz"` as a shell command with `popen()`. sherpa-onnx never does, but the code path made the library import `popen`/`pclose`, which malware scanners read as a library that runs shell commands (GitHub #17, a Play Protect block). The pipe classes are removed; opening a pipe name warns and fails. gtest `kaldi-io-no-pipe-test.cc` (fails on the unpatched library: the commands run). | never, unless upstream drops pipes itself |

When bumping sherpa-onnx, check which kaldifst version kaldi-decoder's
`cmake/kaldifst.cmake` pins, re-pin the submodule, and re-apply this patch
(a patch that no longer applies fails the build). Then check
`llvm-readelf --dyn-syms libsherpa-onnx-jni.so` for `popen`.
