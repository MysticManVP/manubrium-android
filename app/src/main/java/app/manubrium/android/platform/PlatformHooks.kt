package app.manubrium.android.platform

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import app.manubrium.android.core.Graph
import app.manubrium.android.data.Foreground
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** Keeps the widget, shortcuts, TV rows and background jobs up to date. */
object PlatformHooks {
    private const val DAILY = "daily"

    fun start(graph: Graph) {
        graph.scope.launch {
            merge(
                Foreground.flow.filter { it },
                graph.accounts.active.map { it?.key }.distinctUntilChanged().drop(1),
                graph.settings.flow.map { it.appLock }.distinctUntilChanged().drop(1),
                graph.playback.state.map { it.active }.distinctUntilChanged().drop(1).filter { !it },
                graph.changes.changed,
            ).debounce(2000).collect {
                graph.negotiator.settled()
                ContinueWatching.refresh(graph)
            }
        }
        graph.scope.launch {
            graph.settings.flow.map { it.newEpisodeAlerts }.distinctUntilChanged().collect { schedule(graph) }
        }
        // Shortly after launch, then twice a day for people who leave the app open.
        graph.scope.launch {
            Foreground.flow.first { it }
            delay(4000)
            while (true) {
                Foreground.flow.first { it }
                if (graph.settings.now.checkUpdates) graph.updates.check()
                delay(12 * 3600_000L)
            }
        }
    }

    /** The daily job runs only while there is a use for it. */
    internal fun schedule(graph: Graph) {
        val widget = runCatching { AppWidgetManager.getInstance(graph.app).getAppWidgetIds(ComponentName(graph.app, ContinueReceiver::class.java)).isNotEmpty() }.getOrDefault(false)
        val work = WorkManager.getInstance(graph.app)
        if (!widget && !graph.settings.now.newEpisodeAlerts) {
            work.cancelUniqueWork(DAILY)
            return
        }
        val request = PeriodicWorkRequestBuilder<DailyCheck>(24, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        work.enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}
