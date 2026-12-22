package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.ServerChanges
import kotlinx.coroutines.flow.MutableSharedFlow

/** STUB */
class ChangeFeed(private val graph: Graph) : ServerChanges {
    override val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override fun start() {}
}
