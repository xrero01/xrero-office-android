package com.xrero.office.editor

import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

/**
 * The editor activity's own background work (file facts, share intents, copy-on-first-edit) and the main-thread
 * answers to it, safe after the activity is gone.
 *
 * Why: a save runs on the ENGINE's IO thread and may end after the activity was destroyed (Back after a slow save,
 * Home then a swipe away from Recents while the ON_STOP save writes). Its answer posts to the main thread, which used
 * to start more work on the activity's executor - already shut down in onDestroy, so the default AbortPolicy threw
 * RejectedExecutionException on the main thread and the app crashed (counted in Android vitals). Here, work asked for
 * after [close] is skipped (logged), and a main-thread answer runs only while the activity is [alive].
 *
 * [post] puts a block on the main thread ([android.os.Handler.post] in the app; direct in unit tests).
 */
class ActivityWork(
    private val io: ExecutorService,
    private val post: (Runnable) -> Unit,
    private val alive: () -> Boolean,
    private val log: (String) -> Unit = {},
) {
    @Volatile
    private var closed = false

    /** Runs [block] on the IO thread; false (and nothing runs) once [close]d. Never throws. */
    fun io(what: String, block: () -> Unit): Boolean {
        if (closed || io.isShutdown) {
            log("$what: skipped, the editor has closed")
            return false
        }
        return try {
            io.execute(block)
            true
        } catch (e: RejectedExecutionException) {
            log("$what: skipped, the editor has closed")
            false
        }
    }

    /** Runs [block] on the main thread, if the activity is still alive then. */
    fun ui(what: String, block: () -> Unit) {
        post(Runnable { if (alive()) block() else log("$what: skipped, the editor has closed") })
    }

    /** onDestroy: work already queued still runs (closing a session); nothing new is accepted. */
    fun close() {
        closed = true
        io.shutdown()
    }
}
