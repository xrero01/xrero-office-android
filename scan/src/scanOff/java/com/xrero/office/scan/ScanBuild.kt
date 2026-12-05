package com.xrero.office.scan

/**
 * Default build (`xr.scan.mlkit` unset or false): no document scanner and no ML Kit library in the app, so nothing
 * is added to the Play Data safety form. Home shows no Scan entry. See docs/scan/DATA-SAFETY-SCAN.md.
 */
internal object ScanBuild {
    const val ML_KIT = false

    fun engine(): ScanEngine = NoScanEngine
}
