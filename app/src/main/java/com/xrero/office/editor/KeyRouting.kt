package com.xrero.office.editor

import android.view.KeyEvent

/**
 * F-011: which key events belong to the document while the editor window's focus is NOT on the editor's WebView.
 *
 * The WebView never took the window's focus by itself (only a tap on the page gave it). A hardware keyboard's first
 * typing key - a Chromebook, a tablet keyboard, DeX, Gboard's key events - then left touch mode, Android put the focus on
 * the window's first focusable, the top bar's Back button (Compose), the letters were dropped there and the SPACE /
 * ENTER key-up clicked Back: the editor saved and closed under the user's typing (runs 47647234783, 47762374837). The
 * editor now takes the focus when the window gets it and as its page loads (EditorActivity.focusEditorView) and,
 * whatever else moves the focus out of it, EditorActivity.dispatchKeyEvent asks [KeyRouter] before each key whether to
 * move it back first.
 *
 * Pure (key codes, no framework calls): JVM-tested in KeyRoutingTest.
 */
internal object KeyRouting {

    enum class Kind {
        /** a character, Delete, Home / End, Page Up / Down: always the document's (a button does nothing with them) */
        TYPING,
        /** Space, Enter, D-pad centre: the document's, unless the user moved the keyboard focus to a control on purpose */
        ACTIVATE,
        /** Tab and the arrows while the focus is outside the document: the framework's focus navigation */
        NAVIGATION,
        /** modifiers alone, Back, Escape, system / media / volume keys: left where Android sends them */
        OTHER,
    }

    /** [printing] = KeyEvent.isPrintingKey (the key's label is a glyph), [unicodeChar] = KeyEvent.getUnicodeChar */
    fun kind(keyCode: Int, printing: Boolean, unicodeChar: Int): Kind = when (keyCode) {
        KeyEvent.KEYCODE_TAB,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        -> Kind.NAVIGATION
        KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER,
        -> Kind.ACTIVATE
        KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_INSERT,
        -> Kind.TYPING
        in NOT_FOR_THE_DOCUMENT -> Kind.OTHER
        else -> if (printing || unicodeChar > 0) Kind.TYPING else Kind.OTHER
    }

    /**
     * Modifiers alone (the key after them decides; its event carries their meta state), Back / Escape / Menu, and
     * the system's own keys. Never moved to the document.
     */
    private val NOT_FOR_THE_DOCUMENT = setOf(
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT, KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT,
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT, KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT,
        KeyEvent.KEYCODE_FUNCTION, KeyEvent.KEYCODE_SYM, KeyEvent.KEYCODE_CAPS_LOCK, KeyEvent.KEYCODE_NUM_LOCK,
        KeyEvent.KEYCODE_SCROLL_LOCK, KeyEvent.KEYCODE_LANGUAGE_SWITCH,
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_HOME,
        KeyEvent.KEYCODE_APP_SWITCH, KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_STOP,
        KeyEvent.KEYCODE_BRIGHTNESS_UP, KeyEvent.KEYCODE_BRIGHTNESS_DOWN, KeyEvent.KEYCODE_SYSRQ, KeyEvent.KEYCODE_BREAK,
    )
}

/**
 * The per-window decision of EditorActivity.dispatchKeyEvent (main thread): before a key is dispatched, does the
 * focus move to the editor's WebView? O(1), no allocation, no bridge call - it runs for every key event.
 *
 * Keyboard access to the top bar stays: once the user moves the focus with Tab / the arrows while it is outside the
 * document, Space / Enter press the control the focus is on (Android's keyboard navigation), until a touch or a key that
 * types puts the focus back in the document.
 */
internal class KeyRouter {
    /** the user moved the keyboard focus through the chrome on purpose (Tab / arrows outside the document) */
    var chromeByKeyboard = false
        private set

    /**
     * True when the focus must move to the editor before [kind] is dispatched. [editorFocused] = the WebView has the
     * focus now; [down] = ACTION_DOWN. Call [movedToEditor] when the move happened.
     */
    fun toEditor(kind: KeyRouting.Kind, down: Boolean, editorFocused: Boolean): Boolean {
        if (editorFocused) {
            chromeByKeyboard = false
            return false
        }
        return when (kind) {
            KeyRouting.Kind.TYPING -> true
            KeyRouting.Kind.ACTIVATE -> !chromeByKeyboard
            KeyRouting.Kind.NAVIGATION -> {
                if (down) chromeByKeyboard = true
                false
            }
            KeyRouting.Kind.OTHER -> false
        }
    }

    /** the focus is in the document again (moved there by [toEditor], or the editor took it) */
    fun movedToEditor() {
        chromeByKeyboard = false
    }

    /** a touch: the user is not navigating by keyboard any more */
    fun touched() {
        chromeByKeyboard = false
    }
}
