package app.manubrium.android.data

import android.media.AudioManager
import app.manubrium.android.core.Graph
import app.manubrium.android.core.LiveSocket
import app.manubrium.android.core.PlayRequest
import app.manubrium.android.core.RemoteTarget
import app.manubrium.android.core.TICKS_PER_MS
import app.manubrium.android.core.skipMs
import app.manubrium.android.ui.nav.DetailsRoute
import app.manubrium.android.ui.nav.HomeRoute
import app.manubrium.android.ui.nav.SearchRoute
import app.manubrium.android.ui.nav.SettingsRoute
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.roundToInt

/** Lets the Jellyfin app on another device, or Manubrium on a computer, control this one. */
class RemoteReceiver(private val graph: Graph) : RemoteTarget {
    private val playback get() = graph.playback
    private val group get() = graph.together.inGroup

    override fun start() {
        graph.scope.launch {
            graph.socket.events.collect { event ->
                if (event !is LiveSocket.Event.Message || !graph.settings.now.remoteControl) return@collect
                val data = event.data.obj() ?: return@collect
                when (event.type) {
                    "Play" -> play(data)
                    "Playstate" -> playstate(data)
                    "GeneralCommand" -> general(data)
                }
            }
        }
    }

    private fun play(d: JsonObject) {
        val ids = (d["ItemIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter(::isId).map(::plainId)
        if (ids.isEmpty()) return
        val current = playback.state.value.item?.id
        if (current != null) when (d.text("PlayCommand")) {
            "PlayNext" -> return graph.queue.add(ids, current)
            "PlayLast" -> return graph.queue.add(ids)
        }
        val index = d.int("StartIndex")?.takeIf { it in ids.indices } ?: 0
        val ticks = (d.long("StartPositionTicks") ?: 0).coerceAtLeast(0)
        if (group) return graph.together.play(ids, index, ticks)
        graph.queue.set(if (ids.size > 1) ids else emptyList())
        if (current == ids[index]) {
            playback.seekHere(ticks / TICKS_PER_MS)
            return playback.playHere()
        }
        playback.open(PlayRequest(ids[index], ticks, d.int("AudioStreamIndex"), d.int("SubtitleStreamIndex"), d.text("MediaSourceId")?.takeIf(::isId)))
        graph.navigator.showPlayer()
    }

    private fun playstate(d: JsonObject) {
        if (!playback.state.value.active) return
        fun pause() = if (group) graph.together.pause() else playback.pauseHere()
        fun unpause() = if (group) graph.together.unpause() else playback.playHere()
        fun seek(ms: Long) = ms.coerceAtLeast(0).let { if (group) graph.together.seek(it) else playback.seekHere(it) }
        when (d.text("Command")) {
            "Stop" -> playback.close()
            "Pause" -> pause()
            "Unpause" -> unpause()
            "PlayPause" -> if (playback.state.value.playing) pause() else unpause()
            "NextTrack" -> playback.playNext()
            "PreviousTrack" -> playback.playPrevious()
            "Seek" -> seek((d.long("SeekPositionTicks") ?: 0) / TICKS_PER_MS)
            "Rewind" -> seek(playback.positionMs() + graph.settings.now.skipMs(false))
            "FastForward" -> seek(playback.positionMs() + graph.settings.now.skipMs(true))
        }
    }

    private fun general(d: JsonObject) {
        val args = d["Arguments"].obj() ?: JsonObject(emptyMap())
        val watching = playback.state.value.active
        when (d.text("Name")) {
            "SetVolume" -> if (watching) args.text("Volume")?.toDoubleOrNull()?.let(::setVolume)
            "VolumeUp" -> if (watching) adjust(AudioManager.ADJUST_RAISE)
            "VolumeDown" -> if (watching) adjust(AudioManager.ADJUST_LOWER)
            "Mute" -> if (watching) adjust(AudioManager.ADJUST_MUTE)
            "Unmute" -> if (watching) adjust(AudioManager.ADJUST_UNMUTE)
            "ToggleMute" -> if (watching) adjust(AudioManager.ADJUST_TOGGLE_MUTE)
            "SetAudioStreamIndex" -> if (watching) args.int("Index")?.let(playback::pickAudio)
            "SetSubtitleStreamIndex" -> if (watching) args.int("Index")?.let(playback::pickSub)
            "DisplayMessage" -> {
                val text = listOfNotNull(args.text("Header"), args.text("Text")).filter { it.isNotBlank() }.joinToString(": ")
                if (text.isNotEmpty()) graph.notice(text, durationMs = args.long("TimeoutMs")?.takeIf { it > 0 }?.coerceAtMost(60_000) ?: 3500)
            }
            // the rest move around the app, which would interrupt a video
            "DisplayContent" -> if (!watching) args.text("ItemId")?.takeIf(::isId)?.let { graph.navigator.to(DetailsRoute(plainId(it))) }
            "GoHome" -> if (!watching) graph.navigator.tab(HomeRoute)
            "GoToSettings" -> if (!watching) graph.navigator.to(SettingsRoute)
            "GoToSearch" -> if (!watching) graph.navigator.tab(SearchRoute)
            "Back" -> if (watching) playback.close() else graph.navigator.back()
        }
    }

    private val audio get() = graph.app.getSystemService(AudioManager::class.java)

    // "do not disturb" may forbid changing the volume

    private fun adjust(direction: Int) {
        runCatching { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0) }
    }

    private fun setVolume(percent: Double) {
        if (!percent.isFinite()) return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, (max * percent.coerceIn(0.0, 100.0) / 100).roundToInt(), 0) }
    }
}
