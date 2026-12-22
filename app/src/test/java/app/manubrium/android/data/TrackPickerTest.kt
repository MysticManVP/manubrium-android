package app.manubrium.android.data

import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.MediaStream
import app.manubrium.android.core.Settings
import app.manubrium.android.core.TrackChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackPickerTest {
    private fun audio(i: Int, lang: String?, default: Boolean = false, title: String? = null) = MediaStream(i, "Audio", language = lang, isDefault = default, title = title)
    private fun sub(i: Int, lang: String?, title: String? = null, forced: Boolean = false, text: Boolean = true) =
        MediaStream(i, "Subtitle", language = lang, title = title, isForced = forced, isTextSubtitleStream = text)

    private val anime = MediaSource(
        defaultAudioStreamIndex = 1, defaultSubtitleStreamIndex = 5,
        mediaStreams = listOf(
            audio(1, "jpn", default = true), audio(2, "eng"),
            sub(3, "eng", "Signs", forced = true), sub(4, "eng", text = false), sub(5, "eng", "English SDH"), sub(6, "eng", "Full"), sub(7, "spa"),
        ),
    )

    @Test fun `languages match by code, then by title`() {
        assertTrue(matchesLanguage(audio(1, "en"), "eng"))
        assertTrue(matchesLanguage(audio(1, "zho"), "chi"))
        assertTrue(matchesLanguage(audio(1, "und", title = "Japanese 2.0"), "jpn"))
        assertTrue(matchesLanguage(audio(1, null, title = "German DTS"), "ger"))
        assertFalse(matchesLanguage(audio(1, "fre", title = "English commentary"), "eng"))
        assertFalse(matchesLanguage(audio(1, "eng"), ""))
        assertFalse(matchesLanguage(null, "eng"))
    }

    @Test fun `picks by subtitle mode`() {
        assertEquals(TrackChoice(2, 6), pickTracks(anime, Settings()))
        assertEquals(TrackChoice(2, 3), pickTracks(anime, Settings(subMode = "smart")))
        assertEquals(TrackChoice(1, 6), pickTracks(anime, Settings(audioLang = "jpn", subMode = "smart")))
        assertEquals(TrackChoice(2, 3), pickTracks(anime, Settings(subMode = "forced")))
        assertEquals(TrackChoice(2, -1), pickTracks(anime, Settings(subMode = "off")))
        assertEquals(TrackChoice(1, 5), pickTracks(anime, Settings(audioLang = "", subLang = "")))
        assertEquals(TrackChoice(1, -1), pickTracks(anime, Settings(audioLang = "kor", subLang = "kor")))
        assertEquals(TrackChoice(null, -1), pickTracks(MediaSource(), Settings()))
    }

    @Test fun `remembers a show's tracks`() {
        val pick = TrackChoice(2, 6)
        val streams = anime.mediaStreams
        assertEquals(6, findTrack(streams.filter { it.isSubtitle }, SavedTrack("eng", "full"))?.index)
        assertEquals(3, findTrack(streams.filter { it.isSubtitle }, SavedTrack("eng", "gone", forced = true))?.index)
        assertNull(findTrack(streams, SavedTrack("kor")))
        assertEquals(pick, forShow(null, anime, pick))
        assertEquals(TrackChoice(1, -1), forShow(ShowTracks(SavedTrack("jpn"), SavedTrack(off = true)), anime, pick))
        assertEquals(TrackChoice(2, 7), forShow(ShowTracks(sub = SavedTrack("spa")), anime, pick))
        assertEquals(pick, forShow(ShowTracks(SavedTrack("kor"), SavedTrack("kor")), anime, pick))
    }
}
