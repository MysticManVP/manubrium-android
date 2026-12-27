package app.manubrium.android.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.manubrium.android.MainActivity
import app.manubrium.android.R
import app.manubrium.android.core.SettingsStore
import app.manubrium.android.graph

/** Keeps playback going while the app is not on screen, and shows its notification. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider(this).apply { setSmallIcon(R.drawable.ic_notification) })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = (graph.playback as PlaybackEngine).session

    /** Swiped away from the recent apps: stop, unless it is playing on in the background. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!isPlaybackOngoing) {
            graph.playback.close()
            stopSelf()
        }
    }
}

fun openPlayerIntent(context: Context): PendingIntent? = PendingIntent.getActivity(
    context, 0, Intent(context, MainActivity::class.java).setAction("app.manubrium.PLAYER").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

/** The system, headphones, watches and this app may see and control what plays. Other apps may not. */
@OptIn(UnstableApi::class)
class TrustedOnly(private val own: String) : MediaSession.Callback {
    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
        if (controller.isTrusted || controller.packageName == own) super.onConnect(session, controller) else MediaSession.ConnectionResult.reject()
}

/** What the notification, headphones and other apps control: the same rules as the app's own buttons. */
@OptIn(UnstableApi::class)
class SteeredPlayer(player: Player, private val engine: PlaybackEngine, private val settings: SettingsStore) : ForwardingPlayer(player) {
    override fun play() {
        if (!playWhenReady) engine.togglePlay()
    }

    override fun pause() {
        if (playWhenReady) engine.togglePlay()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) = if (playWhenReady) play() else pause()
    override fun seekTo(positionMs: Long) = engine.seekTo(positionMs)
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) = engine.seekTo(positionMs)
    override fun seekBack() = engine.seekBy(-seekBackIncrement)
    override fun seekForward() = engine.seekBy(seekForwardIncrement)
    override fun getSeekBackIncrement() = settings.now.skipBackSec * 1000L
    override fun getSeekForwardIncrement() = settings.now.skipForwardSec * 1000L
    override fun hasNextMediaItem() = engine.state.value.next != null
    override fun seekToNext() = engine.playNext()
    override fun seekToNextMediaItem() = engine.playNext()
    override fun seekToPrevious() = engine.playPrevious()
    override fun seekToPreviousMediaItem() = engine.playPrevious()
    override fun stop() = engine.close()

    // the player holds one title at a time, so it doesn't offer these by itself
    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon().add(COMMAND_SEEK_TO_NEXT).add(COMMAND_SEEK_TO_PREVIOUS).build()

    override fun isCommandAvailable(command: Int) = availableCommands.contains(command)
}
