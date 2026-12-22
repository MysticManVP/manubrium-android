package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.RemoteControls
import app.manubrium.android.core.SessionInfo
import app.manubrium.android.core.quietly
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

class RemoteControlStore(private val graph: Graph) : RemoteControls {
    override val sessions = MutableStateFlow<List<SessionInfo>>(emptyList())
    override val selected = MutableStateFlow<SessionInfo?>(null)
    private var keeping: Job? = null
    private var missed = 0

    /** Asks every few seconds while anyone is interested and the app is on screen. */
    private val polling = flow<Unit> {
        while (true) {
            Foreground.flow.first { it }
            quietly { refresh() }
            delay(3000)
        }
    }.shareIn(graph.scope, SharingStarted.WhileSubscribed())

    init {
        graph.scope.launch {
            graph.accounts.active.distinctUntilChangedBy { it?.key }.drop(1).collect {
                select(null)
                sessions.value = emptyList()
            }
        }
    }

    private suspend fun refresh() {
        val me = graph.accounts.active.value ?: return
        val list = graph.api.get<List<SessionInfo>>("/Sessions", mapOf("controllableByUserId" to me.userId, "activeWithinSeconds" to 960))
            .filter { it.deviceId != me.deviceId }
        if (graph.accounts.active.value?.key != me.key) return
        sessions.value = list
        val chosen = selected.value ?: return
        // reconnecting gives a device a new session, so it may come back under another id
        val now = list.find { it.id == chosen.id } ?: list.find { chosen.deviceId != null && it.deviceId == chosen.deviceId && it.userId == chosen.userId }
        if (now != null) {
            missed = 0
            selected.value = now
        } else if (++missed >= 4) {
            select(null)
            graph.notice("${chosen.deviceName ?: "The other device"} is no longer connected.")
        }
    }

    override fun watch(): Flow<List<SessionInfo>> = channelFlow {
        launch { polling.collect {} }
        sessions.collect { send(it) }
    }

    override fun select(sessionId: String?) {
        missed = 0
        selected.value = sessions.value.find { it.id == sessionId }
        keeping?.cancel()
        keeping = if (selected.value == null) null else graph.scope.launch { polling.collect {} }
    }

    /** Shows what the command did without waiting for the next round. */
    private fun lookSoon() {
        graph.scope.launch {
            delay(400)
            quietly { refresh() }
        }
    }

    override suspend fun play(sessionId: String, itemIds: List<String>, startTicks: Long, command: String) {
        graph.api.call("POST", "/Sessions/$sessionId/Playing", mapOf("playCommand" to command, "itemIds" to itemIds, "startPositionTicks" to startTicks.takeIf { it > 0 }))
        lookSoon()
    }

    override suspend fun playstate(sessionId: String, command: String, seekTicks: Long?) {
        graph.api.call("POST", "/Sessions/$sessionId/Playing/$command", mapOf("seekPositionTicks" to seekTicks))
        lookSoon()
    }

    override suspend fun command(sessionId: String, name: String, arguments: Map<String, String>) {
        val body = buildJsonObject {
            put("Name", name)
            putJsonObject("Arguments") { arguments.forEach { (key, value) -> put(key, value) } }
        }
        graph.api.call("POST", "/Sessions/$sessionId/Command", body = body)
        lookSoon()
    }
}
