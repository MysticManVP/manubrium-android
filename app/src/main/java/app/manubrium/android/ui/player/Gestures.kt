package app.manubrium.android.ui.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.manubrium.android.core.Settings
import kotlin.math.abs
import kotlin.math.hypot

/** What the video's gestures do. Fractions are of the full range; positive is up. */
interface GestureActions {
    fun tap()
    fun doubleTap(side: Int) // -1 left, 0 middle, 1 right
    /** True while more taps on that side should add up. */
    fun addingUp(side: Int): Boolean
    fun brightness(by: Float)
    fun volume(by: Float)
    fun scrubStart()
    fun scrub(dp: Float)
    fun scrubEnd(cancelled: Boolean)
    fun hold(on: Boolean)
    fun pinch(fill: Boolean)
    fun swipeEnd()
}

private enum class Drag { None, Brightness, Volume, Scrub, Hold, Pinch, Ignored }

fun Modifier.playerGestures(settings: Settings, holdAllowed: Boolean, actions: GestureActions): Modifier = pointerInput(settings, holdAllowed, actions) {
    val slop = 16.dp.toPx()
    var lastTapAt = 0L
    var lastSide = 9
    awaitEachGesture {
        val down = awaitFirstDown()
        val start = down.position
        val side = when {
            start.x < size.width * 0.35f -> -1
            start.x > size.width * 0.65f -> 1
            else -> 0
        }
        // leave the system's own swipes from the edges alone
        val edge = start.y < 48.dp.toPx() || start.y > size.height - 32.dp.toPx() || start.x < 24.dp.toPx() || start.x > size.width - 24.dp.toPx()
        var drag = Drag.None
        var last = start
        var spread = 0f
        val held = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
        var now = down.uptimeMillis
        while (true) {
            val event = try {
                if (drag == Drag.None && settings.holdForSpeed && holdAllowed) withTimeout((held - now).coerceAtLeast(1)) { awaitPointerEvent() } else awaitPointerEvent()
            } catch (_: PointerEventTimeoutCancellationException) {
                drag = Drag.Hold
                actions.hold(true)
                continue
            }
            now = event.changes.first().uptimeMillis
            val pressed = event.changes.filter { it.pressed }
            if (pressed.size >= 2) {
                val gap = hypot(pressed[0].position.x - pressed[1].position.x, pressed[0].position.y - pressed[1].position.y)
                when (drag) {
                    Drag.Scrub -> actions.scrubEnd(true)
                    Drag.Hold -> actions.hold(false)
                    Drag.Brightness, Drag.Volume -> actions.swipeEnd()
                    else -> {}
                }
                if (drag != Drag.Pinch && drag != Drag.Ignored) {
                    drag = Drag.Pinch
                    spread = gap
                } else if (drag == Drag.Pinch && settings.pinchToFill && abs(gap - spread) > 40.dp.toPx()) {
                    actions.pinch(gap > spread)
                    drag = Drag.Ignored
                }
                event.changes.forEach { it.consume() }
                continue
            }
            val change = event.changes.find { it.id == down.id } ?: event.changes.first()
            if (!change.pressed && pressed.isEmpty()) {
                when (drag) {
                    Drag.None -> {
                        val again = change.uptimeMillis - lastTapAt < 300 && side == lastSide
                        if (settings.doubleTapSeek && (again || actions.addingUp(side))) actions.doubleTap(side) else actions.tap()
                        lastTapAt = change.uptimeMillis
                        lastSide = side
                    }
                    Drag.Scrub -> actions.scrubEnd(false)
                    Drag.Hold -> actions.hold(false)
                    Drag.Brightness, Drag.Volume -> actions.swipeEnd()
                    else -> {}
                }
                break
            }
            val dx = change.position.x - start.x
            val dy = change.position.y - start.y
            if (drag == Drag.None && hypot(dx, dy) > slop) {
                // the first direction wins until the finger is lifted
                drag = when {
                    edge || !settings.swipeControls -> Drag.Ignored
                    abs(dx) > abs(dy) -> Drag.Scrub.also { actions.scrubStart() }
                    start.x < size.width / 2 -> Drag.Brightness
                    else -> Drag.Volume
                }
                last = change.position
            }
            val by = (last.y - change.position.y) / (size.height * 0.7f)
            when (drag) {
                Drag.Brightness -> actions.brightness(by)
                Drag.Volume -> actions.volume(by)
                Drag.Scrub -> actions.scrub((change.position.x - last.x) / density)
                else -> {}
            }
            if (drag != Drag.None) last = change.position
            change.consume()
        }
    }
}

fun Modifier.pointerInputHold(ms: Long, done: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown()
        val lifted = withTimeoutOrNull(ms) {
            while (awaitPointerEvent().changes.any { it.pressed }) Unit
            true
        }
        if (lifted == null) done()
    }
}
