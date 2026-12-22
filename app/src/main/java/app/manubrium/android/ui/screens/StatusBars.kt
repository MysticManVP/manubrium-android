package app.manubrium.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.Graph
import app.manubrium.android.core.quietly
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.AppSheet
import app.manubrium.android.ui.nav.RemoteRoute
import app.manubrium.android.ui.theme.*
import kotlinx.coroutines.launch

/** Slim bars above the bottom bar: no connection, the group, what plays here, and the device being controlled. */
@Composable
fun StatusBars(graph: Graph) {
    val online by rememberOnline()
    val together by graph.together.state.collectAsStateWithLifecycle()
    val target by graph.remote.selected.collectAsStateWithLifecycle()
    val playing = graph.playback.state.collectAsStateWithLifecycle().value.item
    val group = together.group
    val session = target
    if (online && group == null && session == null && playing == null) return
    Column(Modifier.background(Bg2).then(if (LocalMetrics.current.compact) Modifier else Modifier.navigationBarsPadding())) {
        if (!online) Text(
            "No connection. Your downloads still work.",
            Modifier.fillMaxWidth().background(WarnSoft).padding(horizontal = 16.dp, vertical = 7.dp).semantics { liveRegion = LiveRegionMode.Polite }, Warn, style = Type.Meta,
        )
        if (group != null) Row(
            Modifier.fillMaxWidth().tap(press = 1f) { graph.navigator.open(AppSheet.Together) }.heightIn(min = 48.dp).padding(horizontal = 16.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
        ) {
            Icon(Icons.Users, null, Modifier.size(20.dp), Accent)
            val people = group.participants.size
            Text("${group.name} · ${if (people == 1) "1 person" else "$people people"}", style = Type.Meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // the player was left without stopping it (sound in the background, or casting)
        if (playing != null) Row(
            Modifier.fillMaxWidth().tap(press = 1f) { graph.navigator.showPlayer() }.heightIn(min = 48.dp).padding(horizontal = 16.dp),
            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
        ) {
            Icon(Icons.Play, null, Modifier.size(20.dp), Accent)
            Text("Back to ${titleOf(playing)}", Modifier.weight(1f), style = Type.Meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconBtn(Icons.Close, "Stop playing", { graph.playback.close() }, tint = Muted)
        }
        if (session != null) {
            LaunchedEffect(session.id) { graph.remote.watch().collect { } }
            val item = session.nowPlayingItem
            val paused = session.playState?.isPaused == true
            Row(
                Modifier.fillMaxWidth().tap(press = 1f) { graph.navigator.to(RemoteRoute) }.heightIn(min = 64.dp).padding(start = 16.dp, end = 8.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                if (item != null) ServerImage(graph.poster(item), Modifier.size(32.dp, 48.dp).clip(Radius.Chip)) else Icon(Icons.Cast, null, Modifier.size(24.dp), Accent)
                Column(Modifier.weight(1f)) {
                    Text(item?.let(::titleOf) ?: "Nothing playing", style = Type.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("On ${session.deviceName ?: "another device"}", color = Dim, style = Type.CardSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (item != null) IconBtn(if (paused) Icons.Play else Icons.Pause, if (paused) "Play" else "Pause", { graph.scope.launch { quietly { graph.remote.playstate(session.id, "PlayPause") } } })
                IconBtn(Icons.Close, "Stop controlling ${session.deviceName ?: "it"}", { graph.remote.select(null) }, tint = Muted)
            }
            val total = item?.runTimeTicks ?: 0
            if (total > 0) GradientBar((session.playState?.positionTicks ?: 0) / total.toFloat(), height = 2.dp)
        }
    }
}
