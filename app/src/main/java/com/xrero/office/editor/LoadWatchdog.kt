package com.xrero.office.editor

/**
 * When [EditorEngine] gives up an editor page that is not "loaded" yet and loads it again (M3, matrix run
 * 47776487961). It used to be 40 s after the load started, whatever the page did: on a busy emulator (WebView 109,
 * Play services updating) a spreadsheet's boot needed 39 s for its 217 resources and the presentation after it
 * longer - both were reloaded twice while their resources were still arriving, 80 s were lost, and the presentation's
 * third load ran into the font error that ended the open. Now the 40 s count from the page's last progress: the last
 * time it asked the app for something or got the answer, and the whole time the app is still answering one of its
 * requests (a slow provider, the page waits for the app: a reload would only ask again). A page that keeps asking
 * but never gets anywhere is still reloaded [CAP_MS] after its start.
 *
 * Pure (times in ms of SystemClock.elapsedRealtime()): unit-tested on the JVM (LoadWatchdogTest).
 */
object LoadWatchdog {
    /** no progress for this long: the page is reloaded */
    const val QUIET_MS = EditorEngine.WATCHDOG_MS
    /** the longest a load may take while it keeps making progress */
    const val CAP_MS = 180_000L

    /**
     * How long the watchdog waits before it looks again, or 0: reload now. [started] = when the load started,
     * [progress] = the page's last request or answer (0 = none yet), [busy] = a request of the page is being answered.
     */
    fun wait(now: Long, started: Long, progress: Long, busy: Boolean): Long {
        val cap = started + CAP_MS - now
        if (cap <= 0) return 0
        val last = if (busy) now else maxOf(started, progress)
        val quiet = last + QUIET_MS - now
        return if (quiet <= 0) 0 else minOf(quiet, cap)
    }
}
