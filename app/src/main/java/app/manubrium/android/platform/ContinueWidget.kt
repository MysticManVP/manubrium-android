package app.manubrium.android.platform

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.manubrium.android.MainActivity
import app.manubrium.android.R
import app.manubrium.android.graph
import app.manubrium.android.ui.theme.Accent
import app.manubrium.android.ui.theme.Bg2
import app.manubrium.android.ui.theme.Muted
import app.manubrium.android.ui.theme.Panel
import app.manubrium.android.ui.theme.TextMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val WidgetCards = 4

/** "Continue watching" on the home screen: tap a title to carry on. */
class ContinueWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val cards = withContext(Dispatchers.IO) { ContinueWatching.saved(context).take(WidgetCards).map { it to ContinueWatching.picture(context, it) } }
        provideContent { Content(cards) }
    }

    @Composable
    private fun Content(cards: List<Pair<Started, Bitmap?>>) {
        val context = LocalContext.current
        val open = actionStartActivity(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
        val fits = ((LocalSize.current.width.value - 16) / 120).toInt().coerceIn(1, WidgetCards)
        Column(GlanceModifier.fillMaxSize().background(Bg2).cornerRadius(20.dp).padding(12.dp).clickable(open)) {
            Text(context.getString(R.string.widget_name), style = style(TextMain, 13, bold = true), maxLines = 1)
            Spacer(GlanceModifier.height(8.dp))
            if (cards.isEmpty()) {
                Box(GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(context.getString(R.string.widget_empty), style = style(Muted, 13))
                }
            } else Row(GlanceModifier.fillMaxSize()) {
                cards.take(fits).forEachIndexed { i, (started, picture) ->
                    if (i > 0) Spacer(GlanceModifier.width(8.dp))
                    Card(started, picture, GlanceModifier.defaultWeight())
                }
            }
        }
    }

    @Composable
    private fun Card(started: Started, picture: Bitmap?, modifier: GlanceModifier) {
        Column(modifier.clickable(actionStartActivity(ContinueWatching.link(LocalContext.current, started)))) {
            Box(GlanceModifier.fillMaxWidth().defaultWeight().background(Panel).cornerRadius(10.dp), contentAlignment = Alignment.BottomStart) {
                if (picture != null) Image(ImageProvider(picture), started.title, GlanceModifier.fillMaxSize(), ContentScale.Crop)
                LinearProgressIndicator(started.percent / 100f, GlanceModifier.fillMaxWidth().height(3.dp), ColorProvider(Accent), ColorProvider(Color(0x66000000)))
            }
            Spacer(GlanceModifier.height(4.dp))
            Text(started.title, style = style(TextMain, 12), maxLines = 1)
            if (started.detail.isNotEmpty()) Text(started.detail, style = style(Muted, 11), maxLines = 1)
        }
    }

    private fun style(color: Color, size: Int, bold: Boolean = false) =
        TextStyle(ColorProvider(color), size.sp, if (bold) FontWeight.Medium else FontWeight.Normal)
}

class ContinueReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = ContinueWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        val graph = context.graph
        PlatformHooks.schedule(graph)
        graph.scope.launch { ContinueWatching.refresh(graph) }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        PlatformHooks.schedule(context.graph)
    }
}
