package app.manubrium.android.data

import android.os.SystemClock
import androidx.media3.common.Player
import app.manubrium.android.core.Graph
import app.manubrium.android.core.LiveSocket
import app.manubrium.android.core.PlayRequest
import app.manubrium.android.core.ServerException
import app.manubrium.android.core.TICKS_PER_MS
import app.manubrium.android.core.Together
import app.manubrium.android.core.quietly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Instant
import kotlin.math.abs

// Nobody in a group controls the others directly. Pause, play and seek are requests to the server,
// which sends everyone the same command with a moment to carry it out. Each app says when it is
// ready, and the server holds the group until all are.

/** [offset]: how far the server's clock is ahead of ours. [delay]: how long the answer was on its way. */
internal data class ClockSample(val offset: Double, val delay: Long)

internal fun clockSample(sent: Long, received: Long, replied: Long, back: Long) =
    ClockSample((received - sent + (replied - back)) / 2.0, back - sent - (replied - received))

/** The quickest of the last few round trips is the most exact. */
internal fun offsetOf(samples: List<ClockSample>): Long = samples.minByOrNull { it.delay }?.offset?.let(Math::round) ?: 0

internal data class GroupCommand(val command: String, val positionMs: Long, val at: Long, val emitted: Long, val playlistItemId: String?)

/** Where the group is at [now] if it is playing. */
internal fun expected(command: GroupCommand, now: Long): Long = command.positionMs + (now - command.at)

/** A new speed to catch up gently, or null for a drift so large that it takes a jump. */
internal fun correction(driftMs: Long): Float? = when {
    abs(driftMs) < 80 -> 1f
    abs(driftMs) > 2500 -> null
    else -> 1f + (driftMs / 1000f).coerceIn(-0.2f, 0.2f)
}

class SyncPlay(private val graph: Graph) : Together {
    override val state = MutableStateFlow(Together.State())

    private class Entry(val itemId: String, val playlistItemId: String)
    private class Queue(val items: List<Entry> = emptyList(), val index: Int = -1, val at: Long = 0, val startMs: Long = 0) {
        val current get() = items.getOrNull(index)
    }

    // steady even when the device's own clock is corrected
    private val started = System.currentTimeMillis() - SystemClock.elapsedRealtime()
    private fun now() = started + SystemClock.elapsedRealtime()

    private var samples = listOf<ClockSample>()
    private var queue = Queue()
    private var joinedAt = 0L
    private var last: GroupCommand? = null
    private var owesReady = false // the server is waiting to hear that we can play
    private var clock: Job? = null
    private var command: Job? = null
    private var readiness: Job? = null
    private var slow: Job? = null
    private var steady: Job? = null

    private val playback get() = graph.playback

    /** The current title is open here. */
    private fun matches(): Boolean = playback.state.value.item?.id?.let { it == queue.current?.itemId } == true

    /** The picture for the current position is there. */
    private fun ready(): Boolean = playback.player.value?.playbackState == Player.STATE_READY

    // ---------- requests ----------

    private suspend fun post(path: String, body: JsonObject = JsonObject(emptyMap())): String = graph.api.call("POST", "/SyncPlay/$path", body = body)

    private fun tell(path: String, body: JsonObject = JsonObject(emptyMap())) {
        graph.scope.launch { quietly { post(path, body) } }
    }

    private fun ask(path: String, body: JsonObject = JsonObject(emptyMap())) {
        graph.scope.launch {
            try {
                post(path, body)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                graph.notice("The group did not get that. Check your connection.")
            }
        }
    }

    /** The server refuses with a bare "403". */
    private suspend fun <T> allowed(block: suspend () -> T): T = try {
        block()
    } catch (e: ServerException) {
        throw if (e.status == 403) ServerException(403, "Your account isn't allowed to do that. The server's owner can turn on SyncPlay for you.") else e
    }

    // ---------- a shared clock ----------

    private fun offset() = offsetOf(samples)

    private suspend fun measure() {
        val sent = now()
        val times = graph.api.get<JsonObject>("/GetUtcTime")
        val back = now()
        val sample = clockSample(sent, isoMs(times.text("RequestReceptionTime")) ?: return, isoMs(times.text("ResponseTransmissionTime")) ?: return, back)
        samples = (samples + sample).takeLast(8)
        tell("Ping", buildJsonObject { put("Ping", maxOf(0, sample.delay / 2)) })
    }

    private fun startClock() {
        clock?.cancel()
        clock = graph.scope.launch {
            var n = 0
            while (true) {
                quietly { measure() }
                delay(if (n++ < 4) 1000 else 60_000)
            }
        }
        steady?.cancel()
        steady = graph.scope.launch {
            while (true) {
                delay(1000)
                stayClose()
            }
        }
    }

    /** Corrects a drift from the others with a slightly different speed. */
    private fun stayClose() {
        val command = last?.takeIf { it.command == "Unpause" } ?: return
        if (!matches() || state.value.away || command.at > now() - 1500 || !ready() || !playback.state.value.playing) return
        val target = expected(command, now())
        val speed = correction(target - playback.positionMs())
        if (speed == null) playback.seekHere(target) else playback.nudgeSpeed(speed)
    }

    // ---------- the group's queue ----------

    private fun report(path: String) {
        val current = queue.current ?: return
        owesReady = path == "Buffering"
        tell(
            path,
            buildJsonObject {
                put("When", Instant.ofEpochMilli(now() + offset()).toString())
                put("PositionTicks", playback.positionMs().coerceAtLeast(0) * TICKS_PER_MS)
                put("IsPlaying", playback.player.value?.playWhenReady == true)
                put("PlaylistItemId", current.playlistItemId)
            },
        )
    }

    private fun onQueue(q: JsonObject) {
        val at = isoMs(q.text("LastUpdate")) ?: return
        if (at <= queue.at) return
        val before = queue.current?.playlistItemId
        val items = (q["Playlist"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.mapNotNull {
            Entry(plainId(it.text("ItemId") ?: return@mapNotNull null), it.text("PlaylistItemId") ?: return@mapNotNull null)
        }
        queue = Queue(items, q.int("PlayingItemIndex") ?: -1, at, (q.long("StartPositionTicks") ?: 0) / TICKS_PER_MS)
        graph.queue.set(items.map { it.itemId })
        val current = queue.current ?: return
        val new = q.text("Reason") == "NewPlaylist"
        if (current.playlistItemId == before && !new) return
        if (new && state.value.away) {
            // something new started: come along again
            state.value = state.value.copy(away = false)
            tell("SetIgnoreWait", buildJsonObject { put("IgnoreWait", false) })
        }
        if (!state.value.away) open()
    }

    private fun open() {
        val current = queue.current ?: return
        // joining halfway: start near where the others are
        val fresh = last?.takeIf { it.playlistItemId == current.playlistItemId && it.emitted >= queue.at }
        val at = when {
            fresh == null -> queue.startMs
            fresh.command == "Unpause" -> expected(fresh, now())
            else -> fresh.positionMs
        }.coerceAtLeast(0)
        owesReady = true
        if (matches()) {
            playback.pauseHere()
            playback.seekHere(at)
            whenReady()
        } else {
            playback.open(PlayRequest(current.itemId, at * TICKS_PER_MS))
            graph.navigator.showPlayer()
        }
    }

    /** Tells the server once the picture for the current position is there. */
    private fun whenReady() {
        readiness?.cancel()
        readiness = graph.scope.launch {
            // the player can be swapped while waiting, for instance when the server has to convert after all
            playback.player.filterNotNull().mapLatest(::awaitReady).first()
            if (owesReady && matches()) report("Ready")
        }
    }

    private suspend fun awaitReady(player: Player) {
        val phase = MutableStateFlow(player.playbackState)
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                phase.value = playbackState
            }
        }
        player.addListener(listener)
        try {
            phase.first { it == Player.STATE_READY }
        } finally {
            player.removeListener(listener)
        }
    }

    private fun onCommand(raw: JsonObject) {
        if (state.value.group == null) return
        val emitted = isoMs(raw.text("EmittedAt")) ?: return
        if (emitted < joinedAt) return
        val c = GroupCommand(
            raw.text("Command") ?: return,
            (raw.long("PositionTicks") ?: 0) / TICKS_PER_MS,
            (isoMs(raw.text("When")) ?: return) - offset(),
            emitted,
            raw.text("PlaylistItemId"),
        )
        last = c
        if (!matches() || state.value.away || c.playlistItemId != queue.current?.playlistItemId) return
        command?.cancel()
        playback.nudgeSpeed(1f)
        val wait = c.at - now()
        fun soon(block: () -> Unit) {
            command = graph.scope.launch {
                delay(maxOf(0, wait))
                if (matches()) block()
            }
        }
        when (c.command) {
            "Unpause" -> if (wait > 0) {
                if (abs(playback.positionMs() - c.positionMs) > 400) playback.seekHere(c.positionMs)
                soon { playback.playHere() }
            } else {
                val to = expected(c, now())
                if (!playback.state.value.playing || abs(playback.positionMs() - to) > 1000) playback.seekHere(to)
                playback.playHere()
            }
            "Pause" -> soon {
                playback.pauseHere()
                if (abs(playback.positionMs() - c.positionMs) > 50) playback.seekHere(c.positionMs)
            }
            "Seek" -> soon {
                playback.pauseHere()
                playback.seekHere(c.positionMs)
                owesReady = true
                whenReady()
            }
            "Stop" -> soon { playback.close() }
        }
    }

    private suspend fun onTitle(itemId: String?) {
        command?.cancel()
        slow?.cancel()
        if (state.value.group == null) return
        if (itemId == null) {
            // left the player (and nothing new is opening): the others carry on without waiting for us
            delay(500)
            if (playback.state.value.active || state.value.group == null || state.value.away) return
            state.value = state.value.copy(away = true)
            tell("SetIgnoreWait", buildJsonObject { put("IgnoreWait", true) })
        } else if (matches()) {
            owesReady = true
            whenReady()
        }
    }

    /** A stall of more than a second holds the group until we have caught up. */
    private suspend fun watchStalls(player: Player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                slow?.cancel()
                if (playbackState != Player.STATE_BUFFERING) return
                slow = graph.scope.launch {
                    delay(1000)
                    if (ready() || owesReady || state.value.group == null || state.value.away || !matches()) return@launch
                    report("Buffering")
                    whenReady()
                }
            }
        }
        player.addListener(listener)
        try {
            awaitCancellation()
        } finally {
            player.removeListener(listener)
        }
    }

    // ---------- joining and leaving ----------

    private fun reset() {
        listOf(clock, command, readiness, slow, steady).forEach { it?.cancel() }
        samples = emptyList()
        last = null
        owesReady = false
        queue = Queue()
        graph.queue.set(emptyList())
        playback.nudgeSpeed(1f)
        state.value = Together.State()
    }

    private fun groupOf(d: JsonObject) = d.text("GroupId")?.let { id ->
        Together.Group(id, d.text("GroupName").orEmpty(), (d["Participants"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }, d.text("State"))
    }

    private fun people(change: (List<String>) -> List<String>) {
        val group = state.value.group ?: return
        state.value = state.value.copy(group = group.copy(participants = change(group.participants)))
    }

    private fun onUpdate(update: JsonObject) {
        val data: JsonElement = update["Data"] ?: JsonNull
        val d = data.obj()
        val who = (data as? JsonPrimitive)?.contentOrNull.orEmpty()
        when (update.text("Type")) {
            "GroupJoined" -> {
                val group = d?.let(::groupOf) ?: return
                joinedAt = isoMs(d.text("LastUpdatedAt")) ?: 0
                state.value = Together.State(group, waiting = group.state == "Waiting")
                startClock()
            }
            "PlayQueue" -> d?.let(::onQueue)
            "StateUpdate" -> state.value = state.value.copy(waiting = d?.text("State") == "Waiting")
            "UserJoined" -> {
                people { it - who + who }
                graph.notice("$who joined")
            }
            "UserLeft" -> {
                people { it - who }
                graph.notice("$who left")
            }
            "GroupLeft", "NotInGroup" -> if (state.value.group != null) reset()
            "GroupDoesNotExist" -> {
                reset()
                graph.notice("That group has ended.")
            }
            "LibraryAccessDenied" -> graph.notice("Someone in the group can't open that title.")
        }
    }

    override fun start() {
        graph.scope.launch {
            graph.socket.events.collect { event ->
                when (event) {
                    // after a dropped connection the server has taken us out of the group
                    LiveSocket.Event.Open -> state.value.group?.let { group -> launch { quietly { join(group.id) } ?: reset() } }
                    is LiveSocket.Event.Message -> when (event.type) {
                        "SyncPlayGroupUpdate" -> event.data.obj()?.let(::onUpdate)
                        "SyncPlayCommand" -> event.data.obj()?.let(::onCommand)
                    }
                    LiveSocket.Event.Closed -> {}
                }
            }
        }
        graph.scope.launch {
            graph.accounts.active.distinctUntilChangedBy { it?.key }.drop(1).collect { if (state.value.group != null) reset() }
        }
        graph.scope.launch {
            playback.state.map { it.item?.id }.distinctUntilChanged().drop(1).collectLatest { onTitle(it) }
        }
        graph.scope.launch {
            playback.player.collectLatest { if (it != null) watchStalls(it) }
        }
    }

    override suspend fun groups(): List<Together.Group> = allowed {
        graph.api.get<List<JsonObject>>("/SyncPlay/List").mapNotNull(::groupOf)
    }

    override suspend fun create() {
        allowed { post("New", buildJsonObject { put("GroupName", "${graph.accounts.active.value?.userName}'s group") }) }
    }

    override suspend fun join(id: String) {
        allowed { post("Join", buildJsonObject { put("GroupId", id) }) }
    }

    override suspend fun leave() {
        quietly { post("Leave") }
        withContext(Dispatchers.Main.immediate) { reset() }
    }

    override suspend fun rejoin() {
        post("SetIgnoreWait", buildJsonObject { put("IgnoreWait", false) })
        withContext(Dispatchers.Main.immediate) {
            state.value = state.value.copy(away = false)
            open()
        }
    }

    // ---------- what the player and Play buttons call while in a group ----------

    override fun play(ids: List<String>, index: Int, startTicks: Long) = ask(
        "SetNewQueue",
        buildJsonObject {
            putJsonArray("PlayingQueue") { ids.forEach { add(JsonPrimitive(it)) } }
            put("PlayingItemPosition", index.coerceAtLeast(0))
            put("StartPositionTicks", startTicks)
        },
    )

    override fun pause() {
        playback.pauseHere() // your own picture stops at once
        ask("Pause")
    }

    override fun unpause() = ask("Unpause")
    override fun seek(ms: Long) = ask("Seek", buildJsonObject { put("PositionTicks", ms.coerceAtLeast(0) * TICKS_PER_MS) })
    override fun next() {
        val current = queue.current ?: return
        ask("NextItem", buildJsonObject { put("PlaylistItemId", current.playlistItemId) })
    }
}
