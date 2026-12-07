package com.xrero.office.matrix

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log

/**
 * TEST ONLY - a scripted "isn't responding" dialog of ANOTHER app (matrix run with -e anr <editors>, see
 * CellFlow.scriptedAnr): this receiver runs in the matrix test package's own process (com.xrero.office.matrix:anrprobe,
 * label "Matrix ANR probe", AndroidManifest.xml) and blocks its main thread past the 10 s limit of a foreground
 * broadcast. With `settings put secure anr_show_background 1` the system then shows "Matrix ANR probe isn't
 * responding" over the app, as the launcher's dialog did on api34-tablet (run of main 47fad63), so the harness's
 * dismiss / INFRA path runs on a real device on demand. Not part of the app.
 */
class AnrProbe : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ms = intent.getLongExtra("ms", 90_000L).coerceIn(1_000L, 120_000L)
        Log.i(TAG, "ANR probe: blocking the main thread for $ms ms")
        SystemClock.sleep(ms)
    }
}
