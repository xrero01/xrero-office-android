package com.xrero.office.editor

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * M3 (matrix run 47776487961): the editor page's watchdog counts 40 s from the load's last progress, not from its
 * start, and gives up a load that keeps going 3 min after its start ([LoadWatchdog]).
 */
class LoadWatchdogTest {
    private val q = LoadWatchdog.QUIET_MS
    private val t0 = 1_000_000L

    @Test fun aPageWithNoProgressIsReloaded40sAfterItsStart() {
        assertEquals(0L, LoadWatchdog.wait(t0 + q, t0, progress = 0, busy = false))
        assertEquals(0L, LoadWatchdog.wait(t0 + q, t0, progress = t0 - 5_000, busy = false))   // the page before it
    }

    @Test fun progressRestartsThe40s() {
        // the matrix's spreadsheet: resources still arriving 33 s into the load - the watchdog looks again 40 s after
        assertEquals(33_000L, LoadWatchdog.wait(t0 + q, t0, progress = t0 + 33_000, busy = false))
        assertEquals(0L, LoadWatchdog.wait(t0 + 33_000 + q, t0, progress = t0 + 33_000, busy = false))
    }

    @Test fun aRequestTheAppIsStillAnsweringIsProgress() {
        assertEquals(q, LoadWatchdog.wait(t0 + 100_000, t0, progress = t0 + 1_000, busy = true))
    }

    @Test fun aLoadThatKeepsGoingIsReloadedAfterTheCap() {
        val cap = LoadWatchdog.CAP_MS
        assertEquals(10_000L, LoadWatchdog.wait(t0 + cap - 10_000, t0, progress = t0 + cap - 10_000, busy = false))
        assertEquals(0L, LoadWatchdog.wait(t0 + cap, t0, progress = t0 + cap - 1, busy = true))
    }
}
