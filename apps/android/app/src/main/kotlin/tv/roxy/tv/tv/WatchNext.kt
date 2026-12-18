package tv.roxy.tv.tv

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import timber.log.Timber
import tv.roxy.tv.BuildConfig
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.isTelevision
import java.io.File

/**
 * Android TV's "Watch Next" row on the launcher's Home (Netflix, Prime and Jellyfin
 * write there too): one row per title the profile is part-way through. The player
 * publishes when it pauses or stops, with the position and the clock as the sort key,
 * and removes the row when the title finishes. The row also follows the server's own
 * Continue Watching ([sync]): at the app's stop, when the server says watch state changed,
 * and every hour ([WatchNextJob]), so what was watched on the phone or the web shows here
 * too. Thumbnails come from [ImageProvider], since the launcher cannot reach the server;
 * the file is written before the row.
 *
 * Row ids are kept per item in a small preferences file so later reports update the
 * same row instead of adding one. TV only: phones have no launcher row to feed.
 */
object WatchNext {
    private const val PREFS = "watchnext"
    private const val SCHEME = "roxytv"
    private val lock = Mutex()

    fun thumbDir(context: Context): File = File(context.cacheDir, "watchnext")
    fun thumbFile(context: Context, itemId: String): File = File(thumbDir(context), itemId.filter { it.isLetterOrDigit() || it == '-' } + ".jpg")

    private fun authority(): String = BuildConfig.APPLICATION_ID + ".images"

    /** What the launcher fires: `roxytv://play/<itemId>`, handled by MainActivity, which resumes the item. */
    fun resumeUri(itemId: String): Uri = Uri.parse("$SCHEME://play/$itemId")

    /** A title's page, opened in the app: `roxytv://open/<id>?movie=0|1&title=` (the player's "Go to Details"). */
    fun detailsUri(id: String, movie: Boolean, title: String): Uri =
        Uri.parse("$SCHEME://open/$id").buildUpon().appendQueryParameter("movie", if (movie) "1" else "0").appendQueryParameter("title", title).build()

    data class OpenDetails(val id: String, val movie: Boolean, val title: String)

    fun detailsFrom(uri: Uri?): OpenDetails? {
        val u = uri?.takeIf { it.scheme == SCHEME && it.host == "open" } ?: return null
        val id = u.pathSegments?.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return OpenDetails(id, u.getQueryParameter("movie") == "1", u.getQueryParameter("title").orEmpty())
    }

    fun itemIdFrom(uri: Uri?): String? =
        uri?.takeIf { it.scheme == SCHEME && it.host == "play" }?.pathSegments?.firstOrNull()?.takeIf { it.isNotBlank() }

    fun supported(context: Context): Boolean = Build.VERSION.SDK_INT >= 26 && isTelevision(context)

    /**
     * Insert or update the row for [item] at [positionMs] of [durationMs]. Call off the main
     * thread. [engagedAtMs]: when it was last watched, for the launcher's order (now, unless
     * the server says when).
     */
    suspend fun publish(app: RoxyApp, item: Item, positionMs: Long, durationMs: Long, engagedAtMs: Long? = null) {
        if (!supported(app) || positionMs <= 0) return
        // The server counts 90 % as watched (and resets the position to 0); a row kept past
        // that would offer "Continue" on a finished episode and then start it over.
        if (durationMs > 0 && positionMs >= durationMs * 0.90) { remove(app, item.id); return }
        withContext(Dispatchers.IO) {
            lock.withLock {
                runCatching {
                    val thumb = cacheThumb(app, item)
                    val series = item.isEpisode
                    val builder = WatchNextProgram.Builder()
                        .setType(if (series) TvContractCompat.PreviewPrograms.TYPE_TV_EPISODE else TvContractCompat.PreviewPrograms.TYPE_MOVIE)
                        .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                        .setTitle(if (series) item.seriesTitle ?: item.title else item.title)
                        .setIntentUri(Uri.parse(Intent(Intent.ACTION_VIEW, resumeUri(item.id)).setPackage(BuildConfig.APPLICATION_ID).toUri(Intent.URI_INTENT_SCHEME)))
                        .setInternalProviderId(item.id)
                        .setLastEngagementTimeUtcMillis(engagedAtMs ?: System.currentTimeMillis())
                        .setLastPlaybackPositionMillis(positionMs.toInt())
                        .setSearchable(true)
                        .setBrowsable(true)
                    if (durationMs > 0) builder.setDurationMillis(durationMs.toInt())
                    if (series) {
                        builder.setEpisodeTitle(item.title)
                        item.seasonAired?.let { builder.setSeasonNumber(it) }
                        (item.indexAired ?: item.indexAbsolute)?.let { builder.setEpisodeNumber(it) }
                    }
                    if (thumb != null) {
                        val uri = Uri.parse("content://${authority()}/items/${thumbFile(app, item.id).nameWithoutExtension}/thumb")
                        builder.setThumbnailUri(uri).setPosterArtUri(uri)
                    }
                    val values = builder.build().toContentValues()
                    val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    val existing = prefs.getLong(item.id, -1L)
                    val updated = existing >= 0 && app.contentResolver.update(TvContractCompat.buildWatchNextProgramUri(existing), values, null, null) > 0
                    if (!updated) {
                        val row = app.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values)
                        val id = row?.let { ContentUris.parseId(it) } ?: -1L
                        prefs.edit().putLong(item.id, id).apply()
                        Timber.i("watch next: inserted %s row=%d pos=%dms", item.id, id, positionMs)
                    } else Timber.d("watch next: updated %s row=%d pos=%dms", item.id, existing, positionMs)
                }.onFailure { Timber.w("watch next publish failed: %s", it.message) }
            }
        }
    }

    /** The title finished (or was marked watched): its row goes. */
    suspend fun remove(app: RoxyApp, itemId: String) {
        if (!supported(app)) return
        withContext(Dispatchers.IO) {
            lock.withLock {
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val id = prefs.getLong(itemId, -1L)
                if (id < 0) return@withLock
                runCatching { app.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(id), null, null) }
                    .onFailure { Timber.w("watch next delete failed: %s", it.message) }
                prefs.edit().remove(itemId).apply()
                thumbFile(app, itemId).delete()
            }
        }
    }

    /**
     * The rows belong to the profile that made them. When a different profile (or another
     * login) is in use, the old profile's rows leave the launcher: picking one would play and
     * record progress as the new profile.
     */
    suspend fun keepFor(app: RoxyApp, profileId: String?) {
        if (!supported(app)) return
        withContext(Dispatchers.IO) {
            lock.withLock {
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val owner = prefs.getString(OWNER_KEY, null)
                if (owner == profileId) return@withLock
                for ((itemId, value) in prefs.all) {
                    if (itemId == OWNER_KEY) continue
                    val id = value as? Long ?: continue
                    runCatching { app.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(id), null, null) }
                        .onFailure { Timber.w("watch next delete failed: %s", it.message) }
                    thumbFile(app, itemId).delete()
                }
                prefs.edit().clear().putString(OWNER_KEY, profileId).apply()
                app.getSharedPreferences(DISMISSED, Context.MODE_PRIVATE).edit().clear().apply()
                Timber.i("watch next: cleared rows of another profile")
            }
        }
    }

    private const val OWNER_KEY = "__profile"
    /** The titles the viewer removed from the row, with the position each stood at then (see [WatchNextSync]). */
    private const val DISMISSED = "watchnext-dismissed"

    /**
     * The row brought in line with the server's Continue Watching (the rules are
     * [WatchNextSync]'s): rows of titles finished or started elsewhere, removed or added.
     * Call off the main thread. Nothing off a TV, signed out, or with the server away (the
     * row stays as it is).
     */
    suspend fun sync(app: RoxyApp) {
        if (!supported(app)) return
        val session = app.prefs.session.value
        if (!session.isLoggedIn) return
        keepFor(app, session.profileId)
        val items = try { app.api.resume(limit = SYNC_LIMIT).items } catch (t: kotlinx.coroutines.CancellationException) { throw t } catch (t: Throwable) {
            Timber.i("watch next: not synced, the server did not answer (%s)", t.message)
            return
        }
        val byId = items.associateBy { it.id }
        val wants = items.map { WatchNextSync.Want(it.id, it.userData?.positionMs ?: 0, it.runtimeMs ?: it.primarySource?.durationMs ?: 0, playedAtMs(it.userData?.lastPlayedAt)) }
        val plan = withContext(Dispatchers.IO) {
            lock.withLock {
                val rows = readRows(app) ?: return@withLock null
                val gone = app.getSharedPreferences(DISMISSED, Context.MODE_PRIVATE)
                val dismissed = gone.all.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()
                val p = WatchNextSync.plan(wants, rows, dismissed)
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                for (r in p.delete) {
                    runCatching { app.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(r.rowId), null, null) }
                        .onFailure { Timber.w("watch next delete failed: %s", it.message) }
                    if (prefs.getLong(r.itemId, -1L) == r.rowId) prefs.edit().remove(r.itemId).apply()
                    if (r.itemId !in byId) thumbFile(app, r.itemId).delete()
                }
                gone.edit().clear().apply { p.dismissed.forEach { (id, at) -> putLong(id, at) } }.apply()
                p
            }
        } ?: return
        for (w in plan.write) byId[w.itemId]?.let { publish(app, it, w.positionMs, w.durationMs, engagedAtMs = w.playedAtMs.takeIf { at -> at > 0 }) }
        if (plan.write.isNotEmpty() || plan.delete.isNotEmpty()) Timber.i("watch next: synced with the server (%d written, %d removed)", plan.write.size, plan.delete.size)
    }

    /** How many titles in progress the row is made from (the launcher shows a handful per app). */
    private const val SYNC_LIMIT = 20

    private fun playedAtMs(iso: String?): Long = iso?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L

    /** The app's rows on the launcher (the provider gives an app its own only); null when they cannot be read. */
    private fun readRows(app: RoxyApp): List<WatchNextSync.Row>? = runCatching {
        app.contentResolver.query(TvContractCompat.WatchNextPrograms.CONTENT_URI, null, null, null, null)?.use { c ->
            val out = ArrayList<WatchNextSync.Row>()
            while (c.moveToNext()) {
                val p = WatchNextProgram.fromCursor(c)
                val itemId = p.internalProviderId ?: continue
                out += WatchNextSync.Row(itemId, p.id, p.isBrowsable, p.lastPlaybackPositionMillis.toLong())
            }
            out
        } ?: emptyList()
    }.onFailure { Timber.w("watch next: rows not read (%s)", it.message) }.getOrNull()

    /** A 480-wide 16:9 JPEG of the item's still (or its backdrop) in the cache; null when the server has none. */
    private fun cacheThumb(app: RoxyApp, item: Item): File? {
        val url = app.api.imageUrl(item, if (item.isEpisode) "thumb" else "backdrop", 480) ?: app.api.imageUrl(item, "poster", 320) ?: return null
        val file = thumbFile(app, item.id)
        if (file.isFile && file.length() > 0 && System.currentTimeMillis() - file.lastModified() < 7L * 24 * 3600 * 1000) return file
        thumbDir(app).mkdirs()
        return runCatching {
            app.api.http.newCall(Request.Builder().url(url).build()).execute().use { res ->
                if (!res.isSuccessful) return null
                val tmp = File(file.path + ".part")
                tmp.outputStream().use { out -> res.body?.byteStream()?.copyTo(out) }
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
                file
            }
        }.onFailure { Timber.w("watch next thumb failed: %s", it.message) }.getOrNull()
    }
}
