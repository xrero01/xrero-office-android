package com.xrero.office.ime;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;

import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * IME corpus replay (plan risk 1, "Android keyboards vs sdkjs input"): types every sequence of assets/ime/corpus.json
 * through the test keyboard (ReplayIme, a real InputMethodService) into
 *   1. a native EditText - the CONTROL: what Android's own text field makes of exactly those keyboard calls (it gets
 *      the editor field's inputType, so a keyboard that reads EditorInfo treats both fields alike), and
 *   2. the editor (the app's packaged web editors + xr-host.js in a WebView, Word, blank document),
 * then reads the document text back through the engine and compares: zero lost / doubled / misordered characters
 * means editor text == control text. Modes: "baseline" = the editors as shipped on iOS (xr-android-input.js present
 * but switched off), "fix" = xr-android-input.js on.
 *
 * The keyboards are MODELS (KeyboardPlayer, rules from AOSP LatinIME; Samsung / SwiftKey partly assumed) - not real
 * keyboards. A real-phone recording (record mode below, plan M1) is the check that remains.
 *
 * After every editor run: Undo until nothing is left must give the empty document back and Redo the typed text, with
 * no step holding characters that were never typed (the layer's own edits must not leave odd undo steps). Then:
 *   - typing-safety + save: ASCII sentence, Arabic sentence, a mixed line, 5x Enter, Bold, Select All (a screenshot after
 *     each step) in the Arabic (right-to-left) blank, saved through the real save path (asc_Save -> x2t -> .docx);
 *     the .docx is checked by scripts/ime/summarize.py (text, effective paragraph direction, Bold run, empty lines);
 *   - spreadsheet cell editing and slide text, where the layer stays off by design: both modes must give the same
 *     text and the layer must do nothing (its counters 0) - no regression; the native field is the reference.
 * Hardware-keyboard sequences ("device": "hardware") are injected as key events (tablets / ChromeOS / Bluetooth).
 *
 * Framework-only Instrumentation (no AndroidX test libraries, so no build-file changes):
 *   adb shell am instrument -w [-e ids a,b] [-e modes baseline,fix] [-e save 0] [-e other 0]
 *       com.xrero.office.test/com.xrero.office.ime.ImeInstrumentation
 * Report: <app external files>/ime-report/report-api<N>.json (+ saved .docx files, shots/*.png).
 */
public final class ImeInstrumentation extends Instrumentation {
    static final String TAG = "XrImeReplay";
    static final String IME_ID = "com.xrero.office.test/com.xrero.office.ime.ReplayIme";
    static final String TEST_PACKAGE = "com.xrero.office.test";
    /** Debug builds only (app/src/debug): an empty activity the harness takes over, so the replay never depends on
     *  what the app's launcher activity shows (account wall, Home). */
    static final String HARNESS_ACTIVITY = "com.xrero.office.ime.ImeHarnessActivity";

    private Bundle args;
    private String previousIme, previousStayOn, previousShowImeHard;
    private EditorHarness harness;
    private HandlerThread rxThread;
    private final Map<String, BlockingQueue<Intent>> waiting = new ConcurrentHashMap<>();
    private final JSONArray results = new JSONArray();
    private final JSONObject report = new JSONObject();
    private File outDir;
    private String currentMode = "-";
    private JSONObject lastSnapshot;

    private final BroadcastReceiver rx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            BlockingQueue<Intent> q = waiting.get(String.valueOf(i.getStringExtra("token")));
            if (q != null) q.offer(i);
        }
    };

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        args = arguments == null ? new Bundle() : arguments;
        start();
    }

    @Override
    public void onStart() {
        super.onStart();
        Bundle out = new Bundle();
        int code = Activity.RESULT_OK;
        try {
            run(out);
        } catch (Throwable t) {
            Log.e(TAG, "replay failed", t);
            out.putString("error", Log.getStackTraceString(t));
            code = Activity.RESULT_CANCELED;
            try { report.put("fatal", Log.getStackTraceString(t)); writeReport(); } catch (Exception ignored) { }
        } finally {
            cleanup();
        }
        finish(code, out);
    }

    // ------------------------------------------------------------------------------------------------- the run

    private void run(Bundle out) throws Exception {
        Context app = getTargetContext();
        File ext = app.getExternalFilesDir(null);
        outDir = new File(ext != null ? ext : app.getFilesDir(), "ime-report");
        //noinspection ResultOfMethodCallIgnored
        outDir.mkdirs();
        report.put("device", Build.MANUFACTURER + " " + Build.MODEL + " API " + Build.VERSION.SDK_INT);
        report.put("startedAt", System.currentTimeMillis());
        report.put("keyboards", "MODELLED keyboards (KeyboardPlayer: AOSP LatinIME rules; Samsung / SwiftKey partly "
                + "assumed) - not recorded from real phones; the M1 real-keyboard recording is pending");

        if (args.containsKey("record")) { record(Integer.parseInt(args.getString("record")), out); return; }

        rxThread = new HandlerThread("xr-ime-rx");
        rxThread.start();
        IntentFilter f = new IntentFilter();
        f.addAction(ReplayIme.ACTION_DONE);
        f.addAction(ReplayIme.ACTION_PONG);
        f.addAction(ReplayIme.ACTION_HOST);
        Handler h = new Handler(rxThread.getLooper());
        // exported: the test keyboard answers here from the test package's own process. One call on every API level;
        // ContextCompat resolves here because this instrumentation runs in the app's process (the app's androidx.core)
        ContextCompat.registerReceiver(app, rx, f, null, h, ContextCompat.RECEIVER_EXPORTED);

        // the test keyboard becomes the device's keyboard for this run; everything changed here is restored at the end
        shell("input keyevent KEYCODE_WAKEUP");
        shell("wm dismiss-keyguard");
        previousStayOn = shell("settings get global stay_on_while_plugged_in").trim();
        previousShowImeHard = shell("settings get secure show_ime_with_hard_keyboard").trim();
        shell("svc power stayon true");
        previousIme = shell("settings get secure default_input_method").trim();
        shell("settings put secure show_ime_with_hard_keyboard 1");
        // a test keyboard installed a moment ago may not be listed yet (API 33 runs 47584752061: "ime enable" printed
        // nothing, the keyboard never connected): ask again for up to 30 s
        String enabled = "";
        for (int i = 0; i < 30 && !enabled.contains("enabled"); i++) {
            if (i > 0) SystemClock.sleep(1000);
            enabled = shell("ime enable " + IME_ID).trim();
        }
        status("ime enable: " + enabled);
        status("ime set: " + shell("ime set " + IME_ID).trim());
        report.put("previousIme", previousIme);
        report.put("previousSettings", new JSONObject().put("stay_on_while_plugged_in", previousStayOn)
                .put("show_ime_with_hard_keyboard", previousShowImeHard));

        JSONObject corpus = new JSONObject(readAsset("ime/corpus.json"));
        JSONObject models = corpus.getJSONObject("models");
        List<JSONObject[]> runs = plan(corpus, models);
        status("corpus: " + runs.size() + " runs (sequence x keyboard)");

        Activity activity = launchHarness();
        harness = new EditorHarness(activity, getContext());
        runOnMainSync(harness::install);
        waitForIdleSync();
        report.put("harnessActivity", activity.getClass().getName());
        report.put("androidInputLayerPresent", harness.hasAndroidInput());
        // the shipped bridge (web/xr-bridge-android.js: focus guard, save-end hook) behind a stub port, not bridge.js
        report.put("productionBridge", harness.hasAndroidBridge());

        // 1. the control: a native EditText gets each sequence (what Android itself makes of the keyboard's calls)
        Map<String, JSONObject> control = new HashMap<>();
        JSONObject ctlInfo = focusControl();
        report.put("controlEditorInfo", ctlInfo);
        List<JSONObject[]> otherRuns = otherPlan(corpus, models);
        List<JSONObject[]> controlRuns = new ArrayList<>(runs);
        for (JSONObject[] r : otherRuns) if (!contains(controlRuns, r)) controlRuns.add(r);
        for (JSONObject[] r : controlRuns) {
            if (isSnapshotOracle(r[0])) continue;                       // judged against the editor's own state
            control.put(key(r), replayControl(r[0], r[1]));
        }

        JSONArray controls = new JSONArray();
        for (JSONObject[] r : runs) {
            JSONObject c = control.get(key(r));
            if (c == null) continue;
            String want = expectFor(r[0], c.optJSONObject("ime"));
            controls.put(new JSONObject().put("id", r[0].getString("id")).put("keyboard", r[1].getString("name"))
                    .put("text", c.optString("text")).put("expect", want)
                    .put("matchesExpect", norm(c.optString("text")).equals(norm(want))));
        }
        report.put("controls", controls);
        writeReport();

        // 2. the editor, in each mode
        List<String> modes = new ArrayList<>(Arrays.asList(args.getString("modes", "baseline,fix").split(",")));
        if (!harness.hasAndroidInput()) modes.retainAll(Arrays.asList("baseline"));
        String query = "doctype=word&title=ime-test.docx&lang=en&theme=light&layout=compact&platform=android";
        JSONObject ready = openEditor(query);
        report.put("editorReady", ready);
        if (!ready.optBoolean("ok")) {
            // e.g. an emulator image whose stock WebView is too old for the editors: reported (NOT RUN), not a crash;
            // scripts/ime/summarize.py decides whether that is allowed on this image (--allow-unavailable-below)
            report.put("editorUnavailable", "the editor did not open in this WebView (" + ready.optString("ua", "?") + ")");
            status("EDITOR UNAVAILABLE: " + ready.toString().substring(0, Math.min(600, ready.toString().length())));
            modes.clear();
        }
        JSONObject webInfo = null;
        for (String mode : modes) {
            setMode(mode);
            webInfo = focusEditor();
            for (JSONObject[] r : runs) {
                results.put(replayEditor(mode, r[0], r[1], control.get(key(r))));
                writeReport();
            }
        }
        report.put("webEditorInfo", webInfo);
        if (webInfo != null) report.put("editorInfoParity", parity(ctlInfo, webInfo));

        // 3. typing-safety + save -> .docx (Arabic right-to-left blank), in a fresh editor view
        if (!modes.isEmpty() && !"0".equals(args.getString("save", "1"))) typingSafety(corpus, models, control, modes);

        // 4. spreadsheet cells and slide text (the layer is off there by design): no regression
        if (!modes.isEmpty() && !"0".equals(args.getString("other", "1"))) otherEditors(corpus, otherRuns, control, modes);

        // totals
        int pass = 0, fail = 0;
        JSONObject byMode = new JSONObject();
        for (int i = 0; i < results.length(); i++) {
            JSONObject r = results.getJSONObject(i);
            JSONObject m = byMode.optJSONObject(r.getString("mode"));
            if (m == null) { m = new JSONObject().put("pass", 0).put("fail", 0); byMode.put(r.getString("mode"), m); }
            if (r.optBoolean("pass")) { pass++; m.put("pass", m.getInt("pass") + 1); }
            else { fail++; m.put("fail", m.getInt("fail") + 1); }
        }
        report.put("totals", new JSONObject().put("pass", pass).put("fail", fail).put("byMode", byMode));
        report.put("finishedAt", System.currentTimeMillis());
        writeReport();
        out.putString("summary", report.getJSONObject("totals").toString());
        status("totals " + report.getJSONObject("totals"));
    }

    /**
     * Record mode (plan M1, on a real phone): `am instrument -w -e record 300 [-e lang ar] ...` opens the editor with
     * the device's OWN keyboard and logs every InputConnection call it makes for that many seconds while a person
     * types (RecordingWebView). Nothing is switched or replayed. Output: ime-report/recording-<time>.json - the calls
     * in the corpus "ic" format, the keyboard's id, the editor field's EditorInfo and the document text at the end.
     */
    private void record(int seconds, Bundle out) throws Exception {
        shell("input keyevent KEYCODE_WAKEUP");
        report.put("mode", "record");
        report.put("keyboard", shell("settings get secure default_input_method").trim());
        Activity activity = launchHarness();
        harness = new EditorHarness(activity, getContext());
        runOnMainSync(() -> harness.install(true));
        waitForIdleSync();
        String lang = "ar".equals(args.getString("lang")) ? "ar" : "en";
        JSONObject ready = openEditor("doctype=word&title=recording.docx&lang=" + lang + "&theme=light&layout=compact&platform=android");
        report.put("editorReady", ready);
        if (!ready.optBoolean("ok")) throw new IllegalStateException("editor did not open: " + ready);
        js(Js.mode(args.containsKey("fix") ? "{on:true,context:32}" : "{on:false}"), 5000);
        tap(harness.web, 0.5f, 0.42f);
        RecordingWebView rec = (RecordingWebView) harness.web;
        status("RECORDING for " + seconds + " s: type in the editor with the phone's own keyboard now ("
                + report.getString("keyboard") + ")");
        long until = SystemClock.uptimeMillis() + seconds * 1000L;
        while (SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(Math.min(15000, Math.max(0, until - SystemClock.uptimeMillis())));
            synchronized (rec.calls) { status("recorded " + rec.calls.length() + " calls"); }
        }
        JSONObject doc = settle(Js.READ);
        synchronized (rec.calls) {
            report.put("calls", new JSONArray(rec.calls.toString()));
            report.put("editorInfos", new JSONArray(rec.editorInfos.toString()));
        }
        report.put("documentText", doc.optString("text"));
        report.put("events", doc.opt("trace"));
        File f = new File(outDir, "recording-" + System.currentTimeMillis() + ".json");
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(report.toString(1).getBytes(StandardCharsets.UTF_8)); }
        out.putString("recording", f.getAbsolutePath());
        status("recording saved: " + f.getAbsolutePath());
    }

    private Activity launchHarness() {
        Context app = getTargetContext();
        Intent launch = new Intent(Intent.ACTION_MAIN);
        launch.setClassName(app.getPackageName(), HARNESS_ACTIVITY);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return startActivitySync(launch);
    }

    /** sequence x keyboard model pairs, optionally filtered with -e ids a,b ("device": "hardware" = one run, no model) */
    private List<JSONObject[]> plan(JSONObject corpus, JSONObject models) throws Exception {
        String only = args.getString("ids", "");
        List<String> ids = only.isEmpty() ? null : Arrays.asList(only.split(","));
        List<JSONObject[]> runs = new ArrayList<>();
        JSONArray seqs = corpus.getJSONArray("sequences");
        for (int i = 0; i < seqs.length(); i++) {
            JSONObject s = seqs.getJSONObject(i);
            if (ids != null && !ids.contains(s.getString("id"))) continue;
            if ("hardware".equals(s.optString("device"))) {
                runs.add(new JSONObject[]{s, new JSONObject().put("name", "hardware")});
                continue;
            }
            JSONArray kb = s.getJSONArray("keyboards");
            for (int k = 0; k < kb.length(); k++) runs.add(new JSONObject[]{s, model(models, kb.getString(k))});
        }
        return runs;
    }

    /** the spreadsheet / slide runs (corpus "otherEditors": the same sequence x keyboard pairs, typed into a cell and
     *  into a slide's title) */
    private List<JSONObject[]> otherPlan(JSONObject corpus, JSONObject models) throws Exception {
        List<JSONObject[]> runs = new ArrayList<>();
        JSONObject other = corpus.optJSONObject("otherEditors");
        if (other == null || "0".equals(args.getString("other", "1"))) return runs;
        JSONArray list = other.getJSONArray("runs");
        for (int i = 0; i < list.length(); i++) {
            JSONArray p = list.getJSONArray(i);
            JSONObject seq = sequence(corpus, p.getString(0));
            if (seq != null) runs.add(new JSONObject[]{seq, model(models, p.getString(1))});
        }
        return runs;
    }

    private static JSONObject model(JSONObject models, String name) throws Exception {
        JSONObject m = new JSONObject(models.getJSONObject(name).toString());
        m.put("name", name);
        return m;
    }

    private static JSONObject sequence(JSONObject corpus, String id) throws Exception {
        JSONArray seqs = corpus.getJSONArray("sequences");
        for (int i = 0; i < seqs.length(); i++) if (id.equals(seqs.getJSONObject(i).getString("id"))) return seqs.getJSONObject(i);
        return null;
    }

    private static String key(JSONObject[] r) throws Exception {
        return r[0].getString("id") + "|" + r[1].getString("name");
    }

    private static boolean contains(List<JSONObject[]> runs, JSONObject[] r) throws Exception {
        for (JSONObject[] x : runs) if (key(x).equals(key(r))) return true;
        return false;
    }

    private static boolean isSnapshotOracle(JSONObject seq) {
        return seq.optJSONObject("oracle") != null;
    }

    /** What a person expects from the sequence: "expect", or "expectNoAutoCorrect" when the keyboard did not
     *  autocorrect in that field (its EditorInfo said no, KeyboardPlayer report "autoCorrect": false). */
    private static String expectFor(JSONObject seq, JSONObject ime) {
        if (ime != null && !ime.optBoolean("autoCorrect", true) && seq.has("expectNoAutoCorrect"))
            return seq.optString("expectNoAutoCorrect");
        return seq.optString("expect");
    }

    /** The control and the editor field must look alike to a keyboard (class, variation and the flags LatinIME reads
     *  for autocorrection / suggestions / Enter), or the comparison is not fair. */
    private static JSONObject parity(JSONObject ctl, JSONObject web) throws Exception {
        String[] k = {"variation", "noSuggestions", "autoCorrect", "multiLine", "capSentences", "enterAction",
                "keyboardAutoCorrects", "keyboardShowsSuggestions"};
        JSONObject o = new JSONObject();
        boolean same = ctl != null && web != null;
        JSONArray diff = new JSONArray();
        for (String x : k) {
            Object a = ctl == null ? null : ctl.opt(x), b = web == null ? null : web.opt(x);
            if (a == null ? b != null : !a.equals(b)) { same = false; diff.put(x + ": control " + a + " / editor " + b); }
        }
        o.put("same", same);
        o.put("diff", diff);
        return o;
    }

    // ------------------------------------------------------------------------------------------------ control

    private JSONObject focusControl() throws Exception {
        runOnMainSync(() -> harness.control.setText(""));
        for (int attempt = 0; attempt < 4; attempt++) {
            tap(harness.control, 0.5f, 0.5f);
            JSONObject info = waitBound(false, 8000);
            if (info != null) return info;
        }
        throw new IllegalStateException("the test keyboard never connected to the control field: " + ping(3000));
    }

    private JSONObject replayControl(JSONObject seq, JSONObject model) throws Exception {
        runOnMainSync(() -> harness.control.setText(""));
        SystemClock.sleep(250);
        JSONObject res = "hardware".equals(model.optString("name")) ? hardware(seq) : replay(seq, model, "control");
        SystemClock.sleep(250);
        final String[] text = new String[1];
        runOnMainSync(() -> text[0] = harness.control.getText().toString());
        JSONObject c = new JSONObject();
        c.put("text", text[0]);
        c.put("ime", res);
        return c;
    }

    // ------------------------------------------------------------------------------------------------ editor

    private JSONObject openEditor(String query) throws Exception {
        runOnMainSync(() -> harness.load(query));
        long until = SystemClock.uptimeMillis() + 300_000;
        JSONObject st = new JSONObject();
        while (SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(1000);
            try { st = new JSONObject(js(Js.READY, 5000)); } catch (Exception e) { st = new JSONObject().put("err", String.valueOf(e)); }
            if (st.optBoolean("ok")) {
                SystemClock.sleep(1500);                     // the UI wires its controllers after "ready"
                return st;
            }
        }
        st.put("console", tail(harness.console.toString(), 6000));
        return st;
    }

    private void setMode(String mode) throws Exception {
        currentMode = mode;
        // baseline = the layer switched off; fix = its defaults; fix0 / fix1 = no context / one character of context
        String opts = "baseline".equals(mode) ? "{on:false}"
                : "fix0".equals(mode) ? "{on:true,context:0}"
                : "fix1".equals(mode) ? "{on:true,context:1}" : "{on:true,context:32}";
        String r = js(Js.mode(opts), 5000);
        status("mode " + mode + ": " + r);
    }

    private JSONObject focusEditor() throws Exception {
        for (int attempt = 0; attempt < 6; attempt++) {
            tap(harness.web, 0.5f, attempt % 2 == 0 ? 0.42f : 0.55f);
            JSONObject info = waitBound(true, 8000);
            if (info != null) return info;
        }
        throw new IllegalStateException("the test keyboard never connected to the editor: " + ping(3000)
                + " / " + js(Js.STATE, 5000));
    }

    private void ensureBound() throws Exception {
        JSONObject bound = ping(3000);
        if (bound == null || !bound.optBoolean("web") || !bound.optBoolean("hasConnection")) focusEditor();
    }

    private JSONObject replayEditor(String mode, JSONObject seq, JSONObject model, JSONObject ctl) throws Exception {
        JSONObject r = new JSONObject();
        r.put("mode", mode);
        r.put("id", seq.getString("id"));
        r.put("keyboard", model.getString("name"));
        r.put("what", seq.optString("what"));
        if (seq.has("modelDependent")) r.put("modelDependent", seq.getString("modelDependent"));
        String reset = js(Js.RESET, 8000);
        SystemClock.sleep(400);
        JSONObject bound = ping(3000);
        if (bound == null || !bound.optBoolean("web") || !bound.optBoolean("hasConnection")) {
            focusEditor();
            reset = js(Js.RESET, 8000);
            SystemClock.sleep(400);
        }
        lastSnapshot = null;
        boolean hw = "hardware".equals(model.optString("name"));
        JSONObject ime = hw ? hardware(seq) : replay(seq, model, "editor");
        JSONObject doc = settle(Js.READ);
        String editor = norm(doc.optString("text"));
        // the reference: the native field's text for the same keyboard calls, or (oracle) the editor's own state right
        // after a host step (Undo...) with the keyboard's later edits applied - the control cannot model Word's Undo
        String control;
        String oracleError = null;
        JSONObject oracle = seq.optJSONObject("oracle");
        if (oracle != null) {
            r.put("oracle", oracle);
            r.put("snapshot", lastSnapshot);
            if (lastSnapshot == null) { oracleError = "no snapshot from the host step"; control = ""; }
            else if (!lastSnapshot.optBoolean("atEnd")) {
                oracleError = "the caret was not at the end of the document after the host step: " + lastSnapshot;
                control = "";
            } else {
                String base = norm(lastSnapshot.optString("text"));
                control = dropLast(base, oracle.optInt("dropLast", 0)) + oracle.optString("append", "");
            }
        } else {
            control = norm(ctl == null ? "" : ctl.optString("text"));
        }
        // exact, or different only where the editor's own AutoCorrect capitalised the first letter of a sentence (a
        // Word feature the engine applies to typed - not composed - text on every platform; the native field has none)
        boolean exact = editor.equals(control);
        boolean capOnly = !exact && sentenceFold(editor).equals(sentenceFold(control));
        boolean pass = (exact || capOnly) && ime.optBoolean("ok") && oracleError == null;
        // corpus "layerMin" {counter: n}: the layer path the sequence exists for must have run, at least n times, in
        // every mode with the layer on (a sequence that stops reaching its path must not keep passing unnoticed)
        JSONObject layerMin = seq.optJSONObject("layerMin");
        if (layerMin != null && !"baseline".equals(mode)) {
            JSONObject st = doc.optJSONObject("fix");
            StringBuilder miss = new StringBuilder();
            JSONArray names = layerMin.names();
            for (int i = 0; names != null && i < names.length(); i++) {
                String c = names.getString(i);
                int have = st == null ? 0 : st.optInt(c, 0), need = layerMin.optInt(c, 1);
                if (have < need) miss.append(miss.length() > 0 ? "; " : "").append(c).append(' ').append(have).append(" < ").append(need);
            }
            r.put("layerMin", layerMin);
            r.put("layerMinOk", miss.length() == 0);
            if (miss.length() > 0) {
                r.put("layerMinProblem", "the layer path this sequence covers did not run: " + miss);
                pass = false;
            }
        }
        r.put("exact", exact);
        if (capOnly) r.put("note", "engine AutoCorrect capitalised a sentence start");
        r.put("control", control);
        r.put("editor", editor);
        String want = expectFor(seq, ime);
        if (oracle == null && seq.has("expect")) {
            r.put("expect", want);
            r.put("controlMatchesExpect", control.equals(norm(want)));
        }
        if (oracleError != null) r.put("oracleError", oracleError);
        r.put("diff", pass ? "" : diff(control, editor));
        r.put("reset", reset);
        r.put("textarea", doc.opt("area"));
        r.put("composition", doc.opt("comp"));
        r.put("events", doc.opt("trace"));
        r.put("fix", doc.opt("fix"));                 // the layer's counters for THIS run (RESET zeroes them)
        if (doc.has("err")) r.put("readError", doc.optString("err"));
        r.put("imeCalls", ime.opt("calls"));
        r.put("imeField", ime.opt("field"));
        r.put("imeAutoCorrect", ime.opt("autoCorrect"));
        r.put("imeHost", ime.opt("host"));
        r.put("imeUnexpectedSelectionMoves", ime.opt("unexpectedSelectionMoves"));
        r.put("controlImeCalls", ctl != null && ctl.optJSONObject("ime") != null ? ctl.getJSONObject("ime").opt("calls") : null);
        if (!ime.optBoolean("ok")) r.put("imeError", ime.optString("error"));
        // Undo / Redo over the whole run: nothing left after Undo, the typed text back after Redo, no odd steps
        JSONObject undo = undoCheck(seq, ime.optJSONArray("calls"), editor, control);
        r.put("undo", undo);
        r.put("pass", pass);
        status((pass ? "PASS " : "FAIL ") + mode + " " + seq.getString("id") + " [" + model.getString("name") + "]"
                + (pass ? "" : "  reference=" + quote(control) + " editor=" + quote(editor))
                + (r.has("layerMinProblem") ? "  " + r.optString("layerMinProblem") : "")
                + (undo.optBoolean("ok") ? "" : "  UNDO " + undo.optString("problem")));
        return r;
    }

    /**
     * Undo until there is nothing to undo (RESET cleared the history, so that is the empty document), then Redo until
     * there is nothing to redo. ok = empty after Undo, the run's text after Redo, and no undo step holds a character
     * that is in neither the typed text nor the reference; for runs that only append ("monotone": letters, words,
     * Enter, emoji - no deletion, no caret move, no host step in the sequence, AND no deleting / re-composing call
     * by the keyboard itself, e.g. double-space period or smart punctuation) every undo step must be a start of the
     * text.
     */
    private JSONObject undoCheck(JSONObject seq, JSONArray imeCalls, String editor, String reference) throws Exception {
        JSONObject u;
        try { u = new JSONObject(js(Js.UNDO_ALL, 30000)); } catch (Exception e) { u = new JSONObject().put("err", String.valueOf(e)); }
        JSONObject o = new JSONObject();
        if (u.has("err")) {
            o.put("ok", false).put("problem", "undo check failed: " + u.optString("err"));
            return o;
        }
        String afterUndo = norm(u.optString("afterUndo"));
        String afterRedo = norm(u.optString("afterRedo"));
        JSONArray states = u.optJSONArray("states");
        Set<Integer> allowed = new HashSet<>();
        addCodePoints(allowed, editor);
        addCodePoints(allowed, reference);
        addCodePoints(allowed, typedText(seq));
        allowed.add((int) '\n');
        String odd = null;
        boolean monotone = isMonotone(seq) && !keyboardEdits(imeCalls);
        String foldEnd = sentenceFold(editor);
        for (int i = 0; states != null && i < states.length() && odd == null; i++) {
            String s = norm(states.optString(i));
            for (int k = 0; k < s.length(); ) {
                int cp = s.codePointAt(k);
                k += Character.charCount(cp);
                if (!allowed.contains(cp)) { odd = "undo step " + (i + 1) + " holds " + quote(new String(Character.toChars(cp))) + ": " + quote(s); break; }
            }
            if (odd == null && monotone && !foldEnd.startsWith(sentenceFold(s)))
                odd = "undo step " + (i + 1) + " is not a start of the typed text: " + quote(s);
        }
        boolean empty = afterUndo.isEmpty();
        boolean redone = afterRedo.equals(editor);
        o.put("steps", u.optInt("steps"));
        o.put("redoSteps", u.optInt("redoSteps"));
        o.put("afterUndo", afterUndo);
        o.put("afterRedo", afterRedo);
        o.put("monotone", monotone);
        o.put("states", states);
        o.put("ok", empty && redone && odd == null);
        if (!empty) o.put("problem", "Undo did not get back to the empty document: " + quote(afterUndo));
        else if (!redone) o.put("problem", "Redo did not give the typed text back: " + quote(afterRedo));
        else if (odd != null) o.put("problem", odd);
        return o;
    }

    private static void addCodePoints(Set<Integer> set, String s) {
        if (s == null) return;
        for (int k = 0; k < s.length(); ) {
            int cp = s.codePointAt(k);
            k += Character.charCount(cp);
            set.add(cp);
            set.add(Character.toLowerCase(cp));
            set.add(Character.toUpperCase(cp));
        }
    }

    /** every text a sequence's user actions can put in the document (typed, picked, swiped, pasted, autocorrected) */
    private static String typedText(JSONObject seq) {
        StringBuilder b = new StringBuilder();
        JSONArray keys = seq.optJSONArray("keys");
        for (int i = 0; keys != null && i < keys.length(); i++) {
            JSONObject a = keys.optJSONObject(i);
            if (a == null) continue;
            for (String k : new String[]{"type", "key", "auto", "pick", "swipe", "emoji", "text", "hw"}) b.append(a.optString(k, ""));
            JSONArray ic = a.optJSONArray("ic");
            for (int j = 0; ic != null && j < ic.length(); j++) {
                JSONArray c = ic.optJSONArray(j);
                if (c != null && c.length() > 1 && c.opt(1) instanceof String) b.append(c.optString(1));
            }
        }
        return b.toString();
    }

    private static boolean isMonotone(JSONObject seq) {
        JSONArray keys = seq.optJSONArray("keys");
        if (keys == null || "hardware".equals(seq.optString("device"))) return false;
        for (int i = 0; i < keys.length(); i++) {
            JSONObject a = keys.optJSONObject(i);
            if (a == null) continue;
            if (a.has("bs") || a.has("ic") || a.has("host") || a.has("auto")) return false;
        }
        return true;
    }

    /**
     * Did the keyboard itself delete, move the caret or re-open a word during the run? (double-space period, smart
     * punctuation, autocorrect revert...) Then an earlier undo step need not be a start of the final text.
     */
    static boolean keyboardEdits(JSONArray calls) {
        for (int i = 0; calls != null && i < calls.length(); i++) {
            JSONArray c = calls.optJSONArray(i);
            if (c == null || c.length() < 2) continue;
            String name = c.optString(1);
            switch (name) {
                case "deleteSurroundingText": case "deleteSurroundingTextInCodePoints":
                case "setComposingRegion": case "setSelection":
                    return true;
                case "sendKeyEvent":
                    for (int k = 2; k < c.length(); k++) {
                        String v = c.optString(k);
                        if (v.contains("KEYCODE_DEL") || v.contains("KEYCODE_FORWARD_DEL")) return true;
                    }
                    break;
                default:
                    break;
            }
        }
        return false;
    }

    private static String dropLast(String s, int n) {
        int end = s.length();
        for (int i = 0; i < n && end > 0; i++) end = s.offsetByCodePoints(end, -1);
        return s.substring(0, end);
    }

    /**
     * Waits until the editor has taken in every keyboard call: the document text, the composition, the input field
     * and the field's event trace unchanged for 800 ms (3 s if a composition is still open), at most 30 s. The keyboard
     * finishing its calls is not enough: a burst (all calls within a few ms) is queued in the WebView, and on the
     * emulator the slide editor takes ~200 ms per event (run 47577795516 read the slide at "...over the la" after the
     * old fixed 6 s). Fonts for a new script also load asynchronously.
     */
    private JSONObject settle(String readJs) throws Exception {
        SystemClock.sleep(300);
        JSONObject last = null;
        String lastSig = null;
        long since = 0;
        long until = SystemClock.uptimeMillis() + 30000;
        while (SystemClock.uptimeMillis() < until) {
            JSONObject d = jsObj(readJs, 5000);
            long now = SystemClock.uptimeMillis();
            String sig = settleSignature(d);
            if (sig.equals(lastSig)) {
                if (now - since >= (d.optBoolean("comp") ? 3000 : 800)) return d;
            } else {
                lastSig = sig;
                since = now;
            }
            last = d;
            SystemClock.sleep(150);
        }
        return last == null ? new JSONObject() : last;
    }

    private static String settleSignature(JSONObject d) {
        JSONArray t = d.optJSONArray("trace");
        return d.optString("text") + '\u0000' + d.optBoolean("comp") + '\u0000' + d.optString("area") + '\u0000'
                + (t == null ? "-" : t.length() + ":" + t.opt(t.length() - 1));
    }

    // ------------------------------------------------------------------------------------------------ typing-safety

    /**
     * Plan M1 (2)/(3) and the typing-safety gate: in the Arabic (right-to-left) blank, an ASCII sentence, an Arabic
     * sentence, a mixed Arabic + English + digits line, 5x Enter, Bold (xr-host __xrToggle, as the app's Bold button)
     * and a word typed bold, Select All (__xrEditMenu, as the app's edit menu) - a screenshot after each step
     * (ime-report/shots) - then saved through the real save path. The .docx (text, effective paragraph direction, Bold
     * run, the empty lines) is checked by scripts/ime/summarize.py.
     */
    private void typingSafety(JSONObject corpus, JSONObject models, Map<String, JSONObject> control, List<String> modes)
            throws Exception {
        JSONArray saves = new JSONArray();
        JSONObject seq = corpus.getJSONObject("saveTest");
        JSONObject model = model(models, seq.optString("model", "gboard"));
        String k = seq.getString("id") + "|" + model.getString("name");
        focusControl();
        control.put(k, replayControl(seq, model));
        runOnMainSync(harness::recreateWeb);
        JSONObject arReady = openEditor("doctype=word&title=ime-save.docx&lang=ar&theme=light&layout=compact&platform=android");
        report.put("saveEditorReady", arReady);
        if (!arReady.optBoolean("ok")) {
            saves.put(new JSONObject().put("id", seq.getString("id")).put("pass", false)
                    .put("error", "the Arabic editor did not open").put("mode", "-"));
        } else {
            for (String mode : modes) {
                setMode(mode);
                focusEditor();
                saves.put(saveTest(mode, seq, model, control.get(k)));
                report.put("saveTests", saves);
                writeReport();
            }
        }
        report.put("saveTests", saves);
        writeReport();
    }

    private JSONObject saveTest(String mode, JSONObject seq, JSONObject model, JSONObject ctl) throws Exception {
        JSONObject r = new JSONObject();
        r.put("mode", mode);
        r.put("id", seq.getString("id"));
        r.put("keyboard", model.getString("name"));
        r.put("checks", seq.optJSONObject("checks"));
        js(Js.RESET, 8000);
        SystemClock.sleep(400);
        ensureBound();
        js("(function(){top.__xrSaved=null;return 'ok'})()", 3000);
        screenshot("typing-safety-" + mode + "-ts0-empty");
        JSONObject ime = replay(seq, model, "editor");
        JSONObject doc = settle(Js.READ);
        String editor = norm(doc.optString("text"));
        String control = norm(ctl.optString("text"));
        String expect = norm(seq.optString("expect"));
        r.put("control", control);
        r.put("editor", editor);
        r.put("expect", expect);
        r.put("host", ime.opt("host"));
        boolean typedOk = editor.equals(control) || sentenceFold(editor).equals(sentenceFold(control));
        r.put("typedOk", typedOk);
        r.put("controlMatchesExpect", control.equals(expect));
        // Select All (the last step): every typed line is selected
        String sel = js(Js.SELECTED_TEXT, 5000);
        String flat = sel == null ? "" : sel.replaceAll("\\s+", "");
        boolean allSelected = true;
        for (String line : expect.split("\n")) if (!line.trim().isEmpty() && !flat.contains(line.replaceAll("\\s+", ""))) allSelected = false;
        r.put("selectedText", sel);
        r.put("selectAllCoversText", allSelected);
        r.put("shots", shotsOf(ime.optJSONArray("host")));
        r.put("saveCall", js(Js.SAVE, 5000));
        JSONObject saved = null;
        long until = SystemClock.uptimeMillis() + 90_000;
        while (SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(500);
            String s = js("(function(){var s=top.__xrSaved;return s?JSON.stringify(s):'null'})()", 10000);
            if (s != null && !"null".equals(s)) { saved = new JSONObject(s); break; }
        }
        if (saved == null) {
            r.put("pass", false);
            r.put("error", "no save within 90 s");
            r.put("log", js("(function(){return JSON.stringify((top.__xrLog||[]).slice(-20))})()", 5000));
            status("FAIL typing-safety " + mode + ": no save");
            return r;
        }
        byte[] docx = Base64.decode(saved.getString("b64"), Base64.DEFAULT);
        File f = new File(outDir, "save-" + mode + "-" + Build.VERSION.SDK_INT + ".docx");
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(docx); }
        DocxText dt = new DocxText(docx);
        String saved_ = norm(dt.text()).replaceAll("\n+$", "");
        // the file must hold exactly what the editor showed (and that, the keyboard's text: typedOk)
        String shown = editor.replaceAll("\n+$", "");
        boolean pass = saved_.equals(shown) && typedOk && allSelected && ime.optBoolean("ok");
        r.put("docxEqualsEditor", saved_.equals(shown));
        r.put("savedBytes", docx.length);
        r.put("savedFile", f.getName());
        r.put("docxText", saved_);
        r.put("docxParagraphs", dt.paragraphs.size());
        r.put("pass", pass);           // + summarize.py: paragraph direction, Bold run, empty lines (from the file)
        r.put("diff", pass ? "" : diff(shown, saved_));
        r.put("imeCalls", ime.opt("calls"));
        if (!ime.optBoolean("ok")) r.put("imeError", ime.optString("error"));
        status((pass ? "PASS" : "FAIL") + " typing-safety " + mode + ": docx=" + quote(saved_) + " control="
                + quote(control) + " selectAll=" + allSelected);
        return r;
    }

    private static JSONArray shotsOf(JSONArray host) {
        JSONArray a = new JSONArray();
        for (int i = 0; host != null && i < host.length(); i++) {
            JSONObject h = host.optJSONObject(i);
            JSONObject res = h == null ? null : h.optJSONObject("result");
            if (res != null && res.has("shot")) a.put(res.optString("shot"));
        }
        return a;
    }

    // ------------------------------------------------------------------------------------------------ cells, slides

    /**
     * Spreadsheet cell editing and slide text go through the same CTextInput2, but xr-android-input.js stays off
     * there (it acts on Word documents only). Typed into a cell (the cell the tap selected; read from the cell editor,
     * then the cell's value once it is closed) and into a slide's title (sdkjs types into the empty title when nothing
     * is selected), in each mode: no regression = the same text with the layer on as off, and the layer's counters
     * stay 0. The native field's text is reported as the reference (a difference there is the engine's own
     * behaviour, the same with and without the layer).
     */
    private void otherEditors(JSONObject corpus, List<JSONObject[]> runs, Map<String, JSONObject> control, List<String> modes)
            throws Exception {
        JSONObject other = corpus.optJSONObject("otherEditors");
        JSONArray out = new JSONArray();
        if (other == null || runs.isEmpty()) { report.put("otherEditors", out); return; }
        String lang = other.optString("lang", "en");
        String[][] kinds = {{"cell", "xlsx"}, {"slide", "pptx"}};
        for (String[] kind : kinds) {
            runOnMainSync(harness::recreateWeb);
            JSONObject ready = openEditor("doctype=" + kind[0] + "&title=ime-" + kind[0] + "." + kind[1] + "&lang=" + lang
                    + "&theme=light&layout=compact&platform=android");
            report.put(kind[0] + "EditorReady", ready);
            if (!ready.optBoolean("ok")) {
                out.put(new JSONObject().put("kind", kind[0]).put("mode", "-").put("error", "the editor did not open"));
                continue;
            }
            for (String mode : modes) {
                setMode(mode);
                try {
                    focusEditor();
                } catch (Exception e) {
                    out.put(new JSONObject().put("kind", kind[0]).put("mode", mode).put("error", String.valueOf(e)));
                    continue;
                }
                for (JSONObject[] r : runs) {
                    try {
                        out.put(replayOther(kind[0], mode, r[0], r[1], control.get(key(r))));
                    } catch (Exception e) {
                        out.put(new JSONObject().put("kind", kind[0]).put("mode", mode).put("id", r[0].getString("id"))
                                .put("keyboard", r[1].getString("name")).put("error", String.valueOf(e)));
                    }
                    report.put("otherEditors", out);
                    writeReport();
                }
            }
        }
        report.put("otherEditors", out);
        writeReport();
    }

    private JSONObject replayOther(String kind, String mode, JSONObject seq, JSONObject model, JSONObject ctl) throws Exception {
        JSONObject r = new JSONObject();
        r.put("kind", kind);
        r.put("mode", mode);
        r.put("id", seq.getString("id"));
        r.put("keyboard", model.getString("name"));
        r.put("reset", js(Js.resetOther(kind), 15000));
        SystemClock.sleep(400);
        ensureBound();
        JSONObject ime = replay(seq, model, kind);
        JSONObject doc = settle(Js.readOther(kind));
        JSONObject done = jsObj(Js.commitOther(kind), 8000);
        String text = norm(done.has("text") ? done.optString("text") : doc.optString("text"));
        String reference = norm(ctl == null ? "" : ctl.optString("text"));
        r.put("text", text);
        r.put("whileEditing", norm(doc.optString("text")));
        r.put("commit", done);
        r.put("control", reference);
        r.put("matchesControl", text.equals(reference) || sentenceFold(text).equals(sentenceFold(reference)));
        JSONObject stats = doc.optJSONObject("fix");
        boolean idle = true;
        JSONArray counters = stats == null ? null : stats.names();      // every counter of the layer, not a fixed list
        for (int i = 0; counters != null && i < counters.length(); i++) {
            Object v = stats.opt(counters.getString(i));
            if (v instanceof Number && ((Number) v).intValue() != 0) idle = false;
        }
        r.put("fix", stats);
        r.put("layerIdle", idle);
        r.put("imeOk", ime.optBoolean("ok"));
        if (!ime.optBoolean("ok")) r.put("imeError", ime.optString("error"));
        r.put("imeCalls", ime.opt("calls"));
        r.put("events", doc.opt("trace"));
        if (doc.has("err")) r.put("readError", doc.optString("err"));
        status(kind + " " + mode + " " + seq.getString("id") + " [" + model.getString("name") + "] text=" + quote(text)
                + " control=" + quote(reference) + " layerIdle=" + idle);
        return r;
    }

    // ------------------------------------------------------------------------------------------------ keyboard

    /** Replays one sequence through the test keyboard; host steps are done here, in `target` ("control", "editor",
     *  "cell", "slide"), while the keyboard waits. */
    private JSONObject replay(JSONObject seq, JSONObject model, String target) throws Exception {
        String token = "r" + SystemClock.uptimeMillis();
        BlockingQueue<Intent> q = new ArrayBlockingQueue<>(64);
        waiting.put(token, q);
        JSONArray hostLog = new JSONArray();
        try {
            Intent i = new Intent(ReplayIme.ACTION_REPLAY);
            i.setPackage(TEST_PACKAGE);
            i.putExtra("token", token);
            i.putExtra("seq", seq.toString());
            i.putExtra("model", model.toString());
            if (args.containsKey("delay")) i.putExtra("delay", Integer.parseInt(args.getString("delay")));
            getTargetContext().sendBroadcast(i);
            long until = SystemClock.uptimeMillis() + 240_000;
            while (true) {
                long left = until - SystemClock.uptimeMillis();
                Intent in = left > 0 ? q.poll(left, TimeUnit.MILLISECONDS) : null;
                if (in == null) return new JSONObject().put("ok", false).put("error", "keyboard did not answer in 240 s").put("host", hostLog);
                if (ReplayIme.ACTION_HOST.equals(in.getAction())) {
                    JSONObject step = new JSONObject(String.valueOf(in.getStringExtra("step")));
                    JSONObject res;
                    try { res = host(target, step); } catch (Exception e) { res = new JSONObject().put("error", String.valueOf(e)); }
                    hostLog.put(new JSONObject().put("step", step).put("result", res));
                    Intent d = new Intent(ReplayIme.ACTION_HOST_DONE);
                    d.setPackage(TEST_PACKAGE);
                    d.putExtra("token", token);
                    d.putExtra("result", res.toString());
                    getTargetContext().sendBroadcast(d);
                    continue;
                }
                JSONObject r = new JSONObject(String.valueOf(in.getStringExtra("result")));
                r.put("host", hostLog);
                return r;
            }
        } finally {
            waiting.remove(token);
        }
    }

    /**
     * A user action outside the keyboard, in the field being typed into. Editor: the app's own hooks in xr-host.js
     * (__xrUndo = the top bar's Undo, __xrPaste = Paste with the clipboard's text, __xrEditMenu('selectall') = the edit
     * menu, __xrToggle('bold') = the Bold button). Control: the EditText's own Undo / paste (the text replaces the
     * selection) / selectAll; Bold has no meaning there. "shot": a screenshot after the step (editor only).
     */
    private JSONObject host(String target, JSONObject step) throws Exception {
        String op = step.getString("host");
        JSONObject r = new JSONObject().put("op", op).put("target", target);
        boolean page = !"control".equals(target);
        int n = Math.max(1, step.optInt("n", 1));
        if (page) r.put("waitedForCompositionEnd", awaitCompositionEnd());
        switch (op) {
            case "undo":
                for (int k = 0; k < n; k++) {
                    if (page) r.append("ret", js(Js.call("__xrUndo(false)"), 8000));
                    else runOnMainSync(() -> harness.control.onTextContextMenuItem(android.R.id.undo));
                }
                break;
            case "paste": {
                final String text = step.getString("text");
                if (page) r.put("ret", js(Js.call("__xrPaste(" + JSONObject.quote(text) + ")"), 8000));
                else runOnMainSync(() -> {
                    EditText c = harness.control;
                    int a = Math.max(0, Math.min(c.getSelectionStart(), c.getSelectionEnd()));
                    int b = Math.max(0, Math.max(c.getSelectionStart(), c.getSelectionEnd()));
                    c.getText().replace(a, b, text);
                });
                break;
            }
            case "selectAll":
                if (page) r.put("ret", js(Js.call("__xrEditMenu('selectall')"), 8000));
                else runOnMainSync(() -> harness.control.selectAll());
                break;
            case "bold":
                if (page) r.put("ret", js(Js.call("__xrToggle('bold',false)"), 8000));
                break;
            case "shot":
                break;
            default:
                throw new IllegalArgumentException("unknown host step " + op);
        }
        SystemClock.sleep(page ? 700 : 250);
        if ("editor".equals(target)) {
            r.put("snapshot", jsObj(Js.SNAPSHOT, 8000));
        } else if (!page) {
            final String[] t = new String[1];
            runOnMainSync(() -> t[0] = harness.control.getText().toString());
            r.put("snapshot", new JSONObject().put("text", t[0]));
        }
        if (step.has("shot") && page) r.put("shot", screenshot(step.optString("shot") + "-" + target + "-" + currentMode));
        if ("editor".equals(target)) lastSnapshot = r.optJSONObject("snapshot");
        return r;
    }

    /**
     * The keyboard model ends its word (finishComposingText) right before a host step, as the tap that starts the
     * step does; the editor gets that composition end asynchronously. A person cannot tap a menu item in the same
     * millisecond (and on Android the touch itself ends the editor's composition first), but the test can. In
     * select-all-replace with the Gboard model the next letter was then added after the word instead of replacing
     * the selection ("hellox"), in both modes, 4 of 12 runs (CI runs 47573262848 / 47577795516 / 47581660745), with
     * identical textarea events in passing and failing runs. Likely cause (sdkjs code, not proven): a compositionend
     * that arrives after Select All makes CTextInput2.onInput replace the composed word again, which shrinks the
     * selection to the paragraph mark.
     * So the step waits until the editor has closed the composition (at most 3 s). Returns the ms waited, -1 if the
     * composition was still open after 3 s.
     */
    private long awaitCompositionEnd() throws Exception {
        long t0 = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - t0 < 3000) {
            if ("false".equals(js(Js.call("AscCommon.g_inputContext.IsComposition"), 3000))) {
                long waited = SystemClock.uptimeMillis() - t0;
                SystemClock.sleep(100);
                return waited;
            }
            SystemClock.sleep(50);
        }
        return -1;
    }

    /**
     * A hardware keyboard (tablet, Chromebook, Bluetooth): key events injected into the focused window with the
     * keyboard source, as the input system delivers a physical keyboard - not through the soft keyboard's
     * InputConnection. "hw": text, as key events of the virtual keyboard map (Shift included); "hwKey": one key, with
     * "meta" ctrl / shift held (their own key events around it, as a real keyboard sends them) "n" times.
     */
    private JSONObject hardware(JSONObject seq) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        JSONArray log = new JSONArray();
        KeyCharacterMap kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        JSONArray keys = seq.optJSONArray("keys");
        try {
            for (int i = 0; keys != null && i < keys.length(); i++) {
                JSONObject a = keys.getJSONObject(i);
                if (a.has("hw")) {
                    KeyEvent[] evs = kcm.getEvents(a.getString("hw").toCharArray());
                    if (evs == null) throw new IllegalArgumentException("no key events for " + a.getString("hw"));
                    for (KeyEvent e : evs) {
                        sendKey(e.getAction(), e.getKeyCode(), e.getMetaState());
                        log.put(new JSONArray().put(SystemClock.uptimeMillis() - t0).put(e.getAction() == KeyEvent.ACTION_DOWN ? "down" : "up")
                                .put(KeyEvent.keyCodeToString(e.getKeyCode())).put(e.getMetaState()));
                        if (e.getAction() == KeyEvent.ACTION_UP) SystemClock.sleep(60);
                    }
                } else if (a.has("hwKey")) {
                    int code = KeyEvent.keyCodeFromString("KEYCODE_" + a.getString("hwKey"));
                    String m = a.optString("meta", "");
                    int modKey = "ctrl".equals(m) ? KeyEvent.KEYCODE_CTRL_LEFT : "shift".equals(m) ? KeyEvent.KEYCODE_SHIFT_LEFT : 0;
                    int meta = "ctrl".equals(m) ? KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
                            : "shift".equals(m) ? KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON : 0;
                    if (modKey != 0) sendKey(KeyEvent.ACTION_DOWN, modKey, meta);
                    for (int k = 0; k < Math.max(1, a.optInt("n", 1)); k++) {
                        sendKey(KeyEvent.ACTION_DOWN, code, meta);
                        sendKey(KeyEvent.ACTION_UP, code, meta);
                        log.put(new JSONArray().put(SystemClock.uptimeMillis() - t0).put("key").put(KeyEvent.keyCodeToString(code)).put(meta));
                        SystemClock.sleep(80);
                    }
                    if (modKey != 0) sendKey(KeyEvent.ACTION_UP, modKey, 0);
                }
            }
            SystemClock.sleep(300);
            return new JSONObject().put("ok", true).put("calls", log).put("autoCorrect", false);
        } catch (Exception e) {
            return new JSONObject().put("ok", false).put("error", String.valueOf(e)).put("calls", log);
        }
    }

    private void sendKey(int action, int code, int meta) {
        long now = SystemClock.uptimeMillis();
        sendKeySync(new KeyEvent(now, now, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                InputDevice.SOURCE_KEYBOARD));
    }

    private JSONObject ping(long timeoutMs) throws Exception {
        String token = "p" + SystemClock.uptimeMillis();
        BlockingQueue<Intent> q = new ArrayBlockingQueue<>(4);
        waiting.put(token, q);
        try {
            Intent i = new Intent(ReplayIme.ACTION_PING);
            i.setPackage(TEST_PACKAGE);
            i.putExtra("token", token);
            getTargetContext().sendBroadcast(i);
            Intent pong = q.poll(timeoutMs, TimeUnit.MILLISECONDS);
            return pong == null ? null : new JSONObject(pong.getStringExtra("info"));
        } finally {
            waiting.remove(token);
        }
    }

    /** Waits until the test keyboard is connected to the wanted field (web = the editor's hidden textarea). */
    private JSONObject waitBound(boolean web, long timeoutMs) throws Exception {
        long until = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < until) {
            JSONObject info = ping(2000);
            if (info != null && info.optBoolean("started") && info.optBoolean("hasConnection")
                    && info.optBoolean("web") == web) return info;
            SystemClock.sleep(300);
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private void tap(View v, float fx, float fy) {
        final int[] loc = new int[2];
        final int[] size = new int[2];
        runOnMainSync(() -> { v.getLocationOnScreen(loc); size[0] = v.getWidth(); size[1] = v.getHeight(); });
        float x = loc[0] + size[0] * fx, y = loc[1] + size[1] * fy;
        long down = SystemClock.uptimeMillis();
        MotionEvent e = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        sendPointerSync(e);
        e.recycle();
        SystemClock.sleep(70);
        e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        sendPointerSync(e);
        e.recycle();
        SystemClock.sleep(600);
    }

    /** A screenshot of the whole screen (the editor, the test keyboard's strip) into ime-report/shots. */
    private String screenshot(String name) {
        try {
            Bitmap b = getUiAutomation().takeScreenshot();
            if (b == null) return "error: no screenshot";
            File d = new File(outDir, "shots");
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
            File f = new File(d, name.replaceAll("[^A-Za-z0-9._-]", "_") + ".png");
            try (FileOutputStream o = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
            b.recycle();
            return "shots/" + f.getName();
        } catch (Exception e) {
            return "error: " + e;
        }
    }

    /** js() for a script that returns JSON: the object, or {err} when it did not run / answered nothing. */
    private JSONObject jsObj(String expr, long timeoutMs) {
        try {
            String v = js(expr, timeoutMs);
            return v == null ? new JSONObject().put("err", "no answer") : new JSONObject(v);
        } catch (Exception e) {
            try { return new JSONObject().put("err", String.valueOf(e)); } catch (Exception ignored) { return new JSONObject(); }
        }
    }

    /** Evaluates an expression in the editor page's top frame; returns its (string) value. */
    String js(String expr, long timeoutMs) throws Exception {
        final String[] out = new String[1];
        final CountDownLatch latch = new CountDownLatch(1);
        runOnMainSync(() -> harness.web.evaluateJavascript(expr, v -> { out[0] = v; latch.countDown(); }));
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw new IllegalStateException("js timeout");
        String v = out[0];
        if (v == null || "null".equals(v)) return null;
        if (v.startsWith("\"")) return new JSONArray("[" + v + "]").getString(0);
        return v;
    }

    private String shell(String cmd) {
        try {
            ParcelFileDescriptor pfd = getUiAutomation().executeShellCommand(cmd);
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                return b.toString(StandardCharsets.UTF_8.name());
            }
        } catch (Exception e) {
            return "error: " + e;
        }
    }

    private String readAsset(String path) throws IOException {
        try (InputStream in = getContext().getAssets().open(path)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void writeReport() {
        try {
            report.put("results", results);
            if (harness != null) report.put("consoleTail", tail(harness.console.toString(), 20000));
            File f = new File(outDir, "report-api" + Build.VERSION.SDK_INT + ".json");
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(report.toString(1).getBytes(StandardCharsets.UTF_8)); }
        } catch (Exception e) {
            Log.e(TAG, "report", e);
        }
    }

    private void status(String line) {
        Log.i(TAG, line);
        Bundle b = new Bundle();
        b.putString(Instrumentation.REPORT_KEY_STREAMRESULT, line + "\n");
        sendStatus(1, b);
    }

    /** Puts back the keyboard and the two settings the run changed (it may run on a person's phone in record mode). */
    private void cleanup() {
        try {
            if (previousIme != null && !previousIme.isEmpty() && !"null".equals(previousIme)) shell("ime set " + previousIme);
            shell("ime disable " + IME_ID);
            restoreSetting("global", "stay_on_while_plugged_in", previousStayOn);
            restoreSetting("secure", "show_ime_with_hard_keyboard", previousShowImeHard);
        } catch (Exception ignored) { }
        try { getTargetContext().unregisterReceiver(rx); } catch (Exception ignored) { }
        if (rxThread != null) rxThread.quitSafely();
    }

    private void restoreSetting(String ns, String name, String value) {
        if (value == null) return;                                       // never read: never changed
        if (value.isEmpty() || "null".equals(value)) shell("settings delete " + ns + " " + name);
        else if (value.matches("-?[0-9]+")) shell("settings put " + ns + " " + name + " " + value);
    }

    /**
     * Lower-cases the first letter of each paragraph and of each sentence (after . ! ? and spaces). Public: the shipped
     * editor's keyboard rounds (EngineSpikeTest#l) count a sentence-start capital the same way (PASS*).
     */
    public static String sentenceFold(String s) {
        StringBuilder b = new StringBuilder(s.length());
        boolean start = true;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (start && Character.isLetter(cp)) { b.appendCodePoint(Character.toLowerCase(cp)); start = false; continue; }
            b.appendCodePoint(cp);
            if (cp == '\n' || cp == '.' || cp == '!' || cp == '?') start = true;
            else if (cp != ' ' && cp != 0xA0) start = false;
        }
        return b.toString();
    }

    static String norm(String s) {
        return s == null ? "" : s.replace(' ', ' ').replace("\r\n", "\n").replace('\r', '\n');
    }

    static String quote(String s) {
        return JSONObject.quote(s);
    }

    static String tail(String s, int n) {
        return s.length() <= n ? s : s.substring(s.length() - n);
    }

    /** "at code point i: control has ..., editor has ..." for the first difference. */
    static String diff(String a, String b) {
        int i = 0;
        int n = Math.min(a.length(), b.length());
        while (i < n && a.charAt(i) == b.charAt(i)) i++;
        String ea = a.substring(i, Math.min(a.length(), i + 12)), eb = b.substring(i, Math.min(b.length(), i + 12));
        return "first difference at " + i + ": reference " + quote(ea) + " vs editor " + quote(eb)
                + " (lengths " + a.length() + " / " + b.length() + ")";
    }

    /** The JavaScript the harness runs in the editor page (top frame; the editor is its same-origin iframe). */
    static final class Js {
        static final String FRAME =
                "function F(){var fs=document.getElementsByTagName('iframe');for(var i=0;i<fs.length;i++){"
                        + "try{var w=fs[i].contentWindow;if(w&&w.AscCommon&&w.__xrApi)return w;}catch(e){}}return null;}";

        /** tx(element, out): the text of a paragraph / run / container from the run elements' code points
         *  (Paragraph.GetText builds it with String.fromCharCode, which cuts emoji to 16 bits). Needs w, R. */
        static final String TX = "var tx=function(el,o){if(!el)return;var c=el.Content;if(el instanceof R){for(var k=0;k<c.length;k++){var it=c[k];"
                + "if((it.IsText&&it.IsText())||(it.IsSpace&&it.IsSpace()))o.push(String.fromCodePoint(it.GetCodePoint()));"
                + "else if(it.IsTab&&it.IsTab())o.push('\\t');else if(it.IsBreak&&it.IsBreak())o.push('\\n');}return;}"
                + "if(c&&typeof c.length==='number')for(var j=0;j<c.length;j++)tx(c[j],o);};"
                + "var paras=function(content){var out=[];for(var i=0;i<content.length;i++){var o=[];tx(content[i],o);out.push(o.join(''));}return out.join('\\n');};";

        /** The Android input layer's counters (zeroed by RESET: they count ONE run). */
        static final String STATS = "var stats=function(){return w.__xrAndroidInput?w.__xrAndroidInput.stats:null;};"
                + "var zero=function(){var X=w.__xrAndroidInput;if(!X)return;var s=X.stats;for(var k in s)s[k]=typeof s[k]==='number'?0:'';};";

        static final String READY = "(function(){" + FRAME + "try{var w=F(),cmds=top.__xrCmds||[],rd=false;"
                + "for(var i=0;i<cmds.length;i++)if(cmds[i][0]==='ready')rd=true;"
                + "var a=w&&w.__xrApi,ld=a&&((a.WordControl&&a.WordControl.m_oLogicDocument)||(a.wb&&a.wbModel));"
                + "var ic=w&&w.AscCommon.g_inputContext;"
                + "return JSON.stringify({ok:!!(rd&&ld&&ic),ready:rd,api:!!a,doc:!!ld,input:!!ic,ua:navigator.userAgent,"
                + "fix:!!(w&&w.__xrAndroidInput),fixInstalled:!!(w&&w.__xrAndroidInput&&w.__xrAndroidInput.installed),"
                + "log:(top.__xrLog||[]).slice(-8)});"
                + "}catch(e){return JSON.stringify({ok:false,err:String(e),log:(top.__xrLog||[]).slice(-8)})}})()";

        static final String STATE = "(function(){" + FRAME + "var w=F();if(!w)return 'no editor frame';"
                + "var d=w.document.activeElement;return 'active='+(d&&(d.id||d.tagName))+' focus='+w.document.hasFocus();})()";

        static String mode(String opts) {
            return "(function(){" + FRAME + "var w=F();if(!w)return 'no editor';var x=w.__xrAndroidInput;"
                    + "if(!x)return 'no android input layer';x.set(" + opts + ");"
                    + "var ic=w.AscCommon.g_inputContext;if(ic&&!ic.IsComposition)ic.clear();"
                    + "return JSON.stringify(x.opts)+' on='+x.on;})()";
        }

        /** w.<expr> in the editor frame (the app's xr-host.js hooks), as a string. */
        static String call(String expr) {
            return "(function(){" + FRAME + "var w=F();if(!w)return 'no editor';try{return String(w." + expr
                    + ");}catch(e){return 'error '+e;}})()";
        }

        /** Empties the document (select all + delete) and the engine's input field, clears the undo history (the
         *  run's Undo check starts from here) and zeroes the layer's counters; the caret stays in the page. */
        static final String RESET = "(function(){" + FRAME + "var w=F();if(!w)return 'no editor';" + STATS
                + "try{var a=w.__xrApi,ic=w.AscCommon.g_inputContext;if(ic&&ic.apiCompositeEnd)ic.apiCompositeEnd();"
                + "a.asc_EditSelectAll();a.asc_Remove();if(ic)ic.clear();w.__xrImeTrace&&(w.__xrImeTrace.length=0);"
                + "var H=w.AscCommon.History;if(H&&H.Clear)H.Clear();zero();"
                + "var ld=a.WordControl.m_oLogicDocument;return 'paragraphs='+ld.Content.length+' area='+JSON.stringify(ic&&ic.HtmlArea.value)"
                + "+' history='+(H?H.Points.length:'?');"
                + "}catch(e){return 'reset error '+e}})()";

        /** The document's text (paragraphs joined by \n), the engine's composition state, its input field, the
         *  event trace of the last sequence and the Android input layer's counters for this run. */
        static final String READ = "(function(){" + FRAME + "var w=F();if(!w)return JSON.stringify({err:'no editor'});" + STATS
                + "try{var a=w.__xrApi,ld=a.WordControl.m_oLogicDocument,ic=w.AscCommon.g_inputContext;"
                + "var R=w.AscWord&&w.AscWord.ParaRun;if(!R)return JSON.stringify({err:'AscWord.ParaRun is not exported'});" + TX
                + "return JSON.stringify({text:paras(ld.Content),comp:!!(ic&&ic.IsComposition),area:ic?ic.HtmlArea.value:null,"
                + "trace:(w.__xrImeTrace||[]).slice(-300),fix:stats()});"
                + "}catch(e){return JSON.stringify({err:String(e)})}})()";

        /** READ + where the caret is (after a host step): atEnd = a plain caret at the end of the last paragraph. */
        static final String SNAPSHOT = "(function(){" + FRAME + "var w=F();if(!w)return JSON.stringify({err:'no editor'});" + STATS
                + "try{var a=w.__xrApi,ld=a.WordControl.m_oLogicDocument,ic=w.AscCommon.g_inputContext;"
                + "var R=w.AscWord&&w.AscWord.ParaRun;" + TX
                + "var sel=ld.IsSelectionUse()&&!ld.IsSelectionEmpty();var p=ld.GetCurrentParagraph(false,false);"
                + "var last=ld.Content[ld.Content.length-1];var atEnd=!sel&&p===last&&!!(p&&p.IsCursorAtEnd&&p.IsCursorAtEnd());"
                + "return JSON.stringify({text:paras(ld.Content),sel:sel,atEnd:atEnd,area:ic?ic.HtmlArea.value:null,fix:stats()});"
                + "}catch(e){return JSON.stringify({err:String(e)})}})()";

        /** Undo until nothing is left, then Redo until nothing is left (see undoCheck). */
        static final String UNDO_ALL = "(function(){" + FRAME + "var w=F();if(!w)return JSON.stringify({err:'no editor'});"
                + "try{var a=w.__xrApi,ld=a.WordControl.m_oLogicDocument,ic=w.AscCommon.g_inputContext,H=w.AscCommon.History;"
                + "var R=w.AscWord&&w.AscWord.ParaRun;" + TX
                + "if(!H||!H.Can_Undo)return JSON.stringify({err:'AscCommon.History not found'});"
                + "if(ic&&ic.apiCompositeEnd)ic.apiCompositeEnd();"
                + "var fin=paras(ld.Content),states=[],n=0;while(H.Can_Undo()&&n<800){a.Undo();n++;states.push(paras(ld.Content));}"
                + "var empty=paras(ld.Content),r=0;while(H.Can_Redo()&&r<800){a.Redo();r++;}"
                + "var back=paras(ld.Content);if(ic)ic.clear();"
                + "return JSON.stringify({final:fin,steps:n,states:states,afterUndo:empty,redoSteps:r,afterRedo:back});"
                + "}catch(e){return JSON.stringify({err:String(e)})}})()";

        static final String SELECTED_TEXT = "(function(){" + FRAME + "var w=F();if(!w)return '';try{return String(w.__xrApi.asc_GetSelectedText()||'');}catch(e){return 'error '+e;}})()";

        static final String SAVE = "(function(){" + FRAME + "var w=F();if(!w)return 'no editor';"
                + "var a=w.__xrApi;if(a&&a.asc_Save){a.asc_Save();return 'ok';}return 'no asc_Save';})()";

        /** cell: cancel any cell edit, empty the selected cell(s); slide: Undo everything (the empty title again).
         *  Both: the input field emptied, the history cleared, the layer's counters zeroed. */
        static String resetOther(String kind) {
            String body = "cell".equals(kind)
                    ? "if(a.asc_getCellEditMode&&a.asc_getCellEditMode())a.asc_closeCellEditor(true);a.asc_emptyCells(w.Asc.c_oAscCleanOptions.All);"
                    : "var n=0;while(H&&H.Can_Undo()&&n<800){w.__xrUndo(false);n++;}";
            return "(function(){" + FRAME + "var w=F();if(!w)return 'no editor';" + STATS
                    + "try{var a=w.__xrApi,ic=w.AscCommon.g_inputContext,H=w.AscCommon.History;if(ic&&ic.apiCompositeEnd)ic.apiCompositeEnd();"
                    + body + "if(ic)ic.clear();w.__xrImeTrace&&(w.__xrImeTrace.length=0);if(H&&H.Clear)H.Clear();zero();return 'ok';"
                    + "}catch(e){return 'reset error '+e}})()";
        }

        /** cell: the open cell editor's text (else the active cell's value); slide: the text of the slide's text
         *  boxes that hold any (paragraphs joined by \n). */
        static String readOther(String kind) {
            String text = "cell".equals(kind)
                    ? "var ed=!!(a.asc_getCellEditMode&&a.asc_getCellEditMode());var t;if(ed){t=a.wb.cellEditor.getText();}"
                      + "else{var ws=a.wbModel.getActiveWs(),ac=ws.selectionRange.activeCell;t=ws.getCell3(ac.row,ac.col).getValueWithoutFormat();}"
                    : "var R=w.AscWord&&w.AscWord.ParaRun;" + TX + "var ld=a.WordControl.m_oLogicDocument,sl=ld.GetCurrentSlide(),sp=sl&&sl.cSld?sl.cSld.spTree:[],all=[];"
                      + "for(var i=0;i<sp.length;i++){var dc=sp[i].getDocContent&&sp[i].getDocContent();if(!dc||!dc.Content)continue;"
                      + "var s=paras(dc.Content);if(s.replace(/\\n/g,'').length)all.push(s);}var t=all.join('\\n'),ed=true;";
            return "(function(){" + FRAME + "var w=F();if(!w)return JSON.stringify({err:'no editor'});" + STATS
                    + "try{var a=w.__xrApi,ic=w.AscCommon.g_inputContext;" + text
                    + "return JSON.stringify({text:String(t==null?'':t),editing:ed,comp:!!(ic&&ic.IsComposition),area:ic?ic.HtmlArea.value:null,"
                    + "trace:(w.__xrImeTrace||[]).slice(-300),fix:stats()});"
                    + "}catch(e){return JSON.stringify({err:String(e)})}})()";
        }

        /** cell: close the cell editor keeping the text (as Enter does, without moving) and read the cell's value;
         *  slide: the same as readOther. */
        static String commitOther(String kind) {
            if (!"cell".equals(kind)) return readOther(kind);
            return "(function(){" + FRAME + "var w=F();if(!w)return JSON.stringify({err:'no editor'});"
                    + "try{var a=w.__xrApi,ic=w.AscCommon.g_inputContext;if(ic&&ic.apiCompositeEnd)ic.apiCompositeEnd();"
                    + "var ed=!!(a.asc_getCellEditMode&&a.asc_getCellEditMode());if(ed)a.asc_closeCellEditor(false);"
                    + "var ws=a.wbModel.getActiveWs(),ac=ws.selectionRange.activeCell,v=ws.getCell3(ac.row,ac.col).getValueWithoutFormat();"
                    + "return JSON.stringify({text:String(v==null?'':v),wasEditing:ed,cell:ac.row+','+ac.col});"
                    + "}catch(e){return JSON.stringify({err:String(e)})}})()";
        }
    }
}
