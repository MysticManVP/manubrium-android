package app.manubrium.android.player

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.NoSampleRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ts.TsExtractor
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Settings
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** How much the viewer has moved the subtitles, read on the playback thread. */
class SubtitleClock {
    @Volatile
    var delayUs = 0L
}

/** The settings a player is built with. A change of these needs a new player. */
data class PlayerSetup(val bufferMB: Int, val passthrough: Boolean, val softwareAudio: Boolean, val matchFrameRate: Boolean, val styledSubs: Boolean) {
    constructor(s: Settings) : this(s.streamBufferMB, s.audioPassthrough, s.softwareAudio, s.matchFrameRate, s.styledSubs)
}

@OptIn(UnstableApi::class)
class BuiltPlayer(val exo: ExoPlayer, val ass: AssHandler?, val setup: PlayerSetup, val bufferBytes: Int) {
    fun release() {
        exo.release()
        ass?.release()
    }
}

@OptIn(UnstableApi::class)
fun buildPlayer(graph: Graph, setup: PlayerSetup, clock: SubtitleClock): BuiltPlayer {
    val app = graph.app
    // The overlay is drawn at the size of the video. 1080p is plenty for text, and keeps slow phones smooth.
    val ass = if (setup.styledSubs) AssHandler(AssRenderType.OVERLAY_CANVAS) else null
    // more than one large key frame, or looking for a place in a .ts file finds no clock to go by
    val extractors = DefaultExtractorsFactory().setTsExtractorTimestampSearchBytes(6000 * TsExtractor.TS_PACKET_SIZE)
    val parsers = ass?.let(::AssSubtitleParserFactory)
    val sources = DefaultMediaSourceFactory(dataSource(graph), earlyTs(if (ass != null && parsers != null) extractors.withAssMkvSupport(parsers, ass) else extractors))
    if (parsers != null) sources.setSubtitleParserFactory(parsers)

    val bufferBytes = bufferBytes(setup.bufferMB)
    val load = DefaultLoadControl.Builder().apply {
        if (bufferBytes > 0) {
            // the size decides; the time is only a ceiling for very small streams
            setBufferDurationsMs(50_000, 1_200_000, 1000, 2000)
            setTargetBufferBytes(bufferBytes)
            setPrioritizeTimeOverSizeThresholds(false)
        }
    }.build()

    val exo = ExoPlayer.Builder(app)
        .setMediaSourceFactory(sources)
        .setRenderersFactory(renderers(app, setup, clock, ass))
        .setLoadControl(load)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setVideoChangeFrameRateStrategy(if (setup.matchFrameRate) C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
        .build()
    ass?.init(exo)
    return BuiltPlayer(exo, ass, setup, bufferBytes)
}

/**
 * A place in a .ts file is found by its clock, not by its key frames, and the picture would stand still
 * until the next one. So reading starts one piece (3 s) earlier; the player skips what is too early.
 */
@OptIn(UnstableApi::class)
internal class EarlyTs(private val ts: TsExtractor) : Extractor by ts {
    // 0 means "from the very start", which needs no looking
    override fun seek(position: Long, timeUs: Long) = ts.seek(position, if (timeUs == 0L) 0L else maxOf(1L, timeUs - 3_200_000))
    override fun getUnderlyingImplementation(): Extractor = ts
}

@OptIn(UnstableApi::class)
private fun earlyTs(factory: ExtractorsFactory) = ExtractorsFactory { factory.createExtractors().map { if (it is TsExtractor) EarlyTs(it) else it }.toTypedArray() }

/** Never more than half of what Android lets the app use. 0 = the player's own choice. */
private fun bufferBytes(mb: Int): Int =
    if (mb <= 0) 0 else minOf(mb.toLong() shl 20, Runtime.getRuntime().maxMemory() / 2, Int.MAX_VALUE.toLong()).toInt()

/** Files, folders and the server. The sign-in goes along only to the account's own server. */
@OptIn(UnstableApi::class)
private fun dataSource(graph: Graph): DefaultDataSource.Factory {
    val network = ResolvingDataSource.Factory(OkHttpDataSource.Factory(graph.http)) { spec ->
        val account = graph.accounts.active.value
        val home = account?.server?.toHttpUrlOrNull()
        val to = spec.uri.toString().toHttpUrlOrNull()
        if (home != null && to != null && home.scheme == to.scheme && home.host == to.host && home.port == to.port) {
            spec.withAdditionalHeaders(mapOf("Authorization" to graph.api.authHeader(account.token, account.deviceId)))
        } else spec
    }
    return DefaultDataSource.Factory(graph.app, network)
}

@OptIn(UnstableApi::class)
private fun renderers(app: Application, setup: PlayerSetup, clock: SubtitleClock, ass: AssHandler?): RenderersFactory {
    val base = object : DefaultRenderersFactory(app) {
        @Suppress("DEPRECATION")
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
            if (setup.passthrough) return super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
            return DefaultAudioSink.Builder().setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES).build()
        }

        override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {
            val own = ArrayList<Renderer>()
            super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, own)
            own.mapTo(out) { DelayedRenderer(it, clock) }
        }
    }
    base.setEnableDecoderFallback(true)
    base.setExtensionRendererMode(if (setup.softwareAudio) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
    if (ass == null) return base
    return RenderersFactory { handler, video, audio, text, metadata -> base.createRenderers(handler, video, audio, text, metadata) + AssClockRenderer(ass, clock) }
}

/** Shows subtitles earlier or later by telling their renderer a different time. */
@OptIn(UnstableApi::class)
private class DelayedRenderer(renderer: Renderer, private val clock: SubtitleClock) : ForwardingRenderer(renderer) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) = super.render(positionUs - clock.delayUs, elapsedRealtimeUs)
}

/** Tells the styled subtitles what time it is. Media3 counts from this offset. */
@OptIn(UnstableApi::class)
private class AssClockRenderer(private val ass: AssHandler, private val clock: SubtitleClock) : NoSampleRenderer() {
    override fun getName() = "AssClock"
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        ass.videoTime = positionUs - OFFSET_US - clock.delayUs
    }

    private companion object {
        const val OFFSET_US = 1_000_000_000_000L
    }
}
