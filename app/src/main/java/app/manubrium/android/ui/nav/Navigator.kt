package app.manubrium.android.ui.nav

import app.manubrium.android.core.Item
import app.manubrium.android.core.PlayRequest
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.Serializable

// Every place in the app. Ids only: screens look the rest up, starting from what the cache has.

@Serializable data object HomeRoute
@Serializable data class LibraryRoute(val id: String? = null)
@Serializable data object SearchRoute
@Serializable data object DownloadsRoute
@Serializable data object SettingsRoute
@Serializable data object StatsRoute
@Serializable data object RemoteRoute

/** [rowKey]: which row the card was in, so its poster can fly to the page. */
@Serializable data class DetailsRoute(val id: String, val seasonId: String? = null, val rowKey: String? = null)
@Serializable data class PersonRoute(val id: String)
@Serializable data class PlaylistRoute(val id: String)
@Serializable data object PlaylistsRoute

/** Asking for titles that aren't here yet, starting with a search for [term]. */
@Serializable data class RequestsRoute(val term: String = "")

/** Sheets that can be opened from anywhere. */
enum class AppSheet { Accounts, Together, Devices }

/** Moves around the app from anywhere, including code that isn't on screen (remote control, links). */
class Navigator {
    sealed interface Step {
        /** [tab]: a top-level place, which keeps its own history. */
        data class To(val route: Any, val tab: Boolean = false) : Step
        data object Back : Step
        data class Open(val sheet: AppSheet) : Step
        data class ItemMenu(val item: Item, val inContinueWatching: Boolean) : Step

        /** Shows the player; what plays is up to Playback. */
        data object Player : Step
    }

    private val channel = Channel<Step>(Channel.UNLIMITED)
    val steps = channel.receiveAsFlow()

    /** The tab already on screen was tapped again: its list goes back to the top. */
    val reselected = MutableSharedFlow<Any>(extraBufferCapacity = 1)

    fun to(route: Any) = send(Step.To(route))
    fun tab(route: Any) = send(Step.To(route, tab = true))
    fun back() = send(Step.Back)
    fun open(sheet: AppSheet) = send(Step.Open(sheet))
    fun showPlayer() = send(Step.Player)

    /** The menu a long press on a card brings up. */
    fun menuFor(item: Item, inContinueWatching: Boolean = false) = send(Step.ItemMenu(item, inContinueWatching))

    fun item(item: Item, rowKey: String? = null) = when {
        item.type == "Season" && item.seriesId != null -> to(DetailsRoute(item.seriesId, seasonId = item.id))
        item.type == "Playlist" -> to(PlaylistRoute(item.id))
        item.type == "Person" -> to(PersonRoute(item.id))
        else -> to(DetailsRoute(item.id, rowKey = rowKey))
    }

    fun person(id: String) = to(PersonRoute(id))

    private fun send(step: Step) {
        channel.trySend(step)
    }
}

/** Where an item starts when Play is pressed. */
fun Item.playRequest(fromStart: Boolean = false) = PlayRequest(id, if (fromStart) 0 else userData?.playbackPositionTicks ?: 0)
