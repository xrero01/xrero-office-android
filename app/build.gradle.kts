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
        // instrumented tests in app/src/androidTest: engine (M1, .github/workflows/engine.yml), ime (ime.yml) and
        // UI (M2/M3, .github/workflows/ui.yml), run on CI emulators
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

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
            // docs/play/UPLOAD-TODAY-AR.md). No key or password ever reaches this repo or CI.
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
        // CI ONLY, never uploaded: the release build exactly (R8 full mode, resource shrinking, the same keep rules,
        // not debuggable) with the test session compiled IN, so an emulator can get past the account wall and open
        // the editor through the R8-processed bridge (release.yml "smoke"). Its own application id (.ci) installs next
        // to the real app and can never replace it; AGP signs its bundle with the debug key (release.yml re-signs the
        // smoke APK with a throw-away key). src/ciRelease/ holds the test
        // session (same code as src/debug/) and the CI smoke entry. The Play bundle stays :app:bundleRelease, and the
        // G-testsession gate stays on that bundle.
        create("ciRelease") {
            initWith(getByName("release"))
            applicationIdSuffix = ".ci"
            versionNameSuffix = "-ci"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "TEST_SESSION_ENABLED", "true")
            matchingFallbacks += listOf("release")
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
// identical to the install-time asset pack of a Play install. The folder is filled by scripts/assemble_web.sh (CI) and
// is empty otherwise. DRY-RUN GLUE (feat/release + feat/perf):
//  - debug: in base unless -Pxrero.noDebugWebAssets=true (feat/release: a debug BUNDLE must not hold it in base and
//    in the editors pack - bundletool rejects one asset in two modules, release.yml run 47569344575)
//  - nonMinifiedRelease, benchmarkRelease (feat/perf): in base, their editor measurements need the editors
//  - release, ciRelease (feat/release) and every other type: the "editors" pack only
val debugWebAssetsInBase: Boolean =
    providers.gradleProperty("xrero.noDebugWebAssets").orNull.let { it == null || it.trim() == "false" }
androidComponents {
    onVariants(selector().all()) { variant ->
        val inBase = when (variant.buildType) {
            "debug" -> debugWebAssetsInBase
            "nonMinifiedRelease", "benchmarkRelease" -> true
            else -> false
        }
        if (inBase) {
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
    implementation(project(":files")) // open-in, Xrero Office folder provider, Recent, SAF save, share (feat/files)
    implementation(project(":scan")) // Scan to PDF (no scanner unless built with -Pxr.scan.mlkit=true)
    implementation(project(":editor-chrome")) // DRY-RUN GLUE: EngineEditorBridge compile proof (not wired yet)
    // the native screens and the design system (M2 + M3): account wall, Home, templates, Settings, About
    implementation(project(":ui"))
    // installs the baseline profile on non-Play installs (adb, CI); Play installs apply it from the bundle
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":benchmark"))
    // the stub editor's back arrow (version from the Compose BOM)
    implementation("androidx.compose.material:material-icons-core")
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    // instrumented tests: engine spike (M1; the test keyboard ScriptIme uses framework APIs only), ime, and the UI
    // (M2/M3: the account wall and Home on real emulators, Compose test + AndroidJUnitRunner)
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
