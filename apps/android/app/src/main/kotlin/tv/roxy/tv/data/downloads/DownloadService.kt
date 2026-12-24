package tv.roxy.tv.data.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request
import timber.log.Timber
import tv.roxy.tv.MainActivity
import tv.roxy.tv.R
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Foreground service that works through the download queue one video at a time (like
 * Netflix), resuming from the bytes already on disk with HTTP ranges. Small things first
 * (poster, backdrop, logo, episode thumb, sidecar subtitles), then the video. It exits
 * when nothing is queued; [Downloads.kick] starts it again when something is.
 *
 * Progress and state go through [Downloads.update]; the service never owns state. A
 * pause or delete made in the UI is noticed between chunks.
 */
class DownloadService : Service() {

    companion object {
        private const val ACTION_START = "tv.roxy.tv.downloads.START"
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 41
        private const val NOTIFY_INTERVAL_MS = 1000L
        private const val PROGRESS_INTERVAL_MS = 400L
        /** How long the service waits for a server that went away before it stops (the queue stays). */
        private const val MAX_SERVER_WAIT_MS = 30 * 60_000L
        /** Failures in a row, with the server answering, before an item is marked Failed. */
        private const val MAX_TRANSIENT_FAILURES = 5
        /** Shown on an entry that is queued because the server is away. */
        const val WAITING_FOR_SERVER = "Waiting for Roxy"

        /** Set on a start asked for because something was queued or resumed (see [Downloads.kick]). */
        private const val EXTRA_QUEUE_CHANGED = "tv.roxy.tv.downloads.QUEUE_CHANGED"

        /** How long the wake lock is taken for at a time while a video's bytes come in; taken again on the way. */
        private const val WAKE_LOCK_MS = 10 * 60_000L

        fun startIntent(context: Context, queueChanged: Boolean = false): Intent =
            Intent(context, DownloadService::class.java).setAction(ACTION_START).putExtra(EXTRA_QUEUE_CHANGED, queueChanged)

        /** The notification's Pause: every download under way stops where it is (Resume on the Downloads page). */
        internal const val ACTION_PAUSE = "tv.roxy.tv.downloads.PAUSE"
        /** The notification's Cancel: the download coming in now goes (its bytes too); the rest of the queue carries on. */
        internal const val ACTION_CANCEL = "tv.roxy.tv.downloads.CANCEL"

        /** What a press on the notification opens: the Downloads page (offline audit OV-9: it opened the app wherever it was). */
        val DOWNLOADS_LINK: android.net.Uri = android.net.Uri.parse("roxytv://downloads")

        /** Whether [uri] is the notification's way to the Downloads page. */
        fun opensDownloads(uri: android.net.Uri?): Boolean = uri != null && uri.scheme == DOWNLOADS_LINK.scheme && uri.host == DOWNLOADS_LINK.host
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, t -> Timber.e(t, "download service") })
    private var worker: Job? = null
    /** Something was queued or resumed while the worker was already running (main thread only). */
    private var kickedWhileRunning = false
    /** Any other start request came in while the worker was running (main thread only). */
    private var nudgedWhileRunning = false
    /** The worker's run ended because the server stayed away ([MAX_SERVER_WAIT_MS]). */
    @Volatile private var gaveUpOnServer = false
    /** What the notification says now: a start while a worker runs says it again, unchanged. */
    @Volatile private var shown: Notification? = null
    /** Set once the service is told to stop (timeout, destroy); no worker is relaunched after it. */
    private var stopping = false
    private var destroyed = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var app: RoxyApp
    private lateinit var downloads: Downloads

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        app = RoxyApp.get(this)
        downloads = app.downloads
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The notification's buttons: the worker sees the entries change and stops on them by itself.
        when (intent?.action) {
            ACTION_PAUSE -> downloads.pauseAll(downloads.index.value.entries.values.filter { it.state.isActive }.map { it.itemId })
            ACTION_CANCEL -> downloads.index.value.entries.values.firstOrNull { it.state == DownloadState.Downloading }?.let { downloads.delete(it.itemId) }
        }
        val running = worker?.isActive == true
        // Every start is answered in the foreground (the system asks it of each one). While
        // a worker runs that is the notification as it stands: "Preparing downloads" used to
        // be put over its progress, or over "Waiting for Roxy", at every kick.
        val showing = shown.takeIf { running } ?: notification("Preparing downloads", null, 0f, indeterminate = true).also { shown = it }
        if (!startInForeground(showing)) {
            // Not allowed to run in the foreground right now (started from the background on
            // Android 12+, or the Android 15 data-sync time is used up). The queue stays as it
            // is; the next kick (app opened, network change) tries again.
            if (!running) { stopping = true; stopSelf() }
            return START_NOT_STICKY
        }
        if (running) {
            if (intent?.getBooleanExtra(EXTRA_QUEUE_CHANGED, false) == true) kickedWhileRunning = true else nudgedWhileRunning = true
            // A wait for the server looks again now: this kick may be the network it waited for.
            downloads.nudge()
        } else launchWorker()
        return START_NOT_STICKY
    }

    private fun launchWorker() {
        kickedWhileRunning = false
        nudgedWhileRunning = false
        gaveUpOnServer = false
        val job = scope.launch { runQueue() }
        worker = job
        // Decide on the main thread, where onStartCommand runs, so a kick that lands as the
        // queue runs dry is never lost between "nothing left" and stopSelf().
        job.invokeOnCompletion { main.post { finishRun(job) } }
    }

    /** The worker [job] ended: run the queue again if work was asked for meanwhile, else stop. */
    private fun finishRun(job: Job) {
        if (destroyed || worker !== job) return // gone, or a newer worker already took over
        if (!stopping && runAgain(kickedWhileRunning, nudgedWhileRunning, gaveUpOnServer)) { launchWorker(); return }
        stopping = true
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 caps data-sync foreground time; stop cleanly and let the next kick resume.
        Timber.w("download service timed out; stopping")
        stopping = true
        worker?.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        stopping = true
        destroyed = true
        main.removeCallbacksAndMessages(null)
        scope.cancel()
        super.onDestroy()
    }

    /** What became of one attempt at an item. [Moved]: it follows a new file now, and is fetched again at once. */
    private enum class Outcome { Done, Stopped, Retry, Failed, Moved }

    private suspend fun runQueue() {
        // Failures in a row per item, so one that keeps failing on a working server gives up.
        val failures = HashMap<String, Int>()
        // Stopping (or running again) is decided by finishRun once this job completes.
        while (true) {
            val next = downloads.nextToFetch()
            if (next == null) {
                // Nothing left to fetch: subtitle files an earlier fetch did not get are asked for again.
                downloads.retryMissingSidecars(app.api)
                break
            }
            val outcome = try { fetch(next) } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Timber.e(t, "download %s crashed", next.itemId) // never take the app down with it
                downloads.update(next.itemId) { if (it.state == DownloadState.Downloading) it.copy(state = DownloadState.Queued, error = downloadFailureWords(t)) else it }
                Outcome.Retry
            }
            // Deleted while it was being fetched: whatever was written after the delete goes too.
            if (outcome == Outcome.Stopped && live(next.itemId) == null) downloads.removeLeftovers(next)
            if (outcome != Outcome.Retry) { failures.remove(next.itemId); continue }
            val n = (failures[next.itemId] ?: 0) + 1
            failures[next.itemId] = n
            if (app.api.reachable()) {
                if (n >= MAX_TRANSIENT_FAILURES) {
                    downloads.update(next.itemId) { if (it.state == DownloadState.Queued) it.copy(state = DownloadState.Failed, error = it.error ?: "Download kept failing") else it }
                    continue
                }
                delay(2_000L * n) // a hiccup on a working server: a short pause, then again
                continue
            }
            // The server went away (restart, Wi-Fi drop): keep the bytes and wait for it.
            when (waitForServer(next)) {
                ServerWait.Back -> {}
                ServerWait.NothingQueued -> break
                ServerWait.GaveUp -> { gaveUpOnServer = true; break }
            }
        }
    }

    private enum class ServerWait { Back, NothingQueued, GaveUp }

    /**
     * Wait for the server to answer again, checking every 5 s growing to a minute (and at
     * once when a kick comes: a network may have come back), with a "waiting" notification.
     * After [MAX_SERVER_WAIT_MS] it stops and the queue waits for the next kick (network
     * change, the server seen again, app start).
     */
    private suspend fun waitForServer(e: DownloadEntry): ServerWait {
        Timber.w("download %s waiting for the server", e.itemId)
        downloads.update(e.itemId) { if (it.state == DownloadState.Queued) it.copy(error = WAITING_FOR_SERVER) else it }
        notifyText("Waiting for Roxy", "Downloads continue when the server is back")
        val started = System.currentTimeMillis()
        var wait = 5_000L
        while (System.currentTimeMillis() - started < MAX_SERVER_WAIT_MS) {
            if (!downloads.awaitNudge(wait)) wait = (wait * 2).coerceAtMost(60_000L)
            // Paused or deleted meanwhile: nothing to wait for unless something else is queued.
            if (downloads.index.value.entries.values.none { it.state == DownloadState.Queued || it.state == DownloadState.WaitingForWifi }) return ServerWait.NothingQueued
            if (app.api.reachable()) { Timber.i("server back; downloads resume"); return ServerWait.Back }
        }
        Timber.w("server still away after %d min; downloads stay queued", MAX_SERVER_WAIT_MS / 60_000)
        return ServerWait.GaveUp
    }

    /** False when the system refuses the foreground start (ForegroundServiceStartNotAllowedException and kin). */
    private fun startInForeground(n: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIFICATION_ID, n)
        true
    } catch (t: Exception) {
        Timber.w(t, "download service could not enter the foreground")
        false
    }

    /** Current state of [itemId] in the index; null when it was deleted. */
    private fun live(itemId: String): DownloadEntry? = downloads.entry(itemId)

    private suspend fun fetch(start: DownloadEntry): Outcome {
        val itemId = start.itemId
        downloads.update(itemId) { it.copy(state = DownloadState.Downloading, error = null) }
        val dir = downloads.dir(itemId).apply { mkdirs() }
        val label = start.item.let { if (it.isEpisode) listOfNotNull(it.seriesTitle, it.episodeCode).joinToString(" ") else it.title }
        notify(label, start.item, start.fraction)

        // Extras first: they are small and make the Downloads page complete even if the video stops midway.
        fetchImages(start)
        downloads.fetchSidecars(app.api, itemId)
        // Deleted while the extras were fetched: do not start on the video (runQueue cleans up).
        if (live(itemId) == null) return Outcome.Stopped

        val part = downloads.partFileFor(start)
        val final = downloads.videoFile(start)
        if (final.exists() && start.bytesTotal > 0 && final.length() == start.bytesTotal) {
            downloads.update(itemId) { it.copy(state = DownloadState.Done, bytesDone = it.bytesTotal, completedAt = System.currentTimeMillis()) }
            return Outcome.Done
        }
        val url = app.api.streamUrlForHttp(start.sourceId) // the http client adds the token as a header
        // If-Range makes the server send the whole file (200) rather than the rest of a
        // different one when the file changed since the part was started.
        val validator = live(itemId)?.validator
        // A part without a validator cannot be checked against the server's file: start over
        // (see resumeOffset). The part is truncated to the offset below.
        var offset = resumeOffset(part.length(), validator)
        if (offset == 0L && part.length() > 0) {
            Timber.i("download %s: part without a validator, restarting from 0", itemId)
            downloads.update(itemId) { it.copy(bytesDone = 0) }
        }
        val expectedTotal = start.bytesTotal
        val req = Request.Builder().url(url).apply {
            if (offset > 0) {
                header("Range", "bytes=$offset-")
                if (validator != null) header("If-Range", validator)
            }
        }.build()
        // The CPU stays up while the bytes come in (the screen may be off: a phone left to
        // download a season in a pocket), as Android's own download manager keeps it.
        // Released between files and while the server is waited for.
        val awake = wakeLock()
        try {
            awake?.acquire(WAKE_LOCK_MS)
            app.api.http.newCall(req).execute().use { resp ->
                if (resp.code == 416) {
                    // Nothing after our offset. A part that is the whole file (every byte came,
                    // the rename did not happen) only needs the rename below.
                    if (partIsWhole(part.length(), expectedTotal, validator, resp.header("Content-Range"))) return@use
                    // Otherwise our offset is past the end: the file changed on the server.
                    part.delete(); offset = 0
                    throw IOException("range rejected; restarting")
                }
                // No file at this source: the library may have replaced it (see followReplacedFile below).
                if (resp.code == 404) throw SourceGone()
                // 4xx (gone, no access) will not get better by retrying; 5xx and the rest may.
                if (!resp.isSuccessful) throw if (resp.code in 400..499 && resp.code != 408 && resp.code != 429) PermanentFailure("HTTP ${resp.code}") else IOException("HTTP ${resp.code}")
                // A 200 to a ranged request is the whole file: the range was ignored or the
                // If-Range validator no longer matched. Start over from byte 0 (the part file
                // is truncated below).
                if (resp.code == 200) offset = 0
                // Remember what these bytes are, for the If-Range of a later resume. Only a
                // strong ETag may be used there; Last-Modified is the fallback.
                if (offset == 0L) {
                    val etag = resp.header("ETag")?.takeIf { !it.startsWith("W/") }
                    val v = etag ?: resp.header("Last-Modified")
                    downloads.update(itemId) { if (it.validator == v) it else it.copy(validator = v) }
                }
                if (resp.code == 206 && !partialFits(resp.header("Content-Range"), offset, expectedTotal)) {
                    // Not the rest of the file the part came from: drop the part and start over.
                    part.delete()
                    downloads.update(itemId) { it.copy(validator = null) }
                    throw IOException("unexpected range ${resp.header("Content-Range")} for offset $offset; restarting")
                }
                val total = when {
                    resp.code == 206 -> resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: (offset + (resp.body.contentLength().takeIf { it >= 0 } ?: 0))
                    else -> resp.body.contentLength().takeIf { it >= 0 } ?: start.bytesTotal
                }
                if (total > 0) downloads.update(itemId) { it.copy(bytesTotal = total) }
                if (total > 0 && downloads.freeBytes() < total - offset + (64L shl 20)) throw PermanentFailure("Not enough free space")

                RandomAccessFile(part, "rw").use { out ->
                    // Drop anything past the offset (all of it on a restart from 0), so old bytes
                    // can never survive behind the new ones.
                    out.setLength(offset)
                    out.seek(offset)
                    val buf = ByteArray(256 * 1024)
                    var done = offset
                    var lastProgress = 0L
                    var lastNotify = 0L
                    var lastWake = System.currentTimeMillis()
                    resp.body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastProgress >= PROGRESS_INTERVAL_MS) {
                                // Taken again well before it runs out (a film can take longer than one take).
                                if (now - lastWake >= WAKE_LOCK_MS / 2) { lastWake = now; awake?.acquire(WAKE_LOCK_MS) }
                                lastProgress = now
                                val cur = live(itemId)
                                if (cur == null) { Timber.i("download %s deleted while running", itemId); return Outcome.Stopped }
                                if (cur.state != DownloadState.Downloading) { Timber.i("download %s %s", itemId, cur.state); return Outcome.Stopped }
                                downloads.update(itemId) { it.copy(bytesDone = done) }
                                if (now - lastNotify >= NOTIFY_INTERVAL_MS) { lastNotify = now; notify(label, start.item, if (total > 0) done.toFloat() / total else 0f) }
                            }
                        }
                    }
                    if (total > 0 && done != total) throw IOException("Stream ended early ($done of $total bytes)")
                }
            }
            if (live(itemId) == null) { dir.deleteRecursively(); return Outcome.Stopped }
            if (!part.renameTo(final)) throw PermanentFailure("Could not move the finished file into place")
            downloads.update(itemId) { it.copy(state = DownloadState.Done, bytesDone = final.length(), bytesTotal = final.length(), completedAt = System.currentTimeMillis()) }
            Timber.i("downloaded %s (%s)", label, formatBytes(final.length()))
            return Outcome.Done
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) {
                downloads.update(itemId) { if (it.state == DownloadState.Downloading) it.copy(state = DownloadState.Queued, bytesDone = part.length()) else it }
                throw t
            }
            val cur = live(itemId) ?: run { dir.deleteRecursively(); return Outcome.Stopped }
            if (cur.state != DownloadState.Downloading) return Outcome.Stopped // paused or deleted mid-stream
            // The file was replaced on the server since this was queued (or since it failed: Retry
            // comes here too): the download follows the item's new file, from its first byte.
            if (t is SourceGone && downloads.followReplacedFile(app.api, itemId)) return Outcome.Moved
            if (t is PermanentFailure) {
                Timber.w(t, "download %s failed", label)
                downloads.update(itemId) { it.copy(state = DownloadState.Failed, bytesDone = part.length(), error = downloadFailureWords(t)) }
                return Outcome.Failed
            }
            // Connection lost, server restarting, stream cut short: keep the bytes (the .part
            // file is only renamed once complete) and queue it again; runQueue decides when.
            Timber.w("download %s interrupted at %s: %s", label, formatBytes(part.length()), t.message)
            downloads.update(itemId) { it.copy(state = DownloadState.Queued, bytesDone = part.length(), error = downloadFailureWords(t)) }
            return Outcome.Retry
        } finally {
            if (awake?.isHeld == true) awake.release()
        }
    }

    /** The service's partial wake lock (one, not counted: taking it again only moves its end). */
    private var wake: android.os.PowerManager.WakeLock? = null

    private fun wakeLock(): android.os.PowerManager.WakeLock? = wake ?: runCatching {
        (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Roxy:download")
            .apply { setReferenceCounted(false) }
    }.onFailure { Timber.w(it, "no wake lock for downloads") }.getOrNull()?.also { wake = it }

    /** A failure that retrying will not fix (not found, no space). */
    internal open class PermanentFailure(message: String) : IOException(message)

    /** The server has no file at the download's source (404): gone, unless the item has another now. */
    internal class SourceGone : PermanentFailure("HTTP 404")

    /** Poster, backdrop and logo of the show (once), and the episode's thumb. Failures are ignored. */
    private suspend fun fetchImages(e: DownloadEntry) {
        val api = app.api
        val title = downloads.index.value.titles[e.titleId]
        if (title != null) {
            for (type in listOf("poster", "backdrop", "logo")) {
                if (type in title.images) continue
                val url = api.imageUrl(title.item, type, PICTURE_WIDTHS[type]) ?: continue
                val f = downloads.imageFile(e.titleId, type)
                if (saveUrl(url, f)) downloads.markTitleImage(e.titleId, type)
            }
        }
        if (e.item.isEpisode && "thumb" !in e.images) {
            val url = api.imageUrl(e.item, "thumb", PICTURE_WIDTHS["thumb"])
            if (url != null && saveUrl(url, downloads.imageFile(e.itemId, "thumb"))) downloads.update(e.itemId) { it.copy(images = it.images + "thumb") }
        }
        if (e.item.isMovie) {
            for (type in listOf("backdrop", "poster")) {
                if (type in e.images) continue
                val url = api.imageUrl(e.item, type, PICTURE_WIDTHS[type]) ?: continue
                if (saveUrl(url, downloads.imageFile(e.itemId, type))) downloads.update(e.itemId) { it.copy(images = it.images + type) }
            }
        }
    }

    private suspend fun saveUrl(url: String, target: File): Boolean {
        if (target.exists() && target.length() > 0) return true
        return runCatching {
            target.parentFile?.mkdirs()
            val bytes = app.api.bytes(url)
            if (bytes.isEmpty()) return false
            target.writeBytes(bytes)
            true
        }.onFailure { Timber.d("skip %s: %s", url.substringBefore('?'), it.message) }.getOrDefault(false)
    }

    // ---- notification ----

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progress of episodes and movies being downloaded"
            setShowBadge(false)
        })
    }

    private fun notify(label: String, item: Item?, fraction: Float) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val queued = downloads.index.value.entries.values.count { it.state == DownloadState.Queued }
        val sub = buildString {
            append("${(fraction * 100).toInt()}%")
            if (queued > 0) append("  ·  $queued more queued")
        }
        val n = notification(label, sub, fraction, indeterminate = false)
        shown = n
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    private fun notifyText(title: String, text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val n = notification(title, text, 0f, indeterminate = true)
        shown = n
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    private fun notification(title: String, text: String?, fraction: Float, indeterminate: Boolean): Notification =
        downloadsNotification(this, title, text, fraction, indeterminate, coming = downloads.index.value.entries.values.any { it.state == DownloadState.Downloading })
}

/**
 * The downloads' notification: what comes in and how far. A press opens the Downloads page
 * (DOWNLOADS_LINK), and while something comes in it has Pause (all of them) and Cancel (the
 * one coming in) beside it, as Plex's has (offline audit OV-9).
 */
internal fun downloadsNotification(context: Context, title: String, text: String?, fraction: Float, indeterminate: Boolean, coming: Boolean): Notification {
    val open = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).setData(DownloadService.DOWNLOADS_LINK).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    fun act(action: String, code: Int) = PendingIntent.getService(context, code, Intent(context, DownloadService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    return NotificationCompat.Builder(context, "downloads")
        .setSmallIcon(R.drawable.ic_launcher_foreground)
        .setContentTitle(title)
        .setContentText(text)
        .setProgress(100, (fraction * 100).toInt(), indeterminate)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(open)
        .apply {
            if (coming) {
                addAction(0, "Pause", act(DownloadService.ACTION_PAUSE, 1))
                addAction(0, "Cancel", act(DownloadService.ACTION_CANCEL, 2))
            }
        }
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .build()
}

/**
 * Whether the download service runs its queue once more when a run ends. Always when
 * something was queued or resumed meanwhile ([queueChanged]): a kick that lands as the queue
 * runs dry is never lost. After any other kick ([nudged]: the app opened, the server seen,
 * a network came) only when the run did not give up waiting for the server: every such kick
 * during the 30-minute wait used to make another 30 minutes when it ran out, without end
 * (six-area audit L7). The next kick after the stop starts a run as before.
 */
internal fun runAgain(queueChanged: Boolean, nudged: Boolean, gaveUpOnServer: Boolean): Boolean =
    queueChanged || (nudged && !gaveUpOnServer)

/**
 * What a download that stopped says on the Downloads pages and in its menu: never the raw
 * exception or a bare HTTP code (Drew's error rule 6; the error audit's PV-8, which round 2
 * left to the downloads). The log keeps the real error.
 */
internal fun downloadFailureWords(t: Throwable): String = when {
    t is DownloadService.SourceGone -> "This video is no longer on the server."
    t is DownloadService.PermanentFailure -> when (t.message) {
        "HTTP 404" -> "This video is no longer on the server."
        "HTTP 401" -> "Signed out of the server. Sign in again to download this."
        "HTTP 403" -> "The server did not allow this download."
        "Not enough free space" -> "Not enough free space on this phone."
        "Could not move the finished file into place" -> "The finished file could not be saved on this phone."
        else -> "The server refused this download."
    }
    t is IOException && t.message?.startsWith("HTTP 5") == true -> "Roxy had a problem sending this. It will be tried again."
    t is tv.roxy.tv.api.ApiException || t is IOException -> tv.roxy.tv.api.errorWords(t).toString()
    else -> "This download ran into a problem. It will be tried again."
}
