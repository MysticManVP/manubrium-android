package app.manubrium.android.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.manubrium.android.core.NewTitle
import app.manubrium.android.core.Requests
import app.manubrium.android.core.ServerException
import app.manubrium.android.ui.FakeServer
import app.manubrium.android.ui.testGraph
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PluginRequestsTest {
    private val server = FakeServer()
    private val requests = PluginRequests(testGraph(ApplicationProvider.getApplicationContext(), server))

    @After fun close() = server.web.close()

    @Test fun whoMayAsk() = runBlocking {
        requests.check()
        assertEquals(Requests.Allowed(), requests.allowed.value) // no plugin
        server.requests["/Status"] = 200 to """{"Movies":true,"Shows":false}"""
        requests.check()
        assertEquals(Requests.Allowed(movies = true), requests.allowed.value)
        assertEquals("movies", requests.allowed.value.what)
        server.requests["/Status"] = 502 to "The request service can't be reached right now."
        requests.check()
        assertTrue("a hiccup keeps the button", requests.allowed.value.movies)
        server.requests["/Status"] = 403 to "no"
        requests.check()
        assertEquals(Requests.Allowed(), requests.allowed.value)
    }

    @Test fun asking() = runBlocking {
        server.requests[""] = 200 to """{"Approved":true}"""
        assertTrue(requests.ask(NewTitle(603, "movie")))
        assertTrue(requests.ask(NewTitle(7, "tv"), listOf(3, 1)))
        assertEquals(listOf("""{"Type":"movie","Id":603}""", """{"Type":"tv","Id":7,"Seasons":[1,3]}"""), server.bodies.toList())
        server.requests[""] = 409 to "This has already been requested."
        val e = runCatching { requests.ask(NewTitle(603, "movie")) }.exceptionOrNull() as ServerException
        assertEquals(409, e.status)
        assertEquals("This has already been requested.", e.message)
    }

    @Test fun postersOnlyFromTmdb() {
        assertEquals("https://image.tmdb.org/t/p/w342/aB-3_x.jpg", PluginRequests.poster("/aB-3_x.jpg")?.url)
        for (odd in listOf(null, "", "/../a.jpg", "//evil.example/a.jpg", "https://evil.example/a.jpg", "/a.svg", "/a.jpg?x")) assertNull(PluginRequests.poster(odd))
    }
}
