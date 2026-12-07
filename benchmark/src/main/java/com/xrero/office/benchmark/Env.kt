package com.xrero.office.benchmark

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.json.JSONObject
import org.junit.AssumptionViolatedException
import java.io.File

/**
 * The device side of the perf tests: shell commands (UiAutomation = the adb shell user), the result folder, the
 * "can the editor be measured here" check, and putting a document in front of the editor.
 *
 * The editor screen is not exported and opens only the app's own files (or content:// documents), and a release-like
 * build cannot be entered with run-as. On the CI image (google_apis = userdebug) `su root` does both: the document is
 * copied into files/Documents and EditorActivity is started by component. Nothing in the app is opened up for tests.
 */
object Env {
    const val TAG = "XrPerf"

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.context
    val device: UiDevice get() = UiDevice.getInstance(instrumentation)

    fun sh(cmd: String): String = device.executeShellCommand(cmd)
    fun su(cmd: String): String = sh("su root $cmd")

    /** where results go: -e additionalTestOutputDir (the CI passes one per run), else the APK's media folder */
    val outDir: File by lazy {
        val arg = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        @Suppress("DEPRECATION")
        val dir = if (arg != null) File(arg) else context.externalMediaDirs.first()
        dir.mkdirs()
        dir
    }

    fun write(name: String, json: JSONObject) {
        File(outDir, name).writeText(json.toString(2))
        Log.i(TAG, "$name: $json")
    }

    /** JUnit "skipped" with [reason], also written as skip-<test>.json for the CI report. Never a number. */
    fun skip(test: String, reason: String): Nothing {
        write("skip-$test.json", JSONObject().put("test", test).put("skipped", true).put("reason", reason))
        throw AssumptionViolatedException("SKIPPED $test: $reason")
    }

    fun rooted(): Boolean = su("id").contains("uid=0")

    /** null when the editor can be measured on this device and build; else why not. */
    @Suppress("DEPRECATION")
    fun editorSkipReason(): String? {
        val pm = context.packageManager
        try {
            pm.getActivityInfo(ComponentName(Target.PACKAGE, Target.EDITOR_ACTIVITY), 0)
        } catch (e: PackageManager.NameNotFoundException) {
            return "the app under test has no ${Target.EDITOR_ACTIVITY} (this build is main without the engine)"
        }
        val meta = pm.getApplicationInfo(Target.PACKAGE, PackageManager.GET_META_DATA).metaData
        val version = meta?.getInt(Target.META_CONTRACT, 0) ?: 0
        if (version != Target.CONTRACT_VERSION) {
            return "the editor does not implement the perf trace contract v${Target.CONTRACT_VERSION} yet " +
                "(manifest meta-data ${Target.META_CONTRACT} = $version): it emits no ${Target.EDITOR_READY} / " +
                "${Target.EDITOR_LOAD} / ${Target.EDITOR_LOADED} / ${Target.EDITOR_WEBVIEW} trace sections and no " +
                "reportFullyDrawn, so a release " +
                "build shows no 'ready' to measure (docs/perf/PERF.md, Integration)"
        }
        if (!rooted()) {
            return "no 'su' on this device: EditorActivity is not exported and the document must be placed in the " +
                "app's private files (the CI uses a google_apis = userdebug emulator image)"
        }
        for (f in listOf(Target.NEW_DOC, Target.AR_50P)) {
            if (!sh("ls ${Target.FIXTURES}/$f").contains(f)) return "document $f was not pushed to ${Target.FIXTURES}"
        }
        return null
    }

    fun requireEditor(test: String) {
        editorSkipReason()?.let { skip(test, it) }
    }

    /**
     * Copies the pushed [fixture] into the app's files/Documents as [name] (a new file, as "New" / Open-in make one),
     * owned by the app and labelled for it; earlier copies are removed. Returns the path for EXTRA_FILE.
     */
    fun stage(fixture: String, name: String): String {
        val data = "/data/user/0/${Target.PACKAGE}"
        val dir = "$data/files/Documents"
        su("mkdir -p $dir")
        for (old in su("ls $dir").lines().map { it.trim() }.filter { it.startsWith("perf-") }) su("rm -f $dir/$old")
        su("cp ${Target.FIXTURES}/$fixture $dir/$name")
        val uid = su("stat -c %u $data").trim()
        check(uid.toIntOrNull() != null) { "cannot read the app's uid from $data: '$uid'" }
        su("chown -R $uid:$uid $data/files")
        su("restorecon -R $data/files")
        check(su("ls $dir").contains(name)) { "staging $fixture as $dir/$name failed" }
        return "$dir/$name"
    }

    /** Starts the editor on [path] (cold or warm is up to the caller); clears the log first for [waitFullyDrawn]. */
    fun launchEditor(path: String, lang: String): String {
        sh("logcat -c")
        return su(
            "am start -W -n ${Target.PACKAGE}/${Target.EDITOR_ACTIVITY} " +
                "--es ${Target.EXTRA_FILE} $path --es ${Target.EXTRA_LANG} $lang --ez ${Target.EXTRA_TEST_SESSION} true"
        )
    }

    /** Starts the app the user's way: its launcher activity (the account wall / Home), signed in with the test session. */
    fun launchHome(): String =
        su("am start -W -n ${Target.PACKAGE}/${Target.MAIN_ACTIVITY} --ez ${Target.EXTRA_TEST_SESSION} true")

    /** app + WebView renderer PSS in kB now (null = that process is not running): what the app holds on Home */
    fun memoryNow(): JSONObject {
        val app = pidOf(Target.PACKAGE)?.let { pssKb(it) }
        val renderers = rendererPids().mapNotNull { pssKb(it) }
        return JSONObject()
            .put("appPssKb", app ?: JSONObject.NULL)
            .put("rendererPssKb", if (renderers.isEmpty()) JSONObject.NULL else renderers.sum())
            .put("renderers", renderers.size)
    }

    /**
     * Waits for Android's "Fully drawn com.xrero.office/..." log line (PerfTrace.editorReady -> reportFullyDrawn):
     * ms waited, or null after [timeoutMs]. system_server writes that line with Log.i (tag ActivityTaskManager) to the
     * MAIN buffer, not the system buffer (CI run 47565819843: the line was in the logcat, the system-buffer poll never
     * saw it), so both buffers are read, filtered to that tag.
     */
    fun waitFullyDrawn(timeoutMs: Long): Long? {
        val start = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - start < timeoutMs) {
            if (launchLog().contains("Fully drawn ${Target.PACKAGE}/")) {
                return SystemClock.uptimeMillis() - start
            }
            Thread.sleep(200)
        }
        return null
    }

    private fun launchLog(): String = sh("logcat -d -b main,system -s ActivityTaskManager:I ActivityManager:I")

    /**
     * The editor's own log lines since the last [launchEditor] (tag XrEditor: xr-host.js "open", "converted to
     * Editor.bin ... ms convert, ... ms since open", "ready in ... ms"). Empty in a release-like build unless the
     * CI-only diagnostic of scripts/perf/engine_trace_preview.py is applied (the engine logs only when DEBUG).
     */
    fun editorLog(): List<String> =
        sh("logcat -d -b main -s ${Target.EDITOR_LOG_TAG}:I").lines()
            .filter { it.contains(Target.EDITOR_LOG_TAG) }
            .map { it.substringAfter("${Target.EDITOR_LOG_TAG}: ", it).trim() }

    /**
     * Android's own times for the last [launchEditor], in ms from the launch intent (ActivityTaskManager log lines):
     * "Displayed com.xrero.office/...: +780ms" = first frame, "Fully drawn com.xrero.office/...: +6s617ms" = the
     * reportFullyDrawn at ready. Taken from the log, not from StartupTimingMetric: its full-display query needs a
     * RenderThread frame AFTER reportFullyDrawn, which a document that is already still on screen does not draw (CI run
     * 47569582631, new document: "No RT frame slice associated with UI thread frame slice ends after
     * reportFullyDrawn" failed the whole test).
     */
    fun systemLaunchTimes(): JSONObject {
        val log = launchLog()
        fun ms(kind: String): Long? {
            val m = Regex(kind + " " + Regex.escape(Target.PACKAGE) + """/\S+?(?: for user \d+)?: \+(\w+)""")
                .findAll(log).lastOrNull() ?: return null
            val parts = Regex("""(\d+)(ms|s|m|h)""").findAll(m.groupValues[1]).toList()
            if (parts.isEmpty()) return null
            return parts.sumOf { p ->
                val n = p.groupValues[1].toLong()
                when (p.groupValues[2]) { "h" -> n * 3_600_000; "m" -> n * 60_000; "s" -> n * 1_000; else -> n }
            }
        }
        return JSONObject()
            .put("displayedMs", ms("Displayed") ?: JSONObject.NULL)
            .put("fullyDrawnMs", ms("Fully drawn") ?: JSONObject.NULL)
    }

    fun pidOf(name: String): Int? = sh("pidof $name").trim().split(" ").firstOrNull()?.toIntOrNull()

    /** pids of the WebView renderer processes (isolated "sandboxed_process") running now */
    fun rendererPids(): Set<Int> =
        sh("ps -A -o PID,NAME").lines().mapNotNull { line ->
            val p = line.trim().split(Regex("\\s+"), limit = 2)
            if (p.size == 2 && p[1].contains("sandboxed_process")) p[0].toIntOrNull() else null
        }.toSet()

    /** TOTAL PSS in kB of one process (dumpsys meminfo), null when it is gone */
    fun pssKb(pid: Int): Int? {
        val out = sh("dumpsys meminfo $pid")
        Regex("TOTAL PSS:\\s+(\\d+)").find(out)?.let { return it.groupValues[1].toInt() }
        return Regex("(?m)^\\s*TOTAL\\s+(\\d+)").find(out)?.groupValues?.get(1)?.toInt()
    }

    /**
     * Log lines since the last [launchEditor] about the app or a WebView renderer dying (evidence for the report);
     * the verdict itself comes from the pids ([pidOf], [rendererPids]) and from [lowMemoryKills].
     */
    fun processDeathLines(): List<String> {
        val bad = Regex("lowmemorykiller|lmkd|has died|Killing |FATAL EXCEPTION|ANR in|Render process|renderer")
        return sh("logcat -d -b all").lines().filter { l ->
            (l.contains(Target.PACKAGE) || l.contains("sandboxed_process")) && bad.containsMatchIn(l)
        }
    }

    /** low-memory killer decisions against the app or its renderers since the last [launchEditor] */
    fun lowMemoryKills(lines: List<String>): List<String> = lines.filter { Regex("lowmemorykiller|lmkd").containsMatchIn(it) }

    fun deviceInfo(): JSONObject {
        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val memTotal = Regex("MemTotal:\\s+(\\d+)").find(sh("cat /proc/meminfo"))?.groupValues?.get(1)?.toLong()
        return JSONObject()
            .put("sdk", Build.VERSION.SDK_INT)
            .put("model", Build.MODEL)
            .put("memTotalKb", memTotal)
            .put("isLowRamDevice", am.isLowRamDevice)
            .put("availMemKb", mi.availMem / 1024)
            .put("lowMemoryThresholdKb", mi.threshold / 1024)
    }
}
