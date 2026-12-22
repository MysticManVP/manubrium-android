package app.manubrium.android.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

/** "1h 42m" */
fun runtime(ticks: Long?): String {
    if (ticks == null || ticks <= 0) return ""
    val minutes = (ticks.toDouble() / TICKS_PER_SECOND / 60).roundToInt()
    return if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
}

/** "1:02:09" or "4:07" */
fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (s >= 3600) "${s / 3600}:${two(s % 3600 / 60)}:${two(s % 60)}" else "${s / 60}:${two(s % 60)}"
}

/** The time of day something ends, if played now. */
fun endsAt(remainingMs: Long, now: Long = System.currentTimeMillis()): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(Instant.ofEpochMilli(now + remainingMs).atZone(ZoneId.systemDefault()))

/** "S1:E3" */
fun episodeLabel(item: Item): String {
    if (item.type != "Episode") return ""
    return listOfNotNull(item.parentIndexNumber?.let { "S$it" }, item.indexNumber?.let { "E$it" }).joinToString(":")
}

/** Percent watched, 0 to 100. */
fun progressOf(item: Item): Double {
    val data = item.userData ?: return 0.0
    data.playedPercentage?.let { if (it > 0) return it }
    val total = item.runTimeTicks ?: return 0.0
    return if (total > 0) data.playbackPositionTicks * 100.0 / total else 0.0
}

/** "4K", "Dolby Vision", "HEVC", "EAC3 5.1" */
fun mediaBadges(item: Item): List<String> {
    val streams = item.mediaSources.firstOrNull()?.mediaStreams?.ifEmpty { null } ?: item.mediaStreams
    val out = mutableListOf<String>()
    streams.find { it.isVideo }?.let { v ->
        val w = v.width ?: 0
        val h = v.height ?: 0
        when {
            w >= 3200 || h >= 2000 -> out += "4K"
            w >= 1800 || h >= 1000 -> out += "1080p"
            w >= 1200 || h >= 700 -> out += "720p"
            h > 0 -> out += "SD"
        }
        val range = v.videoRangeType ?: v.videoRange
        when {
            range == null || range == "SDR" || range == "Unknown" -> {}
            range.startsWith("DOVI") -> out += "Dolby Vision"
            else -> out += range.replace("HDR10Plus", "HDR10+")
        }
        v.codec?.let { out += it.uppercase().replace("H264", "H.264") }
    }
    (streams.find { it.isAudio && it.isDefault } ?: streams.find { it.isAudio })?.let { a ->
        val channels = a.channels ?: 0
        val layout = when {
            channels >= 8 -> "7.1"
            channels >= 6 -> "5.1"
            channels == 2 -> "Stereo"
            channels == 1 -> "Mono"
            else -> null
        }
        if ("${a.profile} ${a.displayTitle}".contains("atmos", ignoreCase = true)) out += "Atmos"
        listOfNotNull(a.codec?.uppercase(), layout).joinToString(" ").takeIf { it.isNotEmpty() }?.let { out += it }
    }
    return out
}

/** Name of a track in menus. */
fun streamLabel(s: MediaStream): String =
    s.displayTitle ?: listOfNotNull(s.language, s.codec?.uppercase()).joinToString(" · ").ifEmpty { "Track ${s.index}" }

fun fileSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(java.util.Locale.getDefault(), "%.1f GB", bytes / (1L shl 30).toDouble())
    else -> "${bytes shr 20} MB"
}

private val REASONS = mapOf(
    "ContainerNotSupported" to "Container not supported",
    "VideoCodecNotSupported" to "Video codec not supported",
    "AudioCodecNotSupported" to "Audio codec not supported",
    "SubtitleCodecNotSupported" to "Subtitles need burn-in",
    "AudioIsExternal" to "External audio track",
    "SecondaryAudioNotSupported" to "Secondary audio track",
    "VideoProfileNotSupported" to "Video profile not supported",
    "VideoLevelNotSupported" to "Video level not supported",
    "VideoBitDepthNotSupported" to "Video bit depth not supported",
    "VideoRangeTypeNotSupported" to "HDR format not supported",
    "AudioChannelsNotSupported" to "Too many audio channels",
    "ContainerBitrateExceedsLimit" to "Bitrate over limit",
    "VideoBitrateNotSupported" to "Bitrate over limit",
    "AudioBitrateNotSupported" to "Audio bitrate over limit",
    "DirectPlayError" to "Direct play failed",
)

/** Why the server converts something, in words. */
fun reasonLabel(reason: String): String = REASONS[reason] ?: reason.replace(Regex("([a-z])([A-Z])"), "$1 $2")
