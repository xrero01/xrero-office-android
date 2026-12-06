package com.xrero.office.ime;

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
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * Test-only input method ("Xrero Replay IME") that types the keyboard corpus (assets/ime/corpus.json) into whatever
 * field has the focus, through the REAL framework path: InputMethodManager -> the app's InputConnection (for the
 * editor: Chromium's ThreadedInputConnection behind the WebView's hidden textarea) - exactly the path Gboard, Samsung
 * Keyboard and SwiftKey use. The same pattern as the Android CTS "MockIme" (a test IME in its own APK, driven by
 * broadcasts from the test process).
 *
 * It lives in the androidTest APK (package com.xrero.office.test), so it runs in that APK's own process, where the
 * app's libraries (Kotlin stdlib, AndroidX) are NOT on the class path: framework APIs only, plain Java.
 *
 * Commands (explicit broadcasts to this package), answers (explicit broadcasts to com.xrero.office):
 *   REPLAY {token, seq: JSON sequence, model: JSON keyboard model, delay: ms} -> DONE {token, result: JSON}
 *   PING   {token}                                                         -> PONG {token, info: JSON}
 * During a replay, a "host" step (Undo, Paste, Select All ... done by the test, not the keyboard):
 *   HOST {token, step: JSON} to com.xrero.office            <- HOST_DONE {token, result} back to this package
 * The player is given the field's EditorInfo and the selection the keyboard knows (initialSel*, onUpdateSelection).
 */
public final class ReplayIme extends InputMethodService {
    static final String TAG = "XrReplayIme";
    static final String ACTION_REPLAY = "com.xrero.office.ime.REPLAY";
    static final String ACTION_PING = "com.xrero.office.ime.PING";
    static final String ACTION_DONE = "com.xrero.office.ime.DONE";
    static final String ACTION_PONG = "com.xrero.office.ime.PONG";
    static final String ACTION_HOST = "com.xrero.office.ime.HOST";
    static final String ACTION_HOST_DONE = "com.xrero.office.ime.HOST_DONE";
    static final String APP_PACKAGE = "com.xrero.office";

    private final Handler main = new Handler(Looper.getMainLooper());
    private KeyboardPlayer player;
    private String playerToken;
    private EditorInfo editorInfo;
    private boolean inputStarted;
    private int selStart = -1, selEnd = -1, candStart = -1, candEnd = -1;
    private long startInputCount;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String token = intent.getStringExtra("token");
            if (ACTION_PING.equals(intent.getAction())) {
                reply(ACTION_PONG, token, "info", info().toString());
                return;
            }
            if (ACTION_HOST_DONE.equals(intent.getAction())) {
                if (player != null && token != null && token.equals(playerToken)) {
                    player.hostDone(String.valueOf(intent.getStringExtra("result")));
                }
                return;
            }
            if (!ACTION_REPLAY.equals(intent.getAction())) return;
            try {
                JSONObject seq = new JSONObject(intent.getStringExtra("seq"));
                JSONObject model = new JSONObject(intent.getStringExtra("model"));
                int delay = intent.getIntExtra("delay", -1);
                if (player != null) player.cancel();
                playerToken = token;
                player = new KeyboardPlayer(ReplayIme.this, main, seq, model, delay, editorInfo, result -> {
                    player = null;
                    playerToken = null;
                    reply(ACTION_DONE, token, "result", result.toString());
                });
                player.start(selStart, selEnd);
            } catch (Exception e) {
                Log.e(TAG, "replay failed to start", e);
                JSONObject r = new JSONObject();
                try { r.put("error", String.valueOf(e)); } catch (Exception ignored) { }
                reply(ACTION_DONE, token, "result", r.toString());
            }
        }
    };

    // The instrumentation (the app's process) drives this keyboard, so the receiver is exported. ContextCompat cannot
    // be used here: the system runs this service in the TEST package's own process, whose dex holds no androidx.core
    // (the test APK leaves out every library the app already has - checked in the test APK of run 47586005408: 0
    // androidx/core classes), so ContextCompat would end in NoClassDefFoundError. Before API 33 there is no flag to
    // pass; lint cannot see the version check (same as ScriptIme).
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override
    public void onCreate() {
        super.onCreate();
        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_REPLAY);
        f.addAction(ACTION_PING);
        f.addAction(ACTION_HOST_DONE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(receiver, f);
        Log.i(TAG, "created");
    }

    @Override
    public void onDestroy() {
        try { unregisterReceiver(receiver); } catch (Exception ignored) { }
        if (player != null) player.cancel();
        super.onDestroy();
    }

    /** A plain strip in place of keys (keeps the window insets of a real keyboard). */
    @Override
    public View onCreateInputView() {
        TextView v = new TextView(this);
        v.setText("Xrero replay keyboard (test)");
        v.setGravity(Gravity.CENTER);
        v.setBackgroundColor(Color.rgb(0x33, 0x37, 0x3A));
        v.setTextColor(Color.WHITE);
        v.setHeight((int) (220 * getResources().getDisplayMetrics().density));
        return v;
    }

    @Override
    public boolean onEvaluateFullscreenMode() { return false; }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        editorInfo = attribute;
        inputStarted = true;
        startInputCount++;
        selStart = attribute != null ? attribute.initialSelStart : -1;
        selEnd = attribute != null ? attribute.initialSelEnd : -1;
        candStart = candEnd = -1;
        if (player != null) player.onStartInput(selStart, selEnd, restarting);
    }

    @Override
    public void onFinishInput() {
        super.onFinishInput();
        inputStarted = false;
    }

    @Override
    public void onUpdateSelection(int oldSelStart, int oldSelEnd, int newSelStart, int newSelEnd,
                                  int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd);
        selStart = newSelStart; selEnd = newSelEnd; candStart = candidatesStart; candEnd = candidatesEnd;
        if (player != null) player.onUpdateSelection(newSelStart, newSelEnd, candidatesStart, candidatesEnd);
    }

    InputConnection connection() { return getCurrentInputConnection(); }

    /** The player asks the test to do a host step (see the class comment). */
    void requestHost(JSONObject step) {
        reply(ACTION_HOST, playerToken, "step", step.toString());
    }

    private JSONObject info() {
        JSONObject o = new JSONObject();
        try {
            o.put("started", inputStarted);
            o.put("hasConnection", getCurrentInputConnection() != null);
            o.put("startInputCount", startInputCount);
            if (editorInfo != null) {
                o.put("package", editorInfo.packageName);
                o.put("inputType", editorInfo.inputType);
                o.put("inputTypeHex", Integer.toHexString(editorInfo.inputType));
                o.put("variation", editorInfo.inputType & EditorInfo.TYPE_MASK_VARIATION);
                // the control EditText has the editor field's inputType (a fair comparison); it is told apart by
                // its privateImeOptions (EditorHarness.CONTROL_TAG)
                boolean control = EditorHarness.CONTROL_TAG.equals(editorInfo.privateImeOptions);
                o.put("control", control);
                o.put("web", !control && (editorInfo.inputType & EditorInfo.TYPE_MASK_VARIATION)
                        == EditorInfo.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT);
                o.put("noSuggestions", (editorInfo.inputType & EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0);
                o.put("autoCorrect", (editorInfo.inputType & EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT) != 0);
                o.put("multiLine", (editorInfo.inputType & EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE) != 0);
                o.put("capSentences", (editorInfo.inputType & EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0);
                o.put("imeOptionsHex", Integer.toHexString(editorInfo.imeOptions));
                KeyboardPlayer.Field f = new KeyboardPlayer.Field(editorInfo);
                o.put("enterAction", f.enterAction);              // LatinIME: what Enter does in this field
                o.put("keyboardAutoCorrects", !f.noAutoCorrect);  // LatinIME InputAttributes
                o.put("keyboardShowsSuggestions", f.showSuggestions);
                o.put("fieldId", editorInfo.fieldId);
            }
            o.put("selStart", selStart);
            o.put("selEnd", selEnd);
            o.put("candStart", candStart);
            o.put("candEnd", candEnd);
            o.put("sdk", Build.VERSION.SDK_INT);
        } catch (Exception ignored) { }
        return o;
    }

    private void reply(String action, String token, String key, String value) {
        Intent i = new Intent(action);
        i.setPackage(APP_PACKAGE);
        i.putExtra("token", token);
        i.putExtra(key, value);
        sendBroadcast(i);
    }
}
