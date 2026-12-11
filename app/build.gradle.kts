import java.security.KeyStore

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose) // Kotlin 2.0+ Compose compiler plugin
}

val buildVoXtream3 = (project.findProperty("withVoXtream3") as String?)?.toBooleanStrictOrNull() ?: false

// The espeak-ng JNI bridge needs the NDK + CMake, which aren't present in every build
// environment (core-only CI, or an SDK install without the NDK). Gate the native build on an
// explicit opt-in so `:app` still assembles everywhere; when it's off, EspeakNative simply fails
// to loadLibrary and EspeakPhonemizer falls back to PassthroughPhonemizer (logged, never crashes).
// Real device builds pass -PwithEspeak=true after running scripts/fetch-espeak-ng.sh.
val buildEspeak = buildVoXtream3 || (project.findProperty("withEspeak") as String?)?.toBooleanStrictOrNull() == true

// The CosyVoice native ggml TTS bridge (spec §5.3 second runtime) links CrispASR's cosyvoice3_tts
// (Qwen2 LLM + flow + HiFT + BPE, all ggml) and is gated the exact same way as espeak: opt-in via
// -PwithCosyVoice=true after running scripts/fetch-cosyvoice-ggml.sh. When off,
// libphonetts_cosyvoice.so isn't built, NativeCosyVoiceRuntime.isAvailable() is false, and CosyVoice
// simply isn't offered - the app still assembles everywhere. See docs/COSYVOICE2.md.
val buildCosyVoice = (project.findProperty("withCosyVoice") as String?)?.toBooleanStrictOrNull() ?: false

// Each selected native bridge uses the NDK and CMake.
val buildNative = buildEspeak || buildCosyVoice

// Auto-versioning: the patch number is the count of MERGES to main, so every merged PR bumps the
// version by exactly one (0.1.2 -> 0.1.3 -> 0.1.4 …) with no manual edit. We count FIRST-PARENT
// commits, not every commit: a PR merge (or squash) adds exactly one first-parent commit to main,
// while the branch's own commits sit off the first-parent line and never touch the version. This is
// why heavy branch work no longer inflates the patch the way the old raw-commit count did.
// (Caveat: "rebase and merge" replays each branch commit onto main's first-parent line, so it counts
//  per-commit - prefer "Create a merge commit" or "Squash and merge".)
//
// [VERSION_BASE_MERGES] is the first-parent count at which patch 0 was anchored; patch = merges
// since then. Bump MAJOR/MINOR by editing VERSION_MAJOR_MINOR and re-anchoring VERSION_BASE_MERGES.
// Falls back to a safe default when git history isn't available (e.g. a source tarball); CI checks
// out full history (fetch-depth: 0) so the count is correct there.
val VERSION_MAJOR_MINOR = "0.1"
// Anchored to 2 so the first automated release (main's first-parent count reaches 4 once this lands)
// is 0.1.2, clearing the already published 0.1.0/0.1.1.
val VERSION_BASE_MERGES = 2

fun mainMergeCount(): Int =
    runCatching {
        val process =
            ProcessBuilder("git", "rev-list", "--count", "--first-parent", "HEAD")
                .directory(rootDir)
                .redirectErrorStream(true)
                .start()
        process.inputStream.bufferedReader().readText().trim().toIntOrNull() ?: 0
    }.getOrDefault(0)

val mainMerges = mainMergeCount()
val patchNumber = (mainMerges - VERSION_BASE_MERGES).coerceAtLeast(0)
val autoVersionName = "$VERSION_MAJOR_MINOR.$patchNumber"
// versionCode encodes the version itself (major*1_000_000 + minor*1_000 + patch) rather than a raw
// count. That keeps it strictly increasing as the version rises AND well above the old raw-count
// codes (which were ≤ ~66), so upgrading over a previously sideloaded build never trips Android's
// "downgrade" block.
val versionParts = VERSION_MAJOR_MINOR.split(".")
val autoVersionCode =
    (versionParts[0].toInt() * 1_000_000 + versionParts[1].toInt() * 1_000 + patchNumber).coerceAtLeast(1)

val sdkApi = libs.versions.android.sdk.get().toInt()
val playAppId = providers.environmentVariable("PLAY_APPLICATION_ID").orNull
val playSigningNames = listOf("PLAY_UPLOAD_KEYSTORE", "PLAY_KEYSTORE_PASSWORD", "PLAY_KEY_ALIAS", "PLAY_KEY_PASSWORD")
val playSigning = playSigningNames.map { providers.environmentVariable(it).orNull }
val signPlay = playSigning.any { it != null }
val githubKeystore = rootProject.file("keystore/phonetts-debug.keystore")
val playVersionCode = 100_000 + mainMerges
if (signPlay) {
    require(playSigning.all { !it.isNullOrBlank() }) { "Set all Play signing environment variables." }
    require(!playAppId.isNullOrBlank() && playAppId != "com.phonetts" &&
        playAppId.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))) {
        "Set PLAY_APPLICATION_ID to the approved Play package ID, distinct from com.phonetts."
    }
    require(commitOutput("rev-parse", "--is-shallow-repository") == "false" && mainMerges > 0 &&
        playVersionCode <= 2_100_000_000) {
        "Play releases need full Git history and a valid version code."
    }
    val uploadStore = rootProject.file(checkNotNull(playSigning[0]))
    require(uploadStore.isFile) { "The Play upload keystore does not exist." }
    val upload = KeyStore.getInstance(uploadStore, checkNotNull(playSigning[1]).toCharArray())
    val alias = checkNotNull(playSigning[2])
    require(upload.isKeyEntry(alias)) { "The Play upload alias must identify a signing key." }
    val committed = KeyStore.getInstance(githubKeystore, "android".toCharArray())
    require(!upload.getCertificate(alias).encoded.contentEquals(committed.getCertificate("androiddebugkey").encoded)) {
        "The committed GitHub certificate cannot sign a Play upload."
    }
}

// User-facing entries come from CHANGELOG.md. Use first-parent PR titles when the Unreleased
// section has no entries. The same generated assets are bundled and used by release CI.
val changelog = rootProject.layout.projectDirectory.file("CHANGELOG.md")
val releaseAssets = layout.buildDirectory.dir("generated/releaseNotes")

fun commitOutput(vararg args: String): String = runCatching {
    val command = ProcessBuilder(listOf("git") + args).directory(rootDir)
        .redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val content = command.inputStream.bufferedReader().use { it.readText() }.trim()
    if (command.waitFor() == 0) content else ""
}.getOrDefault("")

fun noteGroup(title: String): String? = when {
    title.matches(Regex("(?i)^(feat|add|introduce|support|improve)\\b.*")) -> "Features"
    title.matches(Regex("(?i)^(fix|correct|resolve|prevent)\\b.*")) -> "Fixes"
    title.matches(Regex("(?i)^(perf|optimize|speed up|reduce)\\b.*")) -> "Performance"
    title.matches(Regex("(?i)^(compat|update|upgrade|migrate)\\b.*")) -> "Compatibility"
    else -> null
}

fun previousReleaseTag(): String =
    commitOutput("describe", "--tags", "--first-parent", "--match", "v[0-9]*", "--abbrev=0", "HEAD^")

fun unreleasedChanges(changelog: String): String =
    changelog.substringAfter("## Unreleased", "").substringBefore("\n## ").trim()

fun mergedPullRequestNotes(previous: String): String {
    if (previous.isEmpty()) return ""
    val commits = commitOutput("log", "--first-parent", "--format=%s%n%b%x00", "$previous..HEAD")
    val entries = commits.split('\u0000').mapNotNull { commit ->
        val lines = commit.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val subject = lines.firstOrNull() ?: return@mapNotNull null
        when {
            subject.startsWith("Merge pull request #") -> lines.getOrNull(1)
            Regex(".* \\(#\\d+\\)$").matches(subject) -> subject.substringBeforeLast(" (#")
            else -> null
        }?.takeUnless { it.contains(Regex("(?i)^(test|ci|chore|build|docs|refactor)\\b")) }
    }.distinct()
    return entries.mapNotNull { title -> noteGroup(title)?.let { it to title } }
        .groupBy({ it.first }, { it.second })
        .entries.joinToString("\n\n") { (group, titles) ->
            "### $group\n\n" + titles.joinToString("\n") { "- $it" }
        }
}

val generateReleaseNotes = tasks.register("generateReleaseNotes") {
    inputs.file(changelog)
    inputs.property("head", providers.provider { commitOutput("rev-parse", "HEAD") })
    inputs.property("previousTag", providers.provider { previousReleaseTag() })
    outputs.dir(releaseAssets)
    doLast {
        val text = changelog.asFile.readText()
        val previous = previousReleaseTag()
        val unreleased = unreleasedChanges(text)
        val previousUnreleased = unreleasedChanges(commitOutput("show", "$previous:CHANGELOG.md"))
        val latest = unreleased.takeIf { entry ->
            entry != previousUnreleased && entry.lineSequence().any { it.startsWith("- ") }
        } ?: mergedPullRequestNotes(previous).ifBlank { "See the release history for earlier changes." }
        val output = releaseAssets.get().asFile.apply { mkdirs() }
        output.resolve("whats-new.md").writeText("$latest\n")
        output.resolve("changelog.md").writeText(text)
    }
}


android {
    namespace = "com.phonetts.app"
    compileSdk = sdkApi

    defaultConfig {
        applicationId = "com.phonetts"
        buildConfigField("String", "MEDIAPIPE_AUDIO_VERSION", "\"${libs.versions.mediapipe.tasks.audio.get()}\"")
        minSdk = 24
        targetSdk = sdkApi
        versionCode = autoVersionCode
        versionName = autoVersionName

        // Ship only the ABIs real target devices use (the Galaxy A16 is arm64-v8a) - keeps the
        // APK from carrying ONNX Runtime's x86 native libs that no phone needs.
        ndk {
            abiFilters += if (buildVoXtream3) listOf("arm64-v8a") else listOf("arm64-v8a", "armeabi-v7a")
        }

        // Native JNI bridges (docs/espeak-ng-integration.md, docs/COSYVOICE2.md). Only configured
        // when at least one is opted in (NDK + CMake present); each CMake half then links whether or
        // not its source tree has been fetched (see the stub guards in the CMakeLists files). A
        // per-bridge define tells the top CMakeLists which half(s) to build.
        if (buildNative) {
            externalNativeBuild {
                cmake {
                    // c++_shared keeps one copy of the STL shared across native libs in the APK
                    // instead of statically duplicating it into each libphonetts_*.so.
                    arguments += "-DANDROID_STL=c++_shared"
                    if (buildVoXtream3) {
                        arguments += listOf("-DPHONETTS_BUILD_VOXTREAM3=ON", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
                    }
                    if (buildEspeak) arguments += "-DPHONETTS_BUILD_ESPEAK=ON"
                    if (buildCosyVoice) arguments += "-DPHONETTS_BUILD_COSYVOICE=ON"

                    // BUG FIX (found building against a real espeak-ng 1.52.0 checkout): without
                    // this, AGP asks CMake/ninja to build every target its "all" graph can reach,
                    // not just the JNI libs we link into the APK. espeak-ng's own subdirectory
                    // brings in the `espeak-ng` CLI binary, its unit tests, AND a `data ALL`
                    // custom target (cmake/data.cmake) that *executes* the just-cross-compiled
                    // arm64 `espeak-ng-bin` on the host to generate phoneme/dict data -- which
                    // fails outright on an x86_64 build host (can't run an ARM binary). None of
                    // that is needed: the phoneme DATA this app uses is produced separately, on a
                    // host-native build (docs/espeak-ng-integration.md step 2), and shipped as an
                    // asset, not linked into the APK. Restricting the target list to only the
                    // JNI .so's we actually package sidesteps the whole broken cross-build data
                    // step.
                    val nativeTargets = mutableListOf<String>()
                    if (buildVoXtream3) nativeTargets += "phonetts_voxtream3"
                    if (buildEspeak) nativeTargets += "phonetts_espeak"
                    if (buildCosyVoice) nativeTargets += "phonetts_cosyvoice"
                    targets(*nativeTargets.toTypedArray())
                }
            }
        }
    }

    ndkVersion = libs.versions.android.ndk.get()

    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/licenseNotices"))
    sourceSets.getByName("main").assets.srcDir(releaseAssets)

    buildFeatures {
        compose = true
        buildConfig = true // exposes BuildConfig.VERSION_NAME to the in-app update check
    }

    // Robolectric needs the merged app resources/manifest on the unit-test classpath (issue: :app
    // had zero tests - see app/src/test). Without isIncludeAndroidResources, Robolectric can't
    // resolve resource ids and every test touching a Composable that reads a resource fails.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            // Robolectric loads a full Android SDK image per test class and holds a lot of it live.
            // With the whole :app suite in one forked JVM the executor was dying outright ("finished
            // with non-zero exit value 10") rather than reporting a test failure - individual classes
            // passed, the batch did not. A bigger heap plus recycling the worker every N classes keeps
            // it stable; CI now runs this suite, so a flaky-by-exhaustion runner would block releases.
            all {
                it.maxHeapSize = "2g"
                // One JVM per test class. Two reasons, both observed here rather than theoretical:
                // Robolectric holds a full Android SDK image per class (batching them killed the
                // executor outright with "non-zero exit value 10"), and several classes call the
                // GLOBAL Dispatchers.setMain - when two of those share a JVM, one class's still-live
                // coroutine collides with the next class's setMain and throws "Dispatchers.Main is
                // used concurrently with setting it". That failure is order-dependent, so it shows up
                // as a flake that passes when the class is run alone - the worst kind to debug, and
                // exactly what CI must not start doing now that it runs this suite.
                it.forkEvery = 1
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            // Preserve legal notices from all contributing AARs, including MediaPipe's notices.
            merges += setOf("/META-INF/NOTICE*", "/META-INF/LICENSE*", "/META-INF/AL2.0", "/META-INF/LGPL2.1")
            excludes += setOf("/META-INF/*.kotlin_module", "/META-INF/DEPENDENCIES")
        }
    }

    signingConfigs {
        // Existing APK releases and local GitHub builds must keep the same certificate.
        create("githubDistribution") {
            storeFile = githubKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (signPlay) {
            create("playUpload") {
                storeFile = rootProject.file(checkNotNull(playSigning[0]))
                storePassword = playSigning[1]
                keyAlias = playSigning[2]
                keyPassword = playSigning[3]
            }
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("github") {
            dimension = "distribution"
            signingConfig = signingConfigs.getByName("githubDistribution")
            buildConfigField("boolean", "GITHUB_DISTRIBUTION", "true")
        }
        create("play") {
            dimension = "distribution"
            applicationId = playAppId ?: "com.phonetts.play"
            versionCode = playVersionCode
            if (signPlay) signingConfig = signingConfigs.getByName("playUpload")
            buildConfigField("boolean", "GITHUB_DISTRIBUTION", "false")
        }
    }

    buildTypes {
        release {
            // Keep the current R8 behavior until engine discovery is tested with shrinking.
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Entry point for the native JNI bridge builds (see the defaultConfig block above and
    // src/main/cpp/CMakeLists.txt). version pins the CMake release Gradle downloads via the SDK
    // manager. Wired when either native bridge is opted in, so builds without the NDK still assemble.
    if (buildNative) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }
}

val licenseNotices = tasks.register<Sync>("collectLicenseNotices") {
    from(rootProject.file("LICENSE")) {
        rename { "PhoneTTS.txt" }
    }
    if (buildEspeak) {
        from("src/main/cpp/espeak-ng") {
            include("COPYING*")
            rename { "espeak-ng-$it.txt" }
        }
        from("src/main/cpp/espeak-ng/build-native/_deps/sonic-git-src/LICENSE") {
            rename { "sonic-LICENSE.txt" }
        }
    }
    if (buildVoXtream3) from(rootProject.file("engines/voxtream3/LICENSE-VOXTREAM"))
    if (buildNative) {
        from(androidComponents.sdkComponents.ndkDirectory.map { it.file("NOTICE") }) {
            rename { "Android-NDK-NOTICE.txt" }
        }
    }
    into(layout.buildDirectory.dir("generated/licenseNotices/licenses"))
}

tasks.named("preBuild").configure { dependsOn(generateReleaseNotes, licenseNotices) }

androidComponents {
    onVariants(selector().withFlavor("distribution" to "github").withBuildType("debug")) { variant ->
        checkNotNull(variant.signingConfig).setConfig(android.signingConfigs.getByName("githubDistribution"))
    }
}

dependencies {
    implementation(project(":core"))

    // The built-in engines. Present on the classpath = discovered by ServiceLoader at startup.
    // This block names NO engine: it wires up every :engines:* module settings.gradle.kts found on
    // disk, so a new engines/<name>/ directory ships in the APK with zero edits here.
    //
    // It used to be a hand-written list, and the list was already wrong - neutts, outetts,
    // pockettts and supertonic existed as modules but were missing from it, so ServiceLoader never
    // saw them and four engines silently were not in the app at all. Deriving the list is what
    // makes rule 5 ("adding a model = registering it") actually true instead of aspirational.
    rootProject.subprojects
        .map { it.path }
        .filter { it.startsWith(":engines:") && it != ":engines:common" } // common is plumbing, not an engine
        .sorted()
        .forEach { path -> runtimeOnly(project(path)) }

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json) // HfCatalog exposes a kotlinx.serialization Json default
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.documentfile) // Storage Access Framework tree access for sideloading
    // MediaSessionCompat + AudioFocusRequestCompat/MediaStyle notifications for background
    // playback + lock-screen controls (PlaybackService); androidx.media3 isn't on the classpath
    // yet, so this lighter media-compat artifact is the pick per the ticket's guidance.
    implementation(libs.androidx.media)
    implementation(libs.pdfbox.android) // PDF text extraction (the one file type that needs a library)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    // Vector icons (Material Symbols) so the UI uses real icons + content descriptions instead of
    // text/emoji glyphs (issue #123: no icon set, emoji transport). R8 strips unused icons in release.
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    // ONNX Runtime for the Tier-A/B engines (a second, LLM-style runtime is added for CosyVoice2).
    implementation(libs.onnxruntime.android)
    implementation(libs.mediapipe.tasks.audio)
    implementation(libs.executorch.android) // ExecuTorch .pte runtime - ships in the main APK (BSD-3, ~7 MB, no NDK)
    // LiteRT / TensorFlow-Lite (.tflite) runtime (issue #109) - ships in the main APK via its Maven
    // AAR, JNI-backed so it only runs on-device (like the two runtimes above). We use the classic Java
    // Interpreter API artifact: the newer com.google.ai.edge.litert Kotlin API is compiled with Kotlin
    // metadata newer than this project's compiler (2.0.21) can read. Not in the version catalog yet.
    implementation("org.tensorflow:tensorflow-lite:2.17.0")

    // --- :app unit tests (app/src/test) - Robolectric + Compose UI testing on plain JVM, no ---
    // --- emulator. This module previously had NO test source set at all (the highest-priority ---
    // --- gap: see app/src/test/kotlin/com/phonetts/app for what's now covered). ---
    testImplementation(testFixtures(project(":core")))
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
