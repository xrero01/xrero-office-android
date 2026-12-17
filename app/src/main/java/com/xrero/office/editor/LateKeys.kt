package com.xrero.office.editor

/**
 * F-011: a key a keyboard app (IME) answers after Android stopped waiting for it is typed ONCE.
 *
 * Android hands every key event of a hardware keyboard (a tablet / Chromebook keyboard, DeX, `input` key events) to the
 * keyboard app first and waits 2.5 s for its answer (InputMethodManager INPUT_METHOD_NOT_RESPONDING_TIMEOUT). When the
 * keyboard does not answer in time ("Timeout waiting for IME to handle input event after 2500 ms") Android gives the key
 * to the app, and the late answer is ignored - but a keyboard that was only slow then types the key itself through its
 * input connection: the page had typed it too, the character is doubled. Build 49178052359 (job 151288024913,
 * LifecycleTest#h): Android ANR-killed Gboard during the rotate / fold storm, the new Gboard process was still starting
 * when the K of K22 came (the app "spent 2504ms processing KeyEvent"), the document held 'KK22'.
 *
 * So a typing key that reaches the page that late is HELD instead of typed:
 *  - the keyboard types text after the key went to it (any commit / composing / key call on the input connection):
 *    the keyboard has the key - the held key is dropped (and its key-up);
 *  - nothing from the keyboard for [graceMs] after the key arrived: the keyboard left it, hung or died - the held key
 *    is typed then (as before, only later).
 * While a key is held, every later key event waits behind it, so the order stays. A key the keyboard answered in time
 * never waits: nothing changes for normal typing (the on-screen keyboard sends no key events at all).
 *
 * Pure (no framework calls: [E] is the event, times are uptime ms passed in): JVM-tested in LateKeysTest; the device half
 * is EditorWebView (the clock, the dispatch) and LifecycleTest#h5 / h6 (a keyboard answering 3 s late).
 */
internal class LateKeys<E : Any>(private val graceMs: Long = GRACE_MS) {

    private class PreIme(val event: Any, val at: Long)

    private class Held<E>(val event: E, val keyCode: Int, val down: Boolean, val late: Boolean, val sentAt: Long,
                          val arrivedAt: Long)

    /** events on their way to the keyboard (identity), with the moment they left for it; newest last, bounded */
    private val preIme = ArrayDeque<PreIme>()
    private val held = ArrayDeque<Held<E>>()
    /** the keyboard's text calls on the input connection (uptime ms), newest last, bounded */
    private val imeTexts = ArrayDeque<Long>()
    /** key codes whose key-down was dropped (the keyboard typed it): their key-up is dropped too */
    private val droppedDowns = HashSet<Int>()

    var heldCount = 0
        private set
    var droppedCount = 0
        private set
    var typedLateCount = 0
        private set

    val holding: Boolean get() = held.isNotEmpty()

    /** [event] goes to the keyboard now (View.dispatchKeyEventPreIme: the stage right before the keyboard's) */
    fun toKeyboard(event: Any, at: Long) {
        preIme.removeAll { it.event === event }
        if (preIme.size >= MAX_PRE_IME) preIme.removeFirst()
        preIme.addLast(PreIme(event, at))
    }

    /** the keyboard typed text through the input connection at [at] (any thread: the caller synchronizes) */
    fun keyboardTyped(at: Long) {
        if (imeTexts.size >= MAX_IME_TEXTS) imeTexts.removeFirst()
        imeTexts.addLast(at)
    }

    enum class Decision { DISPATCH, HOLD, DROP }

    /**
     * A key event the keyboard did not take reaches the page at [at]. [typing] = it types a character (Space and Enter
     * too) with no Ctrl / Alt / Meta. DISPATCH = hand it to the page now; HOLD = kept here, [flush] decides; DROP = the
     * key-up of a key the keyboard typed itself.
     */
    fun arrived(event: E, keyCode: Int, down: Boolean, typing: Boolean, at: Long): Decision {
        val pre = preIme.firstOrNull { it.event === event }
        if (pre != null) preIme.remove(pre)
        if (down) droppedDowns.remove(keyCode)              // a new press of that key: its own key-up is the page's
        val late = down && typing && pre != null && at - pre.at >= LATE_MS
        if (held.isEmpty() && !late) {
            if (!down && droppedDowns.remove(keyCode)) return Decision.DROP
            return Decision.DISPATCH
        }
        held.addLast(Held(event, keyCode, down, late, pre?.at ?: at, at))
        if (late) heldCount++
        return Decision.HOLD
    }

    /**
     * Decides the held events in order at [now]: each one [dispatch]ed or dropped, until a late key whose keyboard has
     * neither typed nor run out of time. Returns the uptime of the next decision, or -1 when nothing is held.
     */
    fun flush(now: Long, dispatch: (E) -> Unit): Long {
        while (held.isNotEmpty()) {
            val h = held.first()
            if (h.late) {
                // a text call of the keyboard since this key left for it: the keyboard has the key
                val typed = imeTexts.firstOrNull { it >= h.sentAt }
                if (typed != null) {
                    while (imeTexts.isNotEmpty() && imeTexts.first() <= typed) imeTexts.removeFirst()
                    held.removeFirst()
                    droppedDowns += h.keyCode
                    droppedCount++
                    continue
                }
                if (now - h.arrivedAt < graceMs) return h.arrivedAt + graceMs
                held.removeFirst()
                typedLateCount++
                dispatch(h.event)
                continue
            }
            held.removeFirst()
            if (!h.down && droppedDowns.remove(h.keyCode)) continue
            dispatch(h.event)
        }
        // nothing held: the keyboard's older text calls can no longer answer for a key
        while (imeTexts.isNotEmpty() && imeTexts.first() < now - graceMs) imeTexts.removeFirst()
        return -1
    }

    /** everything held is typed now, in order (the page goes away); the keyboard's text calls are forgotten */
    fun release(dispatch: (E) -> Unit) {
        while (held.isNotEmpty()) {
            val h = held.removeFirst()
            if (!h.late && !h.down && droppedDowns.remove(h.keyCode)) continue
            dispatch(h.event)
        }
        imeTexts.clear()
        preIme.clear()
        droppedDowns.clear()
    }

    companion object {
        /** Android's wait for the keyboard's answer is 2500 ms (InputMethodManager); a key that took this long was late */
        const val LATE_MS = 2400L
        /** how long a late key waits for the keyboard to type it before the page types it */
        const val GRACE_MS = 2000L
        private const val MAX_PRE_IME = 32
        private const val MAX_IME_TEXTS = 64
    }
}
