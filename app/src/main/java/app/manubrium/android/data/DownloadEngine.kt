package app.manubrium.android.data

import app.manubrium.android.core.DownloadQuality
import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.Item
import app.manubrium.android.core.MediaSegment
import app.manubrium.android.core.MediaSource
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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
 * The original file with its subtitles, fonts and poster. One file downloads at a time; a stopped one
 * carries on where it was.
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
) {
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

    private fun write() {
        val list = state.value
        store.parentFile?.mkdirs()
        val new = File(store.path + ".tmp")
        new.writeText(JSON.encodeToString(list))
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

    private fun request(download: SavedDownload, path: String): Request.Builder {
        val access = access(download.account) ?: throw SignedOut()
        return Request.Builder().url(access.server.trimEnd('/') + path).header("Authorization", access.header)
    }

    /** Runs [use] on the disk's threads; stopping the download also breaks off a read that hangs. */
    private suspend fun <T> receive(request: Request, use: suspend (Response) -> T): T = coroutineScope {
        val call = http.newCall(request)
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
        for (extra in start.extras) {
            if (extra.part in start.parts) continue
            // a missing poster or subtitle doesn't stop the download
            try {
                receive(request(start, extra.path).build()) { response ->
                    if (response.isSuccessful) {
                        place.open(extra.file, append = false).use { out -> response.body.byteStream().copyTo(out) }
                        val uri = place.uri(extra.file)
                        change(id) { it.copy(parts = it.parts + (extra.part to uri)) }
                    }
                }
            } catch (e: IOException) {
                if (e is Stop || e is SignedOut) throw e
            }
        }
        val part = start.file + PART
        var failures = 0
        while (true) {
            val from = withContext(Dispatchers.IO) { place.size(part) } ?: 0
            try {
                video(id, place, part, from)
                break
            } catch (e: IOException) {
                if (e is Stop || e is SignedOut) throw e
                if ((withContext(Dispatchers.IO) { place.size(part) } ?: 0) > from) failures = 0
                if (failures >= retryMs.size) throw Stop("The connection to the server was lost.")
                delay(retryMs[failures++])
            }
        }
        val uri = withContext(Dispatchers.IO) { place.rename(part, start.file) }
        change(id) { it.copy(parts = it.parts + ("video" to uri)) }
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
                response.code == 401 || response.code == 403 -> throw Stop("Your account isn't allowed to download from this server.")
                response.code == 404 -> throw Stop("This title is no longer on the server.")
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
            try {
                place.open(part, append = resumed)
            } catch (e: IOException) {
                throw e as? Stop ?: disk(e)
            }.use { out ->
                if (size - start > place.free(part) - spare) throw Stop("Not enough free disk space.")
                change(id) { it.copy(size = size, stamp = stamp, received = start) }
                val input = response.body.byteStream()
                val buffer = ByteArray(256 * 1024)
                var told = System.nanoTime()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    try {
                        out.write(buffer, 0, n)
                    } catch (e: IOException) {
                        throw disk(e)
                    }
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

    private fun disk(e: IOException) = Stop(if ("ENOSPC" in "${e.message} ${e.cause?.message}") "The disk is full." else "Could not write to the disk.")

    companion object {
        const val PART = ".part"
        private val JSON = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}
