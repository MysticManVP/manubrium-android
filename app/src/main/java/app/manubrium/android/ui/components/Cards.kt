package app.manubrium.android.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.Person
import app.manubrium.android.core.progressOf
import app.manubrium.android.ui.LocalScreenScope
import app.manubrium.android.ui.LocalSharedScope
import app.manubrium.android.ui.nav.play
import app.manubrium.android.ui.theme.*
import kotlinx.coroutines.delay

/** Lets the poster fly between a card and the page of its title. [rowKey] tells apart cards of one title. */
@Composable
fun Modifier.flyingPoster(rowKey: String?, id: String): Modifier {
    val shared = LocalSharedScope.current ?: return this
    val screen = LocalScreenScope.current ?: return this
    if (rowKey == null) return this
    return with(shared) {
        sharedBounds(rememberSharedContentState("poster-$rowKey-$id"), screen, boundsTransform = { _, _ -> tween(340, easing = Ease) })
    }
}

// ---------- on the picture ----------

/** Keeps the button and the progress bar readable on bright pictures. */
private val ThumbShade = Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color(0x99000000))

/** A fine light edge, so dark artwork doesn't melt into the background. */
internal fun Modifier.hairline(shape: Shape) = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val line = Stroke(1.dp.toPx() * 2)
    onDrawWithContent {
        drawContent()
        drawOutline(outline, Color(0x17FFFFFF), style = line)
    }
}

@Composable
fun BoxScope.WatchedBadge(item: Item) {
    val left = item.userData?.unplayedItemCount ?: 0
    val watched = item.userData?.played == true
    if (!watched && left <= 0) return
    Box(Modifier.align(Alignment.TopEnd).padding(8.dp).defaultMinSize(24.dp, 24.dp).clip(Radius.Pill).background(Accent).padding(horizontal = 5.dp), Alignment.Center) {
        if (watched) Icon(Icons.Check, null, Modifier.size(14.dp), Ink) else Text(if (left > 99) "99+" else "$left", color = Ink, style = Type.Chip)
    }
}

@Composable
fun BoxScope.ProgressLine(item: Item) {
    val percent = progressOf(item)
    if (percent > 0 && percent < 100) GradientBar((percent / 100).toFloat(), Modifier.align(Alignment.BottomCenter).padding(10.dp))
}

// ---------- cards ----------

@Composable
private fun CardFrame(
    graph: Graph,
    item: Item,
    modifier: Modifier,
    ratio: Float,
    shape: Shape,
    rowKey: String?,
    inContinueWatching: Boolean,
    onOpen: (() -> Unit)?,
    art: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val tv = LocalMetrics.current.tv
    val menu = { graph.navigator.menuFor(item, inContinueWatching) }
    val lines = if (LocalDensity.current.fontScale >= 1.3f) 2 else 1
    Column(
        modifier.pressScale(source, 0.98f, 1.05f)
            .onKeyEvent {
                val delete = inContinueWatching && it.key == Key.Delete && it.type == KeyEventType.KeyUp
                if (delete) graph.removeFromResume(item)
                delete || (it.key == Key.Menu && it.type == KeyEventType.KeyUp).also { yes -> if (yes) menu() }
            }
            .combinedClickable(source, null, onClickLabel = "Open", onLongClickLabel = "More actions", role = Role.Button, onLongClick = menu, onClick = onOpen ?: { graph.openItem(item, rowKey) })
            .semantics(mergeDescendants = true) {
                contentDescription = spoken(item)
                customActions = buildList {
                    if (item.playable) add(CustomAccessibilityAction("Play") { graph.play(item); true })
                    if (inContinueWatching) add(CustomAccessibilityAction("Remove from this row") { graph.removeFromResume(item); true })
                }
            },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(ratio).focusRing(source, shape).then(if (ratio < 1) Modifier.flyingPoster(rowKey, item.id) else Modifier).clip(shape).hairline(shape), content = art)
        Column(Modifier.padding(top = 8.dp).clearAndSetSemantics {}) {
            Text(titleOf(item), color = if (tv && !focused) Muted else TextMain, style = Type.CardTitle, maxLines = lines, overflow = TextOverflow.Ellipsis)
            Text(subtitleOf(item), color = Dim, style = Type.CardSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun PosterCard(graph: Graph, item: Item, modifier: Modifier = Modifier, rowKey: String? = null, square: Boolean = false, onOpen: (() -> Unit)? = null) {
    CardFrame(graph, item, modifier, if (square) 1f else 2 / 3f, Radius.Poster, rowKey, false, onOpen) {
        ServerImage(graph.poster(item), Modifier.fillMaxSize(), titleOf(item))
        WatchedBadge(item)
        ProgressLine(item)
    }
}

@Composable
fun ThumbCard(graph: Graph, item: Item, modifier: Modifier = Modifier, inContinueWatching: Boolean = false) {
    CardFrame(graph, item, modifier, 16 / 9f, Radius.Thumb, null, inContinueWatching, null) {
        ServerImage(graph.thumb(item), Modifier.fillMaxSize(), titleOf(item))
        Box(Modifier.fillMaxSize().background(ThumbShade))
        WatchedBadge(item)
        val percent = progressOf(item)
        val above = if (percent > 0 && percent < 100) 18.dp else 6.dp
        // the card has a Play action for TalkBack, and a remote uses the page or the menu
        Box(
            Modifier.align(Alignment.BottomStart).padding(start = 6.dp, bottom = above).size(48.dp).focusProperties { canFocus = false }.clip(CircleShape)
                .combinedClickable(onClick = { graph.play(item) }).semantics { hideFromAccessibility() },
            Alignment.Center,
        ) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(Color(0x99101218)).border(1.dp, Color(0x40FFFFFF), CircleShape), Alignment.Center) { Icon(Icons.Play, null, Modifier.size(18.dp), Color.White) }
        }
        ProgressLine(item)
    }
}

@Composable
fun PersonCard(graph: Graph, person: Person, modifier: Modifier = Modifier) {
    val size = LocalMetrics.current.person
    val source = remember { MutableInteractionSource() }
    Column(
        modifier.width(size + 8.dp).pressScale(source, 0.98f, 1.05f).combinedClickable(source, null, role = Role.Button) { graph.navigator.person(person.id) }.semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PersonPhoto(graph, person, size, Modifier.focusRing(source, CircleShape))
        Text(person.name, Modifier.padding(top = 8.dp), style = Type.CardTitle, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Text(person.role?.ifBlank { null } ?: person.type.orEmpty(), color = Dim, style = Type.CardSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun PersonPhoto(graph: Graph, person: Person, size: Dp, modifier: Modifier = Modifier) {
    val picture = graph.api.personImage(person, 400)
    Box(modifier.size(size).clip(CircleShape), Alignment.Center) {
        ServerImage(picture, Modifier.fillMaxSize(), fallback = person.name.take(1))
    }
}

// ---------- rows ----------

@Composable
fun MediaRow(graph: Graph, title: String, items: List<Item>, rowKey: String, modifier: Modifier = Modifier, thumbs: Boolean = false, continueWatching: Boolean = false) {
    if (items.isEmpty()) return
    val m = LocalMetrics.current
    ScrollRow(title, items, { it.id }, modifier) { item ->
        if (thumbs) ThumbCard(graph, item, Modifier.width(m.thumbWidth), continueWatching) else PosterCard(graph, item, Modifier.width(m.posterWidth), rowKey)
    }
}

@Composable
fun <T> ScrollRow(title: String, items: List<T>, key: (T) -> String, modifier: Modifier = Modifier, card: @Composable (T) -> Unit) {
    val m = LocalMetrics.current
    val state = rememberLazyListState()
    Column(modifier.fillMaxWidth()) {
        RowTitle(title, Modifier.padding(horizontal = m.side))
        LazyRow(
            // a remote coming back to the row lands on the card it left
            Modifier.padding(top = 4.dp).focusRestorer(), state, PaddingValues(horizontal = m.side, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(m.gapX),
            flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
        ) {
            // the position keeps keys apart if the server lists something twice
            itemsIndexed(items, { i, it -> if (items.indexOfFirst { o -> key(o) == key(it) } == i) key(it) else "${key(it)}#$i" }) { _, it -> card(it) }
        }
    }
}

// ---------- grids inside a page ----------

fun columnsFor(width: Dp, min: Dp, gap: Dp): Int = ((width + gap) / (min + gap)).toInt().coerceAtLeast(2)

/** The narrowest a grid card may get; wider when text is large. */
@Composable
fun gridMin(thumbs: Boolean = false): Dp {
    val m = LocalMetrics.current
    val base = if (thumbs) if (m.compact) 150.dp else m.thumbWidth else m.gridMin
    return if (LocalDensity.current.fontScale >= 1.3f) base * 1.3f else base
}

/** Cards in rows of [columns], as part of a longer page. */
fun LazyListScope.gridOf(graph: Graph, items: List<Item>, columns: Int, m: Metrics, rowKey: String, thumbs: Boolean = false) {
    val rows = items.chunked(columns)
    itemsIndexed(rows, { i, _ -> "$rowKey:$i" }, { _, _ -> "grid" }) { _, row ->
        Row(Modifier.padding(horizontal = m.side).padding(bottom = m.gapY), Arrangement.spacedBy(m.gapX)) {
            for (item in row) if (thumbs) ThumbCard(graph, item, Modifier.weight(1f)) else PosterCard(graph, item, Modifier.weight(1f), rowKey)
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

// ---------- while loading ----------

/** White that slowly comes and goes, in place of something still loading. */
@Composable
fun Modifier.shimmer(shape: Shape = Radius.Poster): Modifier {
    val alpha = if (LocalReducedMotion.current) null else rememberInfiniteTransition(label = "skeleton")
        .animateFloat(0.04f, 0.09f, infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse), label = "skeleton")
    return clip(shape).drawBehind { drawRect(Color.White.copy(alpha = alpha?.value ?: 0.06f)) }
}

/** Quick answers never show a skeleton at all. */
@Composable
fun Waiting(content: @Composable () -> Unit) {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(150)
        show = true
    }
    if (show) content()
}

@Composable
fun CardSkeleton(modifier: Modifier = Modifier, thumb: Boolean = false) {
    Column(modifier.semantics { hideFromAccessibility() }) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (thumb) 16 / 9f else 2 / 3f).shimmer(if (thumb) Radius.Thumb else Radius.Poster))
        Box(Modifier.padding(top = 10.dp).fillMaxWidth(0.6f).height(12.dp).shimmer(Radius.Chip))
        Box(Modifier.padding(top = 8.dp, bottom = 5.dp).fillMaxWidth(0.4f).height(10.dp).shimmer(Radius.Chip))
    }
}

/** Holds a row's place, so the rows below don't jump. */
@Composable
fun RowSkeleton(modifier: Modifier = Modifier, thumbs: Boolean = false) {
    val m = LocalMetrics.current
    Column(modifier) {
        Box(Modifier.padding(horizontal = m.side, vertical = 2.dp).width(160.dp).height(20.dp).shimmer(Radius.Chip))
        LazyRow(Modifier.padding(top = 4.dp), contentPadding = PaddingValues(horizontal = m.side, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(m.gapX), userScrollEnabled = false) {
            items(10) { CardSkeleton(Modifier.width(if (thumbs) m.thumbWidth else m.posterWidth), thumbs) }
        }
    }
}
