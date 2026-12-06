package com.xrero.office

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.xrero.office.home.FileKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The Home screen shortcuts (iOS 21.0.1 quick actions, plan S10): touch and hold the app icon for New document /
 * New spreadsheet / New presentation (res/xml/shortcuts.xml; Scan to PDF is not in this build). The chosen kind waits
 * here until Home is on screen with an account signed in - behind the wall it stays pending and runs right after the
 * sign-in, exactly as iOS QuickActionRouter. The newest choice replaces an older one that is still waiting.
 */
object ShortcutRouter {
    private const val TAG = "XrShortcut"
    private val _pending = MutableStateFlow<FileKind?>(null)

    /** The kind of the new file a shortcut asked for, until Home makes it. */
    val pending: StateFlow<FileKind?> = _pending

    /** [id] = the shortcut's kind ("word", "cell", "slide"); false for anything else. */
    fun receive(id: String?): Boolean {
        val kind = FileKind.byId(id)?.takeIf { it.creatable }
        if (kind == null) {
            Log.w(TAG, "unknown shortcut: $id")
            return false
        }
        Log.i(TAG, "shortcut new ${kind.id}")
        _pending.value = kind
        return true
    }

    /** Home takes [kind] to make it (once: false when it was taken or replaced meanwhile). */
    fun take(kind: FileKind): Boolean = _pending.compareAndSet(kind, null)
}

/**
 * The shortcuts' target (no screen of its own). A launcher starts a static shortcut with NEW_TASK + CLEAR_TASK; this
 * activity has a task of its own (taskAffinity ""), so that never clears the app's task - an open document is not
 * thrown away. It hands the kind to [ShortcutRouter], brings the app forward as a tap on its icon does (Home, the
 * wall, or the open editor, which saves and closes for the new file) and finishes.
 */
class ShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            ShortcutRouter.receive(intent?.getStringExtra(EXTRA_KIND))
            packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                try {
                    startActivity(launch)
                } catch (e: Exception) {
                    Log.w("XrShortcut", "could not bring the app forward: $e")
                }
            }
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        /** the kind of the new file: "word" | "cell" | "slide" (FileKind.id) */
        const val EXTRA_KIND = "com.xrero.office.extra.SHORTCUT_KIND"
    }
}
