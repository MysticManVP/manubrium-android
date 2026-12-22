package app.manubrium.android.ui.theme

import android.provider.Settings.Global
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

val Bg = Color(0xFF07080C)
val Bg2 = Color(0xFF0D0F16)
val Panel = Color(0xFF141620)
val Sheet = Color(0xFF1C1F2C)
val Surface = Color(0x0DFFFFFF)
val Surface2 = Color(0x14FFFFFF)
val Pressed = Color(0x1AFFFFFF)
val Selected = Color(0x24FFFFFF)
val Border = Color(0x14FFFFFF)
val BorderStrong = Color(0x38FFFFFF)
val ControlLine = Color(0x66FFFFFF)
val TextMain = Color(0xFFEEF0F6)
val Muted = Color(0xA8EEF0F6)
val Dim = Color(0x85EEF0F6)
val Accent = Color(0xFF8EA2FF)
val Accent2 = Color(0xFFC48BFF)
val AccentSoft = Color(0x248EA2FF)
val AccentText = Color(0xFFB7C3FF)
val Good = Color(0xFF5BE3A5)
val GoodSoft = Color(0x245BE3A5)
val Warn = Color(0xFFFFC067)
val WarnSoft = Color(0x24FFC067)
val ErrorText = Color(0xFFFF8A8A)
val Danger = Color(0xFFFF5C5C)
val DangerSoft = Color(0x29FF5C5C)
val DangerLine = Color(0x59FF5C5C)
val Favorite = Color(0xFFFF7EA8)
val Rating = Color(0xFFFFD166)
val Ink = Color(0xFF0A0B10)
val PlayerGlass = Color(0xDB10121A)
val ScrimColor = Color(0x8C000000)
val EmptyA = Color(0xFF1B1E2C)
val EmptyB = Color(0xFF11131C)
val AccentGrad = Brush.linearGradient(0f to Color(0xFF8EA2FF), 0.55f to Color(0xFFB28DFF), 1f to Color(0xFFFF8FC7), start = Offset.Zero, end = Offset.Infinite)

/** The one curve, except for linear timers. */
val Ease = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Float = 0f) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.em)

/** Sizes that grow with the window come from [Metrics]. */
object Type {
    val Display = type(34, 38, FontWeight.Bold, -0.03f)
    val DisplayLarge = type(48, 52, FontWeight.Bold, -0.03f)
    val Screen = type(28, 34, FontWeight.Bold, -0.02f)
    val ScreenLarge = type(34, 40, FontWeight.Bold, -0.02f)
    val Heading = type(19, 24, FontWeight.SemiBold, -0.01f)
    val PanelTitle = type(16, 22, FontWeight.SemiBold)
    val Body = type(15, 23)
    val Button = type(15, 20, FontWeight.SemiBold)
    val Meta = type(14, 20)
    val CardTitle = type(14, 18, FontWeight.SemiBold)
    val CardSub = type(13, 17)
    val Chip = type(12, 16, FontWeight.SemiBold)
    val Overline = type(12, 16, FontWeight.Bold, 0.08f)
    val Code = type(40, 48, FontWeight.Bold, 0.18f)

    /** For clocks, percents and counts, so digits don't jump about. */
    fun TextStyle.tabular() = copy(fontFeatureSettings = "tnum")
}

object Radius {
    val Poster = RoundedCornerShape(14.dp)
    val Thumb = RoundedCornerShape(12.dp)
    val LargePoster = RoundedCornerShape(18.dp)
    val Panel = RoundedCornerShape(18.dp)
    val Sheet = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val Dialog = RoundedCornerShape(20.dp)
    val Field = RoundedCornerShape(12.dp)
    val Chip = RoundedCornerShape(6.dp)
    val Pill = RoundedCornerShape(50)
}

enum class WindowKind { Compact, Medium, Expanded, Large, Tv }

/** Sizes for the current window (not the device, so split screen and folds just work). */
data class Metrics(
    val kind: WindowKind,
    val window: DpSize,
    val side: Dp,
    val posterWidth: Dp,
    val thumbWidth: Dp,
    val gridMin: Dp,
    val gapX: Dp,
    val gapY: Dp,
    val person: Dp,
) {
    val compact get() = kind == WindowKind.Compact
    val tv get() = kind == WindowKind.Tv
    val wide get() = kind >= WindowKind.Expanded
    val short get() = window.height < 480.dp

    companion object {
        fun of(window: DpSize, tv: Boolean): Metrics = when {
            tv -> Metrics(WindowKind.Tv, window, 48.dp, 124.dp, 220.dp, 124.dp, 16.dp, 24.dp, 88.dp)
            window.width < 600.dp -> Metrics(WindowKind.Compact, window, 16.dp, 120.dp, 248.dp, 100.dp, 12.dp, 20.dp, 88.dp)
            window.width < 840.dp -> Metrics(WindowKind.Medium, window, 24.dp, 132.dp, 264.dp, 124.dp, 14.dp, 24.dp, 96.dp)
            window.width < 1200.dp -> Metrics(WindowKind.Expanded, window, 32.dp, 148.dp, 296.dp, 140.dp, 16.dp, 26.dp, 104.dp)
            else -> Metrics(WindowKind.Large, window, 40.dp, 168.dp, 336.dp, 160.dp, 18.dp, 26.dp, 110.dp)
        }
    }
}

val LocalMetrics = staticCompositionLocalOf { Metrics.of(DpSize(400.dp, 800.dp), false) }

/** True when animations are turned off on the device or in Settings. */
val LocalReducedMotion = staticCompositionLocalOf { false }

@Composable
fun ManubriumTheme(metrics: Metrics = LocalMetrics.current, reduceMotion: Boolean = false, content: @Composable () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val animationsOff = remember { Global.getFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color.White, onPrimary = Ink, secondary = Accent, onSecondary = Ink, tertiary = Accent2, onTertiary = Ink,
            primaryContainer = Selected, onPrimaryContainer = TextMain, secondaryContainer = Selected, onSecondaryContainer = TextMain,
            background = Bg, onBackground = TextMain, surface = Bg, onSurface = TextMain, surfaceVariant = Panel, onSurfaceVariant = Muted,
            surfaceContainerLowest = Bg, surfaceContainerLow = Bg2, surfaceContainer = Panel, surfaceContainerHigh = Sheet, surfaceContainerHighest = Sheet,
            outline = ControlLine, outlineVariant = Border, error = ErrorText, onError = Ink, surfaceTint = Color.Transparent, scrim = Color.Black,
        ),
        shapes = Shapes(small = Radius.Field, medium = Radius.Panel, large = Radius.Dialog),
    ) {
        CompositionLocalProvider(
            LocalMetrics provides metrics,
            LocalReducedMotion provides (reduceMotion || animationsOff),
            LocalContentColor provides TextMain,
            LocalTextStyle provides Type.Body,
            content = content,
        )
    }
}
