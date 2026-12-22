package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.Updates
import kotlinx.coroutines.flow.MutableStateFlow

/** STUB */
class UpdateChecker(private val graph: Graph) : Updates {
    override val state = MutableStateFlow<Updates.State>(Updates.State.Idle)
    override suspend fun check() {}
}
