package app.manubrium.android.data

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.manubrium.android.core.Graph
import app.manubrium.android.core.JellyfinJson
import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.Negotiator
import app.manubrium.android.core.PlayMethod
import app.manubrium.android.core.PlaySource
import app.manubrium.android.core.PlaybackInfo
import app.manubrium.android.core.PlaybackReport
import app.manubrium.android.core.SignedOutException
import app.manubrium.android.core.quietly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import java.io.IOException

private val KEY_PART = Regex("(?<=[?&])api_?key=[^&#]*&?", RegexOption.IGNORE_CASE)

/** The server puts the token in the addresses it makes. The player sends it in a header, so it can go. */
internal fun withoutKey(url: String): String = url.replace(KEY_PART, "").trimEnd('?', '&')

internal fun withoutKeys(source: MediaSource) = source.copy(
    transcodingUrl = source.transcodingUrl?.let(::withoutKey),
    mediaStreams = source.mediaStreams.map { s -> if (s.isExternalUrl == true) s else s.copy(deliveryUrl = s.deliveryUrl?.let(::withoutKey)) },
    mediaAttachments = source.mediaAttachments.map { it.copy(deliveryUrl = it.deliveryUrl?.let(::withoutKey)) },
)

/** Why a source is converted, from its address. */
internal fun transcodeReasons(url: String): List<String> =
    Regex("[?&]TranscodeReasons=([^&#]*)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)
        ?.replace("%2C", ",", ignoreCase = true)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

/** Only the sound needs converting, so the server copies the picture untouched. */
internal fun onlyAudio(reasons: List<String>) = reasons.isNotEmpty() && reasons.all { it.startsWith("Audio") || it == "ContainerNotSupported" }

/** Direct play, then direct stream, then converting. */
class PlayNegotiator(private val graph: Graph) : Negotiator {
    private var stopping: Job? = null

    private fun limit(): Long {
        val settings = graph.settings.now
        val network = graph.app.getSystemService(ConnectivityManager::class.java)
        val mobile = network?.getNetworkCapabilities(network.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        return if (mobile && settings.maxBitrateMobile > 0) settings.maxBitrateMobile else settings.maxBitrate
    }

    override suspend fun resolve(
        itemId: String,
        startTicks: Long,
        audioIndex: Int?,
        subIndex: Int?,
        mediaSourceId: String?,
        force: Negotiator.Force,
        maxBitrate: Long,
        burnImages: Boolean,
    ): PlaySource {
        val account = graph.accounts.active.value ?: throw SignedOutException()
        val profile = withContext(Dispatchers.Default) { graph.device.profile(graph.settings.now, burnImages) }
        val direct = force == Negotiator.Force.None
        val copy = force != Negotiator.Force.All
        val body = buildJsonObject {
            put("UserId", account.userId)
            put("DeviceProfile", profile)
            put("StartTimeTicks", startTicks)
            audioIndex?.let { put("AudioStreamIndex", it) }
            subIndex?.let { put("SubtitleStreamIndex", it) }
            mediaSourceId?.let { put("MediaSourceId", it) }
            put("MaxStreamingBitrate", maxBitrate.takeIf { it > 0 } ?: limit().takeIf { it > 0 } ?: MAX_BITRATE.toLong())
            put("EnableDirectPlay", direct)
            put("EnableDirectStream", direct)
            put("EnableTranscoding", true)
            put("AllowVideoStreamCopy", copy)
            put("AllowAudioStreamCopy", copy)
            put("AutoOpenLiveStream", true)
        }
        val info = graph.api.post<PlaybackInfo>("/Items/$itemId/PlaybackInfo", body, mapOf("userId" to account.userId))
        when (info.errorCode) {
            "NotAllowed" -> throw IOException("Your account isn't allowed to play this.")
            "RateLimitExceeded" -> throw IOException("Too many streams are playing on this account right now.")
        }
        val source = (info.mediaSources.find { it.id == mediaSourceId } ?: info.mediaSources.firstOrNull())?.let(::withoutKeys)
            ?: throw IOException(if (info.errorCode == null) "The server has no file for this title." else NO_WAY)

        if (source.supportsDirectPlay || source.supportsDirectStream) {
            val container = source.container.orEmpty().substringBefore(',').ifEmpty { "mp4" }
            val url = graph.api.url(
                "/Videos/$itemId/stream.$container",
                mapOf("static" to true, "mediaSourceId" to source.id, "deviceId" to account.deviceId, "PlaySessionId" to info.playSessionId, "Tag" to source.eTag, "LiveStreamId" to source.liveStreamId),
                account.server,
            )
            return PlaySource(source, url.toString(), if (source.supportsDirectPlay) PlayMethod.DirectPlay else PlayMethod.DirectStream, playSessionId = info.playSessionId)
        }
        // a path on the same server, so the address can't be bent to another one
        val converted = source.transcodingUrl?.takeIf { it.startsWith("/") && !it.startsWith("//") } ?: throw IOException(NO_WAY)
        val reasons = transcodeReasons(converted)
        return PlaySource(
            source,
            account.server + converted,
            PlayMethod.Transcode,
            hls = source.transcodingSubProtocol == "hls" || ".m3u8" in converted,
            playSessionId = info.playSessionId,
            reasons = reasons,
            audioOnly = onlyAudio(reasons),
        )
    }

    private suspend fun report(path: String, report: PlaybackReport) {
        quietly { graph.api.call("POST", path, body = JellyfinJson.encodeToJsonElement(report)) }
    }

    override suspend fun reportStart(report: PlaybackReport) = report("/Sessions/Playing", report)
    override suspend fun reportProgress(report: PlaybackReport) = report("/Sessions/Playing/Progress", report)

    override suspend fun reportStopped(report: PlaybackReport) {
        // finishes even if whoever asked is already gone
        val job = graph.scope.launch {
            report("/Sessions/Playing/Stopped", report)
            graph.cache.touch(report.itemId)
        }
        stopping = job
        job.join()
    }

    override suspend fun settled() {
        withTimeoutOrNull(3000) { stopping?.join() }
    }

    override suspend fun stopEncoding(playSessionId: String?) {
        if (playSessionId.isNullOrEmpty()) return // the server would stop downloads being converted too
        val device = graph.accounts.active.value?.deviceId ?: return
        quietly { graph.api.call("DELETE", "/Videos/ActiveEncodings", mapOf("deviceId" to device, "playSessionId" to playSessionId)) }
    }

    private companion object {
        const val NO_WAY = "The server could not find a way to play this item."
    }
}
