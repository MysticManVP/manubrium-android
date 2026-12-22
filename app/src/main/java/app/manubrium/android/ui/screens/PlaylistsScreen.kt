package app.manubrium.android.ui.screens

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.JellyfinApi
import app.manubrium.android.core.NamedId
import app.manubrium.android.core.ServerException
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.PlaylistRoute
import app.manubrium.android.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

// ---------- what the server does with playlists ----------

private suspend fun JellyfinApi.playlists(): List<Item> =
    items(mapOf("includeItemTypes" to "Playlist", "recursive" to true, "sortBy" to "SortName", "fields" to "CanDelete,ChildCount")).items.filter { it.mediaType != "Audio" }

private suspend fun JellyfinApi.createPlaylist(name: String, ids: List<String>): String = post<NamedId>("/Playlists", buildJsonObject {
    put("Name", name)
    putJsonArray("Ids") { ids.forEach { add(JsonPrimitive(it)) } }
    put("UserId", account?.userId)
    put("MediaType", "Video") // an empty one would become a music playlist without it
    put("IsPublic", false)
}).id.orEmpty()

internal suspend fun JellyfinApi.changePlaylist(method: String, path: String, query: Map<String, Any?> = emptyMap(), body: kotlinx.serialization.json.JsonElement? = null) {
    call(method, "/Playlists/$path", query, body)
}

/** Runs a change to a playlist and says so if it fails. */
internal fun Graph.playlistChange(done: String? = null, change: suspend () -> Unit) = scope.launch {
    try {
        change()
        savedHere.tryEmit(Unit)
        if (done != null) notice(done)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        notice(if ((e as? ServerException)?.status == 403) "Your account may not change that playlist." else "That change was not saved. Check your connection.")
    }
}

// ---------- screens ----------

@Composable
fun PlaylistsScreen(graph: Graph) {
    val m = LocalMetrics.current
    val lists = cached(graph, "playlists") { graph.api.playlists() }
    var naming by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = columnsFor(maxWidth - m.side * 2, gridMin(), m.gapX)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding()) {
            item("title") {
                ScreenTitle("Playlists", Modifier.padding(horizontal = m.side).padding(bottom = 16.dp), onBack = { graph.navigator.back() }) {
                    AppButton("New playlist", { naming = true }, Modifier.firstFocus(), icon = Icons.Plus, small = true)
                }
            }
            val items = lists.value
            when {
                items == null && lists.error != null -> item("failed") { Problem { lists.retry() } }
                items == null -> item("wait") { Waiting { RowSkeleton() } }
                items.isEmpty() -> item("empty") { Empty("No playlists yet. Make one here, or choose Add to playlist on any title.") }
                else -> gridOf(graph, items, columns, m, "playlists")
            }
        }
    }
    if (naming) AskText("New playlist", "Create", { naming = false }, placeholder = "Name") { name ->
        graph.playlistChange { graph.navigator.to(PlaylistRoute(graph.api.createPlaylist(name, emptyList()))) }
    }
}

@Composable
fun AddToPlaylistSheet(graph: Graph, item: Item, onClose: () -> Unit) {
    val lists = cached(graph, "playlists", live = false) { graph.api.playlists() }
    var naming by remember { mutableStateOf(false) }
    if (naming) return AskText("New playlist", "Create", onClose, placeholder = "Name") { name ->
        graph.playlistChange("Added to $name.") { graph.api.createPlaylist(name, listOf(item.id)) }
    }
    BottomSheet(onClose, "Add to playlist") {
        SheetRow("New playlist", { naming = true }, icon = Icons.Plus)
        for (list in lists.value.orEmpty()) SheetRow(list.name, {
            onClose()
            graph.playlistChange("Added to ${list.name}.") { graph.api.changePlaylist("POST", "${list.id}/Items", mapOf("ids" to item.id, "userId" to graph.api.account?.userId)) }
        }, icon = Icons.Playlist, hint = list.childCount?.let { if (it == 1) "1 title" else "$it titles" })
        if (lists.value == null) Text(if (lists.error != null) "Could not load your playlists." else "Loading…", Modifier.padding(horizontal = 20.dp, vertical = 12.dp), Dim)
    }
}
