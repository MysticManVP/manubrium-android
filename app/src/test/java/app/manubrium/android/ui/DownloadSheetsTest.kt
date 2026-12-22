package app.manubrium.android.ui

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.manubrium.android.core.*
import app.manubrium.android.ui.screens.DownloadSheet
import app.manubrium.android.ui.screens.SeasonsSheet
import app.manubrium.android.ui.theme.ManubriumTheme
import app.manubrium.android.ui.theme.Metrics
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.lang.reflect.Proxy

/** The two download menus, on canned sizes and episodes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class DownloadSheetsTest(private val size: String, private val font: Float = 1f, private val tv: Boolean = false) {
    // the system setting, before the window exists: a sheet's own window ignores a density set around it
    @get:Rule(order = 0) val letters = object : ExternalResource() {
        override fun before() = RuntimeEnvironment.setFontScale(font)
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val gb = 1L shl 30
    private val high = DownloadQuality("1080p", 1080, 6_000_000)
    private val low = DownloadQuality("480p", 480, 1_500_000)

    private fun episode(season: Int, n: Int, watched: Boolean = false, virtual: Boolean = false) =
        """{"Id":"e$season-$n","Name":"Episode $n","Type":"Episode","RunTimeTicks":27000000000,"LocationType":"${if (virtual) "Virtual" else "FileSystem"}",
        "UserData":{"Played":$watched},"MediaSources":[{"Id":"e$season-$n","Size":${2 * gb}}]}"""

    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.url
                assertTrue(url.queryParameter("fields").orEmpty().contains("MediaSources"))
                val list = when (url.queryParameter("seasonId")) {
                    "s1" -> (1..10).map { episode(1, it, watched = it <= 2) } + episode(1, 11, virtual = true)
                    "s2" -> (1..8).map { episode(2, it) }
                    "s3" -> (1..3).map { episode(3, it, watched = true) }
                    else -> (1..2).map { episode(0, it) }
                }
                return MockResponse.Builder().body("""{"Items":[${list.joinToString(",")}]}""").build()
            }
        }
        start()
    }

    private var broken = false
    private val added = mutableListOf<Pair<String, DownloadQuality?>>()
    private var asked = emptyList<Item>()
    private lateinit var graph: Graph

    private val downloads = object : Downloads by proxy() {
        override val list = MutableStateFlow(listOf(Download("d", "a", "e1-10", Item(id = "e1-10"), MediaSource())))
        override fun freeBytes() = 15 * gb
        override suspend fun add(itemId: String, quality: DownloadQuality?) {
            added += itemId to quality
        }
        override suspend fun options(items: List<Item>): List<DownloadOption> {
            if (broken) error("Your server did not answer.")
            asked = items
            val n = items.size
            return listOf(
                DownloadOption(null, 24_600_000, n * 18_468_000_000L, true),
                DownloadOption(high, 6_000_000, n * 5_800_000_000L, false),
                DownloadOption(DownloadQuality("720p", 720, 3_000_000), 3_000_000, n * 2_900_000_000L, false, "Downloading converted video is not allowed"),
                DownloadOption(low, 1_500_000, n * 1_400_000_000L, false),
            )
        }
    }

    private fun proxy() = Proxy.newProxyInstance(Downloads::class.java.classLoader, arrayOf(Downloads::class.java)) { _, _, _ -> null } as Downloads

    private var open by mutableStateOf(true)

    private fun show(granted: Boolean = true, sheet: @androidx.compose.runtime.Composable (Graph, () -> Unit) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        if (granted) shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        graph = testGraph(app, FakeServer().also { it.web.close() })
        val account = Account(server.url("/").toString().trimEnd('/'), "Home", "u1", "Robin", deviceId = "test", token = "test")
        swap("accounts", Proxy.newProxyInstance(Accounts::class.java.classLoader, arrayOf(Accounts::class.java)) { _, method, _ ->
            when (method.name) {
                "getActive" -> MutableStateFlow(account)
                "getAll" -> MutableStateFlow(listOf(account))
                else -> null
            }
        })
        swap("downloads", downloads)
        rule.setContent {
            val config = LocalConfiguration.current
            ManubriumTheme(Metrics.of(DpSize(config.screenWidthDp.dp, config.screenHeightDp.dp), tv), reduceMotion = true) { if (open) sheet(graph) { open = false } }
        }
    }

    private fun swap(name: String, value: Any) = Graph::class.java.getDeclaredField("$name\$delegate").run {
        isAccessible = true
        set(graph, lazyOf(value))
    }

    private fun movie(granted: Boolean = true) = show(granted) { g, close -> DownloadSheet(g, "Paper Moons", listOf(Item(id = "m", runTimeTicks = 72_000_000_000)), onClose = close) }

    private fun seasons() = show { g, close ->
        val list = listOf("Specials" to 0, "Season 1" to 1, "Season 2" to 2, "Season 3" to 3).map { (name, i) -> Item(id = "s$i", name = name, type = "Season", indexNumber = i) }
        SeasonsSheet(g, Item(id = "show", name = "The Quiet Harbor", type = "Series"), list, close)
    }

    private fun waitFor(text: String) = rule.waitUntil(15_000) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun node(text: String) = rule.onNode(hasText(text, substring = true))

    private fun shoot(name: String) {
        val folder = System.getenv("shots") ?: return
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(picture))
            ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(Canvas(picture))
            File(folder, "download-$name-$size.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @After fun close() = server.close()

    @Test fun versions() {
        movie()
        waitFor("Original")
        shoot("versions")
        node("Original").assertIsNotEnabled().assertExists()
        node("Doesn't fit on this device").assertExists()
        node("720p").assertIsNotEnabled()
        node("1080p").assertIsSelected()
        node("Download · about\u00a05.4\u00a0GB").assertIsDisplayed()
        node("480p").performScrollTo().performClick()
        node("480p").assertIsSelected()
        node("Download · about\u00a01.3\u00a0GB").assertIsDisplayed().performClick()
        rule.waitUntil(5000) { added.isNotEmpty() }
        assertEquals(listOf("m" to low), added.toList())
        assertTrue(!open)
    }

    @Test fun asksForNotificationsFirst() {
        movie(granted = false)
        waitFor("Download · about\u00a05.4\u00a0GB")
        node("Download · about\u00a05.4\u00a0GB").performClick()
        rule.waitForIdle()
        val request = shadowOf(rule.activity).nextStartedActivityForResult
        assertTrue(request != null)
        assertTrue("the sheet waits for the answer", open && added.isEmpty())
    }

    @Test fun failure() {
        broken = true
        movie()
        waitFor("Could not reach your server.")
        shoot("failed")
        broken = false
        node("Try again").performClick()
        waitFor("Original")
    }

    @Test fun pickSeasons() {
        seasons()
        waitFor("7 of 10 episodes · 14.0 GB")
        waitFor("Continue · 7 episodes")
        node("Include watched episodes").assertIsOff()
        node("Season 1").assertIsOn()
        node("Season 2").performScrollTo().assertIsOff()
        node("Season 3").performScrollTo().assertIsNotEnabled()
        node("All watched").assertExists()
        shoot("seasons")
        node("All seasons").performScrollTo().performClick()
        node("Continue · 17 episodes").assertIsDisplayed()
        node("Include watched episodes").performScrollTo().performClick()
        node("Include watched episodes").assertIsOn()
        waitFor("9 of 10 episodes · 18.0 GB")
        node("Continue · 19 episodes").performClick() // season 3 was not picked
        waitFor("Original")
        node("19 episodes · 14h 15m").assertExists()
        assertEquals(19, asked.size)
        assertTrue(asked.none { it.id == "e1-10" || it.id == "e1-11" })
        shoot("season-versions")
        rule.onNodeWithContentDescription("Back").performScrollTo().performClick()
        waitFor("All seasons")
        node("Continue · 19 episodes").assertIsDisplayed()
        node("Include watched episodes").performScrollTo().assertIsOn()
        node("Continue · 19 episodes").performClick()
        waitFor("Original")
        rule.runOnUiThread { @Suppress("DEPRECATION") ShadowDialog.getLatestDialog().onBackPressed() }
        waitFor("All seasons")
        assertTrue(open)
    }
}

@Config(sdk = [36], qualifiers = "w360dp-h760dp-xhdpi", application = Application::class)
class PhoneDownloadSheetsTest : DownloadSheetsTest("phone")

@Config(sdk = [36], qualifiers = "w360dp-h760dp-xhdpi", application = Application::class)
class LargeTextDownloadSheetsTest : DownloadSheetsTest("large", 2f)

@Config(sdk = [36], qualifiers = "w760dp-h360dp-land-xhdpi", application = Application::class)
class LandscapeDownloadSheetsTest : DownloadSheetsTest("land")

@Config(sdk = [36], qualifiers = "w960dp-h540dp-xhdpi", application = Application::class)
class TvDownloadSheetsTest : DownloadSheetsTest("tv", tv = true)
