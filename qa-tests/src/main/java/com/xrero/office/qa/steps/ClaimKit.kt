package com.xrero.office.qa.steps

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.xrero.office.qa.APP_PACKAGE
import com.xrero.office.qa.ControlContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Helpers of the claim controls (ClaimSteps). The instrumentation runs inside the app's process (targetPackage
 * com.xrero.office), so it starts the app's activities directly and reads the editor through its WebView, the way
 * matrix/module does. App classes are named by string (this module has no compile-time view of the app's code).
 * Native controls are found by their test tag (testTagsAsResourceId) or, inside the windows where Compose does not
 * expose the tags (ModalBottomSheet, DropdownMenu), by their label.
 */
object Q {
    const val TAG = "XrClaims"
    const val MAIN = "$APP_PACKAGE.MainActivity"
    const val EDITOR = "$APP_PACKAGE.editor.EditorActivity"
    const val EXTRA_FILE = "com.xrero.office.extra.FILE"
    const val TEST_SESSION = "XR_TEST_SESSION"
    /** fixtures pushed by the workflow (qa-tests/fixtures + store/shots/samples) */
    const val FIXTURES = "/data/local/tmp/xr-qa"

    val inst get() = InstrumentationRegistry.getInstrumentation()
    val app: Context get() = inst.targetContext
    val device: UiDevice get() = UiDevice.getInstance(inst)

    /** a shell command through the instrumentation's UiAutomation (the same connection the node reads use) */
    fun shell(cmd: String): String = try {
        shellBytes(cmd).toString(Charsets.UTF_8)
    } catch (e: Exception) {
        "shell error: $e"
    }

    fun shellBytes(cmd: String): ByteArray {
        val pfd = inst.uiAutomation.executeShellCommand(cmd)
        return android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    /**
     * The harness's compose rule (v2: the app's composition effects - LaunchedEffect collectors, recomposition after
     * a state change - run on the rule's test dispatcher and advance only when the test lets its clock move).
     */
    @Volatile
    var compose: androidx.compose.ui.test.junit4.ComposeTestRule? = null

    /** lets the app's compositions run one frame (no-op on the main thread or without a rule) */
    fun pump() {
        val c = compose ?: return
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return
        try {
            c.mainClock.advanceTimeByFrame()
        } catch (t: Throwable) {
            Log.w(TAG, "pump: $t")
        }
    }

    /** waits [ms] while the app's compositions keep running */
    fun sleep(ms: Long) {
        val end = SystemClock.elapsedRealtime() + ms
        while (true) {
            pump()
            val left = end - SystemClock.elapsedRealtime()
            if (left <= 0) break
            SystemClock.sleep(minOf(left, 32L))
        }
    }

    fun waitUntil(timeoutMs: Long, every: Long = 300, cond: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            try {
                if (cond()) return true
            } catch (e: Exception) {
                Log.w(TAG, "wait: $e")
            }
            sleep(every)
        }
        return try { cond() } catch (e: Exception) { false }
    }

    fun <T> onMain(block: () -> T): T {
        var r: Result<T>? = null
        inst.runOnMainSync { r = runCatching(block) }
        return r!!.getOrThrow()
    }

    // ------------------------------------------------------------------------------------------------ activities

    fun activities(vararg stages: Stage): List<Activity> = onMain {
        val reg = ActivityLifecycleMonitorRegistry.getInstance()
        stages.flatMap { reg.getActivitiesInStage(it) }
    }

    fun resumed(): Activity? = activities(Stage.RESUMED).firstOrNull()

    fun resumedName(): String = resumed()?.javaClass?.name ?: "none"

    /** closes every activity of the app (the process stays: it is the test's own process) */
    fun finishAll() {
        val all = activities(Stage.PRE_ON_CREATE, Stage.CREATED, Stage.STARTED, Stage.RESUMED, Stage.PAUSED, Stage.STOPPED, Stage.RESTARTED)
        onMain { all.forEach { if (!it.isFinishing) it.finish() } }
        waitUntil(20_000, 200) { activities(Stage.RESUMED, Stage.PAUSED, Stage.STARTED).isEmpty() }
        sleep(800)
    }

    /**
     * The interface language: API 33+ the system's per-app language (as ControlHarness does), API 29-32 the app's own
     * stored choice (AppLanguage: SharedPreferences xr_language / choice), applied to the next activity.
     */
    fun setLanguage(locale: String) {
        app.getSharedPreferences("xr_language", Context.MODE_PRIVATE).edit().putString("choice", locale).commit()
        if (Build.VERSION.SDK_INT < 33) return
        val now = shell("cmd locale get-app-locales $APP_PACKAGE")
        if (now.contains("[$locale]")) return
        shell("cmd locale set-app-locales $APP_PACKAGE --locales $locale")
        // the change reaches the process asynchronously: an activity started before it lands is recreated under the
        // test (a new editor whose bar never hears "ready"); wait until the process has the new language
        waitUntil(15_000, 250) {
            shell("cmd locale get-app-locales $APP_PACKAGE").contains("[$locale]") &&
                onMain { app.resources.configuration.locales[0].language } == locale
        }
        sleep(2_000)
    }

    /** a clean start in [ctx]'s language: no activity of the app is open */
    fun fresh(ctx: ControlContext) {
        // a system file picker left in front (a failed pick) would cover Home
        for (p in listOf("com.google.android.documentsui", "com.android.documentsui")) shell("am force-stop $p")
        finishAll()
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant $APP_PACKAGE android.permission.POST_NOTIFICATIONS")
        setLanguage(ctx.locale)
        sleep(600)
    }

    fun isRtl(a: Activity?): Boolean = a != null && onMain { a.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL }

    /** Home, signed in with the debug-only local test session, the way the app starts */
    fun home(): Activity {
        val i = Intent().setClassName(APP_PACKAGE, MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(TEST_SESSION, true)
        app.startActivity(i)
        if (!waitUntil(30_000) { resumedName() == MAIN && node("xr-home") != null }) {
            throw AssertionError("Home is not shown (resumed: ${resumedName()})")
        }
        sleep(1_200)
        return resumed()!!
    }

    // ------------------------------------------------------------------------------------------------ files

    fun documents(): File = File(app.filesDir, "Documents").apply { mkdirs() }

    fun fixtureBytes(name: String): ByteArray {
        val b = shellBytes("cat $FIXTURES/$name")
        if (b.size < 200) throw AssertionError("fixture $name missing on the device (${b.size} bytes)")
        return b
    }

    /** the fixture [asset] as the app's own file [name] (Xrero Office folder), replacing an older copy */
    fun ownCopy(asset: String, name: String): File = File(documents(), name).apply { writeBytes(fixtureBytes(asset)) }

    /** one of the app's own blanks (web/templates/<lang>/new.<ext>) as the app's own file [name] */
    fun ownBlank(lang: String, ext: String, name: String): File {
        val f = File(documents(), name)
        app.assets.open("web/templates/${if (lang == "ar") "ar" else "en"}/new.$ext").use { inp -> f.outputStream().use { inp.copyTo(it) } }
        return f
    }

    fun files(ext: String): Set<String> =
        documents().walkTopDown().filter { it.isFile && it.extension.equals(ext, true) }.map { it.absolutePath }.toSet()

    /**
     * Lists the app's own [file] first in Home's Recent, as opening it does: Home's list is LocalHomeFiles
     * (xr-home-recents.json), whose touch(OpenableFile) every open calls.
     */
    fun addRecent(file: File) {
        onMain {
            val kinds = Class.forName("$APP_PACKAGE.home.FileKind")
            val kind = kinds.enumConstants!!.first { it.javaClass.getMethod("getExt").invoke(it) == file.extension.lowercase() }
            val of = Class.forName("$APP_PACKAGE.home.OpenableFile")
                .getConstructor(Uri::class.java, String::class.java, kinds)
                .newInstance(Uri.fromFile(file), file.name, kind)
            val lhf = Class.forName("$APP_PACKAGE.home.LocalHomeFiles")
            val comp = lhf.getField("Companion").get(null)
            val files = comp.javaClass.getMethod("get", Context::class.java).invoke(comp, app)
            lhf.getMethod("touch", of.javaClass).invoke(files, of)
        }
        sleep(300)
    }

    /** a file in the shared Downloads collection (MediaStore, owned by the app), [name] replaced if there */
    fun downloadsFile(name: String, bytes: ByteArray, mime: String): Uri {
        val cr = app.contentResolver
        val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        cr.delete(coll, "${MediaStore.MediaColumns.DISPLAY_NAME}=?", arrayOf(name))
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(coll, v) ?: throw AssertionError("MediaStore refused $name")
        cr.openOutputStream(uri, "w")!!.use { it.write(bytes) }
        v.clear()
        v.put(MediaStore.MediaColumns.IS_PENDING, 0)
        cr.update(uri, v, null, null)
        return uri
    }

    fun readUri(uri: Uri): ByteArray = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

    /** waits until [file] was written after [since] (ms, wall clock) and its size is stable */
    fun waitSaved(file: File, since: Long, timeoutMs: Long = 90_000): Boolean {
        val ok = waitUntil(timeoutMs, 500) { file.lastModified() > since }
        if (ok) {
            var last = -1L
            waitUntil(10_000, 700) { val s = file.length(); val same = s == last; last = s; same }
        }
        return ok
    }

    // ------------------------------------------------------------------------------------------------ evidence

    fun qaDir(): File = File(app.getExternalFilesDir(null), "qa").apply { mkdirs() }

    /**
     * A saved document for the host check (tools/qa/claims_host_check.py, after adb pull): copied to
     * qa/<key>/<locale>-saved.<ext>, with one line in qa/host.jsonl saying what the file must hold.
     */
    fun keepForHost(ctx: ControlContext, bytes: ByteArray, ext: String, expect: JSONObject) {
        val dir = File(qaDir(), ctx.key).apply { mkdirs() }
        val f = File(dir, "${ctx.locale}-saved.$ext")
        f.writeBytes(bytes)
        val line = JSONObject().put("key", ctx.key).put("locale", ctx.locale).put("file", "${ctx.key}/${f.name}")
            .put("kind", ext).put("expect", expect)
        File(qaDir(), "host.jsonl").appendText(line.toString() + "\n")
    }

    fun note(ctx: ControlContext, what: String, value: Any?) {
        Log.i(TAG, "${ctx.key} ${ctx.locale}: $what = $value")
        File(File(qaDir(), ctx.key).apply { mkdirs() }, "${ctx.locale}-notes.txt").appendText("$what = $value\n")
    }

    // ------------------------------------------------------------------------------------------------ native nodes

    /**
     * Drops the instrumentation's cached accessibility nodes: Compose announces its changes from a coroutine that,
     * under the test rule, may run late, so a cached tree can show rows / buttons that are gone or miss new ones.
     * API 34+ clearCache(); before, setting the service info again clears the same cache.
     */
    private fun freshen() {
        val ua = inst.uiAutomation
        try {
            if (Build.VERSION.SDK_INT >= 34) ua.clearCache() else ua.serviceInfo?.let { ua.serviceInfo = it }
        } catch (e: Exception) {
            Log.w(TAG, "freshen: $e")
        }
    }

    private fun roots(): List<AccessibilityNodeInfo> {
        val ua = inst.uiAutomation
        val info = ua.serviceInfo
        val want = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        if (info != null && (info.flags and want) != want) {
            info.flags = info.flags or want
            ua.serviceInfo = info
        }
        freshen()
        val r = ArrayList<AccessibilityNodeInfo>()
        try {
            ua.windows.mapNotNullTo(r) { it.root }
        } catch (e: Exception) {
            Log.w(TAG, "windows: $e")
        }
        if (r.isEmpty()) ua.rootInActiveWindow?.let { r += it }
        return r
    }

    /** nodes whose resource id is [tag], or whose text / description equals one of [labels]; WebView pages skipped */
    fun nodes(tag: String?, labels: List<String> = emptyList(), startsWith: Boolean = false): List<AccessibilityNodeInfo> {
        val hits = ArrayList<AccessibilityNodeInfo>()
        fun match(s: CharSequence?): Boolean {
            if (s == null) return false
            val t = s.toString()
            return labels.any { if (startsWith) t.startsWith(it) else t == it }
        }
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 80) return
            if ((tag != null && n.viewIdResourceName == tag) || match(n.text) || match(n.contentDescription)) hits += n
            if (n.className?.toString() == WebView::class.java.name) return
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        for (root in roots()) walk(root, 0)
        return hits.distinctBy { bounds(it).toShortString() }
    }

    fun node(tag: String?, labels: List<String> = emptyList()): AccessibilityNodeInfo? = nodes(tag, labels).firstOrNull()

    fun waitNode(tag: String?, labels: List<String> = emptyList(), timeoutMs: Long = 15_000): AccessibilityNodeInfo {
        var n: AccessibilityNodeInfo? = null
        if (!waitUntil(timeoutMs) { n = node(tag, labels); n != null }) {
            throw AssertionError("${tag ?: labels} is not on screen after ${timeoutMs / 1000} s (resumed ${resumedName()})")
        }
        return n!!
    }

    fun bounds(n: AccessibilityNodeInfo): Rect = Rect().also { n.getBoundsInScreen(it) }

    /** a real tap on the centre of [n] (a touch the instrumentation sends into the app's own window) */
    fun tap(n: AccessibilityNodeInfo) {
        val b = bounds(n)
        tapAt(b.exactCenterX(), b.exactCenterY())
    }

    fun tapAt(x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        try {
            inst.sendPointerSync(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0))
            inst.sendPointerSync(android.view.MotionEvent.obtain(t, t + 80, android.view.MotionEvent.ACTION_UP, x, y, 0))
        } catch (e: IllegalArgumentException) {
            // the window under the point is not the app's (a system window over it): the system's own injection
            Log.w(TAG, "tap ($x, $y) through UiAutomation: $e")
            device.click(x.toInt(), y.toInt())
        }
        inst.waitForIdleSync()
        sleep(200)
    }

    /** Back into the app's focused window */
    fun back() {
        try {
            inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        } catch (e: Exception) {
            Log.w(TAG, "back: $e")
        }
        inst.waitForIdleSync()
    }

    /** sets the text of an editable field (the accessibility Set text action, as TalkBack's paste would) */
    fun setText(n: AccessibilityNodeInfo, s: String): Boolean {
        fun editable(x: AccessibilityNodeInfo?, d: Int): AccessibilityNodeInfo? {
            if (x == null || d > 6) return null
            if (x.isEditable) return x
            for (i in 0 until x.childCount) editable(x.getChild(i), d + 1)?.let { return it }
            return null
        }
        val e = editable(n, 0) ?: n
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s)
        }
        return e.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** a screenshot of the whole screen into qa/<key>/<locale>-<name>.png (failure diagnostics) */
    fun shot(ctx: ControlContext, name: String) {
        try {
            val bmp = inst.uiAutomation.takeScreenshot() ?: return
            File(File(qaDir(), ctx.key).apply { mkdirs() }, "${ctx.locale}-$name.png").outputStream().use {
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } catch (e: Exception) {
            Log.w(TAG, "shot: $e")
        }
    }

    /** the accessibility tree of every window (WebView pages skipped) into qa/<key>/<locale>-<name>.txt */
    fun tree(ctx: ControlContext, name: String) {
        val sb = StringBuilder("resumed ${resumedName()}\n")
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60) return
            sb.append("  ".repeat(depth)).append(n.className).append(" id=").append(n.viewIdResourceName)
                .append(" text=").append(n.text).append(" desc=").append(n.contentDescription).append(' ')
                .append(bounds(n).toShortString()).append('\n')
            if (n.className?.toString() == WebView::class.java.name) return
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        try {
            for (r in roots()) walk(r, 0)
            File(File(qaDir(), ctx.key).apply { mkdirs() }, "${ctx.locale}-$name.txt").writeText(sb.toString())
        } catch (e: Exception) {
            Log.w(TAG, "tree: $e")
        }
    }

    fun tap(tag: String?, labels: List<String> = emptyList(), timeoutMs: Long = 15_000): Unit = tap(waitNode(tag, labels, timeoutMs))

    /**
     * [tag] fully on screen: while it is missing or cut off at the bottom, the scrollable list around it scrolls
     * forward (the accessibility Scroll forward action, as a screen reader does). Returns the node.
     */
    fun scrollTo(tag: String, labels: List<String> = emptyList(), minHeightPx: Int = 120): AccessibilityNodeInfo {
        val screenH = inst.targetContext.resources.displayMetrics.heightPixels
        for (attempt in 1..8) {
            val n = (if (tag.isNotEmpty()) node(tag) else null) ?: labels.firstNotNullOfOrNull { l -> nodes(null, listOf(l)).firstOrNull() }
            if (n != null) {
                val b = bounds(n)
                if (b.height() >= minHeightPx && b.bottom < screenH - 40) {
                    // a scroll may still be settling: tap only where the node stays
                    sleep(700)
                    val again = (if (tag.isNotEmpty()) node(tag) else null) ?: n
                    if (bounds(again) == b) return again
                    continue
                }
            }
            val scroller = scrollables().maxByOrNull { bounds(it).height() }
                ?: break
            scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            sleep(900)
        }
        return waitNode(tag, labels, 5_000)
    }

    private fun scrollables(): List<AccessibilityNodeInfo> {
        val hits = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 80) return
            if (n.isScrollable && n.className?.toString() != WebView::class.java.name) hits += n
            if (n.className?.toString() == WebView::class.java.name) return
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        for (r in roots()) walk(r, 0)
        return hits
    }

    fun desc(n: AccessibilityNodeInfo): String = (n.contentDescription ?: n.text ?: "").toString()

    /** the text of [n] and its children (a Compose Text inside a tagged row) */
    fun label(n: AccessibilityNodeInfo): String {
        val parts = ArrayList<String>()
        fun walk(x: AccessibilityNodeInfo?, depth: Int) {
            if (x == null || depth > 6) return
            x.text?.let { parts += it.toString() }
            x.contentDescription?.let { parts += it.toString() }
            for (i in 0 until x.childCount) walk(x.getChild(i), depth + 1)
        }
        walk(n, 0)
        return parts.joinToString(" | ")
    }

    /** the first Recent entry of Home (list row or grid item) */
    fun recentEntries(): List<AccessibilityNodeInfo> {
        val rtl = isRtl(resumed())
        // reading order: rows top to bottom, a grid's items from the start side (the right in Arabic)
        return nodes("xr-recent-row").ifEmpty { nodes("xr-recent-grid-item") }
            .sortedBy { bounds(it).top * 10_000 + (if (rtl) 9_999 - bounds(it).right.coerceAtMost(9_999) else bounds(it).left) }
    }

    /** the system status bar is shown over [a] (API 30+ WindowInsets; null below API 30) */
    fun statusBarsVisible(a: Activity): Boolean? = if (Build.VERSION.SDK_INT < 30) null else onMain {
        a.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.statusBars())
    }

    fun findWebView(v: View?): WebView? {
        if (v is WebView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findWebView(v.getChildAt(i))?.let { return it }
        return null
    }

    fun uiString(lang: String, en: String, ar: String) = if (lang == "ar") ar else en

    fun jsonArgs(vararg v: String): String = JSONArray().apply { v.forEach { put(it) } }.toString()
}

/** One open EditorActivity of the app, read through its engine (reflection) and its WebView. */
class Ed(val activity: Activity) {
    private fun invoke(target: Any?, method: String): Any? = try {
        if (target == null) null else target.javaClass.getMethod(method).invoke(target)
    } catch (t: Throwable) {
        null
    }

    private fun engine(): Any? = invoke(activity, "getEngine")

    fun ready(): Boolean = Q.onMain { invoke(engine(), "getReady") == true }
    fun started(): Boolean? = Q.onMain { invoke(activity, "getEditorStarted") as? Boolean }
    fun gone(): Boolean = Q.onMain { activity.isFinishing || activity.isDestroyed }
    fun log(): List<String> = Q.onMain { (invoke(engine(), "logSnapshot") as? List<*>)?.map { it.toString() } ?: emptyList() }

    fun webRect(): Rect? = Q.onMain {
        val w = Q.findWebView(activity.window.decorView)
        if (w == null || !w.isShown) null else {
            val loc = IntArray(2)
            w.getLocationOnScreen(loc)
            Rect(loc[0], loc[1], loc[0] + w.width, loc[1] + w.height)
        }
    }

    /** runs a function body in the editor frame (top = the app's page); {v: value} or {e: error} */
    fun js(body: String, top: Boolean = false, timeoutMs: Long = 30_000): JSONObject {
        val src = JSONArray().put(body).toString()
        val frame = if (top) "var w=window;" else "var f=document.querySelector('iframe');var w=f&&f.contentWindow;"
        val code = "(function(){" + frame +
            "if(!w||!w.Function)return JSON.stringify({e:'no editor frame'});" +
            "try{var v=(new w.Function(" + src + "[0])).call(w);return JSON.stringify({v:(v===undefined?null:v)});}" +
            "catch(e){return JSON.stringify({e:'error: '+(e&&e.message||e)});}})()"
        val latch = CountDownLatch(1)
        var raw: String? = null
        Q.onMain {
            val w = Q.findWebView(activity.window.decorView)
            if (w == null) latch.countDown() else w.evaluateJavascript(code) { r -> raw = r; latch.countDown() }
        }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return JSONObject().put("e", "timeout")
        val r = raw ?: return JSONObject().put("e", "no webview")
        return try {
            JSONObject(JSONArray("[$r]").getString(0))
        } catch (e: Exception) {
            JSONObject().put("e", "unreadable result: ${r.take(200)}")
        }
    }

    /** a body that returns JSON.stringify({...}) */
    fun obj(body: String, top: Boolean = false): JSONObject {
        val o = js(body, top)
        if (o.has("e")) return JSONObject().put("err", o.optString("e"))
        return try { JSONObject(o.opt("v").toString()) } catch (e: Exception) { JSONObject().put("err", "not an object: ${o.opt("v")}") }
    }

    fun text(body: String, top: Boolean = false): String {
        val o = js(body, top)
        return if (o.has("e")) "error: " + o.optString("e") else o.opt("v").toString()
    }

    /** a real tap on the page at fractions of the WebView */
    fun tapPage(fx: Float, fy: Float) {
        val r = webRect() ?: throw AssertionError("no WebView on screen")
        Q.tapAt(r.left + r.width() * fx, r.top + r.height() * fy)
    }

    /** a real tap at page px of the top document (getBoundingClientRect) */
    fun tapCss(x: Double, y: Double, dpr: Double) {
        val r = webRect() ?: throw AssertionError("no WebView on screen")
        Q.tapAt((r.left + x * dpr).toFloat(), (r.top + y * dpr).toFloat())
    }

    /** marks the page: still there later = the editor was not reloaded (REG-NORELOAD) */
    fun mark() = text("window.top.__xrQaMark='m'+Date.now();return window.top.__xrQaMark;", top = true)
    fun marked(mark: String): Boolean = text("return window.top.__xrQaMark||'';", top = true) == mark

    companion object {
        /** Word: paragraphs' text (runs) and the direction of the paragraph at the caret */
        const val WORD = "var a=window.__xrApi;var ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!ld)return JSON.stringify({err:'no word document'});var out=[],bidi=[];" +
            "for(var i=0;i<ld.Content.length;i++){var p=ld.Content[i];var t='';try{t=p.GetText?String(p.GetText({ParaSeparator:''})):'';}catch(e){}" +
            "out.push(t);var b=null;try{b=!!p.Get_CompiledPr2(false).ParaPr.Bidi;}catch(e){}bidi.push(b);}" +
            "var rtl=null;try{rtl=a.asc_isRtlTextDirection?!!a.asc_isRtlTextDirection():null;}catch(e){}" +
            "return JSON.stringify({paras:out,bidi:bidi,rtl:rtl,text:out.join('\\n')});"

        /** Cells: value and formula of one cell of the active sheet */
        fun cell(name: String) = "var a=window.__xrApi;if(!a||!a.wbModel)return JSON.stringify({err:'no workbook'});" +
            "var ws=a.wbModel.getActiveWs();var m=/^([A-Z]+)(\\d+)$/.exec('$name');var c=0;for(var i=0;i<m[1].length;i++)c=c*26+(m[1].charCodeAt(i)-64);" +
            "var r=ws.getCell3(+m[2]-1,c-1);var v=null,f=null;try{v=String(r.getValue());}catch(e){v='err '+e;}" +
            "try{f=r.getFormula?String(r.getFormula()):null;}catch(e){}return JSON.stringify({value:v,formula:f});"

        fun select(range: String) = "var a=window.__xrApi;if(a&&a.asc_findCell){a.asc_findCell('" +
            range.filter { it.isLetterOrDigit() || it == ':' } + "');return 'ok';}return 'no asc_findCell';"

        /** Cells: the formula bar (the editor's own field) in page px of the top document */
        const val FORMULA_BAR = "var f=document.querySelector('iframe');var d=f&&f.contentDocument;" +
            "var e=d&&(d.getElementById('ce-cell-content')||d.querySelector('#formula-bar textarea,textarea.ce-cell'));" +
            "if(!e)return JSON.stringify({err:'no formula bar'});var fr=f.getBoundingClientRect(),r=e.getBoundingClientRect();" +
            "return JSON.stringify({x:fr.left+r.left+r.width/2,y:fr.top+r.top+r.height/2,w:r.width,h:r.height,dpr:window.devicePixelRatio});"

        /** Slides in a slide show: the demonstration's slide and the number of slides */
        const val SHOW = "var a=window.__xrApi;var d=a&&a.WordControl&&a.WordControl.DemonstrationManager;" +
            "var n=null;try{n=a.getCountPages();}catch(e){}" +
            "var c=(d&&d.GetSlidesCount)?d.GetSlidesCount():n;var e=d&&d.DivEndPresentation;" +
            "return JSON.stringify({slide:d?d.SlideNum:null,count:c,mode:d?!!d.Mode:null,end:d?(d.SlideNum>=c):null," +
            "endDiv:!!(e&&e.parentNode&&e.style.display!=='none')});"

        /** PDF: the selected drawing (an inserted picture) */
        const val PDF_SELECTED = "var a=window.Asc&&Asc.editor;if(!a||!a.getPDFDoc)return JSON.stringify({err:'no pdf editor'});" +
            "var c=a.getPDFDoc().GetController(),s=(c&&c.selectedObjects)||[],o=s[s.length-1];" +
            "if(!o)return JSON.stringify({selected:0});var img=!!(o.isImage&&o.isImage())||!!o.blipFill||(o.getObjectType&&o.getObjectType()===AscDFH.historyitem_type_ImageShape);" +
            "return JSON.stringify({selected:s.length,image:img,type:o.getObjectType?o.getObjectType():null});"
    }
}

object Editors {
    /** opens the app's own [file] in the editor, the way the app starts it for its own files */
    fun open(file: File): Ed {
        val before = Q.resumed()
        val i = Intent().setClassName(APP_PACKAGE, Q.EDITOR).putExtra(Q.EXTRA_FILE, file.absolutePath)
            .putExtra(Q.TEST_SESSION, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        Q.app.startActivity(i)
        return waitEditor(before)
    }

    /** the editor that comes to the front (after a tap that opens one) */
    fun waitEditor(before: Activity? = null, timeoutMs: Long = 40_000): Ed {
        if (!Q.waitUntil(timeoutMs) { Q.resumedName() == Q.EDITOR && Q.resumed() !== before }) {
            throw AssertionError("no editor came to the front (resumed ${Q.resumedName()})")
        }
        var ed = settle(Ed(Q.resumed()!!))
        // an opened file may start in reading view (on a large screen also a new one): the bar's Edit button (the
        // app's own control) switches to editing; it can appear a moment after the page is ready
        for (attempt in 1..3) {
            if (!Q.waitUntil(if (attempt == 1) 4_000 else 2_000, 300) { reading() }) break
            Q.tap("xr-bar-edit")
            Q.waitUntil(8_000, 300) { !reading() }
            ed = settle(ed)
        }
        if (reading()) throw AssertionError("the editor stays in reading view after Edit")
        return ed
    }

    /** reading view: the bar's xr-bar-edit says Edit (on a large screen the same button says Done while editing) */
    fun reading(): Boolean = Q.node("xr-bar-edit")?.let { n ->
        val t = Q.label(n)
        t.contains("Edit") || t.contains("تحرير")
    } ?: false

    /** the bar's status line says the document is still opening */
    fun opening(): Boolean = Q.node("xr-bar-status")?.let { n ->
        val t = Q.label(n)
        t.contains("Opening") || t.contains("جارٍ الفتح")
    } ?: false

    /**
     * Waits until the engine has the document AND the bar knows it (its buttons work only then); follows the editor
     * if the activity was created again meanwhile.
     */
    fun settle(first: Ed, timeoutMs: Long = 240_000): Ed {
        var ed = first
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            val r = Q.resumed()
            if (r != null && r.javaClass.name == Q.EDITOR && r !== ed.activity) ed = Ed(r)
            if (ed.started() == false) break
            if (ed.ready() && !opening()) break
            Q.sleep(500)
        }
        if (!ed.ready() || opening()) {
            throw AssertionError("the editor is not ready (started=${ed.started()}, gone=${ed.gone()}, bar opening=${opening()})\n" + ed.log().takeLast(15).joinToString("\n"))
        }
        Q.sleep(1_500)
        return ed
    }

    /** Back, the user's way out: the editor saves (if something changed) and closes */
    fun close(ed: Ed, timeoutMs: Long = 120_000) {
        var presses = 0
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end && !ed.gone()) {
            if (presses < 4) {
                Q.back()
                presses++
            }
            Q.waitUntil(if (presses <= 1) 2_500 else 20_000, 250) { ed.gone() }
        }
        if (!ed.gone()) throw AssertionError("the editor did not close after $presses Back presses")
        Q.waitUntil(20_000, 300) { Q.resumedName() != Q.EDITOR }
        Q.sleep(1_500)
    }

    fun title(): String = Q.node("xr-bar-title")?.let { Q.label(it) } ?: ""

    /** types [s] with key events (a hardware-keyboard path into the focused editor) and waits a little */
    fun type(s: String) {
        Q.inst.sendStringSync(s)
        Q.inst.waitForIdleSync()
        Q.sleep(1_200)
    }

    fun enter() {
        Q.inst.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER)
        Q.sleep(1_000)
    }
}

/** UiAutomator over other apps' windows (DocumentsUI) */
object Other {
    fun pkg(): String = Q.device.currentPackageName ?: ""
    fun findText(text: String, timeoutMs: Long) = Q.device.wait(Until.findObject(By.text(text)), timeoutMs)
    fun findDesc(desc: String, timeoutMs: Long) = Q.device.wait(Until.findObject(By.desc(desc)), timeoutMs)

    /** a tap in another app's window (UiAutomation input injection: the instrumentation may not send there) */
    fun tap(o: androidx.test.uiautomator.UiObject2) {
        // the list row (the clickable ancestor of the file name), clicked the UiAutomator way
        var c: androidx.test.uiautomator.UiObject2? = o
        while (c != null && !c.isClickable) c = c.parent
        if (c != null) {
            c.click()
            Q.sleep(1_500)
            return
        }
        val b = o.visibleBounds
        val x = b.exactCenterX()
        val y = b.exactCenterY()
        val ua = Q.inst.uiAutomation
        val t = SystemClock.uptimeMillis()
        val down = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0)
        down.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        val up = android.view.MotionEvent.obtain(t, t + 80, android.view.MotionEvent.ACTION_UP, x, y, 0)
        up.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        ua.injectInputEvent(down, true)
        ua.injectInputEvent(up, true)
        Q.sleep(500)
    }
}
