package app.manubrium.android.ui.screens

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.DownloadOption
import app.manubrium.android.core.DownloadQuality
import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.ServerException
import app.manubrium.android.core.ItemsPage
import app.manubrium.android.core.JellyfinApi
import app.manubrium.android.core.fileSize
import app.manubrium.android.core.runtime
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.theme.*
import app.manubrium.android.ui.theme.Type.tabular
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Locale

/** Room that is always left free on the device. */
private const val SPARE = 1L shl 30

/** Original or a smaller version, each with its bitrate and size. [onBack]: to the seasons, when it came from there. */
@Composable
fun DownloadSheet(graph: Graph, title: String, items: List<Item>, onBack: (() -> Unit)? = null, onClose: () -> Unit) {
    val choice = rememberSaveable { mutableStateOf<String?>(null) }
    BottomSheet(onClose, scroll = false) { Versions(graph, title, items, choice, onBack, onClose) }
}

/** Which seasons, and whether to leave out watched episodes; then the versions for all of it. */
@Composable
fun SeasonsSheet(graph: Graph, series: Item, seasons: List<Item>, onClose: () -> Unit) {
    val ordered = remember(seasons) { seasons.sortedBy { it.indexNumber == 0 } } // specials last
    val episodes = remember(series.id) { mutableStateMapOf<String, List<Item>>() }
    val failed = remember(series.id) { mutableStateMapOf<String, Boolean>() }
    var attempt by remember { mutableIntStateOf(0) }
    var includeWatched by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf(listOf<String>()) }
    var touched by rememberSaveable { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<List<Item>?>(null) }
    val downloads by graph.downloads.list.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    // kept here, so going back for another season doesn't forget the size that was picked
    val choice = rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(series.id, ordered, attempt) {
        failed.clear()
        val few = Semaphore(4)
        coroutineScope {
            for (season in ordered) if (season.id !in episodes) launch {
                few.withPermit {
                    try {
                        episodes[season.id] = graph.api.get<ItemsPage>(
                            "/Shows/${series.id}/Episodes",
                            mapOf("userId" to graph.api.account?.userId, "seasonId" to season.id, "fields" to JellyfinApi.FIELDS + listOf("MediaStreams", "MediaSources", "CanDownload")),
                        ).items.filter { it.locationType != "Virtual" }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed[season.id] = true
                    }
                }
            }
        }
    }

    val have = downloads.mapTo(HashSet()) { it.itemId }
    // what would be downloaded from each season that has arrived
    val wanted = ordered.mapNotNull { season ->
        episodes[season.id]?.let { all -> season.id to all.filter { it.canDownload != false && it.id !in have && (includeWatched || it.userData?.played != true) } }
    }.toMap()
    val open = ordered.filter { !wanted[it.id].isNullOrEmpty() }.map { it.id }
    val on = open.filter { it in picked }
    // a special can be listed again in the season it aired in
    val total = on.flatMap { wanted.getValue(it) }.distinctBy { it.id }

    // the first season with something to get is picked for you, once those before it have arrived
    val first = ordered.filter { it.indexNumber != 0 }.firstOrNull { it.id !in failed && wanted[it.id]?.isEmpty() != true }?.id
    LaunchedEffect(first, first in open, touched) {
        if (!touched && first != null && first in open) {
            picked = listOf(first)
            touched = true
        }
    }
    fun toggle(ids: List<String>, add: Boolean) {
        touched = true
        picked = if (add) (picked + ids).distinct() else picked - ids.toSet()
    }

    BottomSheet(onClose, scroll = false) {
        val items = chosen
        if (items != null) {
            Versions(graph, titleOf(series), items, choice, { chosen = null }, onClose)
            return@BottomSheet
        }
        Body(scroll) {
            Text("Download ${series.name}", Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() }, style = Type.Heading)
            if (ordered.isNotEmpty() && failed.size == ordered.size) {
                Problem("Could not load the episodes.") { attempt++ }
                return@Body
            }
            if (episodes.values.any { list -> list.any { it.userData?.played == true } }) {
                SwitchRow("Include watched episodes", includeWatched) { includeWatched = it }
                SheetDivider()
            }
            if (ordered.size > 1) {
                val state = when {
                    on.isEmpty() -> ToggleableState.Off
                    on.size == open.size && failed.isEmpty() -> ToggleableState.On
                    else -> ToggleableState.Indeterminate
                }
                val ready = open.isNotEmpty() && ordered.all { it.id in episodes || it.id in failed }
                CheckRow("All seasons", null, state, ready, if (ready) Modifier.firstFocus() else Modifier) { toggle(open, !on.containsAll(open)) }
            }
            for (season in ordered) key(season.id) {
                val all = episodes[season.id]
                val list = wanted[season.id].orEmpty()
                val broken = season.id in failed
                val line = when {
                    broken -> "Could not load. Tap to try again."
                    all == null -> "Loading…"
                    all.isEmpty() -> "No files yet"
                    list.isEmpty() -> if (all.all { it.id in have }) "In your downloads" else if (all.all { it.userData?.played == true }) "All watched" else "Watched or in your downloads"
                    else -> listOfNotNull(
                        if (list.size == all.size) count(all.size) else "${list.size} of ${count(all.size)}",
                        // a part of it would look like the whole
                        list.map { it.mediaSources.firstOrNull()?.size ?: 0 }.takeIf { each -> each.all { it > 0 } }?.sum()?.let(::fileSize),
                    ).joinToString(" · ")
                }
                val enabled = broken || list.isNotEmpty()
                CheckRow(
                    season.name, line, ToggleableState(season.id in on), enabled,
                    if (ordered.size == 1 && enabled) Modifier.firstFocus() else Modifier,
                ) { if (broken) attempt++ else toggle(listOf(season.id), season.id !in on) }
            }
        }
        Footer(if (total.isEmpty()) "Continue" else "Continue · ${count(total.size)}", total.isNotEmpty()) { chosen = total }
    }
}

private fun count(n: Int) = if (n == 1) "1 episode" else "$n episodes"

private fun mbps(bitrate: Long) = String.format(Locale.getDefault(), "%.1f", bitrate / 1e6).removeSuffix("0").trimEnd('.', ',') + " Mbps"

private sealed interface Sizes {
    data object Loading : Sizes
    data class Failed(val why: String) : Sizes
    /** [free] null: this folder doesn't tell. [after]: what is still coming in has been taken off. */
    data class Ready(val options: List<DownloadOption>, val free: Long?, val after: Boolean) : Sizes
}

private val DownloadOption.id get() = quality?.name.orEmpty()

@Composable
private fun ColumnScope.Versions(graph: Graph, title: String, items: List<Item>, choice: MutableState<String?>, onBack: (() -> Unit)?, onClose: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var sizes by remember(items) { mutableStateOf<Sizes>(Sizes.Loading) }
    var tapped by choice
    LaunchedEffect(items, attempt) {
        sizes = Sizes.Loading
        sizes = try {
            val options = graph.downloads.options(items)
            if (options.isEmpty()) Sizes.Failed("Could not work out the sizes.")
            else {
                // what is still coming in will need its room too
                val coming = graph.downloads.list.value.filter { it.status != DownloadStatus.Done }.sumOf { (it.size - it.received).coerceAtLeast(0) }
                Sizes.Ready(options, withContext(Dispatchers.IO) { graph.downloads.freeBytes() }.takeIf { it > 0 }?.let { (it - coming).coerceAtLeast(0) }, coming > 0)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Sizes.Failed((e as? ServerException)?.message ?: "Could not reach your server.")
        }
    }

    val ready = sizes as? Sizes.Ready
    fun problem(o: DownloadOption) = o.problem ?: if (o.size > 0 && ready?.free != null && o.size > ready.free - SPARE) "Doesn't fit on this device" else null
    val usable = ready?.options.orEmpty().filter { problem(it) == null }
    val pick = usable.find { it.id == tapped } ?: usable.find { it.quality == null } ?: usable.maxByOrNull { it.size }

    val context = LocalContext.current
    var asked by remember { mutableStateOf<DownloadQuality?>(null) }
    fun add(quality: DownloadQuality?) {
        graph.download(items.map { it.id }, quality)
        onClose()
    }
    // asked from here, so the sheet is still around for the answer
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { add(asked) }

    if (onBack != null) BackHandler(onBack = onBack)
    Body(rememberScrollState()) {
        Row(Modifier.padding(start = if (onBack != null) 8.dp else 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            if (onBack != null) IconBtn(Icons.Back, "Back", onBack)
            Column(Modifier.weight(1f)) {
                Text(title, Modifier.semantics { heading() }, style = Type.Heading)
                if (items.size > 1) {
                    val length = runtime(items.sumOf { it.runTimeTicks ?: 0 })
                    Text(listOf(count(items.size), length).filter { it.isNotEmpty() }.joinToString(" · "), color = Dim, style = Type.Meta.tabular())
                }
            }
        }
        when (val s = sizes) {
            Sizes.Loading -> Column(Modifier.clearAndSetSemantics { contentDescription = "Working out the sizes" }) { repeat(4) { SkeletonRow() } }
            is Sizes.Failed -> Problem(s.why) { attempt++ }
            is Sizes.Ready -> {
                Column(Modifier.selectableGroup()) {
                    for (o in s.options) {
                        val chosen = o === pick
                        OptionRow(o, items.size > 1, problem(o), chosen, if (chosen) Modifier.firstFocus() else Modifier) { tapped = o.id }
                    }
                }
                val small = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                if (s.free != null) Text("${fileSize(s.free)} free on this device" + if (s.after) ", counting what is still coming in" else "", small.padding(top = 4.dp), Muted, style = Type.Meta.tabular())
                if (s.options.any { it.quality != null }) Text("Smaller versions keep one sound track. Making them takes your server a while.", small, Dim, style = Type.CardSub)
            }
        }
    }
    val size = pick?.takeIf { it.size > 0 }?.let { (if (it.exact) "" else "about ") + fileSize(it.size) }
    // the size stays in one piece when the button needs two lines
    Footer(if (size == null) "Download" else "Download · ${size.replace(' ', '\u00a0')}", pick != null) {
        val quality = pick!!.quality
        if (notificationsAllowed(context)) add(quality) else {
            asked = quality
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** The part that scrolls when there isn't room, above a button that stays. */
@Composable
internal fun ColumnScope.Body(scroll: ScrollState, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll), content = content)

@Composable
internal fun Footer(text: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) = AppButton(
    text, onClick, modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
    ButtonKind.Primary, enabled = enabled,
)

private fun Modifier.row() = fillMaxWidth().padding(horizontal = 8.dp)
private fun Modifier.inside() = heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp)

/** Name on the left and size on the right, which moves to its own line when the letters are very large. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionRow(o: DownloadOption, many: Boolean, problem: String?, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.row().tap(enabled = problem == null, role = Role.RadioButton, press = 1f, onClick = onClick)
            .background(if (selected) Surface else Color.Transparent).semantics { this.selected = selected }.inside(),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        val fade = Modifier.alpha(if (problem == null) 1f else 0.45f)
        Box(fade.size(20.dp).border(2.dp, if (selected) Accent else ControlLine, CircleShape), Alignment.Center) {
            if (selected) Box(Modifier.size(10.dp).clip(CircleShape).background(Accent))
        }
        Column(Modifier.weight(1f)) {
            FlowRow(Modifier.then(fade).fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                Text(o.quality?.name ?: "Original", Modifier.alignByBaseline(), style = Type.Body)
                val size = buildAnnotatedString {
                    if (o.size <= 0) withStyle(SpanStyle(color = Dim, fontSize = Type.CardSub.fontSize)) { append("Size unknown") }
                    else {
                        if (!o.exact) withStyle(SpanStyle(color = Muted, fontSize = Type.CardSub.fontSize)) { append("about ") }
                        append(fileSize(o.size))
                    }
                }
                Text(size, Modifier.weight(1f).alignByBaseline(), style = Type.PanelTitle.copy(fontSize = 17.sp).tabular(), textAlign = TextAlign.End, softWrap = false)
            }
            val what = problem ?: when {
                o.quality != null -> "made smaller by your server"
                many -> "the whole files, untouched"
                else -> "the whole file, untouched"
            }
            val line = listOfNotNull(o.bitrate.takeIf { it > 0 }?.let(::mbps), what).joinToString(" · ")
            Text(line, color = if (problem == null) Dim else Warn, style = Type.CardSub.tabular())
        }
    }
}

/** The same two lines as a real row, so nothing moves when the sizes arrive. */
@Composable
private fun SkeletonRow() {
    Column(Modifier.row().inside().padding(start = 34.dp)) {
        Text("1080p", Modifier.shimmer(Radius.Chip), Color.Transparent, style = Type.Body)
        Text("6 Mbps · made smaller by your server", Modifier.padding(top = 2.dp).shimmer(Radius.Chip), Color.Transparent, style = Type.CardSub, maxLines = 1)
    }
}

@Composable
internal fun CheckRow(text: String, line: String?, state: ToggleableState, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.row().tap(enabled = enabled, role = Role.Checkbox, press = 1f, onClick = onClick).semantics { toggleableState = state }.inside(),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        val filled = state != ToggleableState.Off
        val shape = RoundedCornerShape(6.dp)
        Box(
            Modifier.alpha(if (enabled) 1f else 0.4f).size(20.dp).clip(shape).background(if (filled) Accent else Color.Transparent)
                .then(if (filled) Modifier else Modifier.border(2.dp, ControlLine, shape)),
            Alignment.Center,
        ) {
            if (state == ToggleableState.On) Icon(Icons.Check, null, Modifier.size(14.dp), Ink)
            else if (filled) Box(Modifier.size(10.dp, 2.dp).background(Ink))
        }
        Column(Modifier.weight(1f)) {
            Text(text, color = if (enabled) TextMain else Dim, style = Type.Body)
            if (line != null) Text(line, color = Dim, style = Type.CardSub.tabular())
        }
    }
}

@Composable
private fun SwitchRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.row().tap(role = Role.Switch, press = 1f) { onChange(!on) }.semantics { toggleableState = ToggleableState(on) }.inside(),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = Type.Body)
        Box(
            Modifier.size(52.dp, 32.dp).clip(CircleShape).background(if (on) Accent else Surface2).then(if (on) Modifier else Modifier.border(2.dp, ControlLine, CircleShape)).padding(horizontal = 5.dp),
            if (on) Alignment.CenterEnd else Alignment.CenterStart,
        ) { Box(Modifier.size(if (on) 22.dp else 18.dp).clip(CircleShape).background(if (on) Ink else Muted)) }
    }
}
