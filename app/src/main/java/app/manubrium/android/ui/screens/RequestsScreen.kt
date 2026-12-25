package app.manubrium.android.ui.screens

import android.os.SystemClock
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.Graph
import app.manubrium.android.core.NewSeason
import app.manubrium.android.core.NewTitle
import app.manubrium.android.core.ServerException
import app.manubrium.android.data.PluginRequests
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.RequestsRoute
import app.manubrium.android.ui.theme.*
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

/** What [query] found so far. [stuck]: the next page didn't come, or brought nothing new, so only a tap asks for more. */
private data class Listed(val query: String, val items: List<NewTitle> = emptyList(), val page: Int = 0, val pages: Int = 0, val failed: String? = null, val stuck: Boolean = false, val at: Long = SystemClock.elapsedRealtime()) {
    val old get() = SystemClock.elapsedRealtime() - at > 10 * 60_000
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
            from.copy(items = items, page = from.page + 1, pages = r.totalPages, stuck = items.size == from.items.size)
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
                        if (now.page < now.pages && !old) item("more", whole) {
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

    BottomSheet(onClose, scroll = false) {
        Body(rememberScrollState()) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(16.dp)) {
                ServerImage(PluginRequests.poster(title.poster), Modifier.width(96.dp).aspectRatio(2 / 3f).clip(Radius.Thumb))
                Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                    Text(title.name, Modifier.semantics { heading() }, style = Type.Heading)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        Text(listOfNotNull(kind(title), title.year).joinToString(" · "), color = Muted, style = Type.Meta)
                        label(title.state)?.let { Chip(it, tone(title.state)) }
                    }
                }
            }
            Text(title.overview?.ifBlank { null } ?: "No description.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Muted, style = Type.Body, maxLines = 8, overflow = TextOverflow.Ellipsis)
            val list = seasons
            when {
                !tv || title.state == "blocked" -> {}
                failed != null -> Problem(failed!!) { attempt++ }
                list == null -> Text("Loading seasons…", Modifier.padding(horizontal = 20.dp, vertical = 16.dp), Dim, style = Type.Meta)
                list.isEmpty() -> Text("No seasons are out yet.", Modifier.padding(horizontal = 20.dp, vertical = 16.dp), Dim, style = Type.Meta)
                else -> {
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
