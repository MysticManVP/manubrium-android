package app.manubrium.android.data

import android.content.Context
import app.manubrium.android.core.Discovery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** STUB */
class LanDiscovery(private val context: Context) : Discovery {
    override fun find(): Flow<List<Discovery.Found>> = emptyFlow()
}
