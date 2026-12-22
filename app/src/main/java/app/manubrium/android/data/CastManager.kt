package app.manubrium.android.data

import app.manubrium.android.core.Casting
import app.manubrium.android.core.Graph
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Casting is off in this version. A TV fetches the video by itself, so it would need the account's
 * token in the address and a format that every Chromecast plays; neither has been tried on one.
 */
class CastManager(@Suppress("UNUSED_PARAMETER") graph: Graph) : Casting {
    override val available = false
    override val connected = MutableStateFlow(false)
    override val deviceName = MutableStateFlow<String?>(null)
}
