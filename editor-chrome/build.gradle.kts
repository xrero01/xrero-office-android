// Native editor chrome (plan section 9.5 E, milestones M4 + M5): the Compose top bar, ⋮ menu, Aa format sheet,
// spreadsheet Sum capsule + formula keys, slides strip + Present, PDF Annotate / Fill & Sign bar, reading view,
// Find, Rename, Document info. A library of its own so it builds and tests without the engine: it talks to the
// editor only through the EditorBridge interface, which feat/engine implements (a fake drives the tests).
//
// Applied without versions: AGP (and its built-in Kotlin) is already on the build classpath from the root project.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.xrero.office.editor.chrome"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        consumerProguardFiles("consumer-rules.pro")
        // the device suite (src/androidTest): Google's Accessibility Test Framework on the CI emulator
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The fake bridge, the chrome harness, the accessibility checks and the state walk serve both the JVM tests
    // (src/test, Robolectric) and the device suite (src/androidTest); none of it is in the library or its AAR.
    // kotlin, not java: AGP 9's built-in Kotlin compiles a source set's kotlin directories (an extra java directory
    // alone left them out: CI run 47579731625)
    sourceSets {
        getByName("test").kotlin.srcDir("src/sharedTest/java")
        getByName("androidTest").kotlin.srcDir("src/sharedTest/java")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            // Robolectric reads the module's real resources (EN + AR strings) and draws with the native graphics
            isIncludeAndroidResources = true
        }
    }

    lint {
        abortOnError = true
    }
}

// Robolectric + Roborazzi (JVM): Compose UI tests with the fake bridge, the accessibility gate (AccessibilityGate.kt)
// and the EN / AR × light / dark × phone / tablet (+ font 130 / 200 %, 360 dp, landscape, foldable) screenshots. Screenshots are RECORDED to build/outputs/roborazzi (CI uploads them); baselines + verify
// come with the QA gate (feat/qa).
tasks.withType<Test>().configureEach {
    systemProperty("robolectric.graphicsMode", "NATIVE")
    systemProperty("roborazzi.test.record", "true")
    maxHeapSize = "3g"
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    // Material Symbols (Rounded) glyphs; version from the Compose BOM; R8 keeps only the ones used
    implementation("androidx.compose.material:material-icons-extended")

    testImplementation(libs.junit)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.81.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.81.0")

    // device suite: Compose UI test + Compose's enableAccessibilityChecks (Google's Accessibility Test Framework)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4-accessibility")
    androidTestImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
}
