package app.manubrium.android.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.SessionInfo
import app.manubrium.android.core.TICKS_PER_MS
import app.manubrium.android.core.quietly
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.RemoteRoute
import app.manubrium.android.ui.theme.Dim
import app.manubrium.android.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Picks a device to control. What is playing here goes along with it. */
@Composable
fun DevicesSheet(graph: Graph, onClose: () -> Unit) = DeviceList(graph, onClose) { session ->
    val playing = graph.playback.state.value.item
    if (playing != null) {
        val ticks = graph.playback.positionMs() * TICKS_PER_MS
        graph.sendTo(session, listOf(playing.id), ticks) { graph.playback.close() }
    } else {
        graph.remote.select(session.id)
        graph.navigator.to(RemoteRoute)
    }
}

/** Plays [item] on a device of choice, and brings up the controls for it. */
@Composable
fun PlayOnSheet(graph: Graph, item: Item, onClose: () -> Unit) = DeviceList(graph, onClose) { session ->
    graph.sendTo(session, listOf(item.id), item.userData?.playbackPositionTicks ?: 0)
}

private fun Graph.sendTo(session: SessionInfo, ids: List<String>, ticks: Long, onSent: () -> Unit = {}) = scope.launch {
    if (quietly { remote.play(session.id, ids, ticks) } == null) notice("${session.deviceName ?: "The other device"} stopped answering.")
    else {
        onSent()
        remote.select(session.id)
        navigator.to(RemoteRoute)
    }
}

@Composable
private fun DeviceList(graph: Graph, onClose: () -> Unit, onPick: (SessionInfo) -> Unit) = BottomSheet(onClose, "Play on") {
    val sessions by graph.remote.sessions.collectAsStateWithLifecycle()
    val selected by graph.remote.selected.collectAsStateWithLifecycle()
    var looked by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { graph.remote.watch().collect { } }
    LaunchedEffect(Unit) {
        delay(2500)
        looked = true
    }
    if (selected != null) SheetRow("This device", { graph.remote.select(null); onClose() }, icon = Icons.Devices, hint = "Stop controlling ${selected?.deviceName ?: "the other device"}")
    for (s in sessions) SheetRow(
        s.deviceName ?: "Unnamed device", { onClose(); onPick(s) }, icon = Icons.Cast, selected = s.id == selected?.id,
        hint = listOfNotNull(s.client, s.nowPlayingItem?.let { "playing ${titleOf(it)}" }).joinToString(" · "),
    )
    if (sessions.isEmpty()) Text(
        if (looked) "Nothing to control right now. Open Jellyfin or Manubrium on another device that's signed in to this server." else "Looking for devices…",
        Modifier.padding(horizontal = 20.dp, vertical = 12.dp), Dim, style = Type.Body,
    )
}
