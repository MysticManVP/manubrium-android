package app.manubrium.android.data

import android.content.Context
import androidx.core.content.edit
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.MediaStream
import app.manubrium.android.core.Settings
import app.manubrium.android.core.TrackChoice
import app.manubrium.android.core.TrackMemory
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A language to choose in the settings. [alt]: other ways files write it. */
data class Language(val code: String, val name: String, val alt: List<String> = emptyList())

val LANGUAGES = listOf(
    Language("", "File default"),
    Language("eng", "English", listOf("en", "english")),
    Language("spa", "Spanish", listOf("es", "spanish", "español")),
    Language("jpn", "Japanese", listOf("ja", "japanese")),
    Language("hin", "Hindi", listOf("hi", "hindi")),
    Language("tel", "Telugu", listOf("te", "telugu")),
    Language("tam", "Tamil", listOf("ta", "tamil")),
    Language("kor", "Korean", listOf("ko", "korean")),
    Language("chi", "Chinese", listOf("zho", "zh", "chinese", "cmn", "mandarin")),
    Language("fre", "French", listOf("fra", "fr", "french")),
    Language("ger", "German", listOf("deu", "de", "german")),
    Language("ita", "Italian", listOf("it", "italian")),
    Language("por", "Portuguese", listOf("pt", "portuguese")),
    Language("rus", "Russian", listOf("ru", "russian")),
    Language("ara", "Arabic", listOf("ar", "arabic")),
)

/** Does a track's language match the preferred code? Checks its language, then its title. */
internal fun matchesLanguage(stream: MediaStream?, code: String): Boolean {
    if (code.isEmpty() || stream == null) return false
    val names = listOf(code) + LANGUAGES.find { it.code == code }?.alt.orEmpty()
    val lang = stream.language.orEmpty().lowercase()
    if (lang in names) return true
    if (lang.isNotEmpty() && lang != "und") return false
    val title = "${stream.displayTitle.orEmpty()} ${stream.title.orEmpty()}".lowercase()
    return names.any { it.length > 3 && it in title }
}

private val FOR_DEAF = Regex("sdh|hearing|cc\\b", RegexOption.IGNORE_CASE)

/** Picks the audio and subtitle track from the language preferences. */
internal fun pickTracks(source: MediaSource, settings: Settings): TrackChoice {
    val streams = source.mediaStreams
    val audios = streams.filter { it.isAudio && !it.isExternal }
    val wanted = if (settings.audioLang.isEmpty()) emptyList() else audios.filter { matchesLanguage(it, settings.audioLang) }
    val audio = (wanted.find { it.isDefault } ?: wanted.firstOrNull())?.index ?: source.defaultAudioStreamIndex ?: audios.firstOrNull()?.index

    if (settings.subMode == "off") return TrackChoice(audio, -1)
    if (settings.subLang.isEmpty()) return TrackChoice(audio, source.defaultSubtitleStreamIndex ?: -1)

    // prefer text subtitles over pictures, which may have to be drawn in by the server
    val found = streams.filter { it.isSubtitle && matchesLanguage(it, settings.subLang) }.sortedWith(
        compareBy(
            { if (it.isTextSubtitleStream || it.deliveryMethod == "External") 0 else 1 },
            { if (it.isHearingImpaired || FOR_DEAF.containsMatchIn("${it.title.orEmpty()} ${it.displayTitle.orEmpty()}")) 1 else 0 },
        ),
    )
    val full = found.firstOrNull { !it.isForced }
    val forced = found.firstOrNull { it.isForced }
    val sub = when (settings.subMode) {
        "always" -> full ?: forced
        "forced" -> forced
        "smart" -> if (matchesLanguage(streams.find { it.index == audio }, settings.subLang)) forced else full ?: forced
        else -> null
    }
    return TrackChoice(audio, sub?.index ?: -1)
}

@Serializable
internal data class SavedTrack(val lang: String = "", val title: String = "", val forced: Boolean = false, val off: Boolean = false)

@Serializable
internal data class ShowTracks(val audio: SavedTrack? = null, val sub: SavedTrack? = null)

private fun describe(s: MediaStream) = SavedTrack(s.language.orEmpty().lowercase(), s.title.orEmpty().lowercase(), s.isForced)

/** Best match for a remembered track: same language, then same title, then same forced flag. */
internal fun findTrack(streams: List<MediaStream>, want: SavedTrack): MediaStream? =
    streams.map { it to describe(it) }.filter { it.second.lang == want.lang }
        .maxByOrNull { (_, d) -> (if (d.title == want.title) 4 else 0) + (if (d.forced == want.forced) 2 else 0) }?.first

/** Replaces the settings' choice with what was picked for this show, where this episode has it. */
internal fun forShow(saved: ShowTracks?, source: MediaSource, pick: TrackChoice): TrackChoice {
    if (saved == null) return pick
    val streams = source.mediaStreams
    val audio = saved.audio?.let { want -> findTrack(streams.filter { it.isAudio && !it.isExternal }, want)?.index } ?: pick.audio
    val sub = when {
        saved.sub == null -> pick.sub
        saved.sub.off -> -1
        else -> findTrack(streams.filter { it.isSubtitle }, saved.sub)?.index ?: pick.sub
    }
    return TrackChoice(audio, sub)
}

/** Language preferences, and the tracks picked by hand per show for its other episodes. */
class TrackPicker(private val graph: Graph) : TrackMemory {
    private val prefs = graph.app.getSharedPreferences("tracks", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val shows: LinkedHashMap<String, ShowTracks> by lazy {
        LinkedHashMap(prefs.getString("shows", null)?.let { runCatching { json.decodeFromString<Map<String, ShowTracks>>(it) }.getOrNull() }.orEmpty())
    }

    private fun idOf(item: Item) = "${graph.accounts.active.value?.key}|${item.seriesId}"

    override fun pick(item: Item, source: MediaSource, settings: Settings): TrackChoice =
        forShow(if (item.seriesId == null) null else synchronized(this) { shows[idOf(item)] }, source, pickTracks(source, settings))

    @Synchronized
    override fun remember(item: Item, audio: Boolean, stream: MediaStream?) {
        if (item.type != "Episode" || item.seriesId == null) return
        val track = stream?.let(::describe) ?: SavedTrack(off = true)
        if (audio && track.off) return
        val id = idOf(item)
        val old = shows.remove(id) ?: ShowTracks() // re-inserted as the newest
        shows[id] = if (audio) old.copy(audio = track) else old.copy(sub = track)
        if (shows.size > MAX) shows.remove(shows.keys.first())
        prefs.edit { putString("shows", json.encodeToString<Map<String, ShowTracks>>(shows)) }
    }

    private companion object {
        const val MAX = 400
    }
}
