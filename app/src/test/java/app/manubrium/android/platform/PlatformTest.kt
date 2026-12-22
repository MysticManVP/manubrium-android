package app.manubrium.android.platform

import app.manubrium.android.core.Item
import app.manubrium.android.core.UserData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformTest {
    private fun episode(show: String, number: Int, added: String?) =
        Item(id = "$show$number", type = "Episode", name = "Part $number", seriesId = show, seriesName = "Show", parentIndexNumber = 1, indexNumber = number, dateCreated = added)

    @Test fun `only new episodes of followed shows`() {
        val since = 1_704_067_200_000 // 2024-01-01
        val all = listOf(
            episode("a", 1, "2024-01-02T00:00:00.0000000Z"), episode("a", 2, "2024-01-03T00:00:00Z"), episode("a", 3, "2023-12-31T00:00:00Z"),
            episode("b", 1, "2024-01-02T00:00:00Z"), episode("c", 1, null), episode("c", 2, "2024-02-01T00:00:00Z"),
        )
        val new = newEpisodes(all, setOf("a", "c"), since)
        assertEquals(mapOf("a" to listOf("a1", "a2"), "c" to listOf("c2")), new.mapValues { (_, list) -> list.map { it.id } })
        assertEquals("2 new episodes", describeNew(new.getValue("a")))
        assertEquals("S1:E2 · Part 2", describeNew(new.getValue("c")))
    }

    @Test fun `describes a started title`() {
        val item = episode("a", 2, null).copy(runTimeTicks = 1000, userData = UserData(playbackPositionTicks = 250))
        val started = startedOf(item, null)
        assertEquals("Show", started.title)
        assertEquals("S1:E2 · Part 2", started.detail)
        assertEquals(25, started.percent)
        assertTrue(WatchNext.started(started))
        assertFalse(WatchNext.started(started.copy(percent = 1)))
    }
}
