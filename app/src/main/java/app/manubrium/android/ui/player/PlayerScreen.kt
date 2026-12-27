package app.manubrium.android.ui.player

import android.app.Activity
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import app.manubrium.android.MainActivity
import app.manubrium.android.core.*
import app.manubrium.android.player.PlaybackEngine
import app.manubrium.android.player.Trickplay
import app.manubrium.android.player.chaptersOf
import app.manubrium.android.player.speedLabel
import app.manubrium.android.ui.components.Icons
import app.manubrium.android.ui.components.NumberedIcon
import app.manubrium.android.ui.components.ServerImage
import app.manubrium.android.ui.theme.*
import app.manubrium.android.ui.theme.Type.tabular
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val HIDE_AFTER_MS = 2800L

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(graph: Graph, inPictureInPicture: Boolean, onClose: () -> Unit) {
    val playback = graph.playback
    val state by playback.state.collectAsStateWithLifecycle()
    val player by playback.player.collectAsStateWithLifecycle()
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    val group by graph.together.state.collectAsStateWithLifecycle()
    val metrics = LocalMetrics.current
    val activity = LocalContext.current as? Activity
    val scope = rememberCoroutineScope()

    var controls by remember { mutableStateOf(true) }
    var poked by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf<PlayerMenu?>(null) }
    var info by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var fill by rememberSaveable { mutableStateOf(false) }
    var sideways by rememberSaveable { mutableStateOf(settings.landscapePlayer) }
    var scrub by remember { mutableStateOf<Long?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    var hideNext by remember(state.item?.id) { mutableStateOf(false) }
    val upright = metrics.window.height > metrics.window.width && !metrics.tv
    val panel = upright && metrics.compact && state.videoHeight <= state.videoWidth

    // read only by the parts that show it, so the rest isn't rebuilt four times a second
    val clock = produceState(playback.positionMs(), player) {
        while (true) {
            value = playback.positionMs()
            delay(250)
        }
    }
    val chapters = remember(state.item) { chaptersOf(state.item) }
    val trickplay = remember(state.item?.id, state.play?.source?.id) { Trickplay.of(graph, state.item, state.play?.source?.id) }

    fun poke() {
        controls = true
        poked++
    }
    fun leave() {
        playback.close()
        onClose()
    }
    LaunchedEffect(poked, controls, state.playing, menu, scrub) {
        if (controls && state.playing && menu == null && scrub == null) {
            delay(HIDE_AFTER_MS)
            controls = false
        }
    }
    LaunchedEffect(Unit) {
        var clear: Job? = null
        playback.flashes.collect { text ->
            clear?.cancel()
            toast = text
            clear = launch {
                delay(2600)
                toast = null
            }
        }
    }
    FullScreen(activity, sideways && metrics.window.let { minOf(it.width, it.height) } < 600.dp && !metrics.tv, state.playing, !panel)
    if (metrics.tv && settings.matchFrameRate) MatchRefreshRate(activity, state)
    BackHandler {
        when {
            menu != null -> menu = null
            info -> info = false
            locked -> poke()
            metrics.tv && controls && state.playing -> controls = false
            else -> leave()
        }
    }

    // ---------- gestures ----------
    val audio = remember { activity?.getSystemService(AudioManager::class.java) }
    var slider by remember { mutableStateOf<Triple<String, Float, Boolean>?>(null) } // name, value, on the left
    var added by remember { mutableStateOf<Pair<Int, Int>?>(null) } // side, seconds so far
    var fast by remember { mutableStateOf(false) }
    val actions = remember(settings) {
        object : GestureActions {
            var tapJob: Job? = null
            var addJob: Job? = null
            var volumeAt = -1f
            var from = 0L
            var moved = 0f

            override fun tap() {
                tapJob?.cancel()
                tapJob = scope.launch {
                    if (settings.doubleTapSeek) delay(250)
                    if (controls) controls = false else poke()
                }
            }

            override fun addingUp(side: Int) = side != 0 && added?.first == side

            override fun doubleTap(side: Int) {
                tapJob?.cancel()
                if (side == 0) return playback.togglePlay()
                val step = if (side < 0) settings.skipBackSec else settings.skipForwardSec
                added = side to (added?.takeIf { it.first == side }?.second ?: 0) + step
                playback.seekBy(side * step * 1000L)
                addJob?.cancel()
                addJob = scope.launch {
                    delay(600)
                    added = null
                }
            }

            override fun brightness(by: Float) {
                val window = activity?.window ?: return
                val now = window.attributes.screenBrightness.takeIf { it >= 0 }
                    ?: (android.provider.Settings.System.getInt(activity.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
                val to = (now + by).coerceIn(0.01f, 1f)
                window.attributes = window.attributes.apply { screenBrightness = to }
                slider = Triple("Brightness", to, true)
            }

            override fun volume(by: Float) {
                val a = audio ?: return
                val max = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                // the steps are coarse, so keep the exact place while the finger moves
                if (volumeAt < 0) volumeAt = a.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
                volumeAt = (volumeAt + by).coerceIn(0f, 1f)
                a.setStreamVolume(AudioManager.STREAM_MUSIC, (volumeAt * max).roundToInt(), 0)
                slider = Triple("Volume", volumeAt, false)
            }

            override fun swipeEnd() {
                volumeAt = -1f
                scope.launch {
                    delay(500)
                    slider = null
                }
            }

            override fun scrubStart() {
                from = playback.positionMs()
                moved = 0f
                poke()
                scrub = from
            }

            override fun scrub(dp: Float) {
                moved += dp
                scrub = (from + (moved * 250).toLong()).coerceIn(0, playback.state.value.durationMs) // 4 s for every 16 dp
            }

            override fun scrubEnd(cancelled: Boolean) {
                val to = scrub
                scrub = null
                if (!cancelled && to != null && kotlin.math.abs(to - from) > 1000) playback.seekTo(to)
            }

            override fun hold(on: Boolean) {
                fast = on && playback.state.value.playing
                playback.nudgeSpeed(if (fast) 2f else playback.state.value.speed)
            }

            override fun pinch(fill_: Boolean) {
                fill = fill_
                playback.flash(if (fill_) "Filling the screen" else "Fitting the screen")
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose { activity?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } } }
    }

    // ---------- keys: a TV remote, or a keyboard with the desktop app's shortcuts ----------
    val root = remember { FocusRequester() }
    val playButton = remember { FocusRequester() }
    var tvSeek by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(controls, menu, state.error) {
        if (menu == null && state.error == null) runCatching { if (controls && metrics.tv) playButton.requestFocus() else if (!controls) root.requestFocus() }
    }
    fun lookBy(ms: Long) {
        val to = ((scrub ?: playback.positionMs()) + ms).coerceIn(0, state.durationMs)
        scrub = to
        tvSeek?.cancel()
        tvSeek = scope.launch {
            delay(600)
            playback.seekTo(to)
            scrub = null
        }
    }
    fun onKey(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown) return false
        if (menu != null || state.error != null || state.askStillWatching) return false
        val repeat = e.nativeKeyEvent.repeatCount
        val times = if (e.isShiftPressed) 3 else 1
        when (e.key) {
            Key.MediaPlayPause, Key.Spacebar, Key.K -> playback.togglePlay()
            Key.MediaPlay -> if (!state.playing) playback.togglePlay()
            Key.MediaPause -> if (state.playing) playback.togglePlay()
            Key.MediaStop -> leave()
            Key.MediaNext, Key.N -> playback.playNext()
            Key.MediaPrevious -> playback.playPrevious()
            Key.MediaFastForward, Key.L -> playback.seekBy(settings.skipMs(true) * times)
            Key.MediaRewind, Key.J -> playback.seekBy(settings.skipMs(false) * times)
            Key.PageUp -> playback.stepChapter(-1)
            Key.PageDown -> playback.stepChapter(1)
            Key.M -> audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            Key.F -> fill = !fill
            Key.I -> info = !info
            Key.Z -> playback.setSubDelay(state.subDelayMs - 100)
            Key.X -> playback.setSubDelay(state.subDelayMs + 100)
            Key.DirectionLeft, Key.DirectionRight -> {
                if (controls && metrics.tv && scrub == null) return false
                val forward = e.key == Key.DirectionRight
                lookBy(if (e.isShiftPressed) settings.skipMs(forward) * times else settings.skipMs(forward, repeat))
                return true
            }
            Key.DirectionUp, Key.DirectionDown -> {
                if (controls) return false
                if (e.key == Key.DirectionUp && chapters.isNotEmpty() && metrics.tv) menu = PlayerMenu.Chapters
            }
            Key.DirectionCenter, Key.Enter -> {
                if (controls) return false
                playback.togglePlay()
            }
            else -> {
                val c = e.utf16CodePoint.toChar()
                when {
                    c in '0'..'9' && state.durationMs > 0 -> playback.seekTo(state.durationMs * (c - '0') / 10)
                    c == '<' || c == '>' -> playback.setSpeed(SPEEDS[(SPEEDS.indexOf(state.speed) + if (c == '<') -1 else 1).coerceIn(SPEEDS.indices)])
                    else -> {
                        if (controls) poked++
                        return false
                    }
                }
            }
        }
        poke()
        return true
    }

    // ---------- parts that can be skipped, and what comes next ----------
    val skippable by remember(state.segments, settings.autoSkipIntro, group.group != null) { derivedStateOf {
        val ticks = clock.value * TICKS_PER_MS
        state.segments.find { it.type in listOf("Intro", "Recap", "Preview", "Commercial") && ticks >= it.startTicks && ticks < it.endTicks - 2 * TICKS_PER_SECOND }
        ?.takeIf { it.type != "Intro" || !settings.autoSkipIntro || group.group != null }
    } }
    val upNext by remember(state.segments, state.next, state.durationMs, hideNext) { derivedStateOf {
        val left = state.durationMs - clock.value
        state.next?.takeIf { state.durationMs > 120_000 && !hideNext && (left < 30_000 || state.segments.any { s -> s.type == "Outro" && clock.value * TICKS_PER_MS >= s.startTicks }) }
    } }

    Box(Modifier.fillMaxSize().background(if (panel) Bg else Color.Black).onPreviewKeyEvent(::onKey).focusRequester(root).focusable()) {
        Column(Modifier.fillMaxSize()) {
            val videoArea = if (panel && !inPictureInPicture) Modifier.statusBarsPadding().fillMaxWidth().aspectRatio(16f / 9) else Modifier.fillMaxSize()
            Box(videoArea.background(Color.Black)) {
                VideoSurface(player?.let { (playback as? PlaybackEngine)?.built }, settings, fill, if (controls && !panel) 130f else 0f, Modifier.fillMaxSize())
                if (state.videoWidth == 0) ServerImage(graph.api.image(state.item, ImageType.Backdrop, width = 1280), Modifier.fillMaxSize().alpha(0.35f))
                if (!inPictureInPicture) {
                    Box(
                        Modifier.fillMaxSize()
                            .semantics {
                                contentDescription = "Video"
                                onClick(if (controls) "Hide controls" else "Show controls") { if (controls) controls = false else poke(); true }
                            }
                            .then(if (locked) Modifier.clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) { poke() } else Modifier.playerGestures(settings, group.group == null, actions)),
                    )
                    if (state.waiting && state.error == null) Spinner(Modifier.align(Alignment.Center))
                    slider?.let { (name, value, left) -> SwipeBar(name, value, Modifier.align(if (left) Alignment.CenterStart else Alignment.CenterEnd)) }
                    added?.let { (side, seconds) ->
                        Pill("${if (side < 0) "−" else "+"}$seconds s", Modifier.align(if (side < 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 56.dp))
                    }
                    if (fast) Pill("2× speed", Modifier.align(Alignment.TopCenter).padding(top = 24.dp))

                    androidx.compose.animation.AnimatedVisibility(controls && !locked, enter = fadeIn(tween(350)), exit = fadeOut(tween(350))) {
                        Overlay(
                            graph, state, group, clock, scrub, { scrub = it; poked++ }, chapters, trickplay, panel, playButton, sideways, fill,
                            onBack = ::leave, onMenu = { menu = it }, onLock = { locked = true; controls = false }, onRotate = { sideways = !sideways }, onFill = { fill = !fill },
                        )
                    }
                    if (locked && controls) Unlock(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 24.dp)) {
                        locked = false
                        poke()
                    }
                    if (scrub != null && !controls) Box(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(horizontal = 24.dp)) {
                        SeekBar(clock.value, state.durationMs, playback.bufferedMs(), chapters, state.segments, trickplay, scrub, settings::skipMs, {}, {})
                    }
                    if (!locked) Box(Modifier.align(Alignment.BottomEnd).then(if (panel) Modifier.padding(12.dp) else Modifier.safeDrawingPadding().padding(end = 24.dp, bottom = if (controls) 128.dp else 32.dp))) {
                        val next = upNext
                        val part = skippable
                        when {
                            next != null -> UpNext(graph, next, if (settings.autoplayNext) ({ state.durationMs - clock.value }) else null, metrics.tv && !controls, { hideNext = true }) { playback.playNext() }
                            part != null -> SkipButton("Skip ${part.type.lowercase()}", metrics.tv && !controls) { playback.seekTo(part.endTicks / TICKS_PER_MS) }
                        }
                    }
                }
            }
            if (panel && !inPictureInPicture) BelowVideo(graph, state, group) { menu = it }
        }
        if (inPictureInPicture) return@Box
        if (info) PlaybackInfo(graph, { info = false }, Modifier.safeDrawingPadding().padding(16.dp))
        toast?.let { Pill(it, Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 24.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
        state.error?.let { ErrorCard(it, { playback.retry(true) }, ::leave, Modifier.align(Alignment.Center)) }
        if (state.askStillWatching) StillWatching({ playback.stillWatching() }, ::leave, Modifier.align(Alignment.Center))
        menu?.let { m ->
            val main = activity as? MainActivity
            PlayerSheet(graph, m, state, { menu = it }, { info = true }, if (main != null && !metrics.tv) ({ main.enterSmallWindow() }) else null)
        }
    }
}

// ---------- the screen itself ----------

@Composable
private fun FullScreen(activity: Activity?, sideways: Boolean, playing: Boolean, hideBars: Boolean) {
    DisposableEffect(sideways) {
        activity?.requestedOrientation = if (sideways) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    DisposableEffect(hideBars) {
        val window = activity?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        if (hideBars) {
            bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    DisposableEffect(playing) {
        if (playing) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

/** On a TV, switches the screen to the film's own rate (24 pictures a second without judder). */
@Composable
private fun MatchRefreshRate(activity: Activity?, state: PlaybackState) {
    val rate = state.play?.source?.mediaStreams?.find { it.isVideo }?.let { it.realFrameRate ?: it.averageFrameRate }
    DisposableEffect(rate) {
        val window = activity?.window
        @Suppress("DEPRECATION")
        val display = activity?.windowManager?.defaultDisplay
        if (window != null && display != null && rate != null && rate > 0) {
            val now = display.mode
            val best = display.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
                .filter { m -> (m.refreshRate / rate).let { kotlin.math.abs(it - it.roundToInt()) < 0.01f && it >= 0.99f } }.minByOrNull { it.refreshRate }
            if (best != null && best.modeId != now.modeId) window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
        }
        onDispose { window?.attributes = window.attributes.apply { preferredDisplayModeId = 0 } }
    }
}

// ---------- pieces ----------

@Composable
private fun RoundButton(icon: ImageVector, name: String, size: Dp = 48.dp, iconSize: Dp = 24.dp, enabled: Boolean = true, tint: Color = TextMain, back: Color = Color.Transparent, modifier: Modifier = Modifier, number: Int? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier.size(size).onFocusChanged { focused = it.isFocused }.graphicsLayer { if (focused) { scaleX = 1.08f; scaleY = 1.08f } }
            .clip(CircleShape).background(if (focused) Color.White else back).clickable(enabled, role = Role.Button, onClick = onClick).alpha(if (enabled) 1f else 0.35f),
        Alignment.Center,
    ) { NumberedIcon(icon, number, name, iconSize, if (focused) Ink else tint) }
}

@Composable
private fun Pill(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.clip(Radius.Pill).background(PlayerGlass).padding(horizontal = 18.dp, vertical = 10.dp), style = Type.Button.tabular())

@Composable
private fun Spinner(modifier: Modifier) {
    // a quick seek shouldn't flash one
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(250)
        show = true
    }
    if (show) CircularProgressIndicator(modifier.size(48.dp), color = Color.White, trackColor = Color.White.copy(alpha = 0.2f))
}

@Composable
private fun SwipeBar(name: String, value: Float, modifier: Modifier) {
    Column(modifier.padding(horizontal = 40.dp).clip(Radius.Panel).background(PlayerGlass).padding(14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        Icon(if (name == "Volume") if (value == 0f) Icons.Mute else Icons.Volume else Icons.Brightness, null, Modifier.size(22.dp))
        Box(Modifier.size(6.dp, 110.dp).clip(Radius.Pill).background(Color.White.copy(alpha = 0.2f)), Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(value).background(Color.White))
        }
        Text("${(value * 100).roundToInt()}%", style = Type.Chip.tabular())
    }
}

@Composable
private fun MethodBadge(state: PlaybackState) {
    val play = state.play ?: return
    val (text, color, back) = when {
        play.downloadId != null -> Triple("Downloaded", Good, GoodSoft)
        play.method == PlayMethod.DirectPlay -> Triple("Direct Play", Good, GoodSoft)
        play.method == PlayMethod.DirectStream -> Triple("Direct Stream", Good, GoodSoft)
        play.audioOnly -> Triple("Direct video · audio converted", AccentText, AccentSoft)
        else -> Triple("Transcoding", Warn, WarnSoft)
    }
    Text(text, Modifier.clip(Radius.Chip).background(back).padding(horizontal = 8.dp, vertical = 4.dp), color, style = Type.Chip, maxLines = 1)
}

@Composable
private fun GroupBadge(group: Together.State) {
    val g = group.group ?: return
    Text(if (group.waiting) "Waiting for everyone" else "Together · ${g.participants.size.coerceAtLeast(1)}", Modifier.clip(Radius.Chip).background(AccentSoft).padding(horizontal = 8.dp, vertical = 4.dp), AccentText, style = Type.Chip, maxLines = 1)
}

/** Something that shows the time: rebuilt by itself, not with everything around it. */
@Composable
private fun OnClock(content: @Composable () -> Unit) = content()

private fun titleOf(item: Item?) = if (item?.type == "Episode") item.seriesName ?: item.name else item?.name.orEmpty()
private fun subtitleOf(item: Item?) = if (item?.type == "Episode") "${episodeLabel(item)} · ${item.name}" else item?.productionYear?.toString().orEmpty()

@Composable
private fun Overlay(
    graph: Graph, state: PlaybackState, group: Together.State, clock: State<Long>, scrub: Long?, onScrub: (Long?) -> Unit,
    chapters: List<app.manubrium.android.player.ChapterMark>, trickplay: Trickplay?, panel: Boolean, playButton: FocusRequester, sideways: Boolean, fill: Boolean,
    onBack: () -> Unit, onMenu: (PlayerMenu) -> Unit, onLock: () -> Unit, onRotate: () -> Unit, onFill: () -> Unit,
) {
    val playback = graph.playback
    val metrics = LocalMetrics.current
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    val streams = state.play?.source?.mediaStreams.orEmpty()
    val edge = if (panel) 8.dp else if (metrics.tv) 48.dp else 24.dp
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.75f), 0.3f to Color.Transparent, 0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f)))
            .then(if (panel) Modifier else Modifier.windowInsetsPadding(WindowInsets.displayCutout)).padding(horizontal = edge),
    ) {
        Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(top = if (panel) 4.dp else 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            RoundButton(Icons.Back, "Back", onClick = onBack)
            Column(Modifier.weight(1f)) {
                if (!panel) {
                    Text(titleOf(state.item), style = Type.PanelTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitleOf(state.item), color = Muted, style = Type.CardSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!panel) {
                GroupBadge(group)
                MethodBadge(state)
            }
            if (!metrics.tv) RoundButton(Icons.Lock, "Lock the screen", onClick = onLock)
        }
        Row(Modifier.align(Alignment.Center), Arrangement.spacedBy(if (panel) 28.dp else 48.dp), Alignment.CenterVertically) {
            RoundButton(Icons.Replay, "Back ${settings.skipBackSec} seconds", 56.dp, 32.dp, number = settings.skipBackSec) { playback.seekBy(settings.skipMs(false)) }
            RoundButton(if (state.playing) Icons.Pause else Icons.Play, if (state.playing) "Pause" else "Play", if (panel) 60.dp else 72.dp, 34.dp, back = Color.White.copy(alpha = 0.14f), modifier = Modifier.focusRequester(playButton)) { playback.togglePlay() }
            RoundButton(Icons.Forward, "Forward ${settings.skipForwardSec} seconds", 56.dp, 32.dp, number = settings.skipForwardSec) { playback.seekBy(settings.skipMs(true)) }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().widthIn(max = 1200.dp).padding(bottom = if (panel) 0.dp else 12.dp)) {
            var left by rememberSaveable { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                OnClock { Text(clock(scrub ?: clock.value), style = Type.Meta.tabular()) }
                Box(Modifier.weight(1f)) { OnClock { SeekBar(clock.value, state.durationMs, playback.bufferedMs(), chapters, state.segments, trickplay, scrub, settings::skipMs, onScrub, playback::seekTo) } }
                OnClock { Text(if (left) "−" + clock(state.durationMs - (scrub ?: clock.value)) else clock(state.durationMs), Modifier.clickable(onClickLabel = "Switch between total and remaining time") { left = !left }.padding(vertical = 12.dp), Muted, style = Type.Meta.tabular()) }
                if (panel) RoundButton(Icons.Rotate, "Turn sideways", onClick = onRotate)
            }
            if (!panel) Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    RoundButton(Icons.Subtitles, "Subtitles", enabled = streams.any { it.isSubtitle }, tint = if (state.subIndex != -1) TextMain else Muted) { onMenu(PlayerMenu.Subtitles) }
                    RoundButton(Icons.Audio, "Audio", enabled = streams.count { it.isAudio } > 1) { onMenu(PlayerMenu.Audio) }
                    if (chapters.isNotEmpty()) RoundButton(Icons.Chapters, "Chapters") { onMenu(PlayerMenu.Chapters) }
                    if (group.group == null) Text(
                        speedLabel(state.speed),
                        Modifier.clip(Radius.Pill).clickable(onClickLabel = "Playback speed") { onMenu(PlayerMenu.Speed) }.padding(horizontal = 12.dp, vertical = 14.dp), if (state.speed == 1f) TextMain else Accent, style = Type.Button,
                    )
                    RoundButton(Icons.Gauge, "Quality") { onMenu(PlayerMenu.Quality) }
                    RoundButton(Icons.More, "More") { onMenu(PlayerMenu.More) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (state.durationMs > 0 && !metrics.compact) OnClock { Text("Ends ${endsAt(((state.durationMs - clock.value) / state.speed).toLong())}", color = Dim, style = Type.CardSub) }
                    if (state.next != null) RoundButton(Icons.SkipNext, "Next episode") { playback.playNext() }
                    if (!metrics.tv) {
                        RoundButton(if (fill) Icons.ExitFullscreen else Icons.Fullscreen, if (fill) "Fit the screen" else "Fill the screen", onClick = onFill)
                        RoundButton(Icons.Rotate, if (sideways) "Let the video turn" else "Keep sideways", onClick = onRotate)
                    }
                }
            }
        }
    }
}

/** Upright phones: the title, buttons and chapters or episodes under the video. */
@Composable
private fun BelowVideo(graph: Graph, state: PlaybackState, group: Together.State, onMenu: (PlayerMenu) -> Unit) {
    val item = state.item
    val streams = state.play?.source?.mediaStreams.orEmpty()
    val episodes by produceState(emptyList<Item>(), item?.seasonId) {
        val series = item?.seriesId ?: return@produceState
        value = quietly { graph.api.episodes(series, item.seasonId).items } ?: emptyList()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Column {
            Text(titleOf(item), style = Type.Heading)
            Text(subtitleOf(item), color = Muted, style = Type.Meta)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MethodBadge(state)
            GroupBadge(group)
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            @Composable
            fun Action(icon: ImageVector, name: String, enabled: Boolean = true, menu: PlayerMenu) = Column(
                Modifier.clip(Radius.Field).clickable(enabled, role = Role.Button) { onMenu(menu) }.alpha(if (enabled) 1f else 0.35f).padding(8.dp).widthIn(min = 48.dp),
                Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
            ) {
                Icon(icon, null, Modifier.size(24.dp))
                Text(name, color = Muted, style = Type.Chip)
            }
            Action(Icons.Subtitles, "Subtitles", streams.any { it.isSubtitle }, PlayerMenu.Subtitles)
            Action(Icons.Audio, "Audio", streams.count { it.isAudio } > 1, PlayerMenu.Audio)
            Action(Icons.Chapters, "Chapters", chaptersOf(item).isNotEmpty(), PlayerMenu.Chapters)
            Action(Icons.Gauge, "Quality", menu = PlayerMenu.Quality)
            Action(Icons.More, "More", menu = PlayerMenu.More)
        }
        for (e in episodes) {
            val current = e.id == item?.id
            Row(
                Modifier.fillMaxWidth().clip(Radius.Thumb).background(if (current) Selected else Color.Transparent)
                    .clickable(!current) { if (group.group != null) graph.together.play(listOf(e.id)) else graph.playback.open(PlayRequest(e.id, e.userData?.playbackPositionTicks ?: 0)) }.padding(8.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                ServerImage(graph.api.image(e, width = 320), Modifier.width(112.dp).aspectRatio(16f / 9).clip(Radius.Field))
                Column {
                    Text("${e.indexNumber ?: ""}. ${e.name}", style = Type.CardTitle, maxLines = 2)
                    Text(if (current) "Playing" else runtime(e.runTimeTicks), color = if (current) Accent else Dim, style = Type.CardSub)
                }
            }
        }
    }
}

@Composable
private fun SkipButton(text: String, focus: Boolean, onClick: () -> Unit) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(focus) { if (focus) runCatching { requester.requestFocus() } }
    Row(
        Modifier.focusRequester(requester).clip(Radius.Pill).background(PlayerGlass).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 20.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Text(text, style = Type.Button)
        Icon(Icons.SkipNext, null, Modifier.size(18.dp))
    }
}

@Composable
private fun UpNext(graph: Graph, item: Item, remainingMs: (() -> Long)?, focus: Boolean, onHide: () -> Unit, onPlay: () -> Unit) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(focus) { if (focus) runCatching { requester.requestFocus() } }
    Row(Modifier.widthIn(max = 360.dp).clip(Radius.Panel).background(PlayerGlass).padding(12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        ServerImage(graph.api.image(item, width = 400), Modifier.width(120.dp).aspectRatio(16f / 9).clip(Radius.Field))
        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
            OnClock { Text("Up next" + (remainingMs?.invoke()?.takeIf { it > 0 }?.let { " · ${it / 1000 + 1}s" } ?: ""), color = Dim, style = Type.CardSub.tabular()) }
            Text(listOf(episodeLabel(item), item.name).filter { it.isNotEmpty() }.joinToString(" · "), style = Type.CardTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Button(onPlay, Modifier.height(40.dp).focusRequester(requester)) { Text("Play now", style = Type.CardTitle) }
        }
        RoundButton(Icons.Close, "Hide", 40.dp, 18.dp, onClick = onHide)
    }
}

/** Held, not tapped, so a pocket or a child doesn't open it. */
@Composable
private fun Unlock(modifier: Modifier, onUnlock: () -> Unit) {
    Row(
        modifier.clip(Radius.Pill).background(PlayerGlass).then(Modifier.semantics { onClick("Unlock") { onUnlock(); true } })
            .pointerInputHold(600, onUnlock).padding(horizontal = 22.dp, vertical = 14.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Icon(Icons.Lock, null, Modifier.size(20.dp))
        Text("Hold to unlock", style = Type.Button)
    }
}


@Composable
private fun MessageCard(title: String, text: String?, modifier: Modifier, buttons: @Composable RowScope.() -> Unit) {
    Column(modifier.padding(24.dp).widthIn(max = 420.dp).clip(Radius.Dialog).background(Sheet).padding(24.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
        Text(title, style = Type.Heading)
        text?.let { Text(it, color = Muted, style = Type.Meta, textAlign = TextAlign.Center) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), content = buttons)
    }
}

@Composable
private fun ErrorCard(message: String, onTranscode: () -> Unit, onBack: () -> Unit, modifier: Modifier) = MessageCard("Playback failed", message, modifier) {
    FocusedButton("Try transcoding", onTranscode)
    FilledTonalButton(onBack) { Text("Go back") }
}

@Composable
private fun StillWatching(onYes: () -> Unit, onStop: () -> Unit, modifier: Modifier) = MessageCard("Are you still watching?", null, modifier) {
    FocusedButton("Keep watching", onYes)
    FilledTonalButton(onStop) { Text("Stop") }
}

@Composable
private fun FocusedButton(text: String, onClick: () -> Unit) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    Button(onClick, Modifier.focusRequester(requester)) { Text(text) }
}
