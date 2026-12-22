package app.manubrium.android.core

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * What the browsing screens already know, so going back (or opening a title just seen on a card)
 * can draw at once and refresh behind the scenes. Memory only, and emptied when the account changes.
 */
class MemoryCache(private val scope: CoroutineScope, private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private class Entry(val data: Any, var at: Long)

    private val store = LinkedHashMap<String, Entry>()
    private val inflight = HashMap<String, Deferred<Any>>()
    private val touched = HashMap<String, Long>()

    @Suppress("UNCHECKED_CAST")
    @Synchronized
    fun <T : Any> peek(key: String): T? = store[key]?.data as T?

    @Synchronized
    fun put(key: String, data: Any) {
        store.remove(key) // re-insert, so the oldest entries are the first to go
        store[key] = Entry(data, clock())
        if (store.size > MAX) store.remove(store.keys.first())
    }

    /** Runs [get], remembering the result. Reuses one fetched within [maxAgeMs] or still on its way. */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T : Any> load(key: String, maxAgeMs: Long = 0, get: suspend () -> T): T {
        val job = synchronized(this) {
            store[key]?.let { if (clock() - it.at < maxAgeMs) return it.data as T }
            inflight.getOrPut(key) {
                scope.async(start = CoroutineStart.LAZY) { get() }
            }
        }
        try {
            val data = job.await()
            synchronized(this) { if (inflight[key] === job) put(key, data) }
            return data as T
        } finally {
            synchronized(this) { if (job.isCompleted && inflight[key] === job) inflight.remove(key) }
        }
    }

    /** Marks items as changed: what is cached may still be drawn, but is fetched again. */
    @Synchronized
    fun touch(vararg ids: String?) {
        for (id in ids) {
            if (id == null) continue
            touched[id] = clock()
            store["item:$id"]?.at = Long.MIN_VALUE / 2
            inflight.remove("item:$id")
        }
    }

    @Synchronized
    fun changedSince(id: String, time: Long): Boolean = (touched[id] ?: return false) >= time

    @Synchronized
    fun clear() {
        store.clear()
        inflight.clear()
        touched.clear()
    }

    private companion object {
        const val MAX = 300
    }
}
