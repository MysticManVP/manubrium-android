package app.manubrium.android.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.TrickplayInfo
import app.manubrium.android.core.await
import app.manubrium.android.core.quietly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request

/** The little pictures for the seek bar: sheets of many, fetched when pointed at. */
class Trickplay private constructor(private val graph: Graph, private val itemId: String, private val sourceId: String, val info: TrickplayInfo) {
    /** One picture: where it is on its sheet. */
    class Frame(val sheet: Bitmap, val x: Int, val y: Int, val width: Int, val height: Int)

    private val sheets = LruCache<Int, Bitmap>(3)
    private val one = Mutex()

    suspend fun at(ms: Long): Frame? {
        val index = (ms / info.interval).toInt().coerceIn(0, info.thumbnailCount - 1)
        val perSheet = info.tileWidth * info.tileHeight
        val sheet = quietly { sheet(index / perSheet) } ?: return null
        val within = index % perSheet
        val x = within % info.tileWidth * info.width
        val y = within / info.tileWidth * info.height
        if (x + info.width > sheet.width || y + info.height > sheet.height) return null
        return Frame(sheet, x, y, info.width, info.height)
    }

    private suspend fun sheet(index: Int): Bitmap? = one.withLock {
        sheets[index] ?: withContext(Dispatchers.IO) {
            val url = graph.api.url("/Videos/$itemId/Trickplay/${info.width}/$index.jpg", mapOf("mediaSourceId" to sourceId))
            graph.http.newCall(Request.Builder().url(url).header("Authorization", graph.api.authHeader()).build()).await().use { r ->
                if (!r.isSuccessful) return@use null
                // half the memory of the usual format, and no visible difference at this size
                BitmapFactory.decodeStream(r.body.byteStream(), null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
            }
        }?.also { sheets.put(index, it) }
    }

    companion object {
        fun of(graph: Graph, item: Item?, sourceId: String?): Trickplay? {
            val all = item?.trickplay ?: return null
            val sizes = (all[sourceId] ?: all.values.firstOrNull())?.values?.sortedBy { it.width } ?: return null
            val info = sizes.find { it.width >= 320 } ?: sizes.lastOrNull() ?: return null
            if (info.interval <= 0 || info.thumbnailCount <= 0 || info.tileWidth <= 0 || info.tileHeight <= 0) return null
            return Trickplay(graph, item.id, sourceId ?: item.id, info)
        }
    }
}
