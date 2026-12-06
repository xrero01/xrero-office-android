package com.xrero.office.scan

import android.app.Activity
import android.net.Uri
import android.util.Log
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The honest messages Scan can show (iOS: xr-scan-unavailable / xr-scan-failed alerts). */
enum class ScanAlert { Unavailable, Failed }

/**
 * Scan to PDF, start to finish: account wall -> scanner -> one PDF in the documents folder -> the PDF editor.
 * Create it with [rememberScanController]; Home shows it with [ScanHomeEntry] and [ScanAlerts]. A scan that is still
 * running when the account signs out is saved but neither opened nor reported ([AccountGate.session]).
 */
@Stable
class ScanController internal constructor(
    private val engine: ScanEngine,
    gate: AccountGate,
    editor: EditorLauncher,
    private val save: (pages: List<Uri>, prefix: String) -> File,
    private val discard: (pages: List<Uri>) -> Unit,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Where the controller's state, the editor and the alerts are touched, whatever dispatcher [scope] has. */
    private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    /** False when the build ships no scanner: then there is no Scan entry at all. */
    val available: Boolean get() = engine.available

    /** The alert to show, if any. */
    var alert: ScanAlert? by mutableStateOf(null)
        private set

    /** True while the scanned pages are being written to the PDF. */
    var saving: Boolean by mutableStateOf(false)
        private set

    // wired by rememberScanController on every composition (the activity can be re-created, callers may pass new
    // gate / editor objects each time without restarting a scan in progress)
    internal var gate: AccountGate = gate
    internal var editor: EditorLauncher = editor
    internal var activity: () -> Activity? = { null }
    internal var launchScanner: (IntentSenderRequest) -> Unit = {}
    internal var filePrefix: () -> String = { "Scan" }

    private var busy = false

    /** The account session the running scan started in ([AccountGate.session]). */
    private var startedIn = 0L

    /** Home's Scan entry and the Scan shortcut. Behind the account wall the scan waits until sign-in. */
    fun start() {
        if (!available || busy) return
        gate.runWhenSignedIn { begin() }
    }

    fun dismissAlert() {
        alert = null
    }

    private fun begin() {
        if (busy) return
        val host = activity()
        if (host == null || host.isFinishing || host.isDestroyed) {
            Log.w(TAG, "no activity to start the scanner from")
            return
        }
        busy = true
        startedIn = gate.session()
        try {
            engine.start(host, launch = { launchScanner(it) }, outcome = ::onOutcome)
        } catch (e: RuntimeException) {
            Log.w(TAG, "scanner did not start", e)
            onOutcome(ScanOutcome.Unavailable(e.toString()))
        }
    }

    /** The scanner screen's activity result. */
    internal fun onResult(result: ActivityResult) {
        val outcome = try {
            engine.parse(result)
        } catch (e: RuntimeException) {
            ScanOutcome.Failed(e.toString())
        }
        onOutcome(outcome)
    }

    internal fun onOutcome(outcome: ScanOutcome) {
        when (outcome) {
            ScanOutcome.Cancelled -> busy = false
            is ScanOutcome.Unavailable -> {
                Log.w(TAG, "scan unavailable: ${outcome.reason}")
                busy = false
                if (stillSignedInAsAtStart()) alert = ScanAlert.Unavailable
            }
            is ScanOutcome.Failed -> {
                Log.w(TAG, "scan failed: ${outcome.reason}")
                busy = false
                if (stillSignedInAsAtStart()) alert = ScanAlert.Failed
            }
            is ScanOutcome.Pages -> {
                if (outcome.uris.isEmpty()) {
                    busy = false
                    return
                }
                busy = true
                saving = true
                val prefix = filePrefix()
                scope.launch(main) {
                    val saved = runCatching { withContext(io) { save(outcome.uris, prefix) } }
                    withContext(io) { runCatching { discard(outcome.uris) } }
                    saving = false
                    busy = false
                    if (!stillSignedInAsAtStart()) {
                        // signed out while scanning: the PDF stays in the folder, nothing opens for the next person
                        val what = saved.fold({ "${it.name} saved" }, { "nothing saved" })
                        Log.i(TAG, "signed out during the scan: $what, not opened")
                        return@launch
                    }
                    saved.onSuccess { editor.openPdf(it) }
                        .onFailure {
                            Log.w(TAG, "scan save failed", it)
                            alert = ScanAlert.Failed
                        }
                }
            }
        }
    }

    private fun stillSignedInAsAtStart() = gate.session() == startedIn

    private companion object {
        const val TAG = "XrScan"
    }
}
