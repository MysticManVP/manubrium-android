package app.manubrium.android.data

import app.manubrium.android.core.DownloadQuality
import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.Item
import app.manubrium.android.core.MediaSegment
import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.ServerException
import app.manubrium.android.core.SignedOutException
import app.manubrium.android.core.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.blackholeSink
import okio.buffer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/** A poster, subtitle or font that comes with a video. [path] is on the account's own server. */
@Serializable
internal data class Extra(val part: String, val path: String, val file: String)

/** A download as it is kept in the list file. */
@Serializable
internal data class SavedDownload(
    val id: String,
    val account: String,
    val itemId: String,
    val item: Item,
    val source: MediaSource,
    val segments: List<MediaSegment> = emptyList(),
    val size: Long = 0,
    val received: Long = 0,
    val status: DownloadStatus = DownloadStatus.Queued,
    val error: String? = null,
    val addedAt: Long = 0,
    /** The picked folder it went to; null for the app's own. */
    val tree: String? = null,
    /** Folder names below that. */
    val path: List<String> = emptyList(),
    val file: String = "",
    val extras: List<Extra> = emptyList(),
    val parts: Map<String, String> = emptyMap(),
    /** Which version of the file the first bytes came from. */
    val stamp: String? = null,
    val positionTicks: Long? = null,
    val played: Boolean = false,
    /** When the position was last saved here. */
    val watchedAt: Long = 0,
    /** The server doesn't know the position yet. */
    val unsent: Boolean = false,
    /** Watched to the end on this device, so smart downloads may replace it. */
    val finishedHere: Boolean = false,
    /** Null: the original file. */
    val quality: DownloadQuality? = null,
    /** The one sound track a converted copy keeps. */
    val audioIndex: Int? = null,
    /** Whole pieces of a converted copy already in the file; [received] is their length. */
    val pieces: Int = 0,
    val piecesTotal: Int = 0,
)

/** Where the server's playlist for a converted copy is, and the play session it belongs to. Paths on the account's server, without keys. */
internal class Conversion(val playlist: String, val playSessionId: String?)

/** What a download needs to talk to its server. */
internal class Access(val server: String, val header: String)

/**
 * The original file, or a smaller copy the server makes, with its subtitles, fonts and poster. One file
 * downloads at a time; a stopped one carries on where it was.
 */
internal class DownloadEngine(
    private val store: File,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    private val folder: (SavedDownload) -> DownloadFolder,
    /** Null while the account isn't signed in. */
    private val access: (account: String) -> Access?,
    /** Asks the server to convert. A new session each time: a stopped one is gone. Throws IOException. */
    private val convert: suspend (SavedDownload) -> Conversion = { throw IOException("Not available") },
    /** Tells the server to stop converting. */
    private val stopConverting: suspend (SavedDownload, playSessionId: String?) -> Unit = { _, _ -> },
    private val retryMs: List<Long> = listOf(2000, 5000, 15_000, 30_000, 60_000),
    /** Always leave this much of the disk free. */
    private val spare: Long = 1L shl 30,
    /** How long a piece of a converted copy may take. Giving up stops the server's encoder, so a slow server would never get there. */
    pieceTimeoutMs: Long = 240_000,
    /** How long a subtitle may take that the server first has to find in a big file. */
    extraTimeoutMs: Long = 300_000,
) {
    private val patient = http.newBuilder().readTimeout(pieceTimeoutMs, TimeUnit.MILLISECONDS).build()
    private val veryPatient = http.newBuilder().readTimeout(extraTimeoutMs, TimeUnit.MILLISECONDS).build()

    private class Running(val id: String, val job: Job)

    private val state = MutableStateFlow<List<SavedDownload>>(emptyList())
    val items: StateFlow<List<SavedDownload>> = state
    private val draining = Mutex()
    private var working = false

    @Volatile
    private var running: Running? = null
    private val saves = Channel<Unit>(Channel.CONFLATED)

    fun load() {
        val saved = runCatching { JSON.decodeFromString<List<SavedDownload>>(store.readText()) }.getOrDefault(emptyList())
        state.value = saved.map { if (it.status == DownloadStatus.Downloading) it.copy(status = DownloadStatus.Queued) else it }
        scope.launch(Dispatchers.IO) { for (x in saves) runCatching { write() } }
    }

    private fun write() = synchronized(saves) {
        val list = state.value
        store.parentFile?.mkdirs()
        val new = File(store.path + ".tmp")
        FileOutputStream(new).use {
            it.write(JSON.encodeToString(list).toByteArray())
            it.fd.sync() // or a power cut could leave an empty list under the real name
        }
        Files.move(new.toPath(), store.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    fun get(id: String): SavedDownload? = state.value.find { it.id == id }

    @Synchronized
    fun change(id: String, save: Boolean = true, change: (SavedDownload) -> SavedDownload) {
        val new = state.value.map { if (it.id == id) change(it) else it }
        if (new == state.value) return
        state.value = new
        if (save) saves.trySend(Unit)
    }

    /** False if it was there already. */
    @Synchronized
    fun add(download: SavedDownload): Boolean {
        if (get(download.id) != null) return false
        state.value += download
        saves.trySend(Unit)
        return true
    }

    fun pause(id: String) {
        change(id) { if (it.status == DownloadStatus.Done) it else it.copy(status = DownloadStatus.Paused) }
        running?.takeIf { it.id == id && get(id)?.status == DownloadStatus.Paused }?.job?.cancel()
    }

    fun resume(id: String) = change(id) {
        if (it.status == DownloadStatus.Done || it.status == DownloadStatus.Downloading) it else it.copy(status = DownloadStatus.Queued, error = null)
    }

    suspend fun remove(id: String) {
        val download = get(id) ?: return
        pause(id)
        running?.takeIf { it.id == id }?.job?.join()
        withContext(Dispatchers.IO) {
            // only the files this app wrote, then the folders if that leaves them empty
            val place = folder(download)
            for (name in listOf(download.file, download.file + PART) + download.extras.map { it.file }) runCatching { place.delete(name) }
            runCatching { place.tidy() }
        }
        synchronized(this) {
            state.value = state.value.filter { it.id != id }
            saves.trySend(Unit)
        }
    }

    /** Accounts came or went: what waited for one can go on. */
    fun accountsChanged() {
        for (d in state.value) if (d.status == DownloadStatus.Waiting && access(d.account) != null) change(d.id) { it.copy(status = DownloadStatus.Queued) }
    }

    /** Something is waiting and nobody is working on it. */
    @Synchronized
    fun needsWork(): Boolean = !working && state.value.any { it.status == DownloadStatus.Queued }

    @Synchronized
    private fun next(): SavedDownload? {
        for (d in state.value) if (d.status == DownloadStatus.Queued && access(d.account) == null) change(d.id) { it.copy(status = DownloadStatus.Waiting) }
        val next = state.value.find { it.status == DownloadStatus.Queued }
        working = next != null
        return next
    }

    /** Downloads everything that is queued, then returns. */
    suspend fun drain() = draining.withLock {
        try {
            while (true) run(next() ?: break)
        } finally {
            synchronized(this) { working = false }
        }
    }

    private suspend fun run(download: SavedDownload) = coroutineScope {
        val id = download.id
        val job = launch(start = CoroutineStart.LAZY) {
            try {
                fetch(id)
                change(id) { it.copy(status = DownloadStatus.Done, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: SignedOut) {
                change(id) { it.copy(status = DownloadStatus.Waiting) }
            } catch (e: Exception) {
                change(id) { it.copy(status = DownloadStatus.Error, error = e.message ?: "The download stopped.") }
            }
        }
        running = Running(id, job)
        change(id) { if (it.status == DownloadStatus.Queued) it.copy(status = DownloadStatus.Downloading) else it }
        try {
            if (get(id)?.status == DownloadStatus.Downloading) job.join() else job.cancel()
        } finally {
            withContext(NonCancellable) { job.cancelAndJoin() } // the file is closed before anyone else touches it
            running = null
            // stopped from outside: go on with it next time
            change(id) { if (it.status == DownloadStatus.Downloading) it.copy(status = DownloadStatus.Queued) else it }
        }
    }

    private class SignedOut : IOException()

    /** The server has no such piece. */
    private class NoPiece(message: String) : IOException(message)

    /** The piece that the last session of a converted copy didn't have. */
    private class Missing(var piece: Int = -1)

    private fun request(download: SavedDownload, path: String): Request.Builder {
        val access = access(download.account) ?: throw SignedOut()
        return Request.Builder().url(access.server.trimEnd('/') + path).header("Authorization", access.header)
    }

    /** Runs [use] on the disk's threads; stopping the download also breaks off a read that hangs. */
    private suspend fun <T> receive(request: Request, client: OkHttpClient = http, use: suspend (Response) -> T): T = coroutineScope {
        val call = client.newCall(request)
        val guard = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) { call.await().use { use(it) } }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            guard.cancel()
        }
    }

    private suspend fun fetch(id: String) {
        val start = get(id) ?: return
        if ("video" in start.parts) return
        val place = folder(start)
        extras(id, place, http)
        // the app was closed just before it could note that the file is finished
        val finished = start.size > 0 && start.received == start.size && (start.quality == null || start.pieces == start.piecesTotal) &&
            withContext(Dispatchers.IO) { place.size(start.file) } == start.size
        val part = start.file + PART
        if (!finished) {
            if (start.quality != null) {
                val missing = Missing()
                persist({ get(id)?.pieces?.toLong() ?: 0 }) { converted(id, place, part, missing) }
            } else persist({ withContext(Dispatchers.IO) { place.size(part) } ?: 0 }) { from -> video(id, place, part, from) }
        }
        // the server may need minutes to find a subtitle in a big file
        if (start.quality != null) extras(id, place, veryPatient)
        val uri = withContext(Dispatchers.IO) {
            if (finished) place.uri(start.file)
            else {
                runCatching { write() } // so that "finished" can be seen above
                place.rename(part, start.file)
            }
        }
        change(id) { it.copy(parts = it.parts + ("video" to uri)) }
    }

    /** Fetches the subtitles, fonts and poster that aren't here yet. A missing one doesn't stop the download. */
    private suspend fun extras(id: String, place: DownloadFolder, client: OkHttpClient) {
        val download = get(id) ?: return
        var slow = false
        for (extra in download.extras) {
            if (extra.part in download.parts) continue
            // one took too long, so the others would too: they come after the video
            if (slow && (extra.part.startsWith("sub-") || extra.part.startsWith("ass-"))) continue
            try {
                receive(request(download, extra.path).build(), client) { response ->
                    if (response.isSuccessful) {
                        place.open(extra.file, append = false).use { out -> response.body.byteStream().copyTo(out) }
                        val uri = place.uri(extra.file)
                        change(id) { it.copy(parts = it.parts + (extra.part to uri)) }
                    }
                }
            } catch (e: IOException) {
                if (e is Stop || e is SignedOut) throw e
                if (e is SocketTimeoutException && download.quality != null && client === http) slow = true
            }
        }
    }

    /** Tries again after a failure, and gives up when that keeps bringing nothing new. */
    private suspend fun persist(progress: suspend () -> Long, attempt: suspend (from: Long) -> Unit) {
        var failures = 0
        while (true) {
            val from = progress()
            try {
                return attempt(from)
            } catch (e: IOException) {
                if (e is Stop || e is SignedOut) throw e
                if (progress() > from) failures = 0
                if (failures >= retryMs.size) throw Stop("The connection to the server was lost.")
                delay(retryMs[failures++])
            }
        }
    }

    private suspend fun video(id: String, place: DownloadFolder, part: String, from: Long) {
        val before = get(id) ?: throw CancellationException()
        val request = request(before, "/Items/${before.itemId}/Download").header("Accept-Encoding", "identity")
        if (from > 0) {
            request.header("Range", "bytes=$from-")
            before.stamp?.let { request.header("If-Range", it) }
        }
        receive(request.build()) { response ->
            when {
                response.code == 401 || response.code == 403 -> throw Stop(FORBIDDEN)
                response.code == 404 -> throw Stop(GONE)
                response.code == 416 && from > 0 -> {
                    if (from == before.size) return@receive
                    place.open(part, append = false).close() // what we have isn't part of the file: start over
                    throw IOException("Unexpected answer")
                }
                !response.isSuccessful -> throw IOException("HTTP ${response.code}")
            }
            val resumed = response.code == 206
            val start = if (resumed) Regex("bytes (\\d+)-").find(response.header("Content-Range").orEmpty())?.groupValues?.get(1)?.toLongOrNull() else 0L
            if (start == null || (resumed && start != from)) throw IOException("Unexpected answer")
            val length = response.body.contentLength()
            val size = if (length > 0) start + length else before.size
            val stamp = response.header("ETag")?.takeIf { !it.startsWith("W/") } ?: response.header("Last-Modified")
            var received = start
            onDisk { place.open(part, append = resumed) }.use { out ->
                if (size - start > place.free(part) - spare) throw Stop(NO_ROOM)
                change(id) { it.copy(size = size, stamp = stamp, received = start) }
                val input = response.body.byteStream()
                val buffer = ByteArray(256 * 1024)
                var told = System.nanoTime()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    onDisk { out.write(buffer, 0, n) }
                    received += n
                    if (System.nanoTime() - told > 500_000_000) {
                        told = System.nanoTime()
                        val now = received
                        change(id, save = false) { it.copy(received = now) }
                    }
                }
            }
            if (length > 0 && received < size) throw IOException("connection closed early")
            change(id) { it.copy(size = received, received = received) }
        }
    }

    /** One play session's worth of a converted copy: all that is left of it, unless something fails. */
    private suspend fun converted(id: String, place: DownloadFolder, part: String, missing: Missing) {
        val before = get(id) ?: throw CancellationException()
        val kept = withContext(Dispatchers.IO) { place.size(part) } ?: 0
        if (before.pieces > 0 && before.pieces == before.piecesTotal && kept >= before.received) {
            // everything was here already, only the last step was missing
            withContext(Dispatchers.IO) { onDisk { place.truncate(part, before.received) } }
            change(id) { it.copy(size = it.received) }
            return
        }
        val hls = HlsPlaylist((access(before.account) ?: throw SignedOut()).server)
        val session = try {
            convert(before)
        } catch (_: SignedOutException) {
            throw SignedOut()
        } catch (e: ServerException) {
            refused(before, e.status)
            if (e.status == 404) throw Stop(GONE)
            throw e
        }
        try {
            val master = hls.address(session.playlist)
            val text = playlist(before, master)
            val variant = hls.variant(text, master)
            val pieces = if (variant == null) hls.pieces(text, master) else hls.pieces(playlist(before, variant), variant)
            // cut differently this time, or part of the file is gone: the old pieces don't fit the new ones
            val fits = before.pieces in 1..pieces.size && before.piecesTotal == pieces.size && kept >= before.received
            withContext(Dispatchers.IO) {
                // what comes after the last whole piece is a torn one
                if (fits) onDisk { place.truncate(part, before.received) }
                onDisk { place.open(part, append = fits) }.use { out ->
                    change(id) { if (fits) it else it.copy(pieces = 0, received = 0, piecesTotal = pieces.size) }
                    if (before.size - (if (fits) before.received else 0) > place.free(part) - spare) throw Stop(NO_ROOM)
                    try {
                        for (n in (if (fits) before.pieces else 0) until pieces.size) {
                            // one after the other: the server converts ahead by itself
                            val length = try {
                                piece(before, pieces[n], place, part, out)
                            } catch (e: NoPiece) {
                                val again = missing.piece == n
                                missing.piece = n
                                if (!again || !endsBefore(n, before, pieces, place, part)) throw e
                                change(id) { it.copy(pieces = pieces.size, size = it.received) }
                                break
                            }
                            val save = (n + 1) % SAVE_EVERY == 0
                            if (save) settle(out)
                            change(id, save) {
                                val received = it.received + length
                                val size = when {
                                    n + 1 == pieces.size -> received
                                    n + 1 >= ENOUGH -> received / (n + 1) * pieces.size
                                    else -> maxOf(it.size, received)
                                }
                                it.copy(pieces = n + 1, received = received, size = size)
                            }
                        }
                    } finally {
                        settle(out)
                        saves.trySend(Unit)
                    }
                }
            }
        } finally {
            // also when paused; the server would go on converting for nobody
            withContext(NonCancellable) {
                try {
                    withTimeoutOrNull(STOP_MS) { stopConverting(before, session.playSessionId) }
                } catch (_: Exception) {
                    // it gives up by itself after a while
                }
            }
        }
    }

    /**
     * The list of pieces is made from the length the file claims to have. When the picture ends a little
     * earlier, the server never makes the last one or two. [n] is known to be missing.
     */
    private suspend fun endsBefore(n: Int, download: SavedDownload, pieces: List<HttpUrl>, place: DownloadFolder, part: String): Boolean {
        if (n == 0 || n < pieces.size - 2) return false
        if (n == pieces.size - 1) return true
        return try {
            piece(download, pieces.last(), place, part, blackholeSink().buffer().outputStream())
            false // a hole, not the end
        } catch (_: NoPiece) {
            true
        }
    }

    /** What the list says is in the file should be there after a power cut too. */
    private fun settle(out: OutputStream) {
        runCatching { (out as? FileOutputStream)?.fd?.sync() }
    }

    private fun refused(download: SavedDownload, status: Int) {
        if (status != 401 && status != 403) return
        if (access(download.account) == null) throw SignedOut()
        if (status == 403) throw Stop(FORBIDDEN)
    }

    /** From the running session. [url] was checked by [HlsPlaylist]. */
    private suspend fun <T> session(download: SavedDownload, url: HttpUrl, use: suspend (Response) -> T): T {
        val access = access(download.account) ?: throw SignedOut()
        val request = Request.Builder().url(url).header("Authorization", access.header).header("Accept-Encoding", "identity").build()
        return receive(request, patient) { response ->
            if (response.request.url.host != url.host) throw Stop("The server pointed to another address, so the download was stopped.")
            refused(download, response.code)
            // 404 too: it's the session that is gone. Asking for a new one tells whether the title is, or the sign-in (401).
            if (response.code == 404 || response.code == 500) throw NoPiece("HTTP ${response.code}")
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            use(response)
        }
    }

    private suspend fun playlist(download: SavedDownload, url: HttpUrl): String = session(download, url) { it.body.string() }

    /** Adds one piece to the file and returns its length. */
    private suspend fun piece(download: SavedDownload, url: HttpUrl, place: DownloadFolder, part: String, out: OutputStream): Long = session(download, url) { response ->
        val length = response.body.contentLength()
        if (length > place.free(part) - spare) throw Stop(NO_ROOM)
        val input = response.body.byteStream()
        val buffer = ByteArray(256 * 1024)
        var received = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            onDisk { out.write(buffer, 0, n) }
            received += n
        }
        if (received == 0L && length <= 0) throw NoPiece("empty piece")
        if (received == 0L || (length >= 0 && received != length)) throw IOException("connection closed early")
        received
    }

    private inline fun <T> onDisk(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw e as? Stop ?: disk(e)
    }

    private fun disk(e: IOException) = Stop(if ("ENOSPC" in "${e.message} ${e.cause?.message}") "The disk is full." else "Could not write to the disk.")

    companion object {
        const val PART = ".part"
        private const val FORBIDDEN = "Your account isn't allowed to download from this server."
        private const val GONE = "This title is no longer on the server."
        private const val NO_ROOM = "Not enough free disk space."

        /** Pieces between two saves of the list: some 30 seconds of video. */
        private const val SAVE_EVERY = 10

        /** Pieces that say more about the final size than the bitrate does. */
        private const val ENOUGH = 20
        private const val STOP_MS = 10_000L
        private val JSON = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}
