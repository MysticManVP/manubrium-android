package app.manubrium.android.data

import android.content.Intent
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.net.toUri
import app.manubrium.android.core.Download
import app.manubrium.android.core.DownloadOption
import app.manubrium.android.core.DownloadQuality
import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.Downloads
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.LiveSocket
import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.PlayMethod
import app.manubrium.android.core.PlaySource
import app.manubrium.android.core.SignedOutException
import app.manubrium.android.core.TICKS_PER_MS
import app.manubrium.android.core.UserData
import app.manubrium.android.core.quietly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

internal fun downloadId(account: String, itemId: String): String =
    MessageDigest.getInstance("SHA-256").digest("$account|$itemId".toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

private val EXTENSION = Regex("[A-Za-z0-9]{1,5}")
private val FONT = Regex("font|opentype|truetype", RegexOption.IGNORE_CASE)

/** The form a text subtitle is saved in: its own, so nothing of its styling is lost. */
internal fun subtitleForm(codec: String?): String = when (codec?.lowercase()) {
    "ass", "ssa" -> "ass"
    "vtt", "webvtt" -> "vtt"
    else -> "srt"
}

/** "S01E02 Name" or "Name (Year)" */
internal fun downloadTitle(item: Item): String {
    fun two(n: Int?) = (n ?: 0).toString().padStart(2, '0')
    return if (item.type == "Episode") "S${two(item.parentIndexNumber)}E${two(item.indexNumber)} ${item.name}" else item.name + (item.productionYear?.let { " ($it)" } ?: "")
}

/** What comes with the video: subtitles that aren't in the file, fonts and the poster. */
internal fun extrasFor(item: Item, source: MediaSource): List<Extra> {
    val base = "/Videos/${item.id}/${source.id}"
    val subtitles = source.mediaStreams.filter { it.isSubtitle && it.deliveryMethod == "External" }.mapNotNull { s ->
        if (s.isTextSubtitleStream) {
            val form = subtitleForm(s.codec)
            val part = (if (form == "ass") "ass-" else "sub-") + s.index
            Extra(part, "$base/Subtitles/${s.index}/0/Stream.$form", "$part.$form")
        } else s.deliveryUrl?.takeIf { it.startsWith("/") }?.let { Extra("sub-${s.index}", withoutKey(it), "sub-${s.index}.sup") }
    }
    val fonts = source.mediaAttachments.filter { FONT.containsMatchIn(it.mimeType.orEmpty()) }.map { Extra("font-${it.index}", "$base/Attachments/${it.index}", "font-${it.index}.font") }
    val poster = if (item.type == "Episode" && item.seriesPrimaryImageTag != null) item.seriesId ?: item.id else item.id
    return (subtitles + fonts).take(200) + Extra("poster", "/Items/$poster/Images/Primary?fillWidth=400&quality=90&format=Jpg", "poster.jpg")
}

/** The saved source with its subtitles pointing at the saved files; those that weren't saved are left out. */
internal fun offlineSource(source: MediaSource, parts: Map<String, String>): MediaSource = source.copy(
    transcodingUrl = null,
    mediaStreams = source.mediaStreams.mapNotNull { s ->
        if (!s.isSubtitle || s.deliveryMethod == "Embed") return@mapNotNull s
        val styled = parts["ass-${s.index}"]
        val uri = styled ?: parts["sub-${s.index}"] ?: return@mapNotNull null
        val codec = when {
            styled != null || !s.isTextSubtitleStream -> s.codec
            subtitleForm(s.codec) == "vtt" -> "webvtt"
            else -> "subrip"
        }
        s.copy(deliveryMethod = "External", deliveryUrl = uri, isExternalUrl = true, codec = codec)
    },
)

private fun place(item: Item) = (item.parentIndexNumber ?: 0) * 10_000 + (item.indexNumber ?: 0)

/** The next episode among [others]. */
internal fun nextEpisode(item: Item, others: List<Item>): Item? =
    if (item.type != "Episode") null else others.filter { it.seriesId == item.seriesId && place(it) > place(item) }.minByOrNull(::place)

private fun SavedDownload.toDownload() = Download(id, account, itemId, item, source, segments, size, received, status, error, addedAt, positionTicks, played, parts, quality, pieces, piecesTotal)

class DownloadStore(private val graph: Graph) : Downloads {
    private val files = File(graph.app.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: graph.app.filesDir, "Manubrium")
    internal val engine = DownloadEngine(
        store = File(graph.app.filesDir, "downloads.json"),
        http = graph.http,
        scope = graph.scope,
        folder = { d -> if (d.tree == null) PlainFolder(files, d.path) else PickedFolder(graph.app, d.tree.toUri(), d.path) },
        access = { key -> graph.accounts.all.value.find { it.key == key }?.let { Access(it.server, graph.api.authHeader(it.token, it.deviceId)) } },
    )
    private val loading = graph.scope.async(Dispatchers.IO) { engine.load() }

    /** Read behind the scenes at start. Whoever needs the list before that is done waits a moment. */
    private fun ready() {
        if (!loading.isCompleted) runBlocking { loading.join() }
    }

    override val list = combine(engine.items, graph.accounts.active) { all, account -> all.filter { it.account == account?.key }.map { it.toDownload() } }
        .stateIn(graph.scope, SharingStarted.Eagerly, emptyList())

    override fun start() {
        graph.scope.launch {
            loading.join()
            launch {
                graph.accounts.all.collect {
                    engine.accountsChanged()
                    work(restart = false)
                }
            }
            launch {
                graph.settings.flow.map { it.downloadOnWifiOnly }.distinctUntilChanged().drop(1).collect { work(restart = true) }
            }
            graph.socket.events.collect { if (it == LiveSocket.Event.Open) launch { syncProgress() } }
        }
    }

    /** Gets a worker going if there is something to do. [restart]: the rules for its connection changed. */
    private fun work(restart: Boolean) {
        val busy = engine.items.value.any { it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading }
        if (engine.needsWork() || (restart && busy)) DownloadWorker.enqueue(graph.app, graph.settings.now.downloadOnWifiOnly)
    }

    override suspend fun options(items: List<Item>): List<DownloadOption> = emptyList() // STUB

    override suspend fun add(itemId: String, quality: DownloadQuality?) = coroutineScope {
        loading.join()
        val account = graph.accounts.active.value ?: throw SignedOutException()
        val id = downloadId(account.key, itemId)
        if (!isId(itemId) || engine.get(id) != null) return@coroutineScope
        val segments = async { graph.api.segments(itemId) }
        val item = graph.api.item(itemId)
        if (item.canDownload == false) throw IOException("Your account isn't allowed to download from this server.")
        // subtitles off: one that has to be drawn in would make the server want to convert the video
        val play = graph.negotiator.resolve(itemId, subIndex = -1, maxBitrate = MAX_BITRATE.toLong())
        if (play.method != PlayMethod.DirectPlay) throw IOException("This file only plays here after the server converts it, so a downloaded copy wouldn't work.")
        val source = play.source.copy(defaultSubtitleStreamIndex = item.mediaSources.find { it.id == play.source.id }?.defaultSubtitleStreamIndex)
        val name = safeName(downloadTitle(item))
        val container = source.container.orEmpty().substringBefore(',').lowercase()
        engine.add(
            SavedDownload(
                id = id,
                account = account.key,
                itemId = itemId,
                item = item,
                source = source,
                segments = segments.await(),
                size = source.size ?: 0,
                addedAt = System.currentTimeMillis(),
                tree = graph.settings.now.downloadFolder,
                path = listOfNotNull(item.seriesName?.takeIf { item.type == "Episode" && it.isNotBlank() }?.let(::safeName), "$name [${id.take(6)}]"),
                file = "$name.${if (EXTENSION.matches(container)) container else "mkv"}",
                extras = extrasFor(item, source),
            ),
        )
        work(restart = false)
    }

    override fun pause(id: String) {
        ready()
        engine.pause(id)
    }

    override fun resume(id: String) {
        ready()
        engine.resume(id)
        work(restart = false)
    }

    override suspend fun remove(id: String) {
        loading.join()
        engine.remove(id)
    }

    private fun mine(): List<SavedDownload> {
        ready()
        val key = graph.accounts.active.value?.key
        return engine.items.value.filter { it.account == key }
    }

    override fun copyOf(itemId: String): Download? = mine().find { it.itemId == itemId && it.status == DownloadStatus.Done }?.toDownload()

    override fun playSource(download: Download) = PlaySource(
        source = offlineSource(download.source, download.parts),
        url = download.parts.getValue("video"),
        method = PlayMethod.DirectPlay,
        playSessionId = UUID.randomUUID().toString().replace("-", ""),
        downloadId = download.id,
    )

    override fun nextAfter(item: Item): Item? = nextEpisode(item, mine().filter { it.status == DownloadStatus.Done }.map { it.item })

    override fun resumeTicks(download: Download): Long =
        if (download.played) 0 else download.positionTicks ?: download.item.userData?.playbackPositionTicks ?: 0

    override fun saveProgress(id: String, positionMs: Long, durationMs: Long) {
        if (positionMs <= 0) return
        ready()
        val played = durationMs > 0 && positionMs > durationMs * 0.9
        engine.change(id) {
            it.copy(positionTicks = if (played) 0 else positionMs * TICKS_PER_MS, played = played, finishedHere = played, watchedAt = System.currentTimeMillis(), unsent = true)
        }
    }

    private val syncing = Mutex()

    override suspend fun syncProgress() {
        loading.join()
        if (!syncing.tryLock()) return
        try {
            graph.negotiator.settled()
            val account = graph.accounts.active.value ?: return
            for (some in mine().filter { it.status == DownloadStatus.Done }.chunked(50)) {
                val query = mapOf("ids" to some.map { it.itemId }, "fields" to null, "limit" to some.size)
                val server = graph.api.items(query).items.associate { it.id to it.userData }
                if (graph.accounts.active.value?.key != account.key) return
                for (d in some) sync(d, account.userId, server[d.itemId], d.itemId in server)
            }
            replaceWatched(account.key)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // still offline: next time
        } finally {
            syncing.unlock()
        }
    }

    private suspend fun sync(d: SavedDownload, userId: String, server: UserData?, there: Boolean) {
        /** Only if nothing was watched here in the meantime. */
        fun settle(change: (SavedDownload) -> SavedDownload) = engine.change(d.id) { if (it.watchedAt == d.watchedAt) change(it).copy(unsent = false) else it }
        when {
            !there -> settle { it } // no longer on the server
            // watched somewhere else since: that is the newer truth
            server != null && (!d.unsent || (isoMs(server.lastPlayedDate) ?: 0) > d.watchedAt) -> settle {
                it.copy(positionTicks = server.playbackPositionTicks, played = server.played && server.playbackPositionTicks == 0L, finishedHere = it.finishedHere && server.played && !d.unsent)
            }
            d.unsent -> {
                val body = buildJsonObject {
                    put("PlaybackPositionTicks", d.positionTicks ?: 0)
                    put("LastPlayedDate", Instant.ofEpochMilli(d.watchedAt).toString())
                    if (d.played) put("Played", true)
                }
                graph.api.call("POST", "/UserItems/${d.itemId}/UserData", mapOf("userId" to userId), body)
                settle { it }
                graph.cache.touch(d.itemId, d.item.seriesId)
            }
        }
    }

    /** Smart downloads: an episode watched to the end makes room for the ones after it. */
    private suspend fun replaceWatched(account: String) {
        val settings = graph.settings.now
        if (!settings.smartDownloads) return
        val playing = graph.playback.state.value.item?.id
        for (d in mine().filter { it.finishedHere && !it.unsent && it.item.type == "Episode" && it.itemId != playing }) {
            // without a connection this throws, and the watched one stays until next time
            val after = graph.api.episodeIdsFrom(d.item, settings.smartDownloadCount + 1).filter { it != d.itemId }.take(settings.smartDownloadCount)
            if (graph.accounts.active.value?.key != account) return
            after.forEach { quietly { add(it) } }
            engine.remove(d.id)
        }
    }

    override fun useFolder(treeUri: String?) {
        // the permission for an earlier folder stays: finished downloads are still in it
        if (treeUri != null) graph.app.contentResolver.takePersistableUriPermission(treeUri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        graph.settings.update { it.copy(downloadFolder = treeUri) }
    }

    override fun freeBytes(): Long {
        val tree = graph.settings.now.downloadFolder ?: return (graph.app.getExternalFilesDir(null) ?: graph.app.filesDir).usableSpace
        // "primary:Movies" or "1234-ABCD:Movies"
        val volume = runCatching { DocumentsContract.getTreeDocumentId(tree.toUri()).substringBefore(':') }.getOrNull()
        @Suppress("DEPRECATION") // only to ask how much room there is
        return (if (volume == "primary") Environment.getExternalStorageDirectory() else File("/storage/$volume")).usableSpace
    }
}
