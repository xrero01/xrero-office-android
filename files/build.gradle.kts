// Files layer (feat/files): open-in queue behind the account wall, copy-on-first-edit, the "Xrero Office"
// DocumentsProvider with thumbnails, Recent with persisted URI permissions, SAF Save As / Export, share sheet out.
// An Android library merged into :app (manifest entries, resources and code). No permissions are added.
plugins {
    id("com.android.library") // the same AGP as :app (root build.gradle.kts); Kotlin is built into AGP 9
}

android {
    namespace = "com.xrero.office.files"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    testOptions {
        targetSdk = 36 // the instrumented-test APK behaves like the app (package visibility, grants)
    }

    lint {
        targetSdk = 36
        abortOnError = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)                                         // FileProvider, IntentCompat
    implementation("androidx.activity:activity:${libs.versions.activityCompose.get()}") // ActivityResultContract
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")          // StateFlow, Dispatchers.Main
    testImplementation(libs.junit)
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0") // the real system picker
}
