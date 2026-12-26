package app.manubrium.android.data

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import app.manubrium.android.core.Graph
import app.manubrium.android.core.JellyfinApi
import app.manubrium.android.core.LiveSocket
import app.manubrium.android.core.NewAbout
import app.manubrium.android.core.NewRatings
import app.manubrium.android.core.NewSeason
import app.manubrium.android.core.NewTitle
import app.manubrium.android.core.NewTitles
import app.manubrium.android.core.Picture
import app.manubrium.android.core.Requests
import app.manubrium.android.core.ServerException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The app only ever talks to the Jellyfin server; the plugin there passes requests on to Seerr:
 * https://github.com/MysticManVP/jellyfin-plugin-manubrium-requests
 */
class PluginRequests(private val graph: Graph) : Requests {
    override val allowed = MutableStateFlow(Requests.Allowed())
    private var checked = 0L

    // as it was last time, so the tab doesn't pop up a moment after the app opens
    private val known by lazy { graph.app.getSharedPreferences("requests", Context.MODE_PRIVATE) }
    private fun remembered(key: String?) = known.getString(key.orEmpty(), "").orEmpty().let { Requests.Allowed("m" in it, "s" in it) }

    override fun start() {
        graph.scope.launch {
            graph.accounts.active.distinctUntilChangedBy { it?.key }.collectLatest {
                allowed.value = remembered(it?.key)
                checked = 0
                if (it == null) return@collectLatest
                check()
                // picks up a plugin or permission that was added while the app was open
                launch { Foreground.flow.collect { here -> if (here) recheck() } }
                graph.socket.events.collect { event -> if (event == LiveSocket.Event.Open) recheck() }
            }
        }
    }

    private suspend fun recheck() {
        if (checked == 0L || SystemClock.elapsedRealtime() - checked > 60_000) check()
    }

    internal suspend fun check() {
        val account = graph.accounts.active.value ?: return
        val now = try {
            val status = graph.api.get<Status>("$BASE/Status", account = account)
            Requests.Allowed(status.movies, status.shows)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // no plugin, or not for this account. Anything else is a hiccup and changes nothing.
            if (e !is ServerException || e.status !in listOf(403, 404)) return
            Requests.Allowed()
        }
        if (graph.accounts.active.value?.key != account.key) return
        checked = SystemClock.elapsedRealtime()
        allowed.value = now
        known.edit { putString(account.key, (if (now.movies) "m" else "") + if (now.shows) "s" else "") }
    }

    override suspend fun titles(query: String, page: Int): NewTitles =
        if (query.isEmpty()) graph.api.get("$BASE/Trending", mapOf("page" to page)) else graph.api.get("$BASE/Search", mapOf("query" to query, "page" to page))

    override suspend fun seasons(show: Int): List<NewSeason> = graph.api.get("$BASE/Shows/$show/Seasons")

    override suspend fun about(title: NewTitle): NewAbout = graph.api.get(path(title))

    override suspend fun ratings(title: NewTitle): NewRatings = graph.api.get(path(title) + "/Ratings")

    private fun path(title: NewTitle) = "$BASE/${if (title.type == "tv") "Shows" else "Movies"}/${title.id}"

    override suspend fun ask(title: NewTitle, seasons: List<Int>): Boolean {
        val body = buildJsonObject {
            put("Type", title.type)
            put("Id", title.id)
            if (title.type == "tv") putJsonArray("Seasons") { seasons.sorted().forEach { add(JsonPrimitive(it)) } }
        }
        return JellyfinApi.decode<Answer>(graph.api.call("POST", BASE, body = body)).approved
    }

    @Serializable
    private class Status(val movies: Boolean = false, val shows: Boolean = false)

    @Serializable
    private class Answer(val approved: Boolean = false)

    companion object {
        private const val BASE = "/Manubrium/Requests"
        private val PICTURE = Regex("""/[\w-]+\.(jpg|png|webp)""")

        /** Pictures come from TMDB's picture server. Anything that isn't a plain picture name is ignored. */
        private fun picture(path: String?, size: String) = path?.takeIf(PICTURE::matches)?.let { Picture("https://image.tmdb.org/t/p/$size$it") }
        fun poster(path: String?): Picture? = picture(path, "w342")
        fun backdrop(path: String?): Picture? = picture(path, "w1280")
    }
}
