package app.manubrium.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.TICKS_PER_SECOND
import app.manubrium.android.core.quietly
import app.manubrium.android.core.runtime
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.theme.*
import app.manubrium.android.ui.theme.Type.tabular
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

enum class Period(val label: String) { Week("Week"), Month("Month"), Year("Year"), All("All time") }

/** One title that was finished, and when it was last watched. */
class Watched(val item: Item, val day: LocalDate)

/** A bar of the chart. [name] says it in full, [short] goes under it. */
class Bar(val name: String, val short: String, val ticks: Long, val now: Boolean)

class Stats(val ticks: Long, val movies: Int, val episodes: Int, val streak: Int, val bars: List<Bar>, val shows: List<Pair<Item, Long>>, val genres: List<Pair<String, Long>>)

/** Adds up [all] for a period ending today. [genresOf]: episodes have none of their own, so their show's are used. */
fun statsOf(all: List<Watched>, period: Period, today: LocalDate, genresOf: (Item) -> List<String>): Stats {
    val from = when (period) {
        Period.Week -> today.minusDays(6)
        Period.Month -> today.minusDays(29)
        Period.Year -> today.withDayOfMonth(1).minusMonths(11)
        Period.All -> LocalDate.MIN
    }
    val some = all.filter { it.day >= from && it.day <= today }
    fun List<Watched>.ticks() = sumOf { it.item.runTimeTicks ?: 0 }

    val days = all.mapTo(HashSet()) { it.day }
    var streak = 0
    var day = if (today in days) today else today.minusDays(1) // today isn't over yet
    while (day in days) {
        streak++
        day = day.minusDays(1)
    }

    val byDay = some.groupBy { it.day }
    val bars = when (period) {
        Period.Week, Period.Month -> generateSequence(from) { it.plusDays(1) }.takeWhile { it <= today }.map { d ->
            Bar(d.format(DateTimeFormatter.ofPattern("EEE, MMM d")), if (period == Period.Week) d.format(DateTimeFormatter.ofPattern("EEE")) else "${d.dayOfMonth}", byDay[d].orEmpty().ticks(), d == today)
        }.toList()
        Period.Year -> (0L..11L).map { n ->
            val month = from.plusMonths(n)
            Bar(month.format(DateTimeFormatter.ofPattern("MMMM yyyy")), month.format(DateTimeFormatter.ofPattern("MMMMM")), some.filter { it.day.withDayOfMonth(1) == month }.ticks(), n == 11L)
        }
        Period.All -> some.minOfOrNull { it.day.year }?.let { first -> (first..today.year).map { y -> Bar("$y", "$y", some.filter { it.day.year == y }.ticks(), y == today.year) } }.orEmpty()
    }
    val shows = some.filter { it.item.type == "Episode" && it.item.seriesId != null }.groupBy { it.item.seriesId }.values
        .map { it.first().item to it.ticks() }.sortedByDescending { it.second }.take(5)
    val genres = HashMap<String, Long>()
    for (w in some) for (g in genresOf(w.item)) genres.merge(g, w.item.runTimeTicks ?: 0, Long::plus)
    return Stats(some.ticks(), some.count { it.item.type == "Movie" }, some.count { it.item.type == "Episode" }, streak, bars, shows, genres.entries.map { it.key to it.value }.filter { it.second > 0 }.sortedByDescending { it.second }.take(6))
}

private class History(val watched: List<Watched>, val genres: Map<String, List<String>>)

private suspend fun Graph.history(): History {
    val out = mutableListOf<Watched>()
    var start = 0
    while (start < 5000) {
        val page = api.items(mapOf("filters" to "IsPlayed", "recursive" to true, "includeItemTypes" to "Movie,Episode", "sortBy" to "DatePlayed", "sortOrder" to "Descending", "startIndex" to start, "limit" to 500, "fields" to "Genres", "imageTypeLimit" to 1))
        for (i in page.items) {
            val day = i.userData?.lastPlayedDate?.let { runCatching { OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate() }.getOrNull() } ?: continue
            out += Watched(i, day)
        }
        start += page.items.size
        if (page.items.isEmpty() || start >= page.totalRecordCount) break
    }
    val shows = out.filter { it.item.genres.isEmpty() }.mapNotNull { it.item.seriesId }.distinct().chunked(100)
        .flatMap { ids -> quietly { api.items(mapOf("ids" to ids, "fields" to "Genres")).items }.orEmpty() }.associate { it.id to it.genres }
    return History(out, shows)
}

@Composable
fun StatsScreen(graph: Graph) {
    val m = LocalMetrics.current
    val history = cached(graph, "stats", 60_000) { graph.history() }
    var period by rememberSaveable { mutableStateOf(Period.Week) }
    val known = history.value
    val stats = remember(known, period) { known?.let { h -> statsOf(h.watched, period, LocalDate.now()) { it.genres.ifEmpty { h.genres[it.seriesId].orEmpty() } } } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding()) {
        val page = Modifier.padding(horizontal = m.side).padding(bottom = 24.dp).widthIn(max = 900.dp)
        item("title") {
            Column(page, Arrangement.spacedBy(16.dp)) {
                ScreenTitle("Watch stats", onBack = { graph.navigator.back() })
                Segmented(Period.entries.map { it to it.label }, period, { period = it }, Modifier.horizontalScroll(rememberScrollState()))
            }
        }
        when {
            stats == null && history.error != null -> item("failed") { Problem { history.retry() } }
            stats == null -> item("wait") { Waiting { Box(page.fillMaxWidth().height(180.dp).shimmer(Radius.Panel)) } }
            stats.ticks == 0L -> item("empty") { Empty("Nothing watched in this time.") }
            else -> {
                item("tiles") {
                    val tiles = listOf(runtime(stats.ticks) to "Time watched", "${stats.movies}" to "Movies", "${stats.episodes}" to "Episodes", "${stats.streak}" to "Days in a row")
                    Column(page, Arrangement.spacedBy(12.dp)) {
                        for (row in tiles.chunked(if (m.compact) 2 else 4)) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            for ((number, label) in row) Column(Modifier.weight(1f).clip(Radius.Panel).background(Panel).padding(16.dp).semantics(mergeDescendants = true) {}) {
                                Text(number, style = Type.Screen.tabular(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(label, color = Dim, style = Type.Meta)
                            }
                        }
                    }
                }
                item("chart") { PanelBox(if (period == Period.Week || period == Period.Month) "Hours per day" else if (period == Period.Year) "Hours per month" else "Hours per year", page) { Chart(stats.bars) } }
                if (stats.shows.isNotEmpty()) item("shows") {
                    Column {
                        ScrollRow("Most watched shows", stats.shows, { it.first.id }) { (episode, ticks) ->
                            val show = Item(id = episode.seriesId.orEmpty(), name = episode.seriesName.orEmpty(), type = "Series", imageTags = episode.seriesPrimaryImageTag?.let { mapOf("Primary" to it) }.orEmpty(), imageBlurHashes = episode.imageBlurHashes)
                            Column(Modifier.width(m.posterWidth)) {
                                PosterCard(graph, show, rowKey = "stats")
                                Text(runtime(ticks), color = AccentText, style = Type.CardSub.tabular())
                            }
                        }
                    }
                }
                if (stats.genres.isNotEmpty()) item("genres") {
                    PanelBox("Genres", page.padding(top = 16.dp)) {
                        for ((genre, ticks) in stats.genres) Row(Modifier.padding(horizontal = 16.dp, vertical = 7.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                            Text(genre, Modifier.width(110.dp), style = Type.Meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Box(Modifier.weight(1f)) { Box(Modifier.fillMaxWidth((ticks / stats.genres.first().second.toFloat()).coerceAtLeast(0.02f)).height(10.dp).clip(RoundedCornerShape(4.dp)).background(Accent)) }
                            Text("${(ticks * 100.0 / stats.ticks).roundToInt()}%", Modifier.width(44.dp), Muted, style = Type.Meta.tabular(), textAlign = TextAlign.End)
                        }
                    }
                }
                item("note") { Text("Counted from what your server says you've watched. Watching something again counts once.", page, Dim, style = Type.CardSub) }
            }
        }
    }
}

@Composable
private fun Chart(bars: List<Bar>) {
    var picked by remember(bars) { mutableIntStateOf(-1) }
    val hour = 3600 * TICKS_PER_SECOND
    val most = bars.maxOf { it.ticks }.toDouble() / hour
    // the top line is a round number of hours that divides into thirds
    val top = listOf(3, 6, 9, 12, 15, 24, 30, 60, 90, 150, 300, 600, 900, 1500, 3000).firstOrNull { it >= most } ?: (most / 3).roundToInt().plus(1) * 3
    val busiest = bars.maxBy { it.ticks }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        val now = bars.getOrNull(picked)
        Text(if (now != null) "${now.name} · ${runtime(now.ticks).ifEmpty { "nothing" }}" else "Most on ${busiest.name}: ${runtime(busiest.ticks)}", color = if (now != null) TextMain else Dim, style = Type.Meta.tabular())
        Row(Modifier.semantics { contentDescription = "Chart. Most on ${busiest.name}, ${runtime(busiest.ticks)}." }) {
            Column(Modifier.width(30.dp).height(160.dp).clearAndSetSemantics {}, Arrangement.SpaceBetween) { for (n in listOf(top, top * 2 / 3, top / 3, 0)) Text(if (n == 0) "" else "${n}h", color = Dim, style = Type.Chip.copy(lineHeight = 12.sp)) }
            Row(Modifier.weight(1f).height(160.dp).drawBehind { for (n in 0..3) drawLine(Border, Offset(0f, size.height * n / 3), Offset(size.width, size.height * n / 3), 1.dp.toPx()) }, Arrangement.spacedBy(if (bars.size > 14) 2.dp else 8.dp)) {
                bars.forEachIndexed { i, b ->
                    Box(Modifier.weight(1f).fillMaxHeight().tap(RoundedCornerShape(4.dp), press = 1f) { picked = if (picked == i) -1 else i }.semantics { contentDescription = "${b.name}, ${runtime(b.ticks).ifEmpty { "nothing" }}" }, Alignment.BottomCenter) {
                        val part = (b.ticks / (top.toFloat() * hour)).coerceIn(0f, 1f)
                        if (part > 0) Box(Modifier.widthIn(max = 40.dp).fillMaxWidth().fillMaxHeight(part.coerceAtLeast(0.015f)).clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(if (b.now) Color.White else if (picked == i) AccentText else Accent))
                    }
                }
            }
        }
        Row(Modifier.padding(start = 30.dp).clearAndSetSemantics {}, Arrangement.spacedBy(if (bars.size > 14) 2.dp else 8.dp)) {
            // a month has no room for every number
            val every = if (bars.size > 14) 7 else 1
            bars.forEachIndexed { i, b -> Text(if ((bars.lastIndex - i) % every == 0) b.short else "", Modifier.weight(1f), if (b.now) TextMain else Dim, style = Type.Chip, textAlign = TextAlign.Center, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible) }
        }
    }
}
