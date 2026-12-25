package app.manubrium.android.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.Graph
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.AppSheet
import app.manubrium.android.ui.nav.PlaylistsRoute
import app.manubrium.android.ui.nav.RequestsRoute
import app.manubrium.android.ui.nav.SettingsRoute
import app.manubrium.android.ui.nav.StatsRoute
import app.manubrium.android.ui.theme.ErrorText
import app.manubrium.android.ui.theme.LocalMetrics
import kotlinx.coroutines.launch

@Composable
fun AccountsSheet(graph: Graph, onAddAccount: () -> Unit, onClose: () -> Unit) = BottomSheet(onClose, "Accounts") {
    val all by graph.accounts.all.collectAsStateWithLifecycle()
    val active by graph.accounts.active.collectAsStateWithLifecycle()
    val can by graph.requests.allowed.collectAsStateWithLifecycle()
    fun then(action: () -> Unit) = { onClose(); action() }
    for (a in all) SheetRow(
        a.userName, then { if (a.key != active?.key) graph.switchAccount(a.key) },
        hint = a.serverName, selected = a.key == active?.key, leading = { Avatar(graph, a, 40.dp) },
    )
    SheetRow("Add account", then(onAddAccount), icon = Icons.Plus)
    SheetDivider()
    // a phone held sideways has no room for the Add tab
    val m = LocalMetrics.current
    if (can.any && m.short && !m.compact) SheetRow("Add ${can.what}", then { graph.navigator.tab(RequestsRoute()) }, icon = Icons.Plus)
    SheetRow("Playlists", then { graph.navigator.to(PlaylistsRoute) }, icon = Icons.Playlist)
    SheetRow("Watch stats", then { graph.navigator.to(StatsRoute) }, icon = Icons.Chart)
    SheetRow("Remote control", then { graph.navigator.open(AppSheet.Devices) }, icon = Icons.Devices)
    SheetRow("Settings", then { graph.navigator.to(SettingsRoute) }, icon = Icons.Settings)
    active?.let { a ->
        SheetDivider()
        SheetRow("Sign out of ${a.userName}", then {
            graph.playback.close()
            graph.scope.launch { graph.api.signOut(a) }
        }, icon = Icons.Logout, tint = ErrorText)
    }
}

private fun Graph.switchAccount(key: String) {
    playback.close() // it belongs to the account being left
    remote.select(null)
    accounts.switchTo(key)
}
