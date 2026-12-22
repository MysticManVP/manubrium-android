package app.manubrium.android.data

import app.manubrium.android.core.Download
import app.manubrium.android.core.Downloads
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.PlaySource
import kotlinx.coroutines.flow.MutableStateFlow

/** STUB */
class DownloadStore(private val graph: Graph) : Downloads {
    override val list = MutableStateFlow<List<Download>>(emptyList())
    override fun start() {}
    override suspend fun add(itemId: String) {}
    override fun pause(id: String) {}
    override fun resume(id: String) {}
    override suspend fun remove(id: String) {}
    override fun copyOf(itemId: String): Download? = null
    override fun playSource(download: Download): PlaySource = TODO()
    override fun nextAfter(item: Item): Item? = null
    override fun resumeTicks(download: Download) = 0L
    override fun saveProgress(id: String, positionMs: Long, durationMs: Long) {}
    override suspend fun syncProgress() {}
    override fun useFolder(treeUri: String?) {}
    override fun freeBytes() = 0L
}
