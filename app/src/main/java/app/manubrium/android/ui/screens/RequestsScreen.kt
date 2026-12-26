package app.manubrium.android.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.R
import app.manubrium.android.core.Graph
import app.manubrium.android.core.NewAbout
import app.manubrium.android.core.NewDate
import app.manubrium.android.core.NewRatings
import app.manubrium.android.core.NewSeason
import app.manubrium.android.core.NewTitle
import app.manubrium.android.core.ServerException
import app.manubrium.android.data.PluginRequests
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.RequestsRoute
import app.manubrium.android.ui.theme.*
import coil3.compose.AsyncImage
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun label(state: String) = when (state) {
    "requested" -> "Requested"
    "processing" -> "On its way"
    "partial" -> "Partly here"
    "available" -> "In your library"
    "blocked" -> "Not available"
    else -> null
}

private fun tone(state: String) = when (state) {
    "available" -> ChipKind.Good
    "partial" -> ChipKind.Soft
    "blocked" -> ChipKind.Outline
    else -> ChipKind.Warn
}

private fun kind(title: NewTitle) = if (title.type == "tv") "Show" else "Movie"

private fun why(e: Exception) = (e as? ServerException)?.message ?: "Could not reach your server."

/** What [query] found so far. [dry]: pages in a row that brought nothing new. [stuck]: the next page didn't come, so only a tap asks for more. */
private data class Listed(val query: String, val items: List<NewTitle> = emptyList(), val page: Int = 0, val pages: Int = 0, val failed: String? = null, val dry: Int = 0, val stuck: Boolean = false, val at: Long = SystemClock.elapsedRealtime()) {
    val old get() = SystemClock.elapsedRealtime() - at > 10 * 60_000

    /** The server takes pages up to 500. Five in a row with nothing new count as the end. */
    val more get() = page < minOf(pages, 500) && dry < 5
}

@Composable
fun RequestsScreen(graph: Graph, startWith: String) {
    val m = LocalMetrics.current
    val focusManager = LocalFocusManager.current
    val can by graph.requests.allowed.collectAsStateWithLifecycle()
    var term by rememberSaveable { mutableStateOf(startWith.take(100)) }
    val wanted = term.trim().takeIf { it.length >= 2 }.orEmpty()
    // coming back to the tab finds it as it was, for a while
    var visited by rememberSaveable { mutableStateOf(false) }
    var listed by remember { mutableStateOf(if (visited) graph.cache.peek<Listed>("requests")?.takeIf { it.query == wanted && !it.old } else null) }
    var attempt by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<NewTitle?>(null) }
    val grid = rememberLazyGridState()
    var pulled by remember { mutableStateOf(false) }

    fun show(now: Listed) {
        listed = now
        if (now.failed == null) graph.cache.put("requests", now)
    }

    suspend fun more(from: Listed) {
        val next = try {
            val r = graph.requests.titles(from.query, from.page + 1)
            // pages shift while they are read, which brings repeats
            val items = (from.items + r.results).distinctBy { it.key }
            from.copy(items = items, page = from.page + 1, pages = r.totalPages, dry = if (items.size > from.items.size) 0 else from.dry + 1, stuck = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (from.page > 0) graph.notice(why(e))
            if (from.page > 0) from.copy(stuck = true) else from.copy(failed = why(e))
        }
        // something may have been asked for while the next page was on its way
        val states = listed?.takeIf { it.query == from.query && from.page > 0 }?.items.orEmpty().associate { it.key to it.state }
        show(next.copy(items = next.items.map { it.copy(state = states[it.key] ?: it.state) }))
    }

    LaunchedEffect(wanted, attempt) {
        visited = true
        if (!pulled && listed?.query == wanted && listed?.failed == null) return@LaunchedEffect
        if (!pulled && wanted.isNotEmpty() && attempt == 0) delay(350)
        try {
            more(Listed(wanted))
        } finally {
            pulled = false
        }
        grid.requestScrollToItem(0)
    }

    LaunchedEffect(Unit) { graph.navigator.reselected.collect { if (it is RequestsRoute) grid.animateScrollToItem(0) } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = columnsFor(maxWidth - m.side * 2, gridMin(), m.gapX)
        val now = listed
        val old = now != null && now.query != wanted
        val top = pagePadding()
        Column {
            Column(Modifier.padding(horizontal = m.side).padding(top = top.calculateTopPadding(), bottom = 12.dp), Arrangement.spacedBy(12.dp)) {
                ScreenTitle("Add ${can.what}", onBack = if (startWith.isEmpty()) null else ({ graph.navigator.back() }))
                Field(
                    term, { term = it.take(100) }, "Search for ${can.what} to add…", Modifier.widthIn(max = 720.dp).heightIn(min = 56.dp),
                    KeyboardOptions(imeAction = ImeAction.Search), RoundedCornerShape(18.dp), leading = { Icon(Icons.Search, null) },
                    trailing = if (term.isEmpty()) null else ({ IconBtn(Icons.Close, "Clear", { term = "" }, tint = Muted) }),
                ) { focusManager.clearFocus() }
            }
            Pullable(!m.tv, pulled, { pulled = true; attempt++ }, Modifier.weight(1f)) { LazyVerticalGrid(
                GridCells.Fixed(columns), Modifier.fillMaxSize().alpha(if (old) 0.6f else 1f), grid,
                PaddingValues(start = m.side, end = m.side, top = 8.dp, bottom = top.calculateBottomPadding()), verticalArrangement = Arrangement.spacedBy(m.gapY), horizontalArrangement = Arrangement.spacedBy(m.gapX),
            ) {
                val whole: androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
                when {
                    now == null -> items(18) { Waiting { CardSkeleton() } }
                    now.failed != null -> item(span = whole) { Problem(now.failed) { listed = null; attempt++ } }
                    now.items.isEmpty() -> item(span = whole) { Empty(if (now.query.isEmpty()) "Nothing to show right now. Try searching." else "No results for “${now.query}”.") }
                    else -> {
                        item("head", whole) { RowTitle(if (now.query.isEmpty()) "Popular right now" else "Results") }
                        itemsIndexed(now.items, { _, t -> t.key }, contentType = { _, _ -> "card" }) { i, t ->
                            NewCard(t, if (i == 0) Modifier.firstFocus() else Modifier) { open = t }
                        }
                        if (now.more && !old) item("more", whole) {
                            var loading by remember(now) { mutableStateOf(!now.stuck) }
                            LaunchedEffect(now, loading) {
                                if (loading) more(now)
                                loading = false
                            }
                            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), Alignment.Center) {
                                AppButton(if (loading) "Loading…" else "Show more", { loading = true }, small = true, enabled = !loading)
                            }
                        }
                    }
                }
            } }
        }
    }
    open?.let { title ->
        AskSheet(graph, title, { open = null }) { state ->
            listed?.let { l -> show(l.copy(items = l.items.map { if (it.key == title.key) it.copy(state = state) else it })) }
        }
    }
}

/** A remote can't pull, but moving with it would make the spinner peek out. */
@Composable
private fun Pullable(on: Boolean, pulled: Boolean, onPull: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) =
    if (on) PullToRefreshBox(pulled, onPull, modifier) { content() } else Box(modifier) { content() }

@Composable
private fun NewCard(title: NewTitle, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val under = listOfNotNull(kind(title), title.year).joinToString(" · ")
    val state = label(title.state)
    Column(
        modifier.pressScale(source, 0.98f, 1.05f).combinedClickable(source, null, onClickLabel = "Open", role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(title.name, kind(title), title.year, state).joinToString(", ") },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(2 / 3f).focusRing(source, Radius.Poster).clip(Radius.Poster).hairline(Radius.Poster)) {
            ServerImage(PluginRequests.poster(title.poster), Modifier.fillMaxSize(), title.name)
            if (state != null) Text(
                state, Modifier.padding(6.dp).clip(Radius.Pill).background(Color(0xD108090E)).padding(horizontal = 7.dp, vertical = 3.dp).clearAndSetSemantics {},
                Color.White, style = Type.Chip, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Column(Modifier.padding(top = 8.dp).clearAndSetSemantics {}) {
            Text(title.name, style = Type.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(under, color = Dim, style = Type.CardSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private suspend fun <T> quietly(get: suspend () -> T): T? = try {
    get()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

private fun length(a: NewAbout): String? = a.minutes?.let { m -> listOfNotNull((m / 60).takeIf { it > 0 }?.let { "${it}h" }, (m % 60).takeIf { it > 0 }?.let { "${it}m" }).joinToString(" ") }
    ?: a.seasons?.let { if (it == 1) "1 season" else "$it seasons" }

private fun day(d: NewDate): String? {
    val date = runCatching { LocalDate.parse(d.day) }.getOrNull() ?: return null
    val what = when (d.kind) {
        "theaters" -> "In theaters "
        "digital" -> "Digital release "
        "disc" -> "Disc release "
        "first" -> "First aired "
        "next" -> "Next episode "
        else -> ""
    }
    return what + DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).format(date)
}

/** The title's wide picture with its poster and name over the lower edge. Its blurred poster until that is there, or when there is none. */
@Composable
private fun Banner(title: NewTitle, about: NewAbout?) {
    val m = LocalMetrics.current
    val height = if (m.tv || m.short) 110.dp else 170.dp
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(height).clipToBounds()) {
            ServerImage(PluginRequests.poster(title.poster), Modifier.fillMaxSize().blur(24.dp))
            PluginRequests.backdrop(about?.backdrop)?.let { AsyncImage(it.url, null, Modifier.fillMaxSize(), alignment = BiasAlignment(0f, -0.5f), contentScale = ContentScale.Crop) }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Sheet.copy(alpha = 0f), 1f to Sheet)))
        }
        if (!m.tv) Box(Modifier.align(Alignment.TopCenter).padding(top = 10.dp).size(32.dp, 4.dp).clip(Radius.Pill).background(Color(0x99FFFFFF)))
        Row(Modifier.padding(horizontal = 20.dp).padding(top = height - 72.dp), Arrangement.spacedBy(16.dp), Alignment.Bottom) {
            ServerImage(PluginRequests.poster(title.poster), Modifier.width(96.dp).aspectRatio(2 / 3f).clip(Radius.Thumb).hairline(Radius.Thumb))
            Column(Modifier.weight(1f).padding(bottom = 4.dp), Arrangement.spacedBy(6.dp)) {
                Text(title.name, Modifier.semantics { heading() }, style = Type.Heading)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(listOfNotNull(kind(title), title.year).joinToString(" · "), color = Muted, style = Type.Meta)
                    label(title.state)?.let { Chip(it, tone(title.state)) }
                }
            }
        }
    }
}

/** Keeps its height until [ratings] are in, so nothing jumps. */
@Composable
private fun Scores(about: NewAbout?, ratings: NewRatings?) {
    val list = if (ratings == null) emptyList() else listOfNotNull(
        ratings.critics?.let { Triple(if (ratings.criticsFresh) R.drawable.ic_critics else R.drawable.ic_critics_bad, "Rotten Tomatoes critics", "$it%") },
        ratings.audience?.let { Triple(if (ratings.audienceFresh) R.drawable.ic_audience else R.drawable.ic_audience_bad, "Rotten Tomatoes audience", "$it%") },
        ratings.imdb?.let { Triple(R.drawable.ic_imdb, "IMDb", "%.1f".format(Locale.US, it)) },
        about?.tmdb?.let { Triple(R.drawable.ic_tmdb, "TMDB", "$it%") },
    )
    if (ratings != null && list.isEmpty()) return
    FlowRow(Modifier.padding(horizontal = 20.dp).padding(top = 14.dp).heightIn(min = 20.dp), Arrangement.spacedBy(14.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        for ((icon, name, text) in list) Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Image(painterResource(icon), name)
            Text(text, style = Type.Meta.copy(fontWeight = FontWeight.SemiBold))
        }
    }
}

/** What a title is, and the button that asks for it. [onState]: how far along it is now. */
@Composable
private fun AskSheet(graph: Graph, title: NewTitle, onClose: () -> Unit, onState: (String) -> Unit) {
    val tv = title.type == "tv"
    var seasons by remember { mutableStateOf<List<NewSeason>?>(null) }
    var picked by remember { mutableStateOf(emptySet<Int>()) }
    var failed by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val here = remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { here.value = false } }

    LaunchedEffect(attempt) {
        if (!tv || title.state == "blocked") return@LaunchedEffect
        failed = null
        try {
            val list = graph.requests.seasons(title.id)
            seasons = list
            picked = list.filter { it.state == "none" }.map { it.number }.takeIf { it.size == 1 }.orEmpty().toSet()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = why(e)
        }
    }
    val free = seasons.orEmpty().filter { it.state == "none" }.map { it.number }

    fun send() {
        busy = true
        error = ""
        // goes on when the sheet is closed; the answer is shown at the bottom of the screen
        graph.scope.launch {
            try {
                val approved = graph.requests.ask(title, picked.toList())
                graph.notice(if (approved) "${title.name} is on its way." else "${title.name} was requested. It's waiting for approval.")
                onState(if (title.state == "partial" || title.state == "available") title.state else if (approved) "processing" else "requested")
                if (here.value) onClose()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val already = (e as? ServerException)?.status == 409
                if (already && title.state == "none") onState("requested")
                if (already || !here.value) graph.notice(why(e))
                if (already && here.value) onClose()
                error = why(e)
                busy = false
            }
        }
    }

    // extras: without them (an older plugin, Seerr being slow) the rest works as it is
    val about by produceState<NewAbout?>(null) { value = quietly { graph.requests.about(title) } }
    val ratings by produceState<NewRatings?>(null) { value = quietly { graph.requests.ratings(title) } ?: NewRatings() }

    BottomSheet(onClose, scroll = false, handle = false) {
        Body(rememberScrollState()) {
            Banner(title, about)
            Scores(about, ratings)
            val chips = listOfNotNull(about?.rated, about?.let(::length)) + about?.genres.orEmpty()
            if (chips.isNotEmpty()) FlowRow(Modifier.padding(horizontal = 20.dp).padding(top = 12.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) { chips.forEach { Chip(it) } }
            Text(title.overview?.ifBlank { null } ?: "No description.", Modifier.padding(horizontal = 20.dp).padding(top = 12.dp), Muted, style = Type.Body, maxLines = 8, overflow = TextOverflow.Ellipsis)
            val facts = listOfNotNull(about?.status) + about?.dates.orEmpty().mapNotNull(::day)
            if (facts.isNotEmpty()) Text(facts.joinToString(" · "), Modifier.padding(horizontal = 20.dp).padding(top = 10.dp), Dim, style = Type.Meta)
            val list = seasons
            when {
                !tv || title.state == "blocked" -> {}
                failed != null -> Problem(failed!!) { attempt++ }
                list == null -> Text("Loading seasons…", Modifier.padding(horizontal = 20.dp, vertical = 16.dp), Dim, style = Type.Meta)
                list.isEmpty() -> Text("No seasons are out yet.", Modifier.padding(horizontal = 20.dp, vertical = 16.dp), Dim, style = Type.Meta)
                else -> {
                    Text("Seasons", Modifier.padding(horizontal = 20.dp).padding(top = 16.dp, bottom = 2.dp).semantics { heading() }, style = Type.PanelTitle)
                    if (free.size > 1) CheckRow(
                        "All seasons", null, if (picked.isEmpty()) ToggleableState.Off else if (picked.size == free.size) ToggleableState.On else ToggleableState.Indeterminate,
                        !busy, Modifier.firstFocus(),
                    ) { picked = if (picked.size == free.size) emptySet() else free.toSet() }
                    for (s in list) CheckRow(
                        s.name, label(s.state) ?: if (s.episodes == 1) "1 episode" else "${s.episodes} episodes", ToggleableState(s.number in picked), !busy && s.state == "none",
                    ) { picked = if (s.number in picked) picked - s.number else picked + s.number }
                }
            }
        }
        ErrorLine(error, Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        val possible = if (tv) title.state != "blocked" && free.isNotEmpty() else title.state == "none"
        if (possible) Footer(
            if (busy) "Requesting…" else if (picked.size > 1) "Request ${picked.size} seasons" else "Request", !busy && (!tv || picked.isNotEmpty()),
            if (tv) Modifier else Modifier.firstFocus(),
        ) { send() }
    }
}
