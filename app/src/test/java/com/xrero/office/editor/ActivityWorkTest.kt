package com.xrero.office.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The review's crash (RejectedExecutionException on the main thread): a save that ends AFTER the editor activity was
 * destroyed delivers SaveResult.Saved / SavedAsCopy, whose answer (refreshFacts / copyMade) asks for more background
 * work on the activity's executor, already shut down in onDestroy. With [ActivityWork] that answer is skipped.
 */
class ActivityWorkTest {

    private val mainQueue = ArrayList<Runnable>()
    private var alive = true
    private val lines = ArrayList<String>()

    private fun work() = ActivityWork(Executors.newSingleThreadExecutor(), { mainQueue += it }, { alive }) { lines += it }

    /** what EditorActivity.SessionStore does with SaveResult.Saved: main.post { refreshFacts() } -> io.execute { ... } */
    private fun deliverSaved(w: ActivityWork, ran: CountDownLatch) {
        w.ui("refresh facts") { w.io("file facts") { ran.countDown() } }
    }

    @Test
    fun aSaveThatEndsAfterTheActivityWasDestroyedDoesNotThrow() {
        val w = work()
        val ran = CountDownLatch(1)
        // onDestroy: the executor is shut down...
        alive = false
        w.close()
        // ...then the engine's IO thread finishes the save and posts its answer, which the main thread runs
        deliverSaved(w, ran)
        mainQueue.forEach { it.run() }                    // no RejectedExecutionException
        assertFalse("work after the editor closed must not run", ran.await(200, TimeUnit.MILLISECONDS))
        assertTrue(lines.toString(), lines.any { it.contains("skipped") })
    }

    @Test
    fun theUiAnswerRunsWhileAliveButItsBackgroundWorkIsSkippedOnceClosed() {
        val w = work()
        val ran = CountDownLatch(1)
        deliverSaved(w, ran)
        w.close()                                         // destroyed between the post and its run (alive still true)
        mainQueue.forEach { it.run() }
        assertFalse(ran.await(200, TimeUnit.MILLISECONDS))
        assertFalse("io() after close answers false", w.io("x") {})
    }

    @Test
    fun beforeCloseEverythingRunsAndWorkQueuedBeforeCloseStillFinishes() {
        val w = work()
        val ran = CountDownLatch(2)
        deliverSaved(w, ran)
        mainQueue.forEach { it.run() }
        mainQueue.clear()
        assertTrue(w.io("close the session") { Thread.sleep(50); ran.countDown() })
        w.close()                                         // a session close queued in onDestroy still runs
        assertTrue(ran.await(2, TimeUnit.SECONDS))
        assertEquals(emptyList<String>(), lines)
    }
}
