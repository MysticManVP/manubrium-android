package app.manubrium.android.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.RequestsRoute
import app.manubrium.android.ui.nav.SearchRoute
import app.manubrium.android.ui.theme.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** What was searched for before, on this device only and per account. */
internal class RecentSearches(context: Context, account: String) {
    private val prefs = context.getSharedPreferences("searches", Context.MODE_PRIVATE)
    private val key = account
    var list by mutableStateOf(prefs.getString(key, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty())
        private set

    fun add(term: String) {
        val clean = term.trim().replace('\n', ' ')
        if (clean.length >= 2) save(listOf(clean) + list.filter { !it.equals(clean, ignoreCase = true) })
    }

    fun remove(term: String) = save(list - term)
    fun clear() = save(emptyList())

    private fun save(new: List<String>) {
        list = new.take(12)
        prefs.edit { putString(key, list.joinToString("\n")) }
    }
}

private class Found(val term: String, val items: List<Item>?)

@Composable
fun SearchScreen(graph: Graph) {
    val m = LocalMetrics.current
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val recent = remember { RecentSearches(context, graph.api.account?.key.orEmpty()) }
    var term by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf(graph.cache.peek<Found>("search")?.takeIf { it.term == term.trim() }) }
    var attempt by remember { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val can by graph.requests.allowed.collectAsStateWithLifecycle()
    var visited by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!visited) runCatching { focus.requestFocus() }
        visited = true
        graph.navigator.reselected.collect {
            if (it != SearchRoute) return@collect
            list.scrollToItem(0)
            runCatching { focus.requestFocus() }
        }
    }
    LaunchedEffect(Unit) { graph.refreshes().collect { attempt++ } }
    LaunchedEffect(term, attempt) {
        val wanted = term.trim()
        if (wanted.length < 2) {
            found = null
            return@LaunchedEffect
        }
        if (found?.term == wanted && found?.items != null && attempt == 0) return@LaunchedEffect
        delay(220)
        found = try {
            Found(wanted, graph.api.search(wanted).items).also { graph.cache.put("search", it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Found(wanted, null)
        }
    }
    val speak = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { term = it; recent.add(it) }
    }
    val voice = remember { Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM) }

    // remembered once it led somewhere
    LaunchedEffect(found) {
        val now = found ?: return@LaunchedEffect
        if (now.items.isNullOrEmpty()) return@LaunchedEffect
        delay(2500)
        recent.add(now.term)
    }

    Column(Modifier.fillMaxSize().padding(top = pagePadding().calculateTopPadding())) {
        Field(
            term, { term = it }, "Search movies, shows, episodes…", Modifier.padding(horizontal = m.side).widthIn(max = 720.dp).heightIn(min = 56.dp).focusRequester(focus),
            KeyboardOptions(imeAction = ImeAction.Search), RoundedCornerShape(18.dp), leading = { Icon(Icons.Search, null) },
            trailing = {
                if (term.isNotEmpty()) IconBtn(Icons.Close, "Clear", { term = ""; runCatching { focus.requestFocus() } }, tint = Muted)
                else IconBtn(Icons.Mic, "Search by voice", { runCatching { speak.launch(voice) }.onFailure { graph.notice("Voice search isn't available on this device.") } }, tint = Muted)
            },
        ) {
            recent.add(term)
            focusManager.clearFocus()
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val columns = columnsFor(maxWidth - m.side * 2, gridMin(), m.gapX)
            val thumbColumns = columnsFor(maxWidth - m.side * 2, gridMin(thumbs = true), m.gapX)
            val now = found
            LazyColumn(Modifier.fillMaxSize().alpha(if (now != null && now.term != term.trim()) 0.6f else 1f), list, contentPadding = pagePadding(20.dp).let { p -> androidx.compose.foundation.layout.PaddingValues(top = 20.dp, bottom = p.calculateBottomPadding()) }) {
                val items = now?.items
                when {
                    now == null -> if (term.trim().length < 2 && recent.list.isNotEmpty()) {
                        item("recent") {
                            Row(Modifier.padding(start = m.side, end = m.side - 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                RowTitle("Recent searches", Modifier.weight(1f))
                                AppButton("Clear all", { recent.clear() }, kind = ButtonKind.Ghost, small = true)
                            }
                        }
                        items(recent.list, { "r:$it" }) { old ->
                            Row(Modifier.animateItem().padding(horizontal = m.side - 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                SheetRow(old, { term = old; focusManager.clearFocus() }, Modifier.weight(1f), icon = Icons.Clock)
                                IconBtn(Icons.Close, "Remove $old", { recent.remove(old) }, tint = Dim)
                            }
                        }
                    }
                    items == null -> item("failed") { Problem { attempt++ } }
                    items.isEmpty() -> item("none") { Empty("No results for “${now.term}”.") }
                    else -> for ((title, type) in listOf("Movies" to "Movie", "Shows" to "Series", "Collections" to "BoxSet", "Episodes" to "Episode")) {
                        val some = items.filter { it.type == type }
                        val thumbs = type == "Episode"
                        if (some.isEmpty()) continue
                        if (m.compact && !thumbs) item(title) { MediaRow(graph, title, some, "search:$type", RowGap) } else {
                            item(title) { RowTitle(title, Modifier.padding(horizontal = m.side).padding(bottom = 12.dp)) }
                            gridOf(graph, some, if (thumbs) thumbColumns else columns, m, "search:$type", thumbs)
                        }
                    }
                }
                if (can.any && now?.items != null) item("ask") {
                    Box(Modifier.fillMaxWidth().padding(horizontal = m.side, vertical = 8.dp), Alignment.Center) {
                        AppButton("Not here? Ask for it", { graph.navigator.to(RequestsRoute(now.term)) }, icon = Icons.Plus, small = true)
                    }
                }
            }
        }
    }
}
