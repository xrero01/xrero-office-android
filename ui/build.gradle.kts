// The design system and the native screens (plan sections 8 + 9, milestones M2 and M3): Material 3 tokens (colour,
// type with the extra Arabic line height, shape, spacing), the account wall + account sheet + delete-account dialog,
// Home, the template gallery, Settings and About & Licences, EN + AR with full right-to-left mirroring.
//
// A library of its own so it builds and tests without the engine. Home opens documents only through EditorLauncher
// (the Integrate step wires it to feat/engine); the account talks to https://xrero.com/office/api/* exactly as the
// iOS app's XreroAccount.swift does.
//
// Applied without versions: AGP (and its built-in Kotlin) is already on the build classpath from the root project.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.xrero.office.ui"
    compileSdk = 36
    resourcePrefix = "xr_"

    defaultConfig {
        minSdk = 29
        consumerProguardFiles("consumer-rules.pro")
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
            // Robolectric reads the module's real resources (EN + AR strings, drawables) and draws natively
            isIncludeAndroidResources = true
        }
    }

    lint {
        abortOnError = true
        // the screenshot recordings and the strings generator are checked by their own CI steps
        checkTestSources = false
    }
}

// The licence texts shown in About & Licences: the repo's licenses/ folder (AGPL-3.0, Apache-2.0, OFL-1.1, GPL-2.0,
// DejaVu) is added to the module's assets under its own names, so the app ships exactly the files in the repo.
androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addStaticSourceDirectory(rootProject.layout.projectDirectory.dir("licenses").asFile.absolutePath)
    }
}

// Robolectric + Roborazzi (JVM): Compose UI tests of the account wall, Home, templates, Settings and About, with the
// EN / AR x light / dark x phone / tablet screenshots. Recorded to build/outputs/roborazzi (CI uploads them).
tasks.withType<Test>().configureEach {
    systemProperty("robolectric.graphicsMode", "NATIVE")
    systemProperty("roborazzi.test.record", "true")
    // the repo root, so tests read web/templates/gallery.json and the blank templates the app ships
    systemProperty("xr.repo", rootProject.layout.projectDirectory.asFile.absolutePath)
    maxHeapSize = "3g"
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    // LifecycleResumeEffect (Home re-checks Recent on return from the editor); Compose UI already brings it in,
    // Gradle keeps the newer of the two versions
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    // Material Symbols (Rounded) glyphs; version from the Compose BOM; R8 keeps only the ones used
    implementation("androidx.compose.material:material-icons-extended")

    testImplementation(libs.junit)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.81.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.81.0")
}
