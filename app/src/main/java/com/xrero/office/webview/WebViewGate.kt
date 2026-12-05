package com.xrero.office.webview

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.xrero.office.R
import com.xrero.office.design.XreroTheme

/**
 * The editor's start check for Android System WebView (plan 2.3 "feature checks at start").
 *
 * The editors are the shared Xrero 21.0 web layer, which needs a Chromium of at least [MIN_MAJOR] (measured in CI by
 * .github/workflows/webview-gate.yml: docs/webview/WEBVIEW-MINIMUM.md). Android 10 devices can still carry an older
 * WebView - the stock Android 10 image has WebView 74 - and there no document opens at all. Below the minimum, or
 * when no WebView is usable (none installed, turned off, being updated, or failing to load), an editor activity shows
 * "Update Android System WebView" with a button to its Google Play page instead of the editor, re-checks whenever the
 * screen comes back (and every [RECHECK_MS] while it is visible, for an update that finishes while the user waits),
 * and opens the editor by itself once the WebView passes.
 *
 * Wiring: ONE line in the editor activity, right after `super.onCreate(...)` and before anything creates a WebView:
 * ```
 * if (WebViewGate.holdEditor(this)) return
 * ```
 * (docs/webview/WEBVIEW-GATE.md has the integration notes for feat/engine's EditorActivity and feat/ui's launcher).
 *
 * Order matters (all seen on the CI emulators, docs/webview/WEBVIEW-GATE.md):
 *  - the version is read from the system's WebView update service and the provider's on/off state from the package
 *    manager BEFORE anything loads the WebView: a process that has loaded a WebView keeps being told that same version,
 *    and Android kills a process that loaded a WebView package when that package changes (update, turned on again).
 *    The blocked path therefore never loads the WebView, and the screen sees the update itself;
 *  - a provider that CHANGED while this process watched it (turned on again, updated) is loaded only once it has
 *    stayed the same for [SETTLE_MS]: on the API 36 image the screen's re-check loaded it 10 ms after `pm enable`,
 *    and Android killed the process 3 ms later for depending on a package that had just changed;
 *  - when the version is new enough, the WebView is loaded through the platform first (WebView.getWebViewClassLoader):
 *    a failure there is simply retried on the next check, while androidx.webkit, once its first load failed, fails
 *    for the rest of the process (its holder class is never initialised again).
 */
object WebViewGate {

    /**
     * The oldest Chromium / Android System WebView major the shipped web layer works on. Must equal "min_major" in
     * docs/webview/webview-minimum.json (unit test WebViewGateTest) - the CI gate re-measures it on every run and fails
     * when the editors package needs more.
     */
    const val MIN_MAJOR = 105

    /** Google Play listing of Android System WebView (the provider on Android 10+ devices with Google Play). */
    const val PLAY_WEBVIEW = "com.google.android.webview"

    /** While the update screen is visible it re-checks this often (a WebView update can finish while it is open). */
    @VisibleForTesting
    internal var recheckMs = 2_000L

    private const val TAG = "XrWebViewGate"

    /** how long a provider that changed under this process must stay the same before it is loaded (see above) */
    const val SETTLE_MS = 1_500L

    private val watch = ProviderWatch(SETTLE_MS)

    enum class Verdict {
        /** the editor may open */
        READY,

        /** a WebView is there but older than [MIN_MAJOR] (or lacks a feature the bridge needs): update it */
        TOO_OLD,

        /** no usable WebView right now: none installed, turned off, being updated or failing to load */
        UNAVAILABLE,
    }

    data class Status(
        val verdict: Verdict,
        val packageName: String?,
        val versionName: String?,
        val major: Int,
        val reason: String,
        /** check again this soon instead of the usual interval (a WebView that just changed: [SETTLE_MS]) */
        val retryInMs: Long? = null,
    ) {
        val canOpenEditor: Boolean get() = verdict == Verdict.READY

        fun describe(): String =
            "WebView ${packageName ?: "-"} ${versionName ?: "-"} (major $major, minimum $MIN_MAJOR): $verdict - $reason"
    }

    /** "136.0.7103.125" -> 136; null or unreadable -> 0. */
    fun majorOf(versionName: String?): Int = versionName?.trim()?.substringBefore('.')?.toIntOrNull() ?: 0

    /**
     * The decision, without Android: [features] (WEB_MESSAGE_LISTENER + DOCUMENT_START_SCRIPT; null = the WebView failed
     * to load) is asked ONLY when the version is new enough - see the class comment.
     */
    fun evaluate(packageName: String?, versionName: String?, enabled: Boolean, features: () -> Boolean?): Status {
        val major = majorOf(versionName)
        if (packageName.isNullOrBlank()) return Status(Verdict.UNAVAILABLE, null, versionName, major, "no WebView provider")
        if (!enabled) return Status(Verdict.UNAVAILABLE, packageName, versionName, major, "WebView provider turned off")
        if (major <= 0) return Status(Verdict.TOO_OLD, packageName, versionName, 0, "version unreadable")
        if (major < MIN_MAJOR) return Status(Verdict.TOO_OLD, packageName, versionName, major, "older than $MIN_MAJOR")
        return when (features()) {
            true -> Status(Verdict.READY, packageName, versionName, major, "ok")
            false -> Status(Verdict.TOO_OLD, packageName, versionName, major, "WEB_MESSAGE_LISTENER or DOCUMENT_START_SCRIPT missing")
            null -> Status(Verdict.UNAVAILABLE, packageName, versionName, major, "WebView failed to load")
        }
    }

    /** This device, now. Cheap (the WebView update service + the package manager) while the WebView is too old. */
    fun check(context: Context): Status {
        val pkg = try {
            WebViewCompat.getCurrentWebViewPackage(context)
        } catch (t: Throwable) {          // the update service answers through the system server: never let it crash us
            Log.w(TAG, "getCurrentWebViewPackage failed", t)
            null
        }
        val name = pkg?.packageName
        // the update service can keep naming a provider the user has just turned off (API 36 image): ask the package
        // manager, which is current; the service's own copy when the package manager does not show it to this app
        val enabled = name?.let { n -> runCatching { context.packageManager.getApplicationInfo(n, 0).enabled }.getOrNull() }
            ?: pkg?.applicationInfo?.enabled ?: true
        val settled = watch.settled("$name|${pkg?.versionName}|$enabled", SystemClock.uptimeMillis())
        if (!settled && name != null && enabled && majorOf(pkg?.versionName) >= MIN_MAJOR) {
            // it would be loaded now, right as it changed: not yet (the screen checks again in SETTLE_MS)
            return Status(Verdict.UNAVAILABLE, name, pkg?.versionName, majorOf(pkg?.versionName),
                "WebView just changed, loading it in a moment", retryInMs = SETTLE_MS)
        }
        return evaluate(name, pkg?.versionName, enabled) {
            try {
                WebView.getWebViewClassLoader()   // load through the platform first: see the class comment
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                    WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            } catch (t: Throwable) {      // MissingWebViewPackageException and friends: no WebView right now
                Log.w(TAG, "WebView failed to load: $t")
                null
            }
        }
    }

    /** What [holdEditor] checks with (instrumented tests put a scripted WebView in its place). */
    @VisibleForTesting
    internal var checker: (Context) -> Status = ::check

    /** The store page to send the user to: the provider's own listing when it is one of Google's, else WebView's. */
    fun storePackage(provider: String?): String = when (provider) {
        "com.google.android.webview", "com.google.android.webview.beta", "com.google.android.webview.dev",
        "com.google.android.webview.canary", "com.android.chrome", "com.chrome.beta", "com.chrome.dev",
        "com.chrome.canary" -> provider
        else -> PLAY_WEBVIEW
    }

    /** The Play Store app first (market://), the Play website when no app takes that link. */
    fun storeUris(provider: String?): List<String> {
        val p = storePackage(provider)
        return listOf("market://details?id=$p", "https://play.google.com/store/apps/details?id=$p")
    }

    /** Opens the first of [uris] that [start] can open; false when none could. */
    fun openFirst(uris: List<String>, start: (String) -> Boolean): Boolean = uris.any(start)

    fun openStore(context: Context, status: Status): Boolean {
        val opened = openFirst(storeUris(status.packageName)) { u ->
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                true
            } catch (e: ActivityNotFoundException) {
                false
            }
        }
        if (!opened) Toast.makeText(context, R.string.xr_webview_no_store, Toast.LENGTH_LONG).show()
        return opened
    }

    /**
     * Call first in an editor activity's onCreate (after super.onCreate). Returns false when the editor may open: carry
     * on. Returns true when the WebView cannot run the editor: the activity now shows the update screen - return from
     * onCreate at once, create no editor and no WebView. When a later check passes (back from Google Play, or an update
     * finishing while the screen is visible) the activity is recreated, this returns false and the editor opens.
     *
     * [frame] wraps the screen in what the activity puts around its editor (e.g. feat/ui's account wall:
     * `frame = { content -> AccountGate(services, language) { content() } }`); [XreroTheme] is applied inside it.
     */
    fun holdEditor(
        activity: ComponentActivity,
        onBack: () -> Unit = { activity.finish() },
        frame: @Composable (content: @Composable () -> Unit) -> Unit = { content -> content() },
    ): Boolean {
        val first = checker(activity)
        Log.i(TAG, first.describe())
        if (first.canOpenEditor) return false

        val shown = mutableStateOf(first)
        val main = Handler(Looper.getMainLooper())
        // a "just changed, loading it in a moment" result keeps the screen as it was (it passes 1.5 s later)
        val gate = GateController(check = {
            checker(activity).also { if (it.retryInMs == null) shown.value = it }
        }, onPassed = {
            Log.i(TAG, "passes now: ${shown.value.describe()} - opening the editor")
            main.post { if (!activity.isFinishing && !activity.isDestroyed) activity.recreate() }
        })
        val tick = object : Runnable {
            override fun run() {
                val s = gate.recheck()
                if (!gate.passed) main.postDelayed(this, minOf(s?.retryInMs ?: recheckMs, recheckMs))
            }
        }
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                main.removeCallbacks(tick)
                tick.run()                    // at once (back from Google Play), then every recheckMs
            }

            override fun onPause(owner: LifecycleOwner) = main.removeCallbacks(tick)

            override fun onDestroy(owner: LifecycleOwner) = main.removeCallbacks(tick)
        })
        activity.setContent {
            frame {
                XreroTheme {
                    WebViewUpdateScreen(
                        status = shown.value,
                        onUpdate = { openStore(activity, shown.value) },
                        onBack = onBack,
                    )
                }
            }
        }
        return true
    }
}

/**
 * Whether the provider seen now ("package|version|enabled") may be loaded: yes for the first one this process sees
 * (it was there before the process started), and for one that has not changed for [settleMs]; no right after it
 * changed. No Android: unit-tested.
 */
internal class ProviderWatch(private val settleMs: Long) {
    private var last: String? = null
    private var changedAt: Long? = null

    @Synchronized
    fun settled(signature: String, now: Long): Boolean {
        val prev = last
        last = signature
        if (prev == null) return true
        if (prev != signature) changedAt = now
        val at = changedAt ?: return true
        return now - at >= settleMs
    }
}

/** Re-checks until the WebView passes, then reports it exactly once (no Android: unit-tested). */
internal class GateController(private val check: () -> WebViewGate.Status, private val onPassed: () -> Unit) {
    var passed = false
        private set

    fun recheck(): WebViewGate.Status? {
        if (passed) return null
        val s = check()
        if (s.canOpenEditor) {
            passed = true
            onPassed()
        }
        return s
    }
}
