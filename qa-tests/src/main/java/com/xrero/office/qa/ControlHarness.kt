package com.xrero.office.qa

import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assume
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File

/** The app under test (plan section 4). */
const val APP_PACKAGE = "com.xrero.office"

/**
 * Runs one control of docs/qa/controls.json the way the owner's rule defines a pass:
 * the correct VISIBLE result, then save + reopen, then the regression probes - in English and in Arabic.
 *
 * The generated tests (package com.xrero.office.qa.generated) call [run] with the control key. The steps live in
 * hand-written [ControlSpec]s registered in [ControlSteps]; a key without steps is skipped by an assumption, which
 * the matrix report counts as UNTESTED (never as PASS).
 */
class ControlHarness : TestRule {
    /**
     * Works with any activity of the app (the app is launched by intent, not by a class reference). The v2 rule
     * queues coroutines on a StandardTestDispatcher: step implementations wait with waitForIdle / waitUntil.
     */
    val compose: ComposeTestRule = if (InstrumentationRegistry.getArguments().getString("xr_claims") == "1") {
        // the claim steps drive the app as a user does (taps, the accessibility tree), not through this rule: the
        // app's effects run at once (an editor bar's event collector must not miss the page's one "ready")
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        createEmptyComposeRule(kotlinx.coroutines.test.UnconfinedTestDispatcher())
    } else {
        createEmptyComposeRule()
    }

    val instrumentation: Instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val device: UiDevice get() = UiDevice.getInstance(instrumentation)

    var testName: String = "unknown"
        private set

    override fun apply(base: Statement, description: Description): Statement {
        testName = description.methodName ?: description.displayName
        return compose.apply(base, description)
    }

    fun run(key: String) {
        val spec = ControlSteps.find(key)
        Assume.assumeTrue("UNTESTED: no ControlSpec registered for $key", spec != null)
        for (locale in spec!!.locales) {
            val ctx = ControlContext(this, key, locale)
            ctx.setAppLocale()
            spec.visible(ctx)
            spec.persist(ctx)
            spec.regression(ctx)
        }
    }
}

/**
 * One control's steps. All three parts are required constructor arguments on purpose: a control cannot be
 * implemented without its save + reopen check and its regression check.
 */
class ControlSpec(
    val key: String,
    /** The correct visible result: act on the control, assert what the user sees, take a screenshot. */
    val visible: (ControlContext) -> Unit,
    /** Save + reopen (document), force-stop + relaunch (app state), still works, or still absent. */
    val persist: (ControlContext) -> Unit,
    /** The regression probes named in the matrix row (typing-safety, no reload, screen sanity, ...). */
    val regression: (ControlContext) -> Unit,
    val locales: List<String> = listOf("en", "ar"),
)

/** Helpers shared by the step implementations. */
class ControlContext(val harness: ControlHarness, val key: String, val locale: String) {
    val device: UiDevice get() = harness.device
    val compose: ComposeTestRule get() = harness.compose

    /** Per-app language (API 33+ shell command); on API 29-32 the steps switch language in the app itself. */
    fun setAppLocale() {
        if (Build.VERSION.SDK_INT >= 33) {
            device.executeShellCommand("cmd locale set-app-locales $APP_PACKAGE --locales $locale")
        }
    }

    fun launchApp(timeoutMs: Long = 20_000) {
        val context = harness.instrumentation.targetContext
        val intent = context.packageManager.getLaunchIntentForPackage(APP_PACKAGE)
            ?: error("$APP_PACKAGE has no launcher activity")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        device.wait(Until.hasObject(By.pkg(APP_PACKAGE).depth(0)), timeoutMs)
    }

    /** The app_state persistence check: kill the process, start again. */
    fun forceStopAndRelaunch() {
        device.executeShellCommand("am force-stop $APP_PACKAGE")
        launchApp()
    }

    /** A control by its matrix tag (Compose testTag exposed as resource id: testTagsAsResourceId = true). */
    fun byTag(tag: String, timeoutMs: Long = 5_000): UiObject2? = device.wait(Until.findObject(By.res(tag)), timeoutMs)

    fun requireTag(tag: String): UiObject2 = byTag(tag) ?: throw AssertionError("control $tag is not shown ($key, $locale)")

    fun assertAbsent(tag: String) {
        if (device.hasObject(By.res(tag))) throw AssertionError("control $tag must be absent ($key, $locale)")
    }

    /** Evidence screenshot: <app external files>/qa/<key>/<locale>-<name>.png, pulled by CI after the run. */
    fun screenshot(name: String): File {
        val dir = File(harness.instrumentation.targetContext.getExternalFilesDir(null), "qa/$key")
        dir.mkdirs()
        val file = File(dir, "$locale-$name.png")
        if (!device.takeScreenshot(file)) throw AssertionError("screenshot failed: $file")
        return file
    }
}
