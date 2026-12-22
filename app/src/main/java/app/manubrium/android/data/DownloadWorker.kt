package app.manubrium.android.data

import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.manubrium.android.MainActivity
import app.manubrium.android.R
import app.manubrium.android.core.DownloadStatus
import app.manubrium.android.core.fileSize
import app.manubrium.android.graph
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/** Keeps downloads going after the app is left, with their progress in a notification. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val store get() = applicationContext.graph.downloads as DownloadStore

    override suspend fun getForegroundInfo(): ForegroundInfo {
        NotificationManagerCompat.from(applicationContext).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW).setName(applicationContext.getString(R.string.channel_downloads)).setShowBadge(false).build(),
        )
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(NOTIFICATION, notification())
    }

    /**
     * Android may stop this early, at the latest after six hours in the foreground. The engine then puts the
     * download back in the queue, and WorkManager runs an interrupted worker again by itself.
     */
    override suspend fun doWork(): Result {
        // Android refuses this when the app isn't in use; the download then runs in shorter stretches
        runCatching { setForeground(getForegroundInfo()) }
        coroutineScope {
            val progress = launch { store.engine.items.sample(1000).collect { show() } }
            store.engine.drain()
            progress.cancel()
        }
        return Result.success()
    }

    private fun show() {
        // without the permission there is simply no notification
        try {
            NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION, notification())
        } catch (_: SecurityException) {
        }
    }

    private fun notification(): Notification {
        val all = store.engine.items.value
        val now = all.find { it.status == DownloadStatus.Downloading }
        val waiting = all.count { it.status == DownloadStatus.Queued }
        val open = PendingIntent.getActivity(
            applicationContext, 0,
            Intent(applicationContext, MainActivity::class.java).setAction("app.manubrium.DOWNLOADS"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(applicationContext, CHANNEL).apply {
            setSmallIcon(R.drawable.ic_notification)
            setContentIntent(open)
            setOngoing(true)
            setOnlyAlertOnce(true)
            setCategory(NotificationCompat.CATEGORY_PROGRESS)
            setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            // with the app locked, titles stay inside it
            val hidden = applicationContext.graph.settings.now.appLock
            setContentTitle(if (now == null || hidden) "Downloading" else listOfNotNull(now.item.seriesName, now.item.name).joinToString(" · "))
            if (now != null) {
                val converted = now.quality != null
                val known = if (converted) now.piecesTotal > 0 else now.size > 0
                val percent = when {
                    !known -> 0
                    converted -> (now.pieces * 100L / now.piecesTotal).toInt().coerceIn(0, 100)
                    else -> (now.received * 100 / now.size).toInt().coerceIn(0, 100)
                }
                val size = if (now.size > 0) (if (converted) "about " else "") + fileSize(now.size) else null
                val progress = if (known) "$percent%" + (size?.let { " of $it" } ?: "") else size
                setContentText(listOfNotNull("Converting and downloading".takeIf { converted }, progress, "$waiting more waiting".takeIf { waiting > 0 }).joinToString(" · "))
                setProgress(100, percent, !known)
                val pause = Intent(applicationContext, DownloadPause::class.java).putExtra("id", now.id)
                addAction(0, "Pause", PendingIntent.getBroadcast(applicationContext, 0, pause, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else setProgress(0, 0, true)
        }.build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION = 20
        private const val NAME = "downloads"

        fun enqueue(context: Context, wifiOnly: Boolean) {
            // no demand for internet: the server may be on a network without it. And a VPN home is fine.
            val network = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .apply { if (wifiOnly) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }.build()
            val constraints = Constraints.Builder().setRequiredNetworkRequest(network, if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<DownloadWorker>().setConstraints(constraints).build())
        }
    }
}

/** "Pause" in the notification. */
class DownloadPause : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.graph.downloads.pause(intent.getStringExtra("id") ?: return)
    }
}
