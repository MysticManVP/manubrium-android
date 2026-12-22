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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.play
import app.manubrium.android.ui.theme.*

/** What a long press on a card offers. */
@Composable
fun ItemMenuSheet(graph: Graph, item: Item, inContinueWatching: Boolean, onClose: () -> Unit) {
    var step by remember { mutableStateOf("menu") }
    val list by graph.watchlist.ids.collectAsStateWithLifecycle()
    val downloads by graph.downloads.list.collectAsStateWithLifecycle()
    val download = rememberDownloader(graph)
    val tv = LocalMetrics.current.tv
    if (step == "device") return PlayOnSheet(graph, item, onClose)
    if (step == "playlist") return AddToPlaylistSheet(graph, item, onClose)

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
        if (item.playable && item.canDownload != false && !tv && downloads.none { it.itemId == item.id }) row("Download", Icons.Download) { download(listOf(item.id)) }
        SheetRow("Add to playlist", { step = "playlist" }, icon = Icons.Playlist)
        SheetRow("Play on another device", { step = "device" }, icon = Icons.Devices)
        row("More info", Icons.Info) { graph.openItem(item) }
        if (inContinueWatching) row("Remove from this row", Icons.Close) { graph.removeFromResume(item) }
    }
}
