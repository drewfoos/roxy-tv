package tv.roxy.tv.data.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.StatFs
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.UserData
import tv.roxy.tv.data.Prefs
import java.io.File

/** Where a download is in its life. Persisted by name, so keep the names stable. */
@Serializable
enum class DownloadState {
    Queued, Downloading, Paused, WaitingForWifi, Done, Failed;

    val isActive: Boolean get() = this == Queued || this == Downloading || this == WaitingForWifi
}

/**
 * One downloaded (or downloading) episode or movie. [item] is the server's item as it was
 * when the download was queued, including its media sources (streams, attachments,
 * segments), so the player and the Downloads page work with the server unreachable.
 */
@Serializable
data class DownloadEntry(
    val itemId: String,
    val sourceId: String,
    val item: Item,
    /** The series for an episode (the movie's own id for a movie); keys [DownloadIndex.titles]. */
    val titleId: String,
    val seasonNumber: Int? = null,
    val seasonName: String? = null,
    val state: DownloadState = DownloadState.Queued,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val error: String? = null,
    val addedAt: Long = 0,
    val completedAt: Long? = null,
    /** File extension of the video ("mkv"). */
    val container: String = "mkv",
    /** Image types saved next to the video (thumb for episodes). */
    val images: List<String> = emptyList(),
    /**
     * The server's ETag (or Last-Modified) for the bytes in the part file, sent as If-Range
     * on resume so a file that changed on the server restarts instead of being appended to.
     */
    val validator: String? = null,
    /**
     * External subtitle files (their stream numbers) the server did not give when they were
     * asked for; [Downloads.retryMissingSidecars] asks again, also once the video is done.
     */
    val missingSidecars: List<Int> = emptyList(),
) {
    val isDone: Boolean get() = state == DownloadState.Done
    val fraction: Float get() = if (bytesTotal > 0) (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f) else 0f
    /** The user's resume position as last seen (server data at queue time, updated by offline playback). */
    val positionMs: Long get() = item.userData?.positionMs ?: 0
}

/** How wide each kind of picture is saved. */
internal val PICTURE_WIDTHS = mapOf("poster" to 720, "backdrop" to 1280, "logo" to 640, "thumb" to 640)

/** The show (or movie) a download belongs to: its item snapshot and which images were saved. */
@Serializable
data class TitleSnapshot(val item: Item, val images: List<String> = emptyList())

/** A watch position reported while the server was unreachable; replayed by [Downloads.syncProgress]. */
@Serializable
data class PendingProgress(
    val profileId: String? = null,
    val itemId: String,
    val positionMs: Long,
    val at: Long,
    val played: Boolean = false,
    val audioIndex: Int? = null,
    /** -1 = subtitles off, as in POST /v1/me/progress; null = unchanged. */
    val subtitleIndex: Int? = null,
    /** The version played (its length decides "watched"), and that length. */
    val sourceId: String? = null,
    val durationMs: Long? = null,
    /** How large that file is: which file the track numbers are of, when the server has another by now. */
    val sourceSize: Long? = null,
    /**
     * The same moment as [at], as time since boot, and which boot that was: the age of the
     * entry no longer depends on the date staying put (see [pendingAgeMs]). Null on an entry
     * queued by an older build.
     */
    val elapsedAt: Long? = null,
    val bootCount: Int? = null,
    /**
     * Whether this phone had the item as watched when the viewing began (offline audit OA-1,
     * sent as `knewPlayed`): a download's copy can be older than a finish made elsewhere, and
     * a minute played from it then made the server take a finished episode for unfinished.
     * Null: not known (a mark, an entry of an older build, a player started without a play
     * request): the server's rule from before.
     */
    val knewPlayed: Boolean? = null,
)

/**
 * What a viewing of [itemId] by [profile] knew of its watched state, for its reports'
 * [PendingProgress.knewPlayed]: its reports not sent yet when there are some (a viewing that
 * goes on from them knew what they knew; one after a watched mark of this phone's knew it was
 * watched), else what it knew when it began ([started], see [Downloads.playStarts]).
 */
fun knewOf(queue: List<PendingProgress>, profile: String?, itemId: String, started: Boolean?): Boolean? {
    val last = queue.lastOrNull { it.itemId == itemId && it.profileId == profile } ?: return started
    return if (last.played) true else last.knewPlayed ?: started
}

/**
 * The queue after recording [next] for one item: it replaces the item's latest entry when
 * that is of the same kind (a newer position for a position, a mark for a mark), and goes
 * after it otherwise. So runs of positions collapse to the newest, but every change of
 * kind is kept in order: watched, rewatched part-way, watched again sends all three (the
 * server counts two plays), where keeping one entry per kind sent the second mark only.
 * Finishing offline and reopening keeps the mark ahead of the new position; moving on keeps
 * the "end" report (its subtitle choice and version) ahead of the mark. It grows only as
 * fast as someone finishes and rewatches. A report the server took ([sent]) is not queued.
 */
fun pendingAfter(queue: List<PendingProgress>, profile: String?, itemId: String, sent: Boolean, next: PendingProgress): List<PendingProgress> {
    if (sent) return queue
    val last = queue.indexOfLast { it.itemId == itemId && it.profileId == profile }
    val kept = if (last >= 0 && queue[last].played == next.played) queue.filterIndexed { i, _ -> i != last } else queue
    return kept + next
}

/** How soon a failed write of the progress journal is tried again. */
const val JOURNAL_RETRY_MS = 5_000L

/** How long the index waits after a change before it is written (changes in a burst are one write). */
const val INDEX_WRITE_DELAY_MS = 400L

/** How long an entry the server keeps refusing (a 500, say) is retried before it is let go. */
const val PENDING_REFUSED_KEEP_MS = 24 * 60 * 60 * 1000L

/**
 * Send [entries] in order. A failure to reach the server (no answer) stops the drain: the
 * rest waits for the next one. An answer refusing one entry does not hold up the others
 * (every report goes through this queue; one stuck entry stopped all watch progress): a
 * 4xx that will never succeed is dropped, another refusal is kept and retried, for a day.
 * "Slow down" (429, the server's rate limit) and "took too long" (408) say nothing about
 * the entry: it is kept and the drain stops, as when the server is away.
 * Returns null when all were sent, else the failure that stopped it or the last refusal.
 * [age] is how old an entry is ([pendingAgeMs]; by the dates alone when not given).
 */
suspend fun drainPending(
    entries: List<PendingProgress>, now: Long, send: suspend (PendingProgress) -> Unit, remove: (PendingProgress) -> Unit,
    age: (PendingProgress) -> Long = { now - it.at },
): Throwable? {
    var refused: Throwable? = null
    for (p in entries) {
        val failure = runCatching { send(p) }.exceptionOrNull()
        if (failure is kotlinx.coroutines.CancellationException) throw failure
        when {
            failure == null -> remove(p)
            failure !is tv.roxy.tv.api.ApiException -> return failure // the server away: stop here
            failure.isUnauthorized -> return failure // signed out: nothing else will go either
            failure.code == 408 || failure.code == 429 -> return failure // asked to wait: the rest would be refused too
            failure.code in 400..499 -> remove(p) // will never succeed (the title was deleted meanwhile)
            age(p) > PENDING_REFUSED_KEEP_MS -> { remove(p); refused = failure }
            else -> refused = failure
        }
    }
    return refused
}

@Serializable
data class DownloadIndex(
    val entries: Map<String, DownloadEntry> = emptyMap(),
    val titles: Map<String, TitleSnapshot> = emptyMap(),
    val pendingProgress: List<PendingProgress> = emptyList(),
)

/**
 * The index without what changes while a download runs: the bytes fetched so far of every
 * unfinished entry, and the queue of playback reports (it has its own file). Two indexes
 * that are equal this way differ only by progress ticks, which neither the file on disk
 * (the byte counts are read from the part files at start, see [Downloads.load]) nor a page
 * that shows no progress has a use for.
 */
fun DownloadIndex.withoutProgress(): DownloadIndex {
    val moving = entries.values.any { !it.isDone && it.bytesDone != 0L }
    if (!moving && pendingProgress.isEmpty()) return this
    return copy(entries = if (moving) entries.mapValues { (_, e) -> if (e.isDone || e.bytesDone == 0L) e else e.copy(bytesDone = 0) } else entries, pendingProgress = emptyList())
}

/** A show on the Downloads page: its snapshot and the entries under it, in season / episode order. */
data class DownloadedTitle(val id: String, val title: Item, val entries: List<DownloadEntry>) {
    val bytes: Long get() = entries.sumOf { if (it.isDone) it.bytesTotal else it.bytesDone }
    val doneCount: Int get() = entries.count { it.isDone }
}

/**
 * The downloads system: an index of entries (JSON in the app's files dir) and the files
 * under `Android/data/<app>/files/downloads/<itemId>/`. Netflix's model: downloads belong
 * to the device, play from disk when present, and are deleted from this app only.
 *
 * The index is the single source of truth; [DownloadService] reads it to know what to
 * fetch and writes progress back through [update]. Every change lands in [index] at once
 * and on disk shortly after (debounced), so the UI never waits on I/O.
 */
class Downloads(
    private val context: Context, private val prefs: Prefs, private val scope: CoroutineScope,
    /** The journal's writer (tests: a dispatcher on a virtual clock). One at a time, in order. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    journalDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    /** How soon a failed journal write is tried again (tests: shorter, on real threads). */
    private val journalRetryMs: Long = JOURNAL_RETRY_MS,
    /** The date, the time since boot and the boot's number (tests: their own). */
    private val clock: DeviceClock = DeviceClock.system(context),
) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private val indexFile = File(context.filesDir, "downloads.json")
    /** The progress queue's own file, written at once (see ProgressJournal). */
    private val journal = ProgressJournal(File(context.filesDir, "progress-queue.json"))
    /** One writer of the journal at a time (the background writer, or a report written at once). */
    private val journalLock = Any()
    private val queueRetryWaiting = java.util.concurrent.atomic.AtomicBoolean(false)
    /** One thread for the journal: writes in order, off the player's thread. */
    private val journalThread = journalDispatcher
    /** Writes of the journal tried (tests: how often a failing disk is retried). */
    internal val journalWriteAttempts = java.util.concurrent.atomic.AtomicInteger()
    private val journalScope = CoroutineScope(SupervisorJob() + journalThread)
    private val queueWriteWaiting = java.util.concurrent.atomic.AtomicBoolean(false)
    /** The last write of the queue failed: its newest entries are only in memory (retried). */
    @Volatile var queueWriteFailed = false
        private set

    /** Video and image files; the external app dir is large and needs no permission, with the internal one as a fallback. */
    val root: File = (context.getExternalFilesDir("downloads") ?: File(context.filesDir, "downloads")).apply { mkdirs() }

    private val _index = MutableStateFlow(load())
    val index: StateFlow<DownloadIndex> get() = _index

    // Everything kept here has its value before the work below begins (StartOrderTest).

    /** Writes of the index file (tests: a running download must not cause any). */
    internal val indexWrites = java.util.concurrent.atomic.AtomicInteger()

    /** Held while folders are cleared after a delete, and while entries are added: see [delete]. */
    private val foldersLock = Any()

    /** A kick reached a running service: a wait for the server looks again now ([awaitNudge]). */
    private val nudges = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /**
     * What each viewing knew of its item's watched state when it began, by (profile, item):
     * [playStarts] notes it, [recordProgress] sends it with the viewing's reports
     * ([PendingProgress.knewPlayed], offline audit OA-1). In memory: a viewing outlives no
     * process, and its unsent reports keep what it knew themselves.
     */
    private val startedKnowing = java.util.concurrent.ConcurrentHashMap<Pair<String?, String>, Boolean>()

    /** One drain at a time: the reporter's, the server coming back, the app starting (two at once sent entries twice). */
    private val syncLock = kotlinx.coroutines.sync.Mutex()

    /** One sidecar fetch at a time (the service's and a retry may meet on the same file). */
    private val sidecarLock = kotlinx.coroutines.sync.Mutex()

    /**
     * [index] as a page that shows no progress wants it ([withoutProgress]): it changes when
     * a download is added, finishes, fails, is paused or deleted, and not with every tick of
     * a running one (several a second, each of which redrew every page reading [index]).
     */
    val settled: StateFlow<DownloadIndex> = _index.map { it.withoutProgress() }.stateIn(scope, SharingStarted.Eagerly, _index.value.withoutProgress())

    /** One entry, live (its progress too); a card's corner reads this, so a tick redraws that card alone. */
    fun entryFlow(itemId: String): Flow<DownloadEntry?> = _index.map { it.entries[itemId] }.distinctUntilChanged()

    init {
        // Persist every change but progress, coalesced. A running download ticks several
        // times a second, and each tick used to rewrite the whole index and flush it to
        // storage; the bytes fetched are read from the part file at start, so nothing on
        // disk needs them. What is written is the index as it is then, byte counts included.
        // The progress queue has its own file, written at once (ProgressJournal).
        @OptIn(FlowPreview::class)
        scope.launch(Dispatchers.IO) { settled.debounce(INDEX_WRITE_DELAY_MS).collect { save(_index.value.copy(pendingProgress = emptyList())) } }
        writeQueue() // an older install's queue (read from downloads.json) moves to its file
        scope.launch(Dispatchers.IO) { forgetMissingImages() }
        watchNetwork()
        // "Wi-Fi only" turned off: what waited for Wi-Fi may go now (it waited on until something else was queued: PV-7).
        scope.launch { prefs.downloadsWifiOnly.drop(1).collect { only -> if (!only) kick() } }
        if (_index.value.entries.values.any { it.state == DownloadState.Queued }) kick()
    }

    // ---- queries ----

    fun entry(itemId: String): DownloadEntry? = _index.value.entries[itemId]

    /** Ids come from the server; keep them from ever becoming path segments ("../"). */
    private fun safeSegment(s: String): String = s.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "x" }

    fun dir(itemId: String): File = File(root, safeSegment(itemId))

    fun videoFile(e: DownloadEntry): File = File(dir(e.itemId), "video.${e.container}")

    private fun partFile(e: DownloadEntry): File = File(dir(e.itemId), "video.${e.container}.part")

    /**
     * The finished local file for an item, or null when it is not downloaded. Decided by the
     * index, which is in memory (the start drops an entry whose file went missing, see
     * [load]): this is asked on the main thread at each play and for each next episode, and
     * looking at the disk there was a read each time (six-area audit L10). A player that
     * opens it looks at the file itself (playRequest, off the main thread).
     */
    fun localFile(itemId: String): File? {
        val e = entry(itemId)?.takeIf { it.isDone } ?: return null
        return videoFile(e)
    }

    /**
     * An image for an item: the saved copy when there is one, else the server URL. Local
     * files are `file://` URIs so Coil reads them without the network. Which pictures were
     * saved is in the index ([DownloadEntry.images], [TitleSnapshot.images]): asked for by
     * every card as it is drawn, this used to look at the disk each time, for items that
     * were never downloaded too (12 reads a card, six-area audit L10). A picture gone from
     * the disk behind the app's back is taken out of the index after the start
     * ([forgetMissingImages]).
     */
    fun image(api: RoxyApi, item: Item, type: String, widthPx: Int): String? {
        val idx = _index.value
        if (type in idx.titles[item.id]?.images.orEmpty() || type in idx.entries[item.id]?.images.orEmpty()) return "file://${imageFile(item.id, type).path}"
        val snap = idx.titles[item.id]?.item ?: idx.entries[item.id]?.item
        return api.imageUrl(snap ?: item, type, widthPx)
    }

    /** Pictures the index says were saved but whose files are gone (or empty) are forgotten, so their cards ask the server. Off the main thread. */
    internal fun forgetMissingImages() {
        fun there(id: String, type: String) = imageFile(id, type).let { it.isFile && it.length() > 0 }
        val idx = _index.value
        val goneOfTitles = idx.titles.mapValues { (id, t) -> t.images.filterNot { there(id, it) } }.filterValues { it.isNotEmpty() }
        val goneOfEntries = idx.entries.mapValues { (id, e) -> e.images.filterNot { there(id, it) } }.filterValues { it.isNotEmpty() }
        if (goneOfTitles.isEmpty() && goneOfEntries.isEmpty()) return
        Timber.w("downloads: %d saved picture(s) missing; the server's are used", goneOfTitles.values.sumOf { it.size } + goneOfEntries.values.sumOf { it.size })
        _index.update { cur ->
            cur.copy(
                titles = cur.titles.mapValues { (id, t) -> goneOfTitles[id]?.let { g -> t.copy(images = t.images - g.toSet()) } ?: t },
                entries = cur.entries.mapValues { (id, e) -> goneOfEntries[id]?.let { g -> e.copy(images = e.images - g.toSet()) } ?: e },
            )
        }
    }

    fun imageFile(itemId: String, type: String): File = File(dir(itemId), "${safeSegment(type)}.img")

    /** Downloads grouped by show / movie, newest show first, entries in season and episode order. */
    fun titles(): List<DownloadedTitle> {
        val idx = _index.value
        return idx.entries.values.groupBy { it.titleId }.mapNotNull { (id, entries) ->
            val title = idx.titles[id]?.item ?: entries.first().item.takeIf { it.isMovie } ?: return@mapNotNull null
            DownloadedTitle(id, title, entries.sortedWith(compareBy({ it.seasonNumber ?: 0 }, { it.item.indexAired ?: it.item.indexAbsolute ?: 0 })))
        }.sortedByDescending { t -> t.entries.maxOf { it.addedAt } }
    }

    /** The finished downloads of one show, as items (unordered): the episode list while the server is away. */
    fun episodesOf(titleId: String): List<Item> = _index.value.entries.values.filter { it.titleId == titleId && it.isDone && it.item.isEpisode }.map { it.item }

    /** The show (or movie) snapshot saved with its downloads, or null. */
    fun title(titleId: String): Item? = _index.value.titles[titleId]?.item

    fun usedBytes(): Long = _index.value.entries.values.sumOf { if (it.isDone) it.bytesTotal else it.bytesDone }

    fun freeBytes(): Long = runCatching { StatFs(root.path).availableBytes }.getOrDefault(0L)

    // ---- commands ----

    /**
     * Queue [items] (episodes of one show, or a movie) for download. [title] is the show
     * for episodes or the movie itself; its poster, backdrop and logo are saved too so the
     * Downloads page looks right offline. Items without a media source are skipped.
     */
    fun enqueue(items: List<Item>, title: Item, seasonName: String? = null) {
        val now = System.currentTimeMillis()
        // A failed entry is retried from its part file only when it still points at the same
        // file; a new source (the server replaced the release) or a new size means those
        // bytes belong to a different file, and resuming would splice the two together.
        // The part goes before the service is kicked, so it can never resume from it.
        val before = _index.value.entries
        for (item in items) {
            val src = item.primarySource ?: continue
            val existing = before[item.id] ?: continue
            if (existing.state == DownloadState.Failed && !sameFile(existing, src)) partFile(existing).delete()
        }
        // Under the folders' lock: a delete of the same item still clearing its folder either
        // finishes first or sees this entry and leaves the folder alone (see [delete]).
        synchronized(foldersLock) { _index.update { idx ->
            val entries = idx.entries.toMutableMap()
            for (item in items) {
                val src = item.primarySource ?: continue
                if (!item.isPlayable) continue
                val existing = entries[item.id]
                if (existing != null && existing.state != DownloadState.Failed) continue
                val keep = existing != null && sameFile(existing, src)
                entries[item.id] = DownloadEntry(
                    itemId = item.id,
                    sourceId = src.id,
                    item = item,
                    titleId = title.id,
                    seasonNumber = item.seasonAired,
                    seasonName = seasonName,
                    state = DownloadState.Queued,
                    bytesDone = if (keep) existing!!.bytesDone else 0,
                    validator = if (keep) existing!!.validator else null,
                    bytesTotal = src.size,
                    addedAt = existing?.addedAt ?: now,
                    container = containerOf(src),
                )
            }
            idx.copy(entries = entries, titles = idx.titles + (title.id to TitleSnapshot(title, idx.titles[title.id]?.images.orEmpty())))
        } }
        kick(queueChanged = true)
    }

    /** The file extension a download of [src] is saved under ("mkv"). */
    private fun containerOf(src: Item.Source): String = (src.container ?: "mkv").lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "mkv" }

    /**
     * The server answered 404 for [itemId]'s source. A download queue lives for days (Wi-Fi
     * only, a phone away from home) while the library changes under it: an upgrade of the
     * file gives the item a new source (its id comes from the file's path) and the old one is
     * gone, though the item keeps its id and its watch state. The item is asked for; when its
     * source now is another one, the download follows it and starts over from its first byte
     * (another file: the part, its validator and the old file's subtitle files go), and true
     * is the answer. False: the item is gone, still names the same source, or could not be
     * asked about (the download fails as before).
     */
    suspend fun followReplacedFile(api: RoxyApi, itemId: String): Boolean {
        val was = entry(itemId) ?: return false
        val fresh = try { api.item(itemId) } catch (t: kotlinx.coroutines.CancellationException) { throw t } catch (t: Throwable) {
            Timber.i("download %s: the server has no file at its source; the item could not be asked about (%s)", itemId, t.message)
            return false
        }
        val src = replacementSource(was.sourceId, fresh) ?: return false
        var moved = false
        synchronized(foldersLock) {
            _index.update { idx ->
                val e = idx.entries[itemId]?.takeIf { it.sourceId == was.sourceId } ?: return@update idx // changed meanwhile
                moved = true
                idx.copy(entries = idx.entries + (itemId to e.copy(
                    sourceId = src.id,
                    // The item as it was saved (its watch state may hold what was watched offline), with its file now.
                    item = e.item.copy(mediaSources = fresh.mediaSources),
                    state = if (e.state == DownloadState.Paused) e.state else DownloadState.Queued,
                    bytesDone = 0, bytesTotal = src.size, validator = null, container = containerOf(src),
                    missingSidecars = emptyList(), error = null, completedAt = null,
                )))
            }
            if (moved) runCatching {
                partFile(was).delete()
                videoFile(was).delete() // (none: it was never finished)
                for (s in sidecarsOf(was.item)) File(dir(itemId), s.fileName).delete()
            }
        }
        if (moved) Timber.i("download %s: the file was replaced on the server; following it from the start", itemId)
        return moved
    }

    /** Whether [e]'s bytes on disk came from [src]: same source id and (when both are known) same size. */
    private fun sameFile(e: DownloadEntry, src: Item.Source): Boolean =
        e.sourceId == src.id && (e.bytesTotal <= 0 || src.size <= 0 || e.bytesTotal == src.size)

    fun pause(itemId: String) {
        update(itemId) { if (it.state.isActive) it.copy(state = DownloadState.Paused) else it }
    }

    fun resume(itemId: String) {
        update(itemId) { if (it.state == DownloadState.Paused || it.state == DownloadState.Failed) it.copy(state = DownloadState.Queued, error = null) else it }
        kick(queueChanged = true)
    }

    fun pauseAll(itemIds: Collection<String>) = itemIds.forEach { pause(it) }

    /** Remove a download and its files; a running one stops (the service sees the entry vanish). */
    fun delete(itemId: String): kotlinx.coroutines.Job {
        _index.update { idx ->
            val entries = idx.entries - itemId
            val remaining = entries.values.map { it.titleId }.toSet()
            idx.copy(entries = entries, titles = idx.titles.filterKeys { it in remaining })
        }
        return clearFolders()
    }

    /**
     * Remove every download of one show (or a movie) and their files, in ONE change of the
     * index: the Downloads page deletes a whole show at once (Drew 2026-12-20: "we need to be
     * able to delete entire shows at once all we have is delete all"). Running ones stop, as
     * with [delete]; another show's downloads are not touched.
     */
    fun deleteTitle(titleId: String): kotlinx.coroutines.Job {
        _index.update { idx ->
            val entries = idx.entries.filterValues { it.titleId != titleId }
            val remaining = entries.values.map { it.titleId }.toSet()
            idx.copy(entries = entries, titles = idx.titles.filterKeys { it in remaining })
        }
        return clearFolders()
    }

    /**
     * Remove the downloads of [itemIds] and their files in ONE change of the index: the
     * Downloads pages' "Delete watched" and a selection of several (offline audit OV-9).
     * Running ones stop, as with [delete]; nothing else is touched.
     */
    fun deleteItems(itemIds: Collection<String>): kotlinx.coroutines.Job {
        val gone = itemIds.toSet()
        _index.update { idx ->
            val entries = idx.entries.filterKeys { it !in gone }
            val remaining = entries.values.map { it.titleId }.toSet()
            idx.copy(entries = entries, titles = idx.titles.filterKeys { it in remaining })
        }
        return clearFolders()
    }

    /** Every paused or failed download of [itemIds] queued again ("Resume all"). */
    fun resumeAll(itemIds: Collection<String>) = itemIds.forEach { resume(it) }

    /** The folders of what the index no longer holds, cleared in the background (see [delete]). */
    private fun clearFolders(): kotlinx.coroutines.Job {
        // The folders go in the background, and only those nothing stands for by then: the
        // item may have been queued again meanwhile (delete, then download again), and this
        // used to remove the new download's first bytes and its subtitles from under it.
        return scope.launch(Dispatchers.IO) {
            synchronized(foldersLock) {
                val idx = _index.value
                // The title's images go once its last download is gone.
                root.listFiles()?.filter { it.isDirectory && it.name !in idx.entries && it.name !in idx.titles }?.forEach { it.deleteRecursively() }
            }
        }
    }

    fun deleteAll() {
        val ids = _index.value.entries.keys.toList()
        _index.update { it.copy(entries = emptyMap(), titles = emptyMap()) }
        scope.launch(Dispatchers.IO) {
            ids.forEach { dir(it).deleteRecursively() }
            root.listFiles()?.filter { it.isDirectory }?.forEach { it.deleteRecursively() }
        }
    }

    /**
     * Downloads learn their places in the order their show is watched in from a list of its
     * episodes just read from the server ([Item.watchOrder]). A download keeps the item as
     * it was when it was made: one from before the server gave places has none, and a
     * library that changed since may have moved it. Nothing is written when nothing differs.
     */
    fun learnPlaces(episodes: List<Item>) {
        val places = episodes.mapNotNull { e -> e.watchOrder?.let { e.id to it } }.toMap()
        if (places.isEmpty()) return
        _index.update { idx ->
            val changed = idx.entries.filter { (id, e) -> places[id] != null && places[id] != e.item.watchOrder }
            if (changed.isEmpty()) idx
            else idx.copy(entries = idx.entries + changed.mapValues { (id, e) -> e.copy(item = e.item.copy(watchOrder = places[id])) })
        }
    }

    /** Atomically change one entry (no-op when it was deleted meanwhile). */
    fun update(itemId: String, f: (DownloadEntry) -> DownloadEntry) {
        _index.update { idx ->
            val e = idx.entries[itemId] ?: return@update idx
            val n = f(e)
            if (n === e) idx else idx.copy(entries = idx.entries + (itemId to n))
        }
    }

    /**
     * Shows whose snapshot is only what an episode said of them (a name and no pictures: see
     * [filedUnderTheirSeries]) are read from the server, and their poster, backdrop and logo
     * saved for offline, as [DownloadService] saves a show's at its first download. Quiet on a
     * failure: the next look tries again.
     */
    suspend fun mendTitles(api: RoxyApi) {
        val thin = _index.value.titles.filter { (_, t) -> t.item.isSeries && t.item.images.isEmpty() }.keys
        for (id in thin) {
            val full = try {
                api.item(id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.i("downloads: the show %s could not be read (%s)", id, e.message)
                continue
            }
            _index.update { idx -> idx.titles[id]?.let { t -> idx.copy(titles = idx.titles + (id to t.copy(item = full))) } ?: idx }
            for (type in listOf("poster", "backdrop", "logo")) {
                val url = api.imageUrl(full, type, PICTURE_WIDTHS[type]) ?: continue
                val saved = try {
                    val bytes = api.bytes(url)
                    withContext(Dispatchers.IO) {
                        val f = imageFile(id, type)
                        f.parentFile?.mkdirs()
                        bytes.isNotEmpty() && run { f.writeBytes(bytes); true }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                if (saved) markTitleImage(id, type)
            }
        }
    }

    /**
     * What a download says of itself is the server's while it answers: its watch state, and its
     * name, number, date and words. A download kept all of it as on the day it was made: an
     * episode watched at home afterwards was still "Play S1 E1" on the plane (offline audit
     * OV-1, 2026-12-20), and one saved while the server had an episode's name wrong kept the
     * wrong name after the server had put it right. Each show's episodes (and each film) are
     * read and taken in, except the watch state where this phone has progress the server has
     * not had yet (its own is newer). A saved picture the server has another of now is fetched
     * again. Quiet on a failure: the next look tries again.
     */
    suspend fun learnFromServer(api: RoxyApi) {
        val byTitle = _index.value.entries.values.groupBy { it.titleId }
        val learned = mutableMapOf<String, Item>()
        for ((titleId, entries) in byTitle) {
            val items = try {
                if (entries.all { it.item.isMovie }) entries.map { api.item(it.itemId) }
                else api.allItems(type = "episode", parent = titleId, recursive = true).items
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.i("downloads: what the server says of %s could not be read (%s)", titleId, e.message)
                continue
            }
            for (it in items) learned[it.id] = it
        }
        if (learned.isEmpty()) return
        _index.update { idx ->
            val notSent = idx.pendingProgress.map { it.itemId }.toSet()
            val changed = idx.entries.mapNotNull { (id, e) ->
                val now = learned[id] ?: return@mapNotNull null
                val item = e.item.toldBy(now).let { if (id in notSent) it else it.copy(userData = now.userData) }
                if (item == e.item) null else id to e.copy(item = item)
            }
            if (changed.isEmpty()) idx else idx.copy(entries = idx.entries + changed)
        }
        for ((id, now) in learned) renewPictures(api, id, now)
    }

    /** The words of [now] over a download's own. Its files, pictures and place are not words: they have ways of their own. */
    private fun Item.toldBy(now: Item): Item =
        if (now.title.isBlank()) this
        else copy(
            title = now.title, sortTitle = now.sortTitle, overview = now.overview, year = now.year,
            premiered = now.premiered, airDate = now.airDate, indexAired = now.indexAired ?: indexAired,
        )

    /**
     * The saved pictures of the download [id] whose address on the server is another now (the
     * address says when the server fetched the picture) are fetched again. The old one stands
     * until the new one is whole.
     */
    private suspend fun renewPictures(api: RoxyApi, id: String, now: Item) {
        val saved = _index.value.entries[id] ?: return
        for (type in saved.images) {
            val address = now.images[type] ?: continue
            if (address == saved.item.images[type]) continue
            val url = api.imageUrl(now, type, PICTURE_WIDTHS[type] ?: continue) ?: continue
            try {
                val bytes = api.bytes(url)
                if (bytes.isEmpty()) continue
                val there = withContext(Dispatchers.IO) {
                    // Deleted meanwhile: its folder is not made again.
                    if (_index.value.entries[id] == null) false
                    else File(imageFile(id, type).path + ".new").let { next -> next.writeBytes(bytes); next.renameTo(imageFile(id, type)) }
                }
                if (there) update(id) { it.copy(item = it.item.copy(images = it.item.images + (type to address))) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.i("downloads: the new %s of %s could not be fetched (%s)", type, id, e.message)
            }
        }
    }

    fun markTitleImage(titleId: String, type: String) {
        _index.update { idx ->
            val t = idx.titles[titleId] ?: return@update idx
            if (type in t.images) idx else idx.copy(titles = idx.titles + (titleId to t.copy(images = t.images + type)))
        }
    }

    /**
     * Ask the service to work through the queue (it exits on its own when nothing is left).
     * [queueChanged]: something was queued or resumed, so a run that is ending runs again;
     * any other kick (the app opened, the server back, a network came) wakes a run that
     * waits for the server and starts one that is not running, but does not make a run that
     * gave up on the server start over (see DownloadService.finishRun).
     */
    fun kick(queueChanged: Boolean = false) {
        if (_index.value.entries.values.none { it.state == DownloadState.Queued || it.state == DownloadState.WaitingForWifi }) return
        runCatching { ContextCompat.startForegroundService(context, DownloadService.startIntent(context, queueChanged)) }
            .onFailure { Timber.w(it, "could not start the download service") }
    }

    internal fun nudge() { nudges.trySend(Unit) }

    /** Waits [ms], or less when a kick comes meanwhile. True when it was a kick. */
    internal suspend fun awaitNudge(ms: Long): Boolean = kotlinx.coroutines.withTimeoutOrNull(ms) { nudges.receive() } != null

    // ---- offline watch state ----

    /**
     * Playback position for a downloaded item: shown on the Downloads page straight away
     * and, when [reportedToServer] is false, kept for [syncProgress] once the server answers.
     */
    /**
     * Queue a position (or, [played], a watched mark) for [itemId]. [durableNow]: written to
     * the journal before this returns (watched marks, stop and end reports: the ones a kill
     * right after must not lose; they come at transitions, not while frames are drawn). Other
     * reports are written moments later on the journal's thread. Returns false when a
     * [durableNow] write failed (kept in memory, retried).
     * [profile]: the profile that is watching (the player names the one it was opened by).
     * When that is no longer the active one (it was deleted on another device while this
     * one played on, see [Prefs.forgetProfile]) nothing is queued for the server: sent with
     * no profile, the rest of the film would land in the login's default profile.
     */
    fun recordProgress(itemId: String, positionMs: Long, reportedToServer: Boolean, played: Boolean = false, audioIndex: Int? = null, subtitleIndex: Int? = null, ageMs: Long = 0, sourceId: String? = null, durationMs: Long? = null, sourceSize: Long? = null, durableNow: Boolean = false, profile: String? = prefs.session.value.profileId): Boolean {
        val reportedToServer = reportedToServer || profile != prefs.session.value.profileId
        _index.update { idx ->
            val e = idx.entries[itemId]
            val entries = if (e == null) idx.entries else {
                val old = e.item.userData ?: UserData()
                val ud = old.copy(
                    positionMs = positionMs,
                    // The phone's own Continue Watching (the server is away) orders by this.
                    lastPlayedAt = java.time.Instant.ofEpochMilli(clock.wallMs() - ageMs.coerceAtLeast(0)).toString(),
                    played = played || (old.played && positionMs == 0L),
                    // Kept for offline playback: a saved -1 starts the download with subtitles off.
                    subtitleIndex = subtitleIndex ?: old.subtitleIndex,
                )
                idx.entries + (itemId to e.copy(item = e.item.copy(userData = ud)))
            }
            val ago = ageMs.coerceAtLeast(0)
            val knew = if (played) null else knewOf(idx.pendingProgress, profile, itemId, startedKnowing[profile to itemId])
            val pending = pendingAfter(idx.pendingProgress, profile, itemId, reportedToServer,
                PendingProgress(profile, itemId, positionMs, clock.wallMs() - ago, played, audioIndex, subtitleIndex, sourceId, durationMs, sourceSize,
                    elapsedAt = clock.elapsedMs() - ago, bootCount = clock.bootCount(), knewPlayed = knew))
            idx.copy(entries = entries, pendingProgress = pending)
        }
        // A watched mark of this phone's own is what it knows from now on (a viewing after it, too).
        if (played) startedKnowing[profile to itemId] = true
        if (durableNow) return writeQueueNow()
        writeQueue()
        return true
    }

    /**
     * A viewing of [itemId] begins, from a copy that had it as watched or not ([played]: the
     * server's answer when it gave one, else this phone's own). Reports of this item not sent
     * yet win over it: a viewing that goes on from them knew what they knew (see [knewOf]).
     */
    fun playStarts(itemId: String, played: Boolean, profile: String? = prefs.session.value.profileId) {
        startedKnowing[profile to itemId] = knewOf(_index.value.pendingProgress, profile, itemId, played) ?: played
    }

    /**
     * Write the queue as it is now, on the journal's own thread (a report is made on the
     * player's; a disk that stalls must not stall playback). Writes run one at a time, in
     * order, without the index's 400 ms wait; changes made while one is waiting are written
     * by it (it reads the queue when it runs), so many quick changes are one write. A write
     * that fails is tried again every few seconds until one goes through, and any new
     * report tries again too (every write is the whole queue).
     */
    private fun writeQueue() {
        if (!queueWriteWaiting.compareAndSet(false, true)) return
        journalScope.launch {
            queueWriteWaiting.set(false)
            if (pauseBackgroundWrites) return@launch
            writeQueueNow()
        }
    }

    /**
     * After a failed write: one more try in [JOURNAL_RETRY_MS], whoever failed. Retrying at
     * once (as the first version of writeQueueNow did) spun in a tight loop of failing writes
     * for as long as the disk refused them.
     */
    private fun retryLater() {
        if (!queueRetryWaiting.compareAndSet(false, true)) return
        journalScope.launch {
            kotlinx.coroutines.delay(journalRetryMs)
            queueRetryWaiting.set(false)
            writeQueue()
        }
    }


    /**
     * Write the queue as it is now, on this thread, and say whether it went down. The
     * background writer goes through here too: one at a time, each reading the queue under
     * the lock, so a write never puts down an older queue after a newer one.
     */
    private fun writeQueueNow(): Boolean = synchronized(journalLock) {
        journalWriteAttempts.incrementAndGet()
        val ok = journal.write(_index.value.pendingProgress).isSuccess
        queueWriteFailed = !ok
        if (!ok) retryLater()
        ok
    }


    /** Tests: the background writer does nothing (to show what a kill right after a report keeps). */
    @Volatile internal var pauseBackgroundWrites = false

    /** Waits until the queue as it is now has been written (tests; a clean shutdown). */
    internal suspend fun awaitQueueWritten() { writeQueue(); kotlinx.coroutines.withContext(journalThread) { } }

    /** Whether a position for [itemId] (this profile) is waiting to be sent. */
    /** The newest progress this profile recorded offline for [itemId] and has not sent yet. */
    fun latestPendingProgress(itemId: String): PendingProgress? {
        val profile = prefs.session.value.profileId
        return _index.value.pendingProgress.filter { it.itemId == itemId && it.profileId == profile }.maxByOrNull { it.at }
    }

    fun hasPendingProgress(itemId: String): Boolean {
        val profile = prefs.session.value.profileId
        return _index.value.pendingProgress.any { it.itemId == itemId && it.profileId == profile }
    }

    /**
     * Send the queued positions and "watched" marks, oldest first (every report goes through
     * here: see ProgressReporter). Only the active profile's are sent, each naming that
     * profile itself: the client's own header is the profile active when the request leaves,
     * which may be another by then (Switch profile during a drain), and the report would be
     * written to that one. An entry with no profile goes as before, with the client's header.
     * Returns null when the queue was sent, or the failure that stopped it (the rest stays
     * queued).
     */
    suspend fun syncProgress(api: RoxyApi): Throwable? = syncLock.withLock {
        val profile = prefs.session.value.profileId
        val mine = _index.value.pendingProgress.filter { it.profileId == profile }
        val ageOf = { p: PendingProgress -> pendingAgeMs(p, clock.wallMs(), clock.elapsedMs(), clock.bootCount()) }
        drainPending(mine, clock.wallMs(), age = ageOf,
            send = { p ->
                // Sent as an age by this device's clocks: the time since boot when the entry is
                // from this boot (the date may have been set meanwhile), else the difference
                // of two dates; at stays for an older server.
                val age = ageOf(p)
                if (p.played) api.setPlayed(p.itemId, true, at = p.at, ageMs = age, profileId = p.profileId)
                else api.progress(p.itemId, p.positionMs, p.audioIndex, p.subtitleIndex, at = p.at, ageMs = age, sourceId = p.sourceId, durationMs = p.durationMs, profileId = p.profileId, knewPlayed = p.knewPlayed, sourceSize = p.sourceSize)
            },
            remove = { p ->
                _index.update { idx -> idx.copy(pendingProgress = idx.pendingProgress - p) }
                writeQueue()
                Timber.i("progress sent item=%s pos=%dms played=%s", p.itemId, p.positionMs, p.played)
            },
        )
    }

    /** The queued reports of a profile that no longer exists: there is nowhere to send them. */
    fun dropPendingOf(profileId: String) {
        if (_index.value.pendingProgress.none { it.profileId == profileId }) return
        _index.update { idx -> idx.copy(pendingProgress = idx.pendingProgress.filterNot { it.profileId == profileId }) }
        writeQueue()
    }

    // ---- service helpers ----

    /** The next entry to fetch, honouring the Wi-Fi-only setting; flips waiting entries back when the network allows. */
    fun nextToFetch(): DownloadEntry? {
        val wifiOk = !prefs.downloadsWifiOnly.value || isUnmetered()
        if (wifiOk) {
            _index.update { idx ->
                val fixed = idx.entries.mapValues { (_, e) -> if (e.state == DownloadState.WaitingForWifi) e.copy(state = DownloadState.Queued) else e }
                idx.copy(entries = fixed)
            }
        } else {
            _index.update { idx ->
                val fixed = idx.entries.mapValues { (_, e) -> if (e.state == DownloadState.Queued) e.copy(state = DownloadState.WaitingForWifi) else e }
                idx.copy(entries = fixed)
            }
            return null
        }
        return _index.value.entries.values.filter { it.state == DownloadState.Queued }.minByOrNull { it.addedAt }
    }

    fun isUnmetered(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Where the service writes while fetching; the length is the resume offset. */
    fun partFileFor(e: DownloadEntry): File = partFile(e)

    /**
     * Remove what was written for [e] after it was deleted. [delete] clears the folders once,
     * right away; a fetch that was running (images, subtitles, the first bytes of the video)
     * may write after that and bring them back, with nothing left that would ever remove
     * them. Does nothing for an item that is listed (again): only folders no entry and no
     * title stands for are removed.
     */
    fun removeLeftovers(e: DownloadEntry) {
        // One clearer at a time: delete's background job may be walking the same folder,
        // and two walks of one folder trip over each other's removals.
        synchronized(foldersLock) {
            val idx = _index.value
            for (id in setOf(e.itemId, e.titleId)) {
                if (id !in idx.entries && id !in idx.titles) dir(id).deleteRecursively()
            }
        }
    }

    /**
     * Fetch the external subtitle files of [itemId] that are not beside its video yet, and
     * note on the entry the ones the server did not give ([DownloadEntry.missingSidecars]),
     * so they are asked for again instead of the download ending without them for good.
     * Returns false when the server did not answer (the rest was not tried).
     */
    suspend fun fetchSidecars(api: RoxyApi, itemId: String): Boolean = sidecarLock.withLock {
        withContext(Dispatchers.IO) {
            val e = entry(itemId) ?: return@withContext true
            val src = e.item.primarySource ?: return@withContext true
            val dir = dir(itemId)
            val missing = ArrayList<Int>()
            var answered = true
            for (s in sidecarsOf(e.item)) {
                val f = File(dir, s.fileName)
                if (f.exists()) continue
                if (!answered) { missing += s.index; continue }
                when (fetchSidecar(api, "${api.baseUrl}/v1/sources/${src.id}/subtitles/${s.index}", f)) {
                    SidecarFetch.Saved, SidecarFetch.Gone -> Unit
                    SidecarFetch.Refused -> missing += s.index
                    SidecarFetch.NoAnswer -> { missing += s.index; answered = false }
                }
            }
            update(itemId) { if (it.missingSidecars == missing) it else it.copy(missingSidecars = missing) }
            if (entry(itemId) == null) removeLeftovers(e) // deleted meanwhile: do not leave the files behind
            answered
        }
    }

    /** One sidecar, written under another name first so a stopped write is never taken for the file. */
    private fun fetchSidecar(api: RoxyApi, url: String, target: File): SidecarFetch = try {
        api.http.newCall(okhttp3.Request.Builder().url(url).get().build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                Timber.d("sidecar %s: HTTP %d", target.name, resp.code)
                return@use sidecarAnswer(resp.code, 0)
            }
            // Written as it comes and no more than maxSidecarBytes: a subtitle file is the
            // library's, of any size, and one read whole into memory could end the app.
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "sidecar.tmp")
            val written = resp.body.byteStream().use { copyAtMost(it, tmp, maxSidecarBytes) }
            if (written > maxSidecarBytes) {
                tmp.delete()
                Timber.w("sidecar %s: larger than %d bytes, not kept", target.name, maxSidecarBytes)
                return@use SidecarFetch.Gone
            }
            val result = sidecarAnswer(resp.code, written.toInt())
            if (result == SidecarFetch.Saved) {
                if (!tmp.renameTo(target)) { tmp.delete(); throw java.io.IOException("could not move ${target.name} into place") }
            } else tmp.delete()
            result
        }
    } catch (t: Exception) {
        Timber.d("sidecar %s: %s", target.name, t.message)
        SidecarFetch.NoAnswer
    }

    /**
     * Ask again for the subtitle files earlier fetches did not get ([DownloadEntry.missingSidecars]),
     * finished downloads included: the service only looks at an item while it fetches its
     * video. Called when the server is known to answer (the app signed in, the queue ran
     * dry); stops at the first try without an answer, and keeps to the Wi-Fi-only setting.
     */
    suspend fun retryMissingSidecars(api: RoxyApi) {
        if (prefs.downloadsWifiOnly.value && !isUnmetered()) return
        // A download that is being fetched right now gets its sidecars from the service.
        val waiting = _index.value.entries.values.filter { it.missingSidecars.isNotEmpty() && it.state != DownloadState.Downloading }
        for (e in waiting) if (!fetchSidecars(api, e.itemId)) return
    }

    // ---- persistence ----

    private fun load(): DownloadIndex {
        // An index that is missing or cannot be read is rebuilt from what can still be read of
        // it and from the folders on disk (see readIndexFile), never taken for "no downloads".
        // The queue is read whatever else is there: without downloads, downloads.json may
        // never be written.
        val idx = readIndexFile(indexFile, json, root, ::safeSegment)
        // Reconcile with disk after a process death: a download that was running is queued
        // again from the bytes on disk; a finished one whose file vanished is dropped.
        val entries = idx.entries.mapNotNull { (id, e) ->
            when {
                e.isDone && !videoFile(e).exists() -> null
                e.state == DownloadState.Downloading -> id to e.copy(state = DownloadState.Queued, bytesDone = partFile(e).length())
                else -> id to e.copy(bytesDone = if (e.isDone) e.bytesTotal else partFile(e).length())
            }
        }.toMap()
        val queue = journal.read() ?: idx.pendingProgress
        return filedUnderTheirSeries(idx.copy(entries = entries, pendingProgress = queue))
    }

    private suspend fun save(idx: DownloadIndex) = withContext(Dispatchers.IO) {
        indexWrites.incrementAndGet()
        runCatching { writeIndexFile(indexFile, json.encodeToString(DownloadIndex.serializer(), idx)) }
            .onFailure { Timber.w(it, "could not save the downloads index") }
    }

    /**
     * Resume waiting downloads when the phone's traffic can go over a usable network (Wi-Fi
     * after mobile data, or any network after none): on those changes only ([NetworkTurns]).
     * Every capabilities change of an unmetered network used to kick, and a network that
     * comes brings several (it is validated, its signal moves): two Wi-Fi off/on cycles
     * started the service 9 times over (six-area audit L7).
     *
     * It follows the DEFAULT network, the one the queue asks about ([isUnmetered]: the active
     * network) and the one the bytes would come over. A Wi-Fi that comes is reported first,
     * while the phone still goes over mobile data until the Wi-Fi is found to work: kicked
     * then (by every network's callback, after L7), the service found mobile data, put the
     * download back to waiting, and the Wi-Fi taking over a moment later woke nothing; it
     * waited until something else was queued (error audit 2026-12-20, PV-7).
     */
    private fun watchNetwork() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val turns = NetworkTurns<Network>()
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                // The default network's capabilities follow its onAvailable at once (API 26+): it is counted there.
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (turns.seen(network, unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))) kick()
                }
                override fun onLost(network: Network) { turns.lost(network) }
            })
        }.onFailure { Timber.w(it, "network callback") }
    }
}

/**
 * Which changes of the device's default network (the one its traffic goes over) are worth
 * waking the downloads for: a network after none, and one that is not metered after a
 * metered one (for "Wi-Fi only"). Anything else (its signal or validation changing, another
 * network of the same kind taking over, Wi-Fi giving way to mobile data) changes nothing the
 * queue waits for. Callbacks come one at a time on the system's thread; [N] names a network
 * (tests use strings).
 */
internal class NetworkTurns<N : Any> {
    private var current: N? = null
    private var free = false

    /** [network] is the default network now, metered or not. True when this is a turn for the better. */
    @Synchronized fun seen(network: N, unmetered: Boolean): Boolean {
        val turn = current == null || (unmetered && !free)
        current = network
        free = unmetered
        return turn
    }

    /** [network] went: if it was the default, there is none until the next is [seen]. */
    @Synchronized fun lost(network: N) {
        if (network != current) return
        current = null
        free = false
    }
}

/**
 * Downloads under way, as a summary says them: how many come in now ([coming]), and how
 * many only wait, and for what: the Wi-Fi ([wifi]), Roxy to answer ([roxy]). One that only
 * waits never reads "downloading" (error audit 2026-12-20, PV-9: a season waiting for Wi-Fi
 * said "Downloading Season 1 · 1 of 3 · 33%", and Account "1 downloading", while the
 * episode's own menu said "Waiting for Wi-Fi").
 */
data class UnderWay(val coming: Int = 0, val wifi: Int = 0, val roxy: Int = 0) {
    val any: Boolean get() = coming + wifi + roxy > 0

    /** In a summary's line: "2 downloading  ·  1 waiting for Wi-Fi" (empty when there is none). */
    fun words(): String = listOfNotNull(
        coming.takeIf { it > 0 }?.let { "$it downloading" },
        wifi.takeIf { it > 0 }?.let { "$it waiting for Wi-Fi" },
        roxy.takeIf { it > 0 }?.let { "$it waiting for Roxy" },
    ).joinToString("  ·  ")

    /** In a word or three, as a season's own state: what comes in, else what it waits for. */
    val short: String get() = when {
        coming > 0 -> "Downloading"
        wifi > 0 -> "Waiting for Wi-Fi"
        roxy > 0 -> "Waiting for Roxy"
        else -> ""
    }
}

fun underWay(entries: Collection<DownloadEntry>): UnderWay {
    var coming = 0; var wifi = 0; var roxy = 0
    for (e in entries) when {
        e.state == DownloadState.WaitingForWifi -> wifi++
        e.state == DownloadState.Queued && e.error == DownloadService.WAITING_FOR_SERVER -> roxy++
        e.state == DownloadState.Queued || e.state == DownloadState.Downloading -> coming++
    }
    return UnderWay(coming, wifi, roxy)
}

/** "1.2 GB", "340 MB", "12 KB". */
fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%d MB".format(b / (1L shl 20))
    b >= 1L shl 10 -> "%d KB".format(b / (1L shl 10))
    else -> "$b B"
}

/**
 * Episodes downloaded from their own page were filed under the episode itself as their show
 * (the page passed the episode where its series belonged): the Downloads page listed each one
 * as a show of its own, and its "Find more episodes" opened a series page for an episode's id,
 * which the server answers "not found" (Drew 2026-12-20, KonoSuba). Each such entry is filed
 * under its series again, and the series' snapshot is what the episode says of it (its name)
 * until [Downloads.mendTitles] reads the server's. Nothing else changes.
 */
internal fun filedUnderTheirSeries(idx: DownloadIndex): DownloadIndex {
    val misfiled = idx.entries.filterValues { e -> e.item.isEpisode && e.titleId == e.itemId && e.item.seriesId != null }
    if (misfiled.isEmpty()) return idx
    val entries = idx.entries + misfiled.mapValues { (_, e) -> e.copy(titleId = e.item.seriesId!!) }
    val titles = idx.titles.toMutableMap()
    for (e in misfiled.values) {
        val series = e.item.seriesId!!
        if (series !in titles) titles[series] = TitleSnapshot(Item(id = series, type = "series", title = e.item.seriesTitle.orEmpty()))
    }
    val inUse = entries.values.map { it.titleId }.toSet()
    return idx.copy(entries = entries, titles = titles.filterKeys { it in inUse })
}
