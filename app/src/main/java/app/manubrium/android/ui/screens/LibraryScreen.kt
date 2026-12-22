package app.manubrium.android.ui.screens

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.manubrium.android.core.FilterChoices
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.SignedOutException
import app.manubrium.android.core.quietly
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.LibraryRoute
import app.manubrium.android.ui.nav.PlaylistsRoute
import app.manubrium.android.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private const val PAGE = 60
private const val IMAGES = "Primary,Thumb,Backdrop,Logo"

internal enum class Sort(val field: String, val label: String, val ascending: Boolean) {
    Name("SortName", "Name", true),
    Added("DateCreated", "Date added", false),
    Released("PremiereDate", "Release date", false),
    Stars("CommunityRating", "Rating", false),
    Shuffle("Random", "Shuffle", true),
}

internal enum class Show(val label: String, val filter: String?) {
    All("All", null),
    Unwatched("Unwatched", "IsUnplayed"),
    InProgress("In progress", "IsResumable"),
    Favorites("Favorites", "IsFavorite"),
}

internal data class LibraryQuery(
    val library: Item? = null,
    val sort: Sort = Sort.Name,
    val ascending: Boolean = true,
    val show: Show = Show.All,
    val genres: List<String> = emptyList(),
    val decades: List<Int> = emptyList(),
    val rating: Int = 0,
) {
    val filters get() = genres.size + decades.size + if (rating > 0) 1 else 0

    /** The kinds of title in the library, or null to list what is directly inside it. */
    val types get() = when (library?.collectionType) {
        "movies" -> "Movie"
        "tvshows" -> "Series"
        "boxsets" -> "BoxSet"
        "musicvideos" -> "MusicVideo"
        else -> null
    }

    fun toMap(start: Int): Map<String, Any?> = mapOf(
        "parentId" to library?.id,
        "startIndex" to start,
        "limit" to PAGE,
        "sortBy" to if (sort == Sort.Name) sort.field else "${sort.field},SortName",
        "sortOrder" to if (ascending) "Ascending" else "Descending",
        "genres" to genres.joinToString("|"),
        "years" to decades.flatMap { it until it + 10 },
        "minCommunityRating" to rating.takeIf { it > 0 },
        "filters" to show.filter,
        "enableImageTypes" to IMAGES,
        "includeItemTypes" to types,
        "recursive" to if (types != null) true else null,
    )
}

/** What is loaded of a library. Kept while its page is in the back stack, so going back finds it as it was. */
internal class LibraryModel(private val graph: Graph) : ViewModel() {
    var query by mutableStateOf(LibraryQuery())
        private set
    var total by mutableStateOf<Int?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var choices by mutableStateOf<FilterChoices?>(null)
        private set
    var choicesFailed by mutableStateOf(false)
        private set
    private val pages = mutableStateMapOf<Int, List<Item>>()
    private val coming = HashMap<Int, Job>()
    private var failedPage = 0

    /** Shuffle: the whole order, fetched once so pages never repeat or skip. */
    private var order: List<String>? = null

    fun at(index: Int): Item? = pages[index / PAGE]?.getOrNull(index % PAGE)

    fun show(new: LibraryQuery) {
        if (new == query && total != null) return
        if (new.library?.id != query.library?.id) {
            choices = null
            choicesFailed = false
        }
        query = new
        clear()
        load(0)
    }

    fun retry() {
        failed = false
        load(failedPage)
    }

    private fun clear() {
        coming.values.forEach { it.cancel() }
        coming.clear()
        pages.clear()
        order = null
        total = null
        failed = false
        failedPage = 0
    }

    /** Loads the pages holding items [first] to [last]. After a failure it waits to be asked again. */
    fun need(first: Int, last: Int) {
        if (failed) return
        val end = (total ?: return) - 1
        for (page in first.coerceAtLeast(0) / PAGE..last.coerceAtMost(end) / PAGE) load(page)
    }

    private fun load(page: Int, again: Boolean = false) {
        if (coming[page]?.isActive == true || page in pages && !again || query.library == null) return
        coming[page] = viewModelScope.launch {
            try {
                if (again) graph.negotiator.settled()
                if (query.sort == Sort.Shuffle) shuffled(page) else {
                    val answer = graph.api.items(query.toMap(page * PAGE))
                    pages[page] = answer.items
                    total = answer.totalRecordCount
                }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is SignedOutException) sessionExpired = true
                if (!again) {
                    failedPage = page
                    failed = true
                }
            }
        }
    }

    private suspend fun shuffled(page: Int) {
        val all = order ?: graph.api.items(query.toMap(0) + mapOf("limit" to null, "startIndex" to null, "fields" to null, "enableImages" to false, "enableUserData" to false)).items.map { it.id }.also { order = it }
        val ids = all.drop(page * PAGE).take(PAGE)
        val found = if (ids.isEmpty()) emptyList() else graph.api.items(mapOf("ids" to ids, "enableImageTypes" to IMAGES)).items
        pages[page] = ids.mapNotNull { id -> found.find { it.id == id } }
        total = all.size
    }

    /** Something was watched or changed: fetch what is on screen again, leaving it there meanwhile. */
    fun refresh(first: Int, last: Int) {
        if (total == null) return retry()
        val near = first / PAGE..last / PAGE
        pages.keys.filter { it !in near }.forEach { pages.remove(it) }
        near.filter { it in pages }.forEach { load(it, again = true) }
    }

    fun loadChoices() {
        if (choices != null && !choicesFailed) return
        viewModelScope.launch {
            val found = quietly { graph.api.filterChoices(query.library?.id, query.types) }
            choicesFailed = found == null
            choices = found ?: FilterChoices()
        }
    }
}

@Composable
fun LibraryScreen(graph: Graph, id: String?) {
    val m = LocalMetrics.current
    val context = LocalContext.current
    val model = viewModel { LibraryModel(graph) }
    val prefs = remember { context.getSharedPreferences("browsing", Context.MODE_PRIVATE) }
    val remembered = "library:" + graph.api.account?.key
    val views = cached(graph, "views", live = false) { graph.views() }
    val grid = rememberLazyGridState()
    val query = model.query
    val total = model.total

    LaunchedEffect(views.value) {
        val all = views.value ?: return@LaunchedEffect
        if (query.library != null) return@LaunchedEffect // came back to it as it was
        val wanted = id ?: prefs.getString(remembered, null)
        val library = all.find { it.id == wanted } ?: if (id != null) quietly { graph.api.item(id) } ?: Item(id = id, name = "Library") else all.firstOrNull()
        if (library != null) model.show(LibraryQuery(library))
    }
    LaunchedEffect(Unit) { graph.navigator.reselected.collect { if (it is LibraryRoute) grid.animateScrollToItem(0) } }
    LaunchedEffect(Unit) { graph.refreshes().collect { grid.layoutInfo.visibleItemsInfo.let { v -> if (v.isNotEmpty()) model.refresh((v.first().index - HEADERS).coerceAtLeast(0), (v.last().index - HEADERS).coerceAtLeast(0)) } } }
    LaunchedEffect(grid, total) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.let { v -> if (v.isEmpty()) null else v.first().index - HEADERS to v.last().index - HEADERS } }.distinctUntilChanged().collectLatest { seen ->
            val (first, last) = seen ?: return@collectLatest
            delay(60) // while the scroller is dragged fast, only where it slows down is loaded
            val screen = last - first + 1
            model.need(first - screen, last + screen * 3)
        }
    }
    fun change(new: LibraryQuery) {
        grid.requestScrollToItem(0)
        model.show(new)
    }

    var sorting by remember { mutableStateOf(false) }
    var filtering by remember { mutableStateOf(false) }
    val failed = model.failed || views.value == null && views.error != null
    val top = pagePadding()
    Row(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f)) {
            val columns = columnsFor(maxWidth - m.side * 2, gridMin(), m.gapX)
            LazyVerticalGrid(
                GridCells.Fixed(columns), Modifier.fillMaxSize(), grid,
                PaddingValues(start = m.side, end = m.side, bottom = top.calculateBottomPadding()), horizontalArrangement = Arrangement.spacedBy(m.gapX), verticalArrangement = Arrangement.spacedBy(m.gapY),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }, contentType = "head") {
                    Column(Modifier.padding(top = top.calculateTopPadding()), Arrangement.spacedBy(12.dp)) {
                        val all = views.value.orEmpty()
                        // opened from a card: this library only
                        if (id == null) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                            for (v in all) Pill(v.name, v.id == query.library?.id, {
                                prefs.edit { putString(remembered, v.id) }
                                change(LibraryQuery(v))
                            })
                            Pill("Playlists", false, { graph.navigator.to(PlaylistsRoute) }, icon = Icons.Playlist)
                        }
                        ScreenTitle(
                            query.library?.name ?: "Library", onBack = if (id != null) ({ graph.navigator.back() }) else null,
                            sub = when {
                                total == 1 -> "1 item"
                                total != null -> "${NumberFormat.getIntegerInstance().format(total)} items"
                                failed -> ""
                                views.value?.isEmpty() == true -> "There are no libraries here yet."
                                else -> "Loading…"
                            },
                        )
                    }
                }
                stickyHeader(contentType = "tools") {
                    val pinned by remember { derivedStateOf { grid.firstVisibleItemIndex > 0 } }
                    // over the cards that scroll under it, out to the edges
                    Row(
                        Modifier.graphicsLayer { clip = false }.background(Bg).padding(top = if (pinned) top.calculateTopPadding() - 16.dp else 0.dp).fillMaxWidth(),
                        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                    ) {
                        Row(Modifier.weight(1f, fill = false).clip(Radius.Pill).horizontalScroll(rememberScrollState())) { Segmented(Show.entries.map { it to it.label }, query.show, { change(query.copy(show = it)) }) }
                        if (m.compact) {
                            IconBtn(Icons.Sort, "Sort by, now ${query.sort.label}", { sorting = true }, background = Surface)
                            IconBtn(Icons.Filter, if (query.filters > 0) "Filters, ${query.filters} on" else "Filters", { filtering = true; model.loadChoices() }, tint = if (query.filters > 0) Ink else TextMain, background = if (query.filters > 0) Accent else Surface)
                            return@Row
                        }
                        AppButton(query.sort.label, { sorting = true }, icon = Icons.Sort, small = true)
                        AppButton(if (query.filters > 0) "Filters · ${query.filters}" else "Filters", { filtering = !filtering; model.loadChoices() }, if (query.filters > 0) Modifier.border(1.dp, Accent, Radius.Pill) else Modifier, icon = Icons.Filter, small = true)
                    }
                }
                if (total != null) items(total, contentType = { "card" }) { i ->
                    val item = model.at(i)
                    if (item != null) PosterCard(graph, item, rowKey = "library") else CardSkeleton()
                } else if (!failed && views.value?.isEmpty() != true) items(18) { Waiting { CardSkeleton() } }
                if (failed && total == null) item(span = { GridItemSpan(maxLineSpan) }) { Problem { if (views.value == null) views.retry() else model.retry() } }
                if (total == 0) item(span = { GridItemSpan(maxLineSpan) }) {
                    if (query.filters > 0 || query.show != Show.All) Empty("Nothing matches these filters.") { AppButton("Clear filters", { change(LibraryQuery(query.library, query.sort, query.ascending)) }, small = true) }
                    else Empty("Nothing here yet.")
                }
            }
            if (failed && total != null) Column(Modifier.align(Alignment.BottomCenter).padding(16.dp).clip(Radius.Dialog).background(Sheet).padding(horizontal = 20.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Could not reach your server.", color = Muted, style = Type.Meta)
                AppButton("Try again", { model.retry() }, small = true)
            }
            if ((total ?: 0) > PAGE && query.sort != Sort.Shuffle && !m.tv) FastScroller(grid, total ?: 0) { i -> model.at(i)?.let { markOf(it, query.sort) } }
        }
        if (filtering && m.wide) Column(Modifier.width(320.dp).fillMaxHeight().background(Bg2).verticalScroll(rememberScrollState()).padding(top)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Filters", style = Type.Heading)
                IconBtn(Icons.Close, "Close the filters", { filtering = false })
            }
            Filters(model, ::change) { filtering = false }
        }
    }
    if (filtering && !m.wide) BottomSheet({ filtering = false }, "Filters") { Filters(model, ::change) { filtering = false } }
    if (sorting) BottomSheet({ sorting = false }, "Sort by") {
        for (s in Sort.entries) SheetRow(s.label, { sorting = false; change(query.copy(sort = s, ascending = s.ascending)) }, selected = s == query.sort)
        if (query.sort != Sort.Shuffle) {
            SheetDivider()
            for ((up, label) in listOf(true to "Lowest first", false to "Highest first")) SheetRow(label, { sorting = false; change(query.copy(ascending = up)) }, selected = up == query.ascending)
        }
    }
}

/** The title and the tools come before the first card. */
private const val HEADERS = 2

@Composable
private fun Filters(model: LibraryModel, change: (LibraryQuery) -> Unit, onClose: () -> Unit) {
    val query = model.query
    val choices = model.choices
    fun <T> List<T>.flip(x: T) = if (x in this) this - x else this + x
    Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(6.dp)) {
        if (choices == null) Text("Loading…", color = Dim)
        if (model.choicesFailed) Text("Could not load the genres and years.", color = Dim)
        if (!choices?.genres.isNullOrEmpty()) {
            Text("Genre", Modifier.semantics { heading() }, style = Type.PanelTitle)
            ChoiceChips(choices.genres.map { it to it }, query.genres) { change(query.copy(genres = query.genres.flip(it))) }
        }
        val decades = choices?.years.orEmpty().filter { it > 1800 }.map { it - it % 10 }.distinct().sortedDescending()
        if (decades.isNotEmpty()) {
            Text("Years", Modifier.padding(top = 10.dp).semantics { heading() }, style = Type.PanelTitle)
            ChoiceChips(decades.map { it to "${it}s" }, query.decades) { change(query.copy(decades = query.decades.flip(it))) }
        }
        Text("Rating", Modifier.padding(top = 10.dp).semantics { heading() }, style = Type.PanelTitle)
        ChoiceChips(listOf(0, 6, 7, 8, 9).map { it to if (it == 0) "Any" else "$it+" }, listOf(query.rating)) { change(query.copy(rating = it)) }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), Arrangement.spacedBy(12.dp, Alignment.End)) {
            if (query.filters > 0) AppButton("Clear filters", { change(query.copy(genres = emptyList(), decades = emptyList(), rating = 0)) }, kind = ButtonKind.Ghost)
            AppButton(when (val n = model.total) { null -> "Show titles"; 1 -> "Show 1 title"; else -> "Show ${NumberFormat.getIntegerInstance().format(n)} titles" }, onClose, kind = ButtonKind.Primary)
        }
    }
}

/** What the scroller's bubble says for a title: its letter, year, month or score. */
private fun markOf(item: Item, sort: Sort): String? = when (sort) {
    Sort.Name -> (item.sortName ?: item.name.replace(Regex("^(the|an?) ", RegexOption.IGNORE_CASE), "")).firstOrNull()?.uppercase()?.let { if (it[0].isLetter()) it else "#" }
    Sort.Released -> item.productionYear?.toString()
    Sort.Added -> item.dateCreated?.let { runCatching { OffsetDateTime.parse(it).format(DateTimeFormatter.ofPattern("MMM yyyy")) }.getOrNull() }
    Sort.Stars -> item.communityRating?.let { String.format(Locale.getDefault(), "%.1f", it) }
    Sort.Shuffle -> null
}

@Composable
private fun BoxScope.FastScroller(grid: LazyGridState, total: Int, mark: (Int) -> String?) {
    val density = LocalDensity.current
    var dragging by remember { mutableStateOf(false) }
    var at by remember { mutableFloatStateOf(0f) }
    var shown by remember { mutableStateOf(false) }
    val moving by remember { derivedStateOf { grid.isScrollInProgress } }
    LaunchedEffect(moving, dragging) {
        if (moving || dragging) shown = true else {
            delay(1200)
            shown = false
        }
    }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, label = "scroller")
    if (alpha == 0f && !shown) return
    val inset = pagePadding(56.dp)
    BoxWithConstraints(Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(inset).graphicsLayer { this.alpha = alpha }.semantics { hideFromAccessibility() }) {
        val track = with(density) { (maxHeight - 48.dp).toPx() }.coerceAtLeast(1f)
        val part by remember(total) { derivedStateOf { if (dragging) at else ((grid.firstVisibleItemIndex - HEADERS + 1) / (total - grid.layoutInfo.visibleItemsInfo.size + 1f)).coerceIn(0f, 1f) } }
        LaunchedEffect(dragging) { if (dragging) snapshotFlow { (at * (total - 1)).roundToInt() }.collectLatest { grid.scrollToItem(it + HEADERS - 1) } }
        val label = if (dragging) mark((at * (total - 1)).roundToInt()) else null
        Row(Modifier.offset { IntOffset(0, (part * track).roundToInt()) }, verticalAlignment = Alignment.CenterVertically) {
            if (label != null) Box(Modifier.size(if (label.length > 5) 96.dp else 56.dp, 56.dp).clip(Radius.Pill).background(Sheet), Alignment.Center) { Text(label, style = Type.PanelTitle) }
            Box(
                Modifier.size(48.dp).pointerInput(total, track) {
                    detectVerticalDragGestures({ at = part; dragging = true }, { dragging = false }, { dragging = false }) { change, by ->
                        change.consume()
                        at = (at + by / track).coerceIn(0f, 1f)
                    }
                },
                Alignment.CenterEnd,
            ) { Box(Modifier.padding(end = 6.dp).size(6.dp, 48.dp).clip(Radius.Pill).background(if (dragging) Accent else ControlLine)) }
        }
    }
}
