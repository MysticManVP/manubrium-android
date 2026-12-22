package app.manubrium.android.data

import app.manubrium.android.BuildConfig
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Updates
import app.manubrium.android.core.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.Request
import java.io.IOException

private const val DOWNLOADS = "https://github.com/MysticManVP/manubrium-android/releases/"

/** Is version [a] newer than [b]? ("v1.10.0" > "1.9.3") */
internal fun newer(a: String, b: String): Boolean {
    fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V").substringBefore('-').split('.').map { part -> part.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
    val x = parts(a)
    val y = parts(b)
    for (i in 0 until 3) {
        val difference = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0)
        if (difference != 0) return difference > 0
    }
    return false
}

/** The app's file in a release, or its page if there is none. Never anything outside the releases. */
internal fun downloadLink(release: JsonObject): String {
    val file = (release["assets"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.find { it.text("name")?.endsWith(".apk") == true }
    val link = file?.text("browser_download_url") ?: release.text("html_url")
    return link?.takeIf { it.startsWith(DOWNLOADS) } ?: "${DOWNLOADS}latest"
}

/** "Is there a newer version?" Offers the download; installing it is up to the user. */
class UpdateChecker(private val graph: Graph) : Updates {
    override val state = MutableStateFlow<Updates.State>(Updates.State.Idle)

    override suspend fun check() {
        val before = state.value
        if (before == Updates.State.Checking) return
        state.value = Updates.State.Checking
        try {
            val request = Request.Builder().url("https://api.github.com/repos/MysticManVP/manubrium-android/releases/latest")
                .header("Accept", "application/vnd.github+json").header("User-Agent", "Manubrium").build()
            state.value = withContext(Dispatchers.IO) {
                graph.http.newCall(request).await().use { response ->
                    if (response.code == 404) return@use Updates.State.Idle // nothing published yet
                    if (!response.isSuccessful) throw IOException("GitHub answered ${response.code}")
                    val release = Json.parseToJsonElement(response.body.string()) as JsonObject
                    val version = release.text("tag_name").orEmpty()
                    if (newer(version, BuildConfig.VERSION_NAME)) Updates.State.Available(version.removePrefix("v"), downloadLink(release)) else Updates.State.Current
                }
            }
        } catch (e: CancellationException) {
            state.value = before
            throw e
        } catch (_: Exception) {
            // a failed re-check doesn't hide an update we already know about
            state.value = before as? Updates.State.Available ?: Updates.State.Failed
        }
    }
}
