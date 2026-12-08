package com.xrero.office.editor.chrome.slides

import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.xrero.office.editor.chrome.EditorChromeController
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.MiniJson
import com.xrero.office.editor.chrome.bridge.asInt

/** One layout of the '+' picker (the editor's own "Add slide" list). */
data class SlideLayoutItem(val id: Int, val index: Int?, val title: String, val image: ImageBitmap?)

/**
 * The presentation chrome's own state (iOS `SlidesModel`): Present on / off, the strip's thumbnails and hidden marks,
 * the layout picker. Talks to the editor only through [EditorChromeController] (__xrSlideThumbs / __xrSlideLayouts /
 * __xrSlideDo / __xrPresent). Thumbnail runs are serial (one engine call at a time) and never run while the keyboard
 * is up or a show runs; a change of the document redraws the current slide 1.5 s later (debounced). While the
 * presentation and its fonts are still loading the page draws nothing and answers 'not ready' (M3,
 * web-android/xr-bridge-android.js): the same thumbnails are asked for again [NOT_READY_RETRY_MS] later.
 */
class SlidesModel(private val controller: EditorChromeController) {
    var presenting by mutableStateOf(false)
    var thumbs by mutableStateOf<Map<Int, ImageBitmap>>(emptyMap())
        private set
    var hidden by mutableStateOf<Set<Int>>(emptySet())
        private set
    var layouts by mutableStateOf<List<SlideLayoutItem>>(emptyList())
        private set

    /** The native strip is on screen: only then are thumbnails drawn. */
    var stripOn = false
        set(v) { val was = field; field = v; if (v && !was) refresh(all = true) }
    var keyboardUp = false
        set(v) { val was = field; field = v; if (was && !v) refresh(listOf(current)) }
    /** The editor's current slide (0-based). */
    var current = 0
        private set
    /** Thumbnail width in pixels (96 dp at the screen density). */
    var px = 288

    private val urls = HashMap<Int, String>()
    private var running = false
    private val queued = sortedSetOf<Int>()
    private var queuedAll = false
    private val main = Handler(Looper.getMainLooper())
    private var soon: Runnable? = null
    /** 'not ready' answers in a row (the presentation is still loading) */
    private var notReady = 0
    private var again: Runnable? = null

    /** Follows the editor state (replaces iOS SlidesStateBridge). Call with the previous and the new state. */
    fun onState(old: EditorState, new: EditorState) {
        if (new.presenting != old.presenting && presenting != new.presenting) presenting = new.presenting
        if (new.slides != old.slides) {
            refresh(all = true)
            if (old.slides == 0) refreshSoon(3000, all = true)     // the first draw can come before the fonts
        }
        if (new.slide != old.slide) {
            current = new.slide
            refresh(listOf(old.slide, new.slide))
        }
        if (new.updates != old.updates) refreshSoon()
    }

    // ---- thumbnails

    fun refresh(indices: List<Int> = emptyList(), all: Boolean = false) {
        if (!stripOn) return
        if (all) queuedAll = true else queued.addAll(indices.filter { it >= 0 })
        pump()
    }

    /** The current slide again a moment after the document changed (never while typing or presenting). */
    fun refreshSoon(delayMs: Long = 1500, all: Boolean = false) {
        if (!stripOn) return
        soon?.let { main.removeCallbacks(it) }
        val r = Runnable {
            if (keyboardUp || presenting) return@Runnable
            if (all) refresh(all = true) else refresh(listOf(current))
        }
        soon = r
        main.postDelayed(r, delayMs)
    }

    private fun pump() {
        if (running) return
        if (queuedAll) {
            queuedAll = false
            queued.clear()
            runAll(0)
            return
        }
        val i = queued.firstOrNull() ?: return
        queued.remove(i)
        run(i, i, all = false) { pump() }
    }

    private fun runAll(from: Int) {
        run(from, from + 7, all = true) { n ->
            if (from + 8 < minOf(n, 400) && !queuedAll) runAll(from + 8) else pump()
        }
    }

    private fun run(a: Int, b: Int, all: Boolean, done: (Int) -> Unit) {
        running = true
        controller.slideThumbs(a, b, px) { r ->
            running = false
            if (r.value == NOT_READY) {
                askAgain(a, b, all)
                return@slideThumbs
            }
            notReady = 0
            val o = MiniJson.obj(r.value as? String)
            if (o == null) {
                controller.log("slide thumbs: " + r.text)
                done(0)
                return@slideThumbs
            }
            val n = o["n"].asInt() ?: 0
            // published only when a picture or a hidden mark really changed: every publish redraws the strip
            val t = thumbs.toMutableMap()
            val h = hidden.toMutableSet()
            var changed = false
            for (item in (o["slides"] as? List<*>).orEmpty()) {
                val m = item as? Map<*, *> ?: continue
                val i = m["i"].asInt() ?: continue
                val img = m["img"] as? String
                if (img != null && img != urls[i]) {
                    decodeDataUrl(img)?.let { bmp -> urls[i] = img; t[i] = bmp; changed = true }
                }
                if (m["hidden"] == true) h.add(i) else h.remove(i)
            }
            if (t.keys.any { it >= n }) {
                t.keys.retainAll { it < n }
                urls.keys.retainAll { it < n }
                changed = true
            }
            h.retainAll { it < n }
            if (changed) thumbs = t
            if (h != hidden) hidden = h
            done(n)
        }
    }

    /**
     * M3: the page drew nothing - the presentation and its fonts are still loading. The same thumbnails are asked for
     * again [NOT_READY_RETRY_MS] later (one waiting retry at most), for [NOT_READY_MAX] answers in a row; after that
     * the next change of the document asks again.
     */
    private fun askAgain(a: Int, b: Int, all: Boolean) {
        notReady++
        if (notReady == 1) {
            controller.log("slide thumbs: the presentation is still loading - asking again in $NOT_READY_RETRY_MS ms")
        }
        if (notReady > NOT_READY_MAX) {
            controller.log("slide thumbs: still not ready after $NOT_READY_MAX answers - the next change asks again")
            notReady = 0
            queued.clear()
            queuedAll = false
            return
        }
        if (all) queuedAll = true else queued.addAll(a..b)
        again?.let { main.removeCallbacks(it) }
        val r = Runnable {
            again = null
            if (stripOn) pump()
        }
        again = r
        main.postDelayed(r, NOT_READY_RETRY_MS)
    }

    // ---- strip actions

    /** go | add (arg = layout index) | duplicate | delete | hide (arg "true" / "false") | earlier | later. */
    fun act(op: String, index: Int, arg: String = "undefined") {
        controller.slideDo(op, index, arg) { if (op != "go") refresh(all = true) }
    }

    fun loadLayouts() {
        controller.slideLayouts { r ->
            val a = MiniJson.array(r.value as? String) ?: return@slideLayouts
            layouts = a.mapIndexedNotNull { n, o ->
                val m = o as? Map<*, *> ?: return@mapIndexedNotNull null
                SlideLayoutItem(
                    id = n, index = m["idx"].asInt(), title = (m["title"] as? String).orEmpty(),
                    image = (m["img"] as? String)?.let { decodeDataUrl(it) },
                )
            }
        }
    }

    // ---- Present

    fun startPresent() {
        controller.present("start") { r -> if (r.ok && !presenting) presenting = true }
    }

    /** next | prev | end */
    fun present(op: String) {
        if (op == "end" && presenting) presenting = false
        controller.present(op)
        if (op == "end") refreshSoon(800)
    }

    companion object {
        /** __xrSlideThumbs' answer while the presentation and its fonts are still loading (xr-bridge-android.js) */
        const val NOT_READY = "not ready"
        /** how long the strip waits before it asks again after [NOT_READY] */
        const val NOT_READY_RETRY_MS = 1000L
        /**
         * [NOT_READY] answers in a row the strip asks again after: about four minutes, longer than the editor's load
         * watchdog lets a load run (3 min, EditorEngine / LoadWatchdog); a reloaded page starts the strip again
         */
        const val NOT_READY_MAX = 240

        /** A "data:image/...;base64,..." URL as a picture, or null. */
        fun decodeDataUrl(url: String): ImageBitmap? {
            if (!url.startsWith("data:image")) return null
            val comma = url.indexOf(',')
            if (comma < 0) return null
            return try {
                val bytes = Base64.decode(url.substring(comma + 1), Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}
