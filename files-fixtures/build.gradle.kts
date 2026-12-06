// Test-only app "com.xrero.office.fixtures": ANOTHER app on the emulator that hands documents to Xrero Office the way
// WhatsApp, Gmail or a file manager does (VIEW / EDIT / SEND / SEND_MULTIPLE with read, write and persistable grants
// on its own content provider). Never part of the product: settings.gradle.kts includes it only with
// -PxrFilesFixtures=true (the feat/files CI), so the app's builds, lint and bundle never see it.
plugins {
    id("com.android.application")
}

android {
    namespace = "com.xrero.office.fixtures"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.xrero.office.fixtures"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
