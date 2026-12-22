package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.ServerException
import app.manubrium.android.core.SignedOutException
import app.manubrium.android.core.Watchlist
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

private const val LIST = "watchlist"

/** The saved list, empty if there is none yet, or null if something is stored that can't be read. */
internal fun readWatchlist(prefs: JsonObject): List<String>? {
    val stored = prefs["CustomPrefs"].obj()?.text(LIST)
    if (stored.isNullOrBlank()) return emptyList()
    val list = runCatching { Json.parseToJsonElement(stored) as? JsonArray }.getOrNull() ?: return null
    return list.filterIsInstance<JsonPrimitive>().filter { it.isString }.map { it.content }
}

/** The same preferences with a new list. Saving replaces all of them, so the rest goes back untouched. */
internal fun withWatchlist(prefs: JsonObject, ids: List<String>): JsonObject {
    val text = JsonArray(ids.map(::JsonPrimitive)).toString()
    return JsonObject(prefs + ("CustomPrefs" to JsonObject(prefs["CustomPrefs"].obj().orEmpty() + (LIST to JsonPrimitive(text)))))
}

/** Kept in the user's own preferences on the server, where the desktop app keeps it too. */
class ServerWatchlist(private val graph: Graph) : Watchlist {
    override val ids = MutableStateFlow<List<String>>(emptyList())
    private val changes = Mutex() // one at a time

    init {
        graph.scope.launch {
            graph.accounts.active.distinctUntilChangedBy { it?.key }.drop(1).collect { ids.value = emptyList() }
        }
    }

    private fun key() = graph.accounts.active.value?.key ?: throw SignedOutException()
    private fun query() = mapOf("userId" to graph.accounts.active.value?.userId, "client" to "manubrium")

    private suspend fun fetch(): JsonObject = try {
        graph.api.get(PATH, query())
    } catch (e: ServerException) {
        if (e.status < 500) throw e
        graph.api.get(PATH, query()) // two first reads at once can trip over each other
    }

    private fun read(prefs: JsonObject) = readWatchlist(prefs) ?: throw IOException("Your Watch later list on the server can't be read, so it was left alone.")

    override suspend fun load() = changes.withLock {
        val account = graph.accounts.active.value?.key ?: return@withLock
        val list = read(fetch())
        if (graph.accounts.active.value?.key == account) ids.value = list
    }

    override suspend fun set(id: String, on: Boolean) {
        val account = key()
        val before = ids.value
        ids.value = if (on) listOf(id) + (before - id) else before - id
        try {
            changes.withLock {
                if (key() != account) throw IOException("The account was switched before the list was saved.")
                // start from what the server has now: another device may have changed it
                val prefs = fetch()
                val rest = read(prefs) - id
                val list = if (on) listOf(id) + rest else rest
                graph.api.call("POST", PATH, query(), withWatchlist(prefs, list))
                if (graph.accounts.active.value?.key == account) ids.value = list
            }
        } catch (e: Exception) {
            if (graph.accounts.active.value?.key == account) ids.value = before
            throw e
        }
    }

    private companion object {
        const val PATH = "/DisplayPreferences/manubrium-watchlist"
    }
}
