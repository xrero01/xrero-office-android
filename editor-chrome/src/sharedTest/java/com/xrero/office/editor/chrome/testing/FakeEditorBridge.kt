package com.xrero.office.editor.chrome.testing

import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.bridge.EditorBridge
import com.xrero.office.editor.chrome.bridge.EditorEvent
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.SaveOutcome
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A test double of [EditorBridge] (Compose UI tests, screenshot tests; test sources only, never in the app's code or
 * the release AAR): records every JavaScript body the chrome sends, answers from scripted replies, and lets the test
 * push state diffs and editor events the way the real bridge does. Main thread only. Holds no web view, runs no script.
 */
class FakeEditorBridge(initial: EditorState = EditorState()) : EditorBridge {
    private val stateFlow = MutableStateFlow(initial)
    private val eventFlow = MutableSharedFlow<EditorEvent>(extraBufferCapacity = 256)

    override val state: StateFlow<EditorState> get() = stateFlow
    override val events: SharedFlow<EditorEvent> get() = eventFlow

    /** Every body passed to [call], in order. */
    val calls = mutableListOf<String>()
    /** Every staged picture (name to size in bytes). */
    val staged = mutableListOf<Pair<String, Int>>()
    var stagedCleared = 0
    var keyboardHidden = 0
    var editorFocused = 0
    var saveRequests = mutableListOf<Boolean>()
    val typed = mutableListOf<String>()

    /**
     * Replies by the hook a body calls: the first key contained in the body wins ("__xrSlideThumbs" -> a JSON
     * string). A body with no matching key gets "ok". A reply may also be computed from the body.
     */
    val replies = LinkedHashMap<String, (String) -> CallResult>()

    fun reply(hook: String, value: Any?) { replies[hook] = { CallResult(value) } }

    override fun call(body: String, done: ((CallResult) -> Unit)?) {
        calls += body
        val r = replies.entries.firstOrNull { body.contains(it.key) }?.value?.invoke(body) ?: CallResult.OK
        done?.invoke(r)
    }

    override fun stagePick(name: String, bytes: ByteArray) { staged += name to bytes.size }
    override fun clearStagedPick() { stagedCleared++ }
    override fun hideKeyboard() { keyboardHidden++ }
    override fun focusEditor() { editorFocused++ }
    /** What the next save requests answer (one by one; [SaveOutcome.Saved] when empty). */
    val saveOutcomes = ArrayDeque<SaveOutcome>()
    /** Saves that wait (the test answers them with [finishSave]); false = answered at once from [saveOutcomes]. */
    var holdSaves = false
    private val heldSaves = ArrayDeque<(SaveOutcome) -> Unit>()

    override fun requestSave(onlyIfModified: Boolean, done: ((SaveOutcome) -> Unit)?) {
        saveRequests += onlyIfModified
        if (holdSaves) { done?.let { heldSaves.addLast(it) }; return }
        done?.invoke(saveOutcomes.removeFirstOrNull() ?: SaveOutcome.Saved)
    }

    /** Answers the oldest held save; false when none was waiting. */
    fun finishSave(outcome: SaveOutcome): Boolean {
        val d = heldSaves.removeFirstOrNull() ?: return false
        d(outcome)
        return true
    }
    override fun typeText(text: String) { typed += text }

    /** A state diff as the editor's hub posts it (a JSON object of changed keys). */
    fun diff(json: String) { stateFlow.value = stateFlow.value.applyDiff(json) }

    fun setState(s: EditorState) { stateFlow.value = s }

    /** An editor command ("ready", "saved", "docinfo" ...) or a log line (`event("log", "save start")`). */
    fun event(cmd: String, param: String = "") { check(eventFlow.tryEmit(EditorEvent(cmd, param))) }

    /** The bodies that called [hook]. */
    fun callsTo(hook: String): List<String> = calls.filter { it.contains(hook) }

    fun clear() { calls.clear() }
}
