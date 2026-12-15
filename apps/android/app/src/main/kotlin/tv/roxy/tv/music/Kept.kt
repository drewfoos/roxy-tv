package tv.roxy.tv.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import tv.roxy.tv.api.MusicTrack
import java.io.File

/*
 * Songs kept on the phone: copies of songs of the library, fetched once and played from
 * the phone from then on, with the server there or not (a drive, a flight). They are the
 * library's own songs as files, not a second library: a kept song is known by the same id,
 * counts its listens the same way (they wait and are sent later: Reports.kt), and goes
 * when its song is gone from the library.
 */

/** Where a kept song's copy stands. */
@Serializable
enum class KeptState { Waiting, Fetching, Kept, Failed }

/**
 * A song that is kept, or is to be. [groups]: why it is kept (by itself: [KEPT_ALONE]; as
 * part of an album or a playlist that is kept: "album:<id>", "playlist:<id>"); it stays
 * for as long as one of them holds. [size]: the file's size as the library said when it
 * was fetched; another size later is another file, and the copy is fetched anew.
 */
@Serializable
data class KeptSong(
    val track: MusicTrack, val groups: Set<String> = emptySet(), val state: KeptState = KeptState.Waiting,
    val size: Long = 0, val bytes: Long = 0, val addedAt: Long = 0, val error: String? = null,
)

/**
 * Brings the song at [url] into the file [to] with the app's own HTTP client (the sign-in
 * goes with it), saying how many bytes are there so far. A copy shorter than the server
 * said it would send is no copy.
 */
suspend fun fetchSong(http: okhttp3.OkHttpClient, url: String, to: File, progress: (Long) -> Unit) = withContext(Dispatchers.IO) {
    http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { resp ->
        if (!resp.isSuccessful) throw java.io.IOException("HTTP " + resp.code)
        val said = resp.body.contentLength()
        var got = 0L
        to.outputStream().use { out ->
            val from = resp.body.byteStream()
            val part = ByteArray(64 * 1024)
            while (true) {
                ensureActive()
                val n = from.read(part)
                if (n < 0) break
                out.write(part, 0, n)
                got += n
                progress(got)
            }
        }
        if (said >= 0 && got != said) throw java.io.IOException("the song came short: $got of $said bytes")
    }
}

/**
 * The song a stream's address asks for: the last parts of its path are
 * music/tracks/<id>/stream. Null for any other address, and for a stream that is asked
 * for converted (a kept copy is the file as it is).
 */
fun songOfStream(pathParts: List<String>, query: String?): String? {
    val n = pathParts.size
    if (n < 4 || pathParts[n - 1] != "stream" || pathParts[n - 3] != "tracks" || pathParts[n - 4] != "music") return null
    return pathParts[n - 2].takeIf { it.isNotEmpty() && query.isNullOrEmpty() }
}

/** A song kept for its own sake. */
const val KEPT_ALONE = "song"

/** What is kept, by song id, in the order it was asked for. */
@Serializable
data class KeptIndex(val songs: Map<String, KeptSong> = emptyMap()) {
    /** The songs whose copy is on the phone, the one asked for last first. */
    val kept: List<KeptSong> get() = songs.values.filter { it.state == KeptState.Kept }.sortedByDescending { it.addedAt }
    val waiting: Int get() = songs.values.count { it.state == KeptState.Waiting || it.state == KeptState.Fetching }
    fun isKept(id: String): Boolean = songs[id]?.state == KeptState.Kept

    /** Whether the group (an album, a playlist) is kept: it was asked for, and has songs here. */
    fun has(group: String): Boolean = songs.values.any { group in it.groups }
}

/**
 * The kept songs: an index (which songs, why, how far) and their files, in one folder.
 * [fetch] brings a song's bytes into a file (the app does it with its own sign-in), saying
 * how far it is; [mayFetch] says whether it may now (Wi-Fi only, when that is set).
 *
 * Songs are fetched one at a time, in the order asked for, into a file beside the final
 * one that takes its place only when it is whole: a copy cut short is never played.
 * Everything here is called on the main thread; fetching itself suspends.
 */
class KeptSongs(
    private val dir: File, private val scope: CoroutineScope,
    private val fetch: suspend (track: MusicTrack, to: File, progress: (Long) -> Unit) -> Unit,
    private val mayFetch: () -> Boolean = { true }, private val now: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val indexFile = File(dir, "index.json")
    private val _index = MutableStateFlow(read())
    val index: StateFlow<KeptIndex> = _index
    private var worker: Job? = null

    private fun read(): KeptIndex {
        val kept = runCatching { json.decodeFromString(KeptIndex.serializer(), indexFile.readText()) }.getOrDefault(KeptIndex())
        // A copy that was being fetched when the app went is fetched again; one whose file is gone is not kept.
        return KeptIndex(kept.songs.mapValues { (id, s) ->
            when {
                s.state == KeptState.Fetching -> s.copy(state = KeptState.Waiting, bytes = 0)
                s.state == KeptState.Kept && !fileOf(id).isFile -> s.copy(state = KeptState.Waiting, bytes = 0)
                else -> s
            }
        })
    }

    /** A song's id as a file's name: letters and digits only, whatever the id is made of. */
    private fun name(id: String) = id.toByteArray().joinToString("") { "%02x".format(it) }
    private fun fileOf(id: String) = File(dir, name(id) + ".song")

    /** The kept copy of the song [id], when it is whole and on the phone. */
    fun file(id: String): File? = if (_index.value.isKept(id)) fileOf(id).takeIf { it.isFile } else null

    private fun set(next: KeptIndex, write: Boolean = true) {
        _index.value = next
        if (write) writeWhole(indexFile, json.encodeToString(KeptIndex.serializer(), next))
    }

    /** Keeps [tracks], because of [group] ([KEPT_ALONE], or the album or playlist they are kept as). Those here already gain the reason; the others are fetched. */
    fun keep(tracks: List<MusicTrack>, group: String = KEPT_ALONE) {
        if (tracks.isEmpty()) return
        val songs = LinkedHashMap(_index.value.songs)
        var at = now()
        for (t in tracks) {
            val had = songs[t.id]
            songs[t.id] = when {
                had == null -> KeptSong(t, setOf(group), addedAt = at++)
                // Another file than the one that was fetched (it was replaced in the library): fetched anew.
                had.state == KeptState.Kept && had.size != t.size && t.size > 0 -> had.copy(track = t, groups = had.groups + group, state = KeptState.Waiting, bytes = 0)
                had.state == KeptState.Failed -> had.copy(track = t, groups = had.groups + group, state = KeptState.Waiting, bytes = 0, error = null)
                else -> had.copy(track = t, groups = had.groups + group)
            }
        }
        set(KeptIndex(songs))
        work()
    }

    /** [group] no longer keeps its songs: one that nothing else keeps goes, with its file. */
    fun drop(group: String) = drop(group) { true }

    /** The song [id] is no longer kept for its own sake. */
    fun dropSong(id: String) = drop(KEPT_ALONE) { it == id }

    private fun drop(group: String, which: (String) -> Boolean) {
        val songs = LinkedHashMap<String, KeptSong>()
        for ((id, s) in _index.value.songs) {
            if (group !in s.groups || !which(id)) { songs[id] = s; continue }
            val left = s.groups - group
            if (left.isEmpty()) gone(id) else songs[id] = s.copy(groups = left)
        }
        set(KeptIndex(songs))
    }

    /**
     * The library's word on the kept songs ([found]: those of them that are still there, by
     * id): one that is gone from the library goes from the phone, and the others are what
     * the library says of them today.
     */
    fun settle(found: Map<String, MusicTrack>) {
        val songs = LinkedHashMap<String, KeptSong>()
        for ((id, s) in _index.value.songs) {
            val t = found[id]
            if (t == null) gone(id) else songs[id] = s.copy(track = t)
        }
        if (songs != _index.value.songs) set(KeptIndex(songs))
    }

    /** Nobody is signed in any more: the copies were that sign-in's. */
    fun clear() {
        worker?.cancel()
        worker = null
        _index.value.songs.keys.forEach(::gone)
        set(KeptIndex())
    }

    private fun gone(id: String) {
        fileOf(id).delete()
        File(fileOf(id).path + ".part").delete()
    }

    /** Fetches what waits, if it may. Called when something was asked for, and when the network or the server is back. */
    fun work() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            while (true) {
                val next = _index.value.songs.values.firstOrNull { it.state == KeptState.Waiting } ?: break
                if (!mayFetch()) break
                val id = next.track.id
                update(id) { it.copy(state = KeptState.Fetching, bytes = 0, error = null) }
                val part = File(fileOf(id).path + ".part")
                try {
                    dir.mkdirs()
                    var said = 0L
                    fetch(next.track, part) { bytes ->
                        // Told often, and from the thread that fetches: shown (not written down) every megabyte, on this scope's thread.
                        if (bytes - said >= 1_000_000) {
                            said = bytes
                            scope.launch { update(id, write = false) { if (it.state == KeptState.Fetching) it.copy(bytes = bytes) else it } }
                        }
                    }
                    // Dropped while it was fetched: its copy is not wanted.
                    if (_index.value.songs[id] == null) { part.delete(); continue }
                    if (!part.renameTo(fileOf(id))) throw java.io.IOException("the copy could not be put in place")
                    update(id) { it.copy(state = KeptState.Kept, size = it.track.size, bytes = fileOf(id).length()) }
                } catch (e: CancellationException) {
                    part.delete()
                    throw e
                } catch (e: Exception) {
                    part.delete()
                    Timber.i("music: a song could not be kept (%s)", e.message)
                    update(id) { it.copy(state = KeptState.Failed, bytes = 0, error = e.message) }
                }
            }
        }
    }

    /** Songs whose fetching failed are tried again (asked for when the server is back). */
    fun retry() {
        val songs = _index.value.songs
        if (songs.values.none { it.state == KeptState.Failed }) return work()
        set(KeptIndex(songs.mapValues { (_, s) -> if (s.state == KeptState.Failed) s.copy(state = KeptState.Waiting, error = null) else s }))
        work()
    }

    private fun update(id: String, write: Boolean = true, change: (KeptSong) -> KeptSong) {
        val songs = _index.value.songs
        val s = songs[id] ?: return
        set(KeptIndex(songs + (id to change(s))), write)
    }
}
