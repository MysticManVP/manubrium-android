package app.manubrium.android.data

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.audio.AudioCapabilities
import app.manubrium.android.core.DeviceSupport
import app.manubrium.android.core.JellyfinJson
import app.manubrium.android.core.Settings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.encodeToJsonElement

// What Jellyfin calls a device profile. Conditions with isRequired = false let unknown values pass.

@Serializable
internal data class Condition(val condition: String, val property: String, val value: String, val isRequired: Boolean = false)

@Serializable
internal data class DirectPlay(val container: String, val type: String, val videoCodec: String? = null, val audioCodec: String? = null)

@Serializable
internal data class CodecRule(val type: String, val codec: String? = null, val container: String? = null, val conditions: List<Condition>, val applyConditions: List<Condition> = emptyList())

@Serializable
internal data class Transcoding(
    val container: String,
    val type: String,
    val videoCodec: String,
    val audioCodec: String,
    val protocol: String,
    val context: String = "Streaming",
    val maxAudioChannels: String? = null,
    val minSegments: Int = 1,
    val breakOnNonKeyFrames: Boolean = false,
)

@Serializable
internal data class SubtitleRule(val format: String, val method: String, val container: String? = null)

@Serializable
internal data class Profile(
    val name: String,
    val maxStreamingBitrate: Int,
    val maxStaticBitrate: Int,
    val musicStreamingTranscodingBitrate: Int,
    val directPlayProfiles: List<DirectPlay>,
    val transcodingProfiles: List<Transcoding>,
    val codecProfiles: List<CodecRule>,
    val subtitleProfiles: List<SubtitleRule>,
)

/** What the device's decoders, screen and sound output can do. An interface, so the profile can be tested. */
internal interface Hardware {
    fun has(mime: String): Boolean

    /** Highest level (as Android writes it) for any of these profiles; 0 if there is no such decoder. */
    fun maxLevel(mime: String, vararg profiles: Int): Int
    fun maxSize(mime: String): Pair<Int, Int>?
    fun severalAtOnce(mime: String): Boolean

    /** Display.HdrCapabilities types: 1 Dolby Vision, 2 HDR10, 3 HLG, 4 HDR10+ */
    val hdr: Set<Int>

    /** Decoded by the app itself. */
    fun software(mime: String): Boolean

    /** Taken undecoded by a connected receiver. */
    fun passthrough(mime: String): Boolean
    val stereo: Boolean
    val model: String get() = Build.MODEL.orEmpty()
    val device: String get() = Build.DEVICE.orEmpty()
}

private val AVC_LEVELS = intArrayOf(10, 9, 11, 12, 13, 20, 21, 22, 30, 31, 32, 40, 41, 42, 50, 51, 52, 60, 61, 62)
private val HEVC_LEVELS = intArrayOf(30, 60, 63, 90, 93, 120, 123, 150, 153, 156, 180, 183, 186)

/** Android's level constants are single bits in rising order. */
private fun bit(level: Int) = 31 - Integer.numberOfLeadingZeros(level)
internal fun avcLevel(level: Int) = AVC_LEVELS[bit(level).coerceIn(0, AVC_LEVELS.lastIndex)]
internal fun hevcLevel(level: Int) = HEVC_LEVELS[(bit(level) / 2).coerceIn(0, HEVC_LEVELS.lastIndex)] // main and high tier alternate

private const val DV = MimeTypes.VIDEO_DOLBY_VISION
private val HEVC_10 = intArrayOf(0x2, 0x1000, 0x2000) // Main10, Main10 HDR10, Main10 HDR10+
private val AV1_10 = intArrayOf(0x2, 0x1000, 0x2000)
private val VP9_10 = intArrayOf(0x4, 0x1000, 0x4000)

/** One phone claims a 10-bit decoder it doesn't have. */
private fun Hardware.hevc10() = maxLevel(MimeTypes.VIDEO_H265, *HEVC_10) > 0 && device !in setOf("sailfish", "marlin")
private fun Hardware.dolbyVision() = 1 in hdr && (maxLevel(DV, 0x20) > 0 || maxLevel(DV, 0x100) > 0)
private fun Hardware.hdr10() = hdr.any { it == 1 || it == 2 || it == 4 }

private fun Hardware.sound(mime: String, settings: Settings) =
    has(mime) || (settings.softwareAudio && software(mime)) || (settings.audioPassthrough && passthrough(mime))

internal fun buildProfile(hw: Hardware, settings: Settings, burnImages: Boolean): Profile {
    val avc = hw.has(MimeTypes.VIDEO_H264)
    val hevc = settings.allowHevc && hw.has(MimeTypes.VIDEO_H265)
    val av1 = settings.allowAv1 && hw.has(MimeTypes.VIDEO_AV1)
    val vp9 = hw.has(MimeTypes.VIDEO_VP9)
    val hevc10 = hw.hevc10()
    val av110 = hw.maxLevel(MimeTypes.VIDEO_AV1, *AV1_10) > 0
    val vp910 = hw.maxLevel(MimeTypes.VIDEO_VP9, *VP9_10) > 0
    val avc10 = hw.maxLevel(MimeTypes.VIDEO_H264, 0x10) > 0
    val hdr10 = hw.hdr10()
    val hlg = hdr10 || 3 in hw.hdr
    // these can't play a file that carries both Dolby Vision and HDR10+
    val mixedHdrBug = hw.model in setOf("AFTKRT", "AFTKA", "AFTKM", "AFTMM")
    val twoLayers = hevc10 && ((hw.maxLevel(DV, 0x80) > 0 && hw.severalAtOnce(MimeTypes.VIDEO_H265)) || (hw.model == "SHIELD Android TV" && hw.has(DV)))

    fun ranges(tenBit: Boolean, dolby: Boolean, layers: Boolean = false) = buildList {
        add("SDR")
        add("DOVIWithSDR")
        if (tenBit && hdr10) {
            addAll(listOf("HDR10", "HDR10Plus", "DOVIWithHDR10"))
            if (!mixedHdrBug) add("DOVIWithHDR10Plus")
        }
        if (tenBit && hlg) addAll(listOf("HLG", "DOVIWithHLG"))
        if (dolby && 1 in hw.hdr) add("DOVI")
        if (layers && 1 in hw.hdr) {
            add("DOVIWithEL")
            if (!mixedHdrBug) add("DOVIWithELHDR10Plus")
        }
    }

    fun any(property: String, values: List<String>) = Condition("EqualsAny", property, values.joinToString("|"))
    fun atMost(property: String, value: Int) = Condition("LessThanEqual", property, value.toString())
    fun depth(tenBit: Boolean) = atMost("VideoBitDepth", if (tenBit) 10 else 8)
    fun size(mime: String) = hw.maxSize(mime)?.let { listOf(atMost("Width", it.first), atMost("Height", it.second)) }.orEmpty()
    fun level(mime: String, vararg profiles: Int, name: (Int) -> Int) =
        hw.maxLevel(mime, *profiles).let { if (it > 0) listOf(atMost("VideoLevel", name(it))) else emptyList() }

    val rules = buildList {
        val usual = listOf("high", "main", "baseline", "constrained baseline")
        add(CodecRule("Video", "h264", conditions = listOf(any("VideoProfile", if (avc10) usual + "high 10" else usual), depth(avc10), any("VideoRangeType", listOf("SDR"))) + size(MimeTypes.VIDEO_H264)))
        level(MimeTypes.VIDEO_H264, 0x1, 0x2, 0x8, name = ::avcLevel).let { if (it.isNotEmpty()) add(CodecRule("Video", "h264", conditions = it, applyConditions = listOf(any("VideoProfile", usual)))) }
        if (avc10) add(CodecRule("Video", "h264", conditions = level(MimeTypes.VIDEO_H264, 0x10, name = ::avcLevel), applyConditions = listOf(any("VideoProfile", listOf("high 10")))))
        if (hevc) {
            val allowed = ranges(hevc10, hw.maxLevel(DV, 0x20) > 0, twoLayers)
            add(
                CodecRule(
                    "Video", "hevc",
                    conditions = listOf(any("VideoProfile", if (hevc10) listOf("main", "main 10") else listOf("main")), depth(hevc10), any("VideoRangeType", allowed)) +
                        size(MimeTypes.VIDEO_H265) + level(MimeTypes.VIDEO_H265, 0x1, *HEVC_10, name = ::hevcLevel),
                ),
            )
            // the player doesn't notice Dolby Vision in transport streams
            add(CodecRule("Video", "hevc", "ts", listOf(any("VideoRangeType", allowed.filter { !it.startsWith("DOVI") }))))
        }
        if (av1) add(
            CodecRule(
                "Video", "av1",
                conditions = listOf(any("VideoProfile", listOf("main")), depth(av110), any("VideoRangeType", ranges(av110, hw.maxLevel(DV, 0x400) > 0))) +
                    size(MimeTypes.VIDEO_AV1) + level(MimeTypes.VIDEO_AV1, 0x1, *AV1_10, name = ::bit),
            ),
        )
        if (vp9) add(
            CodecRule(
                "Video", "vp9",
                conditions = listOf(any("VideoProfile", if (vp910) listOf("Profile 0", "Profile 2") else listOf("Profile 0")), any("VideoRangeType", ranges(vp910, false))) + size(MimeTypes.VIDEO_VP9),
            ),
        )
        add(CodecRule("VideoAudio", conditions = listOf(atMost("AudioChannels", 8))))
    }

    fun list(vararg codecs: Pair<String, Boolean>) = codecs.filter { it.second }.map { it.first }
    val surround = list(
        "ac3" to hw.sound(MimeTypes.AUDIO_AC3, settings),
        "eac3" to hw.sound(MimeTypes.AUDIO_E_AC3, settings),
        "dts" to hw.sound(MimeTypes.AUDIO_DTS, settings),
        "truehd" to hw.sound(MimeTypes.AUDIO_TRUEHD, settings),
    )
    val lossy = surround - "truehd"
    val mpeg2 = hw.has(MimeTypes.VIDEO_MPEG2)
    val mpeg4 = hw.has(MimeTypes.VIDEO_MP4V)
    val video = list("h264" to avc, "hevc" to hevc, "av1" to av1, "vp9" to vp9, "mpeg4" to mpeg4, "mpeg2video" to mpeg2)
    val mkv = video + list("vp8" to hw.has(MimeTypes.VIDEO_VP8), "vc1" to hw.has(MimeTypes.VIDEO_VC1))

    // Video and sound are paired per container: the player silently drops a track its reader for that container doesn't know.
    // An empty codec list would mean "anything", so those entries are left out.
    fun direct(container: String, videos: List<String>, sounds: List<String>) =
        if (videos.isEmpty()) null else DirectPlay(container, "Video", videos.joinToString(","), sounds.joinToString(","))
    val directPlay = listOfNotNull(
        direct("mp4,m4v,mov", video, listOf("aac", "mp3", "mp2", "alac", "flac", "opus", "pcm_s16le", "pcm_s24le") + surround),
        direct("mkv", mkv, listOf("aac", "mp3", "mp2", "flac", "opus", "vorbis", "pcm_s16le", "pcm_s24le", "pcm_f32le") + surround),
        direct("webm", mkv.filter { it in setOf("vp8", "vp9", "av1") }, listOf("opus", "vorbis")),
        direct("ts", video - setOf("av1", "vp9"), listOf("aac", "aac_latm", "mp2", "mp3") + lossy),
        direct("mpeg,vob", list("mpeg2video" to mpeg2), listOf("mp2", "mp3") + surround.filter { it == "ac3" }),
        direct("avi", list("h264" to avc, "mpeg4" to mpeg4), listOf("mp3", "aac", "pcm_s16le") + surround.filter { it == "ac3" || it == "dts" }),
        direct("flv", list("h264" to avc), listOf("aac", "mp3")),
        DirectPlay("mp3", "Audio", audioCodec = "mp3"),
        DirectPlay("aac", "Audio", audioCodec = "aac"),
        DirectPlay("mp4,m4a,m4b", "Audio", audioCodec = "aac,alac"),
        DirectPlay("flac", "Audio", audioCodec = "flac"),
        DirectPlay("ogg,oga,opus,webm,webma", "Audio", audioCodec = "vorbis,opus,flac"),
        DirectPlay("wav", "Audio", audioCodec = "pcm_s16le,pcm_s24le"),
    )
    val channels = if (hw.stereo) "2" else "8"
    val transcoding = listOf(
        Transcoding("mp4", "Video", list("h264" to true, "hevc" to hevc, "av1" to av1).joinToString(","), (listOf("aac", "mp3", "flac", "opus", "alac") + lossy).joinToString(","), "hls", maxAudioChannels = channels),
        Transcoding("ts", "Video", "h264", (listOf("aac", "mp3") + lossy - "dts").joinToString(","), "hls", maxAudioChannels = channels),
        Transcoding("mp3", "Audio", "", "mp3", "http"),
    )
    val pictures = listOf("pgssub", "dvdsub", "dvbsub")
    val subtitles = buildList {
        for (f in listOf("subrip", "srt", "ass", "ssa", "webvtt", "vtt")) add(SubtitleRule(f, "Embed", "mkv,webm"))
        add(SubtitleRule("mov_text", "Embed", "mp4,m4v,mov"))
        if (!burnImages) {
            add(SubtitleRule("pgssub", "Embed", "mkv"))
            add(SubtitleRule("dvdsub", "Embed", "mkv,mp4"))
            add(SubtitleRule("dvbsub", "Embed", "mkv,ts"))
        }
        for (f in listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt", "ttml")) add(SubtitleRule(f, "External"))
        add(SubtitleRule("vtt", "Hls"))
        for (f in pictures) add(SubtitleRule(f, "Encode"))
    }
    return Profile("Manubrium Android", MAX_BITRATE, MAX_BITRATE, 384_000, directPlay, transcoding, rules, subtitles)
}

/** "Unlimited": more than any film needs. */
internal const val MAX_BITRATE = 400_000_000

@OptIn(UnstableApi::class)
class DeviceProfiles(private val context: Context) : DeviceSupport {
    private val hardware: Hardware = object : Hardware {
        private val decoders by lazy { runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } }.getOrDefault(emptyList()) }
        private val known = HashMap<String, List<Pair<MediaCodecInfo, MediaCodecInfo.CodecCapabilities>>>()

        @Synchronized
        private fun decoders(mime: String) = known.getOrPut(mime) {
            decoders.filter { d -> d.supportedTypes.any { it.equals(mime, true) } }.mapNotNull { d -> runCatching { d to d.getCapabilitiesForType(mime) }.getOrNull() }
        }

        override fun has(mime: String) = decoders(mime).isNotEmpty()
        override fun maxLevel(mime: String, vararg profiles: Int) =
            decoders(mime).flatMap { it.second.profileLevels?.toList().orEmpty() }.filter { it.profile in profiles }.maxOfOrNull { it.level } ?: 0
        override fun severalAtOnce(mime: String) = decoders(mime).any { it.second.maxSupportedInstances > 1 }
        override fun maxSize(mime: String): Pair<Int, Int>? {
            val all = decoders(mime)
            val real = all.filter { Build.VERSION.SDK_INT < 29 || !it.first.isSoftwareOnly }
            val sizes = real.ifEmpty { all }.mapNotNull { it.second.videoCapabilities }
            if (sizes.isEmpty()) return null
            val width = sizes.maxOf { it.supportedWidths.upper }
            val height = sizes.maxOf { it.supportedHeights.upper }
            return if (real.isEmpty()) minOf(width, 1920) to minOf(height, 1920) else width to height // the processor alone can't keep up beyond that
        }

        // the screen and the sound output can change, so they are asked every time
        override val hdr: Set<Int>
            get() = runCatching {
                @Suppress("DEPRECATION") // its replacement ignores the types the viewer turned off
                context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.hdrCapabilities?.supportedHdrTypes?.toSet()
            }.getOrNull().orEmpty()

        override fun software(mime: String) = runCatching { FfmpegLibrary.supportsFormat(mime) }.getOrDefault(false)
        override fun passthrough(mime: String) = runCatching {
            val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
            AudioCapabilities.getCapabilities(context, attributes, null).isPassthroughPlaybackSupported(Format.Builder().setSampleMimeType(mime).build(), attributes)
        }.getOrDefault(false)

        override val stereo: Boolean
            get() {
                val outputs = context.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty().map { it.type }
                val tv = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                val bluetooth = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP in outputs
                return !tv && (bluetooth || outputs.none { it in SURROUND })
            }
    }

    override fun capabilities(): List<Pair<String, Boolean>> {
        val everything = Settings()
        return listOf(
            "H.264" to hardware.has(MimeTypes.VIDEO_H264),
            "HEVC" to hardware.has(MimeTypes.VIDEO_H265),
            "HEVC 10-bit" to hardware.hevc10(),
            "AV1" to hardware.has(MimeTypes.VIDEO_AV1),
            "VP9" to hardware.has(MimeTypes.VIDEO_VP9),
            "MPEG-2" to hardware.has(MimeTypes.VIDEO_MPEG2),
            "VC-1" to hardware.has(MimeTypes.VIDEO_VC1),
            "HDR10" to hardware.hdr10(),
            "HLG" to (hardware.hdr10() || 3 in hardware.hdr),
            "Dolby Vision" to hardware.dolbyVision(),
            "Dolby Digital" to hardware.sound(MimeTypes.AUDIO_AC3, everything),
            "Dolby Digital Plus" to hardware.sound(MimeTypes.AUDIO_E_AC3, everything),
            "Dolby TrueHD" to hardware.sound(MimeTypes.AUDIO_TRUEHD, everything),
            "DTS" to hardware.sound(MimeTypes.AUDIO_DTS, everything),
        )
    }

    override fun profile(settings: Settings, burnImages: Boolean): JsonElement = JellyfinJson.encodeToJsonElement(buildProfile(hardware, settings, burnImages))

    private companion object {
        val SURROUND = setOf(
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, 29 /* TYPE_HDMI_EARC, API 31 */, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_DOCK,
        )
    }
}
