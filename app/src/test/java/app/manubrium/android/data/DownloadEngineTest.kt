package app.manubrium.android.data

import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.Item
import app.manubrium.android.core.MediaSource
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class DownloadEngineTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val seen = CopyOnWriteArrayList<RecordedRequest>()
    private val content = ByteArray(6 * 1024 * 1024) { (it * 7 + (it shr 9)).toByte() }
    private var signedIn = true

    /** Answers video requests its own way; null means normally. */
    private var hook: (from: Int) -> MockResponse? = { null }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                if (!request.target.endsWith("/Download")) return MockResponse(code = if ("missing" in request.target) 404 else 200, body = "extra")
                val from = Regex("bytes=(\\d+)").find(request.headers["Range"].orEmpty())?.groupValues?.get(1)?.toInt() ?: 0
                return hook(from) ?: video(from).build()
            }
        }
        server.start()
    }

    @After fun stop() {
        scope.cancel()
        server.close()
    }

    private fun video(from: Int): MockResponse.Builder = MockResponse.Builder().code(if (from > 0) 206 else 200)
        .addHeader("Last-Modified", "Mon, 01 Jan 2024 00:00:00 GMT")
        .apply { if (from > 0) addHeader("Content-Range", "bytes $from-${content.size - 1}/${content.size}") }
        .body(Buffer().write(content, from, content.size - from))

    private fun root() = File(temp.root, "Videos")
    private fun engine(spare: Long = 0, list: String = "list.json") = DownloadEngine(
        store = File(temp.root, list),
        http = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build(),
        scope = scope,
        folder = { PlainFolder(root(), it.path) },
        access = { if (signedIn) Access(server.url("/").toString(), "secret") else null },
        retryMs = List(5) { 20L },
        spare = spare,
    ).also { it.load() }

    private val movie = SavedDownload(
        id = "d1", account = "a", itemId = "m1", item = Item(id = "m1", name = "Movie"), source = MediaSource(id = "m1"),
        path = listOf("Show", "Movie [d1]"), file = "Movie.mkv",
        extras = listOf(Extra("poster", "/p.jpg", "poster.jpg"), Extra("sub-3", "/missing", "sub-3.srt")),
    )
    private val dir get() = File(root(), "Show/Movie [d1]")

    private suspend fun until(check: () -> Boolean) = withTimeout(10_000) { while (!check()) delay(10) }

    /** The list is saved behind the scenes. Looking too early can get in the way: Windows won't replace an open file. */
    private suspend fun untilSaved(vararg text: String) {
        delay(300)
        until { File(temp.root, "list.json").readText().let { list -> text.all { it in list } } }
    }

    @Test fun `downloads, and deletes only its own files`() = runBlocking {
        val engine = engine()
        signedIn = false
        engine.add(movie)
        assertFalse(engine.add(movie))
        engine.drain()
        assertEquals(DownloadStatus.Waiting, engine.get("d1")?.status)
        signedIn = true
        engine.accountsChanged()
        assertTrue(engine.needsWork())
        engine.drain()
        val done = engine.get("d1")!!
        assertEquals(DownloadStatus.Done, done.status)
        assertEquals(content.size.toLong(), done.size)
        assertEquals(setOf("poster", "video"), done.parts.keys)
        assertArrayEquals(content, File(URI(done.parts.getValue("video"))).readBytes())
        assertTrue(seen.all { it.headers["Authorization"] == "secret" && "secret" !in it.target })
        File(dir, "mine.txt").writeText("keep")
        engine.remove("d1")
        assertEquals(listOf("mine.txt"), dir.list()?.toList())
        assertEquals(emptyList<SavedDownload>(), engine.items.value)
    }

    @Test fun `removes folders it leaves empty`() = runBlocking {
        val engine = engine()
        engine.add(movie)
        engine.drain()
        engine.remove("d1")
        assertTrue(root().isDirectory)
        assertEquals(0, root().list()?.size)
    }

    @Test fun `carries on after a drop, a pause and a restart`() = runBlocking {
        var hold = true
        hook = { from ->
            when {
                from == 0 -> video(0).onResponseBody(SocketEffect.ShutdownConnection).build() // drops halfway
                hold -> video(from).throttleBody(100_000, 100, TimeUnit.MILLISECONDS).build() // slow, to be paused
                else -> null
            }
        }
        val first = engine()
        first.add(movie)
        val work = launch(Dispatchers.Default) { first.drain() }
        until { seen.any { it.headers["Range"] != null } }
        val part = File(dir, "Movie.mkv.part")
        val dropped = part.length()
        until { part.length() > dropped }
        first.pause("d1")
        work.join()
        assertEquals(DownloadStatus.Paused, first.get("d1")?.status)
        val kept = part.length()
        assertTrue(kept in 1 until content.size)
        untilSaved("\"Paused\"")

        hold = false
        val again = engine() // as after restarting the app
        assertEquals(DownloadStatus.Paused, again.get("d1")?.status)
        again.resume("d1")
        again.drain()
        assertEquals(DownloadStatus.Done, again.get("d1")?.status)
        assertArrayEquals(content, File(dir, "Movie.mkv").readBytes())
        assertEquals("bytes=$kept-", seen.last().headers["Range"])
        assertNotNull(seen.last().headers["If-Range"])
    }

    @Test fun `starts over when the file changed`() = runBlocking {
        val engine = engine()
        dir.mkdirs()
        File(dir, "Movie.mkv.part").writeBytes(ByteArray(1000))
        hook = { video(0).build() } // a server answers 200 when If-Range no longer fits
        engine.add(movie.copy(stamp = "\"old\""))
        engine.drain()
        assertEquals("\"old\"", seen.last().headers["If-Range"])
        assertArrayEquals(content, File(dir, "Movie.mkv").readBytes())
    }

    @Test fun `finds the finished file after being closed before it was noted`() = runBlocking {
        dir.mkdirs()
        File(dir, "Movie.mkv").writeBytes(content)
        val engine = engine()
        val size = content.size.toLong()
        engine.add(movie.copy(size = size, received = size))
        engine.drain()
        assertEquals(DownloadStatus.Done, engine.get("d1")?.status)
        assertTrue(seen.none { it.target.endsWith("/Download") })
        // of another length, it isn't this download's
        val other = engine(list = "other.json")
        other.add(movie.copy(size = size + 1, received = size + 1))
        other.drain()
        assertTrue(seen.any { it.target.endsWith("/Download") })
        assertArrayEquals(content, File(dir, "Movie.mkv").readBytes())
    }

    @Test fun `a stopped worker leaves it queued`() = runBlocking {
        hook = { from -> video(from).throttleBody(100_000, 100, TimeUnit.MILLISECONDS).build() }
        val engine = engine()
        engine.add(movie)
        val work = launch(Dispatchers.Default) { engine.drain() }
        until { (File(dir, "Movie.mkv.part").length()) > 0 }
        assertFalse(engine.needsWork())
        work.cancelAndJoin()
        assertEquals(DownloadStatus.Queued, engine.get("d1")?.status)
        assertTrue(engine.needsWork())
    }

    @Test fun `says why it stopped`() = runBlocking {
        val engine = engine()
        hook = { MockResponse(code = 403) }
        engine.add(movie)
        engine.drain()
        assertEquals(DownloadStatus.Error, engine.get("d1")?.status)
        assertTrue("allowed" in engine.get("d1")?.error.orEmpty())
        hook = { MockResponse(code = 500) }
        engine.resume("d1")
        engine.drain()
        assertEquals("The connection to the server was lost.", engine.get("d1")?.error)
        val full = engine(spare = Long.MAX_VALUE / 2, list = "other.json")
        hook = { null }
        full.add(movie)
        full.drain()
        assertEquals("Not enough free disk space.", full.get("d1")?.error)
    }
}
