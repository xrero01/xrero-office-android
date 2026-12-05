// Device + keyboard matrix (branch test/matrix, docs: matrix/README.md).
// A TEST-ONLY module that targets :app. It is NOT part of the app's own tree: CI copies it into the checkout of the app
// under test as :xr-matrix (matrix/apply-overlay.sh) and builds it next to the debug APK. The app's build files, its
// androidTest sources and its version catalog are not changed.
//   build: ./gradlew :app:assembleDebug :xr-matrix:assembleDebug
//   run:   adb shell am instrument -w -e class com.xrero.office.matrix.MatrixCellTest \
//            com.xrero.office.matrix/androidx.test.runner.AndroidJUnitRunner        (matrix/run-device.sh does this)
// The instrumentation runs inside the app's own process (targetPackage com.xrero.office), so it can open the app's
// non-exported editor screen the way the app itself does, and it drives everything else (the account wall, Home,
// the system keyboard Gboard) with real touches through UiAutomator.
plugins {
    id("com.android.test") // same AGP as the app (the root build.gradle.kts puts it on the classpath)
}

android {
    namespace = "com.xrero.office.matrix"
    compileSdk = 36
    targetProjectPath = ":app"

    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The same pinned test libraries the app's :qa-tests module uses (each builds against compileSdk 36).
dependencies {
    implementation("junit:junit:4.13.2")
    implementation("androidx.test:runner:1.6.2")
    implementation("androidx.test.ext:junit:1.2.1")
    implementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
