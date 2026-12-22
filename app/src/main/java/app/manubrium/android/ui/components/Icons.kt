package app.manubrium.android.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The desktop app's icons, and a few more drawn the same way. Tint them with Icon(). */
object Icons {
    val Play = fill("Play", "M7 4.5v15a1 1 0 0 0 1.5.86l12.5-7.5a1 1 0 0 0 0-1.72L8.5 3.64A1 1 0 0 0 7 4.5z")
    val Pause = fill("Pause", "M6 4h4v16H6zM14 4h4v16h-4z")
    val Back = stroke("Back", "M15 18l-6-6 6-6")
    val Next = stroke("Next", "M9 18l6-6-6-6")
    val Search = stroke("Search", "M4 11a7 7 0 1 0 14 0a7 7 0 1 0 -14 0zM21 21l-4.3-4.3")
    val Home = stroke("Home", "M3 11l9-7 9 7v9a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z")
    val Settings = stroke("Settings", "M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0zM19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z")
    val Heart = stroke("Heart", "M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1-1.1a5.5 5.5 0 0 0-7.8 7.8l1 1.1L12 21l7.8-7.5 1-1.1a5.5 5.5 0 0 0 0-7.8z")
    val Check = stroke("Check", "M20 6L9 17l-5-5")
    val Download = stroke("Download", "M12 3v12M7 10l5 5 5-5M4 20h16")
    val Chapters = stroke("Chapters", "M4 6h10M4 12h10M4 18h10M19 6h1M19 12h1M19 18h1")
    val Close = stroke("Close", "M6 6l12 12M18 6L6 18")
    val Bookmark = stroke("Bookmark", "M6 3h12v18l-6-4.5L6 21z")
    val Filter = stroke("Filter", "M4 6h16M7 12h10M10 18h4")
    val Sort = stroke("Sort", "M7 4v16M7 20l-3-3M7 20l3-3M17 20V4M17 4l-3 3M17 4l3 3")
    val Users = stroke("Users", "M5.5 8a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0zM2.5 20a6.5 6.5 0 0 1 13 0M16 4.7a3.5 3.5 0 0 1 0 6.6M18 14.2a6.5 6.5 0 0 1 3.5 5.8")
    val Plus = stroke("Plus", "M12 5v14M5 12h14")
    val Info = stroke("Info", "M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0zM12 16v-4M12 8h.01")
    val Volume = stroke("Volume", "M11 5L6 9H2v6h4l5 4zM15.5 8.5a5 5 0 0 1 0 7M19 5a10 10 0 0 1 0 14")
    val Mute = stroke("Mute", "M11 5L6 9H2v6h4l5 4zM23 9l-6 6M17 9l6 6")
    val Fullscreen = stroke("Fullscreen", "M8 3H5a2 2 0 0 0-2 2v3M21 8V5a2 2 0 0 0-2-2h-3M3 16v3a2 2 0 0 0 2 2h3M16 21h3a2 2 0 0 0 2-2v-3")
    val ExitFullscreen = stroke("ExitFullscreen", "M8 3v3a2 2 0 0 1-2 2H3M21 8h-3a2 2 0 0 1-2-2V3M3 16h3a2 2 0 0 1 2 2v3M16 21v-3a2 2 0 0 1 2-2h3")
    val Subtitles = stroke("Subtitles", "M4 5h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2zM7 15h4M15 15h2M7 11h2M13 11h4")
    val Audio = stroke("Audio", "M3 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0zM15 16a3 3 0 1 0 6 0a3 3 0 1 0 -6 0zM9 18V5l12-2v13")
    val Gauge = stroke("Gauge", "M12 14l4-4M3.3 19a10 10 0 1 1 17.4 0")
    val Replay = stroke("Replay", "M3 12a9 9 0 1 0 3-6.7L3 8M3 3v5h5")
    val Forward = stroke("Forward", "M21 12a9 9 0 1 1-3-6.7L21 8M21 3v5h-5")
    val SkipNext = fill("SkipNext", "M5 4.5v15a1 1 0 0 0 1.5.86L17 14v5.5h2v-15h-2V10L6.5 3.64A1 1 0 0 0 5 4.5z")
    val Logout = stroke("Logout", "M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4M16 17l5-5-5-5M21 12H9")
    val Star = fill("Star", "M12 2l3.1 6.3 6.9 1-5 4.9 1.2 6.8L12 17.8 5.8 21l1.2-6.8-5-4.9 6.9-1z")
    val Bolt = fill("Bolt", "M13 2L3 14h7l-1 8 10-12h-7z")
    val Cast = stroke("Cast", "M3 8V6a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-5M3 12a8 8 0 0 1 8 8M3 16a4 4 0 0 1 4 4M3 20h.01")
    val Lock = stroke("Lock", "M6 11h12a1 1 0 0 1 1 1v8a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1v-8a1 1 0 0 1 1-1zM8 11V7a4 4 0 0 1 8 0v4")
    val Rotate = stroke("Rotate", "M4 9a8 8 0 0 1 14-3l2 2M20 3v5h-5M20 15a8 8 0 0 1-14 3l-2-2M4 21v-5h5")
    val Brightness = stroke("Brightness", "M8 12a4 4 0 1 0 8 0a4 4 0 1 0-8 0zM12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.4 1.4M17.6 17.6L19 19M5 19l1.4-1.4M17.6 6.4L19 5")
    val SmallWindow = stroke("SmallWindow", "M21 10V6a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h5M14 14h6a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1h-6a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1z")
    val Library = stroke("Library", "M4 4v16M9 4v16M14 5l5 15")
    val Devices = stroke("Devices", "M4 5h13a1 1 0 0 1 1 1v3M3 17h9M4 5a1 1 0 0 0-1 1v11M15 11h5a1 1 0 0 1 1 1v8a1 1 0 0 1-1 1h-5a1 1 0 0 1-1-1v-8a1 1 0 0 1 1-1z")
    val More = stroke("More", "M5 12h.01M12 12h.01M19 12h.01")
    val Timer = stroke("Timer", "M4 14a8 8 0 1 0 16 0a8 8 0 1 0-16 0zM12 14V9M9 2h6")
    val Chart = stroke("Chart", "M4 20h16M7 16v-5M12 16V6M17 16v-8")
    val Trash = stroke("Trash", "M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v5M14 11v5")
    val Playlist = stroke("Playlist", "M4 6h12M4 11h12M4 16h7M16 14v6l4-3z")
    val Shuffle = stroke("Shuffle", "M3 6h3l11 12h4M3 18h3l3.5-4M14 9l3-3h4M18 3l3 3-3 3M18 15l3 3-3 3")
    val Clock = stroke("Clock", "M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0zM12 7v5l3 2")
    val Down = stroke("Down", "M6 9l6 6 6-6")
    val Fit = stroke("Fit", "M4 6h16v12H4zM8 12h8M8 12l2-2M8 12l2 2M16 12l-2-2M16 12l-2 2")

    val HeartFull = fill("HeartFull", "M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1-1.1a5.5 5.5 0 0 0-7.8 7.8l1 1.1L12 21l7.8-7.5 1-1.1a5.5 5.5 0 0 0 0-7.8z")
    val BookmarkFull = fill("BookmarkFull", "M6 3h12v18l-6-4.5L6 21z")
    val Up = stroke("Up", "M6 15l6-6 6 6")
    val Mic = stroke("Mic", "M12 3a3 3 0 0 1 3 3v5a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3zM5 11a7 7 0 0 0 14 0M12 18v3")
    val Eye = stroke("Eye", "M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12zM9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0z")
    val Stop = fill("Stop", "M6 6h12v12H6z")
    val SkipPrevious = fill("SkipPrevious", "M19 4.5v15a1 1 0 0 1-1.5.86L7 14v5.5H5v-15h2V10l10.5-6.36A1 1 0 0 1 19 4.5z")

    private fun stroke(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
        addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()

    private fun fill(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()
}
