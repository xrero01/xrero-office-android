package com.xrero.office.scan

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs only in builds made with -Pxr.scan.mlkit=true (skipped otherwise). Asks Google Play services for the real
 * scanner screen: on a device that can scan it hands back the screen to launch; on one that cannot (no Play
 * services, too little RAM) it must end in an honest "unavailable" outcome - never a crash or a hang. The emulator's
 * result is printed for the report.
 *
 * ML Kit starts with the first scan, not with the app (MlKitInitProvider is removed in this build): no start-at-launch
 * provider is in the APK, and the scanner's own screen still hands a result back in a process where ML Kit was never
 * started - what the system re-creates when it killed the app while the scanner was open.
 */
@RunWith(AndroidJUnit4::class)
class MlKitScannerSmokeTest {

    @Before
    fun onlyWithMlKit() = assumeTrue("this build ships no ML Kit scanner", ScanFeature.mlKitShipped)

    @Test
    fun theRealScannerEitherOffersItsScreenOrSaysItIsUnavailable() {
        val launched = AtomicReference<IntentSenderRequest?>()
        val outcome = AtomicReference<ScanOutcome?>()
        val done = CountDownLatch(1)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                ScanFeature.engine().start(
                    activity,
                    launch = { launched.set(it); done.countDown() },
                    outcome = { outcome.set(it); done.countDown() },
                )
            }
            assertTrue("the scanner neither started nor answered within 90 s", done.await(90, TimeUnit.SECONDS))
        }
        val request = launched.get()
        Log.i("XrScan", "XR scan smoke: screen=${request != null} outcome=${outcome.get()}")
        println("XR scan smoke: screen=${request != null} outcome=${outcome.get()}")
        if (request == null) {
            val o = outcome.get()
            assertNotNull(o)
            assertTrue("unexpected outcome $o", o is ScanOutcome.Unavailable)
        }
    }

    @Test
    fun mlKitDoesNotStartWithTheApp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        @Suppress("DEPRECATION")
        val providers = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS)
            .providers.orEmpty().map { it.name }
        Log.i("XrScan", "XR scan providers: $providers")
        assertFalse("a provider starts ML Kit at launch: $providers", providers.any { it.endsWith(".MlKitInitProvider") })
    }

    @Test
    fun theScannerScreenAnswersInAProcessWhereMlKitWasNeverStarted() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val delegate = CopyOnWriteArrayList<Stage>()
        val watch = ActivityLifecycleCallback { activity, stage ->
            if (activity.javaClass.name.startsWith("com.google.mlkit.")) delegate += stage
        }
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(watch)
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                val request = AtomicReference<IntentSenderRequest?>()
                val outcome = AtomicReference<ScanOutcome?>()
                val ready = CountDownLatch(1)
                scenario.onActivity { activity ->
                    ScanFeature.engine().start(
                        activity,
                        launch = { request.set(it); ready.countDown() },
                        outcome = { outcome.set(it); ready.countDown() },
                    )
                }
                assertTrue("the scanner neither started nor answered within 90 s", ready.await(90, TimeUnit.SECONDS))
                val screen = request.get()
                assumeTrue("this device cannot scan: ${outcome.get()}", screen != null)

                // a re-created process: the scanner's screen comes back without MlKitScanEngine.start() having run
                forgetMlKit()

                val result = AtomicReference<ActivityResult?>()
                val answered = CountDownLatch(1)
                scenario.onActivity { activity ->
                    activity.activityResultRegistry.register("xr-scan-no-mlkit", ActivityResultContracts.StartIntentSenderForResult()) {
                        result.set(it)
                        answered.countDown()
                    }.launch(screen!!)
                }
                // close Google Play services' scanner screen (or its download / error dialog) the way a person does
                val until = SystemClock.uptimeMillis() + 90_000
                while (answered.count > 0 && SystemClock.uptimeMillis() < until) {
                    if (answered.await(3, TimeUnit.SECONDS)) break
                    // never BACK on the test's own activity: only on Play services' screen or ML Kit's own activity
                    val front = instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()
                    val other = front != null && front != instrumentation.targetContext.packageName
                    if (other || delegate.lastOrNull() == Stage.RESUMED) {
                        instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    }
                }
                val message = "XR scan smoke (ML Kit not started): delegate=$delegate result=${result.get()?.resultCode}"
                Log.i("XrScan", message)
                println(message)
                assertTrue("the scanner's own activity never ran in this process: $delegate", Stage.CREATED in delegate)
                assertTrue("the scanner screen never answered", answered.count == 0L)
            }
        } finally {
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(watch)
        }
    }

    /** Forgets ML Kit's process-wide context, as a new process has none (it is made again by the next scan). */
    private fun forgetMlKit() {
        val type = Class.forName("com.google.mlkit.common.sdkinternal.MlKitContext")
        val held = type.declaredFields.filter { Modifier.isStatic(it.modifiers) && it.type == type }
        assertTrue("MlKitContext keeps no static instance to forget", held.isNotEmpty())
        held.forEach { it.isAccessible = true; it.set(null, null) }
        val e = runCatching { type.getMethod("getInstance").invoke(null) }.exceptionOrNull()
        assertTrue("ML Kit still started: $e", e is InvocationTargetException && e.cause is IllegalStateException)
    }

    @Test
    fun cancelledOrEmptyResultsAreACancel() {
        val engine = ScanFeature.engine()
        assertTrue(engine.available)
        assertEquals(ScanOutcome.Cancelled, engine.parse(ActivityResult(Activity.RESULT_CANCELED, null)))
        // RESULT_OK without the scanner's extras: no result to read
        assertTrue(engine.parse(ActivityResult(Activity.RESULT_OK, null)) is ScanOutcome.Failed)
    }
}
