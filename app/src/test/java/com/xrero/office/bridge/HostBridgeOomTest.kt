package com.xrero.office.bridge

import androidx.webkit.JavaScriptExecutionException
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewOutcomeReceiver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationTargetException

/**
 * Review of 14 Dec 2026 (F-029 class): HostBridge caught only Exception inside the WebView's own message callback. An
 * OutOfMemoryError is an Error, so a save too large for the heap (the base64 path keeps about 4-5x the document at once
 * on WebView 105-109) went out into the WebView: on WebView 109 / 113 Chromium aborts the whole process, on newer ones
 * it is an uncaught FATAL EXCEPTION - the app dies mid-save with no error shown. A 'chunk' message also took its part
 * count from the page unchecked (arrayOfNulls(n)). The bridge must fail that save with an error answer (the page's
 * normal save-failed path), never let the error out.
 */
class HostBridgeOomTest {

    private class Reply : JavaScriptReplyProxy() {
        val sent = ArrayList<String>()
        override fun postMessage(message: String) {
            sent += message
        }

        override fun postMessage(arrayBuffer: ByteArray) {
            sent += "bytes:${arrayBuffer.size}"
        }

        override fun executeJavaScript(script: String, receiver: WebViewOutcomeReceiver<String, JavaScriptExecutionException>?) {}
    }

    /** a host whose save and clipboard write run out of memory (what a 60 MB picture-heavy document does to a 256 MB heap) */
    private class OomHost : HostBridge.Host {
        val logs = ArrayList<String>()
        override fun save(name: String, bytes: ByteArray, done: (String?) -> Unit) =
            throw OutOfMemoryError("Failed to allocate a 268435472 byte allocation (simulated)")
        override fun export(name: String, bytes: ByteArray, done: (String?) -> Unit) = done(null)
        override fun media(name: String, bytes: ByteArray) {}
        override fun snapshot(name: String, bytes: ByteArray, done: (String?) -> Unit) = done(null)
        override fun pick(filter: String, done: (JSONObject?) -> Unit) = done(null)
        override fun ui(c: String, p: String) {}
        override fun clip(text: String, html: String, done: (String?) -> Unit) =
            throw OutOfMemoryError("Failed to allocate a 134217744 byte allocation (simulated)")
        override fun log(m: String) {
            logs += m
        }
    }

    private fun deliver(bridge: HostBridge, json: String, reply: Reply) {
        val m = HostBridge::class.java.getDeclaredMethod("onMessage", WebMessageCompat::class.java, JavaScriptReplyProxy::class.java)
        m.isAccessible = true
        try {
            m.invoke(bridge, WebMessageCompat(json), reply)
        } catch (e: InvocationTargetException) {
            throw e.targetException                  // what would have been thrown into the WebView
        }
    }

    private fun failed(reply: Reply, id: Int): JSONObject {
        assertEquals(reply.sent.toString(), 1, reply.sent.size)
        val answer = JSONObject(reply.sent[0])
        assertEquals(id, answer.getInt("id"))
        assertEquals(false, answer.getBoolean("ok"))
        return answer
    }

    /**
     * What both byte paths end in once the bytes are whole (the ArrayBuffer message, or the base64 parts joined):
     * withBytes(head, bytes, reply). Reached by reflection, as the WebView reaches onMessage: android.util.Base64 and
     * WebViewFeature are stubs in a JVM test, so the page's own message cannot get this far here.
     */
    private fun deliverBytes(bridge: HostBridge, head: String, bytes: ByteArray, reply: Reply) {
        val m = HostBridge::class.java.getDeclaredMethod("withBytes", JSONObject::class.java, ByteArray::class.java,
            JavaScriptReplyProxy::class.java)
        m.isAccessible = true
        try {
            m.invoke(bridge, JSONObject(head), bytes, reply)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    @Test
    fun aSaveThatRunsOutOfMemoryIsAnsweredWithAnErrorNotThrownIntoTheWebView() {
        val host = OomHost()
        val bridge = HostBridge(host)
        val reply = Reply()
        deliverBytes(bridge, """{"cmd":"save","id":7,"name":"big.docx","size":4}""", byteArrayOf(0x50, 0x4B, 3, 4), reply)
        val answer = failed(reply, 7)
        assertTrue(answer.getString("error"), answer.getString("error").contains("out of memory"))
        assertTrue(host.logs.toString(), host.logs.any { it.startsWith("bridge: UNCAUGHT") && it.contains("save") })
        // the bridge still works afterwards: the next command is answered
        val next = Reply()
        deliver(bridge, """{"cmd":"pick","id":8,"filter":"image/*"}""", next)
        assertEquals(next.sent.toString(), 1, next.sent.size)
    }

    @Test
    fun aTextCommandThatRunsOutOfMemoryIsAnsweredWithAnErrorNotThrownIntoTheWebView() {
        val host = OomHost()
        val reply = Reply()
        // the page's own message, the whole way in (onMessage -> text -> command): a Copy of a huge selection
        deliver(HostBridge(host), """{"cmd":"clip","id":11,"text":"x","html":""}""", reply)
        val answer = failed(reply, 11)
        assertTrue(answer.getString("error"), answer.getString("error").contains("out of memory"))
    }

    @Test
    fun aTransferAnnouncingMorePartsThanAnyDocumentIsRefusedWithoutAllocatingThem() {
        val host = OomHost()
        val reply = Reply()
        // n from the page, unchecked, became arrayOfNulls(n): 2e9 parts is an OutOfMemoryError on any heap
        deliver(HostBridge(host), """{"cmd":"chunk","id":9,"i":0,"n":2000000000,"data":"AA=="}""", reply)
        val answer = failed(reply, 9)
        assertTrue(answer.getString("error"), answer.getString("error").contains("too large"))
    }
}
