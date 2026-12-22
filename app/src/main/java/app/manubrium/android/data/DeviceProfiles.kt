package app.manubrium.android.data

import android.content.Context
import app.manubrium.android.core.DeviceSupport
import app.manubrium.android.core.Settings
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** STUB */
class DeviceProfiles(private val context: Context) : DeviceSupport {
    override fun capabilities() = emptyList<Pair<String, Boolean>>()
    override fun profile(settings: Settings, burnImages: Boolean): JsonElement = JsonObject(emptyMap())
}
