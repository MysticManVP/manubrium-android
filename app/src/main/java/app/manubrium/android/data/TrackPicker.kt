package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.MediaSource
import app.manubrium.android.core.MediaStream
import app.manubrium.android.core.Settings
import app.manubrium.android.core.TrackChoice
import app.manubrium.android.core.TrackMemory

/** STUB */
class TrackPicker(private val graph: Graph) : TrackMemory {
    override fun pick(item: Item, source: MediaSource, settings: Settings) = TrackChoice(source.defaultAudioStreamIndex, source.defaultSubtitleStreamIndex ?: -1)
    override fun remember(item: Item, audio: Boolean, stream: MediaStream?) {}
}
