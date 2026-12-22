package app.manubrium.android.data

import app.manubrium.android.core.PlayQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class QueueStore : PlayQueue {
    override val ids = MutableStateFlow<List<String>>(emptyList())
    override fun set(ids: List<String>) {
        this.ids.value = ids.toList()
    }
    override fun add(ids: List<String>, afterId: String?) = this.ids.update { old ->
        val at = if (afterId == null) 0 else old.indexOf(afterId) + 1
        if (at > 0) old.take(at) + ids + old.drop(at) else old + ids
    }
    override fun move(from: Int, to: Int) = ids.update { old ->
        if (from !in old.indices || to !in old.indices) old else old.toMutableList().apply { add(to, removeAt(from)) }
    }
    override fun remove(id: String) = ids.update { it - id }
    override fun at(id: String, step: Int): String? {
        val list = ids.value
        val i = list.indexOf(id)
        return if (i < 0) null else list.getOrNull(i + step)
    }
}
