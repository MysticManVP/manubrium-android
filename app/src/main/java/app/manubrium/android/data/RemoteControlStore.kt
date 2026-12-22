package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.RemoteControls
import app.manubrium.android.core.SessionInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** STUB */
class RemoteControlStore(private val graph: Graph) : RemoteControls {
    override val sessions = MutableStateFlow<List<SessionInfo>>(emptyList())
    override val selected = MutableStateFlow<SessionInfo?>(null)
    override fun watch(): Flow<List<SessionInfo>> = sessions
    override fun select(sessionId: String?) {}
    override suspend fun play(sessionId: String, itemIds: List<String>, startTicks: Long, command: String) {}
    override suspend fun playstate(sessionId: String, command: String, seekTicks: Long?) {}
    override suspend fun command(sessionId: String, name: String, arguments: Map<String, String>) {}
}
