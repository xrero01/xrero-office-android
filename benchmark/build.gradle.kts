// :benchmark - performance tests of :app (plan M6, docs/perf/PERF.md). A test-only module: its APK instruments
// itself and drives the installed app from outside, like a user (Macrobenchmark), on a release-like build of the app
// (benchmarkRelease: R8, not debuggable, profileable). Also the Baseline Profile generator (nonMinifiedRelease).
// Never part of a release bundle; nothing here ships.
plugins {
    alias(libs.plugins.android.test) // Kotlin itself is built into AGP 9
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "com.xrero.office.benchmark"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    targetProjectPath = ":app"
}

// The CI emulator is attached with adb (reactivecircus/android-emulator-runner): no Gradle managed device.
baselineProfile {
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}
