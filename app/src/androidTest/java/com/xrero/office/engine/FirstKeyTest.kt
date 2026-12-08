package com.xrero.office.engine

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.OfficeKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F-014 round 3 (a measurement, scripts/perf/run-first-key.sh in perf-fix.yml): the first keys right after "ready".
 * The skeptic of round 2 saw more main-thread work after "ready" once the cold page stays off the window until
 * 'loaded' (long tasks in the 3 s after it 524 -> 1358 ms, the style gallery 278 -> 974 ms): does the user's first tap
 * and first keys wait for it?
 *
 * A cold process (its own `am instrument` call), a new English Word document, the test keyboard (ScriptIme). The moment
 * of "ready" is caught on the main thread (every 5 ms); 200 ms later the editor is tapped as a user would (the tap of
 * EngineSpikeTest's focusEditor, up to 3 taps), then KEYS letters are typed one at a time (ScriptIme commitText, sent
 * without waiting for the keyboard's report), each once the one before is in the document and at least GAP_MS after
 * it was sent. Recorded (engine-results-first-key.json): ready -> tap, tap ->
 * input focused with the keyboard connected (focusMs), per key: when it was sent (ms after ready) and sent -> in the
 * engine's document (WORD_PROBE, the probe itself queues behind the page's main-thread tasks as the key does), the
 * editor log's open / on-screen / shown / styles / perf-after lines.
 *
 * It fails only when the keyboard never reaches the editor, a key never reaches the document or the document does not
 * hold exactly the keys typed (no time limit: the numbers go to PERF.md, scripts/perf/first_key_report.py). The same
 * test APK (head's) runs against each build's debug app: it uses only what main's app has (EditorEngine.ready /
 * openMs / loadedMs / web, the editor log).
 */
@RunWith(AndroidJUnit4::class)
class FirstKeyTest {

    @Test
    fun newDocument() {
        Results.name = "first-key"
        val s = WebViewSupport.check(Kit.app)
        assumeTrue(s.describe(), s.usable)
        Ime.select()
        Results.put("rotation", Kit.displayRotation())
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-first-key")
        val watch = ReadyWatch()
        val t0 = SystemClock.elapsedRealtime()
        Kit.open(f, "en").use { d ->
            watch.start(d)
            d.waitReady()
            Kit.waitFor("the ready watch saw ready", 5_000, 5) { watch.readyAt > 0 }
            val readyAt = watch.readyAt
            fun rel() = SystemClock.elapsedRealtime() - readyAt
            Results.put("openMs", d.main { it.engine!!.openMs })
            Results.put("loadedMs", d.main { it.engine!!.loadedMs })
            Results.put("readyFromStartMs", readyAt - t0)
            // a user taps the document a moment after it shows
            val wait = TAP_AFTER_MS - rel()
            if (wait > 0) Thread.sleep(wait)
            val taps = JSONArray()
            var focused = false
            var tapAt = -1L
            for (attempt in 1..3) {
                tapAt = rel()
                taps.put(tapAt)
                d.tap(0.5f, 0.35f)
                try {
                    Kit.waitFor("editor input focused + keyboard connected", 15_000, 20) {
                        val p = d.jsJson(Doc.WORD_PROBE)
                        val ime = Ime.ping()
                        p.optBoolean("focus") && ime.optBoolean("connection") && ime.optString("package") == Kit.app.packageName &&
                            ime.optInt("inputType", 0) != 0
                    }
                    focused = true
                    break
                } catch (e: AssertionError) {
                    Results.put("focus.retry$attempt", Ime.ping().toString())
                }
            }
            val focusAt = rel()
            Results.put("taps", taps)
            Results.put("tapAtMs", taps.optLong(0))
            Results.put("focusAtMs", focusAt)
            Results.put("focusMs", focusAt - tapAt)
            Results.put("focusTaps", taps.length())
            assertTrue("the editor's input never got the keyboard: ${Ime.ping()} / ${d.jsJson(Doc.WORD_PROBE)}", focused)

            val keys = JSONArray()
            var typed = ""
            for (i in 0 until KEYS) {
                val sentAt = rel()
                sendKey("x")
                typed += "x"
                var inDoc = -1L
                var last = ""
                val end = SystemClock.elapsedRealtime() + KEY_MAX_MS
                while (SystemClock.elapsedRealtime() < end) {
                    last = firstParagraph(d.jsJson(Doc.WORD_PROBE))
                    if (last.length >= typed.length) { inDoc = rel(); break }
                    Thread.sleep(5)
                }
                keys.put(JSONObject().put("sentAtMs", sentAt).put("ms", if (inDoc < 0) JSONObject.NULL else inDoc - sentAt))
                Results.put("keys", keys)
                assertTrue("key ${i + 1} ('x', sent ${sentAt} ms after ready) was not in the document ${KEY_MAX_MS} ms later: " +
                    "'$last'", inDoc >= 0)
                val next = sentAt + GAP_MS - rel()
                if (next > 0) Thread.sleep(next)
            }
            Results.put("keyMs", JSONArray((0 until keys.length()).map { keys.getJSONObject(it).getLong("ms") }))
            // the document holds exactly what was typed (no key lost, none twice)
            var text = ""
            Kit.waitFor("the typed text settles", 10_000, 100) {
                text = firstParagraph(d.jsJson(Doc.WORD_PROBE))
                text == typed
            }
            assertEquals("the document holds the keys typed", typed, text)
            // what the page did after ready (the styles line comes once the typing has paused, with the round-3 bridge)
            Thread.sleep(AFTER_TYPING_MS)
            Results.put("log", JSONArray(d.log().filter {
                it.startsWith("load #") || it.startsWith("loaded in") || it.startsWith("on screen") || it.startsWith("shown:") ||
                    it.startsWith("styles:") || it.startsWith("perf-after") || it.startsWith("ready in")
            }))
            Results.put("readyWatch", watch.json())
            watch.stop()
        }
    }

    private fun firstParagraph(p: JSONObject): String = p.optJSONArray("paras")?.optString(0) ?: ""

    /**
     * One key through the test keyboard (ScriptIme commitText), NOT waiting for its report: Ime.run answers 300 ms
     * after the last call (ScriptIme keeps recording the editor's selection updates), which floored every key at
     * ~305 ms in perf-fix 47893555103. The broadcast reaches the keyboard's process in a few ms; the key's time is
     * measured from here to the document holding it.
     */
    private fun sendKey(text: String) {
        val i = Intent(ScriptIme.ACTION_RUN).setPackage(Kit.inst.context.packageName)
            .putExtra("token", "first-key-${SystemClock.uptimeMillis()}")
            .putExtra("steps", JSONArray().put(JSONArray().put("commitText").put(text).put(1)).toString())
            .putExtra("delay", 0)
        Kit.app.sendBroadcast(i)
    }

    /** the moment the engine says "ready" (elapsedRealtime), seen on the main thread every 5 ms */
    private class ReadyWatch : Runnable {
        private val main = Handler(Looper.getMainLooper())
        private var doc: Doc? = null
        private var stopped = false
        @Volatile var readyAt = -1L
        @Volatile var looks = 0

        fun start(d: Doc) {
            doc = d
            main.post(this)
        }

        fun stop() = Kit.inst.runOnMainSync {
            stopped = true
            main.removeCallbacks(this)
        }

        override fun run() {
            if (stopped || readyAt > 0) return
            looks++
            if (doc?.let { it.activity.engine?.ready } == true) { readyAt = SystemClock.elapsedRealtime(); return }
            main.postDelayed(this, 5)
        }

        fun json(): String = "looks $looks"
    }

    companion object {
        const val KEYS = 10
        const val TAP_AFTER_MS = 200L
        const val GAP_MS = 150L
        const val KEY_MAX_MS = 10_000L
        const val AFTER_TYPING_MS = 5_000L
    }
}
