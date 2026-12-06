package com.xrero.office.ime;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Color;
import android.net.Uri;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.ConsoleMessage;
import android.webkit.JsResult;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The screen the corpus is typed into: a native multi-line EditText (the CONTROL - what Android's own text field
 * makes of the same keyboard calls) above the editor WebView, which loads the app's own packaged editors
 * (assets/web, assembled by scripts/assemble_web.sh) from https://appassets.androidplatform.net/app/ with the same
 * routes as the iOS app's WebResources.swift (fonts, font sprite, AllFonts.js from fonts-gen).
 *
 * The editor pages get the SHIPPED bridge, the app's own web/xr-bridge-android.js (window.XreroHost, the #editor_sdk
 * focus guard, the save-end hook) behind a stub of the app's end of it (assets/xrtest/port.js: window.__xrHostConfig
 * + window.xrNative; documents from the blank templates, saves kept in memory for the test) - so what is measured
 * here is the editor page as the app runs it (review finding: the corpus measured a test bridge without the focus
 * guard). An APK without the Android bridge gets the old test double (assets/xrtest/bridge.js). Then the shared
 * xr-host.js and - when the APK carries it - the Android input layer xr-android-input.js, injected at the top of
 * <head> like the app's document-start scripts. Runs in the app process (instrumentation), framework APIs only.
 */
final class EditorHarness {
    static final String TAG = "XrImeHarness";
    static final String HOST = "appassets.androidplatform.net";
    static final String ORIGIN = "https://" + HOST;
    /** privateImeOptions of the control field: how the test keyboard tells it from the editor's (same inputType). */
    static final String CONTROL_TAG = "com.xrero.office.ime.control";
    private static final Pattern HEAD = Pattern.compile("<head[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Map<String, String> MIME = new HashMap<>();
    static {
        MIME.put("html", "text/html"); MIME.put("htm", "text/html"); MIME.put("js", "text/javascript");
        MIME.put("mjs", "text/javascript"); MIME.put("css", "text/css"); MIME.put("json", "application/json");
        MIME.put("wasm", "application/wasm"); MIME.put("svg", "image/svg+xml"); MIME.put("png", "image/png");
        MIME.put("jpg", "image/jpeg"); MIME.put("jpeg", "image/jpeg"); MIME.put("gif", "image/gif");
        MIME.put("webp", "image/webp"); MIME.put("woff", "font/woff"); MIME.put("woff2", "font/woff2");
        MIME.put("ttf", "font/ttf"); MIME.put("otf", "font/otf"); MIME.put("xml", "application/xml");
        MIME.put("txt", "text/plain"); MIME.put("bin", "application/octet-stream");
    }

    final Activity activity;
    private final AssetManager appAssets, testAssets;
    WebView web;
    EditText control;
    private LinearLayout root;
    private boolean recording;
    final StringBuilder console = new StringBuilder();
    private final boolean hasAndroidInput, hasAndroidBridge;

    EditorHarness(Activity activity, Context testContext) {
        this.activity = activity;
        this.appAssets = activity.getAssets();
        this.testAssets = testContext.getAssets();
        boolean has = false;
        try (InputStream in = appAssets.open("web/xr-android-input.js")) { has = in != null; } catch (IOException ignored) { }
        hasAndroidInput = has;
        has = false;
        try (InputStream in = appAssets.open("web/xr-bridge-android.js")) { has = in != null; } catch (IOException ignored) { }
        hasAndroidBridge = has;
    }

    boolean hasAndroidInput() { return hasAndroidInput; }

    /** true = the pages run the app's own bridge (web/xr-bridge-android.js) behind xrtest/port.js */
    boolean hasAndroidBridge() { return hasAndroidBridge; }

    /** Main thread. */
    void install() { install(false); }

    /** Main thread. recording = wrap the WebView's InputConnection and log every keyboard call (record mode). */
    void install(boolean recording) {
        this.recording = recording;
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Color.WHITE);

        control = new EditText(activity);
        // the editor field's own inputType (Chromium's contenteditable / textarea: TEXT | WEB_EDIT_TEXT | MULTI_LINE,
        // measured 0x200a1), so a keyboard that reads EditorInfo (autocorrect, suggestions, Enter) treats both alike
        control.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        control.setPrivateImeOptions(CONTROL_TAG);
        control.setGravity(Gravity.TOP | Gravity.START);
        control.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        control.setHint("control (native EditText)");
        root.addView(control, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(110)));

        WebView.setWebContentsDebuggingEnabled(true);
        web = buildWeb();
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        this.root = root;
        activity.setContentView(root);
    }

    /** Main thread. A fresh editor WebView in place of the old one (a second document, nothing left of the first). */
    void recreateWeb() {
        WebView old = web;
        root.removeView(old);
        old.destroy();
        web = buildWeb();
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    @SuppressLint("SetJavaScriptEnabled")
    private WebView buildWeb() {
        WebView w = recording ? new RecordingWebView(activity) : new WebView(activity);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(true);
        w.setWebChromeClient(new WebChromeClient() {
            // the editors ask "leave this page?" when a changed document is unloaded; a dialog would block the
            // page's thread, so the harness answers yes (and to any alert / confirm)
            @Override
            public boolean onJsBeforeUnload(WebView v, String url, String message, JsResult result) {
                result.confirm();
                return true;
            }

            @Override
            public boolean onJsAlert(WebView v, String url, String message, JsResult result) {
                Log.i(TAG, "alert: " + message);
                result.confirm();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView v, String url, String message, JsResult result) {
                Log.i(TAG, "confirm: " + message);
                result.confirm();
                return true;
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                String line = m.messageLevel() + " " + m.message() + " @" + m.sourceId() + ":" + m.lineNumber();
                synchronized (console) {
                    if (console.length() < 400_000) console.append(line).append('\n');
                }
                Log.i(TAG, "console: " + line);
                return true;
            }
        });
        w.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                return serve(req.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return !HOST.equals(req.getUrl().getHost());
            }
        });
        return w;
    }

    /** Main thread. query = the launcher's query string (doctype, title, lang, theme, layout, platform). */
    void load(String query) {
        web.loadUrl(ORIGIN + "/app/editors/web-apps/apps/api/documents/xr-editor.html?" + query);
    }

    int dp(int v) { return Math.round(v * activity.getResources().getDisplayMetrics().density); }

    // ------------------------------------------------------------------------------------------- local routes

    WebResourceResponse serve(Uri url) {
        if (!HOST.equals(url.getHost())) return null;
        String path = url.getPath();
        if (path == null || !path.startsWith("/app/")) return notFound();
        String p = path.substring("/app/".length());
        try {
            byte[] body;
            String file;
            if (p.startsWith("__xrtest/")) {
                return ok(read(testAssets, "xrtest/" + safe(p.substring(9))), "js");
            } else if (p.startsWith("fonts/")) {
                file = "web/fonts-gen/fonts/" + safe(p.substring(6));
            } else if (p.equals("__fontsprite")) {
                String scale = url.getQueryParameter("s");
                scale = scale == null ? "" : scale.replaceAll("[^0-9.@x_ea]", "");
                file = "web/fonts-gen/images/fonts_thumbnail" + scale + ".png";
            } else if (p.equals("editors/sdkjs/common/AllFonts.js")) {
                file = "web/fonts-gen/AllFonts.js";
            } else {
                if (p.contains("..")) return notFound();
                file = "web/" + p;
            }
            String ext = ext(file);
            if (("html".equals(ext) || "htm".equals(ext)) && p.startsWith("editors/web-apps/")) {
                body = inject(new String(read(appAssets, file), StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
                return ok(body, ext);
            }
            return ok(appAssets.open(file, AssetManager.ACCESS_STREAMING), ext);   // streamed (sdk-all.js is 30 MB)
        } catch (IOException e) {
            return notFound();
        }
    }

    private String inject(String html) {
        StringBuilder tags = new StringBuilder();
        tags.append("<script src=\"/app/__xrtest/trace.js\"></script>");
        if (hasAndroidBridge) {
            tags.append("<script src=\"/app/__xrtest/port.js\"></script>");
            tags.append("<script src=\"/app/xr-bridge-android.js\"></script>");
        } else {
            tags.append("<script src=\"/app/__xrtest/bridge.js\"></script>");
        }
        tags.append("<script src=\"/app/xr-host.js\"></script>");
        if (hasAndroidInput) tags.append("<script src=\"/app/xr-android-input.js\"></script>");
        Matcher m = HEAD.matcher(html);
        if (m.find()) return html.substring(0, m.end()) + tags + html.substring(m.end());
        return tags + html;
    }

    private static String safe(String s) {
        return Uri.decode(s).replace("/", "").replace("\\", "").replace("..", "");
    }

    private static String ext(String f) {
        int d = f.lastIndexOf('.');
        return d < 0 ? "" : f.substring(d + 1).toLowerCase(Locale.ROOT);
    }

    private static byte[] read(AssetManager am, String path) throws IOException {
        try (InputStream in = am.open(path, AssetManager.ACCESS_STREAMING)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(8192, in.available()));
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static WebResourceResponse ok(byte[] body, String ext) {
        return ok(new ByteArrayInputStream(body), ext);
    }

    private static WebResourceResponse ok(InputStream body, String ext) {
        String mime = MIME.get(ext);
        if (mime == null) mime = "application/octet-stream";
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        h.put("Cache-Control", "no-cache");
        String enc = mime.startsWith("text/") || mime.endsWith("javascript") || mime.endsWith("json") ? "utf-8" : null;
        return new WebResourceResponse(mime, enc, 200, "OK", h, body);
    }

    private static WebResourceResponse notFound() {
        Map<String, String> h = new HashMap<>();
        h.put("Access-Control-Allow-Origin", "*");
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", h,
                new ByteArrayInputStream("not found".getBytes(StandardCharsets.UTF_8)));
    }
}
