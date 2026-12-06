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
        // instrumented tests (app/src/androidTest): engine (M1) and UI (M2/M3), run on CI emulators by build.yml on
        // main (and by engine.yml / ui.yml on their feature branches)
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
            // the test session is compiled out: src/release/ holds the no-op TestSession
            buildConfigField("boolean", "TEST_SESSION_ENABLED", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // CI ONLY, never uploaded or shipped: the release build (R8 code + resource shrinking, the editors asset pack
        // in the bundle) signed with the debug key and WITH the test session (src/ciRelease/), so the instrumented
        // engine tests can run on what R8 makes of the app (build.yml: bundletool --local-testing on an emulator).
        // The shipped release keeps the no-op session (src/release/; gate G-testsession checks its dex).
        create("ciRelease") {
            initWith(getByName("release"))
            buildConfigField("boolean", "TEST_SESSION_ENABLED", "true")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            // the classes and members the instrumented tests call (R8 would remove what only the tests use)
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro", "proguard-ci.pro")
            // its test APK goes through R8 as well: missing compile-only annotations, the tests kept whole
            testProguardFiles("proguard-ci-test.pro")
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
    // the native screens and the design system (M2 + M3): account wall, Home, templates, Settings, About
    implementation(project(":ui"))
    // the native editor chrome around the engine's page (M4): top bar, ⋮ menu, Aa sheet, the kind's bars
    implementation(project(":editor-chrome"))
    implementation(project(":files")) // open-in, Xrero Office folder provider, Recent, SAF save, share (feat/files)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    // instrumented tests: the engine spike (M1; ActivityScenario + AndroidJUnitRunner, the test keyboard ScriptIme uses
    // framework APIs only) and the account wall / Home on real emulators (M2/M3, Compose test)
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
