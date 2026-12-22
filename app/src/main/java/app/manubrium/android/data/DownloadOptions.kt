package app.manubrium.android.data

import app.manubrium.android.core.DownloadOption
import app.manubrium.android.core.DownloadQuality
import app.manubrium.android.core.Item
import app.manubrium.android.core.JellyfinJson
import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.MediaStream
import app.manubrium.android.core.TICKS_PER_SECOND
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlin.math.roundToInt
import kotlin.math.roundToLong

// The choices of the download menu: what they weigh, what is asked of the server and what arrives.

internal val DOWNLOAD_QUALITIES = listOf(
    DownloadQuality("1080p high", 1080, 10_000_000),
    DownloadQuality("1080p", 1080, 6_000_000),
    DownloadQuality("720p", 720, 3_500_000),
    DownloadQuality("480p", 480, 1_500_000),
    DownloadQuality("360p", 360, 700_000),
)

/** What the MPEG-TS wrapping adds on top of picture and sound. */
private const val CONTAINER_OVERHEAD = 1.03

/** A smaller version has to save at least this much to be worth offering. */
private const val WORTH_IT = 0.85

private fun widthFor(height: Int) = (height * 16 / 9) / 2 * 2

/** One title as far as it is known; 0 = not known. */
private class Measure(item: Item) {
    private val source = item.mediaSources.firstOrNull()
    val seconds = ((source?.runTimeTicks ?: item.runTimeTicks ?: 0).coerceAtLeast(0)) / TICKS_PER_SECOND.toDouble()
    private val statedSize = source?.size?.takeIf { it > 0 }
    private val statedRate = source?.bitrate?.takeIf { it > 0 }
    val exact = statedSize != null
    val size = statedSize ?: ((statedRate ?: 0) * seconds / 8).roundToLong()
    val bitrate = statedRate ?: if (seconds > 0) (size * 8 / seconds).roundToLong() else 0

    /** The 16:9 height it counts as, so that a wide 1920×800 film is still 1080p. */
    val height = source?.mediaStreams?.find { it.isVideo }?.let { maxOf(it.height ?: 0, (it.width ?: 0) * 9 / 16) } ?: 0

    fun rateAs(quality: DownloadQuality) = if (bitrate > 0) minOf(quality.bitrate, bitrate) else quality.bitrate
    fun sizeAs(quality: DownloadQuality) = (rateAs(quality) * seconds / 8 * CONTAINER_OVERHEAD).roundToLong()
}

/** How big a converted copy of [item] will be, about; 0 if its length isn't known. */
internal fun convertedBytes(item: Item, quality: DownloadQuality): Long = Measure(item).sizeAs(quality)

/** The original first, then each smaller version that really is smaller. Missing episodes don't count. */
internal fun downloadOptions(items: List<Item>): List<DownloadOption> {
    val all = items.filter { it.locationType != "Virtual" }.map(::Measure)
    if (all.isEmpty()) return emptyList()

    // one unknown makes the total unknown: a part of it would look like the whole
    fun total(of: (Measure) -> Long): Long = all.map(of).let { each -> if (each.any { it <= 0 }) 0 else each.sum() }
    val seconds = all.sumOf { it.seconds }
    val timed = all.all { it.seconds > 0 }
    val size = total { it.size }
    val bitrate = if (timed && all.all { it.bitrate > 0 }) (all.sumOf { it.bitrate * it.seconds } / seconds).roundToLong() else 0
    val original = DownloadOption(null, bitrate, size, exact = size > 0 && all.all { it.exact })

    val tallest = if (all.any { it.height == 0 }) 0 else all.maxOf { it.height }
    return listOf(original) + DOWNLOAD_QUALITIES.mapNotNull { quality ->
        val converted = total { it.sizeAs(quality) }
        // a tenth of slack: films are often a few lines short of the round number
        if (tallest > 0 && quality.maxHeight > tallest + tallest / 10) return@mapNotNull null
        if (size > 0 && converted > size * WORTH_IT) return@mapNotNull null
        val rate = if (timed) (all.sumOf { it.rateAs(quality) * it.seconds } / seconds).roundToLong() else quality.bitrate
        DownloadOption(quality, rate, converted, exact = false)
    }
}

/** Never more than the file has to begin with: a small episode in a big season would only grow. */
internal fun DownloadQuality.within(source: MediaSource): DownloadQuality = copy(bitrate = minOf(bitrate, source.bitrate?.takeIf { it > 0 } ?: bitrate))

/** Asks for nothing but conversion: h264 and stereo aac in ts pieces over HLS, no bigger than [quality]. */
private fun downloadProfile(quality: DownloadQuality): Profile {
    val limit = quality.bitrate.toInt()
    return Profile(
        name = "Manubrium download",
        maxStreamingBitrate = limit,
        maxStaticBitrate = limit,
        musicStreamingTranscodingBitrate = 192_000,
        directPlayProfiles = emptyList(),
        transcodingProfiles = listOf(Transcoding("ts", "Video", "h264", "aac", "hls", maxAudioChannels = "2")),
        codecProfiles = listOf(
            CodecRule(
                "Video",
                codec = "h264",
                conditions = listOf(
                    Condition("LessThanEqual", "Height", quality.maxHeight.toString()),
                    Condition("LessThanEqual", "Width", widthFor(quality.maxHeight).toString()),
                    Condition("EqualsAny", "VideoRangeType", "SDR"),
                ),
            ),
        ),
        subtitleProfiles = listOf("srt", "subrip", "ass", "ssa", "vtt").map { SubtitleRule(it, "External") },
    )
}

/** The body of the PlaybackInfo request for a converted copy. */
internal fun conversionRequest(userId: String, quality: DownloadQuality, mediaSourceId: String, audioIndex: Int?): JsonObject = buildJsonObject {
    put("UserId", userId)
    put("DeviceProfile", JellyfinJson.encodeToJsonElement(downloadProfile(quality)))
    put("MediaSourceId", mediaSourceId)
    audioIndex?.let { put("AudioStreamIndex", it) }
    put("SubtitleStreamIndex", -1) // none drawn into the picture
    put("MaxStreamingBitrate", quality.bitrate)
    put("EnableDirectPlay", false)
    put("EnableDirectStream", false)
    put("EnableTranscoding", true)
    put("AllowVideoStreamCopy", false)
    put("AllowAudioStreamCopy", false)
}

private fun scaled(video: MediaStream, quality: DownloadQuality): MediaStream {
    val width = video.width?.takeIf { it > 0 }
    val height = video.height?.takeIf { it > 0 }
    val scale = if (width == null || height == null) 1.0 else minOf(1.0, widthFor(quality.maxHeight) / width.toDouble(), quality.maxHeight / height.toDouble())
    fun even(n: Int?) = n?.let { (it * scale / 2).roundToInt() * 2 }
    return MediaStream(
        index = video.index,
        type = "Video",
        codec = "h264",
        width = even(width),
        height = even(height),
        bitDepth = 8,
        videoRange = "SDR",
        videoRangeType = "SDR",
        averageFrameRate = video.averageFrameRate,
        realFrameRate = video.realFrameRate,
        language = video.language,
        displayTitle = "${quality.name.substringBefore(' ')} H264 SDR",
        isDefault = true,
    )
}

private fun stereo(audio: MediaStream): MediaStream {
    val channels = (audio.channels ?: 2).coerceIn(1, 2)
    val layout = if (channels == 1) "mono" else "stereo"
    val language = LANGUAGES.find { it.code.isNotEmpty() && matchesLanguage(audio, it.code) }?.name ?: audio.language
    return MediaStream(
        index = audio.index,
        type = "Audio",
        codec = "aac",
        language = audio.language,
        title = audio.title,
        displayTitle = listOfNotNull(language, "AAC", layout.replaceFirstChar(Char::uppercaseChar)).joinToString(" - "),
        channels = channels,
        channelLayout = layout,
        isDefault = true,
    )
}

/**
 * What the converted file will hold, described from the original [source]: the picture made smaller,
 * the one sound track and the text subtitles, which are saved next to it.
 */
internal fun convertedSource(source: MediaSource, quality: DownloadQuality, audioIndex: Int?, size: Long): MediaSource {
    val streams = source.mediaStreams
    val video = streams.find { it.isVideo }?.let { scaled(it, quality) }
    val audio = streams.find { it.isAudio && !it.isExternal && it.index == audioIndex }?.let(::stereo)
    val subtitles = streams.filter { it.isSubtitle && it.isTextSubtitleStream }.map { it.copy(deliveryMethod = "External", deliveryUrl = null, isExternalUrl = null) }
    val styled = subtitles.any { subtitleForm(it.codec) == "ass" }
    return MediaSource(
        id = source.id,
        name = source.name,
        container = "ts",
        size = size.takeIf { it > 0 },
        bitrate = source.bitrate?.takeIf { it > 0 }?.let { minOf(it, quality.bitrate) } ?: quality.bitrate,
        runTimeTicks = source.runTimeTicks,
        supportsDirectPlay = true,
        defaultAudioStreamIndex = audio?.index,
        defaultSubtitleStreamIndex = source.defaultSubtitleStreamIndex?.takeIf { wanted -> subtitles.any { it.index == wanted } },
        mediaStreams = listOfNotNull(video, audio) + subtitles,
        mediaAttachments = if (styled) source.mediaAttachments else emptyList(),
    )
}

/** The sound track to keep: [wanted] if it is in the file, else the first that is. */
internal fun keptAudio(source: MediaSource, wanted: Int?): Int? {
    val inside = source.mediaStreams.filter { it.isAudio && !it.isExternal }
    return (inside.find { it.index == wanted } ?: inside.firstOrNull())?.index
}
