package app.manubrium.android.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.manubrium.android.BuildConfig
import app.manubrium.android.core.*
import app.manubrium.android.ui.canLock
import app.manubrium.android.ui.components.*
import app.manubrium.android.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val LANGUAGES = listOf(
    "" to "File default", "eng" to "English", "spa" to "Spanish", "jpn" to "Japanese", "hin" to "Hindi", "tel" to "Telugu", "tam" to "Tamil", "kor" to "Korean",
    "chi" to "Chinese", "fre" to "French", "ger" to "German", "ita" to "Italian", "por" to "Portuguese", "rus" to "Russian", "ara" to "Arabic",
)
private val SUB_MODES = listOf("always" to "Always on", "smart" to "Only when audio isn't my language", "forced" to "Forced only (signs & foreign parts)", "off" to "Off")
private val BITRATES = listOf(
    0L to "Unlimited (prefer Direct Play)", 120_000_000L to "120 Mbps", 80_000_000L to "80 Mbps", 40_000_000L to "40 Mbps", 20_000_000L to "20 Mbps",
    10_000_000L to "10 Mbps", 4_000_000L to "4 Mbps", 1_500_000L to "1.5 Mbps",
)
private val LIBRARIES = listOf(
    "AndroidX, Jetpack Compose and Media3" to "Apache License 2.0", "Kotlin, coroutines and serialization" to "Apache License 2.0", "OkHttp" to "Apache License 2.0", "Coil" to "Apache License 2.0",
    "ass-android" to "MIT License", "libass" to "ISC License", "Jellyfin's FFmpeg decoder for Media3" to "GPL-3.0", "Google Cast SDK" to "Android Software Development Kit License",
)

private class Group(val title: String, val content: @Composable () -> Unit)

@Composable
fun SettingsScreen(graph: Graph) {
    val m = LocalMetrics.current
    val context = LocalContext.current
    val s by graph.settings.flow.collectAsStateWithLifecycle()
    val update by graph.updates.state.collectAsStateWithLifecycle()
    val caps = remember { graph.device.capabilities() }
    fun set(change: Settings.() -> Settings) = graph.settings.update(change)
    LaunchedEffect(Unit) { if (s.checkUpdates) quietly { graph.updates.check() } }
    fun plays(name: String) = caps.any { it.first.startsWith(name, ignoreCase = true) && it.second }

    val groups = buildList {
        add(Group("Languages") {
            Select("Audio language", LANGUAGES, s.audioLang, "Picked automatically when a video starts, if the file has it.") { set { copy(audioLang = it) } }
            Select("Subtitle language", LANGUAGES, s.subLang) { set { copy(subLang = it) } }
            Select("Subtitles", SUB_MODES, s.subMode, "If there are none in your language, subtitles stay off.") { set { copy(subMode = it) } }
        })
        add(Group("Playback") {
            Select("Maximum streaming quality", BITRATES, s.maxBitrate, "Anything above this limit gets transcoded by the server.") { set { copy(maxBitrate = it) } }
            if (!m.tv) Select("Quality on mobile data", BITRATES, s.maxBitrateMobile, "The same limit, for when you're away from Wi-Fi.") { set { copy(maxBitrateMobile = it) } }
            Label("Stream buffer size", "How much video to download ahead of what you're watching, held in memory.")
            Box(Modifier.padding(horizontal = 16.dp)) {
                ChoiceChips(listOf(0 to "Auto", 50 to "50 MB", 100 to "100 MB", 200 to "200 MB"), listOf(s.streamBufferMB)) { set { copy(streamBufferMB = it) } }
            }
            Switch("Allow HEVC (H.265)", s.allowHevc, if (caps.isEmpty() || plays("HEVC")) null else "Not supported by this device.") { set { copy(allowHevc = it) } }
            Switch("Allow AV1", s.allowAv1, if (caps.isEmpty() || plays("AV1")) null else "Not supported by this device.") { set { copy(allowAv1 = it) } }
            Switch("Decode more audio formats", s.softwareAudio, "Plays DTS, TrueHD and others in the app, so the server doesn't have to convert them.") { set { copy(softwareAudio = it) } }
            Switch("Send surround sound untouched", s.audioPassthrough, "For a receiver or soundbar that decodes it itself.") { set { copy(audioPassthrough = it) } }
            Switch("Match the video's frame rate", s.matchFrameRate, "Smoother movement on screens that can change their refresh rate.") { set { copy(matchFrameRate = it) } }
            Switch("Autoplay next episode", s.autoplayNext) { set { copy(autoplayNext = it) } }
            Select("Ask if you're still watching", listOf(0 to "Never", 2 to "After 2 episodes", 3 to "After 3 episodes", 5 to "After 5 episodes", 8 to "After 8 episodes"), s.stillWatchingAfter, "When episodes play one after another without a touch.") { set { copy(stillWatchingAfter = it) } }
            Switch("Skip intros automatically", s.autoSkipIntro, "Uses the server's media segments (Jellyfin 10.10+).") { set { copy(autoSkipIntro = it) } }
            Switch("Skip credits automatically", s.autoSkipOutro, "Goes to the next episode when the credits start.") { set { copy(autoSkipOutro = it) } }
        })
        if (!m.tv) add(Group("Player") {
            if (m.compact || m.short) Switch("Turn videos sideways", s.landscapePlayer) { set { copy(landscapePlayer = it) } }
            Switch("Swipe for brightness and volume", s.swipeControls, "Up and down on the left for brightness, on the right for volume.") { set { copy(swipeControls = it) } }
            Switch("Hold for 2× speed", s.holdForSpeed) { set { copy(holdForSpeed = it) } }
            Switch("Pinch to fill the screen", s.pinchToFill) { set { copy(pinchToFill = it) } }
            Switch("Double-tap to seek", s.doubleTapSeek) { set { copy(doubleTapSeek = it) } }
            SkipRows(s, ::set)
            Switch("Keep playing in a small window", s.pictureInPicture, "When you leave the app while something plays.") { set { copy(pictureInPicture = it) } }
            Switch("Keep the sound going", s.backgroundAudio, "Goes on without the picture when you leave the app.") { set { copy(backgroundAudio = it) } }
        }) else add(Group("Player") { SkipRows(s, ::set) })
        add(Group("Subtitle style") {
            SubtitlePreview(s)
            Range("Size", s.subtitleSize, 60..180, 10) { set { copy(subtitleSize = it) } }
            Select("Color", listOf("white" to "White", "yellow" to "Yellow", "green" to "Green", "grey" to "Grey"), s.subtitleColor) { set { copy(subtitleColor = it) } }
            Select("Background", listOf("none" to "None", "soft" to "Soft", "solid" to "Solid black"), s.subtitleBox) { set { copy(subtitleBox = it) } }
            Range("Raise from the bottom", s.subtitleRaise, 0..30, 1) { set { copy(subtitleRaise = it) } }
            Switch("Use the video's own styling", s.styledSubs, "Shows ASS subtitles (common in anime) with their original fonts, colors and positions. The style above applies to the rest.") { set { copy(styledSubs = it) } }
        })
        if (!m.tv) add(Group("Downloads") {
            Switch("Only on Wi-Fi", s.downloadOnWifiOnly) { set { copy(downloadOnWifiOnly = it) } }
            FolderRow(graph, s)
            Switch("Smart downloads", s.smartDownloads, "When you finish a downloaded episode, deletes it and gets the next ones.") { set { copy(smartDownloads = it) } }
            if (s.smartDownloads) Select("Episodes to keep ready", (1..5).map { it to if (it == 1) "1 episode" else "$it episodes" }, s.smartDownloadCount) { set { copy(smartDownloadCount = it) } }
        })
        add(Group("Devices") {
            Switch("Allow control from other devices", s.remoteControl, "Use Jellyfin on another device as a remote: pick Manubrium from its cast menu.") { set { copy(remoteControl = it) } }
            QuickConnectRow(graph)
        })
        add(Group("App") {
            // a phone without a fingerprint or screen lock has nothing to unlock with
            if (s.appLock || remember { canLock(context) }) Switch("Lock Manubrium", s.appLock, "Asks for your fingerprint, face or screen lock when you open it.") { set { copy(appLock = it) } }
            if (!m.tv) AlertsRow(s) { set { copy(newEpisodeAlerts = it) } }
            Switch("Reduce motion", s.reduceMotion, "Plain cuts instead of movement and fades.") { set { copy(reduceMotion = it) } }
        })
        if (caps.isNotEmpty()) add(Group("Decoder support") {
            Label(null, "What this device can direct play. Formats not listed are transcoded by the server.")
            FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                for ((name, ok) in caps) Box(Modifier.semantics(mergeDescendants = true) { if (!ok) stateDescription = "not supported" }) { Chip(name, if (ok) ChipKind.Good else ChipKind.Off) }
            }
        })
        if (update != Updates.State.Failed) add(Group("Updates") { UpdateRows(graph, update, s) { set { copy(checkUpdates = it) } } })
        add(Group("About") {
            graph.api.account?.let { a -> Label(null, "Manubrium ${BuildConfig.VERSION_NAME} · Signed in as ${a.userName} on ${a.serverName} (${a.server})") }
            var open by remember { mutableStateOf(false) }
            LinkRow("Open source licenses", "Manubrium is free software under the GPL-3.0.") { open = true }
            if (open) BottomSheet({ open = false }, "Open source licenses") { for ((name, license) in LIBRARIES) Label(name, license, Modifier.padding(horizontal = 4.dp)) }
        })
    }

    val back = if (m.tv) null else ({ graph.navigator.back() })
    if (m.wide) {
        var open by rememberSaveable { mutableStateOf("Languages") }
        val group = groups.find { it.title == open } ?: groups.first()
        Row(Modifier.fillMaxSize().padding(horizontal = m.side), Arrangement.spacedBy(32.dp)) {
            Column(Modifier.width(280.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(pagePadding())) {
                ScreenTitle("Settings", Modifier.padding(bottom = 16.dp), onBack = back)
                for (g in groups) Box(
                    Modifier.fillMaxWidth().then(if (g === groups.first()) Modifier.firstFocus() else Modifier).tap(press = 1f, role = Role.Tab) { open = g.title }
                        .background(if (g.title == group.title) Selected else Color.Transparent).heightIn(min = 48.dp).padding(horizontal = 16.dp)
                        .semantics { selected(g.title == group.title) },
                    Alignment.CenterStart,
                ) { Text(g.title, color = if (g.title == group.title) TextMain else Muted, style = Type.Button) }
            }
            androidx.compose.runtime.key(group.title) {
                Column(Modifier.weight(1f, false).widthIn(max = 720.dp).verticalScroll(rememberScrollState()).padding(pagePadding(24.dp))) { PanelBox(group.title) { group.content() } }
            }
        }
    } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pagePadding()).padding(horizontal = m.side), Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally) {
        ScreenTitle("Settings", Modifier.widthIn(max = 720.dp), onBack = back)
        for (g in groups) PanelBox(g.title, Modifier.widthIn(max = 720.dp)) { g.content() }
    }
}

private fun androidx.compose.ui.semantics.SemanticsPropertyReceiver.selected(on: Boolean) {
    this[androidx.compose.ui.semantics.SemanticsProperties.Selected] = on
}

// ---------- kinds of rows ----------

@Composable
private fun Label(title: String?, hint: String?, modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(2.dp)) {
        if (title != null) Text(title, style = Type.Body)
        if (hint != null) Text(hint, color = Dim, style = Type.CardSub)
    }
}

@Composable
private fun Switch(title: String, on: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().tap(press = 1f, role = Role.Switch) { onChange(!on) }.semantics { toggleableState = ToggleableState(on) }.heightIn(min = 52.dp).padding(end = 16.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Label(title, hint, Modifier.weight(1f))
        Box(Modifier.size(52.dp, 32.dp).clip(CircleShape).background(if (on) Accent else Surface2).then(if (on) Modifier else Modifier.border(2.dp, ControlLine, CircleShape)).padding(horizontal = 5.dp), if (on) Alignment.CenterEnd else Alignment.CenterStart) {
            Box(Modifier.size(if (on) 22.dp else 18.dp).clip(CircleShape).background(if (on) Ink else Muted), Alignment.Center) { if (on) Icon(Icons.Check, null, Modifier.size(13.dp), Accent) }
        }
    }
}

@Composable
private fun LinkRow(title: String, hint: String?, value: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().tap(press = 1f, onClick = onClick).heightIn(min = 52.dp).padding(end = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Label(title, hint)
            if (value != null) Text(value, Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp), AccentText, style = Type.Meta)
        }
        Icon(Icons.Next, null, Modifier.size(18.dp), Dim)
    }
}

@Composable
private fun <T> Select(title: String, options: List<Pair<T, String>>, value: T, hint: String? = null, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    LinkRow(title, hint, options.find { it.first == value }?.second ?: "$value") { open = true }
    if (open) BottomSheet({ open = false }, title) {
        for ((id, label) in options) SheetRow(label, { open = false; onPick(id) }, if (id == value) Modifier.firstFocus() else Modifier, selected = id == value)
    }
}

@Composable
private fun Range(title: String, value: Int, range: IntRange, step: Int, onPick: (Int) -> Unit) {
    var at by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.clearAndSetSemantics {}) {
            Text(title, Modifier.weight(1f), style = Type.Body)
            Text("${at.roundToInt()}%", color = Dim, style = Type.Meta)
        }
        Slider(
            at, { at = it; onPick((it / step).roundToInt() * step) }, Modifier.semantics { contentDescription = title; stateDescription = "${at.roundToInt()} percent" },
            valueRange = range.first.toFloat()..range.last.toFloat(), steps = (range.last - range.first) / step - 1, colors = sliderColors(),
        )
    }
}

@Composable
private fun SkipRows(s: Settings, set: (Settings.() -> Settings) -> Unit) {
    val m = LocalMetrics.current
    val times = listOf(5, 10, 15, 20, 30, 45, 60).map { it to "$it seconds" }
    Select("Skip back", times, s.skipBackSec, if (m.tv) "How far the back button and the left arrow go." else "How far the back button, a double tap on the left and the left arrow key go.") { set { copy(skipBackSec = it) } }
    Select("Skip forward", times, s.skipForwardSec, if (m.tv) "How far the forward button and the right arrow go." else "How far the forward button, a double tap on the right and the right arrow key go.") { set { copy(skipForwardSec = it) } }
}

@Composable
private fun SubtitlePreview(s: Settings) {
    val color = when (s.subtitleColor) {
        "yellow" -> Color(0xFFFFE45C)
        "green" -> Color(0xFF7CF29A)
        "grey" -> Color(0xFFC9CCD6)
        else -> Color.White
    }
    val box = when (s.subtitleBox) {
        "none" -> Color.Transparent
        "solid" -> Color.Black
        else -> Color(0x99000000)
    }
    val back = androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF39406B), Color(0xFF6B4A6E)))
    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().height(130.dp).clip(Radius.Field).background(back).clearAndSetSemantics {}, Alignment.BottomCenter) {
        // drawn at a fixed size, like the real ones: they have their own size setting
        val size = with(androidx.compose.ui.platform.LocalDensity.current) { (18 * s.subtitleSize / 100f).dp.toSp() }
        Text(
            "This is how subtitles will look.", Modifier.padding(bottom = 12.dp + (s.subtitleRaise * 1.3f).dp).background(box, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
            color, style = Type.PanelTitle.copy(fontSize = size, lineHeight = 1.25f.sp * size.value, shadow = androidx.compose.ui.graphics.Shadow(Color.Black, blurRadius = 6f)), maxLines = 2,
        )
    }
}

// ---------- rows that do something ----------

@Composable
private fun FolderRow(graph: Graph, s: Settings) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    fun use(uri: String?) {
        graph.settings.update { it.copy(downloadFolder = uri) }
        graph.downloads.useFolder(uri)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // or access would end when the app closes
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            .onSuccess { use(uri.toString()) }.onFailure { graph.notice("That folder can't be used. Pick another one.") }
    }
    val name = s.downloadFolder?.let { it.toUri().lastPathSegment?.substringAfterLast(':')?.ifEmpty { null } ?: "SD card" } ?: "This app's own storage"
    LinkRow("Save to", "New downloads go there. Finished ones stay where they are.", name) { open = true }
    if (open) BottomSheet({ open = false }, "Save to") {
        SheetRow("This app's own storage", { open = false; use(null) }, hint = "Removed with the app", selected = s.downloadFolder == null)
        SheetRow("Choose a folder", { open = false; runCatching { pick.launch(null) }.onFailure { graph.notice("This device has no folder picker.") } }, hint = "For example on an SD card", selected = s.downloadFolder != null)
    }
}

@Composable
private fun QuickConnectRow(graph: Graph) {
    var asking by remember { mutableStateOf(false) }
    LinkRow("Approve a Quick Connect code", "Signs another device in as you, with the code it shows.") { asking = true }
    if (asking) AskText("Quick Connect code", "Approve", { asking = false }, placeholder = "123456", keyboard = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done)) { code ->
        graph.scope.launch {
            val text = try {
                if (graph.api.quickConnectApprove(code.filter { it.isLetterOrDigit() })) "That device is signed in as ${graph.api.account?.userName}." else "That code did not work. Check it and try again."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when ((e as? ServerException)?.status) {
                    null -> "Could not reach your server."
                    401, 403 -> "Quick Connect is turned off on this server."
                    else -> "That code did not work. Check it and try again."
                }
            }
            graph.notice(text)
        }
    }
}

@Composable
private fun AlertsRow(s: Settings, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onChange(it) }
    Switch("New episode alerts", s.newEpisodeAlerts, "A notification when a show you watch gets a new episode.") { on ->
        if (on && !notificationsAllowed(context)) ask.launch(android.Manifest.permission.POST_NOTIFICATIONS) else onChange(on)
    }
}

@Composable
private fun UpdateRows(graph: Graph, state: Updates.State, s: Settings, onAuto: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val here = BuildConfig.VERSION_NAME
    val text = when (state) {
        Updates.State.Idle -> "You have version $here."
        Updates.State.Checking -> "Checking…"
        Updates.State.Current -> "You have the newest version ($here)."
        is Updates.State.Available -> "Version ${state.version} is out. You have $here."
        Updates.State.Failed -> "Could not check for updates. Try again later."
    }
    Label(text, null, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Box(Modifier.padding(horizontal = 16.dp)) {
        if (state is Updates.State.Available) AppButton("Download update", { graph.openWeb(context, state.url) }, kind = ButtonKind.Primary, small = true)
        else AppButton("Check for updates", { scope.launch { quietly { graph.updates.check() } } }, small = true, enabled = state != Updates.State.Checking)
    }
    Switch("Check automatically", s.checkUpdates, "Asks GitHub for the latest version number. Nothing about you or your server is sent.", onAuto)
}
