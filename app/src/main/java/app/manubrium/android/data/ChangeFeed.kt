package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.LiveSocket
import app.manubrium.android.core.ServerChanges
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray

class ChangeFeed(private val graph: Graph) : ServerChanges {
    override val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var timer: Job? = null
    private var openedBefore = false

    override fun start() {
        graph.scope.launch {
            graph.socket.events.collect { event ->
                when (event) {
                    // things may have changed while nobody was listening
                    LiveSocket.Event.Open -> if (openedBefore) soon() else openedBefore = true
                    is LiveSocket.Event.Message -> when (event.type) {
                        "UserDataChanged" -> {
                            val ids = (event.data.obj()?.get("UserDataList") as? JsonArray)?.mapNotNull { it.obj()?.text("ItemId")?.let(::plainId) }.orEmpty()
                            graph.cache.touch(*ids.toTypedArray())
                            soon()
                        }
                        "LibraryChanged" -> soon()
                    }
                    LiveSocket.Event.Closed -> {}
                }
            }
        }
    }

    private fun soon() {
        if (timer?.isActive == true) return
        timer = graph.scope.launch {
            delay(3000)
            changed.tryEmit(Unit)
        }
    }
}
