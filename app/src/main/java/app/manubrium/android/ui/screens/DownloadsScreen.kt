package app.manubrium.android.ui.screens

import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.*
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.play
import app.manubrium.android.ui.theme.*
import app.manubrium.android.ui.theme.Type.tabular
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun DownloadsScreen(graph: Graph) {
    val m = LocalMetrics.current
    val all by graph.downloads.list.collectAsStateWithLifecycle()
    val active = all.filter { it.status != DownloadStatus.Done }
    val done = all.filter { it.status == DownloadStatus.Done }.sortedWith(compareBy({ titleOf(it.item).lowercase() }, { it.item.parentIndexNumber ?: 0 }, { it.item.indexNumber ?: 0 }))
    val used = all.sumOf { it.received }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        val page = Modifier.padding(horizontal = m.side).widthIn(max = 720.dp)
        item("title") {
            Column(page.padding(bottom = 20.dp), Arrangement.spacedBy(14.dp)) {
                ScreenTitle("Downloads", sub = if (all.isEmpty()) null else "${fileSize(used)} on this device")
                if (all.isNotEmpty()) Space(used, remember(used shr 27) { graph.downloads.freeBytes() })
            }
        }
        if (all.isEmpty()) item("empty") { Empty("Nothing downloaded yet. Open a movie or episode and choose Download to watch it without a connection.") }
        if (active.isNotEmpty()) item("active") {
            PanelBox(null, page.padding(bottom = 20.dp)) {
                InProgress(graph, active)
                for (d in active) androidx.compose.runtime.key(d.id) { DownloadRow(graph, d) }
            }
        }
        if (done.isNotEmpty()) item("done") {
            PanelBox("Ready to watch", page) {
                for ((show, list) in done.groupBy { it.item.seriesId ?: it.id }) androidx.compose.runtime.key(show) {
                    if (list.size == 1) DownloadRow(graph, list.first()) else ShowGroup(graph, list)
                }
            }
        }
    }
}

/** How full the device is: these downloads, everything else, and what is left. */
@Composable
private fun Space(used: Long, free: Long) {
    val total = remember { runCatching { Environment.getDataDirectory().totalSpace }.getOrDefault(0) }
    if (total <= 0 || free <= 0) return
    val mine = (used / total.toFloat()).coerceIn(0.01f, 1f)
    val other = ((total - free - used) / total.toFloat()).coerceIn(0f, 1f - mine)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().height(6.dp).clip(Radius.Pill).background(Selected)) {
            Box(Modifier.fillMaxWidth(mine).fillMaxHeight().background(AccentGrad))
            Box(Modifier.fillMaxWidth(other / (1 - mine).coerceAtLeast(0.01f)).fillMaxHeight().background(ControlLine))
        }
        Text("${fileSize(free)} free", color = Dim, style = Type.CardSub)
    }
}

/** The panel's heading, with buttons for all of it when there is more than one. */
@Composable
private fun InProgress(graph: Graph, active: List<Download>) {
    // waiting ones first, or pausing the running one would only start the next
    val running = active.filter { it.status == DownloadStatus.Queued } + active.filter { it.status == DownloadStatus.Downloading }
    val stopped = active.filter { it.status == DownloadStatus.Paused || it.status == DownloadStatus.Error }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Text("In progress", Modifier.weight(1f).padding(vertical = 6.dp).semantics { heading() }, style = Type.PanelTitle)
        if (active.size > 1 && running.isNotEmpty()) AppButton("Pause all", { for (d in running) graph.downloads.pause(d.id) }, small = true)
        if (active.size > 1 && stopped.isNotEmpty()) AppButton("Resume all", { for (d in stopped) graph.downloads.resume(d.id) }, small = true)
    }
}

@Composable
private fun ShowGroup(graph: Graph, list: List<Download>) {
    var open by rememberSaveable { mutableStateOf(false) }
    val first = list.first()
    Row(
        Modifier.fillMaxWidth().tap(press = 1f) { open = !open }.semantics { stateDescription = if (open) "open" else "closed" }.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Art(graph, first)
        Column(Modifier.weight(1f)) {
            Text(titleOf(first.item), style = Type.PanelTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${list.size} episodes · ${fileSize(list.sumOf { it.received })}", color = Dim, style = Type.CardSub)
        }
        Icon(if (open) Icons.Up else Icons.Down, null, Modifier.size(22.dp), Muted)
    }
    if (open) for (d in list) androidx.compose.runtime.key(d.id) { DownloadRow(graph, d) }
}

@Composable
private fun Art(graph: Graph, d: Download) = ServerImage(d.parts["poster"]?.let { Picture(it) } ?: graph.poster(d.item), Modifier.size(54.dp, 81.dp).clip(Radius.Field), titleOf(d.item).take(1))

private fun words(d: Download): String = when (d.status) {
    DownloadStatus.Queued -> "Waiting its turn"
    DownloadStatus.Waiting -> d.error ?: "Waiting for you to sign in"
    DownloadStatus.Paused -> "Paused"
    DownloadStatus.Downloading -> if (d.quality == null) "${d.percent}% of ${fileSize(d.size)}"
    else "Converting · ${d.percent}%" + if (d.size > 0) " of ${sizeOf(d)}" else ""
    DownloadStatus.Error -> d.error ?: "That did not work."
    DownloadStatus.Done -> if (d.played) "Watched" else ""
}

/** A converted copy's size is only a guess until all of it is here. */
private fun sizeOf(d: Download) = when {
    d.quality != null && d.status == DownloadStatus.Done -> fileSize(d.received)
    d.quality != null && d.size > 0 -> "about ${fileSize(d.size)}"
    else -> fileSize(if (d.size > 0) d.size else d.received)
}

@Composable
private fun DownloadRow(graph: Graph, d: Download) {
    val item = d.item
    val done = d.status == DownloadStatus.Done
    val ticks = graph.downloads.resumeTicks(d)
    var sure by remember { mutableStateOf(false) }
    LaunchedEffect(sure) {
        delay(4000)
        sure = false
    }
    val facts = listOf(subtitleOf(item), runtime(item.runTimeTicks), d.quality?.name.orEmpty(), sizeOf(d)).filter { it.isNotEmpty() }.joinToString(" · ")
    Column(
        // swiping only brings the question up; it never deletes by itself
        Modifier.fillMaxWidth().pointerInput(d.id) { detectHorizontalDragGestures { _, by -> if (by < -12) sure = true else if (by > 12) sure = false } }.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).tap(press = 1f, label = "More info") { graph.openItem(item) }, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Art(graph, d)
                Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                    Text(titleOf(item), style = Type.PanelTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(facts, color = Dim, style = Type.CardSub, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (!done) GradientBar(d.percent / 100f, Modifier.padding(vertical = 3.dp).semantics { contentDescription = "${d.percent} percent downloaded" }, 5.dp)
                    words(d).takeIf { it.isNotEmpty() }?.let { Text(it, color = if (d.status == DownloadStatus.Error) ErrorText else Dim, style = Type.CardSub.tabular()) }
                }
            }
            if (!sure) when (d.status) {
                DownloadStatus.Done -> IconBtn(Icons.Play, "${if (ticks > 0) "Resume" else "Play"} ${item.name}", { graph.play(PlayRequest(d.itemId, ticks)) }, tint = Ink, background = androidx.compose.ui.graphics.Color.White)
                DownloadStatus.Queued, DownloadStatus.Downloading -> IconBtn(Icons.Pause, "Pause download", { graph.downloads.pause(d.id) })
                else -> AppButton(if (d.status == DownloadStatus.Error) "Try again" else "Resume", { graph.downloads.resume(d.id) }, small = true)
            }
            if (sure) AppButton("Delete?", { graph.scope.launch { quietly { graph.downloads.remove(d.id) } } }, kind = ButtonKind.Danger, small = true)
            else IconBtn(Icons.Close, "Delete the download of ${item.name}", { sure = true }, tint = Muted)
        }
    }
}
