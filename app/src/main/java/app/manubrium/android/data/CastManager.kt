package app.manubrium.android.data

import app.manubrium.android.core.Casting
import app.manubrium.android.core.Graph
import kotlinx.coroutines.flow.MutableStateFlow

/** STUB */
class CastManager(private val graph: Graph) : Casting {
    override val available = false
    override val connected = MutableStateFlow(false)
    override val deviceName = MutableStateFlow<String?>(null)
}
