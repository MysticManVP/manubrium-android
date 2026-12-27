package app.manubrium.android.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.core.*
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.nav.AppSheet
import app.manubrium.android.ui.theme.*
import app.manubrium.android.ui.theme.Type.tabular
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Controls what plays on another device. */
@Composable
fun RemoteScreen(graph: Graph) {
    val selected by graph.remote.selected.collectAsStateWithLifecycle()
    var last by remember { mutableStateOf<SessionInfo?>(null) }
    LaunchedEffect(selected) { if (selected != null) last = selected }
    LaunchedEffect(selected?.id) { graph.remote.watch().collect { } }
    val session = selected
    if (session == null) Box(Modifier.fillMaxSize().padding(pagePadding(8.dp))) {
        BackButton({ graph.navigator.back() }, Modifier.padding(start = 8.dp))
        Empty(last?.let { "${it.deviceName ?: "The other device"} stopped answering." } ?: "Not controlling anything.", Modifier.align(Alignment.Center)) {
            val old = last
            AppButton(if (old != null) "Try again" else "Choose a device", { if (old != null && graph.remote.sessions.value.any { it.id == old.id }) graph.remote.select(old.id) else graph.navigator.open(AppSheet.Devices) }, kind = ButtonKind.Primary)
        }
    } else Controls(graph, session)
}

@Composable
private fun Controls(graph: Graph, session: SessionInfo) {
    val m = LocalMetrics.current
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    val device = session.deviceName ?: "another device"
    fun send(action: suspend () -> Unit) = graph.scope.launch { quietly { action() } ?: graph.notice("$device stopped answering.") }
    fun state(command: String, ticks: Long? = null) = send { graph.remote.playstate(session.id, command, ticks) }
    var volume by remember(session.id) { mutableFloatStateOf((session.playState?.volumeLevel ?: 50).toFloat()) }
    var movingVolume by remember { mutableStateOf(false) }
    LaunchedEffect(session.playState?.volumeLevel) { if (!movingVolume) session.playState?.volumeLevel?.let { volume = it.toFloat() } }
    fun sendVolume(to: Float) {
        volume = to.coerceIn(0f, 100f)
        send { graph.remote.command(session.id, "SetVolume", mapOf("Volume" to volume.toInt().toString())) }
    }

    // the volume keys work on the other device while this is open
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (!m.tv) runCatching { focus.requestFocus() } }
    val keys = Modifier.onPreviewKeyEvent {
        val step = when (it.key) {
            Key.VolumeUp -> 5
            Key.VolumeDown -> -5
            else -> return@onPreviewKeyEvent false
        }
        if (it.type == KeyEventType.KeyDown) sendVolume(volume + step)
        true
    }.focusRequester(focus).focusable()

    val item = session.nowPlayingItem
    Box(Modifier.fillMaxSize().then(keys)) {
        if (item != null) ServerImage(graph.api.image(item, ImageType.Backdrop, 1280) ?: graph.poster(item), Modifier.fillMaxSize().alpha(0.35f).blur(24.dp))
        val poster: @Composable (Modifier) -> Unit = { mod -> if (item != null) ServerImage(graph.poster(item, 600), mod.widthIn(max = 240.dp).aspectRatio(2 / 3f).clip(Radius.LargePoster), titleOf(item)) }
        val controls: @Composable (Modifier) -> Unit = { mod ->
            Column(mod.widthIn(max = 560.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
                if (item == null) Text("Nothing is playing. Open a title and press Play to start it there.", color = Muted, textAlign = TextAlign.Center)
                else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(titleOf(item), style = Type.Screen, textAlign = TextAlign.Center)
                        if (subtitleOf(item).isNotEmpty()) Text(subtitleOf(item), color = Muted, style = Type.Meta, textAlign = TextAlign.Center)
                    }
                    SeekLine(session, item) { state("Seek", it) }
                    val paused = session.playState?.isPaused == true
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                        IconBtn(Icons.SkipPrevious, "Previous", { state("PreviousTrack") })
                        IconBtn(Icons.Replay, "Back ${settings.skipBackSec} seconds", { state("Seek", ((session.playState?.positionTicks ?: 0) - settings.skipBackSec * TICKS_PER_SECOND).coerceAtLeast(0)) }, number = settings.skipBackSec)
                        IconBtn(if (paused) Icons.Play else Icons.Pause, if (paused) "Play" else "Pause", { state("PlayPause") }, Modifier.firstFocus(), Ink, androidx.compose.ui.graphics.Color.White, 72.dp)
                        IconBtn(Icons.Forward, "Forward ${settings.skipForwardSec} seconds", { state("Seek", (session.playState?.positionTicks ?: 0) + settings.skipForwardSec * TICKS_PER_SECOND) }, number = settings.skipForwardSec)
                        IconBtn(Icons.SkipNext, "Next", { state("NextTrack") })
                    }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Icon(Icons.Volume, null, Modifier.size(22.dp), Muted)
                    Slider(
                        volume, { volume = it; movingVolume = true }, Modifier.weight(1f).semantics { contentDescription = "Volume on $device"; stateDescription = "${volume.toInt()} percent" },
                        valueRange = 0f..100f, onValueChangeFinished = { movingVolume = false; sendVolume(volume) }, colors = sliderColors(),
                    )
                }
                if (item != null) Tracks(graph, session, item, ::send) { state("Stop") }
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pagePadding(8.dp)).padding(horizontal = m.side), Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                if (!m.tv) BackButton({ graph.navigator.back() })
                Text("Playing on $device", Modifier.weight(1f), Muted, style = Type.Meta)
                AppButton("Disconnect", { graph.remote.select(null); graph.navigator.back() }, small = true)
            }
            if (m.wide || m.short) Row(horizontalArrangement = Arrangement.spacedBy(40.dp), verticalAlignment = Alignment.CenterVertically) {
                poster(Modifier.weight(0.4f))
                controls(Modifier.weight(0.6f))
            } else {
                poster(Modifier.fillMaxWidth(0.6f))
                controls(Modifier)
            }
        }
    }
}

@Composable
internal fun sliderColors() = SliderDefaults.colors(thumbColor = TextMain, activeTrackColor = Accent, inactiveTrackColor = BorderStrong, activeTickColor = Accent, inactiveTickColor = BorderStrong)

@Composable
private fun SeekLine(session: SessionInfo, item: Item, onSeek: (Long) -> Unit) {
    val total = item.runTimeTicks ?: 0
    if (total <= 0) return
    val told = session.playState?.positionTicks ?: 0
    val paused = session.playState?.isPaused != false
    // the other device reports now and then; count along in between
    var at by remember(session.id, item.id) { mutableLongStateOf(told) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(told, paused, dragging) {
        if (dragging) return@LaunchedEffect
        at = told
        while (!paused) {
            delay(1000)
            at = (at + TICKS_PER_SECOND).coerceAtMost(total)
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Slider(
            (at / total.toFloat()).coerceIn(0f, 1f), { dragging = true; at = (it * total).toLong() },
            Modifier.drawBehind {
                for (c in item.chapters.drop(1)) drawCircle(BorderStrong, 2.dp.toPx(), Offset(size.width * c.startPositionTicks / total, size.height / 2 + 12.dp.toPx()))
            }.semantics { contentDescription = "Position"; stateDescription = "${clock(at / TICKS_PER_MS)} of ${clock(total / TICKS_PER_MS)}" },
            enabled = session.playState?.canSeek != false, onValueChangeFinished = { onSeek(at); dragging = false }, colors = sliderColors(),
        )
        Row {
            Text(clock(at / TICKS_PER_MS), color = Muted, style = Type.Meta.tabular())
            Spacer(Modifier.weight(1f))
            Text(clock(total / TICKS_PER_MS), color = Muted, style = Type.Meta.tabular())
        }
    }
}

@Composable
private fun Tracks(graph: Graph, session: SessionInfo, item: Item, send: (suspend () -> Unit) -> Unit, onStop: () -> Unit) {
    var open by remember { mutableStateOf<String?>(null) }
    // a session doesn't always say which tracks there are
    val streams by produceState(item.mediaStreams, item.id) { if (value.isEmpty()) value = quietly { graph.api.item(item.id).let { i -> i.mediaSources.firstOrNull()?.mediaStreams ?: i.mediaStreams } }.orEmpty() }
    val subs = streams.filter { it.isSubtitle }
    val audio = streams.filter { it.isAudio }
    Row(Modifier.heightIn(min = 48.dp), Arrangement.spacedBy(8.dp)) {
        if (subs.isNotEmpty()) IconBtn(Icons.Subtitles, "Subtitles", { open = "Subtitle" }, background = Selected)
        if (audio.size > 1) IconBtn(Icons.Audio, "Audio", { open = "Audio" }, background = Selected)
        IconBtn(Icons.Stop, "Stop", onStop, background = Selected)
    }
    val kind = open ?: return
    val now = if (kind == "Audio") session.playState?.audioStreamIndex else session.playState?.subtitleStreamIndex ?: -1
    fun pick(index: Int) {
        open = null
        send { graph.remote.command(session.id, "Set${kind}StreamIndex", mapOf("Index" to "$index")) }
    }
    BottomSheet({ open = null }, if (kind == "Audio") "Audio" else "Subtitles") {
        if (kind != "Audio") SheetRow("Off", { pick(-1) }, selected = now == -1)
        for (s in if (kind == "Audio") audio else subs) SheetRow(streamLabel(s), { pick(s.index) }, selected = now == s.index)
    }
}
