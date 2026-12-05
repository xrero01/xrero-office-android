package com.xrero.office.ime;

import android.app.Activity;

/**
 * DEBUG builds only (app/src/debug): an empty activity for the keyboard corpus replay. The instrumentation
 * (androidTest ImeInstrumentation / EditorHarness) puts its own views in it - the native control field above the
 * editor WebView - so the replay never depends on the app's launcher screen (account wall, Home, navigation).
 * It must live in the app (debug source set): the instrumentation runs in the app's process and can only start
 * activities declared in the app's manifest.
 */
public final class ImeHarnessActivity extends Activity {
}
