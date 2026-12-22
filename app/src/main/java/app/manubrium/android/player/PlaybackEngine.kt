package app.manubrium.android.player

import androidx.media3.common.Player
import app.manubrium.android.core.Graph
import app.manubrium.android.core.PlayRequest
import app.manubrium.android.core.Playback
import app.manubrium.android.core.PlaybackState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** STUB */
class PlaybackEngine(private val graph: Graph) : Playback {
    override val state = MutableStateFlow(PlaybackState())
    override val player = MutableStateFlow<Player?>(null)
    override val flashes = MutableSharedFlow<String>(extraBufferCapacity = 4)
    override fun open(request: PlayRequest) {}
    override fun close() {}
    override fun positionMs() = 0L
    override fun bufferedMs() = 0L
    override fun togglePlay() {}
    override fun seekTo(ms: Long) {}
    override fun seekBy(ms: Long) {}
    override fun playNext() {}
    override fun playPrevious() {}
    override fun playHere() {}
    override fun pauseHere() {}
    override fun seekHere(ms: Long) {}
    override fun nudgeSpeed(speed: Float) {}
    override fun setSpeed(speed: Float) {}
    override fun pickAudio(index: Int) {}
    override fun pickSub(index: Int) {}
    override fun pickQuality(bitrate: Long) {}
    override fun setSubDelay(ms: Long) {}
    override fun stepChapter(direction: Int) {}
    override fun retry(transcode: Boolean) {}
    override fun setSleepTimer(minutes: Int?, atEnd: Boolean) {}
    override fun stillWatching() {}
    override fun setBoost(gain: Float) {}
    override fun stats() = emptyList<Pair<String, String>>()
    override fun flash(message: String) {
        flashes.tryEmit(message)
    }
}
