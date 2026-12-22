package app.manubrium.android.data

import app.manubrium.android.core.Graph
import app.manubrium.android.core.Negotiator
import app.manubrium.android.core.PlaySource
import app.manubrium.android.core.PlaybackReport

/** STUB */
class PlayNegotiator(private val graph: Graph) : Negotiator {
    override suspend fun resolve(itemId: String, startTicks: Long, audioIndex: Int?, subIndex: Int?, mediaSourceId: String?, force: Negotiator.Force, maxBitrate: Long, burnImages: Boolean): PlaySource = TODO()
    override suspend fun reportStart(report: PlaybackReport) {}
    override suspend fun reportProgress(report: PlaybackReport) {}
    override suspend fun reportStopped(report: PlaybackReport) {}
    override suspend fun stopEncoding(playSessionId: String?) {}
    override suspend fun settled() {}
}
