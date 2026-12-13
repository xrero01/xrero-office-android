import java.io.StringReader
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose) // Kotlin itself is built into AGP 9
    // Baseline Profile (plan M6, docs/perf/PERF.md): adds the nonMinifiedRelease (profile generation) and
    // benchmarkRelease (Macrobenchmark) build types and packs src/release/generated/baselineProfiles into release builds
    alias(libs.plugins.baselineprofile)
}

// App version: ONE place = version.properties at the repo root (also read by .github/workflows/release.yml).
// A CI release run may raise versionCode for one build with -Pxrero.versionCode=<n> (release.yml refuses to lower it).
val xrVersion = Properties().apply {
    load(StringReader(providers.fileContents(rootProject.layout.projectDirectory.file("version.properties")).asText.get()))
}
val xrVersionName: String = xrVersion.getProperty("versionName").trim()
val xrVersionCode: Int =
    (providers.gradleProperty("xrero.versionCode").orNull ?: xrVersion.getProperty("versionCode")).trim().toInt()

android {
    namespace = "com.xrero.office"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.xrero.office" // fixed forever after the first Play upload (plan section 4)
        minSdk = 29                         // Android 10
        targetSdk = 36
        // plan section 1: versionName = the engine family; versionCode scheme 2100001, 2100002, ...
        // (values: version.properties, see the top of this file)
        versionCode = xrVersionCode
        versionName = xrVersionName
        // instrumented tests (app/src/androidTest): engine (M1), UI (M2/M3) and the WebView gate, run on CI emulators by
        // build.yml on main (and by engine.yml / ui.yml / webview-gate.yml on demand)
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // the build type the instrumented tests run against: debug, or ciRelease (-Pxr.testBuildType=ciRelease, build.yml)
    testBuildType = providers.gradleProperty("xr.testBuildType").getOrElse("debug")

    buildTypes {
        debug {
            // the CI test session (past the account wall without any xrero.com account): debug builds only
            buildConfigField("boolean", "TEST_SESSION_ENABLED", "true")
        }
        release {
            isMinifyEnabled = true   // R8 (full mode = AGP default)
            isShrinkResources = true
            isDebuggable = false
            // UNSIGNED on purpose: the owner signs the .aab on his PC with his upload key (scripts/android/sign-aab.ps1,
            // docs/play/OWNER-STEPS-AR.md). No key or password ever reaches this repo or CI.
            signingConfig = null
            // the test session is compiled out: src/release/ holds the no-op TestSession; release.yml's G-testsession
            // gate fails the run if the marker string is in the release dex
            buildConfigField("boolean", "TEST_SESSION_ENABLED", "false")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                "proguard-release.pro", // WebView bridge keep rules (release track)
            )
        }
        // CI ONLY, never uploaded or shipped: the release build (R8 full mode, resource shrinking, release's keep rules
        // PLUS proguard-ci.pro, not debuggable, the editors asset pack in the bundle) with the test session compiled IN
        // (src/ciRelease/: the same code as src/debug/, plus the CI smoke entry). One user:
        //  - build.yml "ciRelease": the instrumented engine tests run on what R8 makes of the app (-Pxr.testBuildType=
        //    ciRelease, bundletool --local-testing on an emulator, scripts/ci/ci-release-suite.sh).
        //  (release.yml's smoke used this build type until repair round 3; it now runs on ciSmoke below.)
        // Its own application id (.ci) installs next to the real app and can never replace it. The Play bundle stays
        // :app:bundleRelease (no-op session in src/release/; gate G-testsession checks its dex).
        create("ciRelease") {
            initWith(getByName("release"))
            applicationIdSuffix = ".ci"
            versionNameSuffix = "-ci"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "TEST_SESSION_ENABLED", "true")
            matchingFallbacks += listOf("release")
            // the classes and members the instrumented tests call (R8 would remove what only the tests use).
            // proguardFiles() ADDS to the list initWith(release) copied (release's three files stay first); the
            // check below makes sure, so ciRelease = release's keep rules + proguard-ci.pro's broad test keeps. Because
            // of those extra keeps ciRelease is NOT the shipped R8 output: the smoke of release.yml runs on ciSmoke.
            proguardFiles("proguard-ci.pro")
            // its test APK goes through R8 as well: missing compile-only annotations, the tests kept whole
            testProguardFiles("proguard-ci-test.pro")
        }
        // CI ONLY, never uploaded or shipped (repair round 3): release.yml's emulator smoke - past the account wall,
        // a blank document open in the editor through the R8-processed bridge - on R8 output made with EXACTLY the
        // release keep rules (no proguard-ci.pro: its kotlin.** / files.** / editor.chrome.** / EditorWarmup / WebViewGate
        // keeps would hide an R8 regression such as run 47650319965's dropped WebViewGate.INSTANCE). Test session and
        // the CI smoke entry from src/ciRelease (sourceSets below), application id .ci, the debug key. Gated: its
        // proguardFiles must equal release's (here) and its R8 configuration.txt must equal release's apart from the
        // manifest's own aapt keeps (scripts/release/r8_config_diff.py in release.yml).
        create("ciSmoke") {
            initWith(getByName("release"))
            applicationIdSuffix = ".ci"
            versionNameSuffix = "-ci"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "TEST_SESSION_ENABLED", "true")
            matchingFallbacks += listOf("release")
        }
        val releaseRules = getByName("release").proguardFiles.map { it.name }
        check(getByName("ciSmoke").proguardFiles.map { it.name } == releaseRules) {
            "ciSmoke must use exactly the release keep rules $releaseRules, not ${getByName("ciSmoke").proguardFiles.map { it.name }}"
        }
        val ciRules = getByName("ciRelease").proguardFiles.map { it.name }
        check(ciRules.take(releaseRules.size) == releaseRules) {
            "ciRelease must start with the release keep rules $releaseRules, not $ciRules"
        }
    }

    // ciSmoke has the same CI-only code and manifest as ciRelease (the test session + CiSmokeActivity)
    sourceSets {
        getByName("ciSmoke") {
            kotlin.srcDir("src/ciRelease/java")
            manifest.srcFile("src/ciRelease/AndroidManifest.xml")
        }
    }

    // Arabic and English strings stay in the base APK: the in-app language switch (per-app language, plan 9.6) must
    // never need a language split that Play did not install. Two languages: a few KB.
    bundle {
        language {
            enableSplit = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Release bundles carry the web editors in the install-time asset pack (../editors).
    assetPacks.add(":editors")

    // English + Arabic in the system's per-app language settings (Android 13+): res/xml locale list generated from
    // the resource folders (values, values-ar) and res/resources.properties (unqualifiedResLocale=en-US)
    androidResources {
        generateLocaleConfig = true
    }

    lint {
        abortOnError = true
    }
}

// The profile is generated on a CI emulator (.github/workflows/perf.yml, :benchmark BaselineProfileGenerator) and
// committed under src/release/generated/baselineProfiles; a normal build never starts a device.
baselineProfile {
    automaticGenerationDuringBuild = false
    saveInSrc = true
}

// APKs installed with adb (no Play delivery) carry the same assets/web folder directly, so the AssetManager paths are
// identical to the install-time asset pack of a Play install: debug, and the two Baseline Profile build types
// (nonMinifiedRelease, benchmarkRelease), whose editor measurements need the editors. Release bundles (release,
// ciRelease) keep them in the "editors" pack only. The folder is filled by scripts/assemble_web.sh (CI) and is empty
// otherwise.
// A debug BUNDLE must not get it in base as well: the editors pack already holds it, and bundletool rejects one asset
// in two modules ("Both modules 'base' and 'editors' contain asset entry", release.yml run 47569344575). Build a debug
// bundle with -Pxrero.noDebugWebAssets=true (release.yml, job controls).
val debugWebAssetsInBase: Boolean =
    providers.gradleProperty("xrero.noDebugWebAssets").orNull.let { it == null || it.trim() == "false" }
// an allow-list, not "everything but release": any other build type keeps the web folder in the pack only
val benchmarkWebAssetsInBase = setOf("nonMinifiedRelease", "benchmarkRelease")
androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        if (debugWebAssetsInBase) {
            variant.sources.assets?.addStaticSourceDirectory(
                rootProject.layout.projectDirectory.dir("editors/src/main/assets").asFile.absolutePath
            )
        }
    }
    onVariants(selector().all()) { variant ->
        if (variant.buildType in benchmarkWebAssetsInBase) {
            variant.sources.assets?.addStaticSourceDirectory(
                rootProject.layout.projectDirectory.dir("editors/src/main/assets").asFile.absolutePath
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.webkit)
    // installs the baseline profile on non-Play installs (adb, CI); Play installs apply it from the bundle
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":benchmark"))
    // the native screens and the design system (M2 + M3): account wall, Home, templates, Settings, About
    implementation(project(":ui"))
    // the native editor chrome around the engine's page (M4): top bar, ⋮ menu, Aa sheet, the kind's bars
    implementation(project(":editor-chrome"))
    implementation(project(":files")) // open-in, Xrero Office folder provider, Recent, SAF save, share (feat/files)
    implementation(project(":scan")) // Scan to PDF (no scanner unless built with -Pxr.scan.mlkit=true)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    // the real org.json for JVM tests of the bridge (android.jar only has stubs that throw)
    testImplementation("org.json:json:20240303")
    // instrumented tests: the engine spike (M1; ActivityScenario + AndroidJUnitRunner, the test keyboard ScriptIme uses
    // framework APIs only), the account wall / Home on real emulators (M2/M3, Compose test) and the WebView gate
    // device tests (app/src/androidTestDebug/.../webview: debug only, they drive the debug probe activity)
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
