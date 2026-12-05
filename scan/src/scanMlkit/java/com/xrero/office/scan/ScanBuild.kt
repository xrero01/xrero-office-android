package com.xrero.office.scan

/**
 * Build made with `-Pxr.scan.mlkit=true`: Google's ML Kit document scanner (Google Play services) is in the app.
 * Owner decision first: it brings ML Kit's diagnostics logging into the app. See docs/scan/DATA-SAFETY-SCAN.md.
 */
internal object ScanBuild {
    const val ML_KIT = true

    fun engine(): ScanEngine = MlKitScanEngine
}
