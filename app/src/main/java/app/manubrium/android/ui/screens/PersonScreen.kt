package app.manubrium.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.Person
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.theme.*
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Everything in your libraries with this actor, director or writer. */
@Composable
fun PersonScreen(graph: Graph, id: String) {
    val m = LocalMetrics.current
    val person = cached(graph, "item:$id", 600_000, live = false) { graph.api.item(id) }
    val titles = cached(graph, "person:$id") {
        graph.api.items(mapOf("personIds" to id, "recursive" to true, "includeItemTypes" to "Movie,Series", "sortBy" to "PremiereDate,SortName", "sortOrder" to "Descending")).items
    }
    val p = person.value
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = columnsFor(maxWidth - m.side * 2, gridMin(), m.gapX)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(if (m.compact) 56.dp else 72.dp)) {
            item("head") {
                val photo: @Composable () -> Unit = { PersonPhoto(graph, Person(id, p?.name.orEmpty(), primaryImageTag = p?.imageTags?.get("Primary"), imageBlurHashes = p?.imageBlurHashes.orEmpty()), if (m.compact) 120.dp else 170.dp) }
                val text: @Composable () -> Unit = {
                    val align = if (m.compact) TextAlign.Center else TextAlign.Start
                    Text(p?.name.orEmpty(), Modifier.semantics { heading() }, style = if (m.wide) Type.ScreenLarge else Type.Screen, textAlign = align)
                    val life = remember(p) { p?.let(::lifeOf).orEmpty() }
                    if (life.isNotEmpty()) Text(life, color = Dim, style = Type.Meta, textAlign = align)
                    if (!p?.overview.isNullOrBlank()) Overview(p.overview)
                }
                if (m.compact) Column(Modifier.fillMaxWidth().padding(horizontal = m.side).padding(bottom = 28.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                    photo()
                    text()
                } else Row(Modifier.padding(horizontal = m.side).padding(bottom = 32.dp), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
                    photo()
                    Column(Modifier.widthIn(max = 720.dp), Arrangement.spacedBy(10.dp)) { text() }
                }
            }
            val all = titles.value
            when {
                all == null && titles.error != null -> item("failed") { Problem { titles.retry(); person.retry() } }
                all == null -> item("wait") { Waiting { RowSkeleton() } }
                all.isEmpty() -> item("empty") { Empty("Nothing else in your libraries.") }
                else -> for ((title, type) in listOf("Movies" to "Movie", "Shows" to "Series")) {
                    val some = all.filter { it.type == type }
                    if (some.isEmpty()) continue
                    item(title) { RowTitle(title, Modifier.padding(horizontal = m.side).padding(bottom = 12.dp)) }
                    gridOf(graph, some, columns, m, "person:$id:$type")
                }
            }
        }
        if (!m.tv) BackButton({ graph.navigator.back() }, Modifier.padding(pagePadding(8.dp)).padding(start = 8.dp))
    }
}

/** "Born March 3, 1970 in Leeds · Died …" */
internal fun lifeOf(p: Item): String {
    fun day(text: String?) = text?.let { runCatching { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).format(OffsetDateTime.parse(it)) }.getOrNull() }
    val born = day(p.premiereDate)?.let { "Born $it" + (p.productionLocations.firstOrNull()?.ifBlank { null }?.let { place -> " in $place" } ?: "") }
    return listOfNotNull(born, day(p.endDate)?.let { "Died $it" }).joinToString(" · ")
}
