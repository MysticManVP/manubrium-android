package app.manubrium.android

import android.app.Application
import android.content.Context
import app.manubrium.android.core.Graph
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader

class ManubriumApp : Application(), SingletonImageLoader.Factory {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
        graph.start()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = graph.imageLoader()
}

/** Everything the app is made of, from any component. */
val Context.graph: Graph get() = (applicationContext as ManubriumApp).graph
