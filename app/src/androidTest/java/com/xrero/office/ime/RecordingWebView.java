package com.xrero.office.ime;

import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.inputmethod.CorrectionInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.TextAttribute;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Record mode (plan M1: "record the exact sequences Gboard, Samsung Keyboard and SwiftKey send, on a real device,
 * once"): the editor WebView with its InputConnection wrapped, so every call the device's OWN keyboard makes is
 * logged - same format as KeyboardPlayer's log ([ms, name, args..., "=result"]) - and can go into the corpus as an
 * "ic" action unchanged. Only used with `-e record <seconds>`; the replay never wraps anything.
 *
 * WebView builds its InputConnection through Chromium's ThreadedInputConnectionProxyView, which calls back into this
 * view's onCreateInputConnection on the IME thread, so the wrapper sees the calls on the thread the keyboard uses.
 */
final class RecordingWebView extends WebView {
    final JSONArray calls = new JSONArray();
    final JSONArray editorInfos = new JSONArray();
    private final long t0 = SystemClock.uptimeMillis();

    RecordingWebView(Context c) { super(c); }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        InputConnection ic = super.onCreateInputConnection(outAttrs);
        synchronized (calls) {
            try {
                editorInfos.put(new JSONObject().put("t", SystemClock.uptimeMillis() - t0)
                        .put("inputType", Integer.toHexString(outAttrs.inputType))
                        .put("imeOptions", Integer.toHexString(outAttrs.imeOptions))
                        .put("initialSel", outAttrs.initialSelStart + "," + outAttrs.initialSelEnd)
                        .put("connection", ic == null ? "null" : ic.getClass().getName()));
            } catch (Exception ignored) { }
        }
        return ic == null ? null : new Logging(ic);
    }

    private void log(String name, Object ret, Object... args) {
        JSONArray a = new JSONArray();
        a.put(SystemClock.uptimeMillis() - t0);
        a.put(name);
        for (Object o : args) a.put(o == null ? JSONObject.NULL : o);
        a.put("=" + ret);
        synchronized (calls) { if (calls.length() < 20000) calls.put(a); }
    }

    private static String s(CharSequence c) { return c == null ? null : c.toString(); }

    private final class Logging extends InputConnectionWrapper {
        Logging(InputConnection target) { super(target, false); }

        @Override public boolean commitText(CharSequence t, int p) { boolean r = super.commitText(t, p); log("commitText", r, s(t), p); return r; }
        @Override public boolean setComposingText(CharSequence t, int p) { boolean r = super.setComposingText(t, p); log("setComposingText", r, s(t), p); return r; }
        @Override public boolean setComposingRegion(int a, int b) { boolean r = super.setComposingRegion(a, b); log("setComposingRegion", r, a, b); return r; }
        @Override public boolean finishComposingText() { boolean r = super.finishComposingText(); log("finishComposingText", r); return r; }
        @Override public boolean deleteSurroundingText(int a, int b) { boolean r = super.deleteSurroundingText(a, b); log("deleteSurroundingText", r, a, b); return r; }
        @Override public boolean deleteSurroundingTextInCodePoints(int a, int b) { boolean r = super.deleteSurroundingTextInCodePoints(a, b); log("deleteSurroundingTextInCodePoints", r, a, b); return r; }
        @Override public boolean setSelection(int a, int b) { boolean r = super.setSelection(a, b); log("setSelection", r, a, b); return r; }
        @Override public boolean beginBatchEdit() { boolean r = super.beginBatchEdit(); log("beginBatchEdit", r); return r; }
        @Override public boolean endBatchEdit() { boolean r = super.endBatchEdit(); log("endBatchEdit", r); return r; }
        @Override public boolean performEditorAction(int a) { boolean r = super.performEditorAction(a); log("performEditorAction", r, a); return r; }
        @Override public boolean performContextMenuAction(int id) { boolean r = super.performContextMenuAction(id); log("performContextMenuAction", r, id); return r; }
        @Override public boolean commitCorrection(CorrectionInfo c) { boolean r = super.commitCorrection(c); log("commitCorrection", r, c == null ? null : c.toString()); return r; }
        @Override public boolean performPrivateCommand(String a, Bundle d) { boolean r = super.performPrivateCommand(a, d); log("performPrivateCommand", r, a); return r; }
        @Override public CharSequence getTextBeforeCursor(int n, int f) { CharSequence r = super.getTextBeforeCursor(n, f); log("getTextBeforeCursor", s(r), n, f); return r; }
        @Override public CharSequence getTextAfterCursor(int n, int f) { CharSequence r = super.getTextAfterCursor(n, f); log("getTextAfterCursor", s(r), n, f); return r; }
        @Override public CharSequence getSelectedText(int f) { CharSequence r = super.getSelectedText(f); log("getSelectedText", s(r), f); return r; }
        @Override public boolean sendKeyEvent(KeyEvent e) {
            boolean r = super.sendKeyEvent(e);
            log("sendKeyEvent", r, (e.getAction() == KeyEvent.ACTION_DOWN ? "down " : e.getAction() == KeyEvent.ACTION_UP ? "up " : "")
                    + KeyEvent.keyCodeToString(e.getKeyCode()).replace("KEYCODE_", ""), e.getFlags());
            return r;
        }
        // Android 13+: keyboards may use the TextAttribute overloads; InputConnectionWrapper forwards them straight to
        // the target, so they are logged here too
        @Override public boolean commitText(CharSequence t, int p, TextAttribute a) {
            boolean r = Build.VERSION.SDK_INT >= 33 && super.commitText(t, p, a); log("commitText", r, s(t), p); return r;
        }
        @Override public boolean setComposingText(CharSequence t, int p, TextAttribute a) {
            boolean r = Build.VERSION.SDK_INT >= 33 && super.setComposingText(t, p, a); log("setComposingText", r, s(t), p); return r;
        }
        @Override public boolean setComposingRegion(int x, int y, TextAttribute a) {
            boolean r = Build.VERSION.SDK_INT >= 33 && super.setComposingRegion(x, y, a); log("setComposingRegion", r, x, y); return r;
        }
    }
}
