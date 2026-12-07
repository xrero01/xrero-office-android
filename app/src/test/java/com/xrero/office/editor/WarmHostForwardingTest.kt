package com.xrero.office.editor

import com.xrero.office.bridge.HostBridge
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * B1 (fix/warm-page): a Word document opened through the pre-warmed page (EditorWarmup - the normal open from Home)
 * talks to the app ONLY through that page's bridge host, [EditorWarmup.WarmHost]: EditorEngine.adopt never installs
 * its own bridge on the page. WarmHost forwarded save, export, media, pick, clip, ui and log to the editor, but not
 * 'snapshot', so HostBridge.Host's default answered "snapshots are not kept here" and no warm-opened document ever had
 * its crash-recovery snapshot (stress run 47776422829, API 36, 3-background-kill-1s: 0 of 40 typed words came back).
 *
 * This test walks EVERY command of [HostBridge.Host] by reflection - a command added to the interface later is in it
 * without any edit here - and requires that, once an editor took the page ([EditorWarmup.WarmHost.adopt]), each one
 * reaches that editor with its arguments and that the page gets the EDITOR's answer. The only command a warm page
 * answers itself is [NOT_FORWARDED]: 'warm', the page's own question for its document.
 */
class WarmHostForwardingTest {

    /** one call that reached the editor: the command and its plain arguments (callbacks left out) */
    private data class Call(val name: String, val args: List<Any?>)

    /** an editor behind the warm page: records every command and answers each callback with null (= done, no error) */
    private class Editor {
        val calls = ArrayList<Call>()
        val host: HostBridge.Host = Proxy.newProxyInstance(
            HostBridge.Host::class.java.classLoader, arrayOf(HostBridge.Host::class.java),
        ) { _, m, args ->
            val a: List<Any?> = args?.toList() ?: emptyList()
            calls += Call(m.name, a.filterNot { it is Function1<*, *> }.map { if (it is ByteArray) it.toList() else it })
            for (cb in a) if (cb is Function1<*, *>) answer(cb)
            null
        } as HostBridge.Host

        /** the editor's answer to a command's callback: null = done (no error, no picture) */
        @Suppress("UNCHECKED_CAST")
        private fun answer(cb: Function1<*, *>) = (cb as (Any?) -> Unit)(null)
    }

    /** the commands of the bridge's host interface (Kotlin interface members, default ones included) */
    private fun commands(): List<Method> = HostBridge.Host::class.java.methods
        .filter { !it.isSynthetic && !it.isBridge && !Modifier.isStatic(it.modifiers) }
        .sortedBy { it.name }

    /** a plain argument for [type]; a command with another parameter type makes this test say so (extend it) */
    private fun argument(m: Method, i: Int, type: Class<*>, answers: MutableList<Any?>): Any = when (type) {
        String::class.java -> "${m.name}-arg$i"
        ByteArray::class.java -> byteArrayOf(7, 3, i.toByte())
        Function1::class.java -> fun(v: Any?) { answers += v }
        else -> throw AssertionError("HostBridge.Host.${m.name}: parameter $i of type ${type.name} - teach this test that type")
    }

    @Test
    fun everyHostCommandReachesTheEditorThatTookThePage() {
        val warm = EditorWarmup.WarmHost()
        val editor = Editor()
        warm.adopt(editor.host, JSONObject().put("title", "a.docx").put("open", "https://x/xr-io/open/t"))
        val dropped = ArrayList<String>()
        for (m in commands()) {
            if (m.name in NOT_FORWARDED) continue
            val answers = ArrayList<Any?>()
            val args = m.parameterTypes.mapIndexed { i, t -> argument(m, i, t, answers) }
            val before = editor.calls.size
            try {
                m.invoke(warm, *args.toTypedArray())
            } catch (e: InvocationTargetException) {
                throw AssertionError("WarmHost.${m.name} threw", e.targetException)
            }
            val reached = editor.calls.drop(before)
            val want = Call(m.name, args.filterNot { it is Function1<*, *> }.map { if (it is ByteArray) it.toList() else it })
            val callbacks = args.count { it is Function1<*, *> }
            when {
                reached != listOf(want) ->
                    dropped += "${m.name}: the editor got $reached (want [$want]); the page was answered ${answers.map { it ?: "ok" }}"
                answers != List(callbacks) { null } ->
                    dropped += "${m.name}: the page must get the editor's answer once (ok), it got ${answers.map { it ?: "ok" }}"
            }
        }
        assertTrue(
            "WarmHost does not forward every HostBridge.Host command to the editor that took the warm page " +
                "(a document opened from Home then loses that command):\n" + dropped.joinToString("\n"),
            dropped.isEmpty(),
        )
    }

    @Test
    fun theOnlyCommandAWarmPageAnswersItselfIsWarm() {
        val names = commands().map { it.name }.toSet()
        assertTrue("every command left out above is a command of HostBridge.Host: $NOT_FORWARDED / $names", names.containsAll(NOT_FORWARDED))
        assertEquals(setOf("warm"), NOT_FORWARDED)
        // and 'warm' is the page's question for its document: answered with the document the editor handed over
        val warm = EditorWarmup.WarmHost()
        val got = ArrayList<JSONObject?>()
        warm.warm { got += it }
        assertTrue("the page waits until an editor takes it", got.isEmpty() && warm.asked)
        warm.adopt(Editor().host, JSONObject().put("title", "b.docx"))
        assertEquals("b.docx", got.single()?.optString("title"))
    }

    companion object {
        /** answered by the warm page's host itself, never by an editor */
        val NOT_FORWARDED = setOf("warm")
    }
}
