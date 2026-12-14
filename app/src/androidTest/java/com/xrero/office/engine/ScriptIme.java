package com.xrero.office.engine;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Test-only keyboard ("Xrero engine test keyboard") for the M1 engine spike: replays a list of InputConnection calls
 * recorded as data (assets/engine/typing-gboard.json, scripts/engine/make_typing_corpus.py) into whatever field has
 * the keyboard - for the editor that is Chromium's InputConnection behind the editors' hidden text field - through
 * the REAL framework path (InputMethodManager), the path Gboard, Samsung Keyboard and SwiftKey use. Same pattern as
 * the Android CTS MockIme: an input method in the test APK, driven by broadcasts from the test.
 *
 * It runs in the test APK's own process (com.xrero.office.test), where the app's libraries (Kotlin, AndroidX) are not
 * on the class path: plain Java, framework APIs only.
 *
 * Broadcasts (explicit, to this package): RUN {token, steps: JSON array, delay: ms between keys} and PING {token};
 * answers (explicit, to com.xrero.office): DONE {token, result: JSON}.
 * A step: ["setComposingText", text, pos] | ["commitText", text, pos] | ["finishComposingText"] |
 * ["beginBatchEdit"] | ["endBatchEdit"] | ["deleteSurroundingText", before, after] | ["setComposingRegion", a, b] |
 * ["key", KEYCODE_NAME, metaState] | ["wait", ms] | ["getTextBeforeCursor", n, 0] | ["getTextAfterCursor", n, 0]
 * (what a keyboard reads before it decides; logged) | ["recompose"] (computed here: the composition goes back on the
 * word the cursor touches, from what the field reports - KeyboardPlayer.recompose). Calls inside a batch edit run
 * back to back (as a real keyboard makes them, in one go); between batches the keyboard waits `delay` ms (a fast
 * typist).
 */
public final class ScriptIme extends InputMethodService {
    static final String TAG = "XrScriptIme";
    static final String ACTION_RUN = "com.xrero.office.engine.ime.RUN";
    static final String ACTION_PING = "com.xrero.office.engine.ime.PING";
    static final String ACTION_DONE = "com.xrero.office.engine.ime.DONE";
    /**
     * KEYS {token, stall: ms, answer: commit | decline}: from now on every typing key event (a character, Space,
     * Enter; no Ctrl / Alt / Meta) that Android hands to this keyboard - a hardware keyboard's keys, `input` key
     * events - keeps the keyboard busy for `stall` ms before it answers, as Gboard does while it rebuilds itself after
     * a rotation / fold or restarts after Android killed it (F-011: build 49178052359, Gboard ANR-killed at 00:03:29,
     * "Timeout waiting for IME to handle input event after 2500 ms" for the K of K22, the document then held 'KK22').
     * commit = it then types the key's character itself (commitText, as Gboard does) and takes the key; decline = it
     * leaves the key to the app (returns false). stall 0 = off (the default: keys are the app's, unchanged).
     */
    static final String ACTION_KEYS = "com.xrero.office.engine.ime.KEYS";

    /** the app under test: this test APK's package without ".test" (com.xrero.office, or com.xrero.office.ci) */
    private String appPackage() {
        String p = getPackageName();
        return p.endsWith(".test") ? p.substring(0, p.length() - ".test".length()) : p;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private EditorInfo info;
    private int startInputs;
    private int run;                         // the running replay (a new RUN cancels the old one)
    private JSONArray events;                // the running replay's call log: framework callbacks go in too
    private long eventsT0;
    private int keyStallMs;                  // KEYS: 0 = off
    private boolean keyCommit = true;        // KEYS: commit (true) or decline (false) after the stall
    private int keysStalled;                 // typing key events answered late since the last KEYS
    private int keysCommitted;               // ... and typed here (commitText returned true)
    private final java.util.HashSet<Integer> keysTaken = new java.util.HashSet<>();   // their key-ups are ours too

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String token = intent.getStringExtra("token");
            if (ACTION_PING.equals(intent.getAction())) {
                done(token, info());
                return;
            }
            if (ACTION_KEYS.equals(intent.getAction())) {
                keyStallMs = Math.max(0, intent.getIntExtra("stall", 0));
                keyCommit = !"decline".equals(intent.getStringExtra("answer"));
                keysStalled = 0;
                keysCommitted = 0;
                keysTaken.clear();
                Log.i(TAG, "keys: stall " + keyStallMs + " ms, then " + (keyCommit ? "commit" : "decline"));
                done(token, info());
                return;
            }
            if (!ACTION_RUN.equals(intent.getAction())) return;
            try {
                JSONArray steps = new JSONArray(intent.getStringExtra("steps"));
                int delay = intent.getIntExtra("delay", 60);
                start(token, steps, delay);
            } catch (Exception e) {
                JSONObject r = new JSONObject();
                try { r.put("ok", false).put("error", String.valueOf(e)); } catch (Exception ignored) { }
                done(token, r);
            }
        }
    };

    // the commands come from the instrumentation in the app's process, so the receiver is exported; before API 33
    // there is no flag to pass (this plain-framework class cannot use ContextCompat: no androidx in this process)
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override
    public void onCreate() {
        super.onCreate();
        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_RUN);
        f.addAction(ACTION_PING);
        f.addAction(ACTION_KEYS);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(receiver, f);
        Log.i(TAG, "created");
    }

    @Override
    public void onDestroy() {
        try { unregisterReceiver(receiver); } catch (Exception ignored) { }
        run++;
        super.onDestroy();
    }

    /** a plain strip in place of keys (the window insets of a real keyboard) */
    @Override
    public View onCreateInputView() {
        TextView v = new TextView(this);
        v.setText("Xrero engine test keyboard");
        v.setGravity(Gravity.CENTER);
        v.setBackgroundColor(Color.rgb(0x2B, 0x31, 0x33));
        v.setTextColor(Color.WHITE);
        v.setHeight((int) (200 * getResources().getDisplayMetrics().density));
        return v;
    }

    @Override
    public boolean onEvaluateFullscreenMode() { return false; }

    /**
     * KEYS (see ACTION_KEYS): a typing key event answered after Android's 2.5 s wait for the keyboard
     * (InputMethodManager: "Timeout waiting for IME to handle input event"). The main thread is busy for the stall, as
     * a keyboard that is rebuilding itself is; Android then gives the key to the app, and the late answer is ignored.
     */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int stall = keyStallMs;
        int ch = event.getUnicodeChar(event.getMetaState());
        if (stall <= 0 || ch <= 0 || event.isCtrlPressed() || event.isAltPressed() || event.isMetaPressed()) {
            return super.onKeyDown(keyCode, event);
        }
        SystemClock.sleep(stall);
        keysStalled++;
        if (!keyCommit) {
            Log.i(TAG, "keys: " + KeyEvent.keyCodeToString(keyCode) + " answered after " + stall + " ms: declined");
            return false;
        }
        InputConnection ic = getCurrentInputConnection();
        boolean typed = ic != null && ic.commitText(new String(Character.toChars(ch)), 1);
        if (typed) keysCommitted++;
        keysTaken.add(keyCode);
        Log.i(TAG, "keys: " + KeyEvent.keyCodeToString(keyCode) + " answered after " + stall + " ms: commitText=" + typed);
        return true;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keysTaken.remove(keyCode)) return true;          // the key this keyboard typed: its key-up is its own
        return super.onKeyUp(keyCode, event);
    }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        info = attribute;
        startInputs++;
        event("@startInput", restarting, attribute != null ? attribute.initialSelStart : -1,
              attribute != null ? attribute.initialSelEnd : -1, attribute != null ? attribute.inputType : -1);
    }

    @Override
    public void onFinishInput() {
        event("@finishInput");
        super.onFinishInput();
    }

    /**
     * What the editor reports back after each call (Chromium's ImeAdapter -> InputMethodManager.updateSelection):
     * the selection and the composing span. A real keyboard (LatinIME / Gboard) watches these to notice when the
     * editor ended its composition; recorded here next to the calls, so a lost or doubled character can be traced.
     */
    @Override
    public void onUpdateSelection(int oldSelStart, int oldSelEnd, int newSelStart, int newSelEnd,
                                  int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd);
        event("@sel", newSelStart, newSelEnd, candidatesStart, candidatesEnd);
    }

    /** a framework callback into the running replay's log: [name, values..., ms since the replay started] */
    private void event(String name, Object... values) {
        JSONArray log = events;
        if (log == null) return;
        JSONArray e = new JSONArray();
        e.put(name);
        for (Object v : values) e.put(v);
        e.put(SystemClock.uptimeMillis() - eventsT0);
        log.put(e);
    }

    private JSONObject info() {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true).put("startInputs", startInputs).put("connection", getCurrentInputConnection() != null)
                .put("package", info != null ? String.valueOf(info.packageName) : "")
                .put("inputType", info != null ? info.inputType : 0)
                .put("imeOptions", info != null ? info.imeOptions : 0)
                .put("initialSel", info != null ? info.initialSelStart + "," + info.initialSelEnd : "")
                .put("shown", isInputViewShown())
                .put("keyStallMs", keyStallMs).put("keyAnswer", keyCommit ? "commit" : "decline")
                .put("keysStalled", keysStalled).put("keysCommitted", keysCommitted);
        } catch (Exception ignored) { }
        return o;
    }

    private void start(String token, JSONArray steps, int delay) {
        final int me = ++run;
        final JSONArray calls = new JSONArray();
        final long t0 = SystemClock.uptimeMillis();
        events = calls;
        eventsT0 = t0;
        final int[] at = {0};
        final int[] depth = {0};
        final Runnable[] next = new Runnable[1];
        next[0] = new Runnable() {
            @Override
            public void run() {
                if (me != run) return;                                   // replaced by a newer RUN
                if (at[0] >= steps.length()) {
                    final long ms = SystemClock.uptimeMillis() - t0;
                    // the editor's last selection updates arrive after the last call: keep recording for a moment
                    main.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (events == calls) events = null;
                            JSONObject r = new JSONObject();
                            try {
                                r.put("ok", true).put("steps", steps.length()).put("ms", ms)
                                    .put("calls", calls).put("info", info());
                            } catch (Exception ignored) { }
                            done(token, r);
                        }
                    }, 300);
                    return;
                }
                JSONArray s = steps.optJSONArray(at[0]++);
                String op = s == null ? "" : s.optString(0);
                InputConnection ic = getCurrentInputConnection();
                long wait = depth[0] > 0 ? 0 : delay;
                Object res;
                if (ic == null && !"wait".equals(op)) {
                    res = "no input connection";
                } else {
                    switch (op) {
                        case "setComposingText": res = ic.setComposingText(s.optString(1), s.optInt(2, 1)); break;
                        case "commitText": res = ic.commitText(s.optString(1), s.optInt(2, 1)); break;
                        case "finishComposingText": res = ic.finishComposingText(); break;
                        case "beginBatchEdit": depth[0]++; res = ic.beginBatchEdit(); wait = 0; break;
                        case "endBatchEdit":
                            depth[0] = Math.max(0, depth[0] - 1);
                            res = ic.endBatchEdit();
                            wait = depth[0] > 0 ? 0 : delay;
                            break;
                        case "deleteSurroundingText": res = ic.deleteSurroundingText(s.optInt(1), s.optInt(2)); break;
                        case "setComposingRegion": res = ic.setComposingRegion(s.optInt(1), s.optInt(2)); break;
                        // what a keyboard reads before it decides (Samsung: before every backspace); logged, as text
                        case "getTextBeforeCursor": res = str(ic.getTextBeforeCursor(s.optInt(1, 1), s.optInt(2, 0))); break;
                        case "getTextAfterCursor": res = str(ic.getTextAfterCursor(s.optInt(1, 1), s.optInt(2, 0))); break;
                        case "recompose": res = recompose(ic); break;
                        case "key": {
                            int code = KeyEvent.keyCodeFromString(s.optString(1));
                            int meta = s.optInt(2, 0);
                            long now = SystemClock.uptimeMillis();
                            boolean a = ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta));
                            boolean b = ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta));
                            res = a && b;
                            break;
                        }
                        // the keyboard's own Paste key / clipboard chip (Chromium: ImeAdapter -> WebContents.paste)
                        case "paste": res = ic.performContextMenuAction(android.R.id.paste); break;
                        case "wait": res = true; wait = s.optLong(1, 100); break;
                        default: res = "unknown op";
                    }
                }
                JSONArray c = new JSONArray();
                c.put(op);
                for (int i = 1; s != null && i < s.length(); i++) c.put(s.opt(i));
                c.put(res);
                c.put(SystemClock.uptimeMillis() - t0);
                calls.put(c);
                main.postDelayed(this, wait);
            }
        };
        main.post(next[0]);
    }

    private static String str(CharSequence t) { return t == null ? "null" : "=" + t; }

    /**
     * After a backspace that removed a separator, the word the cursor now touches becomes the composition again: the
     * keyboard reads the field (text after, the last 48 characters before, the absolute cursor) and calls
     * setComposingRegion over that word - exactly KeyboardPlayer.recompose (LatinIME restartSuggestionsOnWordTouchedByCursor,
     * the corpus's Samsung / AOSP models). Computed from what THIS field reports, so the replay follows the real editor.
     */
    private static String recompose(InputConnection ic) {
        CharSequence after = ic.getTextAfterCursor(1, 0);
        if (after != null && after.length() > 0 && isWordChar(Character.codePointAt(after, 0))) return "none (inside a word)";
        CharSequence t = ic.getTextBeforeCursor(48, 0);
        if (t == null) return "none (no text)";
        int e = t.length(), b = e;
        while (b > 0) {
            int cp = Character.codePointBefore(t, b);
            if (!isWordChar(cp)) break;
            b -= Character.charCount(cp);
        }
        if (b == e) return "none (no word before '" + t + "')";
        int len = e - b;
        int cur;
        android.view.inputmethod.ExtractedText et = ic.getExtractedText(new android.view.inputmethod.ExtractedTextRequest(), 0);
        if (et != null && et.selectionEnd >= 0) cur = et.startOffset + et.selectionEnd;
        else cur = t.length();
        boolean r = ic.setComposingRegion(cur - len, cur);
        return "setComposingRegion(" + (cur - len) + "," + cur + ")=" + r + " over '" + t.subSequence(b, e) + "'";
    }

    /** KeyboardPlayer.isWordChar: letters, combining marks (harakat) and the tatweel. */
    private static boolean isWordChar(int cp) {
        if (Character.isLetter(cp)) return true;
        int t = Character.getType(cp);
        return t == Character.NON_SPACING_MARK || t == Character.COMBINING_SPACING_MARK || cp == 0x0640;
    }

    private void done(String token, JSONObject result) {
        Intent i = new Intent(ACTION_DONE).setPackage(appPackage()).putExtra("token", token).putExtra("result", result.toString());
        sendBroadcast(i);
    }
}
