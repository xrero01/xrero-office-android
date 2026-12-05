package com.xrero.office

import android.app.Application
import com.xrero.office.files.AccountGate
import com.xrero.office.files.XreroFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The app process: the files layer gets the account wall as its gate (XreroFiles holds every Open with / Share
 * request until an account is signed in, then hands it to the editor launcher Home attaches - iOS DocumentOpener).
 * A sign-out drops whatever still waits (nothing a previous user asked for opens for the next one).
 */
class XreroApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        val account = MainActivity.services(this).account
        XreroFiles.install(this, object : AccountGate {
            override val signedIn: StateFlow<Boolean> = account.signedIn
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
