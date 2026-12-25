package app.manubrium.android.core

import android.app.Application
import app.manubrium.android.data.AccountStore
import app.manubrium.android.data.CastManager
import app.manubrium.android.data.ChangeFeed
import app.manubrium.android.data.DeviceProfiles
import app.manubrium.android.data.DownloadStore
import app.manubrium.android.data.LanDiscovery
import app.manubrium.android.data.PlayNegotiator
import app.manubrium.android.data.PluginRequests
import app.manubrium.android.data.QueueStore
import app.manubrium.android.data.RemoteControlStore
import app.manubrium.android.data.RemoteReceiver
import app.manubrium.android.data.ServerWatchlist
import app.manubrium.android.data.SocketClient
import app.manubrium.android.data.SyncPlay
import app.manubrium.android.data.TrackPicker
import app.manubrium.android.data.UpdateChecker
import app.manubrium.android.data.buildImageLoader
import app.manubrium.android.player.PlaybackEngine
import app.manubrium.android.platform.PlatformHooks
import app.manubrium.android.ui.nav.Navigator
import coil3.ImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Makes and connects the app's parts. One per process. */
class Graph(val app: Application) {
    /** Lives as long as the process. Main thread; work that blocks switches by itself. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = SettingsStore(app)
    val http: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 }) // a screen of posters comes from one server
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    val accounts: Accounts by lazy { AccountStore(app) }
    val api: JellyfinApi by lazy { JellyfinApi(http, accounts) }
    val cache = MemoryCache(CoroutineScope(SupervisorJob() + Dispatchers.Default))
    val navigator = Navigator()

    private val noticeFlow = MutableSharedFlow<Notice>(extraBufferCapacity = 8)
    val notices: SharedFlow<Notice> = noticeFlow

    val socket: LiveSocket by lazy { SocketClient(this) }
    val changes: ServerChanges by lazy { ChangeFeed(this) }
    val watchlist: Watchlist by lazy { ServerWatchlist(this) }
    val queue: PlayQueue by lazy { QueueStore() }
    val tracks: TrackMemory by lazy { TrackPicker(this) }
    val device: DeviceSupport by lazy { DeviceProfiles(app) }
    val negotiator: Negotiator by lazy { PlayNegotiator(this) }
    val playback: Playback by lazy { PlaybackEngine(this) }
    val together: Together by lazy { SyncPlay(this) }
    val remoteTarget: RemoteTarget by lazy { RemoteReceiver(this) }
    val remote: RemoteControls by lazy { RemoteControlStore(this) }
    val casting: Casting by lazy { CastManager(this) }
    val downloads: Downloads by lazy { DownloadStore(this) }
    val discovery: Discovery by lazy { LanDiscovery(app) }
    val requests: Requests by lazy { PluginRequests(this) }
    val updates: Updates by lazy { UpdateChecker(this) }

    fun start() {
        scope.launch {
            accounts.active.distinctUntilChangedBy { it?.key }.drop(1).collect {
                cache.clear()
                if (playback.state.value.active) playback.close()
            }
        }
        together.start()
        remoteTarget.start()
        changes.start()
        downloads.start()
        requests.start()
        socket.start()
        PlatformHooks.start(this)
    }

    /** Shows a short message at the bottom of the screen. */
    fun notice(text: String, action: String? = null, durationMs: Long = 3500, onAction: (() -> Unit)? = null) {
        noticeFlow.tryEmit(Notice(text, durationMs, action, onAction))
    }

    fun imageLoader(): ImageLoader = buildImageLoader(this)
}
