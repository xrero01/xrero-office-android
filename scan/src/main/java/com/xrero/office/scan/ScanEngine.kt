package com.xrero.office.scan

import android.app.Activity
import android.net.Uri
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest

/** What a scan produced. */
sealed interface ScanOutcome {
    /** The page images, in order (JPEG files or content URIs). */
    data class Pages(val uris: List<Uri>) : ScanOutcome

    /** The person closed the scanner without saving. Nothing to say. */
    data object Cancelled : ScanOutcome

    /** This device cannot scan (no Google Play services, an unsupported device, the scanner module unavailable). */
    data class Unavailable(val reason: String) : ScanOutcome

    /** The scanner started but failed. */
    data class Failed(val reason: String) : ScanOutcome
}

/**
 * The document scanner behind Scan to PDF. The shipped engine is chosen at build time (see [ScanFeature]); tests
 * inject a fake that hands back drawn pages through the same save-and-open path a real scan takes.
 */
interface ScanEngine {
    /** False when this build ships no scanner: Home then shows no Scan entry (never a dead button). */
    val available: Boolean

    /**
     * Starts a scan from [activity]. The engine either asks [launch] to show its scanner screen (the result comes
     * back through [parse]) or reports an [outcome] at once (unavailable, or a fake result).
     */
    fun start(activity: Activity, launch: (IntentSenderRequest) -> Unit, outcome: (ScanOutcome) -> Unit)

    /** Turns the scanner screen's activity result into an outcome. */
    fun parse(result: ActivityResult): ScanOutcome
}

/** The engine of a build without a scanner. */
internal object NoScanEngine : ScanEngine {
    override val available = false

    override fun start(activity: Activity, launch: (IntentSenderRequest) -> Unit, outcome: (ScanOutcome) -> Unit) =
        outcome(ScanOutcome.Unavailable("this build ships no document scanner"))

    override fun parse(result: ActivityResult): ScanOutcome = ScanOutcome.Cancelled
}

/** Which scanner this build ships. */
object ScanFeature {
    /** True when the build was made with `-Pxr.scan.mlkit=true` (Google's ML Kit document scanner). */
    val mlKitShipped: Boolean get() = ScanBuild.ML_KIT

    /** For tests only: an engine to use instead of the shipped one. */
    @Volatile
    var engineOverride: ScanEngine? = null

    fun engine(): ScanEngine = engineOverride ?: ScanBuild.engine()
}
