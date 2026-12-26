package app.manubrium.android.ui

import android.app.Application
import app.manubrium.android.core.*
import coil3.ComponentRegistry
import coil3.SingletonImageLoader
import coil3.decode.BitmapFactoryDecoder
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowHardware
import coil3.request.crossfade
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import javax.imageio.ImageIO

/** A small library to draw the screens with: made-up titles and coloured pictures. */
class FakeServer : Dispatcher() {
    val web = MockWebServer().apply {
        dispatcher = this@FakeServer
        start()
    }
    val address = web.url("/").toString().trimEnd('/')
    val asked = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** Converted episodes of the show s0 to have on the device, by id. */
    var extraDownloads = emptyList<Pair<String, DownloadStatus>>()

    /** Answers of the requests plugin, by path; not installed while empty. */
    val requests = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, String>>()
    val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** Installs the plugin: titles 1 to 40 over two pages, of which every other is a show with three seasons. */
    fun installRequests() {
        val states = listOf("none", "none", "available", "partial", "requested", "processing", "blocked")
        fun title(i: Int) = """{"Id":$i,"Type":"${if (i % 2 == 0) "tv" else "movie"}","Name":"${names[i % names.size]}","Year":"${1990 + i % 35}","Overview":"A lighthouse keeper finds a radio that only picks up tomorrow's weather.","Poster":null,"State":"${states[(i - 1) % 7]}"}"""
        requests["/Status"] = 200 to """{"Movies":true,"Shows":true}"""
        requests["/Trending?page=1"] = 200 to """{"Page":1,"TotalPages":2,"Results":${(1..20).map(::title)}}"""
        requests["/Trending?page=2"] = 200 to """{"Page":2,"TotalPages":2,"Results":${(20..40).map(::title)}}""" // 20 slid onto the next page
        requests["/Search?query=moon&page=1"] = 200 to """{"Page":1,"TotalPages":1,"Results":[${title(2)}]}"""
        requests["/Search?query=zzz&page=1"] = 200 to """{"Page":1,"TotalPages":1,"Results":[]}"""
        requests["/Shows/2/Seasons"] = 200 to """[{"Number":1,"Name":"Season 1","Episodes":8,"State":"available"},{"Number":2,"Name":"Season 2","Episodes":10,"State":"none"},{"Number":3,"Name":"Season 3","Episodes":1,"State":"none"}]"""
        requests["/Movies/1"] = 200 to """{"Backdrop":null,"Rated":"PG-13","Minutes":160,"Seasons":null,"Genres":["Science Fiction","Adventure"],"Status":"Released","Dates":[{"Kind":"theaters","Day":"2026-12-18"},{"Kind":"digital","Day":"2026-12-23"}],"Tmdb":74}"""
        requests["/Movies/1/Ratings"] = 200 to """{"Critics":78,"CriticsFresh":true,"Audience":90,"AudienceFresh":true,"Imdb":7.5}"""
        requests["/Shows/2"] = 200 to """{"Rated":"TV-14","Seasons":3,"Genres":["Drama"],"Status":"Returning Series","Dates":[{"Kind":"first","Day":"2021-03-14"},{"Kind":"next","Day":"2027-01-09"}],"Tmdb":81}"""
        requests["/Shows/2/Ratings"] = 200 to """{"Critics":41,"CriticsFresh":false,"Audience":38,"AudienceFresh":false,"Imdb":null}"""
        requests[""] = 200 to """{"Approved":false}"""
    }

    private val names = listOf("The Quiet Harbor", "Northern Line", "Paper Moons", "Salt and Signal", "Glasshouse", "A Longer Way Home Than Expected", "Ember", "Low Tide", "The Cartographer", "Winterlight", "Second Orbit", "Hollow Creek")
    private fun data(i: Int) = when (i % 4) {
        1 -> """"UserData":{"Played":true,"PlaybackPositionTicks":0}"""
        2 -> """"UserData":{"PlaybackPositionTicks":24000000000,"PlayedPercentage":43.2}"""
        else -> """"UserData":{"PlaybackPositionTicks":0}"""
    }

    private fun movie(i: Int, more: String = "") = """{"Id":"m$i","Name":"${names[i % names.size]}","SortName":"${names[i % names.size]}","Type":"Movie","MediaType":"Video","ProductionYear":${1990 + i % 35},"OfficialRating":"PG-13","CommunityRating":${6 + i % 4}.4,"CriticRating":91,
        "RunTimeTicks":81000000000,"Genres":["Drama","Mystery"],"Overview":"A lighthouse keeper finds a radio that only picks up tomorrow's weather, and has to decide who to tell before the storm that nobody else can see comes in from the north.",
        "ImageTags":{"Primary":"p"},"BackdropImageTags":["b"],"ImageBlurHashes":{"Primary":{"p":"LEHV6nWB2yk8pyo0adR*.7kCMdnj"}},${data(i)}$more}"""

    private fun series(i: Int, more: String = "") = """{"Id":"s$i","Name":"${names[(i + 5) % names.size]}","Type":"Series","IsFolder":true,"ProductionYear":2021,"ChildCount":2,"CommunityRating":8.1,"Genres":["Drama"],"Overview":"Two sisters restart their father's ferry.","ImageTags":{"Primary":"p"},"BackdropImageTags":["b"],"UserData":{"UnplayedItemCount":${i * 60 + 3}}$more}"""
    private fun episode(i: Int) = """{"Id":"e$i","Name":"${names[(i + 2) % names.size]}","Type":"Episode","MediaType":"Video","SeriesId":"s0","SeasonId":"season1","SeriesName":"${names[5]}","SeriesPrimaryImageTag":"p","ParentIndexNumber":1,"IndexNumber":$i,"RunTimeTicks":28800000000,
        "PremiereDate":"2026-12-05T00:00:00Z","Overview":"The ferry misses its first crossing, and somebody has to explain why to the mayor before noon.","ImageTags":{"Primary":"p"},${data(i)}}"""

    private fun page(items: List<String>, total: Int = items.size) = """{"Items":[${items.joinToString(",")}],"TotalRecordCount":$total,"StartIndex":0}"""

    private fun answer(path: String, query: (String) -> String?): String? = when {
        path == "/UserViews" -> page(listOf("""{"Id":"lib1","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies"}""", """{"Id":"lib2","Name":"Shows","Type":"CollectionFolder","CollectionType":"tvshows"}"""))
        path == "/UserItems/Resume" -> page(listOf(movie(2), episode(2), movie(6)))
        path == "/Shows/NextUp" -> page(listOf(episode(3)))
        path == "/Items/Latest" -> (0..9).map { if (query("parentId") == "lib2") series(it) else movie(it + 3) }.toString()
        path == "/Items/Filters" -> """{"Genres":["Action","Comedy","Drama","Mystery"],"Years":[1994,1999,2003,2021]}"""
        path == "/Shows/s0/Seasons" -> page(listOf("""{"Id":"season1","Name":"Season 1","Type":"Season","IndexNumber":1,"SeriesId":"s0"}""", """{"Id":"season2","Name":"Season 2","Type":"Season","IndexNumber":2,"SeriesId":"s0"}"""))
        path == "/Shows/s0/Episodes" -> page((1..6).map(::episode))
        path.endsWith("/Similar") -> page((4..11).map { movie(it) })
        path == "/Items/m2" -> movie(
            2,
            ""","CanDownload":true,"Taglines":["Tomorrow is on the air."],"Studios":[{"Name":"Harbor Films"}],"People":[{"Id":"d1","Name":"Ada Reyes","Type":"Director"},{"Id":"a1","Name":"Jonas Weil","Role":"The keeper","Type":"Actor"},{"Id":"a2","Name":"Mira Okafor","Role":"Edith","Type":"Actor"},{"Id":"a3","Name":"Theo Lindqvist","Role":"Mayor","Type":"Actor"}],
            "MediaSources":[{"Id":"m2","Container":"mkv","Size":8123456789,"MediaStreams":[{"Index":0,"Type":"Video","Codec":"hevc","Width":3840,"Height":1600,"VideoRangeType":"DOVIWithHDR10"},{"Index":1,"Type":"Audio","Codec":"eac3","Channels":6,"IsDefault":true}]}]""",
        )
        path == "/Items/m7" -> movie(7, ""","CanDownload":true""")
        path == "/Items/s0" -> series(0, ""","CanDownload":false""") // as real servers say of every show
        path == "/Items/e1" -> episode(1).dropLast(1) + ""","CanDownload":true}"""
        path == "/Items" && query("sortBy") == "Random" -> page((0..7).map { movie(it) })
        path == "/Items" && query("filters") == "IsPlayed" -> page((0..11).map { i -> episode(i).replace(data(i), """"UserData":{"Played":true,"LastPlayedDate":"${java.time.Instant.now().minusSeconds(86_400L * (i / 2))}"}""") } + movie(1).replace(data(1), """"UserData":{"Played":true,"LastPlayedDate":"${java.time.Instant.now()}"}"""))
        path == "/Items" && query("searchTerm") != null -> page((0..5).map { movie(it) } + series(0) + episode(1) + episode(2))
        path == "/Items" && query("ids") != null -> page(query("ids")!!.split(",").mapNotNull { id -> id.drop(1).toIntOrNull()?.let { if (id[0] == 's') series(it) else movie(it) } })
        path == "/Items" -> (query("startIndex")?.toInt() ?: 0).let { at -> page((at until minOf(at + 60, 1204)).map { movie(it) }, 1204) }
        else -> null
    }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        asked += "${request.method} ${request.url.encodedPath}?${request.url.query.orEmpty()}"
        if (path.startsWith("/Manubrium/Requests")) {
            if (request.method == "POST") bodies += request.body?.utf8().orEmpty()
            val (code, text) = requests[(path + request.url.query?.let { "?$it" }.orEmpty()).removePrefix("/Manubrium/Requests")] ?: (404 to "")
            return MockResponse.Builder().code(code).body(text).build()
        }
        if ("/Images/" in path) {
            // logos are left out, so titles show in words
            val wide = path.endsWith("Backdrop") || path.contains("/Items/e")
            return MockResponse.Builder().addHeader("Content-Type", "image/png").body(Buffer().write(picture(path.hashCode(), wide))).build()
        }
        val body = answer(path, request.url::queryParameter) ?: return MockResponse.Builder().code(404).build()
        return MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
    }

    private fun picture(seed: Int, wide: Boolean): ByteArray {
        val (w, h) = if (wide) 640 to 360 else 240 to 360
        val hue = (seed and 0xffff) / 65535f
        val image = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply {
            paint = GradientPaint(0f, 0f, Color.getHSBColor(hue, 0.5f, 0.75f), w.toFloat(), h.toFloat(), Color.getHSBColor(hue + 0.2f, 0.7f, 0.25f))
            fillRect(0, 0, w, h)
        }
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }
}

private val OPTIONS = listOf(
    DownloadOption(null, 17_000_000, 17_200_000_000, exact = true),
    DownloadOption(DownloadQuality("1080p", 1080, 6_000_000), 6_000_000, 6_100_000_000, exact = false),
    DownloadOption(DownloadQuality("720p", 720, 3_500_000), 3_500_000, 3_500_000_000, exact = false),
)

/** An app wired to [server], with stand-ins for everything that needs a real device. */
fun testGraph(app: Application, server: FakeServer, signedIn: Boolean = true): Graph {
    val graph = Graph(app)
    val account = Account(server.address, "Home server", "u1", "Robin", userImageTag = "t", deviceId = "test", token = "test")
    val accounts = MutableStateFlow(if (signedIn) listOf(account) else emptyList())
    val active = MutableStateFlow(if (signedIn) account else null)
    graph.swap("accounts", fake<Accounts>("getAll" to { accounts }, "getActive" to { active }, "deviceIdForSignIn" to { "test" }))
    val film = Item(id = "m2", name = "Paper Moons", type = "Movie", productionYear = 1992, imageTags = mapOf("Primary" to "p"))
    fun copy(id: String, status: DownloadStatus, item: Item = film.copy(id = id), size: Long = 1_300_000_000, received: Long = size, quality: DownloadQuality? = null) =
        Download(id = "d-$id", account = account.key, itemId = id, item = item, source = MediaSource(), size = size, received = received, status = status, quality = quality)
    val downloads = listOf(
        Download("d1", account.key, "m2", film, MediaSource(), size = 2_100_000_000, received = 903_000_000, status = DownloadStatus.Downloading),
        Download("d2", account.key, "m5", film.copy(id = "m5", name = "Winterlight"), MediaSource(), size = 1_300_000_000, received = 1_300_000_000, status = DownloadStatus.Done),
    ) + server.extraDownloads.map { (id, status) ->
        val episode = Item(id = id, name = "Night Crossing", type = "Episode", seriesId = "s0", seriesName = "A Longer Way Home", parentIndexNumber = 1, indexNumber = 2)
        copy(id, status, episode, 700_000_000, when (status) { DownloadStatus.Done -> 640_000_000; DownloadStatus.Queued -> 0; else -> 280_000_000 }, DownloadQuality("720p", 720, 4_000_000))
    }
    graph.swap("downloads", fake<Downloads>("add" to { server.asked += "ADD" }, "options" to { OPTIONS }, "pause" to { server.asked += "PAUSE" }, "getList" to { MutableStateFlow(downloads) }, "resumeTicks" to { 0L }, "freeBytes" to { 40_000_000_000L }))
    graph.swap("negotiator", fake<Negotiator>("resolve" to { PlaySource(MediaSource(id = "m2", container = "mkv"), "", PlayMethod.DirectPlay) }))
    graph.swap("changes", fake<ServerChanges>("getChanged" to { MutableSharedFlow<Unit>() }))
    graph.swap("watchlist", fake<Watchlist>("getIds" to { MutableStateFlow(if (signedIn) listOf("m4", "s1", "m7") else emptyList()) }))
    graph.swap("together", fake<Together>("getState" to { MutableStateFlow(Together.State()) }, "groups" to { emptyList<Together.Group>() }))
    graph.swap("remote", fake<RemoteControls>("getSessions" to { MutableStateFlow(emptyList<SessionInfo>()) }, "getSelected" to { MutableStateFlow<SessionInfo?>(null) }, "watch" to { flowOf(emptyList<SessionInfo>()) }))
    graph.swap("playback", fake<Playback>("getState" to { MutableStateFlow(PlaybackState()) }))
    graph.swap("device", fake<DeviceSupport>("capabilities" to { listOf("H.264" to true, "HEVC" to true, "HEVC 10-bit" to true, "AV1" to false, "Dolby Vision" to false) }))
    graph.swap("discovery", fake<Discovery>("find" to { flowOf(listOf(Discovery.Found("http://192.168.1.20:8096", "Living room", "x"))) }))
    graph.swap("updates", fake<Updates>("getState" to { MutableStateFlow(Updates.State.Failed) }))
    // the newer decoder and hardware pictures don't work off a device
    SingletonImageLoader.setUnsafe(graph.imageLoader().newBuilder().allowHardware(false).crossfade(false).components(ComponentRegistry.Builder().add(OkHttpNetworkFetcherFactory(callFactory = { graph.http })).add(BitmapFactoryDecoder.Factory()).build()).build())
    return graph
}

private fun Graph.swap(name: String, value: Any) = Graph::class.java.getDeclaredField("$name\$delegate").run {
    isAccessible = true
    set(this@swap, lazyOf(value))
}

/** Answers the given methods; the rest do nothing. */
private inline fun <reified T : Any> fake(vararg answers: Pair<String, () -> Any?>): T {
    val known = answers.toMap()
    return Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
        when {
            method.name in known -> known.getValue(method.name)()
            method.returnType == Boolean::class.javaPrimitiveType -> false
            method.returnType == Long::class.javaPrimitiveType -> 0L
            method.returnType == Int::class.javaPrimitiveType -> 0
            method.returnType == Void.TYPE -> null
            method.parameterTypes.lastOrNull()?.name == "kotlin.coroutines.Continuation" -> Unit
            else -> null
        }
    } as T
}
