package tv.roxy.tv.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import tv.roxy.tv.api.FontFile
import java.io.File
import java.security.MessageDigest

/**
 * The fonts of the files the player opens with their fonts apart. A Matroska file carries
 * its subtitles' fonts ahead of its first frame (a third of the anime here more than 5 MB,
 * the largest 54 MB, 2026-12-17), and mpv read all of it over the network at every start
 * before the first picture. The server sends the file with them as a Void element mpv
 * steps over (/v1/stream/{id}?attachments=apart), names them by their content
 * (/v1/sources/{id}/fonts), and the player is given them here as a folder of that file's
 * fonts (`sub-fonts-dir`): libass loads every font in it, as it did the file's own, so the
 * subtitles are drawn the same (checked pixel for pixel on 2026-12-17). A font is fetched
 * once and kept by its content: the episodes of a season share theirs.
 *
 * [list] names a file's fonts, [fetch] one of them (by the file and the font's index),
 * handing its bytes to `into` as they arrive. Anything that goes wrong is null from
 * [folderFor]: the file then opens as it always did.
 *
 * The wait for them goes by the bytes, not by a clock ([stallMs]): it was a flat 20 s, and a
 * file of 44 MB of fonts on a 15 Mbit/s link took 25 s to fetch, so the player gave up, opened
 * the file with its fonts inside and read every font a second time in the stream (about 45 s
 * to the picture where 26 would do; six-area audit N4). A fetch that moves is not given up: the
 * fonts inside the stream would cost the same bytes before the first picture. Only when no
 * byte has come for [stallMs] (a server that is stuck) does the wait end, and the fetches
 * under way end with it (a cancelled call stops its download); a font that came whole is kept.
 *
 * **A start does not wait for fonts that take long** (2026-12-22): over a slow line (1.9 Mbit/s)
 * an episode with 10.5 MB of them stood 45 s on the spinner before anything of the video was
 * asked for. Once it is clear that they need more than [LONGEST_MS] ([startsWithout]) the file
 * is opened with those that are here, the smallest having been fetched first (a dialogue's font
 * is small; the large ones are for signs), and the rest come behind the video: one at a time,
 * only while the player has room ahead ([room]), until all are here and the player is given a
 * second folder with every one of them (MpvPlayer.fontsCame). Until then a line in a font that
 * is not here yet is drawn in a stand-in. The next episode's fonts are fetched under the same
 * rule, after this one's: they were fetched at this one's start, over the same line.
 */
class FontStore(
    private val root: File,
    private val list: suspend (sourceId: String) -> List<FontFile>,
    private val fetch: suspend (sourceId: String, index: Int, into: (ByteArray, Int) -> Unit) -> Unit,
    private val maxBytes: Long = MAX_BYTES,
    private val stallMs: Long = STALL_MS,
    private val againMs: Long = AGAIN_MS,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val kept = File(root, "kept")
    private val folders = File(root, "now")
    private val lock = Mutex()
    /** The fonts being fetched now, by their content: a second asker waits for the first. */
    private val fetching = HashMap<String, CompletableDeferred<Unit>>()
    private val lists = object : LinkedHashMap<String, List<FontFile>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<FontFile>>?) = size > 64
    }
    /** Who has fonts of theirs still to come, and how much of each font under way is here; with [fetching]. */
    private val wants = HashSet<Want>()
    private val came = HashMap<String, Long>()
    /** The one font that is fetched behind a video now (see [held]). */
    private var turn: String? = null

    /**
     * Whether the line has room beside the video that plays for fonts nobody waits for
     * ([FontRoom]): the player says so while it is open; null, there is none, and they come freely.
     */
    @Volatile var room: (() -> Boolean)? = null

    /** What a start is given: the folder to open with and, when some fonts are still to come, the folder of all of them once they are here (null: they could not be had). */
    class ForStart(val dir: File, val rest: Deferred<File?>?)

    /** Someone who asks for a file's fonts: how much it matters ([START], [REST], [AHEAD]), and when something last came for them. */
    private inner class Want(@Volatile var rank: Int) {
        @Volatile var movedAt = now()
        /** The fonts that were not here when it asked, when that was, and how much of them had come already. */
        @Volatile var asked: Asked? = null
        /** The fetching under way, to be stopped when a start goes on without it. */
        @Volatile var work: Job? = null
        /** Its folder is made, or there will be none; under [lock]. */
        var over = false
    }

    private class Asked(val all: List<FontFile>, val missing: List<FontFile>, val at: Long, val hadCome: Long)

    /**
     * The fonts of this file in a folder of their own, for its load; null: not to be had
     * (or nothing came for [stallMs]: the fetches under way are stopped). Fonts that would
     * keep the start waiting are left to [ForStart.rest], which goes on in [behind].
     */
    suspend fun folderFor(sourceId: String, behind: CoroutineScope): ForStart? = withContext(Dispatchers.IO) {
        val want = Want(START)
        val all = behind.async(Dispatchers.IO) { bring(sourceId, want) }
        try {
            while (true) {
                if (withTimeoutOrNull(LOOK_EVERY_MS) { all.join(); true } != null)
                    return@withContext (if (all.isCancelled) null else all.await())?.let { ForStart(it, null) }
                val asked = want.asked ?: continue
                val here = hereOf(asked.missing)
                if (!startsWithout(now() - asked.at, here - asked.hadCome, asked.missing.sumOf { it.size } - here)) continue
                val dir = lock.withLock {
                    if (want.over) null // they came, or failed, this very moment: the next look says so
                    else makeFolder(folderName(sourceId), asked.all).also { want.rank = REST }
                } ?: continue
                // What is under way stops, for the video to have the line: begun again when there is room.
                want.work?.cancel()
                Timber.i("fonts of %s: %d of %d here after %d ms; the video starts, the rest come behind it", sourceId, asked.all.count { fileOf(it).isFile }, asked.all.size, now() - asked.at)
                return@withContext ForStart(dir, all)
            }
            @Suppress("UNREACHABLE_CODE") null
        } catch (e: CancellationException) {
            all.cancel()
            throw e
        } catch (e: Exception) {
            all.cancel()
            Timber.w(e, "fonts of %s: the file opens with them", sourceId)
            null
        }
    }

    /** All of the file's fonts, in a folder: for a start that waits, or behind one that went on without them (asked for again then, a few times). */
    private suspend fun bring(sourceId: String, want: Want): File? {
        var pause = 0L
        repeat(TRIES) {
            val fonts = whileMoving(want) { keep(sourceId, want) }
            lock.withLock {
                if (fonts != null || want.rank == START) {
                    want.over = true
                    return if (fonts == null) null else runCatching { makeFolder(folderName(sourceId) + (if (want.rank == START) "" else ALL), fonts, whole = true) }
                        .onFailure { Timber.w(it, "fonts of %s: no folder", sourceId) }.getOrNull()
                }
            }
            delay(pause)
            pause = if (pause == 0L) againMs else minOf(pause * 2, AGAIN_AT_MOST_MS)
        }
        Timber.w("fonts of %s: the rest could not be had; stand-ins are drawn for them", sourceId)
        return null
    }

    /** A folder of those of [fonts] that are here ([whole]: every one of them must be). With [lock]. */
    private fun makeFolder(name: String, fonts: List<FontFile>, whole: Boolean = false): File {
        val dir = File(folders, name)
        dir.deleteRecursively()
        if (!dir.mkdirs()) error("no folder $name")
        fonts.forEachIndexed { i, f ->
            if (fileOf(f).isFile) link(fileOf(f), File(dir, "%03d%s".format(i, extensionOf(f.filename)))) else check(!whole) { "font ${f.index} is gone again" }
        }
        dir.setLastModified(System.currentTimeMillis())
        forgetOldFolders(keep = dir)
        trim()
        return dir
    }

    /** The fonts of a file that may play next, fetched now and kept (nothing else is made). */
    suspend fun fetchAhead(sourceId: String) {
        val want = Want(AHEAD)
        withContext(Dispatchers.IO) { whileMoving(want) { keep(sourceId, want) } }
    }

    /**
     * [work] while it moves: stopped (null) when nothing has come for [stallMs]. Anything
     * else that goes wrong is null too, said in the log; the caller's own end is its own.
     */
    private suspend fun <T> whileMoving(want: Want, work: suspend () -> T): T? = coroutineScope {
        want.movedAt = now()
        val job = async { runCatching { work() } }
        want.work = job
        val watch = launch {
            while (true) {
                delay(minOf(stallMs, WATCH_MS))
                if (now() - want.movedAt >= stallMs) {
                    Timber.w("fonts: nothing came for %d ms: the fetches stop", stallMs)
                    job.cancel()
                    return@launch
                }
            }
        }
        val r = try { job.await() } catch (e: CancellationException) { currentCoroutineContext().ensureActive(); null } finally { watch.cancel() }
        r?.onFailure { if (it is CancellationException) currentCoroutineContext().ensureActive() else Timber.w(it, "fonts not had apart") }?.getOrNull()
    }

    /** Every font of the file in the store (fetched where it is not, the smallest first), checked against its content. */
    private suspend fun keep(sourceId: String, want: Want): List<FontFile> {
        val fonts = synchronized(lists) { lists[sourceId] } ?: list(sourceId).also { l -> synchronized(lists) { lists[sourceId] = l } }
        want.movedAt = now()
        for (f in fonts) require(f.sha256.matches(HASH)) { "a font named by something else than its content" }
        val missing = fonts.distinctBy { it.sha256 }.filter { !fileOf(it).isFile }.sortedBy { it.size }
        if (missing.isNotEmpty()) {
            kept.mkdirs()
            val gate = Semaphore(AT_ONCE)
            try {
                want.asked = Asked(fonts, missing, now(), hereOf(missing))
                synchronized(fetching) { wants += want }
                coroutineScope {
                    for (f in missing) { // each in its turn, so that the smallest are here first
                        gate.acquire()
                        launch { try { fetchOnce(sourceId, f) } finally { gate.release() } }
                    }
                }
            } finally {
                synchronized(fetching) { wants -= want }
            }
        }
        val t = System.currentTimeMillis()
        fonts.forEach { fileOf(it).setLastModified(t) }
        return fonts
    }

    /** How many bytes of these fonts are here, the parts of those under way too. */
    private fun hereOf(fonts: List<FontFile>): Long = synchronized(fetching) { fonts.sumOf { f -> if (fileOf(f).isFile) f.size else came[f.sha256] ?: 0L } }

    /** How much the font matters to the one it matters most to; null: to nobody any more. With [fetching]. */
    private fun rankOf(sha: String): Int? = wants.filter { w -> w.asked?.missing?.any { it.sha256 == sha } == true }.minOfOrNull { it.rank }

    private fun sizeOf(sha: String): Long = wants.firstNotNullOfOrNull { w -> w.asked?.missing?.firstOrNull { it.sha256 == sha }?.size } ?: Long.MAX_VALUE

    /**
     * Whether a font must wait: one a start waits for never does. The others go one at a time,
     * the playing file's before the next one's, never while a start waits for fonts of its
     * own, and only while the video has the line to spare ([room]).
     */
    private fun held(sha: String): Boolean = synchronized(fetching) {
        val mine = rankOf(sha) ?: return false
        if (mine == START) return false
        if (wants.any { it.rank < mine } || room?.invoke() == false) {
            // Held on purpose: that is no server that is stuck.
            for (w in wants) if (w.rank != START) w.movedAt = now()
            return true
        }
        // One that has begun goes on; else the smallest.
        if (turn.let { it == null || it !in fetching || rankOf(it) != mine })
            turn = fetching.keys.filter { rankOf(it) == mine }.minByOrNull { if (it in came) -1L else sizeOf(it) }
        turn != sha
    }

    /**
     * One font fetched and kept, once however many ask for it at the same moment (the next
     * episode's fonts fetched ahead while this one's are fetched to play: a font both carry
     * was fetched twice). One that waited for a fetch that failed fetches it itself. Its bytes
     * go to a file as they come, checked against its name as they pass: a font is never held
     * whole in memory (four CJK fonts of 10-20 MB at once were 80 MB of the TV's Java heap).
     */
    private suspend fun fetchOnce(sourceId: String, f: FontFile) {
        while (!fileOf(f).isFile) {
            val (mine, done) = synchronized(fetching) {
                fetching[f.sha256]?.let { false to it } ?: (true to CompletableDeferred<Unit>().also { fetching[f.sha256] = it })
            }
            if (mine) { fetchMine(sourceId, f, done); return }
            try {
                done.await()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive() // this one's own end, not the other's failure
            }
        }
    }

    private suspend fun fetchMine(sourceId: String, f: FontFile, done: CompletableDeferred<Unit>) {
        try {
            while (held(f.sha256)) delay(HOLD_MS) // before anything is asked for: a font that waits costs nothing
            val job = currentCoroutineContext()[Job]
            val part = File(kept, ".${f.sha256}.${java.util.UUID.randomUUID()}.part")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                part.outputStream().buffered().use { out ->
                    fetch(sourceId, f.index) { b, n ->
                        out.write(b, 0, n); digest.update(b, 0, n); size += n
                        synchronized(fetching) { came[f.sha256] = size; wants.forEach { it.movedAt = now() } }
                        // Under way, and the video needs the line: read no further, and the server
                        // stops sending. A little now and then, or it takes us for gone.
                        val until = now() + HOLD_AT_MOST_MS
                        while (held(f.sha256) && job?.isActive != false && now() < until) Thread.sleep(HOLD_MS)
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                check(size == f.size && hash == f.sha256) { "font ${f.index} is not what its name says" }
                check(part.renameTo(fileOf(f))) { "font ${f.index} not kept" }
            } finally {
                part.delete()
            }
            done.complete(Unit)
        } catch (t: Throwable) {
            done.completeExceptionally(t)
            throw t
        } finally {
            synchronized(fetching) { fetching.remove(f.sha256); came.remove(f.sha256) }
        }
    }

    private fun fileOf(f: FontFile) = File(kept, f.sha256)

    /**
     * A font in a file's folder: a symbolic link to the kept one (a copy where that cannot be
     * made). It was a hard link, which Android refuses every app (its SELinux policy forbids
     * an app's `link` on files), so every start copied every font, silently: 294-616 ms on the
     * TV for 44 MB of fonts, a step of the start that grew with the fonts' size (six-area audit
     * N5). libass opens each font by its path, and follows the link.
     */
    private fun link(from: File, to: File) {
        try {
            java.nio.file.Files.createSymbolicLink(to.toPath(), from.toPath())
        } catch (e: Exception) {
            Timber.w("fonts: no link for %s (%s): copied", to.name, e.javaClass.simpleName)
            from.copyTo(to, overwrite = true)
        }
    }

    /** The folders of files opened earlier go, all but the last few (a file playing may need its own again: a subtitle change reads it). */
    private fun forgetOldFolders(keep: File) {
        val all = folders.listFiles()?.filter { it.isDirectory && it != keep }?.sortedByDescending { it.lastModified() } ?: return
        all.drop(FOLDERS_KEPT - 1).forEach { it.deleteRecursively() }
    }

    /**
     * The kept fonts beyond [maxBytes] go, those used longest ago first; never one a folder
     * kept still points at (a file playing reads its fonts from there again at a subtitle
     * change). Under the limit nothing is read but their sizes.
     */
    private fun trim() {
        val all = kept.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: return
        val sizes = all.map { it.length() }
        var total = sizes.sum()
        if (total <= maxBytes) return
        val inUse = folders.listFiles().orEmpty().flatMap { d -> d.listFiles().orEmpty().mapNotNull { linkTarget(it) } }.toSet()
        val oldestFirst = all.indices.map { Triple(all[it].lastModified(), sizes[it], all[it]) }.sortedBy { it.first }
        for ((_, size, f) in oldestFirst) {
            if (total <= maxBytes) break
            if (f.name in inUse) continue
            total -= size
            f.delete()
        }
    }

    /** The kept font a folder's entry is a link to (its name), or null. */
    private fun linkTarget(entry: File): String? = runCatching {
        val p = entry.toPath()
        if (java.nio.file.Files.isSymbolicLink(p)) java.nio.file.Files.readSymbolicLink(p).fileName.toString() else null
    }.getOrNull()

    companion object {
        /** About a hundred files' worth of fonts (most hold a megabyte or two). */
        const val MAX_BYTES = 256L * 1024 * 1024
        const val AT_ONCE = 4
        const val FOLDERS_KEPT = 6
        /** How long the fonts may bring nothing before the wait for them ends (see the class). */
        const val STALL_MS = 10_000L
        private const val WATCH_MS = 500L

        /** What a font is wanted for: a start that waits, a video that started without it, one that may play next. */
        private const val START = 0
        private const val REST = 1
        private const val AHEAD = 2

        /** The longest a start waits for its fonts once it knows them, and how long it looks at how fast they come before it says so. */
        const val LONGEST_MS = 3_000L
        const val LOOK_MS = 1_500L
        private const val LOOK_EVERY_MS = 100L
        private const val HOLD_MS = 200L
        /** A download that is held reads on a little this often: the server ends one that nobody reads for ten minutes, a router perhaps sooner. */
        private const val HOLD_AT_MOST_MS = 60_000L
        /** The rest asked for again when it failed: after a few seconds, then twice as long each time, up to a minute. */
        private const val AGAIN_MS = 5_000L
        private const val AGAIN_AT_MOST_MS = 60_000L
        private const val TRIES = 9
        /** What the name of the folder with all of a file's fonts ends in, when the file was opened without some of them. */
        private const val ALL = "-all"

        /**
         * Whether a start goes on without the fonts that are not here: [elapsedMs] after it knew
         * them, [came] bytes of them having come since and [left] still to come. Not at once (a
         * line needs a moment to show its speed), not when they will be here within
         * [LONGEST_MS] at the speed they come, and never later than that.
         */
        internal fun startsWithout(elapsedMs: Long, came: Long, left: Long): Boolean {
            if (left <= 0 || elapsedMs < LOOK_MS) return false
            if (came <= 0) return true
            return elapsedMs + left.toDouble() * elapsedMs / came > LONGEST_MS
        }
        private val HASH = Regex("[0-9a-f]{64}")

        fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

        /** A folder's name for a file: its id's own letters only. */
        internal fun folderName(sourceId: String) = sourceId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(80).ifEmpty { "file" }

        /** What a font's name ends in, when it is a font's ending (libass reads any). */
        internal fun extensionOf(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            return if (ext in setOf("ttf", "otf", "ttc", "otc", "woff", "woff2", "pfb", "pfa")) ".$ext" else ".ttf"
        }
    }
}

/**
 * Whether a video leaves the line to spare for fonts that nobody waits for (FontStore.room):
 * once it has [begin] seconds read ahead, until it has fewer than [stop]; or when its reader has
 * stopped (its cache is full, the file read to its end). [stop] is above what SlowLink measures
 * at (10 s): fonts that take part of the line must not look like a line too slow for the video.
 */
internal class FontRoom(private val begin: Double = 20.0, private val stop: Double = 12.0) {
    @Volatile var open = false; private set

    /** A look (every half second). [fromDisk]: the video is a file on this device; [playing]: it plays, with nothing being opened or reconnected. */
    fun look(fromDisk: Boolean, playing: Boolean, aheadSec: Double?, readerIdle: Boolean) {
        open = fromDisk || (playing && (readerIdle || (aheadSec ?: 0.0) >= (if (open) stop else begin)))
    }
}

/**
 * Whether a file opens with its fonts apart: a file on the server (not a download), that is
 * Matroska and carries attachments; streamed as it is or converted. A conversion asked for
 * with the fonts apart carries none of them (RoxyApi.transcodeUrl), and every restart of it
 * (a far seek, a step down, a reconnect) reads them from the folder, not again from the link.
 */
internal fun fontsApartWanted(container: String?, attachments: Int, local: Boolean): Boolean {
    if (local || attachments == 0) return false
    val c = container?.lowercase().orEmpty()
    return "matroska" in c || "webm" in c || c == "mkv"
}

/**
 * Whether a file is opened as the server's view of it for players (`attachments=apart`): a
 * Matroska file on the server (not a download, not a conversion) whose fonts, if it has
 * any, are at hand apart ([fontsHad]). The view is the file with its attachments stepped
 * over and, from a server that does so, with the tags at its end no longer pointed at:
 * mkvmerge writes its statistics there, after the last frame, and every player went to the
 * end of the file and back for them at every open, three connections where one does (86%
 * of the library's Matroska files; a start away from home 0.67 -> 0.46 s: Kodi audit,
 * 2026-12-19). A file with no attachments is asked for the same way: a server from before
 * that change answers with the file as it is. A file whose fonts could not be had apart
 * opens as it is, its fonts inside it, as before.
 */
internal fun playerViewWanted(container: String?, attachments: Int, fontsHad: Boolean, local: Boolean, transcoded: Boolean): Boolean {
    if (local || transcoded || (attachments > 0 && !fontsHad)) return false
    val c = container?.lowercase().orEmpty()
    return "matroska" in c || "webm" in c || c == "mkv"
}

/**
 * The address a load opens: the server's view for players when it is asked for ([apart],
 * see [playerViewWanted]), for a file on the server, not a conversion.
 */
internal fun apartAddress(url: String, apart: Boolean, transcoded: Boolean): String {
    if (!apart || transcoded || !url.startsWith("http") || "attachments=apart" in url) return url
    return url + (if ('?' in url) "&" else "?") + "attachments=apart"
}
