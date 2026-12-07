package com.xrero.office.engine

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.bridge.WebViewSupport
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Finding F-017 (fix/perf): the editor's "ready" must mean the document is ON SCREEN and can be typed in - the moment
 * the app treats as "open" (EditorEngine.ready / openMs, PerfTrace XR.editor.ready, reportFullyDrawn).
 *
 * At the moment EditorEngine.ready turns true (polled every 10 ms), the editor page is asked the QA harness's own
 * "on screen" question (test/real-user RealKit Probes.SHOWN, copied below): web-apps' skeleton page (#loading-mask)
 * and its "Loading document" mask (.asc-loadmask-body) are gone and the engine has laid out a page. Two checks:
 *  1. the answer is "on screen";
 *  2. the page answers within [MAX_ANSWER_MS]. The question runs on the page's main thread, after whatever it is doing:
 *     a "ready" sent from the middle of the engine's open task (layout, style previews, ...) - xr-host.js's
 *     content-ready, before the fix - is answered only when that task is over, seconds later on a long document; the
 *     document is not on screen during that time (nothing is drawn while the task runs).
 * Then the probe is repeated until it says "on screen" (every 100 ms), to record how long after "ready" that really
 * happened (shownAfterReadyMs; the F-017 gap: 7.5 s on 200 pages in the QA run).
 *
 * Documents: the perf suite's 50-page Arabic document and the same with 200 pages (scripts/perf/make_arabic_50p.py
 * --pages 200), pushed to /data/local/tmp/xr-fixtures by scripts/perf/run-ready-signal.sh. Results:
 * engine-out/engine-results-ready-signal.json + a screenshot at ready.
 */
@RunWith(AndroidJUnit4::class)
class ReadySignalTest {

    private fun readyMeansOnScreen(key: String, fixture: String) {
        Results.name = "ready-signal"
        val s = WebViewSupport.check(Kit.app)
        assumeTrue(s.describe(), s.usable)
        val f = Kit.fixture(fixture)
        Kit.open(f, "ar").use { d ->
            val t0 = SystemClock.elapsedRealtime()
            Kit.waitFor("editor ready ($fixture)", 240_000, 10) { d.main { it.engine?.ready == true } }
            val tReady = SystemClock.elapsedRealtime()
            val atReady = d.jsJson(SHOWN)
            val answerMs = SystemClock.elapsedRealtime() - tReady
            Kit.screenshot("ready-$key")
            var probe = atReady
            var shownAfter = if (onScreen(atReady)) answerMs else -1L
            while (shownAfter < 0 && SystemClock.elapsedRealtime() - tReady < 120_000) {
                Thread.sleep(100)
                probe = d.jsJson(SHOWN)
                if (onScreen(probe)) shownAfter = SystemClock.elapsedRealtime() - tReady
            }
            val log = d.log()
            Results.put("$key.file", fixture)
            Results.put("$key.openMs", d.main { it.engine!!.openMs })
            Results.put("$key.readyAfterStartMs", tReady - t0)
            Results.put("$key.probeAtReady", atReady)
            Results.put("$key.answerAtReadyMs", answerMs)
            Results.put("$key.shownAfterReadyMs", shownAfter)
            Results.put("$key.probeShown", probe)
            Results.put("$key.log", JSONArray(log.filter { l ->
                PHASES.any { l.startsWith(it) }
            }))
            assertTrue("$fixture: at 'ready' the document is not on screen: $atReady", onScreen(atReady))
            assertTrue(
                "$fixture: at 'ready' the page answered only after $answerMs ms (> $MAX_ANSWER_MS ms): 'ready' came " +
                    "while the engine was still busy opening, before the document was drawn (on screen " +
                    "$shownAfter ms after 'ready')",
                answerMs <= MAX_ANSWER_MS,
            )
        }
    }

    @Test fun arabic50Pages() = readyMeansOnScreen("ar50p", "ar_reading_50p.docx")

    @Test fun arabic200Pages() = readyMeansOnScreen("ar200p", "ar_reading_200p.docx")

    private fun onScreen(p: JSONObject) =
        !p.optBoolean("skeleton", true) && !p.optBoolean("mask", true) && p.optInt("pages", 0) != 0

    companion object {
        /** a pause a user notices; the probe itself takes a few ms when the page is idle */
        const val MAX_ANSWER_MS = 1000L

        /** the editor log lines kept with the results (open milestones; "loaded" / "shown" / "perf" after the fix) */
        val PHASES = listOf("load #", "open ", "converted", "loaded in", "shown:", "perf ", "ready in", "x2t")

        /** test/real-user RealKit Probes.SHOWN: skeleton page, "Loading document" mask, the engine's page count */
        const val SHOWN = "function v(e){if(!e)return false;var c=getComputedStyle(e);" +
            "return c.display!=='none'&&c.visibility!=='hidden'&&e.getClientRects().length>0;}" +
            "var m=document.getElementById('loading-mask'),b=document.querySelector('.asc-loadmask-body')," +
            "t=document.getElementById('loadmask-text')||document.querySelector('.asc-loadmask-title');" +
            "var a=window.__xrApi,n=-1;try{if(a&&typeof a.getCountPages==='function')n=a.getCountPages()|0;}catch(e){}" +
            "return JSON.stringify({skeleton:v(m),mask:v(b),maskText:t?String(t.textContent||'').trim():'',pages:n});"
    }
}
