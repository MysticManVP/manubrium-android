package app.manubrium.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SyncPlayTest {
    @Test fun `measures the server's clock`() {
        // the server is 5 s ahead; 100 ms there, 20 ms of work, 100 ms back
        val sample = clockSample(sent = 1000, received = 6100, replied = 6120, back = 1220)
        assertEquals(5000.0, sample.offset, 0.001)
        assertEquals(200, sample.delay)
        // an uneven trip is less exact, so the quickest counts
        assertEquals(5000, offsetOf(listOf(clockSample(0, 5900, 5900, 1000), sample, clockSample(0, 5010, 5010, 400))))
        assertEquals(0, offsetOf(emptyList()))
    }

    @Test fun `knows where the group is`() {
        val command = GroupCommand("Unpause", positionMs = 60_000, at = 10_000, emitted = 0, playlistItemId = null)
        assertEquals(63_500, expected(command, 13_500))
        assertEquals(59_000, expected(command, 9_000))
    }

    @Test fun `corrects a drift gently, or jumps`() {
        assertEquals(1f, correction(0))
        assertEquals(1f, correction(-79))
        assertEquals(1.1f, correction(100))
        assertEquals(0.9f, correction(-100))
        assertEquals(1.2f, correction(2000))
        assertEquals(0.8f, correction(-2500))
        assertNull(correction(2501))
        assertNull(correction(-60_000))
    }
}
