package app.manubrium.android

import app.manubrium.android.core.*
import app.manubrium.android.data.QueueStore
import app.manubrium.android.player.chaptersOf
import app.manubrium.android.player.speedLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class CoreTest {
    @Test
    fun readsWhatTheServerSends() {
        val item = JellyfinApi.decode<Item>(
            """{"Id":"a","Name":"X","Type":"Episode","ParentIndexNumber":1,"IndexNumber":3,"UserData":{"PlaybackPositionTicks":50,"Played":false},"RunTimeTicks":100,
            "ImageTags":{"Primary":"t"},"Trickplay":{"src":{"320":{"Width":320,"Height":180,"TileWidth":10,"TileHeight":10,"ThumbnailCount":90,"Interval":10000}}},"Unknown":[1],"Genres":null}""",
        )
        assertEquals("S1:E3", episodeLabel(item))
        assertEquals(50.0, progressOf(item), 0.0)
        assertEquals(90, item.trickplay!!["src"]!!["320"]!!.thumbnailCount)
        assertTrue(item.genres.isEmpty())
    }

    @Test
    fun reportsLeaveOutWhatIsUnknown() {
        val json = JellyfinJson.encodeToString(PlaybackReport.serializer(), PlaybackReport("i", "m", "p", 10, false, false, 50, "DirectPlay", audioStreamIndex = 1))
        assertTrue(json, "\"PositionTicks\":10" in json && "\"AudioStreamIndex\":1" in json && "Subtitle" !in json)
    }

    @Test
    fun skipTimes() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        // saved when one number did both ways
        context.getSharedPreferences("settings", 0).edit().putString("settings", """{"seekStepSec":30}""").commit()
        val old = SettingsStore(context).now
        assertEquals(30 to 30, old.skipBackSec to old.skipForwardSec)
        for (s in listOf(Settings(), old.copy(skipBackSec = 5), old.copy(skipForwardSec = 10), Settings(skipBackSec = 5, skipForwardSec = 60))) {
            SettingsStore(context).update { s }
            assertEquals(s, SettingsStore(context).now)
        }
        val s = Settings(skipBackSec = 5, skipForwardSec = 45)
        assertEquals(listOf(-5_000L, 45_000L), listOf(s.skipMs(false), s.skipMs(true)))
        // held down
        assertEquals(listOf(-30_000L, 45_000L, 60_000L), listOf(s.skipMs(false, 7), s.skipMs(true, 7), s.skipMs(true, 21)))
    }

    @Test
    fun formatsTimes() {
        assertEquals("1h 42m", runtime(102 * 60 * TICKS_PER_SECOND))
        assertEquals("42m", runtime(42 * 60 * TICKS_PER_SECOND))
        assertEquals("1:02:09", clock(3_729_000))
        assertEquals("4:07", clock(247_000))
        assertEquals("0:00", clock(-5))
        assertEquals("1.25×", speedLabel(1.25f))
        assertEquals("2×", speedLabel(2f))
    }

    @Test
    fun badges() {
        val item = Item(mediaStreams = listOf(
            MediaStream(type = "Video", codec = "hevc", width = 3840, height = 1600, videoRangeType = "DOVIWithHDR10"),
            MediaStream(index = 1, type = "Audio", codec = "eac3", channels = 6, isDefault = true),
        ))
        assertEquals(listOf("4K", "Dolby Vision", "HEVC", "EAC3 5.1"), mediaBadges(item))
    }

    @Test
    fun aTypedAddressMeansHttps() {
        assertEquals("https://films.example", JellyfinApi.normalizeServer(" films.example/ "))
        assertEquals("http://10.0.0.2:8096", JellyfinApi.normalizeServer("http://10.0.0.2:8096//"))
    }

    @Test
    fun queue() {
        val q = QueueStore()
        q.set(listOf("a", "b"))
        q.add(listOf("x"), afterId = "a")
        assertEquals(listOf("a", "x", "b"), q.ids.value)
        assertEquals("x", q.at("a", 1))
        assertNull(q.at("b", 1))
        assertNull(q.at("nope", 1))
        q.move(2, 0)
        assertEquals(listOf("b", "a", "x"), q.ids.value)
    }

    @Test
    fun oneChapterIsNoChapter() {
        assertTrue(chaptersOf(Item(chapters = listOf(Chapter(0, "All")))).isEmpty())
        assertEquals("Chapter 2", chaptersOf(Item(chapters = listOf(Chapter(0, "One"), Chapter(TICKS_PER_SECOND, "")))).last().name)
    }

    @Test
    fun cacheReusesAndRefreshes() = runTest(UnconfinedTestDispatcher()) {
        var now = 0L
        var fetched = 0
        val cache = MemoryCache(CoroutineScope(coroutineContext)) { now }
        suspend fun get() = cache.load("item:1", 1000) { ++fetched }
        assertEquals(1, get())
        assertEquals(1, get())
        cache.touch("1")
        assertEquals(1, cache.peek<Int>("item:1"))
        assertEquals(2, get())
        now = 5000
        assertEquals(3, get())
    }

    @Test
    fun warnsOnlyWhereAPasswordCouldBeRead() {
        for (safe in listOf("https://films.example", "http://192.168.1.5:8096", "http://10.1.2.3", "http://172.20.0.4", "http://100.101.102.103:8096", "http://nas:8096", "http://nas.local", "http://box.tail1.ts.net", "http://[fd00::1]:8096"))
            assertFalse(safe, JellyfinApi.isExposed(safe))
        for (open in listOf("http://films.example", "http://8.8.8.8:8096", "http://172.32.0.1", "http://100.128.0.1", "http://local.example", "http://[2001:db8::1]")) assertTrue(open, JellyfinApi.isExposed(open))
    }

    @Test
    fun aPasswordNeverFollowsARedirect() = runTest {
        val elsewhere = MockWebServer().apply { start() }
        val web = MockWebServer().apply {
            enqueue(MockResponse.Builder().code(308).addHeader("Location", elsewhere.url("/Users/AuthenticateByName")).build())
            start()
        }
        val api = JellyfinApi(OkHttpClient(), object : Accounts {
            override val all = MutableStateFlow(emptyList<Account>())
            override val active = MutableStateFlow<Account?>(null)
            override fun signIn(account: Account) = Unit
            override fun switchTo(key: String) = Unit
            override fun updateActive(change: (Account) -> Account) = Unit
            override fun forget(key: String) = Unit
            override fun deviceIdForSignIn() = "device"
        })
        val error = runCatching { api.signIn(web.url("/").toString().trimEnd('/'), "robin", "secret") }.exceptionOrNull()
        assertEquals(308, (error as ServerException).status)
        assertEquals(0, elsewhere.requestCount)

        // looking for a server does follow, and remembers where it ended up
        web.enqueue(MockResponse.Builder().code(302).addHeader("Location", elsewhere.url("/jelly/System/Info/Public")).build())
        elsewhere.enqueue(MockResponse.Builder().body("""{"Id":"x","ServerName":"Films","Version":"12.4.0"}""").build())
        val (address, info) = api.findServer(web.url("/").toString().trimEnd('/'))
        assertEquals(elsewhere.url("/jelly").toString(), address)
        assertEquals("Films", info.serverName)
        web.close()
        elsewhere.close()
    }
}
