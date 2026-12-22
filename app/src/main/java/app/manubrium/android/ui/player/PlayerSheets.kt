package app.manubrium.android.ui.player

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.manubrium.android.core.Graph
import app.manubrium.android.core.PlaybackState
import app.manubrium.android.core.clock
import app.manubrium.android.core.streamLabel
import app.manubrium.android.player.chaptersOf
import app.manubrium.android.player.speedLabel
import app.manubrium.android.ui.components.Icons
import app.manubrium.android.ui.nav.AppSheet
import app.manubrium.android.ui.theme.*
import app.manubrium.android.ui.theme.Type.tabular
import kotlinx.coroutines.delay

enum class PlayerMenu { Subtitles, Audio, Chapters, Speed, Quality, More, Sleep, Boost }

val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private val QUALITIES = listOf(0L to "Auto", 60_000_000L to "60 Mbps", 20_000_000L to "20 Mbps", 10_000_000L to "10 Mbps", 4_000_000L to "4 Mbps", 1_500_000L to "1.5 Mbps")

private class Choice(val label: String, val hint: String? = null, val on: Boolean = false, val icon: ImageVector? = null, val stays: Boolean = false, val pick: () -> Unit)

/** The panel for one menu: from the side when the screen is wide, from below otherwise. */
@Composable
fun PlayerSheet(graph: Graph, menu: PlayerMenu, state: PlaybackState, onMenu: (PlayerMenu?) -> Unit, onInfo: () -> Unit, onSmallWindow: (() -> Unit)?) {
    val playback = graph.playback
    val metrics = LocalMetrics.current
    val side = metrics.window.width > metrics.window.height
    val streams = state.play?.source?.mediaStreams.orEmpty()
    val position = playback.positionMs()

    val choices: List<Choice> = when (menu) {
        PlayerMenu.Subtitles -> listOf(Choice("Off", on = state.subIndex == -1) { playback.pickSub(-1) }) + streams.filter { it.isSubtitle }.map { s ->
            Choice(streamLabel(s), when {
                s.deliveryMethod == "Encode" -> "Burn-in (transcode)"
                !s.isTextSubtitleStream -> "Image"
                s.isExternal -> "External"
                else -> null
            }, s.index == state.subIndex) { playback.pickSub(s.index) }
        }
        PlayerMenu.Audio -> streams.filter { it.isAudio }.map { s -> Choice(streamLabel(s), on = s.index == state.audioIndex) { playback.pickAudio(s.index) } }
        PlayerMenu.Chapters -> chaptersOf(state.item).let { list ->
            val now = list.lastOrNull { it.startMs <= position + 250 }
            list.map { c -> Choice(c.name, clock(c.startMs), c === now) { playback.seekTo(c.startMs) } }
        }
        PlayerMenu.Speed -> SPEEDS.map { Choice(if (it == 1f) "Normal" else speedLabel(it), on = it == state.speed) { playback.setSpeed(it) } }
        PlayerMenu.Quality -> QUALITIES.map { (rate, name) -> Choice(name, if (rate == 0L) "Direct Play when possible" else "Transcode", rate == state.quality) { playback.pickQuality(rate) } }
        PlayerMenu.Sleep -> listOf(Choice("Off", on = state.sleepAt == null && !state.sleepAtEnd) { playback.setSleepTimer(null) }) +
            listOf(15, 30, 45, 60, 90).map { m -> Choice("$m minutes") { playback.setSleepTimer(m) } } +
            Choice(if (state.item?.type == "Episode") "End of episode" else "End of movie", on = state.sleepAtEnd) { playback.setSleepTimer(null, atEnd = true) }
        PlayerMenu.Boost -> emptyList()
        PlayerMenu.More -> listOfNotNull(
            Choice("Speed", speedLabel(state.speed), icon = Icons.Gauge, stays = true) { onMenu(PlayerMenu.Speed) }.takeIf { !graph.together.inGroup },
            Choice("Sleep timer", state.sleepAt?.let { "Stops in ${((it - SystemClock.elapsedRealtime()) / 60_000).coerceAtLeast(0) + 1} min" } ?: if (state.sleepAtEnd) "At the end of this one" else null, icon = Icons.Timer, stays = true) { onMenu(PlayerMenu.Sleep) },
            Choice("Louder", "For quiet films and small speakers", icon = Icons.Volume, stays = true) { onMenu(PlayerMenu.Boost) },
            Choice("Continue on another device", icon = Icons.Devices) { graph.navigator.open(AppSheet.Devices) },
            Choice("Watch together", icon = Icons.Users) { graph.navigator.open(AppSheet.Together) },
            onSmallWindow?.let { Choice("Small window", icon = Icons.SmallWindow, pick = it) },
            Choice("Playback info", icon = Icons.Info, pick = onInfo),
        )
    }

    val first = remember { FocusRequester() }
    LaunchedEffect(menu) { runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize().clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null, onClickLabel = "Close") { onMenu(null) }) {
        Column(
            (if (side) Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(if (metrics.tv) 320.dp else 340.dp) else Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = metrics.window.height * 0.6f))
                .clip(if (side) RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp) else Radius.Sheet)
                .background(Sheet)
                .clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) {}
                .then(if (side) Modifier.safeDrawingPadding() else Modifier.navigationBarsPadding())
                .padding(vertical = 12.dp),
        ) {
            Text(menu.title.uppercase(), Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() }, Dim, style = Type.Overline)
            val at = choices.indexOfFirst { it.on }.coerceAtLeast(0)
            LazyColumn(Modifier.weight(1f, fill = false), rememberLazyListState((at - 2).coerceAtLeast(0))) {
                itemsIndexed(choices) { i, c ->
                    Row(
                        Modifier.fillMaxWidth().then(if (i == at) Modifier.focusRequester(first) else Modifier)
                            .clickable(role = Role.Button) { c.pick(); if (!c.stays) onMenu(null) }
                            .semantics { selected = c.on }.heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 6.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(22.dp)) { (if (c.on) Icons.Check else c.icon)?.let { Icon(it, null, tint = if (c.on) Accent else Muted) } }
                        Column(Modifier.weight(1f)) {
                            Text(c.label, style = Type.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            c.hint?.let { Text(it, color = Dim, style = Type.CardSub) }
                        }
                    }
                }
            }
            if (menu == PlayerMenu.Subtitles && state.subIndex != -1 && !state.burnedSubs) Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
            ) {
                Text("Timing", Modifier.weight(1f), Muted)
                IconButton({ playback.setSubDelay(state.subDelayMs - 100) }, Modifier.semantics { contentDescription = "Show subtitles 0.1 seconds earlier" }) { Text("−", style = Type.Heading) }
                Text(String.format(java.util.Locale.getDefault(), "%+.1f s", state.subDelayMs / 1000.0), style = Type.Button.tabular())
                IconButton({ playback.setSubDelay(state.subDelayMs + 100) }, Modifier.semantics { contentDescription = "Show subtitles 0.1 seconds later" }) { Text("+", style = Type.Heading) }
            }
            if (menu == PlayerMenu.Boost) {
                var gain by remember { mutableFloatStateOf(1f) }
                Text("${(gain * 100).toInt()}%", Modifier.padding(horizontal = 20.dp), style = Type.Button.tabular())
                Slider(gain, { gain = it; playback.setBoost(it) }, Modifier.padding(horizontal = 20.dp).focusRequester(first), valueRange = 1f..3f, colors = SliderDefaults.colors(thumbColor = TextMain, activeTrackColor = Accent, inactiveTrackColor = ControlLine))
            }
        }
    }
}

private val PlayerMenu.title get() = when (this) {
    PlayerMenu.Sleep -> "Sleep timer"
    PlayerMenu.Boost -> "Louder"
    else -> name
}

@Composable
fun PlaybackInfo(graph: Graph, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val rows by produceState(graph.playback.stats()) {
        while (true) {
            delay(1000)
            value = graph.playback.stats()
        }
    }
    Column(modifier.width(320.dp).clip(Radius.Panel).background(PlayerGlass).padding(16.dp), Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("PLAYBACK INFO", Modifier.weight(1f), Dim, style = Type.Overline)
            IconButton(onClose, Modifier.size(32.dp)) { Icon(Icons.Close, "Close", Modifier.size(18.dp)) }
        }
        for ((name, value) in rows) Row {
            Text(name, Modifier.width(104.dp), Dim, style = Type.CardSub)
            Text(value, Modifier.weight(1f), style = Type.CardSub.tabular())
        }
    }
}
