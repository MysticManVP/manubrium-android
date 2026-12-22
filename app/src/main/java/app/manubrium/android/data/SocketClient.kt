package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.LiveSocket
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonElement

/** STUB */
class SocketClient(private val graph: Graph) : LiveSocket {
    override val events = MutableSharedFlow<LiveSocket.Event>(extraBufferCapacity = 64)
    override val connected = MutableStateFlow(false)
    override fun start() {}
    override fun send(type: String, data: JsonElement?) {}
}
