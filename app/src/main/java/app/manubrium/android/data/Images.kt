package app.manubrium.android.data

import app.manubrium.android.core.Graph
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import okio.Path.Companion.toOkioPath

/** Pictures come through the app's own connection, and are kept on disk. */
fun buildImageLoader(graph: Graph): ImageLoader = ImageLoader.Builder(graph.app)
    .components { add(OkHttpNetworkFetcherFactory(callFactory = { graph.http })) }
    .memoryCache { MemoryCache.Builder().maxSizePercent(graph.app, 0.25).build() }
    .diskCache { DiskCache.Builder().directory(graph.app.cacheDir.resolve("pictures").toOkioPath()).maxSizeBytes(512L shl 20).build() }
    .crossfade(200)
    .build()
