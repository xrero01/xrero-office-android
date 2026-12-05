// Scan to PDF (plan M7; iOS App/ScanToPDF.swift). Its own module so the scanner choice stays one build flag:
//
//   default                    no scanner, no ML Kit in the app, nothing added to Data safety, no Scan entry
//   -Pxr.scan.mlkit=true       Google's ML Kit document scanner (Google Play services) - owner decision first,
//                              see docs/scan/DATA-SAFETY-SCAN.md
plugins {
    id("com.android.library") // same AGP as :app (declared in the root build); Kotlin is built into AGP 9
    alias(libs.plugins.kotlin.compose)
}

val scanMlKit = providers.gradleProperty("xr.scan.mlkit").orNull?.trim()?.toBoolean() == true

android {
    namespace = "com.xrero.office.scan"
    compileSdk = 36
    resourcePrefix = "xr_scan_"

    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // exactly one ScanBuild: the ML Kit engine, or "no scanner"
    sourceSets.getByName("main").kotlin.directories.add(if (scanMlKit) "src/scanMlkit/java" else "src/scanOff/java")
    // with ML Kit: the manifest that removes ML Kit's start-at-launch provider (ML Kit starts with the first scan)
    if (scanMlKit) sourceSets.getByName("main").manifest.srcFile("src/scanMlkit/AndroidManifest.xml")

    lint {
        abortOnError = true
    }
}

// JVM tests keep their PDFs for the CI's independent check (qpdf --check)
tasks.withType<Test>().configureEach {
    systemProperty("xr.scan.samples", layout.buildDirectory.dir("scan-samples").get().asFile.absolutePath)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)

    if (scanMlKit) {
        // https://developers.google.com/ml-kit/vision/doc-scanner/android - newest release (maven.google.com, 5 Dec 2026)
        implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    }

    testImplementation(libs.junit)
    testImplementation("org.apache.pdfbox:pdfbox:3.0.3") // reads the PDFs back in JVM tests only (Apache-2.0)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.compose.ui:ui-test-manifest") // the ComponentActivity the tests run in
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
}
