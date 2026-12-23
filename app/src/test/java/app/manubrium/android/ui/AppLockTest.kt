package app.manubrium.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {
    private var now = 1_000L
    private val played = mutableListOf<String>()
    private fun lock(locked: Boolean) = AppLock(locked) { now }

    @Test fun playLinkWaitsForUnlock() {
        val lock = lock(true)
        lock.whenUnlocked { played += "a" }
        lock.whenUnlocked { played += "b" }
        assertEquals(emptyList<String>(), played)
        lock.unlock()
        assertEquals(listOf("b"), played)
        lock.unlock()
        assertEquals("only once", listOf("b"), played)
    }

    @Test fun playsAtOnceWhenNotLocked() {
        lock(false).whenUnlocked { played += "a" }
        assertEquals(listOf("a"), played)
    }

    @Test fun locksAgainOnlyAfterAWhileAway() {
        val lock = lock(false)
        lock.left(); now += 29_000; lock.returned(true)
        assertFalse(lock.locked)
        now += 60_000; lock.returned(true) // never left again
        assertFalse(lock.locked)
        lock.left(); now += 31_000; lock.returned(true)
        assertTrue(lock.locked)
    }

    @Test fun linkOpenedAfterAWhileAwayIsHeld() {
        val lock = lock(false)
        lock.left(); now += 31_000
        lock.returned(true)
        lock.whenUnlocked { played += "a" }
        lock.returned(true) // the app counts as reopened only now
        assertTrue(lock.locked)
        assertEquals(emptyList<String>(), played)
    }

    @Test fun staysOpenWhenTheLockIsOff() {
        val lock = lock(false)
        lock.left(); now += 90_000; lock.returned(false)
        assertFalse(lock.locked)
    }
}
