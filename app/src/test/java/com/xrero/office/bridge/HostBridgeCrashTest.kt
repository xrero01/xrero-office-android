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
import java.util.concurrent.RejectedExecutionException

/**
 * F-029: HostBridge's message handler runs INSIDE the WebView's own callback. An exception a command handler throws
 * there (EditorEngine.save's RejectedExecutionException after the editor closed, in the device matrix) does not stay
 * an ordinary crash: on WebView 109 / 113 Chromium aborts the whole process ([FATAL:jni_android.cc], SIGTRAP), on newer
 * WebViews it is an uncaught FATAL EXCEPTION. The bridge must answer such a command with its error and log it
 * ("bridge: UNCAUGHT", which the CI crash guard fails on), never let it out.
 *
 * The message handler is private and reached here the way the WebView reaches it (reflection, as the listener
 * lambda calls it), so this test runs unchanged before and after the fix.
 */
class HostBridgeCrashTest {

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

    /** a host whose every command fails the way EditorEngine's did once the editor was destroyed */
    private class ThrowingHost : HostBridge.Host {
        val logs = ArrayList<String>()
        private fun boom(): Nothing = throw RejectedExecutionException("Task rejected from java.util.concurrent.ThreadPoolExecutor[Terminated]")
        override fun save(name: String, bytes: ByteArray, done: (String?) -> Unit) = boom()
        override fun export(name: String, bytes: ByteArray, done: (String?) -> Unit) = boom()
        override fun media(name: String, bytes: ByteArray) = boom()
        override fun snapshot(name: String, bytes: ByteArray, done: (String?) -> Unit) = boom()
        override fun pick(filter: String, done: (JSONObject?) -> Unit) = boom()
        override fun ui(c: String, p: String) = boom()
        override fun clip(text: String, html: String, done: (String?) -> Unit) = boom()
        override fun inWindow(done: (Boolean) -> Unit) = boom()
        override fun log(m: String) {
            logs += m
        }
    }

    /** what the WebView's listener does with one message of the page */
    private fun deliver(bridge: HostBridge, json: String, reply: Reply) {
        val m = HostBridge::class.java.getDeclaredMethod("onMessage", WebMessageCompat::class.java, JavaScriptReplyProxy::class.java)
        m.isAccessible = true
        try {
            m.invoke(bridge, WebMessageCompat(json), reply)
        } catch (e: InvocationTargetException) {
            throw e.targetException                  // what would have been thrown into the WebView
        }
    }

    @Test
    fun aCommandWhoseHandlerThrowsIsAnsweredWithTheErrorNotThrownIntoTheWebView() {
        val host = ThrowingHost()
        val bridge = HostBridge(host)
        val reply = Reply()
        deliver(bridge, """{"cmd":"pick","id":5,"filter":"image/*"}""", reply)
        assertEquals(reply.sent.toString(), 1, reply.sent.size)
        val answer = JSONObject(reply.sent[0])
        assertEquals(5, answer.getInt("id"))
        assertEquals(false, answer.getBoolean("ok"))
        assertTrue(answer.getString("error"), answer.getString("error").contains("RejectedExecutionException"))
        assertTrue(host.logs.toString(), host.logs.any { it.startsWith("bridge: UNCAUGHT") && it.contains("pick") })
    }

    @Test
    fun anEventWithoutAnIdIsLoggedNotThrown() {
        val host = ThrowingHost()
        val reply = Reply()
        deliver(HostBridge(host), """{"cmd":"ui","c":"ready","p":""}""", reply)
        assertEquals("nothing to answer without an id", 0, reply.sent.size)
        assertTrue(host.logs.toString(), host.logs.any { it.startsWith("bridge: UNCAUGHT") && it.contains("ui") })
    }

    @Test
    fun anAnswerToAPageThatIsGoneIsDroppedNotThrown() {
        val host = ThrowingHost()
        val gone = object : JavaScriptReplyProxy() {
            override fun postMessage(message: String): Unit = throw IllegalStateException("the WebView was destroyed")
            override fun postMessage(arrayBuffer: ByteArray): Unit = throw IllegalStateException("the WebView was destroyed")
            override fun executeJavaScript(script: String, receiver: WebViewOutcomeReceiver<String, JavaScriptExecutionException>?) {}
        }
        val m = HostBridge::class.java.getDeclaredMethod("onMessage", WebMessageCompat::class.java, JavaScriptReplyProxy::class.java)
        m.isAccessible = true
        try {
            m.invoke(HostBridge(host), WebMessageCompat("""{"cmd":"bogus","id":9}"""), gone)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
        assertTrue(host.logs.toString(), host.logs.any { it.contains("answer dropped") })
    }
}
