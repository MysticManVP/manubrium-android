package app.manubrium.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.*
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.DetailsRoute
import app.manubrium.android.ui.nav.DownloadsRoute
import app.manubrium.android.ui.nav.play
import app.manubrium.android.ui.theme.*
import app.manubrium.android.ui.theme.Type.tabular
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

@Composable
fun DetailsScreen(graph: Graph, id: String, seasonId: String?, rowKey: String?) {
    // Draw at once from what we have: the full page if seen before, or else the card that was tapped.
    val card = remember(id) { graph.cache.peek<Item>("card:$id") }
    val full = cached(graph, "item:$id", 60_000) { graph.api.item(id) }
    val item = full.value ?: card
    when {
        item != null -> Page(graph, item, full.value != null, card, seasonId, rowKey)
        full.error != null -> Box(Modifier.fillMaxSize().statusBarsPadding()) {
            Problem("Could not load this title. (${full.error?.message ?: "no answer"})", Modifier.align(Alignment.Center)) { full.retry() }
            BackButton({ graph.navigator.back() }, Modifier.padding(8.dp))
        }
        else -> Box(Modifier.fillMaxSize().statusBarsPadding()) { BackButton({ graph.navigator.back() }, Modifier.padding(8.dp)) }
    }
}

/** What the page shows besides the title itself; each part appears once it is known. */
private class Extras(
    val similar: List<Item>,
    val nextUp: Item?,
    val children: List<Item>?,
    val trailers: List<Item>,
    val special: List<Item>,
    val seasons: Loaded<List<Item>>?,
    val episodes: Loaded<List<Item>>?,
    val season: String?,
    val pickSeason: (String) -> Unit,
    /** The show's episodes may be downloaded. */
    val mayDownload: Boolean,
)

@Composable
private fun extras(graph: Graph, item: Item, full: Boolean, firstSeason: String?): Extras {
    val id = item.id
    val series = item.type == "Series"
    val none = emptyList<Item>()
    val similar = cached(graph, "similar:$id", 600_000, live = false, enabled = full && item.listable) { graph.api.similar(id).items }
    val showId = if (series) id else item.seriesId
    val nextUp = cached(graph, if (series) "nextup:$id" else "after:$id", enabled = full && showId != null) {
        if (series) graph.api.nextUp(1, id, rewatching = true).items.take(1) else listOfNotNull(graph.api.nextEpisode(item))
    }
    val children = cached(graph, "children:$id", enabled = full && item.isFolder && !series) { graph.api.items(mapOf("parentId" to id, "sortBy" to "SortName")).items }
    val trailers = cached<List<Item>>(graph, "trailers:$id", 600_000, live = false, enabled = full && (item.localTrailerCount ?: 0) > 0) { graph.api.get("/Items/$id/LocalTrailers", mapOf("userId" to graph.api.account?.userId)) }
    val special = cached<List<Item>>(graph, "special:$id", 600_000, live = false, enabled = full && (item.specialFeatureCount ?: 0) > 0) { graph.api.get("/Items/$id/SpecialFeatures", mapOf("userId" to graph.api.account?.userId)) }

    var picked by rememberSaveable(id) { mutableStateOf(firstSeason) }
    val seasons = if (series) cached(graph, "seasons:$id") { graph.api.seasons(id).items } else null
    val season = seasons?.value?.let { list ->
        list.find { it.id == picked } ?: list.find { it.userData?.played != true && (it.indexNumber ?: 0) > 0 } ?: list.find { (it.indexNumber ?: 0) > 0 } ?: list.firstOrNull()
    }?.id
    // stays on that season, even once its last episode is watched
    LaunchedEffect(season) { if (season != null) picked = season }
    val episodes = if (series) cached(graph, "episodes:$season", enabled = season != null) { graph.api.episodes(id, season).items } else null
    // a show itself always says it can't be downloaded, so one of its episodes is asked
    val sample = episodes?.value?.firstOrNull { it.locationType != "Virtual" }
    val asked = cached(graph, "candownload:$id", 600_000, live = false, enabled = sample != null && sample.canDownload == null) { graph.api.item(sample!!.id) }
    val mayDownload = (sample?.canDownload ?: asked.value?.canDownload) == true
    return Extras(similar.value ?: none, nextUp.value?.firstOrNull(), children.value, trailers.value ?: none, special.value ?: none, seasons, episodes, season, { picked = it }, mayDownload)
}

@Composable
private fun Page(graph: Graph, given: Item, full: Boolean, card: Item?, seasonId: String?, rowKey: String?) {
    val m = LocalMetrics.current
    val list = rememberLazyListState()
    // shown at once when tapped, and put right by what the server says
    var played by remember(given.userData?.played) { mutableStateOf(given.userData?.played == true) }
    var favorite by remember(given.userData?.isFavorite) { mutableStateOf(given.userData?.isFavorite == true) }
    var note by remember(given.id) { mutableStateOf("") }
    val more = extras(graph, given, full, seasonId)
    var version by rememberSaveable(given.id) { mutableStateOf<String?>(null) }
    val item = given.mediaSources.find { it.id == version }?.let { given.copy(mediaSources = listOf(it) + (given.mediaSources - it)) } ?: given
    val method by produceState<PlaySource?>(null, given.id, full, version) {
        value = null
        if (full && given.playable && given.mediaSources.isNotEmpty()) value = quietly { graph.negotiator.resolve(given.id, mediaSourceId = version) }
    }
    fun save(change: suspend () -> Unit, undo: () -> Unit) {
        note = ""
        graph.scope.launch {
            try {
                change()
                graph.cache.touch(given.id, given.seriesId, given.seasonId)
                savedHere.tryEmit(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                undo()
                note = NOT_SAVED
            }
        }
    }
    val state = PageState(
        item, full, more, method, played, favorite, note, version != null,
        onVersion = { version = it },
        onPlayed = { val now = !played; played = now; save({ graph.api.setPlayed(given.id, now) }) { played = !now } },
        onFavorite = { val now = !favorite; favorite = now; save({ graph.api.setFavorite(given.id, now) }) { favorite = !now } },
        onNote = { note = it },
    )
    val poster = graph.poster(item, 600)
    val backdrop = graph.api.image(item, ImageType.Backdrop, backdropWidth(m))
    val under = card?.let { graph.poster(it) }
    // the page takes on a little of the artwork's colour, fading out further down
    val tone = remember(item.id, poster?.blurhash, backdrop?.blurhash) { toneOf(Blurhash.average(poster?.blurhash ?: backdrop?.blurhash)) }

    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to tone, 0.55f to tone, 1f to Bg))) {
        val gridColumns = columnsFor(maxWidth - m.side * 2, gridMin(), m.gapX)
        val full = maxWidth
        if (!m.compact) {
            ServerImage(backdrop ?: poster, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to tone.copy(alpha = 0.92f), 0.5f to tone.copy(alpha = 0.72f), 1f to tone.copy(alpha = 0.25f))))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to tone.copy(alpha = 0.2f), 0.75f to tone.copy(alpha = 0.92f), 1f to Bg)))
        }
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = pagePadding().calculateBottomPadding())) {
            item("head") {
                if (m.compact) Column {
                    Box {
                        val art = Modifier.fillMaxWidth().height(full * 0.62f)
                        Box(art.graphicsLayer { if (list.firstVisibleItemIndex == 0) translationY = list.firstVisibleItemScrollOffset * 0.5f }) {
                            ServerImage(backdrop ?: poster, Modifier.fillMaxSize())
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Bg.copy(alpha = 0.35f), 0.35f to Color.Transparent, 0.75f to tone.copy(alpha = 0.7f), 1f to tone)))
                        }
                        Row(Modifier.padding(horizontal = m.side).padding(top = full * 0.62f - 64.dp).fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.Bottom) {
                            BigPoster(item, poster, under, rowKey, Modifier.width(112.dp))
                            Column(Modifier.weight(1f).padding(top = 72.dp), Arrangement.spacedBy(8.dp)) { Heading(graph, state) }
                        }
                    }
                    Column(Modifier.padding(horizontal = m.side).padding(top = 14.dp), Arrangement.spacedBy(14.dp)) { Facts(graph, state) }
                } else {
                    Row(Modifier.padding(horizontal = m.side).padding(top = pagePadding(if (m.tv || m.short) 24.dp else 72.dp).calculateTopPadding()), Arrangement.spacedBy(32.dp)) {
                        if (!m.tv) BigPoster(item, poster, under, rowKey, Modifier.width(if (m.wide && !m.short) 260.dp else 180.dp))
                        Column(Modifier.weight(1f, false).widthIn(max = 720.dp), Arrangement.spacedBy(14.dp)) {
                            Heading(graph, state)
                            Facts(graph, state)
                        }
                    }
                }
            }
            if (item.type == "Series") episodes(graph, item, more, m)
            if (item.type == "Episode" && more.nextUp != null) item("next") { MediaRow(graph, "Next up", listOf(more.nextUp), "after", Modifier.padding(top = 32.dp), thumbs = true) }
            if (!more.children.isNullOrEmpty()) {
                item("items") { RowTitle("Items", Modifier.padding(start = m.side, top = 32.dp, bottom = 12.dp)) }
                gridOf(graph, more.children, gridColumns, m, "in:${item.id}")
            }
            if (item.isFolder && item.type != "Series" && more.children?.isEmpty() == true) item("empty") { Empty("Nothing here yet.") }
            val people = item.people.filter { it.type in listOf("Actor", "Director", "GuestStar") }.distinctBy { it.id + it.type }.take(24)
            if (people.isNotEmpty() && item.type != "BoxSet") item("people") {
                ScrollRow("Cast & crew", people, { it.id + it.type }, Modifier.padding(top = 32.dp)) { PersonCard(graph, it) }
            }
            item("special") { MediaRow(graph, "Extras", more.special, "special", Modifier.padding(top = 32.dp), thumbs = true) }
            item("similar") { MediaRow(graph, "More like this", more.similar, "like:${item.id}", Modifier.padding(top = 32.dp)) }
        }
        if (!m.tv) BackButton({ graph.navigator.back() }, Modifier.statusBarsPadding().padding(8.dp))
    }
}

/** Dark enough for text whatever the artwork is. */
private fun toneOf(color: Color?): Color {
    if (color == null) return Bg
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color.toArgb(), hsv)
    // grey artwork gives no colour, only fog
    val strength = (hsv[1] / 0.35f).coerceAtMost(1f)
    hsv[1] = (hsv[1] * 1.2f).coerceAtMost(0.72f)
    hsv[2] = 0.18f
    return lerp(Bg, Color(android.graphics.Color.HSVToColor(hsv)), 0.85f * strength)
}

private class PageState(
    val item: Item,
    val full: Boolean,
    val more: Extras,
    val method: PlaySource?,
    val played: Boolean,
    val favorite: Boolean,
    val note: String,
    val versionPicked: Boolean,
    val onVersion: (String) -> Unit,
    val onPlayed: () -> Unit,
    val onFavorite: () -> Unit,
    val onNote: (String) -> Unit,
)

@Composable
private fun BigPoster(item: Item, poster: Picture?, under: Picture?, rowKey: String?, modifier: Modifier) {
    ServerImage(
        poster, modifier.aspectRatio(2 / 3f).flyingPoster(rowKey, item.id).shadow(16.dp, Radius.LargePoster).clip(Radius.LargePoster).background(Panel),
        fallback = titleOf(item), under = under,
    )
}

@Composable
private fun Heading(graph: Graph, s: PageState) {
    val item = s.item
    val m = LocalMetrics.current
    if (item.type == "Episode") {
        Text(
            item.seriesName.orEmpty(),
            Modifier.tap { item.seriesId?.let { graph.navigator.to(DetailsRoute(it, item.seasonId)) } }.heightIn(min = 48.dp).padding(top = 14.dp),
            AccentText, style = Type.PanelTitle, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        val place = listOfNotNull(item.parentIndexNumber?.let { "Season $it" }, item.indexNumber?.let { "Episode $it" })
        if (place.isNotEmpty()) Text(place.joinToString(" · ").uppercase(), Modifier.clip(Radius.Pill).background(Selected).padding(horizontal = 12.dp, vertical = 5.dp).semantics { contentDescription = place.joinToString(" ") }, TextMain, style = Type.Overline)
        Text(item.name, style = if (m.compact) Type.Screen.copy(fontSize = Type.Heading.fontSize * 1.15f, lineHeight = Type.Heading.lineHeight * 1.15f) else Type.Display, maxLines = 3, overflow = TextOverflow.Ellipsis)
    } else {
        LogoOrTitle(graph, item, if (m.compact) 240 else 420, if (m.compact) 88 else 140, TextAlign.Start, large = true)
    }
    if (!m.compact && item.taglines.isNotEmpty()) Tagline(item)
    MetaLine(item) {
        if (item.playable && (item.runTimeTicks ?: 0) > 0) {
            val left = (item.runTimeTicks!! - (item.userData?.playbackPositionTicks ?: 0)) / TICKS_PER_MS
            Text("Ends at ${endsAt(left)}", color = Dim, style = Type.Meta)
        }
        item.criticRating?.let { Text("🍅 ${it.roundToInt()}%", Modifier.semantics { contentDescription = "Critics ${it.roundToInt()} percent" }, Dim, style = Type.Meta) }
        val count = item.childCount ?: 0
        if (item.type == "Series" && count > 0) Text(if (count == 1) "1 season" else "$count seasons", color = Dim, style = Type.Meta)
        val titles = s.more.children?.size ?: 0
        if (item.type == "BoxSet" && titles > 0) Text(if (titles == 1) "1 title" else "$titles titles", color = Dim, style = Type.Meta)
    }
}

@Composable
private fun Tagline(item: Item) = item.taglines.firstOrNull()?.takeIf { it.isNotBlank() }?.let { Text(it, color = Muted, style = Type.Body.copy(fontStyle = FontStyle.Italic)) }

@Composable
private fun Facts(graph: Graph, s: PageState) {
    val item = s.item
    val m = LocalMetrics.current
    var why by remember { mutableStateOf(false) }
    val badges = if (item.playable) mediaBadges(item) else emptyList()
    if (badges.isNotEmpty() || s.method != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        for (b in badges) Chip(b, ChipKind.Outline)
        s.method?.let { MethodChip(it) { why = true } }
        // Play uses the copy on this device, which may be smaller than what the badges say
        val copies by graph.downloads.list.collectAsStateWithLifecycle()
        copies.find { it.itemId == item.id && it.status == DownloadStatus.Done }?.let { Chip(listOfNotNull("Downloaded", it.quality?.name).joinToString(" · "), ChipKind.Good, Icons.Download) }
    }
    Actions(graph, s) { why = true }
    ErrorLine(s.note)
    if (m.compact) Tagline(item)
    item.overview?.takeIf { it.isNotBlank() }?.let { Overview(it) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Fact("Genres", item.genres.joinToString(", "))
        val directors = item.people.filter { it.type == "Director" }.distinctBy { it.id }.take(4)
        if (directors.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Text("Director", color = Dim, style = Type.Meta)
            for (p in directors) Text(p.name, Modifier.tap { graph.navigator.person(p.id) }.heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 14.dp), AccentText, style = Type.Meta)
        }
        Fact("Studio", item.studios.joinToString(", ") { it.name })
    }
    if (why) MethodSheet(s) { why = false }
}

@Composable
private fun Fact(name: String, value: String) {
    if (value.isNotEmpty()) FlowRow(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(name, color = Dim, style = Type.Meta)
        Text(value, color = TextMain, style = Type.Meta)
    }
}

/** A few lines of text that open fully with a tap. */
@Composable
internal fun Overview(text: String, lines: Int = 4) {
    var open by rememberSaveable(text) { mutableStateOf(false) }
    var cut by remember(text) { mutableStateOf(false) }
    Text(
        text, if (cut || open) Modifier.tap(press = 1f, label = if (open) "Show less" else "Show all") { open = !open } else Modifier, Muted,
        style = Type.Body, maxLines = if (open) Int.MAX_VALUE else lines, overflow = TextOverflow.Ellipsis, onTextLayout = { if (!open) cut = it.hasVisualOverflow },
    )
}

private fun methodName(p: PlaySource) = when {
    p.method == PlayMethod.DirectPlay -> "Direct Play"
    p.method == PlayMethod.DirectStream -> "Direct Stream"
    p.audioOnly -> "Direct video · audio converted"
    else -> "Transcode" + (p.reasons.firstOrNull()?.let { " · " + reasonLabel(it) } ?: "")
}

@Composable
private fun MethodChip(p: PlaySource, onClick: () -> Unit) = when {
    p.method != PlayMethod.Transcode -> Chip(methodName(p), ChipKind.Good, Icons.Bolt, onClick)
    p.audioOnly -> Chip(methodName(p), ChipKind.Soft, Icons.Bolt, onClick)
    else -> Chip(methodName(p), ChipKind.Warn, onClick = onClick)
}

@Composable
private fun MethodSheet(s: PageState, onClose: () -> Unit) = BottomSheet(onClose, "Playback info") {
    val p = s.method
    val why = p?.reasons?.joinToString(", ") { reasonLabel(it) }.orEmpty()
    if (p != null) Text(
        when {
            p.method == PlayMethod.DirectPlay -> "Plays the original file with no server processing."
            p.method == PlayMethod.DirectStream -> "Original streams, no re-encoding."
            p.audioOnly -> "Video is sent untouched; audio is converted" + if (why.isEmpty()) "." else " ($why)."
            else -> "The server converts this while you watch" + if (why.isEmpty()) "." else ": $why."
        },
        Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Muted,
    )
    val source = p?.source ?: s.item.mediaSources.firstOrNull()
    val streams = s.item.mediaSources.firstOrNull()?.mediaStreams?.ifEmpty { null } ?: s.item.mediaStreams
    val rows = buildList {
        if (p != null) add("Method" to methodName(p))
        source?.name?.let { add("File" to it) }
        source?.container?.let { add("Container" to it.uppercase()) }
        source?.size?.let { add("Size" to fileSize(it)) }
        source?.bitrate?.let { add("Bitrate" to "${it / 100_000 / 10.0} Mbps") }
        streams.filter { it.isVideo }.forEach { add("Video" to streamLabel(it)) }
        streams.filter { it.isAudio }.forEach { add("Audio" to streamLabel(it)) }
        streams.filter { it.isSubtitle }.forEach { add("Subtitles" to streamLabel(it)) }
    }
    for ((name, value) in rows) Row(Modifier.padding(horizontal = 20.dp, vertical = 5.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp)) {
        Text(name, Modifier.width(88.dp), Dim, style = Type.Meta)
        Text(value, style = Type.Meta)
    }
}

// ---------- buttons ----------

@Composable
private fun Actions(graph: Graph, s: PageState, onInfo: () -> Unit) {
    val item = s.item
    val m = LocalMetrics.current
    val nextUp = s.more.nextUp?.takeIf { item.type == "Series" }
    val ticks = item.userData?.playbackPositionTicks ?: 0
    val playable = item.playable
    val list by graph.watchlist.ids.collectAsStateWithLifecycle()
    val downloads by graph.downloads.list.collectAsStateWithLifecycle()
    val listed = item.id in list
    val copy = downloads.find { it.itemId == item.id }
    var more by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    val series = item.type == "Series"
    fun start(fromStart: Boolean) {
        val here = graph.remote.selected.value == null && !graph.together.inGroup
        if (s.versionPicked && here) graph.play(PlayRequest(item.id, if (fromStart) 0 else ticks, mediaSourceId = item.mediaSources.first().id)) else graph.play(item, fromStart)
    }

    val wide = if (m.compact) Modifier.fillMaxWidth() else Modifier
    val main: @Composable () -> Unit = {
        if (playable) AppButton(if (ticks > 0) "Resume ${progressOf(item).roundToInt()}%" else "Play", { start(false) }, wide.firstFocus(), ButtonKind.Primary, Icons.Play)
        if (playable && ticks > 0) AppButton("From start", { start(true) }, wide, icon = Icons.Replay)
        if (nextUp != null) AppButton("${if (progressOf(nextUp) > 0) "Resume" else "Play"} ${episodeLabel(nextUp)}", { graph.play(nextUp) }, wide.firstFocus(), ButtonKind.Primary, Icons.Play)
        if (playable && item.mediaSources.size > 1) VersionPicker(item, s.onVersion, wide)
    }
    val round = buildList {
        add(Toggle("Watched", Icons.Check, s.played, Good, s.onPlayed))
        add(Toggle("Favorite", Icons.Heart, s.favorite, Favorite, s.onFavorite))
        if (item.type == "Movie") add(Toggle("Watchlist", Icons.Bookmark, listed, Accent, { graph.listTitle(item, !listed) }))
        if (playable && item.canDownload == true && !m.tv) add(
            Toggle(
                if (copy == null) "Download" else if (copy.status == DownloadStatus.Done) "Downloaded" else "${copy.percent}%",
                Icons.Download, copy != null, Good, { if (copy != null) graph.navigator.tab(DownloadsRoute) else downloading = true },
                part = copy?.takeIf { it.status != DownloadStatus.Done }?.let { it.percent / 100f },
            ),
        )
        if (series && s.more.mayDownload && !m.tv) {
            val here = downloads.filter { it.item.seriesId == item.id }
            val coming = here.any { it.status != DownloadStatus.Done }
            val percent = if (coming) here.sumOf { if (it.status == DownloadStatus.Done) 100 else it.percent } / here.size else 100
            add(
                Toggle(
                    if (coming) "$percent%" else "Download",
                    Icons.Download, here.isNotEmpty(), Good, { downloading = true }, part = if (coming) percent / 100f else null,
                ),
            )
        }
        if (s.full && !item.isFolder || item.listable) add(Toggle("More", Icons.More, null, TextMain, { more = true }))
    }
    if (m.compact) {
        if (playable && ticks > 0 && item.mediaSources.size <= 1 && LocalDensity.current.fontScale < 1.3f) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppButton("Resume ${progressOf(item).roundToInt()}%", { start(false) }, Modifier.weight(1f), ButtonKind.Primary, Icons.Play)
            AppButton("From start", { start(true) }, Modifier.weight(0.8f), icon = Icons.Replay)
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { main() }
        val columns = if (LocalDensity.current.fontScale >= 1.3f) 3 else round.size
        for (row in round.chunked(columns)) Row(Modifier.fillMaxWidth()) { for (t in row) ActionColumn(t, Modifier.weight(1f)) }
    } else FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        main()
        for (t in round) RoundAction(t)
    }
    if (more) MoreSheet(graph, s, onInfo) { more = false }
    if (downloading) {
        val seasons = s.more.seasons?.value
        if (!series) DownloadSheet(graph, downloadTitle(item), listOf(item), onClose = { downloading = false })
        else if (seasons != null) SeasonsSheet(graph, item, seasons) { downloading = false }
    }
}

/** [on] null: a plain button. [part]: how far a download is. */
private class Toggle(val name: String, val icon: ImageVector, val on: Boolean?, val color: Color, val onClick: () -> Unit, val part: Float? = null)

@Composable
private fun Modifier.toggle(t: Toggle, shape: androidx.compose.ui.graphics.Shape) = tap(shape, press = 0.92f, onClick = t.onClick).semantics(mergeDescendants = true) {
    contentDescription = t.name
    if (t.on != null) stateDescription = if (t.on) "on" else "off"
}

@Composable
private fun ToggleIcon(t: Toggle) = Box(Modifier.size(28.dp), Alignment.Center) {
    if (t.part != null) CircularProgressIndicator({ t.part }, Modifier.size(28.dp), Good, 2.dp, Border)
    // filled as well as coloured, so it doesn't take colour to see
    if (t.on == true && (t.icon == Icons.Heart || t.icon == Icons.Bookmark)) Icon(if (t.icon == Icons.Heart) Icons.HeartFull else Icons.BookmarkFull, null, Modifier.size(24.dp), t.color)
    Icon(t.icon, null, Modifier.size(if (t.part != null) 14.dp else 24.dp), if (t.on == true) t.color else TextMain)
}

@Composable
private fun ActionColumn(t: Toggle, modifier: Modifier) {
    Column(modifier.toggle(t, Radius.Field).heightIn(min = 60.dp).padding(vertical = 6.dp), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        ToggleIcon(t)
        Text(t.name, color = if (t.on == true) t.color else Muted, style = Type.Chip.tabular(), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RoundAction(t: Toggle) {
    Box(Modifier.size(48.dp).toggle(t, CircleShape).background(if (t.on == true) t.color.copy(alpha = 0.16f) else Color(0x1FFFFFFF)), Alignment.Center) { ToggleIcon(t) }
}

@Composable
private fun VersionPicker(item: Item, onPick: (String) -> Unit, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    val name = { s: MediaSource -> s.name?.ifBlank { null } ?: s.container?.uppercase() ?: "File" }
    AppButton("Version: ${name(item.mediaSources.first())}", { open = true }, modifier, icon = Icons.Down)
    if (open) BottomSheet({ open = false }, "Version") {
        for (source in item.mediaSources) SheetRow(name(source), { onPick(source.id); open = false }, hint = source.size?.let(::fileSize), selected = source.id == item.mediaSources.first().id)
    }
}

@Composable
private fun MoreSheet(graph: Graph, s: PageState, onInfo: () -> Unit, onClose: () -> Unit) {
    val item = s.item
    val context = LocalContext.current
    var step by remember { mutableStateOf("menu") }
    // only newer servers can tell
    val collections by produceState(emptyList<Item>()) { value = quietly { graph.api.get<ItemsPage>("/Items/${item.id}/Collections", mapOf("userId" to graph.api.account?.userId)).items }.orEmpty() }
    when (step) {
        "device" -> PlayOnSheet(graph, item, onClose)
        "playlist" -> AddToPlaylistSheet(graph, item, onClose)
        else -> BottomSheet(onClose, titleOf(item)) {
            val trailer = s.more.trailers.firstOrNull()
            val online = item.remoteTrailers.firstOrNull { it.url?.startsWith("http", ignoreCase = true) == true }
            if (trailer != null) SheetRow("Watch the trailer", { onClose(); graph.play(trailer) }, icon = Icons.Play)
            else if (online != null) SheetRow("Watch the trailer", { onClose(); graph.openWeb(context, online.url) }, icon = Icons.Play, hint = "Opens outside Manubrium")
            SheetRow("Play on another device", { step = "device" }, icon = Icons.Devices)
            SheetRow("Add to playlist", { step = "playlist" }, icon = Icons.Playlist)
            if (item.type == "Series") {
                val list by graph.watchlist.ids.collectAsStateWithLifecycle()
                val listed = item.id in list
                SheetRow(if (listed) "Remove from watchlist" else "Add to watchlist", { onClose(); graph.listTitle(item, !listed) }, icon = Icons.Bookmark)
            }
            for (c in collections) SheetRow("Go to ${c.name}", { onClose(); graph.openItem(c) }, icon = Icons.Library)
            if (item.playable) SheetRow("Playback info", { onClose(); onInfo() }, icon = Icons.Info)
        }
    }
}

// ---------- episodes ----------

private fun LazyListScope.episodes(graph: Graph, series: Item, more: Extras, m: Metrics) {
    val seasons = more.seasons ?: return
    val episodes = more.episodes ?: return
    item("seasons") {
        val downloads by graph.downloads.list.collectAsStateWithLifecycle()
        val missing = missingOf(episodes.value.orEmpty(), downloads)
        var picking by remember { mutableStateOf<List<Item>?>(null) }
        val season = seasons.value?.find { it.id == more.season }
        val pills: @Composable (Modifier) -> Unit = { mod ->
            LazyRow(mod, contentPadding = PaddingValues(horizontal = m.side), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(seasons.value.orEmpty(), { it.id }) { s ->
                    Pill(s.name, s.id == more.season, { more.pickSeason(s.id) }, strong = true, icon = if (s.userData?.played == true) Icons.Check else null, iconTint = Good)
                }
            }
        }
        val button: @Composable () -> Unit = {
            if (missing.isNotEmpty() && more.mayDownload && !m.tv) {
                AppButton("Download season", { picking = missing }, Modifier.padding(horizontal = m.side), icon = Icons.Download, small = true)
            }
        }
        if (m.compact) Column(Modifier.padding(top = 28.dp)) {
            pills(Modifier)
            button()
        } else Row(Modifier.padding(top = 28.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            pills(Modifier.weight(1f))
            button()
        }
        picking?.let { list -> DownloadSheet(graph, listOfNotNull(series.name, season?.name).joinToString(" · "), list, onClose = { picking = null }) }
    }
    val known = episodes.value
    when {
        known != null -> items(known, { "ep:" + it.id }, { "episode" }) { EpisodeRow(graph, it, m) }
        seasons.error != null || episodes.error != null -> item("episodes-failed") { Problem { seasons.retry(); episodes.retry() } }
        seasons.value?.isEmpty() == true -> item("episodes-none") { Empty("Nothing here yet.") }
        else -> items(4, { "ep-wait$it" }) {
            Waiting {
                Row(Modifier.padding(horizontal = m.side, vertical = 10.dp), Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.width(if (m.compact) 136.dp else 220.dp).aspectRatio(16 / 9f).shimmer(Radius.Thumb))
                    Column(Modifier.padding(top = 6.dp), Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.width(160.dp).height(14.dp).shimmer(Radius.Chip))
                        Box(Modifier.width(100.dp).height(12.dp).shimmer(Radius.Chip))
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeRow(graph: Graph, ep: Item, m: Metrics) {
    val source = remember { MutableInteractionSource() }
    val menu = { graph.navigator.menuFor(ep) }
    val missing = ep.locationType == "Virtual"
    val overview: @Composable () -> Unit = {
        if (!ep.overview.isNullOrBlank()) Text(ep.overview, Modifier.padding(top = 6.dp), Muted, style = Type.Meta, maxLines = if (m.compact) 2 else 3, overflow = TextOverflow.Ellipsis)
    }
    Row(Modifier.padding(horizontal = (m.side - 8.dp).coerceAtLeast(0.dp)), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).focusRing(source, Radius.Thumb).clip(Radius.Thumb)
                .combinedClickable(source, androidx.compose.foundation.LocalIndication.current, enabled = !missing, onClickLabel = "Play", role = Role.Button, onLongClickLabel = "More actions", onLongClick = menu) { graph.play(ep) }
                .semantics(mergeDescendants = true) {
                    contentDescription = listOfNotNull(ep.indexNumber?.let { "Episode $it" }, ep.name, runtime(ep.runTimeTicks).ifEmpty { null }, if (ep.userData?.played == true) "watched" else null, if (missing) "not on the server" else null).joinToString(", ")
                    customActions = listOf(CustomAccessibilityAction("More info") { graph.openItem(ep); true })
                }
                .padding(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.width(if (m.compact) 136.dp else 220.dp).aspectRatio(16 / 9f).clip(Radius.Thumb)) {
                    ServerImage(graph.api.image(ep, ImageType.Primary, 480), Modifier.fillMaxSize(), episodeLabel(ep))
                    WatchedBadge(ep)
                    ProgressLine(ep)
                }
                Column(Modifier.weight(1f)) {
                    Text(listOfNotNull(ep.indexNumber?.let { "$it." }, ep.name).joinToString(" "), style = Type.PanelTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOf(runtime(ep.runTimeTicks), shortDate(ep.premiereDate), if (missing) "Not on the server" else "").filter { it.isNotEmpty() }.joinToString(" · "), Modifier.padding(top = 2.dp), Dim, style = Type.CardSub)
                    if (!m.compact) overview()
                }
            }
            if (m.compact) overview()
        }
        IconBtn(Icons.More, "More actions for ${ep.name}", menu, tint = Muted)
    }
}

internal fun shortDate(date: String?): String = date?.let {
    runCatching { DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).format(OffsetDateTime.parse(it)) }.getOrNull()
}.orEmpty()
