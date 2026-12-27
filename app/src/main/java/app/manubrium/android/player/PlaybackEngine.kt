package app.manubrium.android.player

import android.content.ComponentName
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import app.manubrium.android.core.*
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.log10

/** What a new load should use. Null tracks mean "the preferences". */
private data class Load(
    val startMs: Long,
    val audio: Int? = null,
    val sub: Int? = null,
    val force: Negotiator.Force = Negotiator.Force.None,
    val quality: Long = 0,
    val burnImages: Boolean = false,
    val play: Boolean = true,
    /** Skip the downloaded copy. */
    val fromServer: Boolean = false,
)

@OptIn(UnstableApi::class)
class PlaybackEngine(private val graph: Graph) : Playback, Player.Listener {
    override val state = MutableStateFlow(PlaybackState())
    override val player = MutableStateFlow<Player?>(null)
    override val flashes = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** What the video surface needs beyond the player itself. */
    var built: BuiltPlayer? = null
        private set

    /** For the notification, lock screen, headphones and watches. */
    var session: MediaSession? = null
        private set
    private var controller: ListenableFuture<MediaController>? = null

    private val clock = SubtitleClock()
    private val audioManager = graph.app.getSystemService(AudioManager::class.java)
    private var request: PlayRequest? = null
    private var last: Load? = null
    private var loading: Job? = null
    private var ticker: Job? = null
    private var retries = 0
    private var recoveries = ArrayDeque<Long>()

    /** Where playback is about to start, until the player has been told. */
    private var pendingMs: Long? = null
    private var account: String? = null // who is watching
    private var started: String? = null // play session the server knows about
    private var tracksApplied = false
    private var inARow = 0
    private var autoNext = false
    private var skipped: String? = null
    private var enhancer: LoudnessEnhancer? = null
    private var boost = 1f

    private val exo get() = built?.exo
    private val together get() = graph.together

    // ---------- opening and closing ----------

    override fun open(request: PlayRequest) {
        if (!autoNext) inARow = 0
        autoNext = false
        val speed = if (together.inGroup) 1f else state.value.speed
        finish()
        this.request = request
        account = graph.accounts.active.value?.key
        retries = 0
        recoveries.clear()
        skipped = null
        clock.delayUs = 0
        state.value = PlaybackState(waiting = true, speed = speed, sleepAt = state.value.sleepAt, sleepAtEnd = state.value.sleepAtEnd)
        load(Load(request.startTicks / TICKS_PER_MS, request.audioIndex, request.subIndex, play = !together.inGroup), first = true)
        startTicker()
    }

    override fun close() {
        finish()
        ticker?.cancel()
        request = null
        last = null
        inARow = 0
        controller?.let(MediaController::releaseFuture)
        controller = null
        session?.release()
        session = null
        enhancer?.release()
        enhancer = null
        boost = 1f
        player.value = null
        built?.release()
        built = null
        state.value = PlaybackState()
    }

    /** Tells the server (and the download) where this title was left. */
    private fun finish() {
        loading?.cancel()
        val s = state.value
        val play = s.play
        val report = report()
        exo?.stop()
        exo?.clearMediaItems()
        pendingMs = null
        started = null
        if (play == null || report == null) return
        // switched accounts meanwhile: this position isn't the new one's
        if (graph.accounts.active.value?.key != account) return
        saveOffline(report.positionTicks / TICKS_PER_MS)
        graph.cache.touch(s.item?.id, s.item?.seriesId)
        graph.scope.launch {
            graph.negotiator.reportStopped(report)
            if (play.method == PlayMethod.Transcode) graph.negotiator.stopEncoding(play.playSessionId)
            graph.cache.touch(s.item?.id, s.item?.seriesId)
            if (play.downloadId != null) quietly { graph.downloads.syncProgress() }
        }
    }

    private fun load(next: Load, first: Boolean = false) {
        val request = request ?: return
        // A newer load, or leaving the player, cancels this one.
        loading?.cancel()
        last = next
        pendingMs = next.startMs
        state.update { it.copy(waiting = true, error = null) }
        loading = graph.scope.launch {
            try {
                prepare(request, next, first)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(waiting = false, error = e.message ?: "This title could not be opened.") }
            }
        }
    }

    private suspend fun prepare(request: PlayRequest, load: Load, first: Boolean) {
        val id = request.itemId
        // A downloaded copy plays from the device, with or without a connection, unless conversion is asked for.
        val copy = graph.downloads.copyOf(id).takeIf { load.force == Negotiator.Force.None && load.quality == 0L && !load.fromServer && request.mediaSourceId == null }
        val known = state.value.item?.takeIf { it.id == id && !first }
        val item = known ?: if (copy != null) withTimeoutOrNull(4000) { quietly { graph.api.item(id) } } ?: copy.item else graph.api.item(id)
        if (known == null) {
            state.update { it.copy(item = item) }
            lookAhead(item, copy)
        }

        val sourceId = state.value.play?.takeIf { !first }?.source?.id ?: request.mediaSourceId
        suspend fun ask(audio: Int?, sub: Int?, force: Negotiator.Force) =
            graph.negotiator.resolve(id, (pendingMs ?: load.startMs) * TICKS_PER_MS, audio, sub, sourceId, force, load.quality, load.burnImages)

        var force = load.force
        var play = if (copy != null) graph.downloads.playSource(copy) else ask(load.audio, load.sub, force)
        var audio = load.audio
        var sub = load.sub
        if (audio == null && sub == null) {
            // First start: apply the language preferences, and what was picked for this show.
            val pick = graph.tracks.pick(item, play.source, graph.settings.now)
            val streams = play.source.mediaStreams
            val chosen = streams.find { it.index == pick.audio }
            val needsBurn = streams.find { it.index == pick.sub }?.deliveryMethod == "Encode"
            // The server may have picked an image subtitle on its own and be burning it in.
            val unwantedBurn = play.burnsSubtitles && !needsBurn
            val otherAudio = pick.audio != null && pick.audio != (play.source.defaultAudioStreamIndex ?: pick.audio)
            val serverAudio = otherAudio && (play.method == PlayMethod.Transcode || chosen?.isExternal == true)
            if (copy == null && (needsBurn || unwantedBurn || serverAudio)) {
                if (serverAudio && play.method != PlayMethod.Transcode) force = Negotiator.Force.Audio
                play = ask(pick.audio, pick.sub, force)
            }
            audio = pick.audio
            sub = pick.sub
        }
        audio = audio ?: play.source.defaultAudioStreamIndex
        sub = sub ?: play.source.defaultSubtitleStreamIndex ?: -1
        last = load.copy(audio = audio, sub = sub, force = force)

        // the old conversion is no longer needed
        val old = state.value.play
        if (!first && old?.method == PlayMethod.Transcode) graph.scope.launch { graph.negotiator.stopEncoding(old.playSessionId) }

        state.update {
            it.copy(play = play, audioIndex = audio, subIndex = sub, burnedSubs = play.burnsSubtitles, quality = load.quality, subDelayMs = clock.delayUs / 1000)
        }
        start(item, play, pendingMs ?: load.startMs, load.play)
    }

    private fun start(item: Item, play: PlaySource, startMs: Long, autoplay: Boolean) {
        val setup = PlayerSetup(graph.settings.now)
        if (built?.setup != setup) replacePlayer(setup)
        val exo = exo ?: return
        tracksApplied = false
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverrides().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        exo.setMediaItem(mediaItem(item, play), startMs)
        exo.playbackParameters = PlaybackParameters(if (together.inGroup) 1f else state.value.speed)
        exo.prepare()
        exo.playWhenReady = autoplay
        pendingMs = null
        connectService()
        val sessionId = play.playSessionId
        if (started != sessionId) {
            started = sessionId
            graph.scope.launch {
                delay(500)
                if (started == sessionId) report()?.let { graph.negotiator.reportStart(it) }
            }
        }
    }

    private fun replacePlayer(setup: PlayerSetup) {
        val old = built
        val next = buildPlayer(graph, setup, clock)
        next.exo.addListener(this)
        built = next
        val steered = SteeredPlayer(next.exo, this, graph.settings)
        val current = session
        if (current == null) {
            session = MediaSession.Builder(graph.app, steered).setId("manubrium").setCallback(TrustedOnly(graph.app.packageName)).apply { openPlayerIntent(graph.app)?.let(::setSessionActivity) }.build()
        } else current.player = steered
        player.value = next.exo
        old?.release()
        enhancer?.release()
        enhancer = null
        if (boost > 1f) setBoost(boost)
    }

    /** Binding to the service brings up the notification and keeps playback alive in the background. */
    private fun connectService() {
        if (controller != null) return
        controller = MediaController.Builder(graph.app, SessionToken(graph.app, ComponentName(graph.app, PlaybackService::class.java))).buildAsync()
    }

    private fun mediaItem(item: Item, play: PlaySource): MediaItem {
        val episode = item.type == "Episode"
        val external = play.source.mediaStreams.filter { it.isSubtitle && it.deliveryMethod == "External" && it.deliveryUrl != null }.mapNotNull { s ->
            val type = subtitleType(s) ?: return@mapNotNull null
            val url = s.deliveryUrl!!
            // a server may name its own files or a web address; only our own downloads are on this device
            if (play.downloadId == null && !url.startsWith("/") && !url.startsWith("http://") && !url.startsWith("https://")) return@mapNotNull null
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(if (url.startsWith("/")) graph.api.account?.server + url else url))
                .setId(EXTERNAL + s.index).setMimeType(type).setLanguage(s.language).build()
        }
        return MediaItem.Builder()
            .setMediaId(item.id)
            .setUri(play.url)
            .apply { if (play.hls) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .setSubtitleConfigurations(external)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(item.name)
                    .setArtist(if (episode) listOfNotNull(item.seriesName, episodeLabel(item)).joinToString(" · ") else item.productionYear?.toString())
                    .setArtworkUri(graph.api.image(item, ImageType.Primary, width = 512)?.url?.let(Uri::parse))
                    .setMediaType(if (episode) MediaMetadata.MEDIA_TYPE_TV_SHOW else MediaMetadata.MEDIA_TYPE_MOVIE)
                    .build(),
            )
            .build()
    }

    /** By the address first: the server may deliver a different format than the file has. */
    private fun subtitleType(s: MediaStream): String? {
        val ending = s.deliveryUrl?.substringBefore('?')?.substringAfterLast('.', "")?.lowercase()
        return listOf(ending, s.codec?.lowercase()).firstNotNullOfOrNull {
            when (it) {
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP
                "vtt", "webvtt" -> MimeTypes.TEXT_VTT
                "ttml" -> MimeTypes.APPLICATION_TTML
                else -> null
            }
        }
    }

    /** Skippable parts and the next title. Neither may hold up the start. */
    private fun lookAhead(item: Item, copy: Download?) {
        graph.scope.launch {
            val segments = graph.api.runCatching { segments(item.id) }.getOrDefault(emptyList()).ifEmpty { copy?.segments.orEmpty() }
            state.update { if (it.item?.id == item.id) it.copy(segments = segments) else it }
        }
        graph.scope.launch {
            val lined = graph.queue.at(item.id, 1)
            val next = try {
                if (lined != null) graph.api.item(lined) else graph.api.nextEpisode(item)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                graph.downloads.nextAfter(item)
            }
            state.update { if (it.item?.id == item.id) it.copy(next = next) else it }
        }
    }

    // ---------- tracks ----------

    /**
     * Picks the chosen tracks inside the player, which keeps direct play. False if the sound can't
     * be played from the file here.
     */
    private fun applyTracks(tracks: Tracks): Boolean {
        val exo = exo ?: return true
        val s = state.value
        val play = s.play ?: return true
        val streams = play.source.mediaStreams
        val params = exo.trackSelectionParameters.buildUpon().clearOverrides()
        var ok = true

        if (play.method != PlayMethod.Transcode && s.audioIndex != null) {
            val place = streams.filter { it.isAudio && !it.isExternal }.indexOfFirst { it.index == s.audioIndex }
            val group = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.getOrNull(place)
            when {
                group == null -> ok = place < 0 && streams.none { it.isAudio }
                !group.isSupported -> ok = false
                else -> params.addOverride(TrackSelectionOverride(group.mediaTrackGroup, 0))
            }
        }

        val text = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        fun Tracks.Group.external() = getTrackFormat(0).id?.contains(EXTERNAL) == true
        val sub = streams.find { it.isSubtitle && it.index == s.subIndex }
        val group = when {
            sub == null || s.burnedSubs -> null
            sub.deliveryMethod == "External" -> text.find { it.getTrackFormat(0).id?.endsWith(EXTERNAL + sub.index) == true }
            else -> {
                val inside = streams.filter { it.isSubtitle && !it.isExternal && it.deliveryMethod != "External" }
                // closed captions hidden in the picture aren't in the server's list
                text.filter { !it.external() && it.getTrackFormat(0).sampleMimeType !in CAPTIONS }.getOrNull(inside.indexOf(sub))
            }
        }
        params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, group == null)
        if (group != null) params.addOverride(TrackSelectionOverride(group.mediaTrackGroup, 0))
        if (sub != null && !s.burnedSubs && (group == null || !group.isSupported) && sub.deliveryMethod != "Encode" && tracks.groups.isNotEmpty()) subtitleFailed(sub)
        exo.trackSelectionParameters = params.build()
        return ok
    }

    private fun subtitleFailed(sub: MediaStream) {
        if (sub.isTextSubtitleStream || last?.burnImages == true) return flash("Could not load subtitles")
        flash("Drawing these subtitles on the server instead")
        reload { copy(sub = sub.index, burnImages = true, fromServer = true) }
    }

    override fun onTracksChanged(tracks: Tracks) {
        if (tracks.isEmpty || tracksApplied) return
        tracksApplied = true
        val method = state.value.play?.method
        if (!applyTracks(tracks) && method != PlayMethod.Transcode) {
            // this device can't play that track: have the server convert the sound
            reload { copy(force = Negotiator.Force.Audio, fromServer = true) }
        }
    }

    /** Loads the same title again from where it is, with something changed. */
    private fun reload(change: Load.() -> Load) {
        val s = state.value
        val base = last ?: return
        load(base.copy(startMs = positionMs(), audio = s.audioIndex, sub = s.subIndex, quality = s.quality, play = exo?.playWhenReady ?: true).change())
    }

    override fun pickAudio(index: Int) {
        val s = state.value
        val play = s.play ?: return
        val stream = play.source.mediaStreams.find { it.isAudio && it.index == index } ?: return
        if (index == s.audioIndex) return
        s.item?.let { graph.tracks.remember(it, true, stream) }
        state.update { it.copy(audioIndex = index) }
        if (play.method != PlayMethod.Transcode && !stream.isExternal && exo?.currentTracks?.let(::applyTracks) == true) return tell()
        reload { copy(audio = index, force = if (force == Negotiator.Force.None) Negotiator.Force.Audio else force, fromServer = true) }
    }

    override fun pickSub(index: Int) {
        val s = state.value
        val play = s.play ?: return
        val stream = play.source.mediaStreams.find { it.isSubtitle && it.index == index }
        if (stream == null && index != -1) return
        s.item?.let { graph.tracks.remember(it, false, stream) }
        val burn = stream?.deliveryMethod == "Encode"
        if (burn || s.burnedSubs) {
            if (burn) flash("Image subtitles need burn-in — transcoding")
            state.update { it.copy(subIndex = index) }
            return reload { copy(sub = index, burnImages = false, fromServer = true) }
        }
        state.update { it.copy(subIndex = index) }
        exo?.currentTracks?.let(::applyTracks)
        tell()
    }

    override fun pickQuality(bitrate: Long) {
        state.update { it.copy(quality = bitrate) }
        reload { copy(quality = bitrate, force = Negotiator.Force.None, fromServer = bitrate > 0) }
    }

    override fun setSubDelay(ms: Long) {
        clock.delayUs = ms * 1000
        state.update { it.copy(subDelayMs = ms) }
        val seconds = String.format(java.util.Locale.getDefault(), "%.1f", abs(ms) / 1000.0)
        flash(if (ms == 0L) "Subtitles in sync" else "Subtitles $seconds s ${if (ms > 0) "later" else "earlier"}")
    }

    // ---------- the player's own news ----------

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_READY -> {
                retries = 0
                state.update { it.copy(waiting = false, durationMs = exo?.duration?.takeIf { d -> d > 0 } ?: ((it.item?.runTimeTicks ?: 0) / TICKS_PER_MS)) }
            }
            Player.STATE_BUFFERING -> state.update { it.copy(waiting = true) }
            Player.STATE_ENDED -> ended()
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) = state.update { it.copy(playing = isPlaying) }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = tell()

    override fun onVideoSizeChanged(videoSize: VideoSize) =
        state.update { it.copy(videoWidth = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt(), videoHeight = videoSize.height) }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) tell()
    }

    override fun onPlayerError(error: PlaybackException) {
        Log.w("Manubrium", "Playback error ${error.errorCodeName}", error)
        val play = state.value.play ?: return
        val connection = error.errorCode in listOf(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )
        when {
            play.downloadId != null -> {
                flash("The downloaded copy didn't play. Streaming it instead.")
                reload { copy(fromServer = true) }
            }
            // The connection dropped. The file itself is fine, so try it again rather than convert it.
            connection -> {
                if (retries >= 5) return fail("The connection to the server was lost.")
                state.update { it.copy(waiting = true) }
                val wait = 1000L shl retries++
                val at = exo
                graph.scope.launch {
                    delay(wait)
                    if (at === exo && at?.playerError != null) at.prepare()
                }
            }
            play.method != PlayMethod.Transcode -> {
                flash("Direct play failed — switching to transcode")
                reload { copy(force = Negotiator.Force.All, fromServer = true) }
            }
            else -> {
                val now = SystemClock.elapsedRealtime()
                while (recoveries.firstOrNull()?.let { now - it > 60_000 } == true) recoveries.removeFirst()
                if (recoveries.size >= 3) return fail("This file could not be played. (${error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')})")
                recoveries += now
                exo?.prepare()
            }
        }
    }

    private fun fail(message: String) = state.update { it.copy(waiting = false, error = message) }

    private fun ended() {
        val s = state.value
        when {
            s.sleepAtEnd -> close()
            s.next != null && graph.settings.now.autoplayNext -> {
                inARow++
                val limit = graph.settings.now.stillWatchingAfter
                if (limit in 1..inARow && !together.inGroup) state.update { it.copy(askStillWatching = true) } else autoNext()
            }
            else -> close()
        }
    }

    private fun autoNext() {
        autoNext = true
        playNext()
        autoNext = false
    }

    override fun stillWatching() {
        inARow = 0
        state.update { it.copy(askStillWatching = false) }
        playNext()
    }

    /** Skipping, the sleep timer and telling the server where we are. */
    private fun startTicker() {
        ticker?.cancel()
        ticker = graph.scope.launch {
            var n = 0
            while (true) {
                delay(500)
                val s = state.value
                s.sleepAt?.let { if (SystemClock.elapsedRealtime() >= it) return@launch close() }
                if (!s.playing) continue
                skipParts(s)
                if (++n % 20 == 0) {
                    report()?.let { graph.scope.launch { graph.negotiator.reportProgress(it) } }
                    saveOffline(positionMs())
                }
            }
        }
    }

    private fun skipParts(s: PlaybackState) {
        if (together.inGroup) return // skipping moves everyone, so there it stays a button
        val ticks = positionMs() * TICKS_PER_MS
        val part = s.segments.find { ticks >= it.startTicks && ticks < it.endTicks - 2 * TICKS_PER_SECOND } ?: return
        val settings = graph.settings.now
        if (part.type == "Intro" && settings.autoSkipIntro) {
            seekHere(part.endTicks / TICKS_PER_MS)
            flash("Skipped intro")
        } else if (part.type == "Outro" && settings.autoSkipOutro && skipped != part.id) {
            skipped = part.id // once: seeking back into the credits is a choice
            if (s.next != null && settings.autoplayNext) autoNext() else seekHere(part.endTicks / TICKS_PER_MS)
        }
    }

    // ---------- reporting ----------

    private fun report(): PlaybackReport? {
        val s = state.value
        val item = s.item ?: return null
        val play = s.play ?: return null
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return PlaybackReport(
            itemId = item.id,
            mediaSourceId = play.source.id,
            playSessionId = play.playSessionId,
            positionTicks = positionMs() * TICKS_PER_MS,
            isPaused = exo?.playWhenReady != true,
            isMuted = audioManager.isStreamMute(AudioManager.STREAM_MUSIC),
            volumeLevel = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max,
            playMethod = play.method.name,
            audioStreamIndex = s.audioIndex,
            subtitleStreamIndex = s.subIndex,
        )
    }

    /** Keeps a remote control's view of this player current. */
    private fun tell() {
        if (started == null) return
        report()?.let { graph.scope.launch { graph.negotiator.reportProgress(it) } }
    }

    private fun saveOffline(ms: Long) {
        state.value.play?.downloadId?.let { graph.downloads.saveProgress(it, ms, state.value.durationMs) }
    }

    // ---------- steering ----------

    override fun positionMs(): Long = pendingMs ?: exo?.currentPosition ?: 0
    override fun bufferedMs(): Long = exo?.bufferedPosition ?: 0

    override fun togglePlay() {
        val playing = exo?.playWhenReady == true
        when {
            together.inGroup -> if (playing) together.pause() else together.unpause()
            playing -> pauseHere()
            else -> playHere()
        }
    }

    override fun seekTo(ms: Long) = if (together.inGroup) together.seek(ms.coerceAtLeast(0)) else seekHere(ms)
    override fun seekBy(ms: Long) = seekTo(positionMs() + ms)

    override fun playHere() {
        exo?.play()
    }

    override fun pauseHere() {
        exo?.pause()
    }

    override fun seekHere(ms: Long) {
        val end = state.value.durationMs.takeIf { it > 0 }?.minus(500) ?: Long.MAX_VALUE
        val to = ms.coerceIn(0, end.coerceAtLeast(0))
        // still starting up: just move the start point
        if (pendingMs != null) pendingMs = to else exo?.seekTo(to)
    }

    override fun playNext() {
        val s = state.value
        val next = s.next ?: return
        if (together.inGroup) {
            if (s.item?.let { graph.queue.at(it.id, 1) } != null) together.next() else together.play(listOf(next.id))
        } else open(PlayRequest(next.id))
    }

    override fun playPrevious() {
        val before = state.value.item?.let { graph.queue.at(it.id, -1) }
        when {
            together.inGroup -> together.seek(0)
            before != null && positionMs() < 5000 -> open(PlayRequest(before))
            else -> seekHere(0)
        }
    }

    override fun nudgeSpeed(speed: Float) {
        exo?.let { if (it.playbackParameters.speed != speed) it.playbackParameters = PlaybackParameters(speed) }
    }

    override fun setSpeed(speed: Float) {
        if (together.inGroup) return // everyone plays at the same speed
        state.update { it.copy(speed = speed) }
        exo?.playbackParameters = PlaybackParameters(speed)
        flash("Speed ${speedLabel(speed)}")
    }

    override fun stepChapter(direction: Int) {
        val chapters = chaptersOf(state.value.item)
        val at = positionMs()
        // like a music player: "previous" first returns to the start of the current chapter
        val to = (if (direction > 0) chapters.find { it.startMs > at + 500 } else chapters.findLast { it.startMs < at - 3000 }) ?: return
        seekTo(to.startMs)
        flash(to.name)
    }

    override fun retry(transcode: Boolean) {
        retries = 0
        recoveries.clear()
        val base = last ?: return
        load(base.copy(startMs = positionMs(), play = true, force = if (transcode) Negotiator.Force.All else base.force, fromServer = transcode || base.fromServer))
    }

    override fun setSleepTimer(minutes: Int?, atEnd: Boolean) {
        state.update { it.copy(sleepAt = minutes?.let { m -> SystemClock.elapsedRealtime() + m * 60_000L }, sleepAtEnd = atEnd) }
        flash(if (atEnd) "Stopping at the end of this one" else if (minutes == null) "Sleep timer off" else "Stopping in $minutes minutes")
    }

    override fun setBoost(gain: Float) {
        boost = gain.coerceIn(1f, 3f)
        val exo = exo ?: return
        // some devices don't have this effect
        runCatching {
            val e = enhancer ?: LoudnessEnhancer(exo.audioSessionId).also { enhancer = it }
            e.setTargetGain((2000 * log10(boost)).toInt())
            e.enabled = boost > 1f
        }.onFailure { flash("This device can't make it louder") }
    }

    override fun flash(message: String) {
        flashes.tryEmit(message)
    }

    override fun stats(): List<Pair<String, String>> {
        val exo = exo ?: return emptyList()
        val s = state.value
        val play = s.play ?: return emptyList()
        val streams = play.source.mediaStreams
        return buildList {
            add("Method" to if (play.downloadId != null) "Downloaded" else play.method.name.replace(Regex("([a-z])([A-Z])"), "$1 $2"))
            if (play.reasons.isNotEmpty()) add("Reason" to play.reasons.joinToString { reasonLabel(it) })
            play.source.container?.let { add("Container" to it.substringBefore(',')) }
            streams.find { it.isVideo }?.let { v ->
                add("Video" to listOfNotNull(
                    listOfNotNull(v.codec?.uppercase(), v.profile).joinToString(" "), "${v.width}×${v.height}", v.videoRangeType ?: v.videoRange,
                    v.bitRate?.let { String.format(java.util.Locale.getDefault(), "%.1f Mbps", it / 1e6) },
                ).joinToString(" · "))
            }
            streams.find { it.isAudio && it.index == s.audioIndex }?.let { add("Audio" to streamLabel(it)) }
            add("Rendering" to "${exo.videoSize.width}×${exo.videoSize.height}")
            exo.videoDecoderCounters?.let {
                it.ensureUpdated()
                add("Dropped frames" to "${it.droppedBufferCount} / ${it.renderedOutputBufferCount + it.droppedBufferCount}")
            }
            add("Buffer ahead" to String.format(java.util.Locale.getDefault(), "%.1f s", exo.totalBufferedDuration / 1000.0))
            built?.bufferBytes?.takeIf { it > 0 }?.let { add("Stream buffer" to "up to ${it shr 20} MB") }
        }
    }

    private companion object {
        const val EXTERNAL = "external-"
        val CAPTIONS = setOf(MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_CEA708, MimeTypes.APPLICATION_MP4CEA608)
    }
}

private val PlaySource.burnsSubtitles get() = method == PlayMethod.Transcode && source.transcodingUrl?.contains("SubtitleMethod=Encode", ignoreCase = true) == true

data class ChapterMark(val startMs: Long, val name: String)

/** A single chapter is just the whole file, so it doesn't count. */
fun chaptersOf(item: Item?): List<ChapterMark> =
    item?.chapters.orEmpty().mapIndexed { i, c -> ChapterMark(c.startPositionTicks / TICKS_PER_MS, c.name?.ifBlank { null } ?: "Chapter ${i + 1}") }.takeIf { it.size > 1 }.orEmpty()

/** "1.25×" */
fun speedLabel(speed: Float): String = (if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()) + "×"
