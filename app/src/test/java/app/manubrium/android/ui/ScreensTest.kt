package app.manubrium.android.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.Graph
import androidx.compose.ui.test.onAllNodesWithContentDescription
import app.manubrium.android.ui.nav.*
import android.content.pm.PackageManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** Opens the real screens on canned data. Set the "shots" environment variable to a folder to keep pictures of them. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class ScreensTest(private val size: String, private val font: Float = 1f) {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    protected val server = FakeServer()
    protected lateinit var graph: Graph

    protected fun open(signedIn: Boolean = true, route: Any? = null, tab: Boolean = false) {
        graph = testGraph(ApplicationProvider.getApplicationContext(), server, signedIn)
        graph.settings.update { it.copy(reduceMotion = true) } // endless animations never come to rest
        val showing = mutableStateOf(false)
        rule.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) { AppRoot(graph, false, showing) } }
        if (route != null) if (tab) graph.navigator.tab(route) else graph.navigator.to(route)
    }

    protected fun waitFor(text: String) = rule.waitUntil(15_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    /** For what needs a second trip to the server: waitUntil alone doesn't run what the first one brought. */
    private fun settle(there: () -> Boolean): Unit = repeat(150) {
        if (there()) return@repeat
        Thread.sleep(100)
        rule.mainClock.advanceTimeBy(100)
        rule.waitForIdle()
    }

    private fun has(description: String) = rule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()

    protected fun shoot(name: String) {
        val folder = System.getenv("shots") ?: return
        repeat(8) { // pictures arrive on their own threads
            Thread.sleep(120)
            rule.mainClock.advanceTimeBy(100)
            rule.waitForIdle()
        }
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(picture))
            ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(Canvas(picture))
            File(folder, "$name-$size.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    // or the menus wait for an answer nobody gives
    @Before fun allowNotifications() = shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)

    @After fun close() = server.web.close()

    @Test fun home() {
        open()
        waitFor("Continue watching")
        waitFor("More info")
        shoot("home")
        rule.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = 0f) }
        shoot("home-rows")
        graph.navigator.open(AppSheet.Accounts)
        waitFor("Sign out of Robin")
        shoot("accounts")
    }

    @Test fun movie() {
        open(route = DetailsRoute("m2"))
        waitFor("Resume 43%")
        waitFor("Direct Play")
        waitFor("Dolby Vision")
        shoot("movie")
        rule.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = 0f) }
        shoot("movie-below")
        graph.navigator.menuFor(graph.cache.peek<app.manubrium.android.core.Item>("item:m2")!!, inContinueWatching = true)
        waitFor("Remove from this row")
        shoot("menu")
    }

    @Test fun series() {
        open(route = DetailsRoute("s0"))
        waitFor("S1:E3")
        shoot("series")
        rule.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = 0f) }
        waitFor("Low Tide")
        shoot("series-below")
    }

    @Test fun seriesActions() {
        open(route = DetailsRoute("s0"))
        waitFor("S1:E3")
        if (size == "tv") {
            assertTrue(rule.onAllNodesWithContentDescription("Download").fetchSemanticsNodes().isEmpty())
            return
        }
        // the show says it can't be downloaded, as real ones do; its episodes say otherwise
        settle { has("Download") }
        assertTrue(has("Download"))
        assertTrue(rule.onAllNodesWithContentDescription("Watchlist").fetchSemanticsNodes().isEmpty())
        rule.onNodeWithContentDescription("More").performScrollTo().performClick()
        waitFor("Add to watchlist")
        shoot("series-more")
    }

    /** From the show's page to its seasons, on to the sizes for all of them, and into the list. */
    @Test fun seasonsDownload() {
        if (size == "tv") return
        open(route = DetailsRoute("s0"))
        waitFor("S1:E3")
        settle { has("Download") }
        rule.onNodeWithContentDescription("Download").performScrollTo().performClick()
        waitFor("Include watched episodes")
        waitFor("Continue ·")
        shoot("series-download")
        rule.onNodeWithText("Continue ·", substring = true).performClick()
        waitFor("about")
        shoot("series-download-sizes")
        rule.onNodeWithText("Download ·", substring = true).performClick()
        rule.waitUntil(5000) { server.asked.count { it == "ADD" } > 1 }
    }

    /** The button asks what to download instead of starting; a copy leads to Downloads. */
    @Test fun movieDownload() {
        if (size == "tv") return
        open(route = DetailsRoute("m7"))
        rule.waitUntil(15_000) { rule.onAllNodesWithContentDescription("Download").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Download").performScrollTo().performClick()
        rule.waitForIdle()
        waitFor("16.0 GB")
        assertTrue(server.asked.none { it == "ADD" })
        shoot("movie-download")
        rule.onNodeWithText("720p").performClick()
        rule.onNodeWithText("Download · about", substring = true).performClick()
        rule.waitUntil(5000) { server.asked.count { it == "ADD" } == 1 }
        waitFor("Added to your downloads.")
        // with large text this message lies over the button
        rule.mainClock.advanceTimeBy(6000)
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Added to your downloads.").fetchSemanticsNodes().isEmpty() }
        graph.navigator.to(DetailsRoute("m2"))
        waitFor("Direct Play")
        rule.onNodeWithContentDescription("43%").performScrollTo().performClick()
        waitFor("on this device") // the heading of Downloads: with large text the rest is further down
    }

    @Test fun showComingIn() {
        server.extraDownloads = listOf("e1" to DownloadStatus.Done, "e2" to DownloadStatus.Downloading, "e3" to DownloadStatus.Queued)
        open(route = DetailsRoute("s0"))
        waitFor("S1:E3")
        if (size != "tv") {
            settle { has("46%") }
            assertTrue(has("46%")) // one done, one at 40, one not started
            shoot("series-coming")
        }
        graph.navigator.tab(DownloadsRoute)
        waitFor("In progress") // the finished ones may be below the fold
        waitFor("Converting · 40% of about")
        waitFor("720p")
        shoot("downloads-converting")
        rule.onNodeWithText("Pause all").performScrollTo().performClick()
        rule.waitUntil(5000) { server.asked.count { it == "PAUSE" } == 3 } // the movie too
    }

    @Test fun library() {
        open(route = LibraryRoute(), tab = true)
        waitFor("1,204 items")
        shoot("library")
        if (size == "phone" || size == "large") rule.onNodeWithContentDescription("Filters").performClick() else rule.onNodeWithText("Filters").performScrollTo().performClick()
        waitFor("Mystery")
        shoot("library-filters")
        rule.onAllNodesWithText("Mystery")[0].performClick()
        rule.waitUntil(5000) { server.asked.any { "genres=Mystery" in it } }
    }

    @Test fun settings() {
        open(route = SettingsRoute)
        waitFor("Subtitle style")
        assertTrue("a failed check hides the group", rule.onAllNodesWithText("Updates").fetchSemanticsNodes().isEmpty())
        shoot("settings")
        if (rule.onAllNodesWithText("Skip forward").fetchSemanticsNodes().isEmpty()) return // in a group that is not open
        rule.onNodeWithText("Skip forward").performScrollTo().performClick()
        waitFor("45 seconds")
        rule.onNodeWithText("45 seconds").performClick()
        rule.waitUntil(5000) { graph.settings.now.skipForwardSec == 45 }
        assertEquals(10, graph.settings.now.skipBackSec)
    }

    @Test fun signIn() {
        open(signedIn = false)
        waitFor("Living room")
        shoot("signin")
    }

    @Test fun search() {
        open(route = SearchRoute, tab = true)
        waitFor("Search movies")
        rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("moon")
        rule.mainClock.advanceTimeBy(400)
        waitFor("Movies")
        shoot("search")
    }

    private fun allow() {
        server.installRequests()
        kotlinx.coroutines.runBlocking { (graph.requests as app.manubrium.android.data.PluginRequests).check() }
    }

    /** No way in without the plugin; with it, from Home to a season that was asked for. */
    @Test fun requests() {
        open()
        waitFor("Continue watching")
        assertTrue(rule.onAllNodesWithText("Add").fetchSemanticsNodes().isEmpty())
        allow()
        waitFor("Add")
        shoot("home-add")
        rule.onNodeWithText("Add").performClick()
        waitFor("Popular right now")
        shoot("requests")
        rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("moon")
        rule.mainClock.advanceTimeBy(400)
        waitFor("Results")
        rule.onNodeWithContentDescription("Paper Moons, Show, 1992").performClick()
        waitFor("Season 2")
        waitFor("3 seasons")
        waitFor("41%")
        waitFor("Next episode January 9, 2027")
        shoot("requests-show")
        rule.onNodeWithText("Request").assert(androidx.compose.ui.test.isNotEnabled())
        rule.onNodeWithText("Season 1").assert(androidx.compose.ui.test.isNotEnabled())
        rule.onNodeWithText("All seasons").performScrollTo().performClick()
        rule.onNodeWithText("Request 2 seasons").performClick()
        waitFor("Paper Moons was requested. It's waiting for approval.")
        org.junit.Assert.assertEquals(listOf("""{"Type":"tv","Id":2,"Seasons":[2,3]}"""), server.bodies.toList())
        rule.waitUntil(5000) { has("Paper Moons, Show, 1992, Requested") }
        shoot("requests-done")
    }

    /** The next page comes by itself, without repeats. A refusal is said in the sheet, which stays. */
    @Test fun requestsPagesAndRefusal() {
        open()
        allow()
        server.requests[""] = 403 to "You have reached your request limit. Try again later."
        graph.navigator.to(RequestsRoute())
        waitFor("Popular right now")
        rule.onNodeWithContentDescription("Northern Line, Movie, 1991").performClick()
        waitFor("lighthouse")
        waitFor("2h 40m")
        waitFor("78%")
        waitFor("Digital release December 23, 2026")
        shoot("requests-movie")
        rule.onNodeWithText("Request").performClick()
        waitFor("You have reached your request limit.")
        shoot("requests-refused")
        rule.runOnUiThread { @Suppress("DEPRECATION") ShadowDialog.getLatestDialog().onBackPressed() }
        rule.waitUntil(5000) { rule.onAllNodesWithText("You have reached", substring = true).fetchSemanticsNodes().isEmpty() }
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        settle { server.asked.any { "Trending?page=2" in it } }
        settle { runCatching { rule.onNode(hasScrollToIndexAction()).performScrollToIndex(40) }.isSuccess }
    }

    /** What the library doesn't have can be asked for with the same words. */
    @Test fun requestsFromSearch() {
        open(route = SearchRoute, tab = true)
        allow()
        waitFor("Search movies")
        rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("zzz")
        rule.mainClock.advanceTimeBy(400)
        waitFor("Movies")
        rule.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText("Not here? Ask for it"))
        shoot("search-ask")
        rule.onNodeWithText("Not here? Ask for it").performClick()
        waitFor("No results for “zzz”.")
    }

    @Test fun others() {
        open(route = StatsRoute)
        waitFor("Hours per day")
        shoot("stats")
        graph.navigator.tab(DownloadsRoute)
        waitFor("on this device") // the heading of Downloads: with large text the rest is further down
        shoot("downloads")
        rule.onNodeWithContentDescription("Delete the download of Winterlight").performClick()
        waitFor("Delete?")
    }
}

@Config(sdk = [36], qualifiers = "w360dp-h760dp-xhdpi", application = Application::class)
class PhoneScreensTest : ScreensTest("phone")

@Config(sdk = [36], qualifiers = "w1280dp-h800dp-mdpi", application = Application::class)
class TabletScreensTest : ScreensTest("tablet")

@Config(sdk = [36], qualifiers = "w360dp-h760dp-xhdpi", application = Application::class)
class LargeTextScreensTest : ScreensTest("large", 2f)

@Config(sdk = [36], qualifiers = "w960dp-h540dp-xhdpi", application = Application::class)
class TvScreensTest : ScreensTest("tv") {
    @Before fun tv() = shadowOf(ApplicationProvider.getApplicationContext<Application>().packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)

    /** A remote can press Play right away, and move on from there. */
    @Test fun remote() {
        open(route = DetailsRoute("m2"))
        waitFor("Direct Play")
        rule.waitUntil(5000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(isFocused()).assert(hasText("Resume 43%"))
        rule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        rule.onNode(isFocused()).assert(hasText("From start"))
        shoot("focus")
    }
}
