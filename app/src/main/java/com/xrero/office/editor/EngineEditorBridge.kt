package com.xrero.office.editor

import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.bridge.EditorBridge
import com.xrero.office.editor.chrome.bridge.EditorEvent
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.SaveOutcome
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The engine ([EditorEngine]: WebView, xr-bridge-android.js, xr-host.js) as the native editor chrome's
 * [EditorBridge] (module :editor-chrome). The two sides use different types, so this adapter translates:
 *  - state:  each "state" diff the page sends is applied to the chrome's typed [EditorState] as it arrives
 *            (O(changed keys): at most one diff per frame while typing); a new page load starts from EditorState().
 *  - events: engine EngineEvent(cmd, param) -> chrome EditorEvent(cmd, param), buffered, main thread.
 *  - call:   engine done(value, error) with JSONObject / JSONArray -> chrome done(CallResult) with Map / List.
 * Every other member has the same meaning on both sides and is passed through.
 *
 * Create it BEFORE [EditorEngine.start], so the first page load is seen. Main thread only.
 */
internal class EngineEditorBridge(private val engine: EditorEngine) : EditorBridge {

    private val _state = MutableStateFlow(EditorState())
    override val state: StateFlow<EditorState> = _state

    private val _events = MutableSharedFlow<EditorEvent>(extraBufferCapacity = 512)
    override val events: SharedFlow<EditorEvent> = _events

    init {
        engine.stateDiffs = { diff -> _state.value = if (diff == null) EditorState() else _state.value.applyDiff(diff) }
        engine.eventSink = { e -> _events.tryEmit(EditorEvent(e.cmd, e.param)) }
    }

    override fun call(body: String, done: ((CallResult) -> Unit)?) {
        if (done == null) engine.call(body, null)
        else engine.call(body) { value, error -> done(CallResult(plain(value), error)) }
    }

    override fun stagePick(name: String, bytes: ByteArray) = engine.stagePick(name, bytes)

    override fun clearStagedPick() = engine.clearStagedPick()

    override fun hideKeyboard() = engine.hideKeyboard()

    override fun focusEditor() = engine.focusEditor()

    override fun requestSave(onlyIfModified: Boolean, done: ((SaveOutcome) -> Unit)?) = engine.requestSave(onlyIfModified, done)

    override fun typeText(text: String) = engine.typeText(text)

    companion object {
        /** org.json values as the plain Kotlin values the chrome's CallResult documents (Map / List / null). */
        fun plain(v: Any?): Any? = when (v) {
            null, JSONObject.NULL -> null
            is JSONObject -> v.keys().asSequence().associateWith { plain(v.opt(it)) }
            is JSONArray -> List(v.length()) { plain(v.opt(it)) }
            else -> v
        }
    }
}
