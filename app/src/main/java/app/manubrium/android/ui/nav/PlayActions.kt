package app.manubrium.android.ui.nav

import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.PlayRequest
import app.manubrium.android.core.quietly
import kotlinx.coroutines.launch

/**
 * What every Play button does. While another device is being controlled it plays there, in a group
 * it plays for everyone, and otherwise here.
 */
fun Graph.play(item: Item, fromStart: Boolean = false) {
    val ticks = if (fromStart) 0 else item.userData?.playbackPositionTicks ?: 0
    val target = remote.selected.value
    when {
        target != null -> scope.launch {
            quietly { remote.play(target.id, listOf(item.id), ticks) } ?: notice("${target.deviceName ?: "The other device"} stopped answering.")
        }
        together.inGroup -> scope.launch {
            // the group also gets the episodes after this one
            val ids = if (item.type == "Episode") quietly { api.episodeIdsFrom(item) }.orEmpty().ifEmpty { listOf(item.id) } else listOf(item.id)
            together.play(ids, 0, ticks)
        }
        else -> play(PlayRequest(item.id, ticks))
    }
}

fun Graph.play(request: PlayRequest) {
    if (queue.at(request.itemId, 0) == null) queue.set(emptyList())
    playback.open(request)
    navigator.showPlayer()
}

/** Plays titles one after another. */
fun Graph.playAll(ids: List<String>, startAt: Int = 0) {
    val first = ids.getOrNull(startAt) ?: return
    val target = remote.selected.value
    when {
        target != null -> scope.launch { quietly { remote.play(target.id, ids.drop(startAt)) } }
        together.inGroup -> together.play(ids, startAt)
        else -> {
            queue.set(ids)
            play(PlayRequest(first))
        }
    }
}
