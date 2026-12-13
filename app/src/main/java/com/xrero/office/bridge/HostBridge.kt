package com.xrero.office.bridge

import android.util.Base64
import android.util.Log
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONException
import org.json.JSONObject

/**
 * The native half of window.XreroHost (web-android/xr-bridge-android.js): the Android form of the iOS
 * WKScriptMessageHandlerWithReply "xr" (EditorWebView.Coordinator.userContentController). Messages arrive on the main
 * thread from the frames of the app's own origin only (addWebMessageListener origin rule); every answer goes back to
 * the frame that asked, by message id. Commands - the same set as iOS:
 *
 *   save {name} + bytes     write the document            -> answer true | error
 *   export {name} + bytes   a Save As / Export copy       -> answer true | error
 *   media {name} + bytes    a picture of the document     -> answer true
 *   snapshot {name} + bytes the editor's own bytes of the unsaved edits (Android only, F-002: kept so that they
 *                           outlive the process; EditorEngine.snapshot)  -> answer true | error
 *   pick {filter}           a picture for the document    -> answer {name, url} | null (the page fetches url)
 *   ui {c, p}               editor events (ready, modified, state, title, close, copied, paste, saveas, ...)
 *   log {m}                 a line for the editor log
 *   clip {text, html}       Android only: the editors' Copy / Cut for the system clipboard (navigator.clipboard
 *                           .write / writeText in the app's frames, xr-bridge-android.js)  -> answer true | error
 *   warm                    Android only, a pre-warmed editor page (EditorWarmup, finding F-014): the document it
 *                           opens -> answer {title, open} when an editor screen takes the page over | null
 *
 * Bytes come as one ArrayBuffer message ([Envelope]) or, without WEB_MESSAGE_ARRAY_BUFFER, as base64 "chunk"
 * messages followed by the command itself.
 */
class HostBridge(private val host: Host) {

    /** What the editor asks the app to do. Called on the main thread; every `done` must be called on the main thread. */
    interface Host {
        fun save(name: String, bytes: ByteArray, done: (error: String?) -> Unit)
        fun export(name: String, bytes: ByteArray, done: (error: String?) -> Unit)
        fun media(name: String, bytes: ByteArray)
        /**
         * F-002: the unsaved edits as the editor's own bytes, to keep on disk; `done(null)` once they are kept. No
         * default: a default answer here silently refused every snapshot of a host that did not override it (B1, the
         * pre-warmed page's host), so each host must say what it does with them.
         */
        fun snapshot(name: String, bytes: ByteArray, done: (error: String?) -> Unit)
        fun pick(filter: String, done: (answer: JSONObject?) -> Unit)
        fun ui(c: String, p: String)
        fun log(m: String)
        /** writes [text] (+ [html], may be empty) to the system clipboard; error = why not */
        fun clip(text: String, html: String, done: (error: String?) -> Unit)

        /** A pre-warmed page asks for its document ([EditorWarmup]); every other page never asks: no document. */
        fun warm(done: (answer: JSONObject?) -> Unit) = done(null)
    }

    /** base64 parts per (frame, message id) while a fallback transfer is in flight */
    private val chunks = HashMap<String, Array<String?>>()

    /** Registers the listener on [web]; false when this WebView cannot (WEB_MESSAGE_LISTENER missing). */
    fun install(web: WebView): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return false
        WebViewCompat.addWebMessageListener(web, JS_OBJECT, setOf(AssetRoutes.ORIGIN)) { _, message, origin, _, reply ->
            if (origin.host == AssetRoutes.HOST) onMessage(message, reply)
        }
        return true
    }

    /**
     * One message of the page. This runs INSIDE the WebView's own message callback, so nothing may leave it (F-029): an
     * exception thrown out of here is not an ordinary crash - on WebView 109 / 113 Chromium aborts the whole process
     * ([FATAL:jni_android.cc], a SIGTRAP tombstone), on newer WebViews it is an uncaught FATAL EXCEPTION. A command
     * whose handler throws is answered with the error and logged as "bridge: UNCAUGHT" (the CI crash guard fails on
     * that line: the handler is still a bug to fix, but never one that ends the app).
     */
    private fun onMessage(message: WebMessageCompat, reply: JavaScriptReplyProxy) {
        try {
            receive(message, reply)
        } catch (e: Exception) {
            uncaught(reply, 0, "message", e)
        } catch (e: OutOfMemoryError) {
            outOfMemory(reply, 0, "message", e)
        }
    }

    private fun receive(message: WebMessageCompat, reply: JavaScriptReplyProxy) {
        if (message.type == WebMessageCompat.TYPE_STRING) {
            text(message.data ?: return, reply)
            return
        }
        if (message.type == WebMessageCompat.TYPE_ARRAY_BUFFER &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
        ) {
            val env = Envelope.parse(message.arrayBuffer)
            if (env == null) {
                host.log("bridge: unreadable binary message dropped")
                return
            }
            val head = try { JSONObject(env.header) } catch (e: JSONException) { return }
            withBytes(head, env.payload, reply)
        }
    }

    private fun text(s: String, reply: JavaScriptReplyProxy) {
        val o = try { JSONObject(s) } catch (e: JSONException) { return }
        val id = o.optInt("id", 0)
        val cmd = o.optString("cmd")
        try {
            command(o, id, cmd, reply)
        } catch (e: Exception) {
            uncaught(reply, id, cmd, e)
        } catch (e: OutOfMemoryError) {
            outOfMemory(reply, id, cmd, e)
        }
    }

    private fun command(o: JSONObject, id: Int, cmd: String, reply: JavaScriptReplyProxy) {
        when (cmd) {
            "ui" -> host.ui(o.optString("c"), o.optString("p"))
            "log" -> host.log(o.optString("m"))
            "pick" -> host.pick(o.optString("filter")) { answer(reply, id, it ?: JSONObject.NULL) }
            "clip" -> host.clip(o.optString("text"), o.optString("html")) { err ->
                if (err == null) answer(reply, id, true) else fail(reply, id, err)
            }
            "warm" -> host.warm { answer(reply, id, it ?: JSONObject.NULL) }
            "chunk" -> {
                val n = o.optInt("n", 0)
                val i = o.optInt("i", -1)
                if (n <= 0 || i !in 0 until n) return
                // n comes from the page: never allocate more parts than the largest document can have
                if (n > MAX_CHUNKS) {
                    chunks.remove(key(reply, id))
                    fail(reply, id, "too large: $n parts (at most $MAX_CHUNKS)")
                    return
                }
                val parts = chunks.getOrPut(key(reply, id)) { arrayOfNulls(n) }
                if (parts.size == n) parts[i] = o.optString("data")
            }
            "save", "export", "media", "snapshot" -> {
                val parts = chunks.remove(key(reply, id))
                if (parts == null || parts.any { it == null }) {
                    fail(reply, id, "incomplete transfer")
                    return
                }
                val bytes = try {
                    Envelope.join(parts.map { Base64.decode(it, Base64.DEFAULT) })
                } catch (e: IllegalArgumentException) {
                    fail(reply, id, "bad base64")
                    return
                }
                withBytes(o, bytes, reply)
            }
            else -> if (id > 0) fail(reply, id, "unknown command")
        }
    }

    private fun withBytes(head: JSONObject, bytes: ByteArray, reply: JavaScriptReplyProxy) {
        val id = head.optInt("id", 0)
        try {
            commandWithBytes(head, id, bytes, reply)
        } catch (e: Exception) {
            uncaught(reply, id, head.optString("cmd"), e)
        } catch (e: OutOfMemoryError) {
            outOfMemory(reply, id, head.optString("cmd"), e)
        }
    }

    private fun commandWithBytes(head: JSONObject, id: Int, bytes: ByteArray, reply: JavaScriptReplyProxy) {
        val name = head.optString("name")
        if (head.has("size") && head.optInt("size", -1) != bytes.size) {
            fail(reply, id, "size mismatch: ${bytes.size} of ${head.optInt("size", -1)} bytes")
            return
        }
        when (head.optString("cmd")) {
            "save" -> if (bytes.isEmpty()) fail(reply, id, "no data") else host.save(name, bytes) { err ->
                if (err == null) answer(reply, id, true) else fail(reply, id, err)
            }
            "export" -> if (bytes.isEmpty()) fail(reply, id, "no data") else host.export(name, bytes) { err ->
                if (err == null) answer(reply, id, true) else fail(reply, id, err)
            }
            "media" -> {
                host.media(name, bytes)
                answer(reply, id, true)
            }
            "snapshot" -> if (bytes.isEmpty()) fail(reply, id, "no data") else host.snapshot(name, bytes) { err ->
                if (err == null) answer(reply, id, true) else fail(reply, id, err)
            }
            else -> fail(reply, id, "unknown command")
        }
    }

    private fun key(reply: JavaScriptReplyProxy, id: Int) = "${System.identityHashCode(reply)}/$id"

    private fun answer(reply: JavaScriptReplyProxy, id: Int, value: Any) {
        if (id <= 0) return
        post(reply, JSONObject().put("id", id).put("ok", true).put("value", value).toString())
    }

    private fun fail(reply: JavaScriptReplyProxy, id: Int, error: String) {
        host.log("bridge: command $id failed: $error")
        if (id <= 0) return
        post(reply, JSONObject().put("id", id).put("ok", false).put("error", error).toString())
    }

    /** An answer to a page that may be gone (the editor closed while a save or a pick ran): dropped, never a crash. */
    private fun post(reply: JavaScriptReplyProxy, message: String) {
        try {
            reply.postMessage(message)
        } catch (e: RuntimeException) {
            host.log("bridge: answer dropped, the page is gone ($e)")
        }
    }

    /**
     * The heap ran out while a command ran (a save of a document too large for this device: the base64 path holds about
     * 4-5x the document at once). An OutOfMemoryError is an Error, not an Exception, so it needs its own catch here: let
     * out, it aborts the process like any other throwable (F-029). The parts of every transfer in flight are dropped
     * (that memory is the likeliest to free), and the page gets an ordinary failure answer, so a save shows the
     * editor's normal save-failed message. Never throws.
     */
    private fun outOfMemory(reply: JavaScriptReplyProxy, id: Int, cmd: String, e: OutOfMemoryError) {
        chunks.clear()
        try {
            uncaught(reply, id, cmd, e, "out of memory: the document is too large to save on this device")
        } catch (ignored: OutOfMemoryError) {   // nothing more can be said, but nothing leaves the callback either
        }
    }

    /** A command handler threw (a bug): logged loudly, the page gets the error instead of a dead app. Never throws. */
    private fun uncaught(reply: JavaScriptReplyProxy, id: Int, cmd: String, e: Throwable, error: String = e.toString()) {
        val line = "bridge: UNCAUGHT in '$cmd' (message $id): $e"
        try {
            host.log(line)
        } catch (ignored: Exception) {
        }
        try {
            Log.e(TAG, line, e)                     // release builds too (the engine's own log is debug-only)
        } catch (ignored: RuntimeException) {       // JVM unit tests: android.util.Log is a stub
        }
        if (id > 0) post(reply, JSONObject().put("id", id).put("ok", false).put("error", error).toString())
    }

    companion object {
        /** window.xrNative in the editor's frames (the iOS name is webkit.messageHandlers.xr) */
        const val JS_OBJECT = "xrNative"
        /** base64 parts of one transfer at most: xr-bridge-android.js sends 4 MB of bytes per part, and no document
         *  over Inbox.MAX_BYTES (300 MB, 75 parts) is opened; 128 leaves room */
        const val MAX_CHUNKS = 128
        private const val TAG = "XrBridge"
    }
}

/** The binary message of xr-bridge-android.js: "XRB1" + u32 big-endian header length + JSON header + the bytes. */
object Envelope {
    class Parsed(val header: String, val payload: ByteArray)

    fun parse(b: ByteArray): Parsed? {
        if (b.size < 8 || b[0] != 'X'.code.toByte() || b[1] != 'R'.code.toByte() || b[2] != 'B'.code.toByte() ||
            b[3] != '1'.code.toByte()
        ) return null
        val n = ((b[4].toInt() and 0xFF) shl 24) or ((b[5].toInt() and 0xFF) shl 16) or
            ((b[6].toInt() and 0xFF) shl 8) or (b[7].toInt() and 0xFF)
        if (n < 0 || 8 + n > b.size) return null
        return Parsed(String(b, 8, n, Charsets.UTF_8), b.copyOfRange(8 + n, b.size))
    }

    /** builds one (the unit tests' side of the format) */
    fun build(header: String, payload: ByteArray): ByteArray {
        val h = header.toByteArray(Charsets.UTF_8)
        val out = ByteArray(8 + h.size + payload.size)
        out[0] = 'X'.code.toByte(); out[1] = 'R'.code.toByte(); out[2] = 'B'.code.toByte(); out[3] = '1'.code.toByte()
        out[4] = (h.size ushr 24).toByte(); out[5] = (h.size ushr 16).toByte()
        out[6] = (h.size ushr 8).toByte(); out[7] = h.size.toByte()
        h.copyInto(out, 8)
        payload.copyInto(out, 8 + h.size)
        return out
    }

    fun join(parts: List<ByteArray>): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }
}
