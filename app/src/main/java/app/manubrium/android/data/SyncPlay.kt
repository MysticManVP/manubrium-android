package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.Together
import kotlinx.coroutines.flow.MutableStateFlow

/** STUB */
class SyncPlay(private val graph: Graph) : Together {
    override val state = MutableStateFlow(Together.State())
    override fun start() {}
    override suspend fun groups() = emptyList<Together.Group>()
    override suspend fun create() {}
    override suspend fun join(id: String) {}
    override suspend fun leave() {}
    override suspend fun rejoin() {}
    override fun play(ids: List<String>, index: Int, startTicks: Long) {}
    override fun pause() {}
    override fun unpause() {}
    override fun seek(ms: Long) {}
    override fun next() {}
}
