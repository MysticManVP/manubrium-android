package app.manubrium.android.data

import app.manubrium.android.core.DownloadQuality
import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.Item
import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.ServerException
import app.manubrium.android.core.SignedOutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class ConvertedDownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val seen = CopyOnWriteArrayList<RecordedRequest>()
    private val stopped = CopyOnWriteArrayList<String?>()
    private val started = CopyOnWriteArrayList<String>()
    private var signedIn = true
    private var count = 25
    private var convertError: IOException? = null

    /** Answers a piece its own way; null means normally. */
    private var hook: (session: String, n: Int) -> MockResponse? = { _, _ -> null }
    private var subtitle: (name: String) -> MockResponse = { MockResponse(body = it) }
    private var master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nmain.m3u8?ApiKey=topsecret&s=SESSION\n"
    private var media: () -> String = {
        "#EXTM3U\n" + (0 until count).joinToString("") { "#EXTINF:3.0,\nhls1/main/$it.ts?api_key=topsecret&s=SESSION\n" } + "#EXT-X-ENDLIST\n"
    }

    private fun bytes(n: Int) = ByteArray(50_000 + n * 1000) { (it * 7 + n).toByte() }
    private fun whole() = (0 until count).map(::bytes).reduce(ByteArray::plus)
    private fun piece(n: Int): MockResponse.Builder = MockResponse.Builder().body(Buffer().write(bytes(n)))
    private fun slow(n: Int): MockResponse = piece(n).throttleBody(5_000, 100, TimeUnit.MILLISECONDS).build()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                val session = request.url.queryParameter("s").orEmpty()
                val name = request.url.pathSegments.last()
                return when {
                    "Subtitles" in request.target -> subtitle(name)
                    name == "master.m3u8" -> MockResponse(body = master.replace("SESSION", session))
                    name == "main.m3u8" -> MockResponse(body = media().replace("SESSION", session))
                    else -> name.removeSuffix(".ts").toInt().let { hook(session, it) ?: piece(it).build() }
                }
            }
        }
        server.start()
    }

    @After fun stop() {
        // whatever happened, nothing is left converting
        assertEquals(started.toList(), stopped.toList())
        scope.cancel()
        server.close()
    }

    private fun engine(spare: Long = 0, list: String = "list.json") = DownloadEngine(
        store = File(temp.root, list),
        http = OkHttpClient.Builder().readTimeout(100, TimeUnit.MILLISECONDS).build(),
        scope = scope,
        folder = { PlainFolder(File(temp.root, "Videos"), it.path) },
        access = { if (signedIn) Access(server.url("/").toString(), "header") else null },
        convert = {
            convertError?.let { e -> throw e }
            val session = "s${started.size + 1}"
            started += session
            Conversion("/videos/m1/master.m3u8?s=$session", session)
        },
        stopConverting = { _, session -> stopped += session },
        retryMs = List(3) { 20L },
        spare = spare,
        pieceTimeoutMs = 2000,
        extraTimeoutMs = 2000,
    ).also { it.load() }

    private val movie = SavedDownload(
        id = "d1", account = "a", itemId = "m1", item = Item(id = "m1", name = "Movie"), source = MediaSource(id = "m1"),
        path = listOf("Movie"), file = "Movie.ts", size = 1000, quality = DownloadQuality("720p", 720, 4_000_000),
    )
    private val part get() = File(temp.root, "Videos/Movie/Movie.ts.part")
    private val file get() = File(temp.root, "Videos/Movie/Movie.ts")
    private fun asked() = seen.map { it.url.pathSegments.last() }.filter { it.endsWith(".ts") }.map { it.removeSuffix(".ts").toInt() }

    private suspend fun until(check: () -> Boolean) = withTimeout(10_000) { while (!check()) delay(5) }

    /** The list is saved behind the scenes. Looking too early can get in the way: Windows won't replace an open file. */
    private suspend fun untilSaved(vararg text: String) {
        delay(300)
        until { File(temp.root, "list.json").readText().let { list -> text.all { it in list } } }
    }

    private fun assertDone(engine: DownloadEngine) {
        val done = engine.get("d1")!!
        assertEquals(done.error, DownloadStatus.Done, done.status)
        assertArrayEquals(whole(), file.readBytes())
        assertEquals(listOf(count, count), listOf(done.pieces, done.piecesTotal))
        assertEquals(listOf(file.length(), file.length()), listOf(done.size, done.received))
        assertFalse(part.exists())
    }

    @Test fun `joins all pieces and never sends a key`() = runBlocking {
        // longer than the usual timeout: the encoder is starting
        hook = { _, n -> if (n == 0) piece(0).headersDelay(500, TimeUnit.MILLISECONDS).build() else null }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertDone(engine)
        assertEquals((0 until count).toList(), asked())
        assertEquals(1, started.size)
        assertTrue(seen.all { it.headers["Authorization"] == "header" && "topsecret" !in it.target })
    }

    @Test fun `guesses the size from the pieces so far`() = runBlocking {
        hook = { _, n -> if (n == 5 || n == 22) slow(n) else null }
        val engine = engine()
        engine.add(movie.copy(size = 9_000_000))
        val work = launch(Dispatchers.Default) { engine.drain() }
        until { engine.get("d1")!!.pieces == 5 }
        assertEquals(9_000_000L, engine.get("d1")!!.size)
        until { engine.get("d1")!!.pieces == 22 }
        val received = (0 until 22).sumOf { bytes(it).size.toLong() }
        assertEquals(received, engine.get("d1")!!.received)
        assertEquals(received / 22 * count, engine.get("d1")!!.size)
        work.join()
        assertDone(engine)
    }

    @Test fun `pauses in the middle of a piece and goes on after a restart`() = runBlocking {
        hook = { _, n -> if (n == 12) slow(n) else null }
        val first = engine()
        first.add(movie)
        val work = launch(Dispatchers.Default) { first.drain() }
        val kept = (0 until 12).sumOf { bytes(it).size.toLong() }
        until { part.length() > kept }
        first.pause("d1")
        work.join()
        val paused = first.get("d1")!!
        assertEquals(DownloadStatus.Paused, paused.status)
        assertEquals(12, paused.pieces)
        assertEquals(kept, paused.received)
        assertTrue(part.length() > kept) // torn
        assertEquals(listOf<String?>("s1"), stopped.toList())
        untilSaved("\"Paused\"", "\"pieces\":12")

        hook = { _, _ -> null }
        seen.clear()
        val again = engine()
        again.resume("d1")
        again.drain()
        assertDone(again)
        assertEquals((12 until count).toList(), asked())
        assertEquals(2, started.size)
    }

    @Test fun `a stopped worker stops the conversion`() = runBlocking {
        hook = { _, n -> if (n == 2) slow(n) else null }
        val engine = engine()
        engine.add(movie)
        val work = launch(Dispatchers.Default) { engine.drain() }
        until { asked().lastOrNull() == 2 }
        work.cancelAndJoin()
        assertEquals(DownloadStatus.Queued, engine.get("d1")?.status)
        assertEquals(1, stopped.size)
        assertTrue(engine.needsWork())
        hook = { _, _ -> null }
        engine.drain()
        assertDone(engine)
    }

    /** What the server never made is left out, and the download is done. */
    private fun assertDoneWithout(engine: DownloadEngine, left: Int) {
        val done = engine.get("d1")!!
        assertEquals(done.error, DownloadStatus.Done, done.status)
        assertArrayEquals((0 until count - left).map(::bytes).reduce(ByteArray::plus), file.readBytes())
        assertEquals(listOf(count, count), listOf(done.pieces, done.piecesTotal))
        assertEquals(listOf(file.length(), file.length()), listOf(done.size, done.received))
    }

    @Test fun `does without a last piece that was never made`() = runBlocking {
        hook = { _, n -> if (n == count - 1) MockResponse(code = 404) else null }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertDoneWithout(engine, 1)
        assertEquals(2, started.size) // a fresh session was asked too
    }

    @Test fun `does without the last two pieces`() = runBlocking {
        hook = { _, n -> if (n == count - 2) MockResponse(code = 500) else if (n == count - 1) MockResponse(body = "") else null }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertDoneWithout(engine, 2)
        assertEquals(2, started.size)
    }

    @Test fun `a last piece that only came late is kept`() = runBlocking {
        hook = { session, n -> if (session == "s1" && n == count - 1) MockResponse(code = 500) else null }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertDone(engine)
    }

    @Test fun `a hole near the end is a failure`() = runBlocking {
        for (hole in listOf(2, 3)) {
            hook = { _, n -> if (n == count - hole) MockResponse(code = 404) else null }
            val engine = engine(list = "hole$hole.json")
            engine.add(movie)
            engine.drain()
            assertEquals(DownloadStatus.Error, engine.get("d1")?.status)
            assertEquals(count - hole, engine.get("d1")?.pieces)
        }
    }

    @Test fun `nothing at all is a failure`() = runBlocking {
        count = 2
        hook = { _, _ -> MockResponse(code = 404) }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertEquals(DownloadStatus.Error, engine.get("d1")?.status)
    }

    @Test fun `fetches slow subtitles after the video`() = runBlocking {
        subtitle = { MockResponse.Builder().body(it).headersDelay(400, TimeUnit.MILLISECONDS).build() }
        val engine = engine()
        engine.add(movie.copy(extras = (1..2).map { Extra("sub-$it", "/Videos/m1/Subtitles/$it.srt", "sub-$it.srt") }))
        engine.drain()
        assertDone(engine)
        assertEquals(setOf("sub-1", "sub-2", "video"), engine.get("d1")!!.parts.keys)
        assertEquals("2.srt", File(file.parentFile, "sub-2.srt").readText())
        assertEquals(listOf("1.srt", "1.srt", "2.srt"), seen.map { it.url.pathSegments.last() }.filter { it.endsWith(".srt") }) // the second isn't waited for twice
    }

    @Test fun `finds the finished file after being closed before it was noted`() = runBlocking {
        count = 3
        file.parentFile!!.mkdirs()
        file.writeBytes(whole())
        val size = file.length()
        val engine = engine()
        engine.add(movie.copy(pieces = 3, piecesTotal = 3, received = size, size = size))
        engine.drain()
        assertDone(engine)
        assertEquals(0, seen.size)
        assertTrue("video" in engine.get("d1")!!.parts)
    }

    @Test fun `asks whether the sign-in still counts after a 401`() = runBlocking {
        hook = { _, n -> if (n == 4) { convertError = SignedOutException(); MockResponse(code = 401) } else null }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertEquals(DownloadStatus.Waiting, engine.get("d1")?.status)
        assertEquals(4, engine.get("d1")?.pieces)
    }

    @Test fun `takes a new session when the old one is gone, stalls or breaks off`() = runBlocking {
        hook = { session, n ->
            when {
                session == "s1" && n == 3 -> MockResponse(code = 404)
                session == "s2" && n == 5 -> MockResponse(code = 500)
                session == "s3" && n == 7 -> piece(n).onResponseBody(SocketEffect.ShutdownConnection).build()
                session == "s4" && n == 9 -> piece(n).headersDelay(4, TimeUnit.SECONDS).build()
                else -> null
            }
        }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertDone(engine)
        assertEquals(5, started.size)
        assertEquals(1, asked().count { it == 2 }) // nothing twice
    }

    @Test fun `gives up without progress`() = runBlocking {
        hook = { _, n -> if (n == 3) MockResponse(code = 400) else null }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertEquals("The connection to the server was lost.", engine.get("d1")?.error)
        assertEquals(3, engine.get("d1")?.pieces)
        assertEquals(4, started.size) // the one that got somewhere and one for each wait
    }

    @Test fun `starts over when the pieces are cut differently`() = runBlocking {
        hook = { session, n -> if (session == "s1" && n == 6) { count = 8; MockResponse(code = 404) } else null }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertDone(engine)
        assertEquals((0..6) + (0..7), asked())
    }

    @Test fun `starts over when the file lost some of its pieces`() = runBlocking {
        part.parentFile!!.mkdirs()
        part.writeBytes(ByteArray(10))
        val engine = engine()
        engine.add(movie.copy(pieces = 2, piecesTotal = count, received = 101_000))
        engine.drain()
        assertDone(engine)
    }

    @Test fun `only the last step was missing`() = runBlocking {
        count = 2
        part.parentFile!!.mkdirs()
        part.writeBytes(whole() + 1)
        val engine = engine()
        engine.add(movie.copy(pieces = 2, piecesTotal = 2, received = whole().size.toLong()))
        engine.drain()
        assertDone(engine)
        assertEquals(0, started.size)
    }

    @Test fun `waits after signing out`() = runBlocking {
        hook = { _, n -> if (n == 4) { signedIn = false; MockResponse(code = 401) } else null }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertEquals(DownloadStatus.Waiting, engine.get("d1")?.status)
        assertEquals(4, engine.get("d1")?.pieces)
        signedIn = true
        hook = { _, _ -> null }
        engine.accountsChanged()
        engine.drain()
        assertDone(engine)
    }

    @Test fun `says why it stopped`() = runBlocking {
        hook = { _, _ -> MockResponse(code = 403) }
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertTrue("allowed" in engine.get("d1")?.error.orEmpty())
        convertError = ServerException(404, "Not found")
        engine.resume("d1")
        engine.drain()
        assertEquals("This title is no longer on the server.", engine.get("d1")?.error)
        convertError = null
        val full = engine(spare = Long.MAX_VALUE / 2, list = "other.json")
        full.add(movie)
        full.drain()
        assertEquals("Not enough free disk space.", full.get("d1")?.error)
    }

    @Test fun `an empty playlist is no download`() = runBlocking {
        count = 0
        val engine = engine()
        engine.add(movie)
        engine.drain()
        assertEquals("The server couldn't convert this title.", engine.get("d1")?.error)
        assertFalse(file.exists())
    }

    @Test fun `stays on the account's server`() = runBlocking {
        val normal = media
        val other = MockWebServer().apply { start() }
        val engine = engine()
        engine.add(movie)
        fun refused() = runBlocking {
            engine.resume("d1")
            engine.drain()
            assertTrue("another address" in engine.get("d1")?.error.orEmpty())
        }
        media = { "#EXTM3U\n#EXTINF:3,\n${other.url("/0.ts")}\n#EXT-X-ENDLIST\n" }
        refused()
        media = normal
        master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n//elsewhere.example/main.m3u8\n"
        refused()
        assertEquals(0, other.requestCount)
        other.close()
    }

    @Test fun `reads playlists carefully`() {
        val hls = HlsPlaylist("https://host.example/jelly/")
        val at = hls.address("/videos/1/master.m3u8?ApiKey=k&a=1")
        assertEquals("https://host.example/jelly/videos/1/master.m3u8?a=1", at.toString())
        fun fails(block: () -> Unit) = assertTrue(runCatching(block).exceptionOrNull() is IOException)
        fails { hls.address("@evil.example/x") }
        fails { hls.address("https://evil.example/x") }
        fun list(line: String) = "#EXTM3U\r\n$line\r\n#EXT-X-ENDLIST\r\n"
        assertEquals("https://host.example/jelly/videos/1/a.ts?b=2", hls.pieces(list("a.ts?b=2&api_key=k"), at).single().toString())
        for (bad in listOf("http://host.example/jelly/a.ts", "https://host.example:8443/jelly/a.ts", "/other/a.ts", "../../../a.ts", "file:///a.ts", "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\na.ts", "#EXT-X-MAP:URI=\"i.mp4\"\na.mp4")) fails { hls.pieces(list(bad), at) }
        fails { hls.pieces("#EXTM3U\na.ts\n", at) } // cut off
        fails { hls.pieces("<html>", at) }
        assertEquals(null, hls.variant(list("a.ts"), at))
    }

    @Test fun `loads a list from before converted copies`() {
        File(temp.root, "list.json").writeText(
            """[{"id":"d1","account":"a","itemId":"m1","item":{"Id":"m1","Name":"Movie"},"source":{"Id":"m1"},"size":5,"received":3,"status":"Paused","file":"Movie.mkv"}]""",
        )
        val old = engine().get("d1")!!
        assertEquals(null, old.quality)
        assertEquals(listOf(0, 0), listOf(old.pieces, old.piecesTotal))
        assertEquals(DownloadStatus.Paused, old.status)
        assertEquals(3L, old.received)
    }
}
