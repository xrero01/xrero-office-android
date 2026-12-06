package com.xrero.office.engine

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.EditorActivity
import com.xrero.office.editor.EditorEngine
import com.xrero.office.editor.EditorSessions
import com.xrero.office.editor.OfficeKind
import com.xrero.office.files.DocumentSession
import com.xrero.office.files.XreroFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * F-029 (device matrix D1): the app process ended right after Back in 13 of 60 matrix cells on main (run
 * 47590027980) and 21 of 48 editor cells of run 47597441806, API 33-36. Every one the same death:
 *
 *   Back -> the chrome saves (requestSave) -> finish() -> onStop -> saveOnStop() asks the page for a SECOND save (the
 *   page still calls itself modified right after a save) -> onDestroy -> EditorEngine.destroy() shut the engine's IO
 *   thread down -> the second save's bytes, already on their way through the bridge, reached EditorEngine.save ->
 *   io.execute threw RejectedExecutionException inside the WebView's message callback: an uncaught FATAL EXCEPTION
 *   on WebView 124 / 133 (API 35 / 36), a Chromium JNI abort ([FATAL:jni_android.cc], SIGTRAP tombstone) on WebView
 *   109 / 113 (API 33 / 34).
 *
 * a) Deterministic: what the page can still send after the screen is gone - save (with bytes), export, pick - is
 *    answered and never thrown, through a files-layer session as Home opens documents (that save's answer also
 *    reaches the ACTIVITY's background work, the second place the same crash waited). The save's bytes are the
 *    user's document: they are written, not dropped.
 * b) The matrix's own path, many rounds: open a spreadsheet / presentation through a session, change it, close it the
 *    way Back does (save, then finish) or finish while a save is on its way. The process must live through every round
 *    (a death ends this instrumentation with "Process crashed"; scripts/ci/crash_guard.py reads the logs as well).
 *
 * Results: engine-out/engine-results-close-late.json (a), engine-results-close.json (b).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class CloseCrashTest {

    @Before
    fun webViewCanRunTheEditor() {
        Results.name = "close"
        val s = WebViewSupport.check(Kit.app)
        Results.put("webview", s.describe())
        assumeTrue("editor needs ${WebViewSupport.MIN_MAJOR}+: ${s.describe()}", s.usable)
    }

    /** opens [f] like Home does: a files-layer DocumentSession handed to the editor by its token */
    private fun openWithSession(f: File, lang: String): Doc {
        val ref = XreroFiles.ownRef(Kit.app, f) ?: throw AssertionError("not in the app's document folder: $f")
        val token = EditorSessions.put(DocumentSession(Kit.app, ref))
        val i = EditorActivity.intent(Kit.app, f, lang).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("XR_TEST_SESSION", true)
            .putExtra(EditorActivity.EXTRA_SESSION, token)
            .putExtra(EditorActivity.EXTRA_TITLE, f.name)
        return Doc(Kit.inst.startActivitySync(i) as EditorActivity, f)
    }

    private fun waitDestroyed(d: Doc) =
        Kit.waitFor("editor destroyed", 30_000, 50) { d.main { it.isDestroyed } }

    // ---------------------------------------------------------------------------------------- a) deterministic

    @Test
    fun a_whatThePageSendsAfterTheEditorClosedIsAnsweredNotThrown() {
        Results.name = "close-late"                // its own file: b runs in another process and writes 'close'
        val f = Kit.blank(OfficeKind.CELL, "ar", "xr-f029-late")
        val other = Kit.blank(OfficeKind.CELL, "en", "xr-f029-bytes")
        val bytes = other.readBytes()
        other.delete()
        assertTrue("the two blanks differ", !bytes.contentEquals(f.readBytes()))
        val d = openWithSession(f, "ar")
        d.waitReady()
        val engine: EditorEngine = d.engine()
        Kit.inst.runOnMainSync { d.activity.finish() }    // onStop, onDestroy -> engine.destroy()
        waitDestroyed(d)

        val saved = CountDownLatch(1)
        val exported = CountDownLatch(1)
        val picked = CountDownLatch(1)
        var saveErr: String? = "no answer"
        var pickAnswer: JSONObject? = JSONObject().put("none", "no answer")
        var thrown: Throwable? = null
        // the page's commands that were already on their way when the WebView went (HostBridge calls these on the
        // main thread, inside the WebView's own message callback)
        Kit.inst.runOnMainSync {
            try {
                engine.save(f.name, bytes) { e -> saveErr = e; saved.countDown() }
                engine.export("xr-f029.xlsx", bytes) { exported.countDown() }
                engine.pick("image/*") { a -> pickAnswer = a; picked.countDown() }
            } catch (t: Throwable) {
                thrown = t
                Log.e(Kit.TAG, "a bridge command threw after destroy", t)
            }
        }
        Results.put("late.thrown", thrown?.toString())
        assertNull("a bridge command threw after the editor closed - this is what ended the app process: $thrown", thrown)
        assertTrue("the late save was answered", saved.await(30, TimeUnit.SECONDS))
        Results.put("late.saveError", saveErr)
        assertNull("the late save failed: $saveErr", saveErr)
        assertArrayEquals("the page's last save is written to the document, not dropped", bytes, f.readBytes())
        assertTrue("the late export was answered", exported.await(30, TimeUnit.SECONDS))
        assertTrue("the late picture request was answered", picked.await(30, TimeUnit.SECONDS))
        assertNull("no picture after the editor closed (the picker is never shown)", pickAnswer)
        // the answers of that save reach the activity's own background work too (file facts): give them time to run
        Thread.sleep(3_000)
        Results.put("late.log", JSONArray(d.main { engine.logSnapshot().takeLast(12) }))
        Results.put("late.pass", true)
    }

    // ---------------------------------------------------------------------------------------- b) the matrix's path

    @Test
    fun b_closingWhileASaveIsOnItsWayNeverEndsTheProcess() {
        val rounds = JSONArray()
        var lateSaves = 0
        var lateWritten = 0
        for (round in 1..ROUNDS) {
            val kind = if (round % 2 == 1) OfficeKind.CELL else OfficeKind.SLIDE
            val lang = if (round % 4 < 2) "ar" else "en"
            // the Back path (save, then finish) and a finish straight after a save request, in turn
            val back = (round + 1) / 2 % 2 == 1
            val f = Kit.blank(kind, lang, "xr-f029-$round")
            val d = openWithSession(f, lang)
            d.waitReady()
            val change = try {
                d.js(if (kind == OfficeKind.CELL) EDIT_CELL else EDIT_SLIDE, 20_000)?.toString()
            } catch (e: AssertionError) {
                "edit failed: ${e.message?.take(120)}"
            }
            val engine = d.engine()
            val t0 = SystemClock.elapsedRealtime()
            Kit.inst.runOnMainSync {
                if (back) {
                    engine.requestSave(onlyIfModified = true) { d.activity.finish() }   // EditorChromeSession.close
                } else {
                    engine.requestSave(onlyIfModified = false)
                    d.activity.finish()
                }
            }
            waitDestroyed(d)
            val destroyedMs = SystemClock.elapsedRealtime() - t0
            val atDestroy = d.main { engine.logSnapshot().size }
            Thread.sleep(LATE_WAIT_MS)                      // what the page had sent arrives now
            val after = d.main { engine.logSnapshot() }.drop(atDestroy)
            val starts = after.count { it.startsWith("save start") }
            val written = after.count { it.startsWith("saved to the document") }
            lateSaves += starts
            lateWritten += written
            rounds.put(
                JSONObject().put("round", round).put("kind", kind.extension).put("lang", lang)
                    .put("close", if (back) "back" else "finish-with-save").put("change", change)
                    .put("destroyedMs", destroyedMs).put("lateSaveStarts", starts).put("lateSavesWritten", written)
                    .put("afterDestroy", JSONArray(after.take(8))),
            )
            Results.put("rounds", rounds)
            Log.i(Kit.TAG, "F-029 round $round ${kind.extension} $lang ${if (back) "back" else "finish"}: " +
                "destroyed in $destroyedMs ms, late save starts $starts, written $written; alive")
        }
        Results.put("lateSaveStarts", lateSaves)
        Results.put("lateSavesWritten", lateWritten)
        Results.put("pass", true)
        // reaching this line means the process lived through every round
        assertEquals(ROUNDS, rounds.length())
    }

    companion object {
        const val ROUNDS = 16
        const val LATE_WAIT_MS = 4_000L

        /** a change the page counts: bold on the active cell, then a value typed into it */
        const val EDIT_CELL = "var a=window.__xrApi;if(!a)return 'no api';var r=[];" +
            "try{if(a.asc_setCellBold){a.asc_setCellBold(true);r.push('bold');}}catch(e){r.push('bold:'+e);}" +
            "try{var m=a.asc_isDocumentModified?a.asc_isDocumentModified():(a.isDocumentModified?a.isDocumentModified():null);r.push('modified='+m);}catch(e){}" +
            "return r.join(' ');"

        /** a change the page counts: a new slide */
        const val EDIT_SLIDE = "var a=window.__xrApi;if(!a)return 'no api';var r=[];" +
            "try{if(a.AddSlide){a.AddSlide();r.push('slide');}}catch(e){r.push('slide:'+e);}" +
            "try{var m=a.isDocumentModified?a.isDocumentModified():(a.asc_isDocumentModified?a.asc_isDocumentModified():null);r.push('modified='+m);}catch(e){}" +
            "return r.join(' ');"
    }
}
