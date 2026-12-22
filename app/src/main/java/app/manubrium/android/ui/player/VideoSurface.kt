package app.manubrium.android.ui.player

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.SurfaceView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import app.manubrium.android.core.Settings
import app.manubrium.android.player.BuiltPlayer
import io.github.peerless2012.ass.media.widget.AssSubtitleView

/**
 * The picture and its subtitles. Styled (ASS) and image subtitles belong to the picture and move
 * with it; plain text belongs to the screen, so it stays readable when the picture fills it.
 */
@OptIn(UnstableApi::class)
class VideoView(context: Context) : FrameLayout(context), Player.Listener {
    private val frame = AspectRatioFrameLayout(context)
    private val surface = SurfaceView(context)
    private val images = SubtitleView(context)
    private val text = SubtitleView(context)
    private var styled: AssSubtitleView? = null
    private var built: BuiltPlayer? = null

    init {
        setBackgroundColor(Color.BLACK)
        val fill = LayoutParams(MATCH_PARENT, MATCH_PARENT)
        frame.addView(surface, fill)
        frame.addView(images, fill)
        addView(frame, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        addView(text, fill)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun show(player: BuiltPlayer?) {
        if (built === player) return
        built?.exo?.removeListener(this)
        built?.exo?.clearVideoSurfaceView(surface)
        styled?.let(frame::removeView)
        styled = null
        built = player
        val exo = player?.exo ?: return
        player.ass?.let { ass -> styled = AssSubtitleView(context, ass).also { frame.addView(it, LayoutParams(MATCH_PARENT, MATCH_PARENT)) } }
        exo.setVideoSurfaceView(surface)
        exo.addListener(this)
        onVideoSizeChanged(exo.videoSize)
        onCues(exo.currentCues)
    }

    fun fill(on: Boolean) {
        frame.resizeMode = if (on) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    fun style(s: Settings, liftDp: Float) {
        val (box, edge) = when (s.subtitleBox) {
            "solid" -> Color.BLACK to CaptionStyleCompat.EDGE_TYPE_NONE
            "none" -> Color.TRANSPARENT to CaptionStyleCompat.EDGE_TYPE_OUTLINE
            else -> 0x8C000000.toInt() to CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
        }
        val color = when (s.subtitleColor) {
            "yellow" -> 0xFFFFE14D.toInt()
            "green" -> 0xFF7CF29A.toInt()
            "grey" -> 0xFFC9CBD3.toInt()
            else -> Color.WHITE
        }
        text.setStyle(CaptionStyleCompat(color, box, Color.TRANSPARENT, edge, Color.BLACK, null))
        text.setApplyEmbeddedStyles(true)
        text.setApplyEmbeddedFontSizes(false)
        val density = resources.displayMetrics.density
        val size = (width / density * 0.026f).coerceIn(18f, 44f) * s.subtitleSize / 100
        text.setFixedTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        val lift = if (height > 0) liftDp * density / height else 0f
        text.setBottomPaddingFraction((0.07f + s.subtitleRaise / 100f).coerceAtLeast(lift).coerceAtMost(0.6f))
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (videoSize.width > 0 && videoSize.height > 0) frame.setAspectRatio(videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
    }

    override fun onCues(cueGroup: CueGroup) {
        val (pictures, words) = cueGroup.cues.partition { it.bitmap != null }
        images.setCues(pictures)
        text.setCues(words)
    }
}

@Composable
fun VideoSurface(player: BuiltPlayer?, settings: Settings, fill: Boolean, liftDp: Float, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { context ->
            VideoView(context).apply { addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) post { (tag as? () -> Unit)?.invoke() } } }
        },
        modifier = modifier,
        onRelease = { it.show(null) },
        update = { view ->
            view.show(player)
            view.fill(fill)
            // the text size follows the width, which isn't known before the first layout
            val apply = { view.style(settings, liftDp) }
            view.tag = apply
            apply()
        },
    )
}
