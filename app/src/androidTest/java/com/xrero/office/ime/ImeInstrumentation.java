package com.xrero.office.ime;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * IME corpus replay (plan risk 1, "Android keyboards vs sdkjs input"): types every sequence of assets/ime/corpus.json
 * through the test keyboard (ReplayIme, a real InputMethodService) into
 *   1. a native EditText - the CONTROL: what Android's own text field makes of exactly those keyboard calls, and
 *   2. the editor (the app's packaged web editors + xr-host.js in a WebView, Word, blank document),
 * then reads the document text back through the engine and compares: zero lost / doubled / misordered characters
 * means editor text == control text. Modes: "baseline" = the editors as shipped on iOS (xr-android-input.js present
 * but switched off), "fix" = xr-android-input.js on. Finally a save test: mixed Arabic + English typed into the Arabic
 * (right-to-left) blank, saved through the real save path (asc_Save -> x2t -> .docx), the .docx text checked.
 *
 * Framework-only Instrumentation (no AndroidX test libraries, so no build-file changes):
 *   adb shell am instrument -w [-e ids a,b] [-e modes baseline,fix] [-e save 1]
 *       com.xrero.office.test/com.xrero.office.ime.ImeInstrumentation
 * Report: <app external files>/ime-report/report.json (+ summary.md, saved .docx files).
 */
public final class ImeInstrumentation extends Instrumentation {
    static final String TAG = "XrImeReplay";
    static final String IME_ID = "com.xrero.office.test/com.xrero.office.ime.ReplayIme";
    static final String TEST_PACKAGE = "com.xrero.office.test";

    private Bundle args;
    private String previousIme;
    private EditorHarness harness;
    private HandlerThread rxThread;
    private final Map<String, BlockingQueue<Intent>> waiting = new ConcurrentHashMap<>();
    private final JSONArray results = new JSONArray();
    private final JSONObject report = new JSONObject();
    private File outDir;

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

        if (args.containsKey("record")) { record(Integer.parseInt(args.getString("record")), out); return; }

        rxThread = new HandlerThread("xr-ime-rx");
        rxThread.start();
        IntentFilter f = new IntentFilter();
        f.addAction(ReplayIme.ACTION_DONE);
        f.addAction(ReplayIme.ACTION_PONG);
        Handler h = new Handler(rxThread.getLooper());
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(rx, f, null, h, Context.RECEIVER_EXPORTED);
        else app.registerReceiver(rx, f, null, h);

        // the test keyboard becomes the device's keyboard for this run (restored at the end)
        shell("input keyevent KEYCODE_WAKEUP");
        shell("wm dismiss-keyguard");
        shell("svc power stayon true");
        previousIme = shell("settings get secure default_input_method").trim();
        shell("settings put secure show_ime_with_hard_keyboard 1");
        status("ime enable: " + shell("ime enable " + IME_ID).trim());
        status("ime set: " + shell("ime set " + IME_ID).trim());
        report.put("previousIme", previousIme);

        JSONObject corpus = new JSONObject(readAsset("ime/corpus.json"));
        JSONObject models = corpus.getJSONObject("models");
        List<JSONObject[]> runs = plan(corpus, models);
        status("corpus: " + runs.size() + " runs (sequence x keyboard)");

        Intent launch = new Intent(Intent.ACTION_MAIN);
        launch.setClassName(app.getPackageName(), app.getPackageName() + ".MainActivity");
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Activity activity = startActivitySync(launch);
        harness = new EditorHarness(activity, getContext());
        runOnMainSync(harness::install);
        waitForIdleSync();
        report.put("androidInputLayerPresent", harness.hasAndroidInput());

        // 1. the control: a native EditText gets each sequence (what Android itself makes of the keyboard's calls)
        Map<String, JSONObject> control = new HashMap<>();
        JSONObject ctlInfo = focusControl();
        report.put("controlEditorInfo", ctlInfo);
        for (JSONObject[] r : runs) {
            String key = r[0].getString("id") + "|" + r[1].getString("name");
            control.put(key, replayControl(r[0], r[1]));
        }

        JSONArray controls = new JSONArray();
        for (JSONObject[] r : runs) {
            JSONObject c = control.get(r[0].getString("id") + "|" + r[1].getString("name"));
            controls.put(new JSONObject().put("id", r[0].getString("id")).put("keyboard", r[1].getString("name"))
                    .put("text", c.optString("text")).put("expect", r[0].optString("expect"))
                    .put("matchesExpect", norm(c.optString("text")).equals(norm(r[0].optString("expect")))));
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
            // e.g. an emulator image whose stock WebView is too old for the editors: reported, not a crash
            report.put("editorUnavailable", "the editor did not open in this WebView (" + ready.optString("ua", "?") + ")");
            status("EDITOR UNAVAILABLE: " + ready.toString().substring(0, Math.min(600, ready.toString().length())));
            modes.clear();
        }
        JSONObject webInfo = null;
        for (String mode : modes) {
            setMode(mode);
            webInfo = focusEditor();
            for (JSONObject[] r : runs) {
                String key = r[0].getString("id") + "|" + r[1].getString("name");
                results.put(replayEditor(mode, r[0], r[1], control.get(key)));
                writeReport();
            }
        }
        report.put("webEditorInfo", webInfo);

        // 3. save -> .docx -> text (mixed Arabic + English, Arabic right-to-left blank), in a fresh editor view
        if (!modes.isEmpty() && !"0".equals(args.getString("save", "1"))) {
            JSONArray saves = new JSONArray();
            JSONObject saveSeq = corpus.getJSONObject("saveTest");
            JSONObject model = new JSONObject(models.getJSONObject(saveSeq.optString("model", "gboard")).toString());
            model.put("name", saveSeq.optString("model", "gboard"));
            String key = saveSeq.getString("id") + "|" + model.getString("name");
            focusControl();
            control.put(key, replayControl(saveSeq, model));
            runOnMainSync(harness::recreateWeb);
            JSONObject arReady = openEditor("doctype=word&title=ime-save.docx&lang=ar&theme=light&layout=compact&platform=android");
            report.put("saveEditorReady", arReady);
            if (!arReady.optBoolean("ok")) {
                saves.put(new JSONObject().put("id", saveSeq.getString("id")).put("pass", false)
                        .put("error", "the Arabic editor did not open").put("mode", "-"));
            } else {
                for (String mode : modes) {
                    setMode(mode);
                    focusEditor();
                    saves.put(saveTest(mode, saveSeq, model, control.get(key)));
                    report.put("saveTests", saves);
                    writeReport();
                }
            }
            report.put("saveTests", saves);
        }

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
        Context app = getTargetContext();
        shell("input keyevent KEYCODE_WAKEUP");
        report.put("mode", "record");
        report.put("keyboard", shell("settings get secure default_input_method").trim());
        Intent launch = new Intent(Intent.ACTION_MAIN);
        launch.setClassName(app.getPackageName(), app.getPackageName() + ".MainActivity");
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Activity activity = startActivitySync(launch);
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
        JSONObject doc = settle();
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

    /** sequence x keyboard model pairs, optionally filtered with -e ids a,b */
    private List<JSONObject[]> plan(JSONObject corpus, JSONObject models) throws Exception {
        String only = args.getString("ids", "");
        List<String> ids = only.isEmpty() ? null : Arrays.asList(only.split(","));
        List<JSONObject[]> runs = new ArrayList<>();
        JSONArray seqs = corpus.getJSONArray("sequences");
        for (int i = 0; i < seqs.length(); i++) {
            JSONObject s = seqs.getJSONObject(i);
            if (ids != null && !ids.contains(s.getString("id"))) continue;
            JSONArray kb = s.getJSONArray("keyboards");
            for (int k = 0; k < kb.length(); k++) {
                JSONObject m = new JSONObject(models.getJSONObject(kb.getString(k)).toString());
                m.put("name", kb.getString(k));
                runs.add(new JSONObject[]{s, m});
            }
        }
        return runs;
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
        JSONObject res = replay(seq, model);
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

    private JSONObject replayEditor(String mode, JSONObject seq, JSONObject model, JSONObject ctl) throws Exception {
        JSONObject r = new JSONObject();
        r.put("mode", mode);
        r.put("id", seq.getString("id"));
        r.put("keyboard", model.getString("name"));
        r.put("what", seq.optString("what"));
        String reset = js(Js.RESET, 8000);
        SystemClock.sleep(400);
        JSONObject bound = ping(3000);
        if (bound == null || !bound.optBoolean("web") || !bound.optBoolean("hasConnection")) {
            focusEditor();
            js(Js.RESET, 8000);
            SystemClock.sleep(400);
        }
        JSONObject ime = replay(seq, model);
        JSONObject doc = settle();
        String editor = norm(doc.optString("text"));
        String control = norm(ctl.optString("text"));
        // exact, or different only where the editor's own AutoCorrect capitalised the first letter of a sentence (a
        // Word feature the engine applies to typed - not composed - text on every platform; the native field has none)
        boolean exact = editor.equals(control);
        boolean capOnly = !exact && sentenceFold(editor).equals(sentenceFold(control));
        boolean pass = (exact || capOnly) && ime.optBoolean("ok");
        r.put("pass", pass);
        r.put("exact", exact);
        if (capOnly) r.put("note", "engine AutoCorrect capitalised a sentence start");
        r.put("control", control);
        r.put("editor", editor);
        if (seq.has("expect")) {
            r.put("expect", seq.getString("expect"));
            r.put("controlMatchesExpect", control.equals(norm(seq.getString("expect"))));
        }
        r.put("diff", pass ? "" : diff(control, editor));
        r.put("reset", reset);
        r.put("textarea", doc.opt("area"));
        r.put("composition", doc.opt("comp"));
        r.put("events", doc.opt("trace"));
        r.put("fix", doc.opt("fix"));
        if (doc.has("err")) r.put("readError", doc.optString("err"));
        r.put("imeCalls", ime.opt("calls"));
        r.put("imeUnexpectedSelectionMoves", ime.opt("unexpectedSelectionMoves"));
        r.put("controlImeCalls", ctl.optJSONObject("ime") != null ? ctl.getJSONObject("ime").opt("calls") : null);
        if (!ime.optBoolean("ok")) r.put("imeError", ime.optString("error"));
        status((pass ? "PASS " : "FAIL ") + mode + " " + seq.getString("id") + " [" + model.getString("name") + "]"
                + (pass ? "" : "  control=" + quote(control) + " editor=" + quote(editor)));
        return r;
    }

    /** Waits until the document text stops changing (fonts for a new script load asynchronously). */
    private JSONObject settle() throws Exception {
        SystemClock.sleep(300);
        JSONObject last = null;
        int same = 0;
        long until = SystemClock.uptimeMillis() + 6000;
        while (SystemClock.uptimeMillis() < until) {
            JSONObject d = new JSONObject(js(Js.READ, 5000));
            if (last != null && d.optString("text").equals(last.optString("text")) && !d.optBoolean("comp")) {
                if (++same >= 2) return d;
            } else same = 0;
            last = d;
            SystemClock.sleep(150);
        }
        return last == null ? new JSONObject() : last;
    }

    private JSONObject saveTest(String mode, JSONObject seq, JSONObject model, JSONObject ctl) throws Exception {
        JSONObject r = new JSONObject();
        r.put("mode", mode);
        r.put("id", seq.getString("id"));
        r.put("keyboard", model.getString("name"));
        js(Js.RESET, 8000);
        SystemClock.sleep(400);
        js("(function(){top.__xrSaved=null;return 'ok'})()", 3000);
        JSONObject ime = replay(seq, model);
        JSONObject doc = settle();
        String editor = norm(doc.optString("text"));
        String control = norm(ctl.optString("text"));
        r.put("control", control);
        r.put("editor", editor);
        r.put("typedOk", editor.equals(control) || sentenceFold(editor).equals(sentenceFold(control)));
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
            status("FAIL save " + mode + ": no save");
            return r;
        }
        byte[] docx = Base64.decode(saved.getString("b64"), Base64.DEFAULT);
        File f = new File(outDir, "save-" + mode + "-" + Build.VERSION.SDK_INT + ".docx");
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(docx); }
        DocxText dt = new DocxText(docx);
        String saved_ = norm(dt.text()).replaceAll("\n+$", "");
        String want = control.replaceAll("\n+$", "");
        // the file must hold exactly what the editor showed (and that, the keyboard's text: typedOk)
        String shown = editor.replaceAll("\n+$", "");
        boolean pass = saved_.equals(shown) && r.optBoolean("typedOk") && ime.optBoolean("ok");
        r.put("docxEqualsEditor", saved_.equals(shown));
        r.put("savedBytes", docx.length);
        r.put("savedFile", f.getName());
        r.put("docxText", saved_);
        r.put("docxBidiParagraphs", dt.bidiParagraphs);
        r.put("docxParagraphs", dt.paragraphs.size());
        r.put("pass", pass);
        r.put("diff", pass ? "" : diff(want, saved_));
        r.put("imeCalls", ime.opt("calls"));
        status((pass ? "PASS" : "FAIL") + " save " + mode + ": docx=" + quote(saved_) + " control=" + quote(want)
                + " bidi=" + dt.bidiParagraphs);
        return r;
    }

    // ------------------------------------------------------------------------------------------------ keyboard

    private JSONObject replay(JSONObject seq, JSONObject model) throws Exception {
        String token = "r" + SystemClock.uptimeMillis();
        BlockingQueue<Intent> q = new ArrayBlockingQueue<>(4);
        waiting.put(token, q);
        try {
            Intent i = new Intent(ReplayIme.ACTION_REPLAY);
            i.setPackage(TEST_PACKAGE);
            i.putExtra("token", token);
            i.putExtra("seq", seq.toString());
            i.putExtra("model", model.toString());
            if (args.containsKey("delay")) i.putExtra("delay", Integer.parseInt(args.getString("delay")));
            getTargetContext().sendBroadcast(i);
            Intent done = q.poll(120, TimeUnit.SECONDS);
            if (done == null) return new JSONObject().put("ok", false).put("error", "keyboard did not answer in 120 s");
            return new JSONObject(done.getStringExtra("result"));
        } finally {
            waiting.remove(token);
        }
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

    private void cleanup() {
        try {
            if (previousIme != null && !previousIme.isEmpty() && !"null".equals(previousIme)) shell("ime set " + previousIme);
            shell("ime disable " + IME_ID);
        } catch (Exception ignored) { }
        try { getTargetContext().unregisterReceiver(rx); } catch (Exception ignored) { }
        if (rxThread != null) rxThread.quitSafely();
    }

    /** Lower-cases the first letter of each paragraph and of each sentence (after . ! ? and spaces). */
    static String sentenceFold(String s) {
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
        return s == null ? "" : s.replace(' ', ' ').replace("\r\n", "\n").replace('\r', '\n');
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
        return "first difference at " + i + ": control " + quote(ea) + " vs editor " + quote(eb)
                + " (lengths " + a.length() + " / " + b.length() + ")";
    }

    /** The JavaScript the harness runs in the editor page (top frame; the editor is its same-origin iframe). */
    static final class Js {
        static final String FRAME =
                "function F(){var fs=document.getElementsByTagName('iframe');for(var i=0;i<fs.length;i++){"
                        + "try{var w=fs[i].contentWindow;if(w&&w.AscCommon&&w.__xrApi)return w;}catch(e){}}return null;}";

        static final String READY = "(function(){" + FRAME + "try{var w=F(),cmds=top.__xrCmds||[],rd=false;"
                + "for(var i=0;i<cmds.length;i++)if(cmds[i][0]==='ready')rd=true;"
                + "var a=w&&w.__xrApi,ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;"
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

        /** Empties the document (select all + delete) and the engine's input field; the caret stays in the page. */
        static final String RESET = "(function(){" + FRAME + "var w=F();if(!w)return 'no editor';"
                + "try{var a=w.__xrApi,ic=w.AscCommon.g_inputContext;if(ic&&ic.apiCompositeEnd)ic.apiCompositeEnd();"
                + "a.asc_EditSelectAll();a.asc_Remove();if(ic)ic.clear();w.__xrImeTrace&&(w.__xrImeTrace.length=0);"
                + "var ld=a.WordControl.m_oLogicDocument;return 'paragraphs='+ld.Content.length+' area='+JSON.stringify(ic&&ic.HtmlArea.value);"
                + "}catch(e){return 'reset error '+e}})()";

        /** The document's text (paragraphs joined by \n), the engine's composition state, its input field, the
         *  event trace of the last sequence and the Android input layer's counters. The text is read from the run
         *  elements' code points (Paragraph.GetText builds it with String.fromCharCode, which cuts emoji to 16 bits). */
        static final String READ = "(function(){" + FRAME + "var w=F();if(!w)return JSON.stringify({err:'no editor'});"
                + "try{var a=w.__xrApi,ld=a.WordControl.m_oLogicDocument,ic=w.AscCommon.g_inputContext,out=[];"
                + "var R=w.AscWord&&w.AscWord.ParaRun;if(!R)return JSON.stringify({err:'AscWord.ParaRun is not exported'});"
                + "var tx=function(el,o){if(!el)return;var c=el.Content;if(el instanceof R){for(var k=0;k<c.length;k++){var it=c[k];"
                + "if((it.IsText&&it.IsText())||(it.IsSpace&&it.IsSpace()))o.push(String.fromCodePoint(it.GetCodePoint()));"
                + "else if(it.IsTab&&it.IsTab())o.push('\\t');else if(it.IsBreak&&it.IsBreak())o.push('\\n');}return;}"
                + "if(c&&typeof c.length==='number')for(var j=0;j<c.length;j++)tx(c[j],o);};"
                + "for(var i=0;i<ld.Content.length;i++){var o=[];tx(ld.Content[i],o);out.push(o.join(''));}"
                + "return JSON.stringify({text:out.join('\\n'),comp:!!(ic&&ic.IsComposition),area:ic?ic.HtmlArea.value:null,"
                + "trace:(w.__xrImeTrace||[]).slice(-300),fix:w.__xrAndroidInput?w.__xrAndroidInput.stats:null});"
                + "}catch(e){return JSON.stringify({err:String(e)})}})()";

        static final String SAVE = "(function(){" + FRAME + "var w=F();if(!w)return 'no editor';"
                + "var a=w.__xrApi;if(a&&a.asc_Save){a.asc_Save();return 'ok';}return 'no asc_Save';})()";
    }
}
