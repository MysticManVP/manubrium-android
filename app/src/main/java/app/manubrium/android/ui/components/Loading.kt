package app.manubrium.android.ui.components

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.manubrium.android.core.Graph
import app.manubrium.android.core.SignedOutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** Something was marked, saved or removed in this app: lists on screen fetch again. */
val savedHere = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

/** When to fetch again: a change here or on another device, or the player closed. */
fun Graph.refreshes(): Flow<Unit> = merge(
    changes.changed,
    savedHere,
    playback.state.map { it.active }.distinctUntilChanged().drop(1).filter { !it }.map { },
)

/** The server ended the session; the sign-in screen says so. */
var sessionExpired by mutableStateOf(false)

class Loaded<T : Any>(start: T?) {
    var value by mutableStateOf(start)
    var error by mutableStateOf<Exception?>(null)
    var loading by mutableStateOf(true)
    internal var attempt by mutableIntStateOf(0)

    fun retry() {
        error = null
        loading = true
        attempt++
    }
}

/**
 * What [get] returns, starting with what is in the cache under [key]. Fetched when the screen opens
 * (unless it is newer than [maxAgeMs]) and, if [live], again when something was watched or changed.
 */
@Composable
fun <T : Any> cached(graph: Graph, key: String, maxAgeMs: Long = 0, live: Boolean = true, enabled: Boolean = true, get: suspend () -> T): Loaded<T> {
    val state = remember(key) { Loaded<T>(graph.cache.peek(key)) }
    LaunchedEffect(key, state.attempt, enabled) {
        if (!enabled) return@LaunchedEffect
        try {
            graph.negotiator.settled()
            state.value = graph.cache.load(key, if (state.attempt > 0) 0 else maxAgeMs, get)
            state.error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is SignedOutException) sessionExpired = true
            state.error = e
        }
        state.loading = false
    }
    if (live) LaunchedEffect(key) { graph.refreshes().collect { state.attempt++ } }
    return state
}

/** False while the device has no connection at all. */
@Composable
fun rememberOnline(): State<Boolean> {
    val context = LocalContext.current
    return produceState(true) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        value = manager.activeNetwork != null
        val watcher = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                value = true
            }

            override fun onLost(network: Network) {
                value = false
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(watcher) }
        awaitDispose { runCatching { manager.unregisterNetworkCallback(watcher) } }
    }
}
