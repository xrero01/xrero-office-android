package com.xrero.office.scan

import kotlinx.coroutines.flow.Flow

/**
 * Scan's side of the account wall, driven by the app's one signed-in flag (feat/files `AccountGate.signedIn`), so
 * Scan keeps no account state of its own:
 *
 * - signed in: a scan starts at once;
 * - signed out: the newest scan request waits and starts after the next sign-in (iOS DocumentOpener queue: the
 *   person at the wall asked for it);
 * - sign-out: the [session] changes, so a scan asked for before it (scanner screen still open, PDF being saved) is
 *   saved but never opened for the next person - what `XreroFiles.clearHeld()` does for the files layer.
 *
 * Call [signedInChanged] (or [follow]) on the main thread, where the Scan entry's clicks come from. Pure Kotlin.
 */
class ScanWall(signedIn: Boolean = false) : AccountGate {
    private val lock = Any()
    private var open = signedIn
    private var waiting: (() -> Unit)? = null
    private var session = 0L

    /** True while a scan request waits for sign-in. */
    val hasWaiting: Boolean get() = synchronized(lock) { waiting != null }

    override fun runWhenSignedIn(action: () -> Unit) {
        val now = synchronized(lock) {
            if (!open) waiting = action      // the newest request wins
            open
        }
        if (now) action()
    }

    override fun session(): Long = synchronized(lock) { session }

    /** The account was signed in (true) or out (false). Repeating the current state changes nothing. */
    fun signedInChanged(signedIn: Boolean) {
        val run = synchronized(lock) {
            if (signedIn == open) return
            open = signedIn
            if (signedIn) {
                waiting.also { waiting = null }
            } else {
                session++
                null
            }
        }
        run?.invoke()
    }

    /** Follows the files layer's signed-in flag until cancelled. */
    suspend fun follow(signedIn: Flow<Boolean>) = signedIn.collect { signedInChanged(it) }
}
