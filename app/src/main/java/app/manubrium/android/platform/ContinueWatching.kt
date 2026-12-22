package app.manubrium.android.platform

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.glance.appwidget.updateAll
import app.manubrium.android.MainActivity
import app.manubrium.android.R
import app.manubrium.android.core.Graph
import app.manubrium.android.core.ImageType
import app.manubrium.android.core.Item
import app.manubrium.android.core.await
import app.manubrium.android.core.episodeLabel
import app.manubrium.android.core.progressOf
import app.manubrium.android.core.quietly
import app.manubrium.android.data.isoMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.io.IOException

/** A started title, as the widget, the launcher and the TV's home screen show it. */
@Serializable
internal data class Started(
    val id: String,
    val title: String,
    val detail: String = "",
    val episode: Boolean = false,
    val season: Int? = null,
    val number: Int? = null,
    val percent: Int = 0,
    val positionTicks: Long = 0,
    val lengthTicks: Long = 0,
    val lastPlayed: Long = 0,
    /** Has no token in it; the server hands out pictures to anyone who knows their address. */
    val picture: String? = null,
)

internal fun startedOf(item: Item, picture: String?) = Started(
    id = item.id,
    title = item.seriesName?.takeIf { item.type == "Episode" } ?: item.name,
    detail = if (item.type == "Episode") listOf(episodeLabel(item), item.name).filter { it.isNotEmpty() }.joinToString(" · ") else item.productionYear?.toString().orEmpty(),
    episode = item.type == "Episode",
    season = item.parentIndexNumber,
    number = item.indexNumber,
    percent = progressOf(item).toInt().coerceIn(0, 100),
    positionTicks = item.userData?.playbackPositionTicks ?: 0,
    lengthTicks = item.runTimeTicks ?: 0,
    lastPlayed = isoMs(item.userData?.lastPlayedDate) ?: 0,
    picture = picture,
)

/** What was started, kept on the device so the home screen can show it without asking the server. */
internal object ContinueWatching {
    private val json = Json { ignoreUnknownKeys = true }
    private val busy = Mutex()

    private fun file(context: Context) = File(context.filesDir, "continue.json")
    private fun picture(context: Context, id: String) = File(File(context.cacheDir, "continue"), "$id.jpg")

    fun saved(context: Context): List<Started> = runCatching { json.decodeFromString<List<Started>>(file(context).readText()) }.getOrDefault(emptyList())
    fun picture(context: Context, started: Started): Bitmap? = BitmapFactory.decodeFile(picture(context, started.id).path)

    /** Opens the app and plays, from where it was left (in ticks). */
    fun link(context: Context, started: Started): Intent =
        Intent(Intent.ACTION_VIEW, "manubrium://play/${started.id}?t=${started.positionTicks}".toUri(), context, MainActivity::class.java)

    /** Asks the server, then updates the widget, the app icon's shortcuts and the TV's home screen. */
    suspend fun refresh(graph: Graph) = busy.withLock {
        val context = graph.app
        // with the app locked or nobody signed in, nothing is shown outside it
        val items = if (graph.settings.now.appLock || graph.accounts.active.value == null) emptyList() else (quietly { graph.api.resume(8) } ?: return@withLock).items
        val list = items.map { item ->
            val art = if (item.type == "Episode") graph.api.image(item, ImageType.Primary, 320, 180) else null
            val picture = art ?: graph.api.image(item, ImageType.Thumb, 320, 180) ?: graph.api.image(item, ImageType.Backdrop, 320, 180) ?: graph.api.image(item, ImageType.Primary, 320, 180)
            startedOf(item, picture?.url)
        }
        withContext(Dispatchers.IO) {
            val old = saved(context).associateBy { it.id }
            val folder = File(context.cacheDir, "continue").apply { mkdirs() }
            for (s in list.take(WidgetCards)) if (old[s.id]?.picture != s.picture || !picture(context, s.id).exists()) quietly { fetch(graph, s, picture(context, s.id)) }
            file(context).writeText(json.encodeToString(list))
            val keep = list.map { "${it.id}.jpg" }.toSet()
            folder.listFiles()?.forEach { if (it.name !in keep) it.delete() }
            runCatching { shortcuts(context, list) }
            if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) WatchNext.show(context, list)
        }
        quietly { ContinueWidget().updateAll(context) }
        Unit
    }

    private suspend fun fetch(graph: Graph, started: Started, to: File) {
        val url = started.picture ?: return
        graph.http.newCall(Request.Builder().url(url).build()).await().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            to.writeBytes(response.body.bytes())
        }
    }

    private fun shortcuts(context: Context, list: List<Started>) {
        val shown = list.take(3).mapIndexed { i, s ->
            val icon = picture(context, s)?.let { IconCompat.createWithAdaptiveBitmap(square(it)) } ?: IconCompat.createWithResource(context, R.mipmap.ic_launcher)
            ShortcutInfoCompat.Builder(context, "play-${s.id}")
                .setShortLabel(s.title.ifBlank { "Continue watching" })
                .setLongLabel(listOf(s.title, s.detail).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Continue watching" })
                .setIcon(icon).setIntent(link(context, s)).setRank(i).build()
        }
        ShortcutManagerCompat.setDynamicShortcuts(context, shown)
    }

    private fun square(picture: Bitmap): Bitmap {
        val side = minOf(picture.width, picture.height)
        return Bitmap.createBitmap(picture, (picture.width - side) / 2, (picture.height - side) / 2, side, side).scale(216, 216)
    }
}
