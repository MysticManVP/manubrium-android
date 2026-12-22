package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.Watchlist
import kotlinx.coroutines.flow.MutableStateFlow

/** STUB */
class ServerWatchlist(private val graph: Graph) : Watchlist {
    override val ids = MutableStateFlow<List<String>>(emptyList())
    override suspend fun load() {}
    override suspend fun set(id: String, on: Boolean) {
        ids.value = ids.value.filter { it != id }.let { if (on) listOf(id) + it else it }
    }
}
