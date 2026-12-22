package app.manubrium.android.core

import app.manubrium.android.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

/** Reads and writes the server's PascalCase names. */
val JellyfinJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
    isLenient = true
    namingStrategy = JsonNamingStrategy { _, _, name -> name.replaceFirstChar(Char::uppercaseChar) }
}

/** The server answered with an error. [status] is the HTTP code. */
class ServerException(val status: Int, message: String) : IOException(message)

/** The account's session was revoked; it has been forgotten here. */
class SignedOutException : IOException("Session expired — please sign in again.")

/** Thin Jellyfin REST client (10.9+ routes). Calls work for the active account unless told otherwise. */
class JellyfinApi(val http: OkHttpClient, private val accounts: Accounts) {
    /** Passwords and changes go to the address they were meant for, never to where it points next. */
    private val direct = http.newBuilder().followRedirects(false).build()
    val account: Account? get() = accounts.active.value
    private val uid: String get() = account?.userId ?: throw SignedOutException()

    // ---------- requests ----------

    fun authHeader(token: String? = account?.token, deviceId: String = account?.deviceId ?: accounts.deviceIdForSignIn()): String =
        buildString {
            append("MediaBrowser Client=\"Manubrium\", Device=\"").append(deviceName)
            append("\", DeviceId=\"").append(deviceId)
            append("\", Version=\"").append(BuildConfig.VERSION_NAME).append('"')
            if (token != null) append(", Token=\"").append(token).append('"')
        }

    /** Lists become comma-separated; nulls and empty values are left out. */
    fun url(path: String, query: Map<String, Any?> = emptyMap(), server: String? = account?.server): HttpUrl {
        val base = (server ?: throw SignedOutException()) + path
        return base.toHttpUrl().newBuilder().apply {
            for ((key, value) in query) {
                val text = when (value) {
                    null -> continue
                    is Collection<*> -> value.joinToString(",")
                    else -> value.toString()
                }
                if (text.isNotEmpty()) setQueryParameter(key, text)
            }
        }.build()
    }

    suspend inline fun <reified T> get(path: String, query: Map<String, Any?> = emptyMap(), account: Account? = null): T =
        JellyfinJson.decodeFromString(serializer<T>(), call("GET", path, query, null, account))

    suspend inline fun <reified T> post(path: String, body: JsonElement? = null, query: Map<String, Any?> = emptyMap()): T =
        JellyfinJson.decodeFromString(serializer<T>(), call("POST", path, query, body))

    /**
     * Returns the raw answer. [account]: act for this account instead of the active one.
     * [server] without an account: a sign-in step, sent with the new account's device id and no token.
     */
    suspend fun call(
        method: String,
        path: String,
        query: Map<String, Any?> = emptyMap(),
        body: JsonElement? = null,
        account: Account? = null,
        server: String? = null,
        signInDevice: String? = null,
    ): String {
        val from = if (server != null) null else account ?: this.account ?: throw SignedOutException()
        val content = body?.toString()?.toRequestBody(JSON) ?: if (method == "POST") EMPTY else null
        val request = Request.Builder()
            .url(url(path, query, server ?: from!!.server))
            .header("Authorization", if (from != null) authHeader(from.token, from.deviceId) else authHeader(null, signInDevice ?: accounts.deviceIdForSignIn()))
            .method(method, content)
            .build()
        return withContext(Dispatchers.IO) {
            (if (method == "GET") http else direct).newCall(request).await().use { response ->
                val text = response.body.string()
                if (response.code == 401 && from != null) {
                    accounts.forget(from.key) // only this one; the others stay signed in
                    throw SignedOutException()
                }
                if (!response.isSuccessful) {
                    throw ServerException(response.code, text.takeIf { it.isNotBlank() && it.length < 200 && !it.startsWith("<") } ?: "${response.code} ${response.message}")
                }
                text.ifBlank { "null" }
            }
        }
    }

    // ---------- signing in ----------

    suspend fun publicInfo(server: String): PublicInfo = decode(call("GET", "/System/Info/Public", server = server))
    /** The address [server] really answers at (it may send http on to https), and what is there. */
    suspend fun findServer(server: String): Pair<String, PublicInfo> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url("/System/Info/Public", server = server)).header("Accept", "application/json").build()
        http.newCall(request).await().use { response ->
            if (!response.isSuccessful) throw ServerException(response.code, "${response.code} ${response.message}")
            val info = decode<PublicInfo>(response.body.string())
            if (info.id == null && info.version == null) throw IOException("Not a Jellyfin server")
            val at = response.request.url.toString().substringBefore('?')
            val found = if (at.endsWith("/System/Info/Public", ignoreCase = true)) at.dropLast("/System/Info/Public".length) else server
            found.trimEnd('/') to info
        }
    }

    suspend fun publicUsers(server: String): List<User> = decode(call("GET", "/Users/Public", server = server))

    suspend fun signIn(server: String, name: String, password: String) {
        val device = accounts.deviceIdForSignIn()
        val body = buildJsonObject { put("Username", name); put("Pw", password) }
        finishSignIn(server, device, decode(call("POST", "/Users/AuthenticateByName", body = body, server = server, signInDevice = device)))
    }

    suspend fun quickConnectEnabled(server: String): Boolean = try {
        call("GET", "/QuickConnect/Enabled", server = server).trim() == "true"
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    /** One device id must be used for all three Quick Connect steps, so the caller holds on to it. */
    suspend fun quickConnectStart(server: String, device: String): QuickConnectResult =
        decode(call("POST", "/QuickConnect/Initiate", server = server, signInDevice = device))

    suspend fun quickConnectApproved(server: String, device: String, secret: String): Boolean =
        decode<QuickConnectResult>(call("GET", "/QuickConnect/Connect", mapOf("secret" to secret), server = server, signInDevice = device)).authenticated

    suspend fun quickConnectSignIn(server: String, device: String, secret: String) {
        val body = buildJsonObject { put("Secret", secret) }
        finishSignIn(server, device, decode(call("POST", "/Users/AuthenticateWithQuickConnect", body = body, server = server, signInDevice = device)))
    }

    /** Approves a code shown on another device, for this account. */
    suspend fun quickConnectApprove(code: String): Boolean =
        call("POST", "/QuickConnect/Authorize", mapOf("code" to code, "userId" to uid)).trim() == "true"

    private suspend fun finishSignIn(server: String, device: String, result: AuthResult) {
        val info = quietly { publicInfo(server) }
        accounts.signIn(
            Account(
                server = server,
                serverName = info?.serverName?.ifBlank { null } ?: server,
                userId = result.user.id,
                userName = result.user.name,
                userImageTag = result.user.primaryImageTag,
                deviceId = device,
                token = result.accessToken,
            ),
        )
    }

    /** Signs an account out on its server (revoking its token) and forgets it here. */
    suspend fun signOut(account: Account) {
        quietly { call("POST", "/Sessions/Logout", account = account) }
        accounts.forget(account.key)
    }

    // ---------- browsing ----------

    suspend fun me(): User = get("/Users/Me")
    suspend fun views(): ItemsPage = get("/UserViews", mapOf("userId" to uid))

    suspend fun resume(limit: Int = 16): ItemsPage =
        get("/UserItems/Resume", mapOf("userId" to uid, "limit" to limit, "mediaTypes" to "Video", "fields" to FIELDS, "enableImageTypes" to "Primary,Backdrop,Thumb,Logo"))

    suspend fun nextUp(limit: Int = 16, seriesId: String? = null, rewatching: Boolean = false): ItemsPage =
        get("/Shows/NextUp", mapOf("userId" to uid, "limit" to limit, "seriesId" to seriesId, "fields" to FIELDS, "enableResumable" to (seriesId != null), "enableRewatching" to rewatching))

    suspend fun latest(parentId: String, limit: Int = 20): List<Item> =
        get("/Items/Latest", mapOf("userId" to uid, "parentId" to parentId, "limit" to limit, "fields" to FIELDS))

    /** Any /Items query, e.g. mapOf("parentId" to id, "sortBy" to "SortName", "recursive" to true). */
    suspend fun items(query: Map<String, Any?>): ItemsPage = get("/Items", mapOf<String, Any?>("userId" to uid, "fields" to FIELDS) + query)

    suspend fun item(id: String): Item = get("/Items/$id", mapOf("userId" to uid))
    suspend fun similar(id: String, limit: Int = 16): ItemsPage = get("/Items/$id/Similar", mapOf("userId" to uid, "limit" to limit, "fields" to FIELDS))
    suspend fun seasons(seriesId: String): ItemsPage = get("/Shows/$seriesId/Seasons", mapOf("userId" to uid, "fields" to FIELDS))

    suspend fun episodes(seriesId: String, seasonId: String? = null): ItemsPage =
        get("/Shows/$seriesId/Episodes", mapOf("userId" to uid, "seasonId" to seasonId, "fields" to FIELDS + "MediaStreams"))

    /** Ids of this episode and the ones after it. */
    suspend fun episodeIdsFrom(episode: Item, limit: Int = 50): List<String> =
        get<ItemsPage>("/Shows/${episode.seriesId}/Episodes", mapOf("userId" to uid, "startItemId" to episode.id, "limit" to limit, "enableImages" to false, "enableUserData" to false)).items.map { it.id }

    suspend fun nextEpisode(episode: Item): Item? {
        if (episode.type != "Episode" || episode.seriesId == null) return null
        return get<ItemsPage>("/Shows/${episode.seriesId}/Episodes", mapOf("userId" to uid, "startItemId" to episode.id, "limit" to 2, "fields" to FIELDS)).items.getOrNull(1)
    }

    suspend fun search(term: String, types: String = "Movie,Series,Episode,BoxSet", limit: Int = 48): ItemsPage =
        items(mapOf("searchTerm" to term, "recursive" to true, "limit" to limit, "includeItemTypes" to types))

    suspend fun filterChoices(parentId: String?, types: String?): FilterChoices =
        get("/Items/Filters", mapOf("userId" to uid, "parentId" to parentId, "includeItemTypes" to types))

    suspend fun segments(itemId: String): List<MediaSegment> = quietly { get<SegmentsPage>("/MediaSegments/$itemId").items } ?: emptyList()

    @kotlinx.serialization.Serializable
    class SegmentsPage(val items: List<MediaSegment> = emptyList())

    // ---------- what you have watched ----------

    suspend fun setPlayed(id: String, played: Boolean): UserData? =
        get(if (played) "POST" else "DELETE", "/UserPlayedItems/$id")

    suspend fun setFavorite(id: String, favorite: Boolean): UserData? =
        get(if (favorite) "POST" else "DELETE", "/UserFavoriteItems/$id")

    private suspend fun get(method: String, path: String): UserData? = decode(call(method, path, mapOf("userId" to uid)))

    /** Sets where a title resumes. 0 takes it out of Continue watching without marking it watched. */
    suspend fun setResumePoint(id: String, ticks: Long) {
        call("POST", "/UserItems/$id/UserData", mapOf("userId" to uid), buildJsonObject { put("PlaybackPositionTicks", ticks) })
    }

    // ---------- pictures ----------

    /** Primary, Backdrop, Logo or Thumb of an item, borrowed from its show where it has none. */
    fun image(item: Item?, type: ImageType = ImageType.Primary, width: Int? = null, height: Int? = null, quality: Int = 90): Picture? {
        val (id, tag) = item?.let { source(it, type) } ?: return null
        if (account == null) return null
        return Picture(
            url("/Items/$id/Images/$type", mapOf("tag" to tag, "fillWidth" to width, "fillHeight" to height, "quality" to quality)).toString(),
            item.imageBlurHashes[type.name]?.get(tag),
        )
    }

    fun personImage(person: Person, width: Int = 240): Picture? {
        val tag = person.primaryImageTag ?: return null
        if (account == null) return null
        return Picture(url("/Items/${person.id}/Images/Primary", mapOf("tag" to tag, "fillWidth" to width, "quality" to 90)).toString(), person.imageBlurHashes["Primary"]?.get(tag))
    }

    fun userImage(account: Account): String? =
        account.userImageTag?.let { url("/Users/${account.userId}/Images/Primary", mapOf("tag" to it, "width" to 192), account.server).toString() }

    private fun source(i: Item, type: ImageType): Pair<String, String>? {
        fun of(id: String?, tag: String?) = if (id != null && tag != null) id to tag else null
        return of(i.id, if (type == ImageType.Backdrop) i.backdropImageTags.firstOrNull() else i.imageTags[type.name]) ?: when (type) {
            ImageType.Primary -> of(i.seriesId, i.seriesPrimaryImageTag)
            ImageType.Backdrop -> of(i.parentBackdropItemId, i.parentBackdropImageTags.firstOrNull())
            ImageType.Logo -> of(i.parentLogoItemId, i.parentLogoImageTag)
            ImageType.Thumb -> of(i.parentThumbItemId, i.parentThumbImageTag)
        }
    }

    companion object {
        /** Shown to the server's owner in the device list. */
        val deviceName: String by lazy {
            val model = android.os.Build.MODEL.orEmpty().filter { it in ' '..'~' && it != '"' }.trim()
            if (model.isEmpty()) "Manubrium Android" else "Manubrium on $model"
        }

        val FIELDS = listOf(
            "PrimaryImageAspectRatio", "Overview", "Genres", "ProductionYear", "OfficialRating", "CommunityRating",
            "CriticRating", "RunTimeTicks", "ChildCount", "MediaSourceCount", "Taglines",
        )
        private val JSON = "application/json".toMediaType()
        private val EMPTY = ByteArray(0).toRequestBody()

        /** Defaults to HTTPS, so a typed address never sends a password unencrypted. */
        fun normalizeServer(input: String): String {
            val typed = input.trim()
            return (if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(typed)) typed else "https://$typed").trimEnd('/')
        }

        /** Sent readable to anyone on the way: http to somewhere that isn't at home or in a VPN. */
        fun isExposed(server: String): Boolean {
            val url = server.toHttpUrlOrNull() ?: return false
            if (url.isHttps) return false
            val host = url.host
            val n = host.split('.').map { it.toIntOrNull() }
            return when {
                ':' in host -> !(host == "::1" || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80"))
                n.size == 4 && n.all { it != null } -> !(n[0] == 10 || n[0] == 127 || n[0] == 192 && n[1] == 168 || n[0] == 172 && n[1]!! in 16..31 || n[0] == 169 && n[1] == 254 || n[0] == 100 && n[1]!! in 64..127)
                '.' !in host -> false
                else -> listOf(".local", ".lan", ".home", ".internal", ".home.arpa", ".ts.net").none { host.endsWith(it) }
            }
        }

        inline fun <reified T> decode(text: String): T = JellyfinJson.decodeFromString(serializer<T>(), text)
    }
}

enum class ImageType { Primary, Backdrop, Logo, Thumb }

/** Where a picture is, and the blur to show while it loads. */
data class Picture(val url: String, val blurhash: String? = null)

/** Runs [block]; a failure becomes null. Cancellation still cancels. */
suspend inline fun <T> quietly(block: () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) = waiting.resume(response) { _, value, _ -> value.close() }
    })
}
