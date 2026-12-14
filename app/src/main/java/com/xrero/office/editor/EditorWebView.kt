package com.xrero.office.editor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.TextAttribute
import android.webkit.WebView
import androidx.annotation.RequiresApi

/**
 * The editors' WebView (EditorEngine.createWebView, EditorWarmup's pre-warmed page). The only difference from a plain
 * WebView is F-011's [LateKeys]: a hardware keyboard's key that the keyboard app answered after Android's 2.5 s wait is
 * typed once - not by the page AND by the keyboard. It notes when each key event leaves for the keyboard
 * ([dispatchKeyEventPreIme]), sees every text call the keyboard makes on the input connection (a wrapper, as
 * RecordingWebView / ImeProbe do: Chromium's ThreadedInputConnectionProxyView asks this view for the connection), and
 * holds a typing key that came back that late until the keyboard types it (then it is dropped) or [LateKeys.GRACE_MS]
 * pass (then it is typed). Keys answered in time, and everything the on-screen keyboard does, pass unchanged.
 */
// ViewConstructor: built in code only (EditorEngine, EditorWarmup), never from a layout
@SuppressLint("ViewConstructor")
internal class EditorWebView(context: Context) : WebView(context) {

    /** the editor's log (EditorEngine sets it; a pre-warmed page has none until an editor takes it) */
    var log: ((String) -> Unit)? = null

    private val lock = Any()
    private val late = LateKeys<KeyEvent>()
    private val ui = Handler(Looper.getMainLooper())
    private val flushNow = Runnable { flush() }

    override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
        synchronized(lock) { late.toKeyboard(event, SystemClock.uptimeMillis()) }
        return super.dispatchKeyEventPreIme(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val typing = event.getUnicodeChar(event.metaState) > 0 && !event.isCtrlPressed && !event.isAltPressed &&
            !event.isMetaPressed
        val decision = synchronized(lock) {
            late.arrived(event, event.keyCode, event.action == KeyEvent.ACTION_DOWN, typing, SystemClock.uptimeMillis())
        }
        return when (decision) {
            LateKeys.Decision.DISPATCH -> super.dispatchKeyEvent(event)
            LateKeys.Decision.DROP -> true
            LateKeys.Decision.HOLD -> {
                if (event.action == KeyEvent.ACTION_DOWN && typing) {
                    log?.invoke("late key: ${KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_")} came " +
                        "${SystemClock.uptimeMillis() - event.eventTime} ms after it was pressed (the keyboard did not " +
                        "answer in time): held until the keyboard types it or ${LateKeys.GRACE_MS} ms")
                }
                flush()
                true
            }
        }
    }

    /** the held keys decided now (main thread); the next decision is scheduled */
    private fun flush() {
        ui.removeCallbacks(flushNow)
        val out = ArrayList<KeyEvent>()
        // [next decision, dropped now, typed late now]
        val r = synchronized(lock) {
            val d0 = late.droppedCount
            val t0 = late.typedLateCount
            val next = late.flush(SystemClock.uptimeMillis()) { out += it }
            longArrayOf(next, (late.droppedCount - d0).toLong(), (late.typedLateCount - t0).toLong())
        }
        if (r[1] > 0) log?.invoke("late key: the keyboard typed it itself - the page's copy dropped (${r[1]})")
        if (r[2] > 0) log?.invoke("late key: the keyboard did not type it - typed by the page (${r[2]})")
        for (e in out) super.dispatchKeyEvent(e)
        if (r[0] >= 0) ui.postAtTime(flushNow, r[0])
    }

    /** the keyboard typed something through the input connection (its thread) */
    private fun keyboardTyped() {
        val holding = synchronized(lock) {
            late.keyboardTyped(SystemClock.uptimeMillis())
            late.holding
        }
        if (holding) ui.post(flushNow)
    }

    override fun onDetachedFromWindow() {
        ui.removeCallbacks(flushNow)
        val out = ArrayList<KeyEvent>()
        synchronized(lock) { late.release { out += it } }
        for (e in out) super.dispatchKeyEvent(e)
        super.onDetachedFromWindow()
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val ic = super.onCreateInputConnection(outAttrs) ?: return null
        return Watched(ic)
    }

    /** the WebView's own input connection, unchanged, telling [keyboardTyped] when the keyboard types */
    private inner class Watched(target: InputConnection) : InputConnectionWrapper(target, false) {
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            keyboardTyped()
            return super.commitText(text, newCursorPosition)
        }

        @RequiresApi(33)
        override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
            keyboardTyped()
            return super.commitText(text, newCursorPosition, textAttribute)
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            keyboardTyped()
            return super.setComposingText(text, newCursorPosition)
        }

        @RequiresApi(33)
        override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
            keyboardTyped()
            return super.setComposingText(text, newCursorPosition, textAttribute)
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) keyboardTyped()
            return super.sendKeyEvent(event)
        }
    }
}
