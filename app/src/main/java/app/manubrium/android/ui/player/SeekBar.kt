package app.manubrium.android.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.manubrium.android.core.MediaSegment
import app.manubrium.android.core.TICKS_PER_MS
import app.manubrium.android.core.clock
import app.manubrium.android.player.ChapterMark
import app.manubrium.android.player.Trickplay
import app.manubrium.android.ui.theme.AccentGrad
import app.manubrium.android.ui.theme.LocalMetrics
import app.manubrium.android.ui.theme.Muted
import app.manubrium.android.ui.theme.Type
import app.manubrium.android.ui.theme.Type.tabular
import kotlin.math.abs
import kotlin.math.roundToInt

/** [scrub]: where the finger (or remote) is, null when nobody is dragging. */
@Composable
fun SeekBar(
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    chapters: List<ChapterMark>,
    segments: List<MediaSegment>,
    trickplay: Trickplay?,
    scrub: Long?,
    onScrub: (Long?) -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val total = durationMs.coerceAtLeast(1)
    val shown = scrub ?: positionMs
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    var snapped by remember { mutableStateOf<Long?>(null) }
    val latest by rememberUpdatedState(shown)
    LaunchedEffect(focused) { if (!focused && scrub != null) onScrub(null) }

    Box(
        modifier.fillMaxWidth().height(48.dp)
            .semantics {
                contentDescription = "Seek"
                stateDescription = "${spoken(shown)} of ${spoken(durationMs)}"
                progressBarRangeInfo = ProgressBarRangeInfo(shown.toFloat(), 0f..total.toFloat(), (total / 10_000).toInt())
                setProgress { onSeek(it.toLong()); true }
            }
            .onKeyEvent { e ->
                // on a TV: left and right look, the middle button goes there
                val step = if (e.nativeKeyEvent.repeatCount > 20) 60_000 else if (e.nativeKeyEvent.repeatCount > 6) 30_000 else 10_000
                when {
                    e.key == Key.DirectionLeft && e.type == KeyEventType.KeyDown -> { onScrub((latest - step).coerceAtLeast(0)); true }
                    e.key == Key.DirectionRight && e.type == KeyEventType.KeyDown -> { onScrub((latest + step).coerceAtMost(total)); true }
                    (e.key == Key.DirectionCenter || e.key == Key.Enter) && scrub != null -> {
                        if (e.type == KeyEventType.KeyUp) { onSeek(scrub); onScrub(null) }
                        true
                    }
                    else -> false
                }
            }
            .focusable(interactionSource = interaction)
            .pointerInput(total, chapters) {
                val near = 6.dp.toPx()
                val fine = 80.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    fun at(x: Float) = (x / size.width).coerceIn(0f, 1f)
                    var fraction = at(down.position.x)
                    var lastX = down.position.x
                    fun report(): Long {
                        val ms = (fraction * total).toLong()
                        val chapter = chapters.find { abs(it.startMs.toFloat() / total - fraction) * size.width < near }
                        if (chapter?.startMs != snapped && chapter != null) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        snapped = chapter?.startMs
                        return chapter?.startMs ?: ms
                    }
                    var target = report()
                    onScrub(target)
                    while (true) {
                        val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) {
                            onSeek(target)
                            break
                        }
                        // sliding the finger up makes the bar finer
                        val slow = down.position.y - change.position.y > fine
                        fraction = if (slow) (fraction + (change.position.x - lastX) / size.width / 4).coerceIn(0f, 1f) else at(change.position.x)
                        lastX = change.position.x
                        target = report()
                        onScrub(target)
                    }
                    onScrub(null)
                }
            },
        Alignment.CenterStart,
    ) {
        val active = scrub != null || focused
        Canvas(Modifier.fillMaxWidth().height(24.dp)) {
            val h = (if (active) 8.dp else 4.dp).toPx()
            val top = (size.height - h) / 2
            fun x(ms: Long) = (ms.toFloat() / total).coerceIn(0f, 1f) * size.width
            fun DrawScope.bar(from: Float, to: Float, color: Color) = drawRect(color, Offset(from, top), Size((to - from).coerceAtLeast(0f), h))
            bar(0f, size.width, Color.White.copy(alpha = 0.2f))
            bar(0f, x(bufferedMs), Color.White.copy(alpha = 0.3f))
            for (s in segments) if (s.type in listOf("Intro", "Outro", "Recap")) bar(x(s.startTicks / TICKS_PER_MS), x(s.endTicks / TICKS_PER_MS), Color.White.copy(alpha = 0.28f))
            drawRect(AccentGrad, Offset(0f, top), Size(x(shown), h))
            for (c in chapters) if (c.startMs > 0) bar(x(c.startMs) - 1.5.dp.toPx(), x(c.startMs) + 1.5.dp.toPx(), Color.Black.copy(alpha = 0.8f))
            drawCircle(Color.White, (if (active) 11.dp else 7.5.dp).toPx(), Offset(x(shown), size.height / 2))
        }
        if (scrub != null) Preview(scrub, scrub.toFloat() / total, chapters, trickplay)
    }
}

/** The picture, time and chapter above the finger. */
@Composable
private fun Preview(ms: Long, fraction: Float, chapters: List<ChapterMark>, trickplay: Trickplay?) {
    val metrics = LocalMetrics.current
    val width = if (metrics.tv) 240.dp else if (metrics.compact || metrics.short) 176.dp else 220.dp
    val slot = trickplay?.let { ms / it.info.interval }
    val frame by produceState<Trickplay.Frame?>(null, slot, trickplay) { value = trickplay?.at(ms) ?: value }
    Column(
        Modifier.layout { measurable, constraints ->
            val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
            val x = (constraints.maxWidth * fraction - p.width / 2).roundToInt().coerceIn(0, (constraints.maxWidth - p.width).coerceAtLeast(0))
            layout(0, 0) { p.place(x, -p.height - 24.dp.roundToPx()) }
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        frame?.let { f ->
            val image = remember(f.sheet) { f.sheet.asImageBitmap() }
            val shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
            Canvas(Modifier.size(width, width * (f.height.toFloat() / f.width)).clip(shape).border(2.dp, Color.White.copy(alpha = 0.9f), shape)) {
                drawImage(image, IntOffset(f.x, f.y), IntSize(f.width, f.height), dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
            }
        }
        Text(clock(ms), Modifier.padding(top = 6.dp), style = Type.Button.tabular())
        chapters.lastOrNull { it.startMs <= ms + 250 }?.let { Text(it.name, color = Muted, style = Type.CardSub, maxLines = 1) }
    }
}

private fun spoken(ms: Long): String {
    val s = ms / 1000
    return listOfNotNull((s / 3600).takeIf { it > 0 }?.let { "$it hours" }, "${s % 3600 / 60} minutes", "${s % 60} seconds").joinToString(" ")
}
