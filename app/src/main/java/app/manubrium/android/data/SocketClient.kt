package app.manubrium.android.data

import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import app.manubrium.android.core.Account
import app.manubrium.android.core.Graph
import app.manubrium.android.core.LiveSocket
import app.manubrium.android.core.quietly
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/** The socket's address. The token goes in a header instead, so it stays out of the server's logs. */
internal fun socketUrl(server: String, deviceId: String): HttpUrl =
    "${server.trimEnd('/')}/socket".toHttpUrl().newBuilder().setQueryParameter("deviceId", deviceId).build()

/** How long to wait before connection attempt [n] after a drop, from 2 seconds up to a minute. */
internal fun retryDelay(n: Int): Long = minOf(60_000L, 2000L shl n.coerceIn(0, 10))

/**
 * One live connection to the server for the active account. It comes back by itself after a drop, and
 * rests while the app is in the background, unless something is playing or a group is waiting.
 */
class SocketClient(private val graph: Graph) : LiveSocket {
    override val events = MutableSharedFlow<LiveSocket.Event>(extraBufferCapacity = 256)
    override val connected = MutableStateFlow(false)

    // pings notice a connection that died without saying so, as when Wi-Fi is left
    private val http by lazy { graph.http.newBuilder().pingInterval(30, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build() }
    private var socket: WebSocket? = null
    private var account: Account? = null
    private var wanted = false
    private var tries = 0
    private var retry: Job? = null
    private var alive: Job? = null
    private var started = false

    override fun start() {
        if (started) return
        started = true
        graph.scope.launch {
            val busy = combine(Foreground.flow, graph.playback.state.map { it.active }, graph.together.state.map { it.group != null }) { here, playing, group -> here || playing || group }
            combine(graph.accounts.active, busy) { a, b -> a to b }
                .distinctUntilChanged { old, new -> old.second == new.second && same(old.first, new.first) }
                .collectLatest { (a, busyNow) ->
                    if (!same(a, account)) drop()
                    account = a
                    if (!busyNow) delay(30_000) // a quick look at another app doesn't cost the connection
                    wanted = busyNow && a != null
                    if (!wanted) drop() else if (socket == null) connect()
                }
        }
        graph.scope.launch {
            graph.settings.flow.map { it.remoteControl }.distinctUntilChanged().drop(1).collect { if (connected.value) announce() }
        }
        // back online: don't sit out a long wait
        runCatching {
            graph.app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    graph.scope.launch {
                        tries = 0
                        if (wanted && socket == null) connect()
                    }
                }
            })
        }
    }

    private fun same(a: Account?, b: Account?) = a?.key == b?.key && a?.token == b?.token && a?.deviceId == b?.deviceId

    override fun send(type: String, data: JsonElement?) {
        socket?.send(buildJsonObject { put("MessageType", type); if (data != null) put("Data", data) }.toString())
    }

    private fun drop() {
        retry?.cancel()
        alive?.cancel()
        val old = socket ?: return
        socket = null
        old.close(1000, null)
        gone()
    }

    private fun gone() {
        if (!connected.value) return
        connected.value = false
        events.tryEmit(LiveSocket.Event.Closed)
    }

    private fun connect() {
        drop()
        val a = account ?: return
        val request = runCatching {
            Request.Builder().url(socketUrl(a.server, a.deviceId)).header("Authorization", graph.api.authHeader(a.token, a.deviceId)).build()
        }.getOrNull() ?: return
        socket = http.newWebSocket(request, object : WebSocketListener() {
            /** Everything happens on the main thread, and only for the current connection. */
            private fun here(ws: WebSocket, block: suspend () -> Unit) {
                graph.scope.launch { if (socket === ws) block() }
            }

            override fun onOpen(webSocket: WebSocket, response: Response) = here(webSocket) {
                tries = 0
                connected.value = true
                announce()
                if (socket === webSocket) events.tryEmit(LiveSocket.Event.Open)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrNull() ?: return
                here(webSocket) { receive(message) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                lost(webSocket)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w("Manubrium", "Live connection lost: ${t.javaClass.simpleName} ${response?.code ?: ""}")
                lost(webSocket)
            }

            private fun lost(ws: WebSocket) = here(ws) {
                socket = null
                alive?.cancel()
                gone()
                retry?.cancel()
                retry = graph.scope.launch {
                    delay(retryDelay(tries++))
                    if (wanted) connect()
                }
            }
        })
    }

    private fun receive(message: JsonObject) {
        val type = message.text("MessageType") ?: return
        if (type == "ForceKeepAlive") {
            val every = maxOf(5L, message.long("Data") ?: 60L) * 500
            alive?.cancel()
            alive = graph.scope.launch {
                while (true) {
                    send("KeepAlive")
                    delay(every)
                }
            }
        } else if (type != "KeepAlive") events.tryEmit(LiveSocket.Event.Message(type, message["Data"]))
    }

    /** Tells the server what this app can do; being controllable is up to the user's setting. */
    private suspend fun announce() {
        val allowed = graph.settings.now.remoteControl
        val body = buildJsonObject {
            putJsonArray("PlayableMediaTypes") { add(JsonPrimitive("Video")) }
            putJsonArray("SupportedCommands") { if (allowed) COMMANDS.forEach { add(JsonPrimitive(it)) } }
            put("SupportsMediaControl", allowed)
            put("SupportsPersistentIdentifier", true)
        }
        quietly { graph.api.call("POST", "/Sessions/Capabilities/Full", body = body) }
    }

    private companion object {
        val COMMANDS = listOf(
            "VolumeUp", "VolumeDown", "Mute", "Unmute", "ToggleMute", "SetVolume", "SetAudioStreamIndex", "SetSubtitleStreamIndex",
            "DisplayMessage", "DisplayContent", "GoHome", "GoToSettings", "GoToSearch", "Back", "PlayState", "PlayNext", "Play",
        )
    }
}
