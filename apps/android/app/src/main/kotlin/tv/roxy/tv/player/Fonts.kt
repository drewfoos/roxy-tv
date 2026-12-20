package tv.roxy.tv.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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
 * [list] names a file's fonts, [fetch] one of them (by the file and the font's index).
 * Anything that goes wrong is null from [folderFor]: the file then opens as it always did.
 */
class FontStore(
    private val root: File,
    private val list: suspend (sourceId: String) -> List<FontFile>,
    private val fetch: suspend (sourceId: String, index: Int) -> ByteArray,
    private val maxBytes: Long = MAX_BYTES,
) {
    private val kept = File(root, "kept")
    private val folders = File(root, "now")
    private val lock = Mutex()
    /** The fonts being fetched now, by their content: a second asker waits for the first. */
    private val fetching = HashMap<String, CompletableDeferred<Unit>>()
    private val lists = object : LinkedHashMap<String, List<FontFile>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<FontFile>>?) = size > 64
    }

    /** The fonts of this file in a folder of their own, for its load; null: not to be had. */
    suspend fun folderFor(sourceId: String): File? = withContext(Dispatchers.IO) {
        runCatching {
            val fonts = keep(sourceId)
            lock.withLock {
                val dir = File(folders, folderName(sourceId))
                dir.deleteRecursively()
                if (!dir.mkdirs()) error("no folder for $sourceId")
                fonts.forEachIndexed { i, f -> link(fileOf(f), File(dir, "%03d%s".format(i, extensionOf(f.filename)))) }
                dir.setLastModified(System.currentTimeMillis())
                forgetOldFolders(keep = dir)
                trim()
                dir
            }
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Timber.w(it, "fonts of %s: the file opens with them", sourceId) }.getOrNull()
    }

    /** The fonts of a file that may play next, fetched now and kept (nothing else is made). */
    suspend fun fetchAhead(sourceId: String) {
        withContext(Dispatchers.IO) {
            runCatching { keep(sourceId) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Timber.i("fonts of %s not fetched ahead: %s", sourceId, it.message) }
        }
    }

    /** Every font of the file in the store (fetched where it is not), checked against its content. */
    private suspend fun keep(sourceId: String): List<FontFile> {
        val fonts = synchronized(lists) { lists[sourceId] } ?: list(sourceId).also { l -> synchronized(lists) { lists[sourceId] = l } }
        for (f in fonts) require(f.sha256.matches(HASH)) { "a font named by something else than its content" }
        val missing = fonts.distinctBy { it.sha256 }.filter { !fileOf(it).isFile }
        if (missing.isNotEmpty()) {
            kept.mkdirs()
            val gate = Semaphore(AT_ONCE)
            coroutineScope { missing.map { f -> async { fetchOnce(sourceId, f, gate) } }.awaitAll() }
        }
        val now = System.currentTimeMillis()
        fonts.forEach { fileOf(it).setLastModified(now) }
        return fonts
    }

    /**
     * One font fetched and kept, once however many ask for it at the same moment (the next
     * episode's fonts fetched ahead while this one's are fetched to play: a font both carry
     * was fetched twice). One that waited for a fetch that failed fetches it itself.
     */
    private suspend fun fetchOnce(sourceId: String, f: FontFile, gate: Semaphore) {
        val (mine, done) = synchronized(fetching) {
            fetching[f.sha256]?.let { false to it } ?: (true to CompletableDeferred<Unit>().also { fetching[f.sha256] = it })
        }
        if (!mine) {
            try {
                done.await()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive() // this one's own end, not the other's failure
            }
            if (!fileOf(f).isFile) fetchOnce(sourceId, f, gate)
            return
        }
        try {
            gate.withPermit {
                val bytes = fetch(sourceId, f.index)
                check(bytes.size.toLong() == f.size && sha256(bytes) == f.sha256) { "font ${f.index} is not what its name says" }
                val part = File(kept, ".${f.sha256}.${java.util.UUID.randomUUID()}.part")
                part.writeBytes(bytes)
                check(part.renameTo(fileOf(f))) { "font ${f.index} not kept" }
            }
            done.complete(Unit)
        } catch (t: Throwable) {
            done.completeExceptionally(t)
            throw t
        } finally {
            synchronized(fetching) { fetching.remove(f.sha256) }
        }
    }

    private fun fileOf(f: FontFile) = File(kept, f.sha256)

    /** A font in a file's folder: a second name of the kept one (a copy where that cannot be). */
    private fun link(from: File, to: File) {
        try {
            java.nio.file.Files.createLink(to.toPath(), from.toPath())
        } catch (e: Exception) {
            from.copyTo(to, overwrite = true)
        }
    }

    /** The folders of files opened earlier go, all but the last few (a file playing may need its own again: a subtitle change reads it). */
    private fun forgetOldFolders(keep: File) {
        val all = folders.listFiles()?.filter { it.isDirectory && it != keep }?.sortedByDescending { it.lastModified() } ?: return
        all.drop(FOLDERS_KEPT - 1).forEach { it.deleteRecursively() }
    }

    /** The kept fonts beyond [maxBytes] go, those used longest ago first. */
    private fun trim() {
        val all = kept.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: return
        var total = all.sumOf { it.length() }
        for (f in all.sortedBy { it.lastModified() }) {
            if (total <= maxBytes) break
            total -= f.length()
            f.delete()
        }
    }

    companion object {
        /** About a hundred files' worth of fonts (most hold a megabyte or two). */
        const val MAX_BYTES = 256L * 1024 * 1024
        const val AT_ONCE = 4
        const val FOLDERS_KEPT = 6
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
 * Whether a file opens with its fonts apart: a file on the server (not a download, not a
 * conversion), that is Matroska and carries attachments.
 */
internal fun fontsApartWanted(container: String?, attachments: Int, local: Boolean, transcoded: Boolean): Boolean {
    if (local || transcoded || attachments == 0) return false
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
