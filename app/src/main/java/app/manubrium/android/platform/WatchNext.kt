package app.manubrium.android.platform

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.TvContractCompat.WatchNextPrograms
import androidx.tvprovider.media.tv.WatchNextProgram
import app.manubrium.android.core.TICKS_PER_MS

/** The "Continue watching" row that Android TV shows on its own home screen. */
internal object WatchNext {
    private fun shown(context: Context) = context.getSharedPreferences("watch-next", Context.MODE_PRIVATE)
    private const val HIDDEN = "hidden:"

    /** Two minutes in, or 3% of something short. */
    internal fun started(s: Started): Boolean = s.positionTicks / TICKS_PER_MS >= 120_000 || s.percent >= 3

    @Synchronized
    fun show(context: Context, list: List<Started>) {
        val prefs = shown(context)
        val resolver = context.contentResolver
        val wanted = list.filter(::started).associateBy { it.id }
        val known = prefs.all
        // some TVs have no such row, or don't let apps use it
        runCatching {
            prefs.edit {
                for ((key, value) in known) {
                    // removed by the viewer: it may come back once it was finished or started anew
                    if (key.startsWith(HIDDEN)) {
                        if (list.none { it.id == key.removePrefix(HIDDEN) }) remove(key)
                    } else if (key !in wanted) {
                        resolver.delete(TvContractCompat.buildWatchNextProgramUri(value as Long), null, null)
                        remove(key)
                    }
                }
                for ((id, s) in wanted) {
                    if ("$HIDDEN$id" in known) continue
                    val program = known[id] as? Long
                    val values = values(s)
                    if (program != null && resolver.update(TvContractCompat.buildWatchNextProgramUri(program), values, null, null) > 0) continue
                    resolver.insert(WatchNextPrograms.CONTENT_URI, values)?.let { putLong(id, ContentUris.parseId(it)) }
                }
            }
        }
    }

    @SuppressLint("RestrictedApi") // the library's own builder, marked so by mistake
    private fun values(s: Started) = WatchNextProgram.Builder()
        .setWatchNextType(WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
        .setLastEngagementTimeUtcMillis(s.lastPlayed.takeIf { it > 0 } ?: System.currentTimeMillis())
        .setType(if (s.episode) WatchNextPrograms.TYPE_TV_EPISODE else WatchNextPrograms.TYPE_MOVIE)
        .setTitle(s.title)
        .setDescription(s.detail)
        .apply {
            if (s.episode) {
                setEpisodeTitle(s.detail)
                s.season?.let { setSeasonNumber(it) }
                s.number?.let { setEpisodeNumber(it) }
            }
            s.picture?.let { setPosterArtUri(it.toUri()) }
        }
        .setLastPlaybackPositionMillis((s.positionTicks / TICKS_PER_MS).toInt())
        .setDurationMillis((s.lengthTicks / TICKS_PER_MS).toInt())
        .setIntentUri("manubrium://play/${s.id}?t=${s.positionTicks}".toUri())
        .setInternalProviderId(s.id)
        .setContentId(s.id)
        .build().toContentValues()

    @Synchronized
    fun removed(context: Context, program: Long) {
        val prefs = shown(context)
        val id = prefs.all.entries.find { it.value == program }?.key ?: return
        prefs.edit {
            remove(id)
            putBoolean("$HIDDEN$id", true)
        }
        runCatching { context.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(program), null, null) }
    }
}

/** The viewer took a title off the TV's row. */
class WatchNextRemoved : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TvContractCompat.ACTION_WATCH_NEXT_PROGRAM_BROWSABLE_DISABLED) return
        val program = intent.getLongExtra(TvContractCompat.EXTRA_WATCH_NEXT_PROGRAM_ID, -1)
        if (program >= 0) WatchNext.removed(context, program)
    }
}
