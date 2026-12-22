package app.manubrium.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.ItemsPage
import app.manubrium.android.core.JellyfinApi
import app.manubrium.android.core.runtime
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.playAll
import app.manubrium.android.ui.theme.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Composable
fun PlaylistScreen(graph: Graph, id: String) {
    val m = LocalMetrics.current
    val list = cached(graph, "item:$id") { graph.api.item(id) }
    val entries = cached(graph, "playlist:$id") {
        graph.api.get<ItemsPage>("/Playlists/$id/Items", mapOf("userId" to graph.api.account?.userId, "fields" to JellyfinApi.FIELDS)).items
    }
    var chosen by remember { mutableStateOf<Int?>(null) }
    var asking by remember { mutableStateOf<String?>(null) }
    val items = entries.value
    val name = list.value?.name ?: graph.cache.peek<Item>("card:$id")?.name ?: ""
    val ids = items.orEmpty().filter { it.playable }.map { it.id }

    fun show(changed: List<Item>) {
        graph.cache.put("playlist:$id", changed)
        entries.value = changed
    }
    fun move(from: Int, to: Int) {
        val now = entries.value ?: return
        val entry = now.getOrNull(from)?.playlistItemId ?: return
        if (to !in now.indices) return
        show(now.toMutableList().apply { add(to, removeAt(from)) })
        // fetched again either way, so what shows is what the server has
        graph.playlistChange { graph.api.changePlaylist("POST", "$id/Items/$entry/Move/$to") }.invokeOnCompletion { entries.retry() }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding()) {
        item("title") {
            Column(Modifier.padding(horizontal = m.side).padding(bottom = 12.dp), Arrangement.spacedBy(12.dp)) {
                val total = items?.let { if (it.size == 1) "1 title" else "${it.size} titles" }
                val length = runtime(items?.sumOf { it.runTimeTicks ?: 0 })
                ScreenTitle(name, sub = listOfNotNull(total, length.ifEmpty { null }).joinToString(" · "), onBack = { graph.navigator.back() }) {
                    IconBtn(Icons.More, "More actions", { asking = "menu" })
                }
                if (ids.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AppButton("Play all", { graph.playAll(ids) }, Modifier.firstFocus(), ButtonKind.Primary, Icons.Play)
                    AppButton("Shuffle", { graph.playAll(ids.shuffled()) }, icon = Icons.Shuffle)
                }
            }
        }
        when {
            items == null && entries.error != null -> item("failed") { Problem { entries.retry() } }
            items?.isEmpty() == true -> item("empty") { Empty("Nothing here yet. Choose Add to playlist on any title.") }
            items != null -> itemsIndexed(items, { i, it -> "${it.playlistItemId ?: it.id}:${items.take(i).count { o -> o.playlistItemId == it.playlistItemId && o.id == it.id }}" }) { i, item ->
                Row(Modifier.animateItem().padding(horizontal = m.side - 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).tap(press = 1f, label = "Play from here", onLong = { chosen = i }, longLabel = "More actions") { graph.playAll(ids, ids.indexOf(item.id).coerceAtLeast(0)) }
                            .semantics(mergeDescendants = true) { contentDescription = spoken(item) }.padding(8.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        ServerImage(graph.poster(item), Modifier.size(48.dp, 72.dp).clip(Radius.Field), titleOf(item).take(1))
                        Column(Modifier.weight(1f)) {
                            Text(titleOf(item), style = Type.PanelTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(subtitleOf(item), runtime(item.runTimeTicks)).filter { it.isNotEmpty() }.joinToString(" · "), color = Dim, style = Type.CardSub, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    IconBtn(Icons.More, "More actions for ${item.name}", { chosen = i }, tint = Muted)
                }
            }
        }
    }

    chosen?.let { i ->
        val item = items?.getOrNull(i) ?: return@let
        val close = { chosen = null }
        BottomSheet(close, titleOf(item)) {
            SheetRow("More info", { close(); graph.openItem(item) }, icon = Icons.Info)
            if (i > 0) SheetRow("Move up", { close(); move(i, i - 1) }, icon = Icons.Up)
            if (i > 1) SheetRow("Move to the top", { close(); move(i, 0) }, icon = Icons.Up)
            if (i < items.lastIndex) SheetRow("Move down", { close(); move(i, i + 1) }, icon = Icons.Down)
            SheetRow("Remove from this playlist", {
                close()
                show(items - item)
                graph.playlistChange { graph.api.changePlaylist("DELETE", "$id/Items", mapOf("entryIds" to item.playlistItemId)) }.invokeOnCompletion { entries.retry() }
            }, icon = Icons.Close, tint = ErrorText)
        }
    }
    when (asking) {
        "menu" -> BottomSheet({ asking = null }, name) {
            SheetRow("Rename", { asking = "name" }, icon = Icons.Settings)
            if (list.value?.canDelete != false) SheetRow("Delete playlist", { asking = "delete" }, icon = Icons.Trash, tint = ErrorText)
        }
        "name" -> AskText("Rename playlist", "Save", { asking = null }, name) { new ->
            graph.playlistChange {
                graph.api.changePlaylist("POST", id, body = buildJsonObject { put("Name", new) })
                graph.cache.touch(id)
            }
        }
        "delete" -> Confirm("Delete this playlist?", "The titles in it stay in your library.", "Delete", { asking = null }) {
            // the same call deletes media files, so make sure of what this is
            if (list.value?.type == "Playlist") graph.playlistChange {
                graph.api.call("DELETE", "/Items/$id")
                graph.navigator.back()
            }
        }
    }
}
