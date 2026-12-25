package app.manubrium.android.ui.screens

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.Graph
import app.manubrium.android.core.ImageType
import app.manubrium.android.core.Item
import app.manubrium.android.core.quietly
import app.manubrium.android.core.runtime
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.AppSheet
import app.manubrium.android.ui.nav.DownloadsRoute
import app.manubrium.android.ui.nav.HomeRoute
import app.manubrium.android.ui.nav.play
import app.manubrium.android.ui.theme.*
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.absoluteValue

private const val HALF_HOUR = 30 * 60_000L
private const val DWELL_MS = 9000

/** The libraries this app can show. Music, books, live TV and playlists have no page here. */
internal fun browsable(view: Item) = view.collectionType in listOf(null, "movies", "tvshows", "boxsets", "homevideos", "musicvideos")

internal suspend fun Graph.views(): List<Item> = api.views().items.filter(::browsable)

@Composable
fun HomeScreen(graph: Graph) {
    val m = LocalMetrics.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val views = cached(graph, "views", live = false) { graph.views() }
    val resume = cached(graph, "home:resume") { graph.api.resume().items }
    val nextUp = cached(graph, "home:nextup") { graph.api.nextUp().items }
    // the same banner for a while, so coming back to Home feels like the same place
    val hero = cached(graph, "home:hero", HALF_HOUR, live = false) {
        graph.api.items(mapOf("recursive" to true, "includeItemTypes" to "Movie,Series", "sortBy" to "Random", "limit" to 8, "imageTypes" to "Backdrop", "enableImageTypes" to "Backdrop,Logo,Primary"))
            .items.also { graph.cache.put("hero:index", 0) }
    }
    val latest = cached(graph, "home:latest", enabled = views.value != null, live = false) {
        val known = graph.cache.peek<Map<String, List<Item>>>("home:latest").orEmpty()
        coroutineScope {
            views.value.orEmpty().filter { it.collectionType in listOf("movies", "tvshows", "homevideos", "musicvideos") }
                .map { v -> async { v.id to (quietly { graph.api.latest(v.id) } ?: known[v.id].orEmpty()) } }.awaitAll().toMap()
        }
    }
    val listIds by graph.watchlist.ids.collectAsStateWithLifecycle()
    val listed = remember { Loaded<List<Item>>(graph.cache.peek("home:watchlist")) }
    LaunchedEffect(listIds) {
        val order = listIds.take(60)
        if (order.isEmpty()) listed.value = emptyList()
        else quietly { graph.api.items(mapOf("ids" to order)).items }?.let { found ->
            val items = order.mapNotNull { id -> found.find { it.id == id } }
            graph.cache.put("home:watchlist", items)
            listed.value = items
        }
    }
    LaunchedEffect(Unit) { quietly { graph.watchlist.load() } }

    val hidden by hiddenFromResume.collectAsStateWithLifecycle()
    // once the server no longer lists a title, it can come back when it is watched again
    LaunchedEffect(resume.value) { resume.value?.let { now -> hiddenFromResume.update { ids -> ids.filterTo(HashSet()) { id -> now.any { it.id == id } } } } }

    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(pulled, resume.loading, nextUp.loading, latest.loading) { if (pulled && !resume.loading && !nextUp.loading && !latest.loading) pulled = false }
    LaunchedEffect(Unit) { graph.navigator.reselected.collect { if (it == HomeRoute) list.animateScrollToItem(0) } }
    fun retry() {
        views.retry()
        resume.retry()
        nextUp.retry()
        latest.retry()
    }

    if (views.value == null && views.error != null) {
        val ready = graph.downloads.list.collectAsStateWithLifecycle().value.count { it.status == DownloadStatus.Done }
        Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
            Problem { retry(); hero.retry() }
            if (ready > 0) AppButton("Watch your downloads ($ready)", { graph.navigator.tab(DownloadsRoute) }, kind = ButtonKind.Primary)
        }
        if (m.compact) HomeBar(graph) { 1f }
        return
    }

    val slides = hero.value.orEmpty()
    val heroGone = hero.value != null && slides.isEmpty() || hero.value == null && hero.error != null
    val heroShows by remember { derivedStateOf { list.firstVisibleItemIndex == 0 } }
    PullToRefreshBox(pulled, { pulled = true; retry() }, Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = pagePadding().calculateBottomPadding())) {
            item("hero") {
                if (heroGone) Box(Modifier.statusBarsPadding().height(if (m.compact) 72.dp else 24.dp))
                else Hero(graph, slides, heroShows)
            }
            val resumed = resume.value?.filter { it.id !in hidden }
            // both or neither, so the rows below don't jump
            val known = (resumed != null || resume.error != null) && (nextUp.value != null || nextUp.error != null)
            if (known) {
                if (!resumed.isNullOrEmpty()) item("resume") { MediaRow(graph, "Continue watching", resumed, "resume", RowGap.animateItem(), thumbs = true, continueWatching = true) }
                if (!nextUp.value.isNullOrEmpty()) item("nextup") { MediaRow(graph, "Next up", nextUp.value.orEmpty(), "nextup", RowGap.animateItem(), thumbs = true) }
            } else {
                item("resume-wait") { Waiting { RowSkeleton(RowGap, thumbs = true) } }
                item("nextup-wait") { Waiting { RowSkeleton(RowGap, thumbs = true) } }
            }
            if (!listed.value.isNullOrEmpty()) item("watchlist") { MediaRow(graph, "Watchlist", listed.value.orEmpty(), "watchlist", RowGap.animateItem()) }
            val shown = views.value
            if (shown == null || latest.value == null && latest.error == null) items(shown?.size ?: 2, { "latest-wait$it" }) { Waiting { RowSkeleton(RowGap) } }
            else items(shown.filter { !latest.value?.get(it.id).isNullOrEmpty() }, { "latest:" + it.id }) { v ->
                MediaRow(graph, "Recently added in ${v.name}", latest.value?.get(v.id).orEmpty(), "latest:${v.id}", RowGap)
            }
        }
    }
    if (m.compact) {
        val solid by remember { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / 300f).coerceAtMost(1f) } }
        HomeBar(graph) { solid }
    }
}

internal val RowGap = Modifier.padding(bottom = 24.dp)

/** Name, Watch together and accounts, over the banner on phones. Wider windows have these in the rail. */
@Composable
private fun HomeBar(graph: Graph, solid: () -> Float) {
    val together by graph.together.state.collectAsStateWithLifecycle()
    val account by graph.accounts.active.collectAsStateWithLifecycle()
    val group = together.group != null
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(140.dp).graphicsLayer { alpha = 1 - solid() }.background(Brush.verticalGradient(listOf(Bg.copy(alpha = 0.7f), Color.Transparent))))
        Row(Modifier.fillMaxWidth().drawBehind { drawRect(Bg, alpha = 0.94f * solid()) }.statusBarsPadding().padding(start = 16.dp, end = 8.dp).height(56.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            BrandMark(Modifier.size(28.dp))
            Text("Manubrium", Modifier.weight(1f), style = Type.Heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconBtn(Icons.Users, if (group) "Watch together, in a group" else "Watch together", { graph.navigator.open(AppSheet.Together) }, tint = if (group) Accent else TextMain)
            Box(Modifier.size(48.dp).tap(Radius.Pill, press = 0.92f) { graph.navigator.open(AppSheet.Accounts) }.semantics { contentDescription = "Accounts and settings" }, Alignment.Center) {
                Avatar(graph, account, 32.dp, Modifier.clearAndSetSemantics {})
            }
        }
    }
}

// ---------- banner ----------

@Composable
private fun Hero(graph: Graph, items: List<Item>, onScreen: Boolean) {
    val m = LocalMetrics.current
    val h = m.window.height
    val height = when {
        m.tv -> 400.dp
        m.short -> (h - 48.dp).coerceAtLeast(260.dp)
        m.compact -> (h * 0.62f).coerceIn(420.dp, 560.dp)
        m.kind == WindowKind.Medium -> h * 0.56f
        else -> (h * 0.72f).coerceAtMost(760.dp)
    }
    if (items.isEmpty()) return Box(Modifier.fillMaxWidth().height(height).background(Brush.verticalGradient(listOf(EmptyB, Bg))))

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    val n = items.size
    // many times round, so it can be swiped without an end either way
    val pager = rememberPagerState(if (n > 1) n * 500 + (graph.cache.peek<Int>("hero:index") ?: 0) % n else 0) { if (n > 1) n * 1000 else 1 }
    var stopped by remember { mutableStateOf(graph.cache.peek<Boolean>("hero:stopped") ?: reduced) }
    var fading by remember { mutableStateOf(false) }
    val filled = remember { mutableFloatStateOf(0f) }
    val touched by pager.interactionSource.collectIsDraggedAsState()
    val awake = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    val playing by remember { graph.playback.state.map { it.active }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    val spoken = remember { (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager).isTouchExplorationEnabled }
    val running by rememberUpdatedState(n > 1 && !stopped && !touched && onScreen && awake && !playing && !spoken)

    /** Changes slide once its picture is here, so it never fades in half loaded. */
    suspend fun goTo(page: Int) {
        graph.api.image(items[page % n], ImageType.Backdrop, backdropWidth(m))?.let {
            withTimeoutOrNull(4000) { SingletonImageLoader.get(context).execute(ImageRequest.Builder(context).data(it.url).build()) }
        }
        if (reduced) return pager.scrollToPage(page)
        fading = true
        try {
            pager.animateScrollToPage(page, animationSpec = tween(1200, easing = Ease))
        } finally {
            fading = false
        }
    }
    LaunchedEffect(pager.settledPage) {
        graph.cache.put("hero:index", pager.settledPage % n)
        filled.floatValue = 0f
        // counted rather than animated: it must also run with animations turned off
        while (filled.floatValue < 1f) {
            delay(50)
            if (running) filled.floatValue += 50f / DWELL_MS
        }
        scope.launch { goTo(pager.settledPage + 1) }
    }

    Box(Modifier.fillMaxWidth().heightIn(min = height).clipToBounds()) {
        HorizontalPager(pager, Modifier.fillMaxWidth().height(height), beyondViewportPageCount = if (n > 1) 1 else 0) { page ->
            val item = items[page % n]
            fun away() = (pager.currentPage - page) + pager.currentPageOffsetFraction
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    if (fading) {
                        translationX = away() * size.width
                        alpha = (1 - away().absoluteValue).coerceIn(0f, 1f)
                    }
                }.clipToBounds(),
            ) {
                ServerImage(graph.api.image(item, ImageType.Backdrop, backdropWidth(m)), Modifier.fillMaxSize().graphicsLayer { if (!fading) translationX = away() * size.width * 0.2f })
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 0.75f to Bg.copy(alpha = 0.75f), 1f to Bg)))
                if (!m.compact) Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Bg.copy(alpha = 0.92f), 0.38f to Bg.copy(alpha = 0.55f), 0.7f to Color.Transparent)))
                HeroText(graph, item, page == pager.settledPage, Modifier.align(if (m.compact) Alignment.BottomCenter else Alignment.BottomStart))
            }
        }
        if (n > 1) Row(Modifier.align(if (m.compact) Alignment.BottomCenter else Alignment.BottomEnd).padding(horizontal = m.side, vertical = if (m.compact) 0.dp else 24.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(if (stopped) Icons.Play else Icons.Pause, if (stopped) "Play slideshow" else "Pause slideshow", {
                stopped = !stopped
                graph.cache.put("hero:stopped", stopped)
            }, box = 24.dp, tint = Muted)
            Row(Modifier.clearAndSetSemantics {}, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                for (i in items.indices) {
                    val on = i == pager.currentPage % n
                    Box(Modifier.size(if (on) 34.dp else 8.dp, 8.dp).clip(Radius.Pill).background(Color.White.copy(alpha = 0.3f)).drawBehind {
                        if (on) drawRect(Color.White, size = size.copy(width = size.width * if (stopped) 1f else filled.floatValue.coerceIn(0f, 1f)))
                    })
                }
            }
        }
    }
}

internal fun backdropWidth(m: Metrics) = if (m.compact) 1280 else 1920

@Composable
private fun HeroText(graph: Graph, item: Item, current: Boolean, modifier: Modifier) {
    val m = LocalMetrics.current
    val side = if (m.compact) Alignment.CenterHorizontally else Alignment.Start
    Column(
        modifier.padding(horizontal = m.side).padding(bottom = if (m.compact) 56.dp else 32.dp).widthIn(max = 560.dp).then(if (m.compact) Modifier.fillMaxWidth() else Modifier),
        Arrangement.spacedBy(14.dp), side,
    ) {
        LogoOrTitle(graph, item, if (m.wide && !m.short) 340 else 260, if (m.wide && !m.short) 130 else 96, if (m.compact) TextAlign.Center else TextAlign.Start)
        MetaLine(item, center = m.compact) {
            for (g in item.genres.take(2)) Text(g, color = Muted, style = Type.Meta)
        }
        if (!m.compact && !m.short && !item.overview.isNullOrBlank()) Text(item.overview, color = Muted, style = Type.Body, maxLines = 3, overflow = TextOverflow.Ellipsis)
        val play = { if (item.type == "Series") graph.openItem(item) else { graph.play(item); Unit } }
        val buttons: @Composable (Modifier) -> Unit = { each ->
            AppButton("Play", play, if (current) each.firstFocus() else each, ButtonKind.Primary, Icons.Play)
            AppButton("More info", { graph.openItem(item) }, each, icon = Icons.Info)
        }
        if (!m.compact) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons(Modifier) }
        else if (LocalDensity.current.fontScale >= 1.3f) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
        else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons(Modifier.weight(1f)) }
    }
}

/** The title as its own artwork, or in words. */
@Composable
internal fun LogoOrTitle(graph: Graph, item: Item, width: Int, height: Int, align: TextAlign, large: Boolean = false) {
    val logo = graph.api.image(item, ImageType.Logo, 700)
    var broken by remember(logo?.url) { mutableStateOf(false) }
    if (logo != null && !broken) {
        coil3.compose.AsyncImage(
            logo.url, item.name, Modifier.widthIn(max = width.dp).heightIn(min = 40.dp, max = height.dp).semantics { heading() },
            alignment = if (align == TextAlign.Center) Alignment.BottomCenter else Alignment.BottomStart, contentScale = ContentScale.Fit, onError = { broken = true },
        )
    } else Text(item.name, Modifier.semantics { heading() }, style = if (LocalMetrics.current.wide) Type.DisplayLarge else if (large) Type.Screen else Type.Display, textAlign = align, maxLines = 3, overflow = TextOverflow.Ellipsis)
}

/** Year, rating, length, stars, and whatever [more] adds. */
@Composable
internal fun MetaLine(item: Item, center: Boolean = false, more: @Composable () -> Unit = {}) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, if (center) Alignment.CenterHorizontally else Alignment.Start), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        item.productionYear?.let { Text("$it", color = TextMain, style = Type.Meta) }
        item.officialRating?.takeIf { it.isNotBlank() }?.let { Chip(it) }
        if (item.type != "Series") runtime(item.runTimeTicks).takeIf { it.isNotEmpty() }?.let { Text(it, color = TextMain, style = Type.Meta) }
        item.communityRating?.takeIf { it > 0 }?.let { stars ->
            val text = String.format(Locale.getDefault(), "%.1f", stars)
            Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "Rated $text" }, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                Icon(Icons.Star, null, Modifier.size(14.dp), Rating)
                Text(text, style = Type.Meta)
            }
        }
        more()
    }
}
