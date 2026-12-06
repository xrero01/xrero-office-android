package com.xrero.office.matrix

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import android.widget.FrameLayout
import java.util.Collections

/**
 * A native text field laid over the editor that tells the keyboard exactly what the editor's own field tells it
 * (the EditorInfo read from `dumpsys input_method`: text, web edit text, multi-line, no extract UI, no fullscreen,
 * action NONE) and logs every call the keyboard makes on its input connection. It answers "what does Gboard send
 * for this key?" (commitText, sendKeyEvent, performEditorAction ...) without guessing. Test-only, removed afterwards.
 */
class ImeProbe(private val activity: Activity) {

    val calls: MutableList<String> = Collections.synchronizedList(ArrayList())
    private var field: EditText? = null

    private fun q(s: CharSequence?): String =
        if (s == null) "null" else "'" + s.toString().replace("\n", "\\n") + "'"

    private fun key(e: KeyEvent): String =
        "${KeyEvent.keyCodeToString(e.keyCode)} ${if (e.action == KeyEvent.ACTION_DOWN) "down" else if (e.action == KeyEvent.ACTION_UP) "up" else "a${e.action}"}" +
            " flags=0x${Integer.toHexString(e.flags)}"

    /** adds the field over the top of the screen; its rect on screen */
    fun add(): Rect = Kit.onMain {
        val et = object : EditText(activity) {
            override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
                val ic = super.onCreateInputConnection(outAttrs) ?: return null
                calls += "onCreateInputConnection inputType=0x${Integer.toHexString(outAttrs.inputType)} imeOptions=0x${Integer.toHexString(outAttrs.imeOptions)}"
                return object : InputConnectionWrapper(ic, true) {
                    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        calls += "commitText(${q(text)})"; return super.commitText(text, newCursorPosition)
                    }
                    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        calls += "setComposingText(${q(text)})"; return super.setComposingText(text, newCursorPosition)
                    }
                    override fun finishComposingText(): Boolean {
                        calls += "finishComposingText()"; return super.finishComposingText()
                    }
                    override fun sendKeyEvent(event: KeyEvent): Boolean {
                        calls += "sendKeyEvent(${key(event)})"; return super.sendKeyEvent(event)
                    }
                    override fun performEditorAction(editorAction: Int): Boolean {
                        calls += "performEditorAction($editorAction)"; return super.performEditorAction(editorAction)
                    }
                    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                        calls += "deleteSurroundingText($beforeLength,$afterLength)"; return super.deleteSurroundingText(beforeLength, afterLength)
                    }
                    override fun setComposingRegion(start: Int, end: Int): Boolean {
                        calls += "setComposingRegion($start,$end)"; return super.setComposingRegion(start, end)
                    }
                    override fun performContextMenuAction(id: Int): Boolean {
                        calls += "performContextMenuAction($id)"; return super.performContextMenuAction(id)
                    }
                }
            }
        }
        // what the editor's #area_id gives the keyboard (inputType=0x200a1 imeOptions=0x12000001 on API 34)
        et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        et.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        et.setTextColor(Color.BLACK)
        et.setBackgroundColor(Color.rgb(255, 246, 192))
        et.gravity = Gravity.TOP or Gravity.START
        val h = (activity.resources.displayMetrics.heightPixels * 0.16).toInt()
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h, Gravity.TOP)
        lp.topMargin = (activity.resources.displayMetrics.heightPixels * 0.12).toInt()
        activity.addContentView(et, lp)
        field = et
        Rect()
    }.let {
        Kit.sleep(600)
        bounds()
    }

    fun bounds(): Rect = Kit.onMain {
        val et = field
        if (et == null) Rect() else {
            val loc = IntArray(2)
            et.getLocationOnScreen(loc)
            Rect(loc[0], loc[1], loc[0] + et.width, loc[1] + et.height)
        }
    }

    fun text(): String = Kit.onMain { field?.text?.toString() ?: "" }

    fun focused(): Boolean = Kit.onMain { field?.hasFocus() == true }

    fun remove() {
        Kit.onMain {
            field?.let { (it.parent as? ViewGroup)?.removeView(it) }
            field = null
        }
    }
}
