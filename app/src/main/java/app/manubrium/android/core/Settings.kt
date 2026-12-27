package app.manubrium.android.core

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Settings(
    // playback
    val maxBitrate: Long = 0, // 0 = unlimited (always prefer direct play)
    val maxBitrateMobile: Long = 0, // the same, on mobile data
    val allowHevc: Boolean = true,
    val allowAv1: Boolean = true,
    val streamBufferMB: Int = 0, // read-ahead; 0 = let the player decide
    val autoplayNext: Boolean = true,
    val autoSkipIntro: Boolean = false,
    val autoSkipOutro: Boolean = false,
    val audioPassthrough: Boolean = true, // send surround sound untouched to a receiver that takes it
    val softwareAudio: Boolean = true, // decode DTS, TrueHD and others in the app
    val matchFrameRate: Boolean = true,
    val backgroundAudio: Boolean = false, // keep the sound going when the app is left
    val pictureInPicture: Boolean = true,
    val stillWatchingAfter: Int = 0, // ask after this many episodes in a row; 0 = never
    val landscapePlayer: Boolean = true, // phones turn sideways for videos
    // player gestures
    val doubleTapSeek: Boolean = true,
    @SerialName("seekStepSec") val skipBackSec: Int = 10, // the saved name is from when one number did both ways
    val skipForwardSec: Int = skipBackSec,
    val swipeControls: Boolean = true, // brightness on the left, volume on the right
    val holdForSpeed: Boolean = true,
    val pinchToFill: Boolean = true,
    // languages (ISO 639-2; "" = whatever the file marks as default)
    val audioLang: String = "eng",
    val subLang: String = "eng",
    val subMode: String = "always", // always | smart | forced | off
    // subtitles
    val subtitleSize: Int = 100, // percent
    val subtitleColor: String = "white", // white | yellow | green | grey
    val subtitleBox: String = "soft", // none | soft | solid
    val subtitleRaise: Int = 0, // percent of the screen height above the usual place
    val styledSubs: Boolean = true, // ASS subtitles with their own fonts and positions
    // downloads
    val downloadOnWifiOnly: Boolean = true,
    val downloadFolder: String? = null, // a folder picked by the user (tree Uri); null = the app's own
    val smartDownloads: Boolean = false, // when a downloaded episode is watched: delete it, get the next
    val smartDownloadCount: Int = 2,
    // app
    val remoteControl: Boolean = true, // let other devices control this one
    val checkUpdates: Boolean = true,
    val appLock: Boolean = false,
    val reduceMotion: Boolean = false,
    val newEpisodeAlerts: Boolean = false,
)

/** How far one press goes, in ms and with its sign. */
fun Settings.skipMs(forward: Boolean): Long = if (forward) skipForwardSec * 1000L else skipBackSec * -1000L

/** The same for a key that is held down: it gets faster. */
fun Settings.skipMs(forward: Boolean, repeat: Int): Long {
    val least = if (repeat > 20) 60_000L else if (repeat > 6) 30_000L else 0L
    return skipMs(forward).let { if (forward) maxOf(it, least) else minOf(it, -least) }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val state = MutableStateFlow(
        prefs.getString("settings", null)?.let { runCatching { json.decodeFromString<Settings>(it) }.getOrNull() } ?: Settings(),
    )
    val flow: StateFlow<Settings> = state.asStateFlow()
    val now: Settings get() = state.value

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        state.value = change(state.value)
        prefs.edit { putString("settings", json.encodeToString(Settings.serializer(), state.value)) }
    }
}
