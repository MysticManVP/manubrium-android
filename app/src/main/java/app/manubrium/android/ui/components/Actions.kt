package app.manubrium.android.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import app.manubrium.android.core.DownloadQuality
import app.manubrium.android.core.Graph
import app.manubrium.android.core.ImageType
import app.manubrium.android.core.Item
import app.manubrium.android.core.Picture
import app.manubrium.android.core.episodeLabel
import app.manubrium.android.core.progressOf
import app.manubrium.android.ui.nav.LibraryRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

const val NOT_SAVED = "That change was not saved. Check your connection and try again."
const val LIST_NOT_SAVED = "Your watchlist was not saved. Check your connection and try again."

val Item.playable get() = !isFolder && (mediaType == "Video" || type in listOf("Movie", "Episode", "Video", "MusicVideo", "Trailer"))
val Item.listable get() = type == "Movie" || type == "Series"

/** Opens a title. Its page draws from the card until the rest arrives. */
fun Graph.openItem(item: Item, rowKey: String? = null) {
    cache.put("card:" + item.id, item)
    if (item.type == "CollectionFolder" || item.type == "UserView") navigator.to(LibraryRoute(item.id)) else navigator.item(item, rowKey)
}

/** Poster art: episodes and seasons always use their show's poster. */
fun Graph.poster(item: Item, width: Int = CARD_POSTER): Picture? {
    val tag = item.seriesPrimaryImageTag
    val from = if ((item.type == "Episode" || item.type == "Season") && item.seriesId != null && tag != null) {
        Item(id = item.seriesId, imageTags = mapOf("Primary" to tag), imageBlurHashes = item.imageBlurHashes)
    } else item
    return api.image(from, ImageType.Primary, width)
}

/** One size for all cards, so the page of a title can start from the card's picture. */
const val CARD_POSTER = 360

fun Graph.thumb(item: Item, width: Int = 640): Picture? =
    api.image(item, ImageType.Thumb, width) ?: (if (item.type == "Episode") api.image(item, ImageType.Primary, width) else null) ?: api.image(item, ImageType.Backdrop, width)

fun titleOf(item: Item) = if (item.type == "Episode" || item.type == "Season") item.seriesName ?: item.name else item.name

fun subtitleOf(item: Item): String = when {
    item.type == "Episode" -> listOf(episodeLabel(item), item.name).filter { it.isNotEmpty() }.joinToString(" · ")
    item.type == "Season" -> item.name
    item.productionYear != null -> item.productionYear.toString()
    item.type == "Series" && item.status == "Continuing" -> "Ongoing"
    else -> ""
}

/** What TalkBack says for a card. */
fun spoken(item: Item): String = buildList {
    add(titleOf(item))
    if (item.type == "Episode") {
        val place = listOfNotNull(item.parentIndexNumber?.let { "season $it" }, item.indexNumber?.let { "episode $it" }).joinToString(" ")
        if (place.isNotEmpty()) add(place)
        add(item.name)
    } else subtitleOf(item).takeIf { it.isNotEmpty() }?.let(::add)
    val percent = progressOf(item).roundToInt()
    val left = item.userData?.unplayedItemCount ?: 0
    when {
        item.userData?.played == true -> add("watched")
        percent in 1..99 -> add("$percent percent watched")
        left > 0 -> add("$left unwatched")
    }
}.joinToString(", ")

/** Runs [save]; if it fails, [undo] is called and [message] shown. Tells the lists on screen when it worked. */
private fun Graph.saving(message: String, undo: () -> Unit = {}, save: suspend () -> Unit) = scope.launch {
    try {
        save()
        savedHere.tryEmit(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        undo()
        notice(message)
    }
}

fun Graph.markPlayed(item: Item, played: Boolean) = saving(NOT_SAVED) {
    api.setPlayed(item.id, played)
    cache.touch(item.id, item.seriesId, item.seasonId)
}

fun Graph.markFavorite(item: Item, on: Boolean) = saving(NOT_SAVED) {
    api.setFavorite(item.id, on)
    cache.touch(item.id)
}

fun Graph.listTitle(item: Item, on: Boolean) = saving(LIST_NOT_SAVED) { watchlist.set(item.id, on) }

/** Titles just taken out of Continue watching, hidden before the server knows. */
val hiddenFromResume = MutableStateFlow<Set<String>>(emptySet())

fun Graph.removeFromResume(item: Item) {
    val failed = "That change was not saved. Check your connection."
    hiddenFromResume.update { it + item.id }
    val removing = saving(failed, { hiddenFromResume.update { it - item.id } }) {
        api.setResumePoint(item.id, 0)
        cache.touch(item.id)
    }
    notice("Removed from Continue watching", "Undo", 7000) {
        saving(failed) {
            removing.join() // or the two could reach the server the wrong way round
            hiddenFromResume.update { it - item.id }
            api.setResumePoint(item.id, item.userData?.playbackPositionTicks ?: 0)
            cache.touch(item.id)
        }
    }
}

fun Graph.download(ids: List<String>, quality: DownloadQuality? = null) = scope.launch {
    var failed = 0
    var why = ""
    for (id in ids) try {
        downloads.add(id, quality)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        failed++
        why = e.message.orEmpty()
    }
    when {
        failed == 0 -> notice(if (ids.size == 1) "Added to your downloads." else "Added ${ids.size} episodes to your downloads.")
        ids.size == 1 -> notice(why.ifEmpty { "That could not be downloaded." }, durationMs = 6000)
        else -> notice("$failed of ${ids.size} could not be downloaded. $why", durationMs = 6000)
    }
}

/** Downloads titles, after asking once to show how far along they are in a notification. */
@Composable
fun rememberDownloader(graph: Graph): (List<String>) -> Unit {
    val context = LocalContext.current
    val waiting = remember { mutableListOf<String>() }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        graph.download(waiting.toList())
        waiting.clear()
    }
    return { ids ->
        if (notificationsAllowed(context)) graph.download(ids) else {
            waiting += ids
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

fun notificationsAllowed(context: Context) =
    Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/** Opens a web page in the browser. Only http(s): the address comes from the server. */
fun Graph.openWeb(context: Context, url: String?) {
    val uri = url?.toUri()
    if (uri?.scheme?.lowercase() !in listOf("http", "https")) return
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { notice("There is no app here that can open that.") }
}
