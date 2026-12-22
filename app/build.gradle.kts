import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.Properties
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

// Release signing: keystore.properties at the repo root (gitignored). When
// the file is absent — fresh clones, F-Droid's buildserver — release builds
// are simply unsigned, which is also correct for F-Droid (they sign their
// own). Same mechanism as marmalade-tts-android.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

// Reproducible builds: pin the entire resolved dependency graph in
// app/gradle.lockfile so a rebuild weeks later (F-Droid's verification
// server) cannot pick up a newer transitive than the CI build did.
// After any dependency change, regenerate with
//   ./gradlew :app:dependencies --write-locks
dependencyLocking {
    lockAllConfigurations()
}
// Except Kotlin's *DependenciesMetadata configurations (#147): no build task
// resolves them, and implementationDependenciesMetadata can't resolve at all
// (project :marmalade-ui FAILED), so --write-locks never rewrote its lines and
// they kept old versions after every bump.
configurations.matching { it.name.endsWith("DependenciesMetadata") }.configureEach {
    resolutionStrategy.deactivateDependencyLocking()
}

// ONNX Runtime, from Maven only (D3). One version feeds both the runtime
// dependency (Java API + libonnxruntime.so packaged in the APK) and the
// headers/.so that libsherpa-onnx-jni.so is compiled and linked against, so
// the two can never drift apart. sherpa-onnx v1.13.8 is tested upstream
// against ORT 1.28.x. Pinned: 1.29 and later ship Microsoft telemetry in the
// AAR (#138, D3); the telemetry guards below fail the build if it comes back.
val onnxRuntimeVersion = "1.28.0"

// ABI → the versionCode's last digit (0 is the base / AAB code). The keys are
// every ABI the build knows; which ones a variant ships is decided below.
val abiVersionDigits = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86_64" to 4)

// Real-device ABIs, and the emulator ABI that debug APKs add.
val releaseAbis = setOf("arm64-v8a", "armeabi-v7a")
val emulatorAbi = "x86_64"

// Optional per-ABI knob for test builds (#31): -PabiFilters=arm64-v8a limits
// both the native CMake build and the APK splits to the listed ABIs, so a
// phone build compiles sherpa-onnx once instead of three times. Without the
// property every variant builds its usual ABIs (release/F-Droid unchanged).
// Never use it for published release APKs: a one-ABI build's arm64 APK is
// not byte-identical to the two-ABI build's (AGP's per-split manifest keeps
// an extra blank line, so aapt2's line numbers differ; #56), and F-Droid's
// reproducible-build check compares bytes.
val abiOverride: Set<String>? = (findProperty("abiFilters") as String?)
    ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
    ?.also { requested ->
        val unknown = requested - abiVersionDigits.keys
        require(unknown.isEmpty()) { "-PabiFilters: unknown ABI(s) $unknown; known: ${abiVersionDigits.keys}" }
    }

/** [abis] narrowed to [abiOverride] when it is set. */
fun withAbiOverride(abis: Set<String>): Set<String> = abiOverride?.let { abis intersect it } ?: abis

// App bundles ignore ABI splits and ignore packaging.jniLibs.excludes, so
// ndk.abiFilters is the only way to keep ONNX Runtime's x86/x86_64 libraries
// (no sherpa-onnx build next to them) out of an AAB. AGP refuses
// ndk.abiFilters while ABI splits are on, so a Gradle run that builds a
// bundle turns the splits off and filters instead. This has to be decided
// while the build is configured, from the requested task names alone, so
// APKs and bundles must be built in separate Gradle runs: an APK built with
// the splits off is one universal APK with the base versionCode, which breaks
// F-Droid's per-ABI versionCodes. A run asking for both fails here. Task names
// the match misses (an abbreviation like bPR, or an IDE action) are caught
// once the task graph is known, below. checkNoTrackingGuards tests both (#157).
object BundleRun {
    /** The tasks a run asks for: taskNames also holds task options and their values (--tests '*Bundled*'), left out. */
    fun requested(taskNames: List<String>) = taskNames
        .filterIndexed { i, name -> !name.startsWith("-") && taskNames.getOrNull(i - 1) != "--tests" }
        .map { it.substringAfterLast(':') }

    fun isBundle(requested: List<String>) = requested.any { it.contains("bundle", ignoreCase = true) }

    /** Why a run asking for [requested] must stop at configuration time (bundle and APK tasks), or null. */
    fun mixed(requested: List<String>): String? {
        if (!isBundle(requested)) return null
        val apkTasks = requested.filter { Regex("(?i)^(assemble|install|package)").containsMatchIn(it) && !it.contains("bundle", true) }
        if (apkTasks.isEmpty()) return null
        return "This run asks for bundle and APK tasks (${requested.joinToString(" ")}): " +
            "build bundles and APKs in separate Gradle runs (a bundle run turns the ABI splits off)."
    }

    /** The backstop below: what is wrong with a task graph that plans [planned], or null. */
    fun graphProblem(planned: Set<String>, apkTasks: Set<String>, bundleTasks: Set<String>, buildingBundle: Boolean): String? {
        val apks = planned intersect apkTasks
        val bundles = planned intersect bundleTasks
        return when {
            apks.isNotEmpty() && bundles.isNotEmpty() -> "builds APKs ($apks) and bundles ($bundles) in one run"
            bundles.isNotEmpty() && !buildingBundle ->
                "builds a bundle ($bundles) under a task name the build didn't recognise as a bundle task, " +
                    "so the ABI splits stayed on; ask for bundle<Variant> by its full name"
            apks.isNotEmpty() && buildingBundle -> "builds APKs ($apks) in a bundle run, which turns the ABI splits off"
            else -> null
        }
    }
}
val requestedTasks = BundleRun.requested(gradle.startParameter.taskNames)
val buildingBundle = BundleRun.isBundle(requestedTasks)
BundleRun.mixed(requestedTasks)?.let { throw GradleException(it) }

android {
    namespace = "app.marmalade.stt"
    compileSdk = 36

    // No Google-encrypted dependency blob in the APK signing block:
    // F-Droid's scanner rejects it as an opaque extra signing block,
    // and only Google can decrypt it anyway. The AAB keeps it for Play
    // Console's dependency insights.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = true
    }

    defaultConfig {
        applicationId = "app.marmalade.stt"
        minSdk = 28
        targetSdk = 36
        // Versioning (same scheme as marmalade-tts-android):
        // versionCode = MAJOR*10_000_000 + MINOR*10_000 + PATCH*10 + ABI.
        // This literal is the base (ABI digit 0). Each per-ABI APK adds its
        // digit (1=armv7, 2=arm64, 4=x86_64; see abiVersionDigits below), so
        // arm64 outranks armv7 on a device that runs both. The Play AAB
        // keeps the base code. Safe headroom: 32-bit int caps at ~214.7.0.0.
        // Written as a plain literal (not the formula as arithmetic):
        // F-Droid's checkupdates parses this line with a regex and only
        // sees the first number of an expression.
        versionCode = 10030010
        versionName = "1.3.1"

        vectorDrawables {
            useSupportLibrary = true
        }

        if (buildingBundle) ndk { abiFilters += withAbiOverride(releaseAbis) }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // sherpa-onnx built from the pinned submodules under third_party/
        // with TTS off, so no espeak-ng/piper (GPL) code can reach the APK.
        // See src/main/cpp/CMakeLists.txt and the native-license guard below.
        externalNativeBuild {
            cmake {
                // Reproducible builds (same flags as marmalade-tts-android):
                //   -ffile-prefix-map strips the absolute checkout path out of
                //     __FILE__ strings, so two checkout paths give the same bytes.
                //   --build-id=none drops the GNU build-id note, which the NDK
                //     derives from something path-sensitive.
                val prefixMapRoot = rootProject.layout.projectDirectory.asFile.absolutePath
                cFlags += listOf("-ffile-prefix-map=$prefixMapRoot=.")
                cppFlags += listOf("-ffile-prefix-map=$prefixMapRoot=.")
                arguments += listOf(
                    "-DTHIRD_PARTY_DIR=${rootProject.file("third_party").absolutePath}",
                    "-DORT_DIR=${layout.buildDirectory.dir("onnxruntime").get().asFile.absolutePath}",
                    // Same C++ runtime model as the ORT AAR (no libc++_shared.so).
                    "-DANDROID_STL=c++_static",
                    // Optimised native code in debug builds too: at -O0 the
                    // feature extraction and decoding glue is too slow to judge
                    // dictation latency on a debug install.
                    "-DCMAKE_BUILD_TYPE=Release",
                    // 16 KB page-size alignment (Play requirement for SDK 35+;
                    // NDK r26 doesn't default to it). Verify with readelf -lW.
                    "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384 -Wl,--build-id=none",
                )
                // Optional cap on parallel C++ compiles per ABI, e.g.
                // -PnativeJobs=4 on a low-memory machine (Eigen/OpenFst units
                // take several hundred MB each). Default: ninja's own choice.
                (project.findProperty("nativeJobs") as String?)?.let { jobs ->
                    arguments += listOf("-DCMAKE_JOB_POOLS=compile=$jobs", "-DCMAKE_JOB_POOL_COMPILE=compile")
                }
                targets += listOf("sherpa-onnx-jni", "marmalade-cpu")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    ndkVersion = "26.3.11579264"

    // Two distribution flavors sharing one applicationId, signing config and
    // feature set (D9). Kept for parity with marmalade-tts-android so store-
    // specific differences have a home. None today: model import and export
    // (#211) was fdroid-only until Max turned it on for Play too (#232,
    // 2026-12-19); its flag stays, a store's difference if one ever needs it.
    flavorDimensions += "distribution"
    productFlavors {
        create("fdroid") {
            dimension = "distribution"
            buildConfigField("boolean", "MODEL_IMPORT_EXPORT", "true")
        }
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "MODEL_IMPORT_EXPORT", "true")
        }
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
        // Dedicated distribution key for F-Droid/GitHub releases: the
        // permanent F-Droid signing identity must not share fate with the
        // Play upload key, which Google can reset. Optional dist* quartet in
        // the same keystore.properties; absent → the fdroid flavor falls
        // back to "release" (or unsigned), which is fine everywhere except a
        // real distribution build.
        if (keystoreProps.getProperty("distStoreFile") != null) {
            create("dist") {
                storeFile = file(keystoreProps.getProperty("distStoreFile"))
                storePassword = keystoreProps.getProperty("distStorePassword")
                keyAlias = keystoreProps.getProperty("distKeyAlias")
                keyPassword = keystoreProps.getProperty("distKeyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            isMinifyEnabled = false
            // A test build that lists the debug-only engine candidates in the
            // Engines tab (#110, DebugEngines.listed): -PlistDebugEngines.
            buildConfigField("boolean", "LIST_DEBUG_ENGINES", (project.findProperty("listDebugEngines") != null).toString())
            // The notices check's UI and the check itself (#190): on in debug
            // builds until Max has seen the captures.
            buildConfigField("boolean", "NOTICES_UI", "true")
            // A second debug install next to another session's .debug on a
            // shared test phone (#91): `-PdebugIdSuffix=.speedaudit` gives it
            // its own package and its own name in the keyboard list.
            (project.findProperty("debugIdSuffix") as String?)?.let { suffix ->
                applicationIdSuffix = suffix
                resValue("string", "app_name", "STT $suffix")
                resValue("string", "ime_name", "STT $suffix")
            }
        }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Reproducible builds: AGP embeds META-INF/version-control-info
            // whose content depends on the checkout's shape (git worktrees
            // yield NO_VALID_GIT_FOUND, real clones the revision) — an entry
            // that differs between an fdroid-build and a host build of the
            // same commit. Omit it entirely.
            vcsInfo { include = false }
            signingConfig = signingConfigs.findByName("release")
            // Off in releases until Max has seen the captures (#190); -PnoticesUi
            // (or -PnoticesUi=true; -PnoticesUi=false leaves it off) turns it on
            // in a test build (the network smoke's part C).
            buildConfigField(
                "boolean",
                "NOTICES_UI",
                (project.findProperty("noticesUi")?.toString()?.let { it.isEmpty() || it.toBoolean() } ?: false).toString(),
            )
            // On-device R8 smoke testing: `-PsmokeRelease` builds this same
            // minified release variant but installable side-by-side as
            // app.marmalade.stt.rc, signed with the debug key so adb can
            // install it without keystore.properties. Never distribute a
            // smokeRelease artifact.
            if (project.hasProperty("smokeRelease")) {
                applicationIdSuffix = ".rc"
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api"
        )
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        // Shipped UI languages (#51, #69; keep in sync with res/xml/locales_config.xml
        // and LOCALES in TranslationsTest). Also strips unused locales from
        // library resources.
        localeFilters += listOf(
            "en", "de", "es", "fr", "hi", "it", "ja", "pt-rBR", "zh-rCN",
            "ar", "cs", "in", "ko", "nl", "pl", "ru", "sv", "tr", "uk", "vi", "zh-rTW",
        )
    }
    // One APK per ABI (#9). ONNX Runtime alone is 28.6 MB (arm64) + 20.4 MB
    // (armv7), so a universal APK made every user download both. Real
    // devices are arm64-v8a (modern) or armeabi-v7a (older 32-bit ARM);
    // x86_64 is for the emulator and only debug builds keep it (see
    // androidComponents below). For bundles see buildingBundle: Play makes
    // per-ABI APKs from the AAB itself.
    splits {
        abi {
            isEnable = !buildingBundle
            reset()
            include(*withAbiOverride(abiVersionDigits.keys).toTypedArray())
            isUniversalApk = false
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            // kotlinx-coroutines' debug-agent class file (#129). Only a JVM
            // debug agent reads it; Android never does, and malware scanners
            // look twice at a .bin at the APK root.
            excludes += "DebugProbesKt.bin"
        }
        // libonnxruntime.so reaches the build twice: from the ORT AAR (the
        // copy that ships) and as an IMPORTED library of the sherpa-onnx CMake
        // project. Both are the same file from the same Maven artifact.
        jniLibs {
            pickFirsts += "lib/*/libonnxruntime.so"
            // Ship Microsoft's file byte for byte (#129). It has no debug
            // symbols to strip, but AGP's strip step still rewrote it (a
            // different hash, same size), so the APK's copy matched no
            // published ONNX Runtime build.
            keepDebugSymbols += "**/libonnxruntime.so"
            // libonnxruntime4j_jni.so (ONNX Runtime's Java binding, 112 KB
            // arm64) ships since #32: the Granite engine runs on the
            // ai.onnxruntime Java API (GraniteTranscriber.kt).
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // The Compose accessibility tests (src/testDebug, #68) render real
        // composables under Robolectric, which needs the merged resources.
        unitTests.isIncludeAndroidResources = true
    }
}

// Per variant: which ABIs to compile and ship, and each per-ABI APK's
// versionCode (the base plus its digit, see defaultConfig).
androidComponents {
    onVariants { variant ->
        // -PsmokeRelease (never published) adds the emulator ABI to release builds too, for the
        // network smoke test (tools/release/network-smoke.py): ONNX Runtime's arm64 library
        // crashes under the emulator's ARM translation.
        val withEmulator = variant.buildType == "debug" || project.hasProperty("smokeRelease")
        val shipped = if (withEmulator) releaseAbis + emulatorAbi else releaseAbis
        val abis = withAbiOverride(shipped)
        // With no ABI left, AGP would ship every ABI instead, so packaging such
        // a variant (release with -PabiFilters=x86_64) fails. Not at configure
        // time, so the run's other variants still work, and not at preBuild:
        // the CMake tasks are shared between variants and depend on one
        // variant's preBuild (playRelease's, for a debug build too).
        // merge<Variant>NativeLibs is the variant's own and precedes its APK
        // and AAB; unit tests don't need it.
        if (abis.isEmpty()) {
            val message = "-PabiFilters=${abiOverride!!.joinToString(",")} leaves ${variant.name} no ABI " +
                "(it ships ${shipped.joinToString(", ")}): build another variant or add one of its ABIs"
            val mergeNativeLibs = "merge${variant.name.replaceFirstChar { it.uppercase() }}NativeLibs"
            project.tasks.matching { it.name == mergeNativeLibs }.configureEach { doFirst { throw GradleException(message) } }
        }
        // Compile sherpa-onnx only for the ABIs this variant ships.
        variant.externalNativeBuild?.abiFilters?.set(abis)
        // F-Droid and GitHub serve the APK file as is, and every update is a
        // full download, so the fdroid flavor compresses its native libraries:
        // the arm64 release APK drops from 35.8 to 15.5 MB. The cost is about
        // 12 MB more on the device, because Android unpacks the libraries at
        // install time; that is small next to the 299 MB speech model. Play
        // (the AAB) keeps them uncompressed: Play compresses downloads itself,
        // and uncompressed libraries install smaller. Numbers in #9.
        if (variant.flavorName == "fdroid") variant.packaging.jniLibs.useLegacyPackaging.set(true)
        for (output in variant.outputs) {
            val abi = output.filters
                .find { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }
                ?.identifier ?: continue
            if (abi !in abis) {
                output.enable.set(false)
            } else {
                output.versionCode.set(output.versionCode.get() + abiVersionDigits.getValue(abi))
            }
        }
    }
}

// The backstop for buildingBundle: once the task graph is known, an APK
// packaging task in a bundle run, or a bundle packaging task in a run the
// name match didn't recognise as one, fails the build before anything runs.
val apkPackagingTasks = mutableSetOf<String>()
val bundlePackagingTasks = mutableSetOf<String>()
androidComponents {
    onVariants { variant ->
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        apkPackagingTasks += "package$cap"
        bundlePackagingTasks += "package${cap}Bundle"
    }
}
gradle.taskGraph.whenReady {
    val planned = allTasks.filter { it.project == project }.map { it.name }.toSet()
    val problem = BundleRun.graphProblem(planned, apkPackagingTasks, bundlePackagingTasks, buildingBundle)
    if (problem != null) throw GradleException("This run $problem. Build bundles and APKs in separate Gradle runs.")
}

configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "com.microsoft.onnxruntime", module = "onnxruntime-android")
}

// Forced transitive versions, from the days of an offline Gradle cache (the
// same set marmalade-tts-android pinned). The ones left change the locked
// graph when removed (coroutines-core, fragment, Guava, kotlin-stdlib and
// KSP's API resolve to older versions on some classpaths), so they stay until a
// toolchain bump revisits them; the others went in #145 with the lockfile
// unchanged.
configurations.all {
    resolutionStrategy {
        force("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
        force("androidx.fragment:fragment:1.5.4")
        force("org.jetbrains.kotlin:kotlin-stdlib:2.1.0")
        force("com.google.guava:guava:33.0.0-jre")
        force("com.google.devtools.ksp:symbol-processing-api:2.1.0-1.0.29")
    }
}

// The fdroid release variant signs with the dedicated distribution key
// when one is configured (see the signingConfigs comment). Variant API
// because signingConfig set on a buildType can't differ per flavor.
// smokeRelease keeps its debug-key override — never ship that variant.
androidComponents {
    onVariants(selector().withFlavor("distribution" to "fdroid").withBuildType("release")) { variant ->
        // Single line on purpose: F-Droid's remove_signing_keys() strips
        // gradle lines matching `android.signingConfigs.` with no `{` on
        // the line. A multi-line form leaves a dangling reference behind
        // and the stripped script no longer compiles on their builder.
        if (!project.hasProperty("smokeRelease")) {
            android.signingConfigs.findByName("dist")?.let { variant.signingConfig.setConfig(it) }
        }
    }
}

// Reproducible builds (#86): AGP's compiled ART baseline profile
// (assets/dexopt/baseline.prof and .profm) is not deterministic; it changes
// with the build machine's core count. F-Droid's armv7 build of 1.0.0 failed
// its byte comparison on exactly those two entries. Disabling the profile
// tasks drops both files from the fdroid release APKs, as F-Droid's
// Reproducible Builds docs recommend. The cost: ART compiles the app's hot
// code from on-device profiling instead, so the first launches after an
// install or update are a little slower. Play keeps its profile (the AAB
// isn't byte-compared, and Play uses the profile for cloud profiles).
tasks.matching { it.name.contains("FdroidRelease") && it.name.contains("ArtProfile") }
    .configureEach { enabled = false }

dependencies {
    // Core Android
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Compose
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Hilt DI
    implementation("com.google.dagger:hilt-android:2.54")
    ksp("com.google.dagger:hilt-android-compiler:2.54")

    // DataStore (Preferences)
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // JSON for the replacement dictionary and snippets in DataStore (the
    // JsonElement API only, so no serialization compiler plugin). 1.6.3 matches
    // the serialization-core that Navigation already brings in.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")

    // Navigation
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")

    // Rule-based transcript cleanup (D7), applied to every final utterance.
    implementation(project(":textproc"))
    implementation(project(":marmalade-ui"))

    // Microsoft ONNX Runtime (MIT): the inference runtime under sherpa-onnx,
    // and the Granite engine's through its Java API (#32).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:$onnxRuntimeVersion")

    // Testing — JVM
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    // The same ONNX Runtime Java API with desktop natives, for GraniteParityTest
    // on the host. The Android AAR is kept off the unit-test runtime classpath
    // (below) so its identical classes can't shadow this jar's native loader.
    testImplementation("com.microsoft.onnxruntime:onnxruntime:$onnxRuntimeVersion")

    // Testing — Compose semantics under Robolectric (#68): the accessibility
    // checks in src/testDebug. Debug only, because createComposeRule needs
    // ui-test-manifest's activity in the merged manifest.
    // Robolectric runs every test at the app's targetSdk (no @Config(sdk)
    // pins, #147), which must not pass its newest supported SDK; SDK 36
    // needs 4.16+ and JDK 21 for the test JVM.
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // Testing — instrumented (versions available in the offline Gradle cache)
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.0")
}

// -----------------------------------------------------------------------------
// ONNX Runtime headers + libs for the native build
// -----------------------------------------------------------------------------
// The Maven AAR carries headers/ and jni/<abi>/libonnxruntime.so. Unpack them
// to build/onnxruntime/ (the ORT_DIR CMake argument) before any CMake task, so
// the native build never downloads ONNX Runtime itself (D3).
run {
    val onnxRuntimeAar = configurations.create("onnxRuntimeAar") {
        isCanBeConsumed = false
        isTransitive = false
    }
    dependencies.add(onnxRuntimeAar.name, "com.microsoft.onnxruntime:onnxruntime-android:$onnxRuntimeVersion@aar")
    val extractOnnxRuntime = tasks.register<Sync>("extractOnnxRuntime") {
        group = "build"
        description = "Unpack ONNX Runtime headers and libonnxruntime.so from the Maven AAR for the CMake build."
        from({ zipTree(onnxRuntimeAar.singleFile) }) {
            include("headers/**", "jni/*/libonnxruntime.so")
        }
        into(layout.buildDirectory.dir("onnxruntime"))
    }
    tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }
        .configureEach { dependsOn(extractOnnxRuntime) }
}

// -----------------------------------------------------------------------------
// No-tracking guards: no telemetry, analytics or ads, and no espeak-ng / piper
// code, in any APK or AAB (#138, #145, #151)
// -----------------------------------------------------------------------------
// PRIVACY.md promises no telemetry. From 1.29 on, ONNX Runtime's Android AAR
// declares a ContentProvider (ai.onnxruntime.TelemetryInitializer) that starts
// its 1DS telemetry client at every app launch, and asks for
// ACCESS_NETWORK_STATE, so ORT stays at 1.28.0 (D3). The prebuilt sherpa-onnx
// AAR statically links espeak-ng (GPL-3.0), which D3 forbids. The guards below
// make a version bump, or any library that brings telemetry, analytics or ads,
// fail the build instead of shipping. They only read build outputs.
// marmalade-tts-android has the same guards (its #127); #151 brought the two
// apps level.
//
// check<Variant>TelemetryManifest (#138) fails the variant's APK, AAB, install
// and unit tests (so the merge gate) when its merged manifest has ORT's
// provider, its authority or ACCESS_NETWORK_STATE, which nothing else we use
// asks for.
abstract class TelemetryManifestGuard : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun scan() {
        val hits = hits(manifest.get().asFile.readText())
        if (hits.isNotEmpty()) {
            throw GradleException(
                "Telemetry entries in the merged manifest ${manifest.get().asFile} (see docs/ARCHITECTURE.md D3): " +
                    hits.joinToString(", "),
            )
        }
    }

    companion object {
        /** The telemetry entries in a merged manifest's [text]; checkNoTrackingGuards tests it. */
        fun hits(text: String) = listOf(
            "onnxruntime_telemetry_initializer",
            "ai.onnxruntime.TelemetryInitializer",
            "android.permission.ACCESS_NETWORK_STATE",
        ).filter { it in text }
    }
}

// check<Variant>ManifestAllowlist (#151) fails the same tasks when the merged
// manifest has a permission, an auto-start component (provider, receiver,
// service, instrumentation, androidx.startup initializer) or a hook on
// <application> (its class, appComponentFactory, backupAgent,
// zygotePreloadName, networkSecurityConfig, and the backup and cleartext
// settings) that app/manifest-allowlist.txt
// doesn't list for that variant, or when the list names one the manifest no
// longer has. A library that adds a component under any name, the way ORT's
// telemetry gets in, stops here until someone reads it and adds the line.
// Activities aren't listed: nothing starts them on its own.
abstract class ManifestAllowlistGuard : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @get:InputFile
    abstract val allowlist: RegularFileProperty

    /** A permission named after it is written ${applicationId}.… in the list (.debug and .rc builds differ). */
    @get:Input
    abstract val applicationId: Property<String>

    /** The variant's name, build type and flavor: the selectors that make a line hold for it. */
    @get:Input
    abstract val variantNames: SetProperty<String>

    /** Every variant, build type and flavor name: anything else in a selector is a typo. */
    @get:Input
    abstract val knownSelectors: SetProperty<String>

    @TaskAction
    fun verify() {
        val listFile = allowlist.get().asFile
        val problems = mismatches(manifest.get().asFile, listFile, applicationId.get(), variantNames.get(), knownSelectors.get())
        if (problems.isNotEmpty()) {
            throw GradleException(
                buildString {
                    append("The merged manifest ${manifest.get().asFile} doesn't match $listFile (see docs/ARCHITECTURE.md D3):")
                    problems.forEach { append("\n  $it") }
                    append("\nA new permission, auto-start component or application hook needs a reason to exist (no telemetry, ")
                    append("PRIVACY.md); once it has one, add its line to $listFile. Remove lines the app no longer has.")
                },
            )
        }
    }

    companion object {
        /** "not on the list: …" and "on the list, not in the manifest: …" lines; checkNoTrackingGuards tests it. */
        fun mismatches(manifest: File, listFile: File, appId: String, names: Set<String>, knownSelectors: Set<String>): List<String> {
            val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
            val found = sortedSetOf<String>()
            fun add(kind: String, name: String) {
                val listed = if (kind.endsWith("permission") && name.startsWith("$appId.")) "\${applicationId}" + name.removePrefix(appId) else name
                found += "$kind $listed"
            }
            for (tag in listOf("uses-permission", "uses-permission-sdk-23", "permission", "provider", "receiver", "service", "instrumentation")) {
                val nodes = doc.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val name = (nodes.item(i) as org.w3c.dom.Element).getAttribute("android:name")
                    add(if (tag == "uses-permission-sdk-23") "uses-permission" else tag, name)
                }
            }
            // Code or configuration Android loads for the whole app before any component runs.
            val application = doc.getElementsByTagName("application").item(0) as org.w3c.dom.Element?
            val hooks = listOf("name", "appComponentFactory", "backupAgent", "zygotePreloadName", "networkSecurityConfig") +
                // What may leave the device in a backup, and whether plain HTTP is allowed.
                listOf("allowBackup", "fullBackupContent", "dataExtractionRules", "usesCleartextTraffic")
            for (attribute in hooks) {
                val value = application?.getAttribute("android:$attribute").orEmpty()
                if (value.isNotEmpty()) add(if (attribute == "name") "application" else attribute, value)
            }
            val meta = doc.getElementsByTagName("meta-data")
            for (i in 0 until meta.length) {
                val e = meta.item(i) as org.w3c.dom.Element
                if (e.getAttribute("android:value") == "androidx.startup") add("startup", e.getAttribute("android:name"))
            }

            // "<kind> <name> [selector ...]": with selectors, the line holds only for a variant,
            // build type or flavor named there.
            val allowed = listFile.readLines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
                .map { it.split(Regex("\\s+")) }
                .onEach { if (it.size < 2) throw GradleException("$listFile: \"${it.joinToString(" ")}\" is not \"<kind> <name> [selector ...]\"") }
                .onEach { line ->
                    val unknown = line.drop(2) - knownSelectors
                    if (unknown.isNotEmpty()) throw GradleException("$listFile: \"${line.joinToString(" ")}\": no variant, build type or flavor is called ${unknown.joinToString(", ")}")
                }
                .filter { it.size == 2 || it.drop(2).any { s -> s in names } }
                .map { "${it[0]} ${it[1]}" }.toSortedSet()
            return (found - allowed).map { "not on the list: $it" } + (allowed - found).map { "on the list, not in the manifest: $it" }
        }
    }
}

// check<Variant>ApkContents and check<Variant>BundleContents (#145, #151) fail
// assemble<Variant>, install<Variant> and bundle<Variant> when any entry of the
// APK or AAB (native libraries, dex, assets, resources, the manifest, Java
// resources such as META-INF/services/, signature files; not our privacy
// policy and licence texts, by their exact names, which may name what we don't
// use), or any entry's path, carries an endpoint or a package name of ONNX
// Runtime's telemetry client or of a common analytics, crash-reporting or ad
// SDK. Endpoints matter as much as package names: R8 can rename an SDK's
// packages in a release build, its hosts survive. For the names R8 renamed, a
// minified APK's R8 mapping and a minified AAB's copy of it
// (BUNDLE-METADATA/.../proguard.map) are checked for the package names, and the
// AAB's dependency list (BUNDLE-METADATA/.../dependencies.pb, plain protobuf)
// for the SDKs' Maven groups and Play services artifacts; a minified build
// without them fails. The rest of BUNDLE-METADATA/ (debug symbols of our own
// .so files, build-tool metadata) is not scanned. The match is
// case-insensitive, '/' reads as '.' (dex names classes Lcom/foo/Bar;, the
// manifest com.foo.Bar), and NUL bytes are dropped from everything but native
// libraries and dex, so UTF-16 strings (binary XML, the resource table) match
// too. Any other entry that is itself an archive or compressed (zip, gzip, xz,
// zstd, bzip2, 7z) or a dex or ELF file fails: the scan doesn't open nested
// payloads, and the app ships none.
// Every packaged .so also fails on an "espeak" or "piper" string (D3);
// "espeak" must not follow a letter, since sherpa-onnx's speaker-embedding code
// says "wespeaker". app/src/test/.../deps/DependencyDenylistTest.kt checks the
// lockfile for the same SDKs on every unit test run; this is the backstop on
// the bytes that ship.
// An AAB must also hold exactly the variant's ABIs, each with
// libsherpa-onnx-jni.so: a bundle built with the ABI splits on carries ONNX
// Runtime's x86 libraries with no sherpa-onnx beside them (see buildingBundle).
abstract class PackagedBytesGuard : DefaultTask() {
    /** A directory of APKs (SingleArtifact.APK), or an AAB file. */
    @get:InputFiles
    abstract val archives: ConfigurableFileCollection

    /** For an AAB: the ABIs base/lib/ must hold. */
    @get:Input
    @get:Optional
    abstract val bundleAbis: SetProperty<String>

    /** Our own prose, by exact entry path (assets/PRIVACY.md, assets/licenses/<file>): not scanned. */
    @get:Input
    abstract val prose: SetProperty<String>

    /** For a minified build: R8's mapping, which keeps the original names of the classes it renamed. */
    @get:InputFiles
    @get:Optional
    abstract val mappings: ConfigurableFileCollection

    /** R8 ran: the APK needs [mappings], the AAB its proguard.map and dependencies.pb. */
    @get:Input
    abstract val minified: Property<Boolean>

    /** What was scanned, written only when the scan passed; also lets Gradle skip an unchanged archive. */
    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun scan() {
        // A report left by an earlier pass must not stand for this run.
        report.get().asFile.delete()
        val files = archives.files.flatMap { f -> if (f.isDirectory) f.walk().filter { it.extension == "apk" }.toList() else listOf(f) }
        if (files.isEmpty()) throw GradleException("No APK or AAB found in ${archives.files}")
        val summary = mutableListOf<String>()
        val hits = scan(files, prose.get(), mappings.files.toList(), minified.get(), bundleAbis.orNull, summary)
        if (hits.isNotEmpty()) {
            throw GradleException(
                "Telemetry, analytics or ad SDK strings, espeak/piper (GPL), or wrong bundle ABIs in the packaged app " +
                    "(see docs/ARCHITECTURE.md D3):\n" + hits.joinToString("\n"),
            )
        }
        report.get().asFile.writeText(summary.joinToString("\n", postfix = "\n"))
        logger.lifecycle(
            "Packaged-bytes guard: no telemetry, analytics, ad SDK or espeak/piper strings in ${summary.joinToString("; ")}.",
        )
    }

    companion object {
        /**
         * The hits in [files] (APKs or AABs), one line each; [summary] gets a line per file scanned. [bundleAbis]: the
         * ABIs an AAB's base/lib/ must hold. checkNoTrackingGuards tests it.
         */
        fun scan(
            files: List<File>,
            prose: Set<String>,
            mappings: List<File>,
            minified: Boolean,
            bundleAbis: Set<String>?,
            summary: MutableList<String>,
        ): List<String> {
            // Lowercase, with '/' written as '.'. In dex a host needs no letter, digit, '_' or '-' right after it,
            // so a package such as audio/amplitude/compressor doesn't read as amplitude.com; dex strings end in a
            // NUL. Everywhere else a host matches without that check: in a .so, Go, Rust, Swift or Zig literals sit
            // back to back without a NUL between them, and where the NULs are dropped the next byte may be a length
            // or a protobuf tag. Nothing is required before a hit: dex, protobuf and binary XML put a length byte
            // there.
            val hosts = listOf(
                // ONNX Runtime 1.29+ (#138): its 1DS endpoint.
                "events.data.microsoft.com", "vortex.data.microsoft.com",
                "app-measurement.com", "firebaselogging-pa.googleapis.com", "firebaselogging.googleapis.com",
                "crashlytics.com", "crashlyticsreports-pa.googleapis.com", "google-analytics.com", "googletagmanager.com",
                "doubleclick.net", "googlesyndication.com", "googleadservices.com", "sentry.io", "in.appcenter.ms",
                "api.mixpanel.com", "amplitude.com", "bugsnag.com", "datadoghq.com", "newrelic.com", "flurry.com",
                "appsflyer.com", "app.adjust.com", "api.segment.io", "api2.branch.io", "onesignal.com",
                "graph.facebook.com", "applovin.com", "unityads.unity3d.com", "supersonicads.com", "instabug.com",
                "appmetrica.yandex.net", "mc.yandex.ru",
            )
            val names = listOf(
                // ONNX Runtime 1.29+ (#138): its auto-start provider's authority, class and package.
                "onnxruntime_telemetry_initializer", "telemetryinitializer", "ai.onnxruntime.telemetry",
                // Firebase's log transport and Crashlytics under any host or package.
                "firebaselogging", "crashlytics",
                "com.google.firebase.", "com.google.android.gms.measurement", "com.google.android.gms.ads.",
                "com.google.android.gms.analytics.", "com.google.ads.", "com.google.android.datatransport.",
                "io.sentry.", "com.bugsnag.", "com.microsoft.appcenter.", "io.opentelemetry.", "com.segment.analytics",
                "com.newrelic.", "com.datadog.", "com.instabug.", "com.flurry.", "com.appsflyer.", "com.adjust.sdk.",
                "io.branch.", "com.mixpanel.", "com.amplitude.", "com.onesignal.", "com.facebook.ads.",
                "com.facebook.appevents.", "com.applovin.", "com.unity3d.ads.", "com.unity3d.services.",
                "com.ironsource.", "com.vungle.", "com.chartboost.", "com.inmobi.", "com.mbridge.",
                "com.bytedance.sdk.openadsdk.", "com.yandex.mobile.ads.", "com.yandex.metrica.", "io.appmetrica.",
                "com.huawei.hms.analytics.", "com.huawei.hms.ads.", "com.kochava.", "ly.count.android.sdk.", "org.acra.",
                "com.startapp.", "com.mopub.", "com.microsoft.clarity.",
                // ONNX Runtime 1.29+'s 1DS client (#138), and Google Tag Manager.
                "com.microsoft.applications.events.", "com.google.android.gms.tagmanager.",
            )
            // An AAB's dependencies.pb names each library as protobuf strings: its Maven group, then 0x12, a length
            // byte (any byte: [\s\S], not '.', which skips \n) and its artifact. These are DependencyDenylist's groups (with their subgroups) and the artifacts
            // it denies within allowed groups; DependencyDenylistTest checks this copy has them all.
            val mavenGroups = listOf(
                "com.google.firebase", "com.google.android.datatransport", "io.sentry", "com.bugsnag", "com.microsoft.appcenter",
                "io.opentelemetry", "com.datadoghq", "com.newrelic", "com.instabug", "com.mixpanel", "com.amplitude",
                "com.segment", "com.flurry", "com.appsflyer", "com.adjust", "io.branch", "com.onesignal", "com.facebook.android",
                "io.appmetrica", "com.kochava", "ly.count", "ch.acra", "com.microsoft.clarity", "com.google.ads", "com.applovin",
                "com.unity3d.ads", "com.ironsource", "com.vungle", "com.chartboost", "com.inmobi", "com.mbridge", "com.pangle",
                "com.bytedance.sdk", "com.yandex.android", "com.startapp", "com.mopub",
            )
            val mavenArtifacts = mapOf(
                "com.google.android.gms" to listOf("play-services-measurement", "play-services-ads", "play-services-analytics", "play-services-tagmanager"),
                "com.huawei.hms" to listOf("ads", "hianalytics"),
            )
            val dependencyRules = mavenGroups.map { it to Regex(Regex.escape(it) + "[\\u0012.]") } +
                mavenArtifacts.flatMap { (group, prefixes) -> prefixes.map { "$group:$it" to Regex(Regex.escape(group) + "\\u0012[\\s\\S]" + Regex.escape(it)) } }
            // Archives and compressed files (zip, i.e. an APK or a JAR; gzip, xz, zstd, bzip2, 7z), dex and ELF:
            // payloads the scan would read as opaque bytes.
            val nested = listOf(
                byteArrayOf(0x50, 0x4b, 0x03, 0x04), byteArrayOf(0x1f, 0x8b.toByte()), byteArrayOf(0xfd.toByte(), 0x37, 0x7a, 0x58, 0x5a, 0x00),
                byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte()), "BZh".toByteArray(), byteArrayOf(0x37, 0x7a, 0xbc.toByte(), 0xaf.toByte(), 0x27, 0x1c),
                "dex\n".toByteArray(), byteArrayOf(0x7f, 0x45, 0x4c, 0x46),
            )
            val gpl = Regex("(?<![a-z])espeak|piper")
            fun word(c: Char?) = c != null && (c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '-')
            fun find(text: String, pattern: String, host: Boolean): Int {
                var at = text.indexOf(pattern)
                while (at >= 0 && host && word(text.getOrNull(at + pattern.length))) at = text.indexOf(pattern, at + 1)
                return at
            }
            val denied = hosts.map { it to true } + names.map { it to false }
            fun lowered(bytes: ByteArray) = String(bytes, Charsets.ISO_8859_1).lowercase().replace('/', '.')
            fun context(text: String, at: Int, length: Int) =
                text.substring(maxOf(0, at - 20), minOf(text.length, at + length + 20)).replace(Regex("[^\\x20-\\x7e]"), ".")
            val hits = mutableListOf<String>()
            fun scanNames(where: String, text: String, patterns: List<String>) = patterns.forEach { pattern ->
                val at = text.indexOf(pattern)
                if (at >= 0) hits += "$where: $pattern in \"${context(text, at, pattern.length)}\""
            }
            if (minified && mappings.none { it.isFile } && files.any { it.extension == "apk" }) {
                throw GradleException("A minified build's APK scan has no R8 mapping to read ($mappings)")
            }
            for (mapping in mappings) {
                scanNames(mapping.name, lowered(mapping.readBytes()), names)
                summary += "${mapping.name} (R8 mapping)"
            }
            for (file in files) {
                val seen = mutableMapOf("so" to 0, "dex" to 0, "assets" to 0, "manifest" to 0)
                var scanned = 0
                val metadata = mutableSetOf<String>()
                ZipFile(file).use { zip ->
                    val entries = zip.entries().asSequence().toList()
                    for (entry in entries) {
                        val name = entry.name
                        val path = name.lowercase().replace('/', '.')
                        for ((pattern, host) in denied) {
                            if (find(path, pattern, host) >= 0) hits += "${file.name}!$name: $pattern in the entry's path"
                        }
                        if (entry.isDirectory) continue
                        if (name.startsWith("BUNDLE-METADATA/")) {
                            val bytes = zip.getInputStream(entry).use { it.readBytes() }
                            when {
                                name.endsWith("/proguard.map") -> scanNames("${file.name}!$name", lowered(bytes), names)
                                name.endsWith("/dependencies.pb") -> {
                                    val text = String(bytes, Charsets.ISO_8859_1)
                                    for ((rule, regex) in dependencyRules) {
                                        regex.find(text)?.let { hits += "${file.name}!$name: $rule in \"${context(text, it.range.first, it.value.length)}\"" }
                                    }
                                }
                                else -> continue
                            }
                            metadata += name.substringAfterLast('/')
                            scanned++
                            continue
                        }
                        val bare = name.removePrefix("base/")
                        val kind = when {
                            // Only where Android loads them: a .so or .dex anywhere else is a nested payload.
                            bare.startsWith("lib/") && name.endsWith(".so") -> "so"
                            name.endsWith(".dex") && ('/' !in name || name.startsWith("base/dex/")) -> "dex"
                            bare.startsWith("assets/") -> "assets"
                            name == "AndroidManifest.xml" || name == "base/manifest/AndroidManifest.xml" -> "manifest"
                            else -> null
                        }
                        var bytes = zip.getInputStream(entry).use { it.readBytes() }
                        if (kind != "so" && kind != "dex" && nested.any { magic -> bytes.size >= magic.size && magic.indices.all { bytes[it] == magic[it] } }) {
                            hits += "${file.name}!$name: an archive, compressed, dex or ELF file (not scanned inside)"
                        }
                        // Our own prose may name what we don't use: the privacy policy, licence texts.
                        if (bare in prose) continue
                        kind?.let { seen[it] = seen.getValue(it) + 1 }
                        scanned++
                        if (kind != "so" && kind != "dex") {
                            val kept = ByteArray(bytes.size)
                            var n = 0
                            for (byte in bytes) if (byte != 0.toByte()) kept[n++] = byte
                            bytes = kept.copyOf(n)
                        }
                        // ISO-8859-1 maps every byte to one char, so this searches the raw bytes.
                        val text = lowered(bytes)
                        fun hit(pattern: String, at: Int, length: Int) {
                            hits += "${file.name}!$name: $pattern in \"${context(text, at, length)}\""
                        }
                        for ((pattern, host) in denied) {
                            val at = find(text, pattern, host && kind == "dex")
                            if (at >= 0) hit(pattern, at, pattern.length)
                        }
                        if (kind == "so") gpl.find(text)?.let { hit("espeak/piper (GPL)", it.range.first, it.value.length) }
                    }
                    bundleAbis?.let { abis ->
                        val libs = entries.map { it.name }.filter { it.startsWith("base/lib/") }
                        val found = libs.map { it.split('/')[2] }.toSet()
                        if (found != abis) {
                            hits += "${file.name}: base/lib/ holds ${found.sorted()}, expected ${abis.sorted()}"
                        }
                        found.filter { "base/lib/$it/libsherpa-onnx-jni.so" !in libs }
                            .forEach { hits += "${file.name}: base/lib/$it/ has no libsherpa-onnx-jni.so" }
                    }
                }
                // A layout change must not leave the scan with nothing to read.
                val missing = seen.filterValues { it == 0 }.keys
                if (missing.isNotEmpty()) throw GradleException("${file.name}: no ${missing.joinToString("/")} entries to scan")
                val needed = if (minified && file.extension == "aab") setOf("proguard.map", "dependencies.pb") else emptySet()
                if (!metadata.containsAll(needed)) throw GradleException("${file.name}: no ${(needed - metadata).joinToString("/")} in BUNDLE-METADATA/ to scan")
                summary += "${file.name}: $scanned entries ($seen)"
            }
            return hits
        }
    }
}

// checkNoTrackingGuards (#157, ported from marmalade-tts-android #149) runs
// the guards above on small crafted APKs, AABs, manifests and task lists:
// each case is something a guard must catch, or must let through, and says
// why. Every unit test run depends on it, so a change that stops a guard
// catching something fails the merge gate instead of passing silently. Most
// cases are the doctored inputs #145 and #151 checked by hand. It writes
// nothing outside its own build directories. BUILDING.md says how to add one.
abstract class NoTrackingGuardsSelfTest : DefaultTask() {
    /** The cases that ran; also lets Gradle skip it until this script changes. */
    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun run() {
        val dir = temporaryDir.apply { deleteRecursively(); mkdirs() }
        var made = 0
        fun bytes(s: String) = s.toByteArray(Charsets.ISO_8859_1)
        fun utf16(s: String) = s.toByteArray(Charsets.UTF_16LE)
        fun zipBytes(entries: Map<String, ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zip ->
                for ((name, data) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
            }
            return out.toByteArray()
        }
        fun archive(extension: String, base: Map<String, ByteArray>, without: String, extra: Array<out Pair<String, ByteArray>>) =
            File(dir, "case${made++}.$extension").apply { writeBytes(zipBytes(base.filterKeys { it != without } + extra)) }
        /** A dex file with one string: its header magic, then the string with its length byte, as dex stores it. */
        fun dex(string: String) = bytes("dex\n035\u0000${string.length.toChar()}$string\u0000")
        val dex = dex("Lapp/marmalade/Main;")
        val sherpa = bytes("\u007fELF\u0002\u0001\u0001\u0000sherpa_onnx_main\u0000")
        // The entries every APK and AAB has; the scan fails an archive without them.
        fun apk(vararg extra: Pair<String, ByteArray>, without: String = "") = archive(
            "apk",
            mapOf(
                "AndroidManifest.xml" to utf16("manifest\u0000app.marmalade.stt\u0000"),
                "classes.dex" to dex,
                "lib/arm64-v8a/libsherpa-onnx-jni.so" to sherpa,
                "assets/a.txt" to bytes("hello"),
            ),
            without,
            extra,
        )
        // An AAB also holds exactly the release ABIs, each with sherpa-onnx.
        fun aab(vararg extra: Pair<String, ByteArray>, without: String = "") = archive(
            "aab",
            mapOf(
                "base/manifest/AndroidManifest.xml" to bytes("\n\u0008manifest\u0012\u0011app.marmalade.stt"),
                "base/dex/classes.dex" to dex,
                "base/lib/arm64-v8a/libsherpa-onnx-jni.so" to sherpa,
                "base/lib/armeabi-v7a/libsherpa-onnx-jni.so" to sherpa,
                "base/assets/a.txt" to bytes("hello"),
            ),
            without,
            extra,
        )
        val prose = setOf("assets/PRIVACY.md", "assets/licenses/Apache-2.0.txt")
        val bundleAbis = setOf("arm64-v8a", "armeabi-v7a")
        fun scan(vararg files: File, mappings: List<File> = emptyList(), minified: Boolean = false): List<String> =
            try {
                val abis = bundleAbis.takeIf { files.any { it.extension == "aab" } }
                PackagedBytesGuard.scan(files.toList(), prose, mappings, minified, abis, mutableListOf())
            } catch (e: GradleException) {
                listOf(e.message.orEmpty())
            }
        val debug = setOf("fdroidDebug", "fdroid", "debug")
        val release = setOf("fdroidRelease", "fdroid", "release")
        val selectors = setOf("debug", "release", "fdroid", "play", "fdroidDebug", "fdroidRelease", "playDebug", "playRelease")
        fun manifest(inside: String, list: String, variant: Set<String> = release, appId: String = "app.marmalade.stt"): List<String> {
            val xml = File(dir, "case$made.xml").apply {
                writeText(
                    """<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="app.marmalade.stt">""" +
                        """<uses-permission android:name="android.permission.INTERNET"/>$inside</manifest>""",
                )
            }
            val listFile = File(dir, "case${made++}.txt").apply { writeText("uses-permission android.permission.INTERNET\n$list") }
            return try {
                ManifestAllowlistGuard.mismatches(xml, listFile, appId, variant, selectors)
            } catch (e: GradleException) {
                listOf(e.message.orEmpty())
            }
        }

        val results = mutableListOf<String>()
        val wrong = mutableListOf<String>()
        /** [problems] must name [why]: caught for that reason, not by a hit elsewhere in the crafted input. */
        fun caught(case: String, why: String, problems: List<String>) {
            results += "caught: $case"
            if (problems.none { why in it }) wrong += "MISSED: $case (no \"$why\")" + problems.joinToString("") { "\n    $it" }
        }
        fun passed(case: String, problems: List<String>) {
            results += "passed: $case"
            if (problems.isNotEmpty()) wrong += "FALSE POSITIVE: $case\n    " + problems.joinToString("\n    ")
        }

        // The packaged-bytes scan (#145, #151): package names and hosts.
        passed("a clean APK", scan(apk()))
        passed("a clean AAB", scan(aab()))
        caught("dex: a class of a denied SDK", "com.google.firebase.", scan(apk("classes2.dex" to dex("Lcom/google/firebase/Analytics;"))))
        passed(
            "dex: a host followed by a word character is another name (audio/amplitude/compressor)",
            scan(apk("classes2.dex" to dex("Laudio/amplitude/compressor;"))),
        )
        caught("dex: a host followed by a non-ASCII byte (word characters are ASCII)", "sentry.io", scan(apk("classes2.dex" to dex("sentry.io\u00e9"))))
        caught("binary XML: a UTF-16 host followed by NUL", "sentry.io", scan(apk("res/xml/a.xml" to utf16("https://sentry.io\u0000"))))
        // #151 round 1 (ad1709c7): with the NULs dropped, the byte after a string is the next string's length or a
        // protobuf tag, so a host gets no word-boundary check there.
        caught(
            "binary XML: a UTF-16 host followed by the next string's length ('-', 45 characters)",
            "sentry.io",
            scan(apk("res/xml/a.xml" to utf16("https://sentry.io") + byteArrayOf(0, 0, 0x2d, 0) + utf16("x".repeat(45)))),
        )
        caught("protobuf: a host followed by a field tag ('2')", "sentry.io", scan(aab("base/resources.pb" to bytes("\n\u0009sentry.io2\u0003abc"))))
        caught("assets: a UTF-16 package name in any file", "io.sentry.", scan(apk("assets/data.bin" to utf16("io.sentry.Sentry"))))
        caught("an entry whose path is a denied package", "in the entry's path", scan(apk("assets/com/google/firebase/x.txt" to bytes("hello"))))
        // #151 round 2 (26e61161): .so hosts, nested payloads, R8 mappings, dependencies.pb, META-INF, prose by name.
        caught(
            "a .so: a host right before the next literal (Go and Rust strings have no NUL)",
            "api.mixpanel.com",
            scan(apk("lib/arm64-v8a/libx.so" to bytes("\u007fELF\u0002\u0001api.mixpanel.comtrack/engage"))),
        )
        caught("a zip in assets (its compressed entries can't be read)", "not scanned inside", scan(apk("assets/inner.zip" to zipBytes(mapOf("a.txt" to bytes("io.sentry.Sentry"))))))
        caught("a zip named like a native library outside lib/", "not scanned inside", scan(apk("assets/x.so" to zipBytes(mapOf("a.txt" to bytes("hello"))))))
        caught("a jar at the root", "not scanned inside", scan(apk("plugin.jar" to zipBytes(mapOf("a.txt" to bytes("hello"))))))
        caught(
            "a gzip in res/raw",
            "not scanned inside",
            scan(apk("res/raw/x.gz" to ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(bytes("io.sentry.Sentry")) } }.toByteArray())),
        )
        for ((format, magic) in listOf(
            "xz" to byteArrayOf(0xfd.toByte(), 0x37, 0x7a, 0x58, 0x5a, 0x00),
            "zstd" to byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte()),
            "bzip2" to bytes("BZh9"),
            "7z" to byteArrayOf(0x37, 0x7a, 0xbc.toByte(), 0xaf.toByte(), 0x27, 0x1c),
        )) {
            caught("a $format file in assets", "not scanned inside", scan(apk("assets/x.$format" to magic + bytes("payload"))))
        }
        caught("a dex outside the dex slots", "not scanned inside", scan(apk("assets/plugin.dex" to bytes("dex\n035\u0000\u0000"))))
        caught("a .so outside lib/", "not scanned inside", scan(apk("assets/libplugin.so" to bytes("\u007fELF\u0002\u0001"))))
        passed(
            "our bundled models and audio are data, not payloads (ONNX protobuf, WAV)",
            scan(apk("assets/silero_vad.onnx" to bytes("\u0008\u0008\u0012\u0007pytorch\u001a\u00032.1"), "assets/chime.wav" to bytes("RIFF\u0024\u0000\u0000\u0000WAVEfmt "))),
        )
        val mapping = File(dir, "mapping.txt").apply { writeText("app.marmalade.Main -> a.a:\ncom.google.firebase.analytics.FirebaseAnalytics -> a.b:\n") }
        val cleanMapping = File(dir, "clean-mapping.txt").apply { writeText("app.marmalade.Main -> a.a:\n") }
        caught("a minified APK: a denied package R8 renamed, in its mapping", "mapping.txt: com.google.firebase.", scan(apk(), mappings = listOf(mapping), minified = true))
        passed("a minified APK with a clean mapping", scan(apk(), mappings = listOf(cleanMapping), minified = true))
        caught("a minified APK without its mapping", "no R8 mapping", scan(apk(), minified = true))
        val proguardMap = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map"
        val dependenciesPb = "BUNDLE-METADATA/com.android.tools.build.libraries/dependencies.pb"
        fun dependency(group: String, artifact: String) = bytes("\n\u0030\n${group.length.toChar()}$group\u0012${artifact.length.toChar()}$artifact\u001a\u00051.0.0")
        fun minifiedAab(dependencies: ByteArray, map: ByteArray = cleanMapping.readBytes()) =
            scan(aab(proguardMap to map, dependenciesPb to dependencies), minified = true)
        val cleanDependencies = dependency("androidx.core", "core")
        caught("a minified AAB: a denied package R8 renamed, in proguard.map", "proguard.map: com.google.firebase.", minifiedAab(cleanDependencies, mapping.readBytes()))
        caught("an AAB: a denied Maven group in dependencies.pb", "dependencies.pb: com.google.firebase", minifiedAab(dependency("com.google.firebase", "firebase-analytics")))
        caught("an AAB: an ad SDK's Maven group in dependencies.pb", "dependencies.pb: com.applovin", minifiedAab(dependency("com.applovin", "applovin-sdk")))
        caught(
            "an AAB: a denied Play services artifact in dependencies.pb",
            "dependencies.pb: com.google.android.gms:play-services-ads",
            minifiedAab(dependency("com.google.android.gms", "play-services-ads-lite")),
        )
        caught(
            "an AAB: a denied artifact whose length byte is '\\n' (10 characters)",
            "dependencies.pb: com.huawei.hms:ads",
            minifiedAab(dependency("com.huawei.hms", "ads-native")),
        )
        passed("an AAB: another Play services artifact in dependencies.pb", minifiedAab(dependency("com.google.android.gms", "play-services-base")))
        passed("an AAB: a group that only starts like a denied one (com.adjustable)", minifiedAab(dependency("com.adjustable", "lib")))
        caught("a minified AAB without proguard.map and dependencies.pb", "no proguard.map/dependencies.pb", scan(aab(), minified = true))
        caught("META-INF: a library's file naming a denied SDK", "META-INF/sdk.properties: io.sentry.", scan(apk("META-INF/sdk.properties" to bytes("client=io.sentry.android"))))
        caught("META-INF/services: a denied SDK's service", "META-INF/services/x.Init: io.sentry.", scan(apk("META-INF/services/x.Init" to bytes("io.sentry.android.Init"))))
        caught("META-INF: a signature file carrying a host", "META-INF/CERT.RSA: sentry.io", scan(apk("META-INF/CERT.RSA" to bytes("0\u0082\u0001https://sentry.io"))))
        caught("assets/licenses: a file that isn't one of ours", "assets/licenses/sdk.txt: sentry.io", scan(apk("assets/licenses/sdk.txt" to bytes("Reports to sentry.io"))))
        passed("assets/licenses: our own licence text", scan(apk("assets/licenses/Apache-2.0.txt" to bytes("Reports to sentry.io"))))
        passed("our privacy policy may name what we don't use", scan(apk("assets/PRIVACY.md" to bytes("No Firebase, no sentry.io, no io.sentry."))))
        // The names STT added to TTS #127's list: #145 (TelemetryInitializer under any package, firebaselogging,
        // crashlytics, all of io.branch) and #151 (ORT 1.29+'s 1DS client, Tag Manager).
        for ((name, why) in listOf(
            "La/b/TelemetryInitializer;" to "telemetryinitializer",
            "Lx/CrashlyticsCore;" to "crashlytics",
            "Lx/FirebaseLoggingTransport;" to "firebaselogging",
            "Lio/branch/indexing/Branch;" to "io.branch.",
            "Lcom/microsoft/applications/events/Logger;" to "com.microsoft.applications.events.",
            "Lcom/google/android/gms/tagmanager/TagManager;" to "com.google.android.gms.tagmanager.",
        )) {
            caught("dex: $name", why, scan(apk("classes2.dex" to dex(name))))
        }
        caught("an APK with no assets left to scan", "no assets entries to scan", scan(apk(without = "assets/a.txt")))

        // espeak-ng and piper (GPL) in a native library (D3).
        caught("a .so: espeak-ng's API", "espeak/piper (GPL)", scan(apk("lib/arm64-v8a/libx.so" to bytes("\u007fELF\u0000espeak_ng_InitializePath\u0000"))))
        caught("a .so: espeak in capitals", "espeak/piper (GPL)", scan(apk("lib/arm64-v8a/libx.so" to bytes("\u007fELF\u0000eSpeak NG 1.52\u0000"))))
        caught("a .so: piper's phonemizer", "espeak/piper (GPL)", scan(apk("lib/arm64-v8a/libx.so" to bytes("\u007fELF\u0000piper_phonemize\u0000"))))
        caught("an AAB's .so: espeak-ng's data path", "espeak/piper (GPL)", scan(aab("base/lib/arm64-v8a/libx.so" to bytes("\u007fELF\u0000/usr/share/espeak-ng-data\u0000"))))
        passed("a .so: sherpa-onnx's speaker embeddings say wespeaker", scan(apk("lib/arm64-v8a/libx.so" to bytes("\u007fELF\u0000wespeaker_resnet34\u0000"))))

        // An AAB's ABIs (bundleAbis): a bundle built with the ABI splits on carries ONNX Runtime's x86 libraries
        // with no sherpa-onnx beside them.
        val ort = bytes("\u007fELF\u0002\u0001onnxruntime")
        caught(
            "an AAB with an extra ABI",
            "base/lib/ holds [arm64-v8a, armeabi-v7a, x86_64], expected [arm64-v8a, armeabi-v7a]",
            scan(aab("base/lib/x86_64/libonnxruntime.so" to ort, "base/lib/x86_64/libsherpa-onnx-jni.so" to sherpa)),
        )
        caught(
            "an AAB missing an ABI",
            "base/lib/ holds [arm64-v8a], expected [arm64-v8a, armeabi-v7a]",
            scan(aab(without = "base/lib/armeabi-v7a/libsherpa-onnx-jni.so")),
        )
        caught(
            "an AAB with an ABI that has ONNX Runtime but no sherpa-onnx",
            "base/lib/armeabi-v7a/ has no libsherpa-onnx-jni.so",
            scan(aab("base/lib/armeabi-v7a/libonnxruntime.so" to ort, without = "base/lib/armeabi-v7a/libsherpa-onnx-jni.so")),
        )

        // The merged manifest: ORT's telemetry by name (#138).
        val cleanManifest = """<provider android:name="androidx.startup.InitializationProvider"/>"""
        passed("telemetry: a clean merged manifest", TelemetryManifestGuard.hits(cleanManifest))
        for (entry in listOf("ai.onnxruntime.TelemetryInitializer", "onnxruntime_telemetry_initializer", "android.permission.ACCESS_NETWORK_STATE")) {
            caught("telemetry: $entry", entry, TelemetryManifestGuard.hits("$cleanManifest<x android:name=\"$entry\"/>"))
        }

        // The manifest allowlist (#151).
        passed(
            "a manifest that matches its list",
            manifest("<application><service android:name=\"app.marmalade.stt.S\"/></application>", "service app.marmalade.stt.S"),
        )
        passed(
            "uses-permission-sdk-23 is listed as uses-permission",
            manifest("<uses-permission-sdk-23 android:name=\"android.permission.RECORD_AUDIO\"/>", "uses-permission android.permission.RECORD_AUDIO"),
        )
        passed(
            "a permission named after the app is written \${applicationId}",
            manifest(
                "<permission android:name=\"app.marmalade.stt.debug.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION\"/>",
                "permission \${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
                debug,
                "app.marmalade.stt.debug",
            ),
        )
        caught(
            "an unlisted permission",
            "not on the list: uses-permission android.permission.ACCESS_COARSE_LOCATION",
            manifest("<uses-permission android:name=\"android.permission.ACCESS_COARSE_LOCATION\"/>", ""),
        )
        for (tag in listOf("provider", "receiver", "service", "instrumentation")) {
            caught("an unlisted $tag", "not on the list: $tag com.example.Init", manifest("<application/><$tag android:name=\"com.example.Init\"/>", ""))
        }
        caught(
            "an unlisted androidx.startup initializer",
            "not on the list: startup com.example.Init",
            manifest("<application><meta-data android:name=\"com.example.Init\" android:value=\"androidx.startup\"/></application>", ""),
        )
        for ((attribute, value) in listOf(
            "name" to "com.example.App", "appComponentFactory" to "com.example.Factory", "backupAgent" to "com.example.DoctoredAgent",
            "zygotePreloadName" to "com.example.Preload", "networkSecurityConfig" to "@xml/doctored_nsc", "allowBackup" to "true",
            "fullBackupContent" to "@xml/backup", "dataExtractionRules" to "@xml/rules", "usesCleartextTraffic" to "true",
        )) {
            val kind = if (attribute == "name") "application" else attribute
            caught("an unlisted <application android:$attribute>", "not on the list: $kind $value", manifest("<application android:$attribute=\"$value\"/>", ""))
        }
        passed(
            "listed application hooks",
            manifest(
                "<application android:name=\"app.marmalade.stt.App\" android:allowBackup=\"false\"/>",
                "application app.marmalade.stt.App\nallowBackup false",
            ),
        )
        caught("a stale line", "on the list, not in the manifest: service app.marmalade.stt.Gone", manifest("<application/>", "service app.marmalade.stt.Gone"))
        val bench = "<application><service android:name=\"app.marmalade.stt.debug.Bench\"/></application>"
        passed("a debug-only line, in a debug manifest", manifest(bench, "service app.marmalade.stt.debug.Bench debug", debug))
        passed("a debug-only line, absent from a release manifest", manifest("<application/>", "service app.marmalade.stt.debug.Bench debug"))
        caught(
            "a debug-only component in a release manifest",
            "not on the list: service app.marmalade.stt.debug.Bench",
            manifest(bench, "service app.marmalade.stt.debug.Bench debug"),
        )
        caught(
            "a debug-only line widened to every variant",
            "on the list, not in the manifest: service app.marmalade.stt.debug.Bench",
            manifest("<application/>", "service app.marmalade.stt.debug.Bench"),
        )
        caught("a selector typo", "no variant, build type or flavor is called fdroidDebgu", manifest(bench, "service app.marmalade.stt.debug.Bench fdroidDebgu", debug))
        caught("a line without a name", "is not \"<kind> <name> [selector ...]\"", manifest("<application/>", "service"))

        // APKs and bundles in one Gradle run (BundleRun, buildingBundle).
        fun askFor(vararg taskNames: String): List<String> {
            val requested = BundleRun.requested(taskNames.toList())
            return listOfNotNull(BundleRun.mixed(requested))
        }
        fun readAsBundle(vararg taskNames: String) = BundleRun.isBundle(BundleRun.requested(taskNames.toList()))
        caught("a run asking for an APK and a bundle", "asks for bundle and APK tasks", askFor("assembleFdroidDebug", "bundleFdroidDebug"))
        caught("the same with project paths", "asks for bundle and APK tasks", askFor(":app:bundlePlayRelease", ":app:installPlayDebug"))
        passed("a bundle run", askFor("bundlePlayRelease") + listOfNotNull("not read as a bundle run".takeUnless { readAsBundle("bundlePlayRelease") }))
        passed(
            "a test filter that says Bundled doesn't make a bundle run",
            listOfNotNull("read as a bundle run".takeIf { readAsBundle("testFdroidDebugUnitTest", "--tests", "*Bundled*") }),
        )
        val apkTasks = setOf("packageFdroidDebug", "packagePlayRelease")
        val bundleTasks = setOf("packageFdroidDebugBundle", "packagePlayReleaseBundle")
        fun graph(planned: Set<String>, buildingBundle: Boolean) = listOfNotNull(BundleRun.graphProblem(planned, apkTasks, bundleTasks, buildingBundle))
        caught("a task graph with APKs and bundles", "and bundles", graph(setOf("packageFdroidDebug", "packagePlayReleaseBundle"), true))
        caught("a bundle under a name the run didn't read as one (bPR)", "didn't recognise as a bundle task", graph(setOf("packagePlayReleaseBundle"), false))
        caught("an APK in a bundle run", "in a bundle run", graph(setOf("packageFdroidDebug"), true))
        passed("a bundle run's graph", graph(setOf("packagePlayReleaseBundle"), true))
        passed("an APK run's graph", graph(setOf("packageFdroidDebug"), false))

        if (wrong.isNotEmpty()) {
            throw GradleException("The no-tracking guards' self-test failed (#157):\n" + wrong.joinToString("\n"))
        }
        report.get().asFile.writeText(results.joinToString("\n", postfix = "\n"))
        logger.lifecycle("No-tracking guards' self-test: ${results.size} cases as expected.")
    }
}

val noTrackingGuardsSelfTest = tasks.register<NoTrackingGuardsSelfTest>("checkNoTrackingGuards") {
    group = "verification"
    description = "Run the packaged-bytes, manifest and bundle-run guards on crafted archives, manifests and task lists."
    report.set(layout.buildDirectory.file("reports/packaged-bytes/self-test.txt"))
}
tasks.matching { it.name.startsWith("test") && it.name.endsWith("UnitTest") }.configureEach { dependsOn(noTrackingGuardsSelfTest) }

// The wiring (#157): each task named here must depend on its guards, and must
// exist. A dropped dependsOn, or a task name that stops matching, would build,
// install or test unguarded; once the task graph is known, this fails the run
// instead. Filled in per variant below.
val requiredGuards = mutableMapOf<String, MutableSet<String>>()
fun requireGuards(task: String, vararg guards: String) {
    requiredGuards.getOrPut(task) { mutableSetOf() } += guards
}
gradle.taskGraph.whenReady {
    val unguarded = allTasks.filter { it.project == project }.flatMap { task ->
        val deps = task.taskDependencies.getDependencies(task).map { it.name }.toSet()
        (requiredGuards[task.name].orEmpty() - deps).map { "${task.name} doesn't depend on $it" }
    } +
        // A renamed task would leave its guards behind unnoticed, and the bundle backstop above blind. AGP makes
        // install<Variant> only for a signed variant.
        (requiredGuards.keys.filterNot { it.startsWith("install") } + apkPackagingTasks + bundlePackagingTasks)
            .filter { it !in project.tasks.names }.map { "there is no task $it" }
    if (unguarded.isNotEmpty()) throw GradleException("The no-tracking guards' wiring is broken (#157):\n  " + unguarded.joinToString("\n  "))
}

// The privacy policy (copyPrivacyPolicy) and each licence text in src/main/assets/licenses/, by name: an
// AAR's file elsewhere under assets/licenses/ is scanned.
val ownProse = listOf("assets/PRIVACY.md") +
    file("src/main/assets/licenses").list().orEmpty().sorted().map { "assets/licenses/$it" }

androidComponents {
    onVariants { variant ->
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val manifestGuard = tasks.register<TelemetryManifestGuard>("check${cap}TelemetryManifest") {
            group = "verification"
            description = "Fail if the ${variant.name} merged manifest has ONNX Runtime's telemetry provider or ACCESS_NETWORK_STATE."
            manifest.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST))
        }
        val allowlistGuard = tasks.register<ManifestAllowlistGuard>("check${cap}ManifestAllowlist") {
            group = "verification"
            description = "Fail if the ${variant.name} merged manifest has a permission or auto-start component off app/manifest-allowlist.txt."
            manifest.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST))
            allowlist.set(layout.projectDirectory.file("manifest-allowlist.txt"))
            applicationId.set(variant.applicationId)
            variantNames.set(listOfNotNull(variant.name, variant.buildType, variant.flavorName).filter { it.isNotEmpty() })
            val buildTypes = android.buildTypes.names
            val flavors = android.productFlavors.names
            knownSelectors.set(buildTypes + flavors + flavors.flatMap { f -> buildTypes.map { f + it.replaceFirstChar(Char::uppercase) } })
        }
        tasks.matching { it.name in setOf("assemble$cap", "install$cap", "bundle$cap", "test${cap}UnitTest") }
            .configureEach { dependsOn(manifestGuard, allowlistGuard) }
        // dependsOn, not finalizedBy: nothing counts as built or gets installed before its scan passed.
        val apkGuard = tasks.register<PackagedBytesGuard>("check${cap}ApkContents") {
            group = "verification"
            description = "Fail if the ${variant.name} APKs carry telemetry, analytics, ad SDK or espeak/piper strings."
            archives.from(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))
            prose.set(ownProse)
            minified.set(variant.isMinifyEnabled)
            if (variant.isMinifyEnabled) {
                mappings.from(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.OBFUSCATION_MAPPING_FILE))
            }
            report.set(layout.buildDirectory.file("reports/packaged-bytes/${variant.name}-apk.txt"))
        }
        tasks.matching { it.name in setOf("assemble$cap", "install$cap") }.configureEach { dependsOn(apkGuard) }
        val bundleGuard = tasks.register<PackagedBytesGuard>("check${cap}BundleContents") {
            group = "verification"
            description = "Fail if the ${variant.name} AAB carries telemetry, analytics, ad SDK or espeak/piper strings, or the wrong ABIs."
            archives.from(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.BUNDLE))
            bundleAbis.set(withAbiOverride(releaseAbis))
            prose.set(ownProse)
            minified.set(variant.isMinifyEnabled)
            report.set(layout.buildDirectory.file("reports/packaged-bytes/${variant.name}-aab.txt"))
        }
        tasks.matching { it.name == "bundle$cap" }.configureEach { dependsOn(bundleGuard) }
        if (variant.buildType == "debug") {
            tasks.matching { it.name == "check" }.configureEach { dependsOn(apkGuard) }
        }
        val manifestGuards = arrayOf(manifestGuard.name, allowlistGuard.name)
        requireGuards("test${cap}UnitTest", *manifestGuards, noTrackingGuardsSelfTest.name)
        requireGuards("assemble$cap", *manifestGuards, apkGuard.name)
        requireGuards("install$cap", *manifestGuards, apkGuard.name)
        requireGuards("bundle$cap", *manifestGuards, bundleGuard.name)
        if (variant.buildType == "debug") requireGuards("check", apkGuard.name)
    }
}

tasks.withType<Test>().configureEach {
    useJUnit()
    // A deadlocked test must fail, not hang: a hung run holds the shared
    // Gradle lock for every other session (one did for almost 8 hours on
    // 2026-11-03). A whole variant's unit tests take a few minutes.
    timeout.set(Duration.ofMinutes(30))
    // TranslationsTest reads src/main/res through java.io.File, which Gradle
    // doesn't track: without this, a strings-only change leaves the test task
    // UP-TO-DATE and the translations gate silently skipped.
    inputs.dir("src/main/res").withPathSensitivity(PathSensitivity.RELATIVE)
    // The same for SttEngineCatalogTest's release URL list (#113).
    inputs.file("../tools/release/engine-urls.txt").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file("../tools/release/pack-urls.txt").withPathSensitivity(PathSensitivity.RELATIVE)
    // And DependencyDenylistTest's lockfile (#145).
    inputs.file("gradle.lockfile").withPathSensitivity(PathSensitivity.RELATIVE)
    // And its check that this file's packaged-bytes guard denies the same Maven groups (#151).
    inputs.file("build.gradle.kts").withPathSensitivity(PathSensitivity.RELATIVE)
}

// -----------------------------------------------------------------------------
// In-app privacy policy
// -----------------------------------------------------------------------------
// The canonical policy is the repo-root PRIVACY.md. It's copied into the APK
// assets at build (build/generated/privacyAssets/PRIVACY.md, gitignored under
// build/) and rendered by PrivacyPolicyScreen — one source of truth, no
// committed duplicate to drift.
run {
    val privacyAssetsDir = layout.buildDirectory.dir("generated/privacyAssets")
    val copyPrivacyPolicy = tasks.register<Copy>("copyPrivacyPolicy") {
        group = "build"
        description = "Bundle the canonical repo-root PRIVACY.md into app assets for the in-app privacy screen."
        from(rootProject.file("PRIVACY.md"))
        into(privacyAssetsDir)
    }
    android.sourceSets.getByName("main").assets.srcDir(privacyAssetsDir)
    tasks.withType<com.android.build.gradle.tasks.MergeSourceSetFolders>().configureEach {
        dependsOn(copyPrivacyPolicy)
    }
    // Lint reads the asset source roots too, so its model/analysis tasks
    // consume this task's output. Without the edge, `assembleFdroidRelease`
    // fails Gradle's implicit-dependency validation before it ever reaches
    // packaging. Matched by name rather than by type: the task class
    // (com.android.build.gradle.internal.lint.LintModelWriterTask) is
    // AGP-internal.
    tasks.matching { it.name.contains("lint", ignoreCase = true) }.configureEach {
        dependsOn(copyPrivacyPolicy)
    }
}
