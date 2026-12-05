plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose) // Kotlin itself is built into AGP 9
    // Baseline Profile (plan M6, docs/perf/PERF.md): adds the nonMinifiedRelease (profile generation) and
    // benchmarkRelease (Macrobenchmark) build types and packs src/release/generated/baselineProfiles into release builds
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "com.xrero.office"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.xrero.office" // fixed forever after the first Play upload (plan section 4)
        minSdk = 29                         // Android 10
        targetSdk = 36
        // plan section 1: versionName = the engine family; versionCode scheme 2100001, 2100002, ...
        versionCode = 2100001
        versionName = "21.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
// (nonMinifiedRelease, benchmarkRelease), whose editor measurements need the editors. Release bundles keep them in the
// "editors" pack only. The folder is filled by scripts/assemble_web.sh (CI) and is empty otherwise.
// An allow-list, not "everything but release": any other build type (feat/release adds ciRelease, whose bundle must
// not hold the web folder in base AND in the editors pack - bundletool rejects that) keeps it in the pack only.
val webAssetsInBase = setOf("debug", "nonMinifiedRelease", "benchmarkRelease")
androidComponents {
    onVariants(selector().all()) { variant ->
        if (variant.buildType in webAssetsInBase) {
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
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
}
