package com.xrero.office.cismoke

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.webkit.WebView
import java.io.File

/**
 * CI RELEASE BUILDS ONLY (`src/ciRelease/`, com.xrero.office.ci, never uploaded): the emulator smoke's way into the
 * editor of the R8-shrunk release code (.github/workflows/release.yml "smoke", scripts/release/emulator_smoke_ci.sh).
 *
 *     adb shell am start -n com.xrero.office.ci/com.xrero.office.cismoke.CiSmokeActivity --es lang ar
 *
 * copies the packaged blank document (assets web/templates/<lang>/new.docx, from the install-time asset pack) into the
 * app's files, opens it in `com.xrero.office.editor.EditorActivity` by class name (the editor is not exported, so the
 * shell cannot start it; by name, so this file compiles before the editor exists) and logs ONE result line:
 *
 *     XR_CI_SMOKE editor-started <bytes>    the editor activity was started with the blank document
 *     XR_CI_SMOKE no-editor                 this build has no editor activity (the M0 placeholder app)
 *     XR_CI_SMOKE error <what>              anything else
 *
 * It also turns on WebView remote debugging for THIS build type, every time an activity resumes (the editor turns it
 * off for non-debug builds when it starts), so the smoke can ask the page itself, over DevTools, whether the document
 * is open (scripts/release/cdp_eval.py). Release and debug builds do not contain this class.
 */
class CiSmokeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val result = try {
            openBlank(intent.getStringExtra(EXTRA_LANG)?.takeIf { it == "ar" || it == "en" } ?: "ar")
        } catch (e: Exception) {
            "error ${e.javaClass.name}: ${e.message}"
        }
        Log.i(TAG, "XR_CI_SMOKE $result")
        finish()
    }

    private fun openBlank(lang: String): String {
        if (!debuggingHooked) {
            application.registerActivityLifecycleCallbacks(DevToolsOn)
            debuggingHooked = true
        }
        WebView.setWebContentsDebuggingEnabled(true)
        val dir = File(filesDir, "ci-smoke").apply { mkdirs() }
        val doc = File(dir, "blank-$lang.docx")
        assets.open("web/templates/$lang/new.docx").use { input -> doc.outputStream().use { input.copyTo(it) } }
        val open = Intent().setClassName(packageName, EDITOR)
            .putExtra(EXTRA_FILE, doc.absolutePath)
            .putExtra(EXTRA_EDITOR_LANG, lang)
        return try {
            startActivity(open)
            "editor-started ${doc.length()}"
        } catch (e: ActivityNotFoundException) {
            "no-editor"
        }
    }

    /** WebView remote debugging on again whenever an activity of this process is created or resumed. */
    private object DevToolsOn : Application.ActivityLifecycleCallbacks {
        private fun on() = WebView.setWebContentsDebuggingEnabled(true)
        override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) = on()
        override fun onActivityResumed(activity: Activity) = on()
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    companion object {
        const val TAG = "XrCiSmoke"
        const val EXTRA_LANG = "lang"

        /** the editor (feat/engine, EditorActivity): its class name and intent extras, as strings on purpose */
        const val EDITOR = "com.xrero.office.editor.EditorActivity"
        const val EXTRA_FILE = "com.xrero.office.extra.FILE"
        const val EXTRA_EDITOR_LANG = "com.xrero.office.extra.LANG"

        private var debuggingHooked = false
    }
}
