package com.xrero.office.scan

import android.app.Activity
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs only in builds made with -Pxr.scan.mlkit=true (skipped otherwise). Asks Google Play services for the real
 * scanner screen: on a device that can scan it hands back the screen to launch; on one that cannot (no Play
 * services, too little RAM) it must end in an honest "unavailable" outcome - never a crash or a hang. The emulator's
 * result is printed for the report.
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
    fun cancelledOrEmptyResultsAreACancel() {
        val engine = ScanFeature.engine()
        assertTrue(engine.available)
        assertEquals(ScanOutcome.Cancelled, engine.parse(ActivityResult(Activity.RESULT_CANCELED, null)))
        // RESULT_OK without the scanner's extras: no result to read
        assertTrue(engine.parse(ActivityResult(Activity.RESULT_OK, null)) is ScanOutcome.Failed)
    }
}
