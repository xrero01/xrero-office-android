package com.xrero.office.files

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast

/**
 * Receives documents from other apps: "Open with" (VIEW / EDIT) and "Share" (SEND / SEND_MULTIPLE) for the formats
 * of [OfficeFormats.openable]. It has no screen of its own.
 *
 * Grants that come with these intents belong to this activity and end when it finishes, so the access is kept first
 * ([XreroFiles.acceptIntent]: persisted, re-granted to the app or staged), off the main thread, and only then does it
 * finish. The request then waits behind the account wall ([AccountGate]) and the app's main screen is brought forward;
 * the editor opens once the user is signed in.
 */
class IncomingFileActivity : Activity() {
    @Volatile
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null && savedInstanceState.getBoolean(STATE_STARTED)) {
            finish()
            return
        }
        started = true
        val received = intent ?: Intent()
        Thread({
            val n = try {
                XreroFiles.acceptIntent(applicationContext, received)
            } catch (e: Exception) {
                Log.e(TAG, "open-in failed: $e")
                0
            }
            runOnUiThread { done(n) }
        }, "xr-open-in").start()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_STARTED, started)
    }

    private fun done(accepted: Int) {
        lastAccepted = accepted
        if (accepted == 0) {
            Toast.makeText(applicationContext, R.string.files_cannot_open, Toast.LENGTH_LONG).show()
        } else {
            bringAppForward()
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    /** The app's main screen (Home or the wall), in its own task, as a tap on the launcher icon would show it. */
    private fun bringAppForward() {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            startActivity(launch)
        } catch (e: Exception) {
            Log.w(TAG, "could not bring the app forward: $e")
        }
    }

    companion object {
        private const val TAG = "XR files"
        private const val STATE_STARTED = "xr.files.started"

        /** How many files the last hand-over accepted (-1: none yet). For tests and diagnostics only. */
        @Volatile
        @JvmStatic
        var lastAccepted: Int = -1
            internal set
    }
}
