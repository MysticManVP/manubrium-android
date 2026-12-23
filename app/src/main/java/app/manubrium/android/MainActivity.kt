package app.manubrium.android

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import app.manubrium.android.core.PlayRequest
import app.manubrium.android.ui.AppLock
import app.manubrium.android.ui.AppRoot
import app.manubrium.android.ui.canLock
import app.manubrium.android.ui.nav.DetailsRoute
import app.manubrium.android.ui.nav.DownloadsRoute
import app.manubrium.android.ui.nav.SearchRoute
import app.manubrium.android.ui.nav.play
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private val inPictureInPicture = mutableStateOf(false)

    /** Set by the player screen while it is showing. */
    val playerShowing = mutableStateOf(false)

    lateinit var lock: AppLock
        private set

    private val lockable get() = graph.settings.now.appLock && canLock(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lock = AppLock(lockable)
        setContent { AppRoot(graph, inPictureInPicture.value, playerShowing) }
        if (savedInstanceState == null) open(intent)
        lifecycleScope.launch { askForNotifications() }
        lifecycleScope.launch {
            graph.playback.state.map { Triple(it.playing, it.videoWidth, it.videoHeight) }.distinctUntilChanged().collect { updatePictureInPicture() }
        }
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** Asked the first time there is something to show: playback controls or a download. */
    private suspend fun askForNotifications() {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        combine(graph.playback.state, graph.downloads.list, graph.settings.flow) { p, d, s -> p.playing || d.isNotEmpty() || s.newEpisodeAlerts }.first { it }
        val asked = getSharedPreferences("asked", MODE_PRIVATE)
        if (asked.getBoolean("notifications", false)) return
        asked.edit { putBoolean("notifications", true) }
        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    /** Links, shortcuts and notifications. */
    private fun open(intent: Intent?) {
        when (intent?.action) {
            "app.manubrium.SEARCH" -> graph.navigator.tab(SearchRoute)
            "app.manubrium.DOWNLOADS" -> graph.navigator.tab(DownloadsRoute)
            "app.manubrium.PLAYER" -> if (graph.playback.state.value.active) graph.navigator.showPlayer()
            Intent.ACTION_VIEW -> {
                val id = intent.data?.lastPathSegment?.takeIf { Regex("[\\w-]{1,64}").matches(it) } ?: return
                if (graph.accounts.active.value == null) return
                if (intent.data?.host == "play") {
                    val request = PlayRequest(id, intent.data?.getQueryParameter("t")?.toLongOrNull()?.coerceAtLeast(0) ?: 0)
                    lock.returned(lockable) // a link can arrive before the app counts as reopened
                    lock.whenUnlocked { graph.play(request) } // nothing is heard or shown in notifications while locked
                } else graph.navigator.to(DetailsRoute(id))
            }
        }
    }

    private val canShrink get() = playerShowing.value && graph.settings.now.pictureInPicture && graph.playback.state.value.let { it.playing && !it.casting } &&
        packageManager.hasSystemFeature("android.software.picture_in_picture")

    private fun params(): PictureInPictureParams = PictureInPictureParams.Builder().apply {
        val s = graph.playback.state.value
        // Android refuses shapes beyond 2.39:1
        if (s.videoWidth > 0 && s.videoHeight > 0) {
            val ratio = (s.videoWidth.toFloat() / s.videoHeight).coerceIn(0.42f, 2.38f)
            setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        }
        if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(canShrink)
    }.build()

    fun updatePictureInPicture() {
        if (packageManager.hasSystemFeature("android.software.picture_in_picture")) runCatching { setPictureInPictureParams(params()) }
    }

    fun enterSmallWindow() {
        runCatching { enterPictureInPictureMode(params()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && canShrink) enterSmallWindow()
    }

    override fun onPictureInPictureModeChanged(active: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(active, newConfig)
        inPictureInPicture.value = active
    }

    override fun onStop() {
        super.onStop()
        val s = graph.playback.state.value
        // left the app (or closed the small window): stop, unless the sound may go on
        if (!isChangingConfigurations && playerShowing.value && !s.casting && !graph.settings.now.backgroundAudio) graph.playback.pauseHere()
    }
}
