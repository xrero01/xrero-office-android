// Control-matrix instrumented tests (docs/qa/CONTROL-MATRIX.md): a separate test module that targets :app, so the
// QA tests and their test-only libraries never touch the app module's build file.
//   build:  ./gradlew :qa-tests:assembleDebug
//   run:    ./gradlew :qa-tests:connectedDebugAndroidTest   (emulator / device attached)
//   report: python3 tools/qa/matrix_report.py --junit <profile>=qa-tests/build/outputs/androidTest-results/connected
// The generated tests live in src/main/java/com/xrero/office/qa/generated (tools/qa/gen_android_tests.py).
plugins {
    id("com.android.test") // same AGP as the app (root build.gradle.kts puts it on the classpath)
}

android {
    namespace = "com.xrero.office.qa"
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

// Test-only libraries, pinned here (not in the shared version catalog) to keep this module self-contained. Each is a
// release that builds against compileSdk 36.
dependencies {
    implementation(libs.junit)
    implementation(platform(libs.androidx.compose.bom))
    implementation("androidx.compose.ui:ui-test-junit4")
    implementation("androidx.test:runner:1.6.2")
    implementation("androidx.test:rules:1.6.1")
    implementation("androidx.test.ext:junit:1.2.1")
    implementation("androidx.test.uiautomator:uiautomator:2.3.0")
    implementation("androidx.test.espresso:espresso-core:3.6.1")
    implementation("androidx.test.espresso:espresso-web:3.6.1")
    implementation("androidx.test.espresso:espresso-intents:3.6.1")
}
