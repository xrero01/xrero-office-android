package com.xrero.office.realuser

import kotlin.math.abs

/*
 * Rows that check a KNOWN failure (an OPEN finding in docs/qa/FINDINGS-LEDGER.md), in plain Kotlin (no Android class):
 * compiled into the real-user test APK and on the JVM by realuser/jvm-test/run.sh. Same rule as
 * scripts/engine/check_engine.py: a known failure that reproduces is XFAIL - reported, never a pass, not a failure of
 * the run; a known failure that no longer reproduces FAILS the row (close the finding, make the row a normal check);
 * a row that cannot check it FAILS too (a check that cannot run is no evidence).
 */

/** a known failure that reproduced (scripts/realuser/report.py lists it apart: never counted as a PASS) */
const val XFAIL = "XFAIL"

/** a row's status and detail */
data class Row(val status: String, val detail: String)

object Known {
    /** the first number of a "Page X of Y" / "X / Y" label, -1 when none */
    fun pageOf(label: String): Int = Regex("""(\d+)\D+\d+""").find(label)?.groupValues?.get(1)?.toIntOrNull() ?: -1

    /**
     * F-015 in EDIT mode (real-user B3.4): the web status bar's "Page X of Y" label ([label], [labelVisible]: the bar is
     * shown, html.xr-read is off) after a finger scroll took the view from page [before] to page [onScreen] without
     * moving the caret. While F-015 is open the label stays on the caret's page: XFAIL. Reading view rows (B3.3, the
     * native capsule) do not test F-015.
     */
    fun f015(label: String, labelVisible: Boolean, before: Int, onScreen: Int): Row {
        val p = pageOf(label)
        return when {
            !labelVisible -> Row("FAIL", "cannot check F-015: the web status bar's page label is not visible in edit mode " +
                "(it says '$label')")
            p <= 0 -> Row("FAIL", "cannot check F-015: no page number in the web status bar's label '$label'")
            before <= 0 || onScreen <= 0 || abs(onScreen - before) <= 1 -> Row("FAIL", "cannot check F-015: the finger " +
                "scroll did not move the view to another page (page $before -> $onScreen)")
            abs(p - onScreen) <= 1 -> Row("FAIL", "F-015 no longer reproduces: the web status bar says '$label' with " +
                "page $onScreen on screen after a finger scroll from page $before - close F-015 in " +
                "docs/qa/FINDINGS-LEDGER.md and make B3.4 a normal PASS / FAIL check")
            else -> Row(XFAIL, "known failure F-015 (OPEN, web/xr-host.js): the web status bar says '$label' while page " +
                "$onScreen is on screen (a finger scrolled the view from page $before in edit mode); the label follows " +
                "the caret, not the page on screen - not a pass")
        }
    }
}
