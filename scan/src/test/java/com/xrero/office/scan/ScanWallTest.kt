package com.xrero.office.scan

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scan's account wall over the files layer's signed-in flag (ScanWall). */
class ScanWallTest {

    @Test
    fun signedInAScanStartsAtOnce() {
        val wall = ScanWall(signedIn = true)
        var started = 0
        wall.runWhenSignedIn { started++ }
        assertEquals(1, started)
        assertFalse(wall.hasWaiting)
    }

    @Test
    fun signedOutTheScanWaitsAndStartsOnceAfterSignIn() {
        val wall = ScanWall(signedIn = false)
        var started = 0
        wall.runWhenSignedIn { started++ }
        assertEquals(0, started)
        assertTrue(wall.hasWaiting)
        wall.signedInChanged(true)
        assertEquals(1, started)
        assertFalse(wall.hasWaiting)
        wall.signedInChanged(true)              // the same state again: nothing runs twice
        wall.signedInChanged(false)
        wall.signedInChanged(true)
        assertEquals(1, started)
    }

    @Test
    fun theNewestWaitingRequestWins() {
        val wall = ScanWall(signedIn = false)
        val started = ArrayList<String>()
        wall.runWhenSignedIn { started += "first" }
        wall.runWhenSignedIn { started += "second" }
        wall.signedInChanged(true)
        assertEquals(listOf("second"), started)
    }

    @Test
    fun signOutStartsANewSessionAndSignInDoesNot() {
        val wall = ScanWall(signedIn = true)
        val before = wall.session()
        wall.signedInChanged(true)
        assertEquals("no change, same session", before, wall.session())
        wall.signedInChanged(false)
        val afterSignOut = wall.session()
        assertNotEquals("a scan asked for before the sign-out must not open after it", before, afterSignOut)
        wall.signedInChanged(true)
        assertEquals("signing in keeps the session a scan behind the wall was asked for in", afterSignOut, wall.session())
        wall.signedInChanged(false)
        assertNotEquals(afterSignOut, wall.session())
    }

    @Test
    fun followsTheFilesLayersSignedInFlow() = runBlocking {
        val wall = ScanWall(signedIn = false)
        var started = 0
        wall.follow(
            flow {
                emit(false)                      // a StateFlow repeats its current value first: nothing happens
                wall.runWhenSignedIn { started++ }
                assertEquals(0, started)
                emit(true)
                assertEquals(1, started)
                val signedInSession = wall.session()
                emit(false)
                assertNotEquals(signedInSession, wall.session())
                wall.runWhenSignedIn { started++ }
                assertEquals(1, started)
                emit(true)
                assertEquals(2, started)
            },
        )
        assertEquals(2, started)
    }
}
