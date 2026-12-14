package com.xrero.office.editor

import com.xrero.office.editor.LateKeys.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * F-011: a key the keyboard app answered after Android's 2.5 s wait is typed once (EditorWebView). The device half - a
 * test keyboard that answers every key 3 s late and types it (h5) or leaves it to the app (h6) - is LifecycleTest#h5 /
 * h6; Gboard's own case ('KK22', build 49178052359) is LifecycleTest#h.
 */
class LateKeysTest {

    private class Ev(val name: String) { override fun toString() = name }

    private val k = LateKeys<Ev>(graceMs = 2000)
    private val typed = ArrayList<String>()
    private fun flush(now: Long) = k.flush(now) { typed += it.name }

    /** the key went to the keyboard at [sent] and came back to the page at [back] */
    private fun key(e: Ev, code: Int, down: Boolean, sent: Long, back: Long, typing: Boolean = true): Decision {
        k.toKeyboard(e, sent)
        return k.arrived(e, code, down, typing, back)
    }

    @Test
    fun aKeyAnsweredInTimeIsThePagesAtOnce() {
        assertEquals(Decision.DISPATCH, key(Ev("K"), 39, true, 1000, 1030))
        assertEquals(Decision.DISPATCH, key(Ev("K up"), 39, false, 1040, 1050))
        assertEquals("a key the page dispatched as it came (not held)", -1L, flush(1100))
        assertEquals(0, k.heldCount)
    }

    @Test
    fun aLateKeyTheKeyboardTypesAfterwardsIsDroppedWithItsKeyUp() {
        assertEquals(Decision.HOLD, key(Ev("K"), 39, true, 1000, 3510))
        assertEquals("waits for the keyboard", 5510L, flush(3510))
        k.keyboardTyped(4000)                                 // the keyboard's commitText("K")
        assertEquals(-1L, flush(4000))
        assertEquals("the page's copy dropped", emptyList<String>(), typed)
        assertEquals("its key-up too", Decision.DROP, key(Ev("K up"), 39, false, 4010, 4020))
        assertEquals(1, k.droppedCount)
    }

    @Test
    fun theKeyboardTypedItBeforeThePageGotTheKey() {
        // Gboard decoded the K at 34.589, Android gave up waiting at 36.037 (build 49178052359): the keyboard's text
        // call comes before the page gets the key
        val e = Ev("K")
        k.toKeyboard(e, 1000)
        k.keyboardTyped(1500)
        assertEquals(Decision.HOLD, k.arrived(e, 39, true, true, 3510))
        assertEquals(-1L, flush(3510))
        assertEquals(emptyList<String>(), typed)
    }

    @Test
    fun aLateKeyTheKeyboardLeftIsTypedAfterTheGraceInOrder() {
        assertEquals(Decision.HOLD, key(Ev("K"), 39, true, 1000, 3510))
        // its key-up and the next key come while it is held: they wait behind it
        assertEquals(Decision.HOLD, key(Ev("K up"), 39, false, 3520, 4010))
        assertEquals(Decision.HOLD, key(Ev("1"), 8, true, 4020, 4030))
        assertEquals(5510L, flush(4030))
        assertEquals(emptyList<String>(), typed)
        assertEquals(-1L, flush(5510))
        assertEquals("typed once, in order", listOf("K", "K up", "1"), typed)
        assertEquals(1, k.typedLateCount)
    }

    @Test
    fun aKeyboardTextCallFromBeforeTheKeyLeftDoesNotAnswerForIt() {
        k.keyboardTyped(900)                                  // the previous word, typed before this key went out
        assertEquals(Decision.HOLD, key(Ev("K"), 39, true, 1000, 3510))
        assertEquals(5510L, flush(3600))
        assertEquals(-1L, flush(5600))
        assertEquals(listOf("K"), typed)
    }

    @Test
    fun oneKeyboardTextCallAnswersForOneLateKeyOnly() {
        assertEquals(Decision.HOLD, key(Ev("K"), 39, true, 1000, 3510))
        assertEquals(Decision.HOLD, key(Ev("2"), 9, true, 1010, 3600))   // late too (behind the K)
        k.keyboardTyped(3700)                                 // the keyboard typed the K
        assertEquals(5600L, flush(3700))
        assertEquals(-1L, flush(5600))
        assertEquals("the K was the keyboard's; the 2 had no text call of its own: the page types it", listOf("2"), typed)
    }

    @Test
    fun keysThatTypeNothingAreNeverHeldByThemselves() {
        // Backspace / arrows / Shift (typing = false) late: dispatched as they come
        assertEquals(Decision.DISPATCH, key(Ev("DEL"), 67, true, 1000, 3600, typing = false))
        assertEquals(Decision.DISPATCH, key(Ev("SHIFT"), 59, true, 1000, 3600, typing = false))
    }

    @Test
    fun aKeyThePageGetsWithoutTheKeyboardStageIsNotLate() {
        // a key event the app dispatches itself (never went to the keyboard): no record, never held
        assertEquals(Decision.DISPATCH, k.arrived(Ev("A"), 29, true, true, 99_000))
    }

    @Test
    fun aNewPressOfADroppedKeyIsThePagesAgain() {
        assertEquals(Decision.HOLD, key(Ev("K"), 39, true, 1000, 3510))
        k.keyboardTyped(3600)
        flush(3600)                                           // dropped; the keyboard took its key-up (never comes)
        assertEquals(Decision.DISPATCH, key(Ev("K2"), 39, true, 9000, 9010))
        assertEquals("the key-up of the new press is not dropped", Decision.DISPATCH, key(Ev("K2 up"), 39, false, 9020, 9030))
    }

    @Test
    fun releaseTypesEverythingHeldInOrder() {
        assertEquals(Decision.HOLD, key(Ev("K"), 39, true, 1000, 3510))
        assertEquals(Decision.HOLD, key(Ev("1"), 8, true, 3600, 3610))
        k.release { typed += it.name }
        assertEquals(listOf("K", "1"), typed)
        assertEquals(false, k.holding)
    }
}
