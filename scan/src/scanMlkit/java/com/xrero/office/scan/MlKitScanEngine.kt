package com.xrero.office.scan

import android.app.Activity
import android.util.Log
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import com.google.mlkit.common.sdkinternal.MlKitContext
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult

/**
 * Google's ML Kit document scanner: edge detection, perspective correction, several pages - the counterpart of
 * VisionKit's document camera on iOS. It runs in Google Play services, so the app needs no camera permission.
 *
 * Options keep iOS parity and nothing more: no import from the photo gallery (VisionKit has none), the basic
 * editing screen with filters (crop, rotate, reorder, colour filters) rather than the ML clean-up mode, and JPEG
 * pages only - the app makes the PDF itself, with the iOS name, page size and compression.
 *
 * ML Kit starts with the first scan, not with the app: this build's manifest removes ML Kit's MlKitInitProvider
 * (src/scanMlkit/AndroidManifest.xml), so [start] starts it.
 */
internal object MlKitScanEngine : ScanEngine {
    private const val TAG = "XrScan"

    override val available = true

    private val options: GmsDocumentScannerOptions = GmsDocumentScannerOptions.Builder()
        .setGalleryImportAllowed(false)
        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_BASE_WITH_FILTER)
        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
        .build()

    override fun start(activity: Activity, launch: (IntentSenderRequest) -> Unit, outcome: (ScanOutcome) -> Unit) {
        MlKitContext.initializeIfNeeded(activity.applicationContext)
        GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
            .addOnSuccessListener { sender ->
                try {
                    launch(IntentSenderRequest.Builder(sender).build())
                } catch (e: RuntimeException) {
                    Log.w(TAG, "scanner screen did not start", e)
                    outcome(ScanOutcome.Unavailable(e.toString()))
                }
            }
            .addOnFailureListener { e ->
                // no or outdated Google Play services, a device below ML Kit's minimum (1.7 GB RAM), module download
                Log.w(TAG, "scanner unavailable", e)
                outcome(ScanOutcome.Unavailable(e.toString()))
            }
    }

    override fun parse(result: ActivityResult): ScanOutcome {
        if (result.resultCode != Activity.RESULT_OK) return ScanOutcome.Cancelled
        val data = result.data ?: return ScanOutcome.Failed("the scanner returned no data")
        val scan = GmsDocumentScanningResult.fromActivityResultIntent(data)
            ?: return ScanOutcome.Failed("the scanner returned no result")
        val pages = scan.pages.orEmpty().map { it.imageUri }
        return if (pages.isEmpty()) ScanOutcome.Cancelled else ScanOutcome.Pages(pages)
    }
}
