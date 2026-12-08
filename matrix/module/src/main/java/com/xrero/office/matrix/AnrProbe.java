package com.xrero.office.matrix;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

/**
 * TEST ONLY - a scripted "isn't responding" dialog of ANOTHER app (matrix run with -e anr <editors>, see
 * MatrixCellTest.scriptedAnr): this receiver runs in the matrix test package's own process
 * (com.xrero.office.matrix:anrprobe, label "Matrix ANR probe", AndroidManifest.xml) and blocks its main thread past
 * the 10 s limit of a foreground broadcast. With `settings put secure anr_show_background 1` the system then shows
 * "Matrix ANR probe isn't responding" over the app, as the launcher's dialog did on api34-tablet (run of main 47fad63),
 * so the harness's dismiss / INFRA path runs on a real device on demand. Not part of the app.
 *
 * JAVA, NOT KOTLIN (matrix/test_module.py checks it): in its own process only the test APK's classes are on the class
 * path, and the test APK has no Kotlin standard library (the app under test provides it to the instrumentation, which
 * runs in the app's process). The Kotlin version died in onReceive with NoClassDefFoundError
 * kotlin/jvm/internal/Intrinsics before it could block, so no dialog came up (matrix run 47928705571, api34-phone).
 */
public final class AnrProbe extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        long ms = Math.max(1_000L, Math.min(120_000L, intent.getLongExtra("ms", 90_000L)));
        Log.i("XrMatrix", "ANR probe: blocking the main thread for " + ms + " ms");
        SystemClock.sleep(ms);
    }
}
