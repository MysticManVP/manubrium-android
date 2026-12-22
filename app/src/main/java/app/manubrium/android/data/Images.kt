package app.manubrium.android.data

import app.manubrium.android.core.Graph
import coil3.ImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade

/** Pictures come through the app's own connection, and are kept on disk. */
fun buildImageLoader(graph: Graph): ImageLoader = ImageLoader.Builder(graph.app)
    .components { add(OkHttpNetworkFetcherFactory(callFactory = { graph.http })) }
    .crossfade(300)
    .build()
