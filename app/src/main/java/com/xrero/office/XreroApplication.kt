package com.xrero.office

import android.app.Application
import com.xrero.office.files.AccountGate
import com.xrero.office.files.XreroDocuments
import com.xrero.office.files.XreroFiles
import com.xrero.office.scan.DocumentsSink
import com.xrero.office.scan.ScanStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * The app process: the files layer gets the account wall as its gate (XreroFiles holds every Open with / Share
 * request until an account is signed in, then hands it to the editor launcher Home attaches - iOS DocumentOpener).
 * A sign-out drops whatever still waits (nothing a previous user asked for opens for the next one), and that covers a
 * scanned PDF still waiting for Home as well.
 */
class XreroApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        val account = MainActivity.services(this).account
        XreroFiles.install(this, object : AccountGate {
            override val signedIn: StateFlow<Boolean> = account.signedIn
        })
        // Scan to PDF saves into the files layer's "Xrero Office" folder, with its naming rule and change notice
        // (docs/scan/DATA-SAFETY-SCAN.md section 4). Only a build made with -Pxr.scan.mlkit=true has a scanner at all.
        val app = this
        ScanStorage.install(object : DocumentsSink {
            override fun root(): File = XreroDocuments.root(app)
            override fun freeFile(name: String): File = XreroDocuments.freeFile(app, name)
            override fun changed(file: File) = XreroDocuments.notifyChanged(app)
        })
        scope.launch {
            var was = account.signedIn.value
            account.signedIn.collect { now ->
                if (was && !now) XreroFiles.clearHeld()
                was = now
            }
        }
    }
}
