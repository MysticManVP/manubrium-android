package app.manubrium.android.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.Download
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.play
import app.manubrium.android.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What a long press on a card offers. */
@Composable
fun ItemMenuSheet(graph: Graph, item: Item, inContinueWatching: Boolean, onClose: () -> Unit) {
    var step by remember { mutableStateOf("menu") }
    val list by graph.watchlist.ids.collectAsStateWithLifecycle()
    val downloads by graph.downloads.list.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var seasons by remember { mutableStateOf<List<Item>?>(null) }
    var picked by remember { mutableStateOf<Pair<String, List<Item>>?>(null) }
    val tv = LocalMetrics.current.tv
    if (step == "device") return PlayOnSheet(graph, item, onClose)
    if (step == "playlist") return AddToPlaylistSheet(graph, item, onClose)
    seasons?.let { return SeasonsSheet(graph, item, it, onClose) }
    picked?.let { (title, items) -> return DownloadSheet(graph, title, items, onClose = onClose) }

    /** The menu stays up while what the next one needs is fetched. */
    fun fetch(then: suspend () -> Unit) {
        if (loading) return
        loading = true
        scope.launch {
            try {
                then()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                graph.notice("Could not load that. Check your connection and try again.")
                onClose()
            }
        }
    }

    BottomSheet(onClose) {
        Row(Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            ServerImage(graph.poster(item), Modifier.size(48.dp, 72.dp).clip(Radius.Field))
            Column {
                Text(titleOf(item), Modifier.semantics { heading() }, style = Type.Heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitleOf(item), color = Dim, style = Type.CardSub, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        @Composable
        fun row(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier, action: () -> Unit) =
            SheetRow(text, { onClose(); action() }, modifier, icon = icon)

        val data = item.userData
        val begun = (data?.playbackPositionTicks ?: 0) > 0
        val watched = data?.played == true
        val favorite = data?.isFavorite == true
        val listed = item.id in list
        if (item.playable) row(if (begun) "Resume" else "Play", Icons.Play, Modifier.firstFocus()) { graph.play(item) }
        if (item.playable && begun) row("From start", Icons.Replay) { graph.play(item, fromStart = true) }
        if (item.playable || item.type in listOf("Series", "Season")) row(if (watched) "Mark unwatched" else "Mark watched", Icons.Check) { graph.markPlayed(item, !watched) }
        if (item.listable) row(if (listed) "Remove from watchlist" else "Add to watchlist", Icons.Bookmark) { graph.listTitle(item, !listed) }
        row(if (favorite) "Remove from favorites" else "Favorite", Icons.Heart) { graph.markFavorite(item, !favorite) }
        // cards don't know whether downloads are allowed; if not, the reason is shown
        // shows and seasons always say no here; their episodes are what counts
        if (!tv) when {
            item.playable && item.canDownload != false && downloads.none { it.itemId == item.id } ->
                SheetRow("Download", { picked = downloadTitle(item) to listOf(item) }, icon = Icons.Download)
            item.type == "Series" -> SheetRow("Download", { fetch { seasons = graph.api.seasons(item.id).items } }, icon = Icons.Download)
            item.type == "Season" && item.seriesId != null -> SheetRow("Download", {
                fetch {
                    val missing = missingOf(graph.api.episodes(item.seriesId, item.id).items, downloads)
                    if (missing.isNotEmpty()) picked = downloadTitle(item) to missing
                    else {
                        graph.notice("There is nothing left to download in this season.")
                        onClose()
                    }
                }
            }, icon = Icons.Download)
        }
        SheetRow("Add to playlist", { step = "playlist" }, icon = Icons.Playlist)
        SheetRow("Play on another device", { step = "device" }, icon = Icons.Devices)
        row("More info", Icons.Info) { graph.openItem(item) }
        if (inContinueWatching) row("Remove from this row", Icons.Close) { graph.removeFromResume(item) }
    }
}

/** What the download menu is headed with. */
internal fun downloadTitle(item: Item) = when (item.type) {
    "Episode" -> subtitleOf(item)
    "Season" -> listOfNotNull(item.seriesName, item.name).joinToString(" · ")
    else -> item.name
}

/** The episodes that are on the server, allowed, and not here yet. */
internal fun missingOf(episodes: List<Item>, downloads: List<Download>) =
    episodes.filter { e -> e.locationType != "Virtual" && e.canDownload != false && downloads.none { it.itemId == e.id } }
