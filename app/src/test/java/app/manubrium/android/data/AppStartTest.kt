package app.manubrium.android.data

import android.os.Looper
import app.manubrium.android.ManubriumApp
import app.manubrium.android.core.Account
import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.Item
import app.manubrium.android.core.MediaSource
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The whole app starts, and downloads are there without a server. */
@RunWith(RobolectricTestRunner::class)
@Config(application = ManubriumApp::class, sdk = [35])
class AppStartTest {
    @Test fun `downloads are listed without a connection`() {
        val app = RuntimeEnvironment.getApplication() as ManubriumApp
        val graph = app.graph
        val account = Account("http://127.0.0.1:1", "Films", "ann", "Ann", deviceId = "d", token = "t")
        val saved = SavedDownload("d1", account.key, "m1", Item(id = "m1", name = "Movie"), MediaSource(id = "m1"), status = DownloadStatus.Done, parts = mapOf("video" to "file:///x.mkv"))
        File(app.filesDir, "downloads.json").writeText(Json.encodeToString(listOf(saved)))
        val store = DownloadStore(graph)
        graph.accounts.signIn(account)
        val copy = store.copyOf("m1")!!
        assertEquals("file:///x.mkv", store.playSource(copy).url)
        store.saveProgress("d1", 60_000, 600_000)
        assertEquals(600_000_000, store.resumeTicks(store.copyOf("m1")!!))
        store.saveProgress("d1", 595_000, 600_000)
        assertEquals(0, store.resumeTicks(store.copyOf("m1")!!))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, store.list.value.size)
        graph.accounts.forget(account.key)
        assertNull(store.copyOf("m1"))
    }
}
