package app.manubrium.android.ui

import app.manubrium.android.core.Item
import app.manubrium.android.ui.components.Blurhash
import app.manubrium.android.ui.screens.Period
import app.manubrium.android.ui.screens.Watched
import app.manubrium.android.ui.screens.statsOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class StatsTest {
    private val today = LocalDate.of(2026, 12, 21)
    private fun episode(show: String, ago: Long) = Watched(Item(id = "$show$ago", type = "Episode", seriesId = show, runTimeTicks = 100), today.minusDays(ago))

    @Test fun addsUpAPeriod() {
        val all = listOf(episode("a", 1), episode("a", 2), episode("b", 3), episode("b", 40), Watched(Item(id = "m", type = "Movie", runTimeTicks = 50, genres = listOf("Drama")), today.minusDays(2)))
        val week = statsOf(all, Period.Week, today) { it.genres.ifEmpty { listOf("Comedy") } }
        assertEquals(350L, week.ticks)
        assertEquals(1, week.movies)
        assertEquals(3, week.episodes)
        assertEquals("a day not over yet doesn't end the row", 3, week.streak)
        assertEquals(7, week.bars.size)
        assertEquals("a", week.shows.first().first.seriesId)
        assertEquals("Comedy" to 300L, week.genres.first())
        assertEquals(450L, statsOf(all, Period.All, today) { emptyList() }.ticks)
        assertEquals(12, statsOf(all, Period.Year, today) { emptyList() }.bars.size)
    }

    @Test fun blurhash() {
        val pixels = Blurhash.pixels("LEHV6nWB2yk8pyo0adR*.7kCMdnj", 4, 4)!!
        assertEquals(16, pixels.size)
        assertEquals(0xFF, pixels[0] ushr 24)
        assertNull(Blurhash.pixels("nonsense", 4, 4))
    }
}
