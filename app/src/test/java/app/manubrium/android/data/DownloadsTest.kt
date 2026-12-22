package app.manubrium.android.data

import app.manubrium.android.core.Item
import app.manubrium.android.core.MediaAttachment
import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.MediaStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadsTest {
    @Test fun `safe names`() {
        assertEquals("A B C D", safeName("A: B/C\\D?"))
        assertEquals("_", safeName(".."))
        assertEquals("_CON", safeName("CON"))
        assertEquals("ends", safeName("ends. "))
        assertEquals(100, safeName("x".repeat(300)).length)
        assertEquals("_", safeName(null))
    }

    @Test fun `titles and ids`() {
        assertEquals("S01E02 Pilot", downloadTitle(Item(type = "Episode", name = "Pilot", parentIndexNumber = 1, indexNumber = 2)))
        assertEquals("Film (1999)", downloadTitle(Item(type = "Movie", name = "Film", productionYear = 1999)))
        assertEquals(24, downloadId("a", "b").length)
        assertEquals(downloadId("a", "b"), downloadId("a", "b"))
    }

    private fun sub(i: Int, codec: String, method: String, text: Boolean = true, url: String? = null) =
        MediaStream(i, "Subtitle", codec = codec, deliveryMethod = method, isTextSubtitleStream = text, deliveryUrl = url)

    private val item = Item(id = "e1", type = "Episode", seriesId = "s1", seriesPrimaryImageTag = "t")
    private val source = MediaSource(
        id = "m1",
        mediaStreams = listOf(
            MediaStream(0, "Video"), sub(2, "subrip", "Embed"), sub(3, "ass", "External"), sub(4, "subrip", "External"),
            sub(5, "PGSSUB", "External", text = false, url = "/Videos/e1/m1/Subtitles/5/0/Stream.pgssub?ApiKey=secret"), sub(6, "webvtt", "External"),
        ),
        mediaAttachments = listOf(MediaAttachment(7, mimeType = "application/x-truetype-font"), MediaAttachment(8, mimeType = "image/png")),
    )

    @Test fun `saves what is not in the file, in its own form`() {
        val extras = extrasFor(item, source)
        assertEquals(listOf("ass-3", "sub-4", "sub-5", "sub-6", "font-7", "poster"), extras.map { it.part })
        assertEquals(listOf("ass-3.ass", "sub-4.srt", "sub-5.sup", "sub-6.vtt", "font-7.font", "poster.jpg"), extras.map { it.file })
        assertFalse(extras.any { "secret" in it.path })
        assertEquals("/Items/s1/Images/Primary?fillWidth=400&quality=90&format=Jpg", extras.last().path)
    }

    @Test fun `plays with the saved subtitles`() {
        val offline = offlineSource(source, mapOf("ass-3" to "file:///3.ass", "sub-4" to "file:///4.srt"))
        assertEquals(listOf(0, 2, 3, 4), offline.mediaStreams.map { it.index })
        assertEquals("Embed", offline.mediaStreams[1].deliveryMethod)
        assertEquals("file:///3.ass", offline.mediaStreams[2].deliveryUrl)
        assertEquals("file:///4.srt", offline.mediaStreams[3].deliveryUrl)
    }

    @Test fun `a converted copy saves and plays only text subtitles`() {
        val converted = convertedSource(source, DOWNLOAD_QUALITIES.last(), null, 0)
        val extras = extrasFor(item, converted)
        // no pictures of words; fonts because one subtitle is styled
        assertEquals(listOf("sub-2", "ass-3", "sub-4", "sub-6", "font-7", "poster"), extras.map { it.part })
        val offline = offlineSource(converted, mapOf("sub-2" to "file:///2.srt"))
        assertEquals(listOf(0, 2), offline.mediaStreams.map { it.index })
        assertEquals("External", offline.mediaStreams[1].deliveryMethod)
    }

    @Test fun `next downloaded episode`() {
        fun episode(show: String, season: Int, number: Int) = Item(id = "$show$season$number", type = "Episode", seriesId = show, parentIndexNumber = season, indexNumber = number)
        val all = listOf(episode("a", 2, 1), episode("a", 1, 9), episode("b", 1, 2), episode("a", 1, 1))
        assertEquals("a19", nextEpisode(episode("a", 1, 1), all)?.id)
        assertEquals("a21", nextEpisode(episode("a", 1, 9), all)?.id)
        assertNull(nextEpisode(episode("a", 2, 1), all))
        assertNull(nextEpisode(Item(type = "Movie"), all))
    }
}
