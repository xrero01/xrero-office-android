package com.xrero.office.editor

import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.bridge.EditorBridge
import com.xrero.office.editor.chrome.bridge.EditorEvent
import com.xrero.office.editor.chrome.bridge.EditorState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import org.json.JSONArray
import org.json.JSONObject

/**
 * INTEGRATION DRY-RUN GLUE (branch integration/dryrun-1 only). Nothing creates this class yet, so it changes no
 * behaviour: it only proves in CI that the engine (feat/engine, [EditorEngine]) can serve the native editor chrome
 * (feat/editor-chrome, [EditorBridge]) through a thin adapter, because the two sides use different types:
 *  - state:  engine Map<String, Any?> (merged diffs, emptied on reload)  ->  chrome EditorState via applyDiff
 *  - events: engine EngineEvent(cmd, param)                              ->  chrome EditorEvent(cmd, param)
 *  - call:   engine done(value, error) with JSONObject / JSONArray       ->  chrome done(CallResult) with Map / List
 * Every other member has the same signature on both sides and is passed through.
 */
internal class EngineEditorBridge(private val engine: EditorEngine, scope: CoroutineScope) : EditorBridge {

    override val state: StateFlow<EditorState> =
        engine.state.map(::toEditorState).stateIn(scope, SharingStarted.Eagerly, toEditorState(engine.state.value))

    override val events: SharedFlow<EditorEvent> =
        engine.events.map { EditorEvent(it.cmd, it.param) }.shareIn(scope, SharingStarted.Eagerly)

    override fun call(body: String, done: ((CallResult) -> Unit)?) {
        if (done == null) engine.call(body, null)
        else engine.call(body) { value, error -> done(CallResult(plain(value), error)) }
    }

    override fun stagePick(name: String, bytes: ByteArray) = engine.stagePick(name, bytes)

    override fun clearStagedPick() = engine.clearStagedPick()

    override fun hideKeyboard() = engine.hideKeyboard()

    override fun focusEditor() = engine.focusEditor()

    override fun requestSave(onlyIfModified: Boolean, done: (() -> Unit)?) = engine.requestSave(onlyIfModified, done)

    override fun typeText(text: String) = engine.typeText(text)

    companion object {
        /** The engine's merged state as the chrome's typed state: a fresh EditorState, so a reload resets both. */
        fun toEditorState(m: Map<String, Any?>): EditorState =
            if (m.isEmpty()) EditorState() else EditorState().applyDiff(JSONObject(m).toString())

        /** org.json values as the plain Kotlin values the chrome's CallResult documents (Map / List / null). */
        fun plain(v: Any?): Any? = when (v) {
            null, JSONObject.NULL -> null
            is JSONObject -> v.keys().asSequence().associateWith { plain(v.opt(it)) }
            is JSONArray -> List(v.length()) { plain(v.opt(it)) }
            else -> v
        }
    }
}
