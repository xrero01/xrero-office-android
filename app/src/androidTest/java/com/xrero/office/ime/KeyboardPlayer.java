package com.xrero.office.ime;

import android.os.Handler;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Plays one corpus sequence through the focused field's InputConnection, the way a soft keyboard does.
 *
 * A sequence is a list of USER actions (type letters, space, a suggestion tap, a swipe word, backspace, Enter, an
 * emoji ...). A keyboard MODEL (corpus.json "models") turns each action into InputConnection calls with that
 * keyboard's documented rules, deciding from what the field reports (getTextBeforeCursor, onUpdateSelection) exactly
 * like a real keyboard does - so the editor gets the calls a real keyboard would send to IT, given ITS state, and a
 * native EditText (the control) gets the calls the same keyboard sends to a native field. The rules are derived from
 * AOSP LatinIME's InputLogic (the open-source ancestor of Gboard); see docs/ime/KEYBOARD-CORPUS.md for every source.
 *
 * Each user action runs inside beginBatchEdit / endBatchEdit (LatinIME wraps every key the same way). Every call is
 * logged with its time, arguments and return value: the log is the "recorded" InputConnection sequence.
 *
 * Like a real keyboard, the player reads the focused field's EditorInfo (inputType, imeOptions, initial selection) and
 * applies LatinIME's rules for it (InputAttributes / InputTypeUtils, corpus sources S11 / S12): no autocorrection (and so
 * no "undo autocorrection" on Backspace) in a WEB_EDIT_TEXT field without TYPE_TEXT_FLAG_AUTO_CORRECT - the editor's
 * textarea is exactly that (inputType 0x200a1) - no composing without suggestions, the Enter key's editor action. A
 * model whose keyboard is closed source says whether it is ASSUMED to honour the autocorrect flag (corpus "models").
 *
 * "host" steps are user actions outside the keyboard (a toolbar Undo, Paste, Select All, Bold, a screenshot): the player
 * finishes its word, asks the test (ImeInstrumentation) to do them in the field being typed into, and goes on once
 * they are done - the field's selection updates in between reach it as on a phone.
 */
final class KeyboardPlayer {
    interface Done { void done(JSONObject result); }

    private static final int NONE = 0, PHANTOM = 1, DOUBLE = 2, AUTO = 3;
    private static final long DOUBLE_SPACE_TIMEOUT_MS = 1100;   // LatinIME config_double_space_period_timeout

    private final ReplayIme ime;
    private final Handler handler;
    private final JSONObject seq;
    private final Done done;
    private final JSONArray calls = new JSONArray();
    private final List<JSONObject> steps = new ArrayList<>();
    private final List<Integer> expected = new ArrayList<>();
    private long t0;
    private boolean cancelled, finished, hostPending;
    private int index, keyDelay, unexpected, autoApplied, autoSkipped;
    private String error;

    // the field (its EditorInfo, as the keyboard reads it) and what the keyboard does in it
    private final Field field;
    private final boolean fAutoCorrect, fCompose, fDoubleSpacePeriod, fAutoSpace;

    // model (keyboard rules)
    private final String modelName;
    private final boolean mCompose, mDigitsAsKeys, mEmptyBackspaceKey, mPickImmediateSpace, mFinishStyle,
            mRecompose, mDoubleSpacePeriod, mRevert, mSmartPunct, mJoinSpace, mHonorsAutoCorrectFlag;

    // keyboard state (what LatinIME's WordComposer / RichInputConnection / SpaceState track)
    private String composing;          // the word being composed (null = none)
    private boolean batchWord;         // composing came from a swipe (gesture) word
    private int compStart = -1;        // field offset where the composing region starts
    private int cursor;                // expected cursor (selection end) in the field
    private int selA;                  // expected selection start (== cursor when nothing is selected)
    private String pendingAuto;        // autocorrection the keyboard will commit for the current word
    private String revTyped, revCommitted, revSep;   // last autocorrection (undo with backspace)
    private int space = NONE;
    private long lastSpaceAt;

    KeyboardPlayer(ReplayIme ime, Handler handler, JSONObject seq, JSONObject model, int delayOverride, EditorInfo info,
                   Done done) {
        this.ime = ime;
        this.handler = handler;
        this.seq = seq;
        this.done = done;
        modelName = model.optString("name", "?");
        mCompose = model.optBoolean("compose", true);
        mDigitsAsKeys = "key".equals(model.optString("digits", "key"));
        mEmptyBackspaceKey = "key".equals(model.optString("emptyBackspace", "key"));
        mPickImmediateSpace = "immediate".equals(model.optString("pickSpace", "immediate"));
        mFinishStyle = "finish".equals(model.optString("commitStyle", "commit"));
        mRecompose = model.optBoolean("recompose", true);
        mDoubleSpacePeriod = model.optBoolean("doubleSpacePeriod", true);
        mRevert = model.optBoolean("revert", true);
        mSmartPunct = model.optBoolean("smartPunct", true);
        mJoinSpace = model.optBoolean("joinSpace", false);
        mHonorsAutoCorrectFlag = model.optBoolean("honorsAutoCorrectFlag", true);
        field = new Field(info);
        // LatinIME SettingsValues: autocorrection = the user's setting (on) && !InputAttributes.mInputTypeNoAutoCorrect;
        // a model ASSUMED to ignore the flag (closed-source keyboards, until the M1 recording) autocorrects anyway
        fAutoCorrect = !field.known || !mHonorsAutoCorrectFlag || !field.noAutoCorrect;
        // needsToLookupSuggestions: no word is composed in a field that shows no suggestions
        fCompose = mCompose && (!field.known || field.showSuggestions);
        fDoubleSpacePeriod = mDoubleSpacePeriod && (!field.known || field.generalText);
        fAutoSpace = !field.known || field.autoSpace;
        keyDelay = delayOverride >= 0 ? delayOverride : seq.optInt("keyDelayMs", model.optInt("keyDelayMs", 90));
        expand(seq.optJSONArray("keys"));
    }

    // ------------------------------------------------------------------------------------------------ sequencing

    /** selStart / selEnd: the field's selection as the keyboard knows it (EditorInfo.initialSelStart / End at
     *  onStartInput, then onUpdateSelection) - LatinIME starts from these, it does not ask the field. */
    void start(int selStart, int selEnd) {
        t0 = SystemClock.uptimeMillis();
        InputConnection ic = ime.connection();
        if (ic == null) { fail("no input connection"); return; }
        // a person types after the keyboard has caught up with the field; the test starts right after emptying it, so
        // when the keyboard's last known caret is not the field's (its update is still on the way) the field's answer
        // is used - the update that follows then matches what the keyboard expects
        int abs = absCursor(ic);
        if (selStart >= 0 && selEnd >= 0 && selEnd == abs) { selA = selStart; cursor = selEnd; }
        else { cursor = abs; selA = abs; }
        log("start", field.toString(), selA, cursor);
        expected.add(cursor);
        handler.post(this::next);
    }

    void cancel() { cancelled = true; }

    private void next() {
        if (cancelled || finished) return;
        if (index >= steps.size()) { finish(); return; }
        JSONObject s = steps.get(index++);
        InputConnection ic = ime.connection();
        if (ic == null) { fail("input connection lost at step " + (index - 1)); return; }
        long wait = keyDelay;
        try {
            String k = s.getString("k");
            if ("wait".equals(k)) {
                wait = s.getLong("ms");
            } else if ("delay".equals(k)) {
                keyDelay = s.getInt("ms");
                wait = 0;
            } else if ("auto".equals(k)) {
                auto(s.getString("text"));                   // the keyboard's choice for the word being typed
                wait = 0;
            } else if ("host".equals(k)) {
                host(ic, s.getJSONObject("step"));
                return;                                      // next() runs again when the test has done it
            } else {
                boolean batch = !("ic".equals(k) && s.optBoolean("noBatch", false));
                if (batch) call(ic, "beginBatchEdit");
                try {
                    run(ic, k, s);
                } finally {
                    if (batch) call(ic, "endBatchEdit");
                }
                if ("swipeStart".equals(k)) wait = 250;           // the finger drawing the word
            }
        } catch (Exception e) {
            fail("step " + (index - 1) + " " + s + ": " + e);
            return;
        }
        handler.postDelayed(this::next, Math.max(0, wait));
    }

    private void finish() {
        InputConnection ic = ime.connection();
        // the user leaves the word (taps elsewhere): the keyboard finishes any composition, like LatinIME's
        // resetEntireInputState on a cursor move
        if (ic != null) {
            call(ic, "finishComposingText");
            composing = null;
            compStart = -1;
        }
        handler.postDelayed(() -> report(null), 150);
    }

    private void fail(String why) {
        error = why;
        report(why);
    }

    private void report(String err) {
        if (finished) return;
        finished = true;
        JSONObject r = new JSONObject();
        try {
            r.put("id", seq.optString("id"));
            r.put("model", modelName);
            r.put("ok", err == null);
            if (err != null) r.put("error", err);
            r.put("calls", calls);
            r.put("unexpectedSelectionMoves", unexpected);
            r.put("field", field.json());
            r.put("autoCorrect", fAutoCorrect);
            r.put("autoApplied", autoApplied);
            r.put("autoSkipped", autoSkipped);
            r.put("durationMs", SystemClock.uptimeMillis() - t0);
        } catch (Exception ignored) { }
        done.done(r);
    }

    /** Expands the user actions into steps (one step = one key press / gesture / tap). */
    private void expand(JSONArray keys) {
        if (keys == null) return;
        for (int i = 0; i < keys.length(); i++) {
            JSONObject a = keys.optJSONObject(i);
            if (a == null) continue;
            try {
                if (a.has("type")) {
                    String t = a.getString("type");
                    for (int o = 0; o < t.length(); ) {
                        int cp = t.codePointAt(o);
                        steps.add(new JSONObject().put("k", "key").put("text", new String(Character.toChars(cp))));
                        o += Character.charCount(cp);
                    }
                } else if (a.has("key")) {
                    steps.add(new JSONObject().put("k", "key").put("text", a.getString("key")));
                } else if (a.has("auto")) {
                    steps.add(new JSONObject().put("k", "auto").put("text", a.getString("auto")));
                } else if (a.has("pick")) {
                    steps.add(new JSONObject().put("k", "pick").put("text", a.getString("pick")));
                } else if (a.has("swipe")) {
                    steps.add(new JSONObject().put("k", "swipeStart"));
                    steps.add(new JSONObject().put("k", "swipeEnd").put("text", a.getString("swipe")));
                } else if (a.has("bs")) {
                    for (int n = a.getInt("bs"); n > 0; n--) steps.add(new JSONObject().put("k", "backspace"));
                } else if (a.has("enter")) {
                    for (int n = a.getInt("enter"); n > 0; n--) steps.add(new JSONObject().put("k", "enter"));
                } else if (a.has("emoji")) {
                    steps.add(new JSONObject().put("k", "symbol").put("text", a.getString("emoji")));
                } else if (a.has("ic")) {
                    steps.add(new JSONObject().put("k", "ic").put("calls", a.getJSONArray("ic"))
                            .put("noBatch", a.optBoolean("noBatch", false)));
                } else if (a.has("host")) {
                    steps.add(new JSONObject().put("k", "host").put("step", a));
                } else if (a.has("wait")) {
                    steps.add(new JSONObject().put("k", "wait").put("ms", a.getLong("wait")));
                } else if (a.has("delay")) {
                    steps.add(new JSONObject().put("k", "delay").put("ms", a.getInt("delay")));
                }
            } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------------------------------------ the rules

    /** The keyboard's autocorrection for the word being typed - only where it autocorrects at all (the field). */
    private void auto(String word) {
        if (fAutoCorrect) { pendingAuto = word; autoApplied++; }
        else { autoSkipped++; log("auto(skipped: field has no AUTO_CORRECT)", null, word); }
    }

    /** A user action outside the keyboard: the word being typed is finished first (the tap ends it, as LatinIME's
     *  resetEntireInputState does on the selection update that follows), then the test does it. */
    private void host(InputConnection ic, JSONObject step) {
        if (composing != null) finishComposing(ic);
        composing = null; batchWord = false; compStart = -1; revTyped = null; pendingAuto = null; space = NONE;
        hostPending = true;
        log("host", null, step.toString());
        final int at = index;
        ime.requestHost(step);
        handler.postDelayed(() -> {
            if (hostPending && index == at && !finished) fail("host step not done in 90 s: " + step);
        }, 90_000);
    }

    /** The test has done the host step (ReplayIme, on the main thread). */
    void hostDone(String result) {
        if (finished || !hostPending) return;
        hostPending = false;
        log("hostDone", result);
        handler.postDelayed(this::next, 300);
    }

    private void run(InputConnection ic, String k, JSONObject s) throws Exception {
        switch (k) {
            case "key": {
                String t = s.getString("text");
                int cp = t.codePointAt(0);
                if (" ".equals(t)) spaceKey(ic);
                else if ("\n".equals(t)) enter(ic);
                else if (t.length() == 1 && cp >= '0' && cp <= '9') digit(ic, cp);
                else if (isWordChar(cp)) letter(ic, t);
                else if (isPunct(cp)) punct(ic, t);
                else symbol(ic, t);
                break;
            }
            case "auto": auto(s.getString("text")); break;
            case "pick": pick(ic, s.getString("text")); break;
            case "swipeStart": swipeStart(ic); break;
            case "swipeEnd": swipeEnd(ic, s.getString("text")); break;
            case "backspace": backspace(ic); break;
            case "enter": enter(ic); break;
            case "symbol": symbol(ic, s.getString("text")); break;
            case "ic": raw(ic, s.getJSONArray("calls")); break;
            default: throw new IllegalArgumentException("unknown step " + k);
        }
    }

    private void letter(InputConnection ic, String t) {
        revTyped = null;
        if (!fCompose) {                                    // predictive text off: every key is committed at once
            phantomSpace(ic);
            commit(ic, t);
            space = NONE;
            return;
        }
        if (composing != null && batchWord) {               // a tap after a swipe word: commit it, phantom space
            commit(ic, composing);
            composing = null;
            batchWord = false;
        }
        phantomSpace(ic);
        composing = composing == null ? t : composing + t;
        compose(ic, composing);
        space = NONE;
    }

    /** LatinIME insertAutomaticSpaceIfOptionsAndTextAllow: the space a suggestion pick / swipe left "pending". */
    private void phantomSpace(InputConnection ic) {
        if (space == PHANTOM) {
            commit(ic, " ");
            space = NONE;
        }
    }

    /** Commits the word being composed (with the keyboard's autocorrection, if any). Returns the committed text. */
    private String commitWord(InputConnection ic, String separator) {
        if (composing == null) return null;
        String typed = composing;
        String word = pendingAuto != null ? pendingAuto : typed;
        if (mFinishStyle) {
            if (!word.equals(typed)) compose(ic, word);
            finishComposing(ic);
        } else {
            commit(ic, word);
        }
        if (mRevert && pendingAuto != null && !word.equals(typed)) {
            revTyped = typed; revCommitted = word; revSep = separator;
        } else {
            revTyped = null;
        }
        pendingAuto = null;
        composing = null;
        batchWord = false;
        return word;
    }

    private void spaceKey(InputConnection ic) throws Exception {
        long now = SystemClock.uptimeMillis();
        if (composing != null) {
            if (mJoinSpace && !mFinishStyle) {               // the word and its space in one commitText
                String typed = composing, word = pendingAuto != null ? pendingAuto : typed;
                commit(ic, word + " ");
                revTyped = mRevert && pendingAuto != null && !word.equals(typed) ? typed : null;
                revCommitted = word; revSep = " ";
                pendingAuto = null; composing = null; batchWord = false;
            } else {
                commitWord(ic, " ");
                commit(ic, " ");
            }
            space = DOUBLE;
            lastSpaceAt = now;
            return;
        }
        revTyped = null;
        if (fDoubleSpacePeriod && space == DOUBLE && now - lastSpaceAt < DOUBLE_SPACE_TIMEOUT_MS) {
            // LatinIME tryPerformDoubleSpacePeriod: "<letter> " before the cursor -> ". "
            CharSequence t = before(ic, 3);
            int n = t == null ? 0 : t.length();
            if (n >= 2 && t.charAt(n - 1) == ' ' && Character.isLetterOrDigit(Character.codePointBefore(t, n - 1))) {
                delete(ic, 1, 0);
                commit(ic, ". ");
                space = NONE;
                return;
            }
        }
        if (space == AUTO) {                                // a pick already put a space: Gboard does not double it
            space = DOUBLE;
            lastSpaceAt = now;
            return;
        }
        space = NONE;                                       // a pending (phantom) space is this space
        commit(ic, " ");
        space = DOUBLE;
        lastSpaceAt = now;
    }

    private void punct(InputConnection ic, String p) throws Exception {
        boolean afterPick = space == AUTO;
        if (composing != null) commitWord(ic, p);
        else revTyped = null;
        if (mSmartPunct && afterPick) {
            // LatinIME trySwapSwapperAndSpace: "word " + "," -> "word, "
            CharSequence t = before(ic, 1);
            if (t != null && t.length() == 1 && t.charAt(0) == ' ') {
                delete(ic, 1, 0);
                commit(ic, p);
                commit(ic, " ");
                space = NONE;
                return;
            }
        }
        if (space == PHANTOM) space = NONE;                 // punctuation takes no phantom space before it
        commit(ic, p);
        space = NONE;
    }

    private void symbol(InputConnection ic, String text) {
        if (composing != null) commitWord(ic, "");
        revTyped = null;
        phantomSpace(ic);
        commit(ic, text);
        space = NONE;
    }

    private void digit(InputConnection ic, int cp) {
        if (composing != null) commitWord(ic, "");
        revTyped = null;
        phantomSpace(ic);
        if (mDigitsAsKeys) key(ic, KeyEvent.KEYCODE_0 + (cp - '0'));   // LatinIME sendKeyCodePoint: digits as keys
        else commit(ic, new String(Character.toChars(cp)));
        space = NONE;
    }

    private void enter(InputConnection ic) {
        if (composing != null) commitWord(ic, "\n");
        revTyped = null;
        space = NONE;
        int action = field.enterAction;
        if (action != EditorInfo.IME_ACTION_NONE) {         // LatinIME CODE_ENTER: the field's editor action, no text
            boolean r = ic.performEditorAction(action == Field.ACTION_CUSTOM_LABEL ? field.actionId : action);
            log("performEditorAction", r, action);
            return;
        }
        commit(ic, "\n");                                    // Chromium turns exactly "\n" into an Enter key press
    }

    private void pick(InputConnection ic, String word) {
        if (!mPickImmediateSpace) phantomSpace(ic);
        commit(ic, word);                                    // replaces the composing word (commitChosenWord)
        composing = null;
        batchWord = false;
        pendingAuto = null;
        revTyped = null;                                     // a manual pick cannot be undone with backspace
        if (!fAutoSpace) space = NONE;                       // InputTypeUtils.isAutoSpaceFriendlyType
        else if (mPickImmediateSpace) { commit(ic, " "); space = AUTO; }
        else space = PHANTOM;
    }

    private void swipeStart(InputConnection ic) {
        revTyped = null;
        if (composing != null) commitWord(ic, "");           // onStartBatchInput: commitTyped
        CharSequence t = before(ic, 1);
        if (t != null && t.length() > 0) {
            int cp = Character.codePointBefore(t, t.length());
            if (Character.isLetterOrDigit(cp) || ".,!?;:،؛؟".indexOf(cp) >= 0) space = PHANTOM;
        }
    }

    private void swipeEnd(InputConnection ic, String word) {
        phantomSpace(ic);                                    // onUpdateTailBatchInputCompleted
        composing = word;
        batchWord = true;
        compose(ic, word);
        space = PHANTOM;
    }

    private void backspace(InputConnection ic) throws Exception {
        if (composing != null) {
            if (batchWord) {                                 // a swipe word goes as a whole
                composing = null;
                batchWord = false;
                commit(ic, "");
            } else {
                String c = composing.substring(0, composing.offsetByCodePoints(composing.length(), -1));
                if (c.isEmpty()) { composing = null; commit(ic, ""); }
                else { composing = c; compose(ic, c); }
            }
            space = NONE;
            return;
        }
        space = NONE;
        if (selA != cursor) {                                // LatinIME handleBackspaceEvent, hasSelection():
            int a = Math.min(selA, cursor), b = Math.max(selA, cursor);    // caret to its end, delete the selection
            boolean r = ic.setSelection(b, b);
            log("setSelection", r, b, b);
            selA = cursor = b;
            expected.add(b);
            delete(ic, b - a, 0);
            revTyped = null;
            return;
        }
        if (mRevert && revTyped != null) {                   // LatinIME revertCommit: undo the autocorrection
            delete(ic, revCommitted.length() + revSep.length(), 0);
            commit(ic, revTyped);
            if (" ".equals(revSep)) space = PHANTOM; else if (!revSep.isEmpty()) commit(ic, revSep);
            revTyped = null;
            return;
        }
        CharSequence t = before(ic, 2);
        if (t == null || t.length() == 0) {
            if (mEmptyBackspaceKey) key(ic, KeyEvent.KEYCODE_DEL);   // nothing before the cursor: a DEL key event
            else delete(ic, 1, 0);                                   // ... or a delete the field cannot do
            return;
        }
        int n = (t.length() == 2 && Character.isSurrogatePair(t.charAt(0), t.charAt(1))) ? 2 : 1;
        delete(ic, n, 0);
        if (mRecompose && fCompose) recompose(ic);
    }

    /** LatinIME restartSuggestionsOnWordTouchedByCursor: the word the cursor now touches becomes the composition. */
    private void recompose(InputConnection ic) {
        CharSequence after = after(ic, 1);
        if (after != null && after.length() > 0 && isWordChar(Character.codePointAt(after, 0))) return;
        CharSequence t = before(ic, 48);
        if (t == null) return;
        int e = t.length(), b = e;
        while (b > 0) {
            int cp = Character.codePointBefore(t, b);
            if (!isWordChar(cp)) break;
            b -= Character.charCount(cp);
        }
        if (b == e) return;
        String word = t.subSequence(b, e).toString();
        int cur = absCursor(ic);
        region(ic, cur - word.length(), cur);
        composing = word;
        batchWord = false;
    }

    private void raw(InputConnection ic, JSONArray list) throws Exception {
        for (int i = 0; i < list.length(); i++) {
            JSONArray c = list.getJSONArray(i);
            String name = c.getString(0);
            switch (name) {
                case "setComposingText": compose(ic, c.getString(1)); break;
                case "commitText": commit(ic, c.getString(1)); break;
                case "finishComposingText": finishComposing(ic); break;
                case "deleteSurroundingText": delete(ic, c.getInt(1), c.getInt(2)); break;
                case "deleteSurroundingTextInCodePoints": {
                    boolean r = ic.deleteSurroundingTextInCodePoints(c.getInt(1), c.getInt(2));
                    log("deleteSurroundingTextInCodePoints", r, c.getInt(1), c.getInt(2));
                    break;
                }
                case "setComposingRegion": region(ic, c.getInt(1), c.getInt(2)); break;
                case "setComposingRegionRel": {
                    int cur = absCursor(ic);
                    region(ic, cur - c.getInt(1), cur + c.getInt(2));
                    break;
                }
                case "setSelectionRel": {
                    int cur = absCursor(ic) + c.getInt(1);
                    boolean r = ic.setSelection(cur, cur);
                    log("setSelection", r, cur, cur);
                    cursor = selA = cur;
                    expected.add(cur);
                    break;
                }
                case "setSelectionRelRange": {           // select from caret+a to caret+b (e.g. -2, 0: the 2 before it)
                    int cur = absCursor(ic), a = cur + c.getInt(1), b = cur + c.getInt(2);
                    boolean r = ic.setSelection(a, b);
                    log("setSelection", r, a, b);
                    selA = a;
                    cursor = b;
                    break;
                }
                case "sendKeyEvent": key(ic, KeyEvent.keyCodeFromString("KEYCODE_" + c.getString(1))); break;
                case "beginBatchEdit": call(ic, "beginBatchEdit"); break;
                case "endBatchEdit": call(ic, "endBatchEdit"); break;
                case "getTextBeforeCursor": before(ic, c.getInt(1)); break;
                default: throw new IllegalArgumentException("unknown call " + name);
            }
        }
        composing = null;
        compStart = -1;
    }

    // ------------------------------------------------------------------------------------------------ IC calls

    private void compose(InputConnection ic, String text) {
        if (compStart < 0) compStart = Math.min(selA, cursor);   // a new composition replaces the selection
        boolean r = ic.setComposingText(text, 1);
        log("setComposingText", r, text, 1);
        moved(compStart + text.length());
    }

    private void commit(InputConnection ic, String text) {
        boolean r = ic.commitText(text, 1);
        log("commitText", r, text, 1);
        int base = compStart >= 0 ? compStart : Math.min(selA, cursor);
        compStart = -1;
        moved(base + text.length());
    }

    private void finishComposing(InputConnection ic) {
        boolean r = ic.finishComposingText();
        log("finishComposingText", r);
        compStart = -1;
    }

    private void delete(InputConnection ic, int b, int a) {
        boolean r = ic.deleteSurroundingText(b, a);
        log("deleteSurroundingText", r, b, a);
        moved(Math.max(0, Math.min(selA, cursor) - b));
    }

    private void region(InputConnection ic, int s, int e) {
        boolean r = ic.setComposingRegion(s, e);
        log("setComposingRegion", r, s, e);
        compStart = s;
    }

    private void key(InputConnection ic, int code) {
        long t = SystemClock.uptimeMillis();
        int flags = KeyEvent.FLAG_SOFT_KEYBOARD | KeyEvent.FLAG_KEEP_TOUCH_MODE;  // LatinIME sendDownUpKeyEvent
        boolean d = ic.sendKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags));
        boolean u = ic.sendKeyEvent(new KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags));
        log("sendKeyEvent", d && u, KeyEvent.keyCodeToString(code));
        compStart = -1;
        if (code == KeyEvent.KEYCODE_DEL) moved(selA != cursor ? Math.min(selA, cursor) : Math.max(0, cursor - 1));
        else if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) moved(Math.min(selA, cursor) + 1);
        else if (code == KeyEvent.KEYCODE_DPAD_LEFT) moved(selA != cursor ? Math.min(selA, cursor) : Math.max(0, cursor - 1));
        else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) moved(selA != cursor ? Math.max(selA, cursor) : cursor + 1);
    }

    private CharSequence before(InputConnection ic, int n) {
        CharSequence t = ic.getTextBeforeCursor(n, 0);
        log("getTextBeforeCursor", t == null ? null : t.toString(), n, 0);
        return t;
    }

    private CharSequence after(InputConnection ic, int n) {
        CharSequence t = ic.getTextAfterCursor(n, 0);
        log("getTextAfterCursor", t == null ? null : t.toString(), n, 0);
        return t;
    }

    private void call(InputConnection ic, String name) {
        boolean r = "beginBatchEdit".equals(name) ? ic.beginBatchEdit() : ic.endBatchEdit();
        log(name, r);
    }

    private int absCursor(InputConnection ic) {
        ExtractedText et = ic.getExtractedText(new ExtractedTextRequest(), 0);
        if (et != null && et.selectionEnd >= 0) return et.startOffset + et.selectionEnd;
        CharSequence t = ic.getTextBeforeCursor(10000, 0);
        return t == null ? 0 : t.length();
    }

    private void moved(int to) {
        cursor = selA = to;
        expected.add(to);
        if (expected.size() > 64) expected.remove(0);
    }

    private void log(String name, Object ret, Object... args) {
        try {
            JSONArray a = new JSONArray();
            a.put(SystemClock.uptimeMillis() - t0);
            a.put(name);
            for (Object o : args) a.put(o == null ? JSONObject.NULL : o);
            a.put("=" + ret);
            calls.put(a);
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------------------------------------ field events

    /** The field (or the page) moved the cursor: unexpected moves reset the keyboard, as LatinIME's
     *  onUpdateSelection -> resetEntireInputState does (finishing the composition). */
    void onUpdateSelection(int newStart, int newEnd, int candStart, int candEnd) {
        if (finished) return;
        int at = expected.indexOf(newEnd);
        if (newStart == newEnd && at >= 0) {
            for (int i = 0; i < at; i++) expected.remove(0);   // older positions are belated updates
            return;
        }
        unexpected++;
        log("onUpdateSelection(unexpected)", "reset", newStart, newEnd, candStart, candEnd, cursor);
        InputConnection ic = ime.connection();
        if (composing != null && ic != null) finishComposing(ic);
        composing = null;
        batchWord = false;
        compStart = -1;
        revTyped = null;
        pendingAuto = null;
        space = NONE;
        cursor = newEnd;
        selA = newStart;
        expected.clear();
        expected.add(newEnd);
    }

    void onStartInput(int selStart, int selEnd, boolean restarting) {
        if (finished) return;
        log("onStartInput", restarting, selStart, selEnd);
        composing = null;
        batchWord = false;
        compStart = -1;
        revTyped = null;
        space = NONE;
        cursor = Math.max(0, selEnd >= 0 ? selEnd : selStart);
        selA = Math.max(0, selStart >= 0 ? selStart : cursor);
        expected.clear();
        expected.add(cursor);
    }

    // ------------------------------------------------------------------------------------------------ text classes

    static boolean isWordChar(int cp) {
        if (Character.isLetter(cp)) return true;
        int t = Character.getType(cp);
        return t == Character.NON_SPACING_MARK || t == Character.COMBINING_SPACING_MARK || cp == 0x0640;  // tatweel
    }

    static boolean isPunct(int cp) {
        return ".,!?;:'\"()-،؛؟".indexOf(cp) >= 0;
    }

    // ------------------------------------------------------------------------------------------------ the field

    /**
     * What a LatinIME-family keyboard reads from the focused field's EditorInfo, with LatinIME's own rules:
     * InputAttributes (S11: mShouldShowSuggestions, mInputTypeNoAutoCorrect, mIsGeneralTextInput) and InputTypeUtils
     * (S12: isAutoSpaceFriendlyType, getImeOptionsActionIdFromEditorInfo). No EditorInfo = nothing is restricted.
     */
    static final class Field {
        static final int ACTION_CUSTOM_LABEL = EditorInfo.IME_MASK_ACTION + 1;   // InputTypeUtils.IME_ACTION_CUSTOM_LABEL
        final boolean known;
        final int inputType, imeOptions, actionId, variation;
        final boolean textClass, multiLine, autoCorrectFlag, noSuggestions, autoComplete;
        final boolean showSuggestions, noAutoCorrect, generalText, autoSpace;
        final int enterAction;
        final int initialSelStart, initialSelEnd;

        Field(EditorInfo e) {
            known = e != null;
            inputType = known ? e.inputType : 0;
            imeOptions = known ? e.imeOptions : 0;
            actionId = known ? e.actionId : 0;
            initialSelStart = known ? e.initialSelStart : -1;
            initialSelEnd = known ? e.initialSelEnd : -1;
            textClass = (inputType & EditorInfo.TYPE_MASK_CLASS) == EditorInfo.TYPE_CLASS_TEXT;
            variation = inputType & EditorInfo.TYPE_MASK_VARIATION;
            multiLine = (inputType & EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
            autoCorrectFlag = (inputType & EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT) != 0;
            noSuggestions = (inputType & EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0;
            autoComplete = (inputType & EditorInfo.TYPE_TEXT_FLAG_AUTO_COMPLETE) != 0;
            boolean password = textClass && (variation == EditorInfo.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD
                    || variation == EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            boolean email = variation == EditorInfo.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    || variation == EditorInfo.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS;
            // InputAttributes: a non-text class shows no suggestions and is not general text input
            showSuggestions = textClass && !(password || email || variation == EditorInfo.TYPE_TEXT_VARIATION_URI
                    || variation == EditorInfo.TYPE_TEXT_VARIATION_FILTER || noSuggestions || autoComplete);
            // "If it's a browser edit field and auto correct is not ON explicitly, then disable auto correction, but
            // keep suggestions on. If NO_SUGGESTIONS is set, don't do prediction. If it's not multiline and the
            // autoCorrect flag is not set, then don't correct" (InputAttributes)
            noAutoCorrect = !textClass || (variation == EditorInfo.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT && !autoCorrectFlag)
                    || noSuggestions || (!autoCorrectFlag && !multiLine);
            generalText = textClass && variation != EditorInfo.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    && variation != EditorInfo.TYPE_TEXT_VARIATION_PASSWORD
                    && variation != EditorInfo.TYPE_TEXT_VARIATION_PHONETIC
                    && variation != EditorInfo.TYPE_TEXT_VARIATION_URI
                    && variation != EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    && variation != EditorInfo.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                    && variation != EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD;
            autoSpace = textClass && variation != EditorInfo.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    && variation != EditorInfo.TYPE_TEXT_VARIATION_PASSWORD
                    && variation != EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    && variation != EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD;
            if (!known || (imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) enterAction = EditorInfo.IME_ACTION_NONE;
            else if (e.actionLabel != null) enterAction = ACTION_CUSTOM_LABEL;
            else enterAction = imeOptions & EditorInfo.IME_MASK_ACTION;
        }

        JSONObject json() {
            JSONObject o = new JSONObject();
            try {
                o.put("known", known);
                o.put("inputTypeHex", Integer.toHexString(inputType));
                o.put("imeOptionsHex", Integer.toHexString(imeOptions));
                o.put("webEditText", variation == EditorInfo.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT);
                o.put("autoCorrectFlag", autoCorrectFlag);
                o.put("noSuggestions", noSuggestions);
                o.put("multiLine", multiLine);
                o.put("showSuggestions", showSuggestions);
                o.put("noAutoCorrect", noAutoCorrect);
                o.put("enterAction", enterAction);
                o.put("initialSel", initialSelStart + "," + initialSelEnd);
            } catch (Exception ignored) { }
            return o;
        }

        @Override
        public String toString() { return json().toString(); }
    }
}
