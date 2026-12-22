package app.manubrium.android

import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import androidx.media3.common.MimeTypes
import androidx.test.core.app.ApplicationProvider
import app.manubrium.android.core.*
import app.manubrium.android.player.Trickplay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList
import org.robolectric.shadows.ShadowLooper
import java.nio.ByteBuffer

/**
 * The real app against Jellyfin's public demo server. Only the decoders are pretend. Off unless
 * MANUBRIUM_DEMO=1, because it needs the internet and a server that isn't ours.
 */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w760dp-h360dp-land-xhdpi", application = ManubriumApp::class)
class DemoServerTest {
    private lateinit var graph: Graph
    private val window by lazy { org.robolectric.Robolectric.buildActivity(MainActivity::class.java) }
    private val server = "https://demo.jellyfin.org/stable"

    @Before
    fun open() {
        assumeTrue(System.getenv("MANUBRIUM_DEMO") == "1")
        org.robolectric.shadows.ShadowLog.stream = System.out
        // frames take time, as on a real screen; otherwise an endless animation never lets go
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        decoder("test.avc", MediaFormat.MIMETYPE_VIDEO_AVC, MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder(), 0x8, 0x8000)
        decoder("test.aac", MimeTypes.AUDIO_AAC, MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder(), 2, 0)
        // the notification service can't be bound here
        shadowOf(ApplicationProvider.getApplicationContext<ManubriumApp>()).declareComponentUnbindable(android.content.ComponentName("app.manubrium.android.debug", "app.manubrium.android.player.PlaybackService"))
        graph = ApplicationProvider.getApplicationContext<ManubriumApp>().graph
        run { graph.api.signIn(server, "demo", "") }
        // Android does this by itself when the process starts; here it is up to us
        org.robolectric.Robolectric.setupContentProvider(androidx.startup.InitializationProvider::class.java, "app.manubrium.android.debug.androidx-startup")
        window.setup()
    }

    private fun decoder(name: String, mime: String, caps: MediaCodecInfoBuilder.CodecCapabilitiesBuilder, profile: Int, level: Int) {
        val format = MediaFormat().apply { setString(MediaFormat.KEY_MIME, mime) }
        caps.setMediaFormat(format).setProfileLevels(arrayOf(CodecProfileLevel().apply { this.profile = profile; this.level = level }))
        if (mime.startsWith("video")) caps.setColorFormats(intArrayOf(CodecCapabilities.COLOR_FormatYUV420Flexible))
        ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName(name).setCapabilities(caps.build()).build())
        ShadowMediaCodec.addDecoder(name, ShadowMediaCodec.CodecConfig(100_000, 100_000) { input: ByteBuffer, out: ByteBuffer ->
            input.position(input.limit())
            out.put(ByteArray(8192)) // silence, in whole samples
        })
    }

    @After
    fun close() {
        if (!::graph.isInitialized) return
        graph.playback.close()
        graph.accounts.active.value?.let { run { graph.api.signOut(it) } }
        window.pause().stop().destroy()
    }

    /** Runs a call while the main thread keeps going. */
    private fun <T> run(block: suspend () -> T): T {
        val job = CoroutineScope(Dispatchers.Default).async { runCatching { block() } }
        until("a call to finish") { job.isCompleted }
        return job.getCompleted().getOrThrow()
    }

    private fun until(what: String, seconds: Int = 25, test: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!test()) {
            if (System.nanoTime() > end) fail("Waited for $what. ${if (::graph.isInitialized) graph.playback.state.value.let { "error=${it.error} waiting=${it.waiting} playing=${it.playing} ${it.play?.method} at ${graph.playback.positionMs()}" } else ""}")
            ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
    }

    /** The window as a picture, in the folder named by the environment variable "shots". */
    private fun shoot(name: String) {
        val folder = System.getenv("shots") ?: return
        repeat(30) { ShadowLooper.idleMainLooper(32, java.util.concurrent.TimeUnit.MILLISECONDS) }
        val view = window.get().window.decorView
        val picture = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(picture))
        java.io.File(folder, "$name.png").outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun movie(name: String = "Caminandes: Llamigos") = run { graph.api.items(mapOf("recursive" to true, "includeItemTypes" to "Movie", "searchTerm" to name)) }.items.first()

    @Test
    fun playsAMovieAndSavesThePlace() {
        val movie = movie("Night of the Living Dead") // the server keeps no place in very short films
        graph.playback.open(PlayRequest(movie.id))
        until("direct play") { graph.playback.state.value.let { it.playing || it.error != null } }
        val s = graph.playback.state.value
        assertNull(s.error)
        assertEquals(PlayMethod.DirectPlay, s.play?.method)
        assertTrue("duration ${s.durationMs}", s.durationMs > 60_000)
        graph.playback.seekTo(1_200_000)
        until("the seek") { graph.playback.state.value.playing && graph.playback.positionMs() >= 1_200_000 }

        val frame = run { Trickplay.of(graph, s.item, s.play?.source?.id)!!.at(1_200_000) }
        assertNotNull("trickplay", frame)

        shoot("real-home")
        graph.playback.retry(transcode = true)
        until("the transcode") { graph.playback.state.value.let { it.play?.method == PlayMethod.Transcode && it.playing || it.error != null } }
        assertNull(graph.playback.state.value.error)
        assertTrue("kept the place: ${graph.playback.positionMs()}", graph.playback.positionMs() >= 1_199_000)

        graph.playback.pauseHere()
        val at = graph.playback.positionMs()
        graph.playback.close()
        run { graph.negotiator.settled() }
        val saved = run { graph.api.item(movie.id) }.userData!!.playbackPositionTicks / TICKS_PER_MS
        run { graph.api.setResumePoint(movie.id, 0) }
        assertTrue("saved $saved, was at $at", kotlin.math.abs(saved - at) < 2000)
    }

    @Test
    fun goesToTheNextEpisode() {
        val show = run { graph.api.items(mapOf("recursive" to true, "includeItemTypes" to "Series")) }.items.first()
        val episodes = run { graph.api.episodes(show.id) }.items
        graph.playback.open(PlayRequest(episodes[0].id))
        until("the next episode to be known") { graph.playback.state.value.let { it.next != null && it.playing } }
        assertEquals(episodes[1].id, graph.playback.state.value.next?.id)
        graph.playback.playNext()
        until("the second episode") { graph.playback.state.value.let { it.item?.id == episodes[1].id && it.playing } }
        graph.navigator.showPlayer()
        graph.playback.pauseHere()
        shoot("player-wide")
        org.robolectric.RuntimeEnvironment.setQualifiers("+w360dp-h760dp-port")
        window.configurationChange(window.get().resources.configuration)
        shoot("player-upright")
    }

    /** What a converted download is: the server's pieces in one file, here from two sessions as after a pause. */
    @Test
    fun playsJoinedPieces() {
        val movie = movie()
        val file = java.io.File.createTempFile("joined", ".ts")
        for (pieces in listOf(0..3, 4..7)) {
            val play = run { graph.negotiator.resolve(movie.id, subIndex = -1, force = Negotiator.Force.All, maxBitrate = 1_500_000) }
            fun read(url: okhttp3.HttpUrl) = run {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    graph.http.newCall(okhttp3.Request.Builder().url(url).header("Authorization", graph.api.authHeader()).build()).await().use { it.body.bytes() }
                }
            }
            fun lines(url: okhttp3.HttpUrl) = String(read(url)).lines().filter { it.isNotBlank() && !it.startsWith("#") }
            val master = play.url.toHttpUrl()
            val list = master.resolve(lines(master).first())!!
            val urls = lines(list)
            for (n in pieces) file.appendBytes(read(list.resolve(urls[n])!!))
            run { graph.negotiator.stopEncoding(play.playSessionId) }
        }
        val exo = app.manubrium.android.player.buildPlayer(graph, app.manubrium.android.player.PlayerSetup(Settings()), app.manubrium.android.player.SubtitleClock()).exo
        try {
            exo.setMediaItem(androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(file)), 15_000)
            exo.prepare()
            until("the joined file at 15 s") { exo.playerError != null || exo.playbackState == androidx.media3.common.Player.STATE_READY }
            assertNull(exo.playerError)
            assertTrue("length ${exo.duration}", exo.duration in 23_000..25_000)
            assertTrue("seekable", exo.isCurrentMediaItemSeekable)
            exo.play()
            until("playing on past the join") { exo.currentPosition > 16_500 }
            exo.seekTo(4_000)
            until("the seek back") { exo.playbackState == androidx.media3.common.Player.STATE_READY && exo.currentPosition in 4_000..9_000 }
            assertNull(exo.playerError)
        } finally {
            exo.release()
            file.delete()
        }
    }

    @Test
    fun watchesTogether() {
        until("the live connection") { graph.socket.connected.value }
        val movie = movie()
        run { graph.together.create() }
        try {
            until("the group") { graph.together.inGroup }
            graph.together.play(listOf(movie.id))
            until("the group to start") { graph.playback.state.value.let { it.item?.id == movie.id && it.playing } }
            graph.playback.togglePlay()
            until("the pause") { !graph.playback.state.value.playing }
            graph.playback.seekTo(30_000)
            until("the seek") { graph.playback.positionMs() in 29_000..32_000 }
            graph.playback.togglePlay()
            until("going on") { graph.playback.state.value.playing }
        } finally {
            run { graph.together.leave() }
        }
        assertFalse(graph.together.inGroup)
        graph.playback.close()
        run { graph.api.setResumePoint(movie.id, 0) }
    }
}
