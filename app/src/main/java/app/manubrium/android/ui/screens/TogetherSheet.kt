package app.manubrium.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.Graph
import app.manubrium.android.core.ServerException
import app.manubrium.android.core.Together
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Start, join or leave a group that watches in sync. */
@Composable
fun TogetherSheet(graph: Graph, onClose: () -> Unit) = BottomSheet(onClose, "Watch together") {
    val state by graph.together.state.collectAsStateWithLifecycle()
    var groups by remember { mutableStateOf<List<Together.Group>?>(null) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun run(action: suspend () -> Unit) {
        error = ""
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "That did not work. Try again."
            }
        }
    }
    val group = state.group
    LaunchedEffect(group == null) {
        while (group == null) {
            try {
                groups = graph.together.groups()
                error = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = if ((e as? ServerException)?.status == 403) "Your account isn't allowed to use SyncPlay. The server's owner can turn it on." else "Could not load the groups."
            }
            delay(5000)
        }
    }
    ErrorLine(error, Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
    if (group != null) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
            Text(group.name, style = Type.Heading)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (name in group.participants) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(28.dp).clip(CircleShape).background(AccentGrad), Alignment.Center) { Text(name.take(1).uppercase(), color = Ink, style = Type.Chip) }
                    Text(name, style = Type.Meta)
                }
            }
            Text("Press Play on anything and it starts for everyone.", color = Dim, style = Type.Meta)
        }
        if (state.away) SheetRow("Return to the video", { run { graph.together.rejoin(); onClose() } }, icon = Icons.Play)
        SheetRow("Leave group", { run { graph.together.leave() } }, icon = Icons.Logout, tint = ErrorText)
    } else {
        val note = when {
            groups == null && error.isEmpty() -> "Looking for groups…"
            groups?.isEmpty() == true -> "No groups yet. Start one, then others on your server can join from here or from Jellyfin's own apps."
            else -> null
        }
        if (note != null) Text(note, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Dim)
        for (g in groups.orEmpty()) SheetRow(g.name, { run { graph.together.join(g.id) } }, icon = Icons.Users, hint = g.participants.joinToString(", "))
        SheetDivider()
        SheetRow("Start a group", { run { graph.together.create() } }, icon = Icons.Plus)
    }
}
