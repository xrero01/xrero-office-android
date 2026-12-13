package com.xrero.office.editor

import android.view.KeyEvent
import com.xrero.office.editor.KeyRouting.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-011: which keys move the window's focus to the editor's WebView before they are dispatched (EditorActivity.
 * dispatchKeyEvent). The device half - the keys of a keyboard with no tap on the page, in touch mode, keyboard mode and
 * with the top bar holding the default focus, then through rotations / folds - is LifecycleTest#h0 / h0ar / h1 / h2 / h.
 */
class KeyRoutingTest {

    private fun printable(c: Char) = KeyRouting.kind(KeyEvent.KEYCODE_A, printing = true, unicodeChar = c.code)

    @Test
    fun aKeyThatTypesIsTheDocuments() {
        assertEquals(Kind.TYPING, printable('a'))
        assertEquals("an Arabic letter (its key code is the Latin key's)", Kind.TYPING,
            KeyRouting.kind(KeyEvent.KEYCODE_H, printing = true, unicodeChar = 'ا'.code))
        assertEquals("a digit", Kind.TYPING, KeyRouting.kind(KeyEvent.KEYCODE_5, printing = true, unicodeChar = '5'.code))
        assertEquals("a key with no label that still types", Kind.TYPING,
            KeyRouting.kind(KeyEvent.KEYCODE_UNKNOWN, printing = false, unicodeChar = 'é'.code))
        for (k in listOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_MOVE_HOME,
                KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_INSERT)) {
            assertEquals("editing key $k", Kind.TYPING, KeyRouting.kind(k, printing = false, unicodeChar = 0))
        }
    }

    @Test
    fun spaceAndEnterActivateAndTabAndArrowsNavigate() {
        // Space is a printing key with a character: it must still be ACTIVATE (it is the key that clicked Back)
        assertEquals(Kind.ACTIVATE, KeyRouting.kind(KeyEvent.KEYCODE_SPACE, printing = true, unicodeChar = ' '.code))
        assertEquals(Kind.ACTIVATE, KeyRouting.kind(KeyEvent.KEYCODE_ENTER, printing = false, unicodeChar = '\n'.code))
        assertEquals(Kind.ACTIVATE, KeyRouting.kind(KeyEvent.KEYCODE_NUMPAD_ENTER, printing = false, unicodeChar = '\n'.code))
        assertEquals(Kind.ACTIVATE, KeyRouting.kind(KeyEvent.KEYCODE_DPAD_CENTER, printing = false, unicodeChar = 0))
        assertEquals(Kind.NAVIGATION, KeyRouting.kind(KeyEvent.KEYCODE_TAB, printing = false, unicodeChar = '\t'.code))
        for (k in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT)) {
            assertEquals("arrow $k", Kind.NAVIGATION, KeyRouting.kind(k, printing = false, unicodeChar = 0))
        }
    }

    @Test
    fun modifiersBackAndSystemKeysAreLeftAlone() {
        for (k in listOf(KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_ALT_RIGHT,
                KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_CAPS_LOCK, KeyEvent.KEYCODE_LANGUAGE_SWITCH,
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_HOME,
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_POWER)) {
            assertEquals("key $k", Kind.OTHER, KeyRouting.kind(k, printing = false, unicodeChar = 0))
        }
        assertEquals("a function key", Kind.OTHER, KeyRouting.kind(KeyEvent.KEYCODE_F5, printing = false, unicodeChar = 0))
    }

    @Test
    fun theFirstKeysWithTheFocusOnTheBarGoToTheDocument() {
        val r = KeyRouter()
        // the case of runs 47647234783 / 47762374837: letters, then Space - none of them may stay on the Back button
        assertTrue(r.toEditor(Kind.TYPING, down = true, editorFocused = false))
        assertTrue("Space / Enter with the default focus on the bar", r.toEditor(Kind.ACTIVATE, down = true, editorFocused = false))
        assertTrue("... and its key-up (the up is the click)", r.toEditor(Kind.ACTIVATE, down = false, editorFocused = false))
        assertFalse(r.toEditor(Kind.OTHER, down = true, editorFocused = false))
        assertFalse("nothing moves while the editor has the focus", r.toEditor(Kind.TYPING, down = true, editorFocused = true))
    }

    @Test
    fun aControlReachedWithTheKeyboardKeepsSpaceAndEnter() {
        val r = KeyRouter()
        assertFalse("Tab is the framework's", r.toEditor(Kind.NAVIGATION, down = true, editorFocused = false))
        assertTrue(r.chromeByKeyboard)
        assertFalse("Enter presses the control the user moved to", r.toEditor(Kind.ACTIVATE, down = true, editorFocused = false))
        assertFalse(r.toEditor(Kind.ACTIVATE, down = false, editorFocused = false))
        assertTrue("a letter still goes to the document", r.toEditor(Kind.TYPING, down = true, editorFocused = false))
        r.movedToEditor()
        assertFalse(r.chromeByKeyboard)
        assertTrue("back in the document: Space is the document's again", r.toEditor(Kind.ACTIVATE, down = true, editorFocused = false))
    }

    @Test
    fun aTouchOrTheEditorsFocusEndsKeyboardNavigation() {
        val r = KeyRouter()
        r.toEditor(Kind.NAVIGATION, down = true, editorFocused = false)
        r.touched()
        assertFalse(r.chromeByKeyboard)
        r.toEditor(Kind.NAVIGATION, down = true, editorFocused = false)
        assertFalse("the arrow's key-up only", r.toEditor(Kind.NAVIGATION, down = false, editorFocused = false))
        assertTrue(r.chromeByKeyboard)
        r.toEditor(Kind.TYPING, down = true, editorFocused = true)
        assertFalse("the editor has the focus again", r.chromeByKeyboard)
    }
}
