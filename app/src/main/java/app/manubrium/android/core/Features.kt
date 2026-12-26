package app.manubrium.android.core

import androidx.media3.common.Player
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// The contracts between features. Each has one implementation in data/ or player/, made by Graph.
// Change a contract only by adding to it: other features are written against it.

// ---------- messages at the bottom of the screen ----------

data class Notice(val text: String, val durationMs: Long = 3500, val action: String? = null, val onAction: (() -> Unit)? = null, val id: Long = System.nanoTime())

// ---------- live connection ----------

/** One websocket for the active account: remote control, watch together and "something changed". */
interface LiveSocket {
    sealed interface Event {
        data object Open : Event
        data object Closed : Event
        data class Message(val type: String, val data: JsonElement?) : Event
    }

    val events: SharedFlow<Event>
    val connected: StateFlow<Boolean>
    fun start()
    fun send(type: String, data: JsonElement? = null)
}

/** Emits when something was watched or changed on another device, so screens refresh. At most every 3 s. */
interface ServerChanges {
    val changed: SharedFlow<Unit>
    fun start()
}

// ---------- lists ----------

/** "Watch later", kept in the user's display preferences on the server (same place as the desktop app). */
interface Watchlist {
    /** Item ids, newest first. */
    val ids: StateFlow<List<String>>
    suspend fun load()

    /** Throws, and puts the list back, if the server didn't take it. */
    suspend fun set(id: String, on: Boolean)
}

/** Titles lined up to play one after another. Without a queue, "next" is the next episode of the show. */
interface PlayQueue {
    val ids: StateFlow<List<String>>
    fun set(ids: List<String>)
    fun add(ids: List<String>, afterId: String? = null)
    fun move(from: Int, to: Int)
    fun remove(id: String)

    /** The title [step] places from [id], or null. */
    fun at(id: String, step: Int): String?
}

/** Which tracks to use. -1 for [sub] means off. */
data class TrackChoice(val audio: Int?, val sub: Int)

/** Language preferences and the tracks picked by hand per show. */
interface TrackMemory {
    fun pick(item: Item, source: MediaSource, settings: Settings): TrackChoice

    /** [stream] null: subtitles were turned off. */
    fun remember(item: Item, audio: Boolean, stream: MediaStream?)
}

// ---------- playing ----------

/** What to play. Null track indexes mean "use the preferences". */
data class PlayRequest(
    val itemId: String,
    val startTicks: Long = 0,
    val audioIndex: Int? = null,
    val subIndex: Int? = null,
    val mediaSourceId: String? = null,
)

enum class PlayMethod { DirectPlay, DirectStream, Transcode }

/** How a media source is going to be played. */
data class PlaySource(
    val source: MediaSource,
    val url: String,
    val method: PlayMethod,
    val hls: Boolean = false,
    val playSessionId: String? = null,
    /** Why the server converts it (TranscodeReasons). */
    val reasons: List<String> = emptyList(),
    /** Only the sound is converted; the picture is sent untouched. */
    val audioOnly: Boolean = false,
    /** Set when a downloaded copy is played. */
    val downloadId: String? = null,
)

data class PlaybackState(
    val item: Item? = null,
    val play: PlaySource? = null,
    /** Loading, buffering or seeking. */
    val waiting: Boolean = false,
    val error: String? = null,
    val playing: Boolean = false,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val audioIndex: Int? = null,
    val subIndex: Int = -1,
    /** The server draws the subtitles into the picture. */
    val burnedSubs: Boolean = false,
    val subDelayMs: Long = 0,
    /** Bitrate limit picked in the player; 0 = auto. */
    val quality: Long = 0,
    val segments: List<MediaSegment> = emptyList(),
    val next: Item? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    /** When the sleep timer stops playback (elapsedRealtime), or null. */
    val sleepAt: Long? = null,
    val sleepAtEnd: Boolean = false,
    val casting: Boolean = false,
    /** Asks "Are you still watching?" */
    val askStillWatching: Boolean = false,
) {
    val active: Boolean get() = item != null || waiting
}

/**
 * Plays one title at a time, for the whole app: screens, notification, remote control and
 * watch together all steer this. Call it on the main thread.
 */
interface Playback {
    val state: StateFlow<PlaybackState>

    /** The current Media3 player (the Cast player while casting); null when nothing is open. */
    val player: StateFlow<Player?>

    /** Short messages for the player screen ("Speed 1.5×"). */
    val flashes: SharedFlow<String>

    /** Starts a title, replacing the current one. In a group, playback starts when the server says so. */
    fun open(request: PlayRequest)

    /** Stops, reports the position and frees the player. */
    fun close()

    fun positionMs(): Long
    fun bufferedMs(): Long

    /** What the viewer does: in a group these go to everyone. */
    fun togglePlay()
    fun seekTo(ms: Long)
    fun seekBy(ms: Long)
    fun playNext()
    fun playPrevious()

    /** Only this device, used by watch together and remote control. */
    fun playHere()
    fun pauseHere()
    fun seekHere(ms: Long)

    /** Small corrections of the speed to stay with a group. Doesn't change what the viewer picked. */
    fun nudgeSpeed(speed: Float)

    fun setSpeed(speed: Float)
    fun pickAudio(index: Int)
    fun pickSub(index: Int)
    fun pickQuality(bitrate: Long)
    fun setSubDelay(ms: Long)
    fun stepChapter(direction: Int)

    /** Tries again after an error. */
    fun retry(transcode: Boolean)
    fun setSleepTimer(minutes: Int?, atEnd: Boolean = false)
    fun stillWatching()

    /** 1.0 to 3.0: louder than the file. */
    fun setBoost(gain: Float)

    /** Name to value, for the playback info panel. */
    fun stats(): List<Pair<String, String>>
    fun flash(message: String)
}

/** Watch together, using Jellyfin's SyncPlay: works with anyone on the server, in any app that has it. */
interface Together {
    data class Group(val id: String, val name: String, val participants: List<String>, val state: String? = null)

    /** [away]: in the group, but not watching along. */
    data class State(val group: Group? = null, val waiting: Boolean = false, val away: Boolean = false)

    val state: StateFlow<State>
    val inGroup: Boolean get() = state.value.group != null
    fun start()
    suspend fun groups(): List<Group>
    suspend fun create()
    suspend fun join(id: String)
    suspend fun leave()

    /** Back to what the group is watching. */
    suspend fun rejoin()
    fun play(ids: List<String>, index: Int = 0, startTicks: Long = 0)
    fun pause()
    fun unpause()
    fun seek(ms: Long)

    /** Moves the group on. The server ignores repeats, so everyone may send this when a video ends. */
    fun next()
}

/** Lets the Jellyfin app on another device control this one. */
interface RemoteTarget {
    fun start()
}

/** Controls other apps signed in to the server, such as Manubrium on a computer. */
interface RemoteControls {
    val sessions: StateFlow<List<SessionInfo>>

    /** The one being controlled. */
    val selected: StateFlow<SessionInfo?>

    /** Keeps [sessions] current while collected. */
    fun watch(): Flow<List<SessionInfo>>
    fun select(sessionId: String?)
    suspend fun play(sessionId: String, itemIds: List<String>, startTicks: Long = 0, command: String = "PlayNow")

    /** Stop, Pause, Unpause, PlayPause, NextTrack, PreviousTrack, Seek, Rewind, FastForward */
    suspend fun playstate(sessionId: String, command: String, seekTicks: Long? = null)
    suspend fun command(sessionId: String, name: String, arguments: Map<String, String> = emptyMap())
}

interface Casting {
    /** False where Google Play services is missing. */
    val available: Boolean
    val connected: StateFlow<Boolean>
    val deviceName: StateFlow<String?>
}

// ---------- downloads ----------

/** A smaller version the server makes. [bitrate]: picture and sound together, in bits per second. */
@Serializable
data class DownloadQuality(val name: String, val maxHeight: Int, val bitrate: Long)

/** One line of the download menu, for one title or many. */
data class DownloadOption(
    /** Null: the original files. */
    val quality: DownloadQuality?,
    /** Average of all titles, in bits per second; 0 if unknown. */
    val bitrate: Long,
    /** All titles together, in bytes; 0 if unknown. */
    val size: Long,
    /** False: worked out from bitrate and length, so shown with "about". */
    val exact: Boolean,
    /** Why it can't be picked, or null. */
    val problem: String? = null,
)

enum class DownloadStatus { Queued, Waiting, Downloading, Paused, Done, Error }

data class Download(
    val id: String,
    val account: String,
    val itemId: String,
    val item: Item,
    val source: MediaSource,
    val segments: List<MediaSegment> = emptyList(),
    val size: Long = 0,
    val received: Long = 0,
    val status: DownloadStatus = DownloadStatus.Queued,
    val error: String? = null,
    val addedAt: Long = 0,
    /** Local position in ticks and whether it was finished; null if not watched here. */
    val positionTicks: Long? = null,
    val played: Boolean = false,
    /** Part name ("video", "poster", "sub-3", "ass-3", "font-1") to its content or file Uri. */
    val parts: Map<String, String> = emptyMap(),
    /** Null: the original file. Otherwise [size] is a guess until it is done. */
    val quality: DownloadQuality? = null,
    /** A converted copy arrives in pieces: how many are here, of how many. 0 = not known yet, or an original. */
    val pieces: Int = 0,
    val piecesTotal: Int = 0,
) {
    val percent: Int get() = if (piecesTotal > 0) (pieces * 100L / piecesTotal).toInt().coerceIn(0, 100) else if (size > 0) (received * 100 / size).toInt().coerceIn(0, 100) else 0
}

/** Original files with their subtitles, kept for watching without a connection. */
interface Downloads {
    /** This account's downloads. */
    val list: StateFlow<List<Download>>
    fun start()

    /** [quality] null: the original file. Throws with a reason to show if it can't be played offline. */
    suspend fun add(itemId: String, quality: DownloadQuality? = null)

    /**
     * What [items] would take together: the original first, then each smaller version that really is
     * smaller. Episodes must come with their media sources; missing ones are looked up.
     */
    suspend fun options(items: List<Item>): List<DownloadOption>
    fun pause(id: String)
    fun resume(id: String)
    suspend fun remove(id: String)
    fun copyOf(itemId: String): Download?

    /** What the player needs to play a downloaded copy. */
    fun playSource(download: Download): PlaySource

    /** The next downloaded episode, for watching a show without a connection. */
    fun nextAfter(item: Item): Item?
    fun resumeTicks(download: Download): Long

    /** Remembers the position here; the server hears about it when it can be reached. */
    fun saveProgress(id: String, positionMs: Long, durationMs: Long)
    suspend fun syncProgress()

    /** Uses [treeUri] (from the system folder picker) for new downloads; null for the app's own folder. */
    fun useFolder(treeUri: String?)
    fun freeBytes(): Long
}

// ---------- the rest ----------

/** Finds Jellyfin servers on the local network. */
interface Discovery {
    data class Found(val address: String, val name: String, val id: String)

    /** Emits the growing list for a few seconds, then completes. */
    fun find(): Flow<List<Found>>
}

interface Updates {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object Current : State
        data class Available(val version: String, val url: String) : State
        data object Failed : State
    }

    val state: StateFlow<State>
    suspend fun check()
}

/** What this device can play, and the profile that tells the server. */
interface DeviceSupport {
    /** Format name ("HEVC 10-bit", "Dolby Vision") to whether it plays here. */
    fun capabilities(): List<Pair<String, Boolean>>

    /** [burnImages]: have the server draw Blu-ray/DVD subtitles into the picture. */
    fun profile(settings: Settings, burnImages: Boolean = false): JsonElement
}

/** Asks the server how to play something, and tells it how that is going. */
interface Negotiator {
    enum class Force {
        None,

        /** Convert the sound; the picture may be copied untouched. */
        Audio,

        /** Convert everything: the decoder rejected the file. */
        All,
    }

    suspend fun resolve(
        itemId: String,
        startTicks: Long = 0,
        audioIndex: Int? = null,
        subIndex: Int? = null,
        mediaSourceId: String? = null,
        force: Force = Force.None,
        maxBitrate: Long = 0,
        burnImages: Boolean = false,
    ): PlaySource

    suspend fun reportStart(report: PlaybackReport)
    suspend fun reportProgress(report: PlaybackReport)
    suspend fun reportStopped(report: PlaybackReport)
    suspend fun stopEncoding(playSessionId: String?)

    /** Returns once the server knows where the last video was left (3 s at most). */
    suspend fun settled()
}

// ---------- asking for new titles ----------

/** A movie or show that may or may not be in the library. [type]: "movie" or "tv". [state]: "none", "requested", "processing", "partial", "available" or "blocked". */
@Serializable
data class NewTitle(val id: Int = 0, val type: String = "", val name: String = "", val year: String? = null, val overview: String? = null, val poster: String? = null, val state: String = "none") {
    val key get() = type + id
}

@Serializable
data class NewTitles(val page: Int = 1, val totalPages: Int = 1, val results: List<NewTitle> = emptyList())

@Serializable
data class NewSeason(val number: Int = 0, val name: String = "", val episodes: Int = 0, val state: String = "none")

/** [kind]: "theaters", "digital", "disc" or "release" for movies; "first" or "next" (episode) for shows. [day]: yyyy-MM-dd. */
@Serializable
data class NewDate(val kind: String = "", val day: String = "")

/** What Seerr knows about a title. [tmdb] is out of 100. */
@Serializable
data class NewAbout(
    val backdrop: String? = null, val rated: String? = null, val minutes: Int? = null, val seasons: Int? = null, val genres: List<String> = emptyList(),
    val status: String? = null, val dates: List<NewDate> = emptyList(), val tmdb: Int? = null,
)

/** Rotten Tomatoes out of 100, and IMDb out of 10 (only movies have that). */
@Serializable
data class NewRatings(val critics: Int? = null, val criticsFresh: Boolean = false, val audience: Int? = null, val audienceFresh: Boolean = false, val imdb: Double? = null)

/** Asks for movies and shows through the server's Manubrium Requests plugin, which passes it on to Seerr. */
interface Requests {
    /** What this account may ask for. Nothing on servers without the plugin. */
    data class Allowed(val movies: Boolean = false, val shows: Boolean = false) {
        val any get() = movies || shows
        val what get() = if (!shows) "movies" else if (!movies) "shows" else "movies or shows"
    }

    val allowed: StateFlow<Allowed>
    fun start()

    /** What is popular now, or what [query] finds when it isn't empty. */
    suspend fun titles(query: String, page: Int): NewTitles
    suspend fun seasons(show: Int): List<NewSeason>
    suspend fun about(title: NewTitle): NewAbout

    /** Can take a while: Seerr looks these up elsewhere. */
    suspend fun ratings(title: NewTitle): NewRatings

    /** True if it was approved right away. */
    suspend fun ask(title: NewTitle, seasons: List<Int> = emptyList()): Boolean
}
