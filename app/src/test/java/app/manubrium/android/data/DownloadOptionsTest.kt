package app.manubrium.android.data

import app.manubrium.android.core.Item
import app.manubrium.android.core.MediaAttachment
import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.MediaStream
import app.manubrium.android.core.TICKS_PER_SECOND
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadOptionsTest {
    private fun film(mbps: Double?, width: Int = 3840, height: Int = 2160, seconds: Long = 3600, size: Long? = mbps?.let { (it * 1e6 * seconds / 8).toLong() }, location: String? = null) = Item(
        locationType = location,
        runTimeTicks = seconds * TICKS_PER_SECOND,
        mediaSources = listOf(MediaSource(size = size, bitrate = mbps?.let { (it * 1e6).toLong() }, mediaStreams = listOf(MediaStream(0, "Video", width = width, height = height)))),
    )

    private fun names(items: List<Item>) = downloadOptions(items).map { it.quality?.name ?: "original" }

    private val all = listOf("original") + DOWNLOAD_QUALITIES.map { it.name }

    @Test fun `a big film offers every size`() {
        val options = downloadOptions(listOf(film(40.0)))
        assertEquals(all, options.map { it.quality?.name ?: "original" })
        assertEquals(18_000_000_000, options[0].size)
        assertEquals(40_000_000, options[0].bitrate)
        assertTrue(options[0].exact)
        assertEquals((10e6 * 3600 / 8 * 1.03).toLong(), options[1].size)
        assertEquals(10_000_000, options[1].bitrate)
        assertFalse(options[1].exact)
    }

    @Test fun `only what is clearly smaller`() {
        // 10 Mbps would be bigger than the file, 6 Mbps saves too little
        assertEquals(listOf("original", "720p", "480p", "360p"), names(listOf(film(7.0, 1920, 1080))))
        assertEquals(listOf("original"), names(listOf(film(0.5, 640, 360))))
    }

    @Test fun `no bigger picture than there is`() {
        assertEquals(listOf("original", "720p", "480p", "360p"), names(listOf(film(20.0, 1280, 720))))
        // wide films count by their width
        assertEquals(all, names(listOf(film(20.0, 1920, 800))))
        assertEquals(all, names(listOf(film(20.0, 1916, 796))))
    }

    @Test fun `a mixed season adds up title by title`() {
        val large = film(40.0)
        val small = film(2.0, 1280, 720, seconds = 1800)
        val options = downloadOptions(listOf(large, small, film(40.0, location = "Virtual")))
        assertEquals(18_000_000_000 + 450_000_000, options[0].size)
        assertEquals(((40e6 * 3600 + 2e6 * 1800) / 5400).toLong(), options[0].bitrate)
        val high = options.first { it.quality?.name == "1080p high" }
        // the small one stays at its own 2 Mbps
        assertEquals(((10e6 * 3600 + 2e6 * 1800) / 8 * 1.03).toLong(), high.size)
        assertEquals(high.size, convertedBytes(large, high.quality!!) + convertedBytes(small, high.quality!!))
    }

    @Test fun `unknown is not zero bytes of something`() {
        val noSize = downloadOptions(listOf(film(8.0, size = null)))
        assertEquals(3_600_000_000, noSize[0].size)
        assertFalse(noSize[0].exact)

        val nothing = downloadOptions(listOf(film(40.0), film(null, size = null, seconds = 0)))
        assertEquals(all, nothing.map { it.quality?.name ?: "original" })
        assertTrue(nothing.all { it.size == 0L && !it.exact })
        assertEquals(0, nothing[0].bitrate)
        assertEquals(10_000_000, nothing[1].bitrate)

        assertTrue(downloadOptions(listOf(film(40.0, location = "Virtual"))).isEmpty())
    }

    @Test fun `asks for conversion only`() {
        val body = conversionRequest("u", DOWNLOAD_QUALITIES[2], "m", 3).toString()
        for (part in listOf("\"AllowVideoStreamCopy\":false", "\"AllowAudioStreamCopy\":false", "\"EnableDirectPlay\":false", "\"MaxStreamingBitrate\":3500000", "\"AudioStreamIndex\":3", "\"MaxAudioChannels\":\"2\"")) assertTrue(part, part in body)
        assertTrue("\"Value\":\"720\"" in body && "\"Value\":\"1280\"" in body)
        assertFalse("AudioStreamIndex" in conversionRequest("u", DOWNLOAD_QUALITIES[2], "m", null).jsonObject.keys)
    }

    @Test fun `describes the converted copy`() {
        val original = MediaSource(
            id = "m", container = "mkv", size = 17L shl 30, bitrate = 30_000_000, defaultSubtitleStreamIndex = 4,
            mediaStreams = listOf(
                MediaStream(0, "Video", codec = "hevc", width = 3840, height = 1600, videoRange = "HDR", videoRangeType = "HDR10"),
                MediaStream(1, "Audio", codec = "truehd", channels = 8, language = "eng"),
                MediaStream(2, "Audio", codec = "ac3", channels = 6, language = "spa"),
                MediaStream(3, "Subtitle", codec = "PGSSUB"),
                MediaStream(4, "Subtitle", codec = "subrip", isTextSubtitleStream = true, deliveryMethod = "Embed"),
            ),
            mediaAttachments = listOf(MediaAttachment(5, mimeType = "font/ttf")),
        )
        val copy = convertedSource(original, DOWNLOAD_QUALITIES[2], keptAudio(original, 2), 1000)
        assertEquals("ts", copy.container)
        assertEquals(1000L, copy.size)
        assertEquals(3_500_000L, copy.bitrate)
        assertTrue(copy.supportsDirectPlay)
        assertEquals(listOf(0, 2, 4), copy.mediaStreams.map { it.index })
        val (video, audio, sub) = copy.mediaStreams
        assertEquals(listOf("h264", 1280, 534, "SDR", "SDR"), listOf(video.codec, video.width, video.height, video.videoRange, video.videoRangeType))
        assertEquals(listOf("aac", 2, "Spanish - AAC - Stereo"), listOf(audio.codec, audio.channels, audio.displayTitle))
        assertEquals("External", sub.deliveryMethod)
        assertEquals(2, copy.defaultAudioStreamIndex)
        assertEquals(4, copy.defaultSubtitleStreamIndex)
        assertTrue(copy.mediaAttachments.isEmpty())
        assertEquals(listOf("sub-4", "poster"), extrasFor(Item(id = "i"), copy).map { it.part })
    }

    @Test fun `keeps a sound track that is in the file`() {
        val source = MediaSource(mediaStreams = listOf(MediaStream(0, "Audio", isExternal = true), MediaStream(2, "Audio"), MediaStream(3, "Audio")))
        assertEquals(3, keptAudio(source, 3))
        assertEquals(2, keptAudio(source, 0))
        assertEquals(2, keptAudio(source, null))
        assertNull(keptAudio(MediaSource(), 1))
    }
}
