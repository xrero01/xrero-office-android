plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose) // Kotlin itself is built into AGP 9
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
        // instrumented tests: app/src/androidTest, run on CI emulators (.github/workflows/webview-gate.yml)
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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

// Debug APKs (installed with adb, no Play delivery) carry the same assets/web folder directly, so the AssetManager
// paths are identical in both cases. The folder is filled by scripts/assemble_web.sh (CI) and is empty otherwise.
androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.sources.assets?.addStaticSourceDirectory(
            rootProject.layout.projectDirectory.dir("editors/src/main/assets").asFile.absolutePath
        )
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
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    // WebView gate device tests (app/src/androidTest/.../webview): ActivityScenario + Compose test on the emulators
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
