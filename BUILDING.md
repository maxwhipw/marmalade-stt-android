# Building Marmalade STT

How to build the app from source, how its native speech runtime is put
together, and the developer engines. For what the app does, see the
[README](README.md); design decisions are in
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Build

You need JDK 17 or newer (JDK 21 or newer to run the unit tests) and the
Android SDK (platform 36) with
**NDK 26.3.11579264** and **CMake 3.22.1** (both from the SDK manager:
`sdkmanager "ndk;26.3.11579264" "cmake;3.22.1"`).

1. Clone with submodules, or fetch them afterwards. The native speech runtime
   is built from them, and so is the app's design library
   (`third_party/marmalade-ui-android`, the Gradle module `:marmalade-ui`
   that Marmalade TTS shares):

   ```
   git submodule update --init
   ```

2. Point Gradle at the SDK with a `local.properties` file in the repo root
   (it is gitignored):

   ```
   sdk.dir=/path/to/Android/Sdk
   ```

3. Run the unit tests and build a debug APK:

   ```
   ./gradlew test
   ./gradlew :app:assembleFdroidDebug
   ```

   The unit tests run under Robolectric at the app's `targetSdk` (36), which
   needs a JDK 21 test JVM: under JDK 17 they fail.

   There is one APK per ABI in `app/build/outputs/apk/fdroid/debug/`. On a
   phone, install `app-fdroid-arm64-v8a-debug.apk`. The x86_64 one is for
   the emulator.

   For a quicker test build, limit the ABIs with `-PabiFilters`, e.g.
   `./gradlew -PabiFilters=arm64-v8a :app:assembleFdroidDebug` for a phone
   (`arm64-v8a,x86_64` adds the emulator). It narrows both the native build
   and the per-ABI APKs, so sherpa-onnx compiles once instead of three
   times. Without it, every build type makes its usual ABIs. A variant left
   with no ABI fails to build: release with `-PabiFilters=x86_64` (release
   builds ship only ARM).

There are two flavors, `fdroid` and `play`. Today they build the same app;
they exist so store-specific differences have a place to go. Debug builds
install as `app.marmalade.stt.debug`, next to a release install.

## Release builds

Release builds (`./gradlew :app:assembleFdroidRelease`) are minified with R8.
They come as one APK per ABI (arm64-v8a and armeabi-v7a), each with its own
versionCode: the base code plus 1 for armv7 or 2 for arm64. The fdroid
flavor stores its native libraries compressed, which makes the download
smaller. The Play bundle (`./gradlew :app:bundlePlayRelease`) holds both ABIs
and uses the base versionCode. Build bundles in their own Gradle run: a run
that includes a `bundle` task switches the per-ABI split off, so a run that
asks for both APKs and bundles fails, and so does a bundle asked for by an
abbreviation (`bPR`): spell out `bundlePlayRelease`.
They are unsigned unless a `keystore.properties` file sits at the repo root.

Release builds are reproducible: two clean builds give byte-identical APKs.
Build the APKs you publish without `-PabiFilters`, because a one-ABI build's
arm64 APK differs from the two-ABI build's (one line number in the manifest),
and F-Droid's rebuild compares bytes.
The dependency graph is pinned in `app/gradle.lockfile`, and the bytes of
every downloaded artifact in `gradle/verification-metadata.xml` (SHA-256), so
Gradle fails a build whose download doesn't match; the Gradle distribution
itself is pinned by `distributionSha256Sum`. After changing a dependency, a
plugin or the Gradle version, regenerate both and review the diff:

```
./gradlew :app:dependencies --write-locks
tools/dev/write-verification-metadata.sh
```

The first only resolves the dependency graph, so the not-yet-recorded files
don't stop it. Kotlin's `*DependenciesMetadata` configurations are left out of
the lockfile: no build task resolves them, and one can't resolve at all, so
their entries went stale. The second must run on Linux. It builds everything in an empty
Gradle home, because a warm cache skips some files a fresh one downloads. Gradle records only the aapt2 jar of the machine it runs
on, so the script adds the macOS and Windows jars' hashes; builds on those
systems are otherwise untested. Then run the merge gate.

## Test-build properties

These Gradle properties make builds for testing on a phone. Never publish
what they produce.

- `-PsmokeRelease`: the minified release variant, installable next to a
  normal install as `app.marmalade.stt.rc` and signed with the debug key, so
  R8's output can be tried without `keystore.properties`. It also builds
  the x86_64 APK for the emulator (`-PabiFilters=x86_64` for just that one).
- `-PdebugIdSuffix=<suffix>` (debug builds): replaces the `.debug` package
  suffix, e.g. `-PdebugIdSuffix=.speedaudit` installs
  `app.marmalade.stt.speedaudit`, named "STT .speedaudit" in the launcher and
  the keyboard list, so two debug builds can share one test phone.
- `-PlistDebugEngines` (debug builds): lists the debug-only engine
  candidates in the Engines tab.

## Native speech runtime

The app runs speech recognition and voice-activity detection through
[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx), **built from source**
with TTS turned off. The prebuilt sherpa-onnx AAR statically links espeak-ng
(GPL-3.0), so it is never used (`docs/ARCHITECTURE.md`, D3).

- `third_party/sherpa-onnx` is pinned to v1.13.8. The eight libraries its
  CMake would otherwise download (kaldi-native-fbank, kissfft, kaldi-decoder,
  kaldifst, openfst, eigen, simple-sentencepiece, json) are submodules next to
  it, pinned to the exact versions sherpa-onnx asks for. The native build
  runs offline.
- Changes that aren't in a sherpa-onnx release (an upstream fix and our
  own patches) are patch files in `third_party/patches/sherpa-onnx/`, and
  ours for kaldi-native-fbank and kaldifst are in
  `third_party/patches/kaldi-native-fbank/` and `third_party/patches/kaldifst/`.
  Each README lists the patches
  and when to drop them. The build applies them to a copy of the sources in
  the CMake build tree; the submodules stay at their tags. The copy's
  directory is named by a hash of the patch set, so adding, changing or
  dropping a patch recompiles it.
- `app/src/main/cpp/CMakeLists.txt` wraps it and produces one
  `libsherpa-onnx-jni.so` per ABI (arm64-v8a and armeabi-v7a; debug builds
  add x86_64 for the emulator).
- ONNX Runtime comes from Maven (`com.microsoft.onnxruntime:onnxruntime-android`).
  Gradle unpacks its headers and `libonnxruntime.so` for the native build
  (`extractOnnxRuntime`), so both sides always use the same version. It stays
  at 1.28.0: from 1.29 on, the Android AAR ships Microsoft telemetry.
- The Kotlin API is vendored in `app/src/main/java/com/k2fsa/sherpa/onnx/`,
  unmodified except `OfflineStream.cancel` (patch 0003) and `Vad.resetModel`
  (patch 0014). Update it together with the submodule, and add those two
  functions again.
- **Guard:** `check<Variant>ApkContents` and `check<Variant>BundleContents`
  scan every entry of the built APKs and the AAB (native libraries, dex,
  assets, resources, the manifest, everything under `META-INF/`; not
  `assets/PRIVACY.md` and the licence texts in
  `app/src/main/assets/licenses/`, which are exempt by their exact names)
  and every entry's path for the endpoints and package names of telemetry,
  crash-reporting, analytics and ad SDKs (ONNX Runtime's telemetry client
  among them), and every `.so` for an `espeak` or `piper` string. The match
  ignores case, reads `/` as `.` and drops NUL bytes outside native
  libraries and dex, so one list catches dex class names, the binary
  manifest and UTF-16 resource strings. R8 renames SDK packages in release
  builds, so the check of a minified APK also reads R8's mapping
  (`build/outputs/mapping/<variant>/mapping.txt`), and the check of a
  minified AAB its copy in `BUNDLE-METADATA/` and the AAB's dependency list
  (`dependencies.pb`, for the denylist's Maven groups and the Play services
  and Huawei artifacts); a minified build without them fails. Any entry
  other than the native libraries in `lib/` and the dex files that is itself
  an archive or compressed (zip, gzip, xz, zstd, bzip2, 7z), or a dex or ELF
  file, fails: the scan doesn't open nested payloads. The scan fails when
  an archive has no `.so`, dex, assets or manifest left to read. The bundle
  check also fails an AAB whose `base/lib/` holds other ABIs than arm64-v8a
  and armeabi-v7a, or one without `libsherpa-onnx-jni.so`.
  `assemble<Variant>` and `install<Variant>` depend on the APK check and
  `bundle<Variant>` on the bundle check, so nothing counts as built or gets
  installed before its scan passed. The debug APK check is also part of
  `./gradlew check`. Each check writes
  `app/build/reports/packaged-bytes/<variant>-apk.txt` (or `-aab.txt`) only
  when it passed, and deletes it when it starts: the merge gate and
  `tools/release/fdroid-buildserver-check.sh` read that file, never the
  build log, and treat a missing one as a failure.
- **Guard:** a unit test (`DependencyDenylistTest`) fails on any telemetry,
  analytics or ad library in `app/gradle.lockfile`, and on ONNX Runtime 1.29
  or later. It also fails when the packaged-bytes check's copy of its Maven
  groups (`mavenGroups` in `app/build.gradle.kts`) is missing one.
- **Guard:** `check<Variant>ManifestAllowlist` compares the merged manifest
  with `app/manifest-allowlist.txt`: every permission, provider, receiver,
  service, instrumentation and androidx.startup initializer, and the hooks
  on `<application>` (its class, `appComponentFactory`, `backupAgent`,
  `zygotePreloadName`, `networkSecurityConfig`, and the backup and
  cleartext settings), must be listed (a line can
  be limited to a build type, flavor or variant), and every listed one must
  still be there. A new library that adds a component, or a removed one
  whose line stayed, fails the build until the list is updated, with a
  reason in a comment. `check<Variant>TelemetryManifest` fails on ONNX
  Runtime's telemetry provider (`ai.onnxruntime.TelemetryInitializer`) or
  `ACCESS_NETWORK_STATE` by name. Both run before every `assemble<Variant>`,
  `install<Variant>`, `bundle<Variant>` and unit-test run.
- **Guard self-test:** `checkNoTrackingGuards` runs the guards above (the
  packaged-bytes scan, the manifest allowlist, the telemetry manifest check)
  and the APK/bundle mixed-run refusal on small inputs it crafts at run
  time: APKs and AABs written as zips, manifests, allowlists, task lists.
  No fixture files are committed. Every `test<Variant>UnitTest` depends on
  it, so a guard edit that stops catching something fails the unit tests
  and the merge gate. Run it alone with `./gradlew :app:checkNoTrackingGuards`.
  The cases it ran are in `app/build/reports/packaged-bytes/self-test.txt`.
  Once the task graph is known, the build also fails when a planned
  `assemble<Variant>`, `install<Variant>`, `bundle<Variant>` or
  `test<Variant>UnitTest` task doesn't depend on its guards, when `check`
  doesn't depend on the debug APK scans, or when one of those tasks no
  longer exists under its name (`requireGuards` in `app/build.gradle.kts`).
- **Adding a case:** the cases live in `NoTrackingGuardsSelfTest` in
  `app/build.gradle.kts`. Change the guard and its test together:
  - Something a guard must catch:
    `caught("<what>", "<text the hit must contain>", scan(apk("<entry>" to bytes("..."))))`.
    The second argument pins the reason, so a hit somewhere else in the
    crafted archive doesn't count.
  - Something it must let through: `passed("<what>", ...)`.
  - The inputs: `apk(...)` and `aab(...)` add entries to a minimal valid
    archive (`without = "<entry>"` drops one); `scan(..., mappings, minified)`
    runs the packaged-bytes scan, `manifest(<xml inside <manifest>>, <list>,
    <variant names>)` the allowlist, `TelemetryManifestGuard.hits(text)` and
    `BundleRun` the rest.
  - Then make sure the new case can fail. Weaken the guard in a scratch copy
    (never committed), run `checkNoTrackingGuards`, and see `MISSED` (or
    `FALSE POSITIVE`) for your case.
- **Adding Play Billing** (or anything else that uses Google's data
  transport) trips these guards. Play Billing 7.1.1 to 9.1.0 depend on
  `com.google.android.datatransport:transport-runtime` and
  `transport-backend-cct`, which depend on `com.google.firebase:firebase-encoders*`
  (their POMs on Google's Maven). Both groups are on the denylist, and both
  package names are in the packaged-bytes scan. Find out what the transport
  sends, and from where, before deciding whether to exempt it.
- The marmalade-tts-android app has the same guards; keep the two lists in
  step.

A clean native build compiles about 270 C++ files per ABI. On a machine with
little RAM, cap the parallel compiles: `./gradlew -PnativeJobs=4 …`.

On-device smoke test (loads the JNI library and runs the bundled Silero VAD):

```
./gradlew :app:connectedFdroidDebugAndroidTest
```

## Developer engines

Settings → Developer → **Developer engines** (off by default) is where models
being tried out would show; today there are none. A phone that already has
Granite Speech (IBM's Granite Speech 5.0 470M TurboCTC, no longer offered) can
keep using it with the switch on. The switch adds **Re-measure phone speed**, a
per-engine "Language for this engine" setting, and the **A/B benchmark**:
record up to 30 seconds (kept in memory, never saved), optionally type what
you said, and compare each installed engine's transcript, word error rate,
load and decode time, real-time factor and peak memory, one engine loaded at
a time; **Copy as Markdown** exports the table. Word error rates on public
test sets are in `docs/benchmarks/2026-09-host-wer.md`; the harness is
`tools/asr-bench/`.
