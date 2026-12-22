package app.manubrium.android.platform

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.manubrium.android.MainActivity
import app.manubrium.android.R
import app.manubrium.android.core.Graph
import app.manubrium.android.core.Item
import app.manubrium.android.core.episodeLabel
import app.manubrium.android.core.quietly
import app.manubrium.android.data.isoMs
import app.manubrium.android.graph

/** Episodes added after [since] to shows in [followed], per show. */
internal fun newEpisodes(episodes: List<Item>, followed: Set<String>, since: Long): Map<String, List<Item>> =
    episodes.filter { it.seriesId in followed && (isoMs(it.dateCreated) ?: 0) > since }.groupBy { it.seriesId!! }

internal fun describeNew(episodes: List<Item>): String {
    val one = episodes.singleOrNull() ?: return "${episodes.size} new episodes"
    return listOf(episodeLabel(one), one.name).filter { it.isNotEmpty() }.joinToString(" · ")
}

/** Once a day: tells about new episodes, if wanted, and freshens the widget. */
class DailyCheck(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        if (graph.accounts.active.value == null) return Result.success()
        if (graph.settings.now.newEpisodeAlerts) quietly { alerts(graph) } ?: return if (runAttemptCount < 3) Result.retry() else Result.success()
        ContinueWatching.refresh(graph)
        return Result.success()
    }

    private suspend fun alerts(graph: Graph) {
        val account = graph.accounts.active.value ?: return
        val latest = graph.api.items(
            mapOf(
                "includeItemTypes" to "Episode", "recursive" to true, "isMissing" to false, "filters" to "IsUnplayed",
                "sortBy" to "DateCreated", "sortOrder" to "Descending", "limit" to 100, "fields" to "DateCreated",
            ),
        ).items
        val newest = latest.mapNotNull { isoMs(it.dateCreated) }.maxOrNull() ?: return
        val prefs = applicationContext.getSharedPreferences("new-episodes", Context.MODE_PRIVATE)
        val since = prefs.getLong(account.key, -1)
        if (since >= 0 && newest > since) { // the first time only remembers what is there
            quietly { graph.watchlist.load() }
            val favorites = graph.api.items(mapOf("includeItemTypes" to "Series", "recursive" to true, "filters" to "IsFavorite", "fields" to null)).items.map { it.id }
            val watching = graph.api.nextUp(100).items.mapNotNull { it.seriesId }
            newEpisodes(latest, (watching + favorites + graph.watchlist.ids.value).toSet(), since).forEach { (series, episodes) -> tell(graph, series, episodes) }
        }
        prefs.edit { putLong(account.key, maxOf(newest, since)) }
    }

    private fun tell(graph: Graph, series: String, episodes: List<Item>) {
        val context = applicationContext
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT).setName(context.getString(R.string.channel_episodes)).build())
        val hidden = graph.settings.now.appLock
        val link = "manubrium://item/${episodes.singleOrNull()?.id ?: series}".toUri()
        val open = PendingIntent.getActivity(context, 0, Intent(Intent.ACTION_VIEW, link, context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (hidden) "New episodes" else episodes.first().seriesName ?: "New episodes")
            .setContentText(if (hidden) "A show you follow has something new." else describeNew(episodes))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // without the permission there is simply no notification
        try {
            manager.notify("episodes", series.hashCode(), notification)
        } catch (_: SecurityException) {
        }
    }

    private companion object {
        const val CHANNEL = "episodes"
    }
}
