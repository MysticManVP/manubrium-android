package app.manubrium.android.data

import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.MediaStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WireTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test fun `socket address has no token`() {
        assertEquals("https://films.example/socket?deviceId=abc", socketUrl("https://films.example", "abc").toString())
        assertEquals("http://films.example:8096/jellyfin/socket?deviceId=a%20b", socketUrl("http://films.example:8096/jellyfin/", "a b").toString())
    }

    @Test fun `waits longer after every failed connection`() {
        assertEquals(listOf(2000L, 4000L, 8000L, 16_000L, 32_000L, 60_000L, 60_000L), (0..6).map(::retryDelay))
        assertEquals(60_000L, retryDelay(500))
    }

    @Test fun `reads server times`() {
        assertEquals(1_704_067_200_123, isoMs("2024-01-01T00:00:00.1234567Z"))
        assertEquals(1_704_067_200_000, isoMs("2024-01-01T01:00:00+01:00"))
        assertEquals(1_704_067_200_000, isoMs("2024-01-01T00:00:00"))
        assertNull(isoMs("yesterday"))
        assertNull(isoMs(null))
    }

    @Test fun `takes the token out of addresses`() {
        assertEquals("/v/master.m3u8?a=1&b=2", withoutKey("/v/master.m3u8?a=1&api_key=secret&b=2"))
        assertEquals("/v/1/Stream.srt", withoutKey("/v/1/Stream.srt?ApiKey=secret"))
        assertEquals("/v?b=2", withoutKey("/v?ApiKey=secret&b=2"))
        assertEquals("/v?b=2", withoutKey("/v?b=2&ApiKey=secret"))
        val source = withoutKeys(
            MediaSource(
                transcodingUrl = "/a?ApiKey=secret&TranscodeReasons=AudioCodecNotSupported",
                mediaStreams = listOf(MediaStream(2, deliveryUrl = "/s?ApiKey=secret"), MediaStream(3, deliveryUrl = "https://other.example/s?api_key=theirs", isExternalUrl = true)),
            ),
        )
        assertFalse("secret" in source.toString())
        assertTrue("theirs" in source.toString())
    }

    @Test fun `knows why a file is converted`() {
        assertEquals(listOf("ContainerNotSupported", "AudioCodecNotSupported"), transcodeReasons("/m.m3u8?x=1&TranscodeReasons=ContainerNotSupported,%20AudioCodecNotSupported".replace("%20", "")))
        assertEquals(listOf("A", "B"), transcodeReasons("/m?TranscodeReasons=A%2CB&y=1"))
        assertEquals(emptyList<String>(), transcodeReasons("/m.m3u8"))
        assertTrue(onlyAudio(listOf("AudioCodecNotSupported", "ContainerNotSupported")))
        assertFalse(onlyAudio(listOf("AudioCodecNotSupported", "VideoCodecNotSupported")))
        assertFalse(onlyAudio(emptyList()))
    }

    @Test fun `watch later list shares its place without harming it`() {
        val prefs = json("""{"Id":"x","SortBy":"Name","CustomPrefs":{"watchlist":"[\"a\",\"b\"]","tvhome":null,"other":"1"}}""")
        assertEquals(listOf("a", "b"), readWatchlist(prefs))
        val new = withWatchlist(prefs, listOf("c", "a", "b"))
        assertEquals(json("""{"Id":"x","SortBy":"Name","CustomPrefs":{"watchlist":"[\"c\",\"a\",\"b\"]","tvhome":null,"other":"1"}}"""), new)
        assertEquals(emptyList<String>(), readWatchlist(json("""{"CustomPrefs":{}}""")))
        assertEquals(emptyList<String>(), readWatchlist(json("{}")))
        assertNull(readWatchlist(json("""{"CustomPrefs":{"watchlist":"[broken"}}""")))
        assertNull(readWatchlist(json("""{"CustomPrefs":{"watchlist":"{\"v\":2}"}}""")))
    }

    @Test fun `reads what servers answer on the local network`() {
        val found = readReply("""{"Address":"http://192.0.2.5:8096/","Id":"abc","Name":"Home","EndpointAddress":null}""")
        assertEquals("http://192.0.2.5:8096", found?.address)
        assertEquals("Home", found?.name)
        assertNull(readReply("hello"))
        assertNull(readReply("""{"Address":"javascript:alert(1)","Id":"abc"}"""))
    }
}
