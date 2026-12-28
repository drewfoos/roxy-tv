package tv.roxy.tv.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineDispatcher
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
 * What songs that wait to be fetched wait for: the Wi-Fi ("Wi-Fi only"), somebody to sign
 * in, or a network at all (OA-6: with none, a song kept on a plane failed as "Roxy could not
 * be reached" instead of waiting for one).
 */
enum class KeptWait { Wifi, SignIn, Network }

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
    /** Why it could not be fetched, in a person's words ([keptWhy]); [error] is what went wrong, for the log. */
    val why: String? = null,
    /** What the copy was made of (see [CopyOf]). Null: a copy from before that was written down, known by its size alone. */
    val of: CopyOf? = null,
    /**
     * Found on the phone with no index to say what it is (the index could not be read): a
     * whole copy of the song, of the library's file as it is when it is next asked about
     * (it is not fetched anew for want of the word on which file it was made of).
     */
    val found: Boolean = false,
)

/**
 * What a song's file is, as far as the library says: how big it is, how it is packed, and
 * what was measured of its sound. A copy is a copy of THIS file; when the library's file
 * for the song is another one (it was replaced: another encoding, another master), the
 * copy is fetched anew. The size alone does not say so: two files can be as big as each
 * other, and what was measured of their sound then tells them apart.
 */
@Serializable
data class CopyOf(
    val size: Long = 0, val container: String = "", val codec: String = "", val bitrate: Int? = null, val sampleRate: Int? = null, val bitDepth: Int? = null,
    val durationMs: Long = 0, val loudness: Double? = null, val peak: Double? = null,
    /**
     * The library's own word on which file this is ([MusicTrack.rev]): it changes when the
     * file behind the song is another one or was written anew, and at no other time. Null
     * from a server that does not say it, and for a copy made before one did.
     */
    val rev: String? = null,
) {
    /**
     * Whether [other] is the same file. Where both carry the library's word on that
     * ([rev]), it alone decides: the rest is only what can be seen of a file from outside,
     * and two files can look alike in all of it. Without it, as far as both say; what one
     * of them does not know yet (a sound not measured when the copy was made) does not
     * tell them apart.
     */
    fun same(other: CopyOf): Boolean {
        if (rev != null && other.rev != null) return rev == other.rev
        return size == other.size && container == other.container && codec == other.codec && bitrate == other.bitrate && sampleRate == other.sampleRate &&
            bitDepth == other.bitDepth && durationMs == other.durationMs && (loudness == null || other.loudness == null || loudness == other.loudness) && (peak == null || other.peak == null || peak == other.peak)
    }
}

fun copyOf(t: MusicTrack) = CopyOf(t.size, t.container, t.codec, t.bitrate, t.sampleRate, t.bitDepth, t.durationMs, t.loudness, t.peak, t.rev)

/** Whether the library's file for a kept song ([now]) is another one than its copy was made of. */
fun staleCopy(kept: KeptSong, now: MusicTrack): Boolean = !kept.found && (kept.of?.let { !it.same(copyOf(now)) } ?: (now.size > 0 && kept.size != now.size))

/** A fetch was stopped because fetching is not allowed just now (Wi-Fi only, and the Wi-Fi went): the song waits; it has not failed. */
class NotNow : java.io.IOException("not on this connection")

/** The server would not send the song (its answer, [code]): what was fetched of it is of no use. */
class Refused(val code: Int) : java.io.IOException("HTTP $code")

/** The bytes fetched are not the song's whole copy (cut short, or another file's): they are of no use. */
class NotACopy(message: String) : java.io.IOException(message)

/** The phone has not the room for the song ([need] bytes, with [KEEP_FREE_BYTES] left over): it is not fetched. */
class NoRoom(val need: Long) : java.io.IOException("no room for $need bytes")

/** What is left free on the phone whatever is kept: a song does not fill it to the last byte. */
const val KEEP_FREE_BYTES = 50L * 1024 * 1024

/** Whether [e] says the storage is full (Android's own word for it, ENOSPC). */
fun noSpace(e: Throwable): Boolean = e is NoRoom || generateSequence(e) { it.cause }.any { c -> c.message?.let { "ENOSPC" in it || "No space left" in it } == true }

/**
 * Why a song could not be kept, in a person's words (error audit 2026-12-20, PM-4: the
 * reason was kept as "HTTP 401" or "write failed: ENOSPC …" and never shown).
 */
fun keptWhy(e: Throwable): String = when {
    noSpace(e) -> "No room on this phone."
    e is Refused && e.code == 401 -> "This phone was signed out of Roxy."
    e is Refused && (e.code == 404 || e.code == 410) -> "It is no longer in the library."
    e is Refused && e.code >= 500 -> "Roxy had a problem sending it."
    e is Refused -> "Roxy would not send it."
    e is NotACopy -> "It came incomplete."
    e is java.io.IOException -> "Roxy could not be reached."
    else -> "It could not be fetched."
}

/**
 * What is said in passing when songs could not be kept ([failed], those of one pass of the
 * fetching): one notice for them all, the song named when it is one.
 */
fun keptFailedWords(failed: List<KeptSong>): String {
    val why = failed.lastOrNull()?.why ?: "It could not be fetched."
    // Short: it stands beside "Try again" in a toast of two lines.
    val what = if (failed.size == 1) failed[0].track.title.takeIf { it.isNotBlank() }?.let { "Couldn't keep \"$it\"." } ?: "Couldn't keep a song."
    else "Couldn't keep ${failed.size} songs."
    return "$what $why"
}

/**
 * Where a song kept on the phone is fetched from: its stream, an MP3 with its seek table in
 * front (as the player is sent it: SongStreams), so a seek in the copy is as exact as one
 * in the stream.
 */
fun keptUrl(baseUrl: String, t: MusicTrack): String = if (isMp3(t)) "${streamUrl(baseUrl, t.id)}?seek=frames" else streamUrl(baseUrl, t.id)

/**
 * Brings the song at [url] into the file [to] with the app's own HTTP client (the sign-in
 * goes with it), saying how many bytes are there so far. A copy shorter than the server
 * said it would send is no copy.
 *
 * What [to] holds already (a fetch cut off by the network, the phone, the app's end) is
 * gone on from: the rest is asked for from where it stops, of the same bytes (the
 * server's validator for them, kept beside the file, must still be theirs); another
 * answer starts the file over. A 24-bit song is 70 MB: dropped at 60, it began again from
 * nothing (six-area audit M3).
 */
suspend fun fetchSong(http: okhttp3.OkHttpClient, url: String, to: File, progress: (Long) -> Unit) = coroutineScope {
    val validator = File(to.path + ".etag")
    val had = to.length().takeIf { to.isFile && it > 0 } ?: 0L
    val tag = validator.takeIf { had > 0 && it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
    val ask = okhttp3.Request.Builder().url(url)
    if (tag != null) ask.header("Range", "bytes=$had-").header("If-Range", tag)
    val call = http.newCall(ask.build())
    // Given up (the song was dropped, the app signed out): the call is ended at once. A read
    // that waits on a server that has gone quiet does not look up to see that nobody wants it.
    val watch = launch { try { awaitCancellation() } finally { call.cancel() } }
    try {
        withContext(Dispatchers.IO) {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw Refused(resp.code)
                // The rest of what was begun, or (another file, a validator that no longer holds) the whole from its start.
                val goesOn = resp.code == 206 && tag != null && resp.header("Content-Range")?.startsWith("bytes $had-") == true
                val from0 = if (goesOn) had else 0L
                val said = resp.body.contentLength().let { if (it >= 0) from0 + it else -1L }
                resp.header("ETag")?.let { runCatching { validator.writeText(it) } } ?: validator.delete()
                var got = from0
                java.io.FileOutputStream(to, goesOn).use { out ->
                    val from = resp.body.byteStream()
                    val part = ByteArray(64 * 1024)
                    if (got > 0) progress(got)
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
                validator.delete()
            }
        }
    } catch (e: java.io.IOException) {
        // Ended by us (the read fell over a socket we closed): it was given up, it did not fail. Said as that,
        // or a song kept again a moment after it was dropped would be marked as one that could not be fetched.
        ensureActive()
        throw e
    } finally {
        watch.cancel()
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

/** Said once when what is kept could not be written down (KeptSongs' unwritten). */
const val KEPT_UNWRITTEN = "Couldn't note down the songs kept on this phone. Its storage may be full."

/** Up to this many songs, what is asked is written down on the caller's thread at once; a longer list is written behind it. */
const val NOTE_AT_ONCE = 50

/**
 * What is kept, by song id, in the order it was asked for. [asked]: how many things had
 * been asked of the kept songs when this was the index (see [Asked]).
 */
@Serializable
data class KeptIndex(val songs: Map<String, KeptSong> = emptyMap(), val asked: Long = 0) {
    /** The songs whose copy is on the phone, the one asked for last first. */
    val kept: List<KeptSong> get() = songs.values.filter { it.state == KeptState.Kept }.sortedByDescending { it.addedAt }
    val waiting: Int get() = songs.values.count { it.state == KeptState.Waiting || it.state == KeptState.Fetching }
    fun isKept(id: String): Boolean = songs[id]?.state == KeptState.Kept

    /** Whether the group (an album, a playlist) is kept: it was asked for, and has songs here. */
    fun has(group: String): Boolean = songs.values.any { group in it.groups }
}

/**
 * Something asked of the kept songs: [what] is "keep" ([tracks], because of [group]),
 * "drop" (the [group]'s hold on the song [id], or on all its songs when there is no id) or
 * "clear" (nobody is signed in). [seq]: its place among everything asked. It is written
 * down the moment it is asked, a line of a small file, because the index is written
 * behind the caller: an app that ends between the two would else forget a song that was
 * asked for, fetch again one that was let go, or keep the list of somebody signed out.
 */
@Serializable
data class Asked(
    val seq: Long, val what: String, val group: String = "", val tracks: List<MusicTrack> = emptyList(), val id: String? = null,
    /** Of "cancel": the groups that are no longer followed (their songs that are here stay, kept on their own). */
    val groups: List<String> = emptyList(),
)

/**
 * The kept songs: an index (which songs, why, how far) and their files, in one folder.
 * [fetch] brings a song's bytes into a file (the app does it with its own sign-in), saying
 * how far it is; [mayFetch] says whether it may now (Wi-Fi only, when that is set).
 *
 * Songs are fetched one at a time, in the order asked for, into a file beside the final
 * one that takes its place only when it is whole and as big as the library says the song
 * is: a copy cut short is never played. Everything here is called on the main thread;
 * fetching itself suspends, and the index is written down on [io], never on the caller's
 * thread (with a thousand songs it is most of a megabyte, and it changes twice a song).
 * What is ASKED (keep this, let that go, signed out) is written down at once, on the
 * caller's thread: a line as long as what was asked, not the index (see [Asked]).
 */
class KeptSongs(
    private val dir: File, private val scope: CoroutineScope,
    private val fetch: suspend (track: MusicTrack, to: File, progress: (Long) -> Unit) -> Unit,
    private val mayFetch: () -> Boolean = { true }, private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Songs that wait are fetched from the start: the app made with somebody signed in (what waited when it last went). */
    startNow: Boolean = false,
    /** Told when fetching begins (the app keeps its process up for it: KeptService). */
    private val onWork: () -> Unit = {},
    /**
     * Told, from any thread, when what is kept could not be written down (a full phone, a
     * folder that cannot be written): once, and again only after a writing went through.
     * While it lasts the songs stay as they are here, and what was asked since the last
     * index that was written stays in its list, so a start of the app does not forget them.
     */
    private val unwritten: () -> Unit = {},
    /** What fetching waits for when it may not fetch ([mayFetch] said no). */
    private val waitsFor: () -> KeptWait? = { KeptWait.Wifi },
    /** The room left on the phone where the songs are written (a song is not fetched without room for it: [NoRoom]). */
    private val room: (File) -> Long = { it.usableSpace },
    /**
     * Told at the end of a pass of the fetching, on the main thread, of the songs that could
     * not be kept in it (each with its [KeptSong.why]): once a pass, not once a song.
     */
    private val couldNotKeep: (List<KeptSong>) -> Unit = {},
    /** What travels with a kept song beside its sound: its cover, words and shape (KeptExtras.kt; OM-4). Null: nothing does. */
    val extras: KeptExtras? = null,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val indexFile = File(dir, "index.json")

    /** What was asked since the index was last written down whole, a line each. */
    private val askedFile = File(dir, "index.asked")
    private val _index = MutableStateFlow(read())
    val index: StateFlow<KeptIndex> = _index
    private var worker: Job? = null

    /** Whether songs are being fetched now. */
    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working

    /**
     * What the songs that wait are waiting for, as the fetching last found (null: nothing,
     * they are being fetched or there are none): the page says it in place of "being
     * fetched" (error audit 2026-12-20, PM-5).
     */
    private val _waiting = MutableStateFlow<KeptWait?>(null)
    val waiting: StateFlow<KeptWait?> = _waiting

    /** What fetching would wait for if it were asked now (null: it may fetch). */
    fun waitsNow(): KeptWait? = if (mayFetch()) null else (waitsFor() ?: KeptWait.Wifi)

    /** Workers that were told to stop (signed out) and may still be putting away what they were fetching. The next one starts when they are done. */
    private var ending: List<Job> = emptyList()

    /** The song that is being fetched, and its fetching: a song dropped in the middle is stopped at once, and what was fetched of it is nobody's. */
    private var fetching: Pair<String, Job>? = null

    /** The index as it is to be written down: only the newest matters, so one that was not written yet gives way to the next. */
    private val toWrite = Channel<KeptIndex>(Channel.CONFLATED)

    /** How many things were asked so far. */
    private var asked = _index.value.asked

    /** Up to which asking the list of what was asked goes (0: there is none). */
    private var listed = if (askedFile.isFile) asked else 0L

    /** Up to which asking the index holds, as it was last written down (the writer says). */
    private val written = java.util.concurrent.atomic.AtomicLong(-1)

    /** Whether a writing failed and was told ([unwritten]), with none gone through since. */
    private val toldUnwritten = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The marker of a fetching paused by hand: it stays paused through a start of the app. */
    private val pausedFile = File(dir, "paused")
    private val _paused = MutableStateFlow(pausedFile.isFile)

    /** Whether the fetching was paused by hand (the notification's or the page's Pause; OM-6): what waits, waits until Resume. */
    val paused: StateFlow<Boolean> = _paused

    /** The songs of the batch being fetched: those that waited when it began and those asked for since, until nothing waits (its progress: [batch]). */
    private val batchIds = LinkedHashSet<String>()
    private val _batch = MutableStateFlow(BatchProgress())

    /** How the batch being fetched stands, as a whole (the notification's "37 of 140 songs"). */
    val batch: StateFlow<BatchProgress> = _batch

    /** A look over the kept songs' covers, words and shapes is still to be done: it was not allowed (Wi-Fi only), or the server did not answer in the middle of it. */
    @Volatile private var extrasOwed = false

    init {
        scope.launch(io) {
            for (next in toWrite) {
                // Written, or not: writeWhole says which (it never throws). Taken as written when it was not, the list of
                // what was asked was deleted at the next asking, and a start after that forgot every song kept since the
                // last index that was written (error audit 2026-12-20, EC-2).
                val ok = runCatching { writeWhole(indexFile, json.encodeToString(KeptIndex.serializer(), next)) }.getOrElse { Timber.w(it, "music: the kept songs' index could not be made"); false }
                if (ok) { written.set(next.asked); toldUnwritten.set(false) } else notWritten("the kept songs' index")
            }
        }
        if (extras != null) scope.launch(io) { runCatching { extras.readCovers() } }
        // What the list held is in the index now (read did it again): written down whole, so the list can begin anew.
        if (listed > 0) toWrite.trySend(_index.value)
        // What was waiting when the app last went (a long album kept, then the app closed or ended by the phone) goes on
        // now: it waited before for the next song kept or the server to come back (six-area audit M3).
        if (startNow) work()
        counted()
    }

    /** Something of the kept songs could not be written down: logged, and told once ([unwritten]). */
    private fun notWritten(what: String) {
        Timber.w("music: %s could not be written down; what is kept stays as it is", what)
        if (toldUnwritten.compareAndSet(false, true)) unwritten()
    }

    /**
     * The index as it was written down. One that is there and cannot be read (another
     * build's, damaged) is kept aside as it is (index.json.bad), and the songs whose copies
     * are on the phone are found again from their files ([read]): it was taken for "nothing
     * kept", and the copies stayed on the phone with nothing to list or play them.
     */
    private fun readIndex(): KeptIndex {
        if (!indexFile.isFile) return KeptIndex()
        return runCatching { json.decodeFromString(KeptIndex.serializer(), indexFile.readText()) }.getOrElse { e ->
            Timber.w(e, "music: the kept songs' index could not be read; it is kept aside and the songs are found from their files")
            val aside = File(dir, "index.json.bad")
            aside.delete()
            if (!indexFile.renameTo(aside)) runCatching { indexFile.copyTo(aside, overwrite = true) }
            KeptIndex()
        }
    }

    /** The whole copies in the folder, as songs found with no index ([KeptSong.found]), each by its file's name. */
    private fun songsOnThePhone(): Map<String, KeptSong> {
        val songs = LinkedHashMap<String, KeptSong>()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".song") }.orEmpty().sortedBy { it.lastModified() }
        for (f in files) {
            val id = idOf(f.name.removeSuffix(".song")) ?: continue
            songs[id] = KeptSong(MusicTrack(id = id), setOf(KEPT_ALONE), KeptState.Kept, size = 0, bytes = f.length(), addedAt = f.lastModified(), found = true)
        }
        return songs
    }

    /** A song's id from its file's name ([name]): null for a name that is not one. */
    private fun idOf(name: String): String? {
        if (name.isEmpty() || name.length % 2 != 0 || name.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        return String(ByteArray(name.length / 2) { name.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
    }

    private fun read(): KeptIndex {
        var kept = readIndex()
        // What was asked after the index was last written down (the app went before the writer had its turn) is done
        // again here, in the order it was asked. A line cut short by the app's end is no line.
        // (In the order asked, which is not always the order written: a long line is written behind a short one.)
        val lines = runCatching { askedFile.readLines() }.getOrDefault(emptyList()).mapNotNull { runCatching { json.decodeFromString(Asked.serializer(), it) }.getOrNull() }.sortedBy { it.seq }
        for (a in lines) {
            // The index holds it already: done twice, a song let go and kept again would lose the copy made since.
            if (a.seq <= kept.asked) continue
            kept = KeptIndex(done(kept.songs, a), a.seq)
        }
        // A whole copy on the phone that neither the index nor the list of what was asked names: kept when neither
        // could be written down (a full phone), so it is a song that was kept. Found, it stays kept.
        val listed = kept.songs.keys
        val strays = songsOnThePhone().filterKeys { it !in listed }
        if (strays.isNotEmpty()) kept = KeptIndex(kept.songs + strays, kept.asked)
        // A copy that was being fetched when the app went is fetched again; one whose file is gone is not kept.
        return KeptIndex(kept.songs.mapValues { (id, s) ->
            when {
                // A whole copy whose last word was not written down before the app went (the index is written behind
                // the fetching): the file under a song's final name is there only when it was whole and of the song's size.
                s.state != KeptState.Kept && s.track.size > 0 && fileOf(id).isFile && fileOf(id).length() >= s.track.size ->
                    s.copy(state = KeptState.Kept, size = s.track.size, of = copyOf(s.track), bytes = fileOf(id).length(), error = null)
                // (What it had fetched is gone on from: KeptSongs.work.)
                s.state == KeptState.Fetching -> s.copy(state = KeptState.Waiting, bytes = partOf(id).length())
                // Gone, or no longer as long as the copy that was made (cut short by something outside the app): not a copy.
                s.state == KeptState.Kept && !wholeOnDisk(id, s) -> { fileOf(id).delete(); s.copy(state = KeptState.Waiting, bytes = 0) }
                else -> s
            }
        }, kept.asked)
    }

    /** Whether the kept copy of [s] is on the phone and as long as it was when it was made. */
    private fun wholeOnDisk(id: String, s: KeptSong): Boolean = fileOf(id).let { it.isFile && (s.bytes <= 0 || it.length() == s.bytes) }

    /** A song's id as a file's name: letters and digits only, whatever the id is made of. */
    private fun name(id: String) = id.toByteArray().joinToString("") { "%02x".format(it) }
    private fun fileOf(id: String) = File(dir, name(id) + ".song")

    /** What has been fetched of the song [id] so far; and the server's validator for those bytes beside it (fetchSong). */
    private fun partOf(id: String) = File(fileOf(id).path + ".part")
    private fun dropPart(id: String) {
        partOf(id).delete()
        File(partOf(id).path + ".etag").delete()
    }

    /** The kept copy of the song [id], when it is whole and on the phone. */
    fun file(id: String): File? = if (_index.value.isKept(id)) fileOf(id).takeIf { it.isFile } else null

    private fun set(songs: Map<String, KeptSong>, write: Boolean = true) {
        val before = _index.value.songs.size
        val next = KeptIndex(songs, asked)
        _index.value = next
        counted()
        if (write) toWrite.trySend(next)
        // Songs went: the covers no kept song shows any more go too (a song's words and shape went with it: gone).
        if (extras != null && songs.size < before) {
            val shown = songs.values.mapNotNullTo(HashSet()) { it.track.art }
            scope.launch(io) { runCatching { extras.sweep(shown) } }
        }
    }

    /**
     * Writes down what is being asked, before it is done: one line, on the caller's thread.
     * The list begins anew whenever the index, as written down, holds everything in it.
     */
    private fun note(what: String, group: String = "", tracks: List<MusicTrack> = emptyList(), id: String? = null, groups: List<String> = emptyList()) {
        val a = Asked(++asked, what, group, tracks, id, groups)
        // The list begins anew when the index, as written down, holds everything in it.
        if (written.get() >= listed) runCatching { askedFile.delete() }
        listed = a.seq
        // A line stands on a line of its own whatever is before it: one the app's end cut short does not take the
        // next one with it.
        val write = {
            runCatching { dir.mkdirs(); askedFile.appendText("\n" + json.encodeToString(Asked.serializer(), a) + "\n") }
                .onFailure { Timber.w(it, "music: what was asked of the kept songs could not be written down"); notWritten("what was asked of the kept songs") }
            Unit
        }
        // A long list of songs (a large playlist kept) is a long line, and is written behind the caller as the index
        // is: the moment between the asking and the writing is there again for it, and the caller's thread is not
        // held for a third of a megabyte. Anything else is short and is written here, at once.
        if (tracks.size > NOTE_AT_ONCE) scope.launch(io) { write() } else write()
    }

    /** [songs] with [a] done to them: what a call does, and what reading does again for a call the index did not get to hold. */
    private fun done(songs: Map<String, KeptSong>, a: Asked): Map<String, KeptSong> = when (a.what) {
        "keep" -> withKept(songs, a.tracks, a.group)
        "drop" -> withDropped(songs, a.group, a.id)
        "follow" -> withFollowed(songs, a.tracks, a.group) ?: songs
        "cancel" -> withCancelled(songs, a.groups.toSet())
        "clear" -> { songs.keys.forEach(::gone); emptyMap() }
        else -> songs
    }

    /** Keeps [tracks], because of [group] ([KEPT_ALONE], or the album or playlist they are kept as). Those here already gain the reason; the others are fetched. */
    fun keep(tracks: List<MusicTrack>, group: String = KEPT_ALONE) {
        if (tracks.isEmpty()) return
        note("keep", group, tracks)
        set(withKept(_index.value.songs, tracks, group))
        work()
    }

    private fun withKept(before: Map<String, KeptSong>, tracks: List<MusicTrack>, group: String): Map<String, KeptSong> {
        val songs = LinkedHashMap(before)
        var at = now()
        for (t in tracks) {
            val had = songs[t.id]
            songs[t.id] = when {
                had == null -> KeptSong(t, setOf(group), addedAt = at++)
                // Another file than the one that was fetched (it was replaced in the library): fetched anew.
                had.state == KeptState.Kept && staleCopy(had, t) -> { fileOf(t.id).delete(); had.copy(track = t, groups = had.groups + group, state = KeptState.Waiting, bytes = 0) }
                had.state == KeptState.Failed -> had.copy(track = t, groups = had.groups + group, state = KeptState.Waiting, bytes = 0, error = null, why = null)
                // Found on the phone with no index: the copy is the library's file as it is now (see KeptSong.found).
                had.found -> had.copy(track = t, groups = had.groups + group, size = t.size, of = copyOf(t), found = false)
                else -> had.copy(track = t, groups = had.groups + group)
            }
        }
        return songs
    }

    /** [group] no longer keeps its songs: one that nothing else keeps goes, with its file. */
    fun drop(group: String) {
        note("drop", group)
        set(withDropped(_index.value.songs, group, null))
    }

    /** The song [id] is no longer kept for its own sake. */
    fun dropSong(id: String) {
        note("drop", KEPT_ALONE, id = id)
        set(withDropped(_index.value.songs, KEPT_ALONE, id))
    }

    /** [group] no longer keeps the song [id] (a song unliked while the liked songs are kept): it goes, unless something else keeps it. */
    fun dropFrom(group: String, id: String) {
        if (group !in _index.value.songs[id]?.groups.orEmpty()) return
        note("drop", group, id = id)
        set(withDropped(_index.value.songs, group, id))
    }

    /**
     * [group] keeps [tracks] and only them from now on: a kept playlist, album or the liked
     * songs as the library has them now (KeptGroups). Songs new to it are fetched; those it
     * no longer has are let go by it, and go unless something else keeps them. Nothing is
     * asked, written or fetched when it keeps those songs already.
     */
    fun follow(group: String, tracks: List<MusicTrack>) {
        // Asked (written down) before anything goes, as a drop is.
        if (!changes(_index.value.songs, tracks, group)) return
        note("follow", group, tracks)
        set(withFollowed(_index.value.songs, tracks, group) ?: return)
        work()
    }

    /** Whether [group] keeping [tracks] and only them is a change: a song new to it, or one it keeps and no longer has. */
    private fun changes(before: Map<String, KeptSong>, tracks: List<MusicTrack>, group: String): Boolean {
        val ids = tracks.mapTo(HashSet()) { it.id }
        return tracks.any { group !in before[it.id]?.groups.orEmpty() } || before.any { (id, s) -> group in s.groups && id !in ids }
    }

    /** [before] with [group] keeping [tracks] and only them; null when it keeps exactly those already. */
    private fun withFollowed(before: Map<String, KeptSong>, tracks: List<MusicTrack>, group: String): Map<String, KeptSong>? {
        if (!changes(before, tracks, group)) return null
        val wanted = tracks.distinctBy { it.id }
        val ids = wanted.mapTo(HashSet()) { it.id }
        val added = wanted.filter { group !in before[it.id]?.groups.orEmpty() }
        val songs = LinkedHashMap<String, KeptSong>()
        for ((id, s) in before) {
            if (group !in s.groups || id in ids) { songs[id] = s; continue }
            val left = s.groups - group
            if (left.isEmpty()) gone(id) else songs[id] = s.copy(groups = left)
        }
        return withKept(songs, added, group)
    }

    private fun withDropped(before: Map<String, KeptSong>, group: String, only: String?): Map<String, KeptSong> {
        val songs = LinkedHashMap<String, KeptSong>()
        for ((id, s) in before) {
            if (group !in s.groups || (only != null && id != only)) { songs[id] = s; continue }
            val left = s.groups - group
            if (left.isEmpty()) gone(id) else songs[id] = s.copy(groups = left)
        }
        return songs
    }

    /**
     * The library's word on the kept songs ([found]: those of them that are still there, by
     * id): one that is gone from the library goes from the phone, and the others are what
     * the library says of them today.
     */
    fun settle(found: Map<String, MusicTrack>) {
        val songs = LinkedHashMap<String, KeptSong>()
        var again = false
        for ((id, s) in _index.value.songs) {
            val t = found[id]
            when {
                t == null -> gone(id)
                // Found on the phone with no index: the copy is the library's file as it is now (see KeptSong.found).
                s.found -> songs[id] = s.copy(track = t, size = t.size, of = copyOf(t), found = false)
                // The library has another file for the song than the one its copy was made of: the copy is fetched anew
                // (as keeping it again would do; it was only brought up to date, and went on playing the old file).
                s.state == KeptState.Kept && staleCopy(s, t) -> { fileOf(id).delete(); songs[id] = s.copy(track = t, state = KeptState.Waiting, bytes = 0); again = true }
                // Being fetched, and the library has another file for it than the one that was asked for: what is coming
                // in is a copy of a file that is no more. It stops here and is fetched from its start, as the file that is.
                s.state == KeptState.Fetching && !copyOf(s.track).same(copyOf(t)) -> { stopFetching(id); songs[id] = s.copy(track = t, state = KeptState.Waiting, bytes = 0); again = true }
                // A copy made before the library said which file it is a copy of: it is the file the library has (or it
                // would have been fetched anew just above), so the library's word on that file is the copy's too.
                s.state == KeptState.Kept && s.of != null && s.of.rev == null && t.rev != null -> songs[id] = s.copy(track = t, of = s.of.copy(rev = t.rev))
                else -> songs[id] = s.copy(track = t)
            }
        }
        if (songs != _index.value.songs) set(songs)
        if (again) work()
    }

    /** Every kept song goes, with its file. (A log out does not: the songs stay through it, D1.) */
    fun clear() {
        note("clear")
        // The worker is told to stop, and may be a moment about it (a read in the middle of its megabyte, its half
        // a file to put away). It is remembered until it is done: see work.
        worker?.let { it.cancel(); ending = ending.filter { old -> !old.isCompleted } + it }
        worker = null
        _index.value.songs.keys.forEach(::gone)
        set(emptyMap())
    }

    private fun stopFetching(id: String) {
        fetching?.takeIf { it.first == id }?.second?.cancel()
    }

    private fun gone(id: String) {
        // Being fetched just now: the fetching stops here, so nothing of it can land on a song of the same id kept again a moment later.
        stopFetching(id)
        fileOf(id).delete()
        dropPart(id)
        extras?.gone(id)
    }

    /** The fetching stops where it is, and goes on from there at [resume] (a song half fetched keeps what came). */
    fun pause() {
        if (_paused.value) return
        _paused.value = true
        runCatching { dir.mkdirs(); pausedFile.writeText("") }
        worker?.let { it.cancel(); ending = ending.filter { old -> !old.isCompleted } + it }
        worker = null
        // What was coming in waits again (from where it stopped).
        val songs = _index.value.songs
        if (songs.values.any { it.state == KeptState.Fetching }) set(songs.mapValues { (id, s) -> if (s.state == KeptState.Fetching) s.copy(state = KeptState.Waiting, bytes = partOf(id).length()) else s })
        _working.value = false
        counted()
    }

    /** The fetching paused by hand goes on. */
    fun resume() {
        if (!_paused.value) return
        _paused.value = false
        pausedFile.delete()
        work()
    }

    /**
     * What has not come yet is let go: the songs that wait or are coming in go, and [groups]
     * (those they came with, which the caller no longer follows) no longer keep the songs of
     * theirs that are here, which stay, kept on their own (OM-6's Cancel). Written down first.
     */
    fun cancelComing(groups: Set<String>) {
        if (_index.value.songs.values.none { it.state == KeptState.Waiting || it.state == KeptState.Fetching }) return
        note("cancel", groups = groups.toList())
        set(withCancelled(_index.value.songs, groups))
        batchIds.clear()
        counted()
        if (_paused.value) { _paused.value = false; pausedFile.delete() }
    }

    private fun withCancelled(before: Map<String, KeptSong>, groups: Set<String>): Map<String, KeptSong> {
        val songs = LinkedHashMap<String, KeptSong>()
        for ((id, s) in before) {
            when {
                s.state == KeptState.Waiting || s.state == KeptState.Fetching -> gone(id)
                s.groups.any { it in groups } -> songs[id] = s.copy(groups = (s.groups - groups) + KEPT_ALONE)
                else -> songs[id] = s
            }
        }
        return songs
    }

    /** The batch's progress, worked out again from the index (and the batch begun anew when nothing is coming). */
    private fun counted() {
        val songs = _index.value.songs
        songs.values.filter { it.state == KeptState.Waiting || it.state == KeptState.Fetching }.forEach { batchIds += it.track.id }
        batchIds.retainAll(songs.keys)
        _batch.value = batchProgress(songs, batchIds)
        if (_batch.value.left == 0 && !_paused.value) batchIds.clear()
    }

    /** Fetches what waits, if it may. Called at the app's start, when something was asked for, and when the network or the server is back. */
    fun work() {
        if (worker?.isActive == true) return
        if (_paused.value) return
        if (_index.value.songs.values.none { it.state == KeptState.Waiting }) return
        // (Not "is active": a job that was told to stop is not active any more, and is not done either.)
        val before = ending.filter { !it.isCompleted }
        ending = before
        val job = scope.launch {
            // A worker told to stop (signed out, and signed in again at once) may not be done putting away what it
            // was fetching, and it puts away a file of the very name this one would write: this one begins when it is done.
            before.joinAll()
            /** The songs that could not be kept in this pass: said once, when it is over. */
            val failedHere = ArrayList<String>()
            while (true) {
                ensureActive()
                val next = _index.value.songs.values.firstOrNull { it.state == KeptState.Waiting } ?: break
                if (!mayFetch()) { _waiting.value = waitsFor() ?: KeptWait.Wifi; break }
                _waiting.value = null
                val id = next.track.id
                val part = partOf(id)
                update(id) { it.copy(state = KeptState.Fetching, bytes = part.length(), error = null, why = null) }
                try {
                    dir.mkdirs()
                    // Room for what is still to come of it, and some left over: else it is not begun (PM-4). A file that
                    // could not be written whole would be a full phone's half a song.
                    val need = (next.track.size - part.length()).coerceAtLeast(0) + KEEP_FREE_BYTES
                    if (dir.isDirectory && room(dir) < need) throw NoRoom(need)
                    var said = 0L
                    // The fetching is a job of its own under this one, so that it alone can be stopped (its song dropped) and its failing is only its own.
                    supervisorScope {
                        val one = async {
                            fetch(next.track, part) { bytes ->
                                // Told often, and from the thread that fetches: looked at every megabyte.
                                if (bytes - said >= 1_000_000) {
                                    said = bytes
                                    // No longer allowed (Wi-Fi only was turned on, the Wi-Fi went and the phone found another way): it stops here.
                                    if (!mayFetch()) throw NotNow()
                                    scope.launch { update(id, write = false) { if (it.state == KeptState.Fetching) it.copy(bytes = bytes) else it } }
                                }
                            }
                        }
                        fetching = id to one
                        try { one.await() } finally { fetching = null }
                    }
                    // Dropped while it was fetched: its copy is not wanted.
                    val wanted = _index.value.songs[id]
                    if (wanted == null) { dropPart(id); continue }
                    // The library's word came while the copy was made, and it has another file for the song than the one
                    // that was asked for: this is no copy of the song as it is. From its start, as the file that is.
                    if (!copyOf(wanted.track).same(copyOf(next.track))) { dropPart(id); update(id) { it.copy(state = KeptState.Waiting, bytes = 0) }; continue }
                    // At least as big as the library says the song is, or it is no copy of it (a stream that ended early with no
                    // length said looks whole otherwise). (Larger: an MP3 comes with its seek table in front, keptUrl.)
                    if (next.track.size > 0 && part.length() < next.track.size) throw NotACopy("the copy is " + part.length() + " bytes and the song is " + next.track.size)
                    if (!part.renameTo(fileOf(id))) throw NotACopy("the copy could not be put in place")
                    dropPart(id)
                    update(id) { it.copy(state = KeptState.Kept, size = next.track.size, of = copyOf(next.track), bytes = fileOf(id).length()) }
                    // Its cover, words and shape come with it (OM-4): a nicety, whose failure leaves the song kept (and is made up for later).
                    // (A song fetched anew because its file is another one: its old words and shape were that file's.)
                    extras?.gone(id)
                    if (extras?.keep(next.track) == false) extrasOwed = true
                } catch (e: CancellationException) {
                    // Given up for the song (dropped, or its file replaced in the library): what was fetched of it is nobody's.
                    val wanted = _index.value.songs[id]
                    if (wanted == null || !copyOf(wanted.track).same(copyOf(next.track))) dropPart(id)
                    // The whole of the fetching was given up (signed out): it ends. Only this song's was (it was dropped): on to the next.
                    if (!isActive) throw e
                } catch (e: NotNow) {
                    // Gone on from where it stopped, when it may be fetched again.
                    update(id) { it.copy(state = KeptState.Waiting, bytes = part.length()) }
                    _waiting.value = waitsFor() ?: KeptWait.Wifi
                    break
                } catch (e: Exception) {
                    Timber.i("music: a song could not be kept (%s)", e.message)
                    // Cut off on its way (the network, the server gone quiet): kept, to be gone on from at the next try.
                    // Refused, or no copy of the song: of no use. And with no room, what there is of it goes, to give some back.
                    val cutOff = e is java.io.IOException && e !is Refused && e !is NotACopy && !noSpace(e)
                    if (!cutOff) dropPart(id)
                    update(id) { it.copy(state = KeptState.Failed, bytes = if (cutOff) part.length() else 0, error = e.message, why = keptWhy(e)) }
                    failedHere += id
                }
            }
            if (_index.value.songs.values.none { it.state == KeptState.Waiting }) _waiting.value = null
            // Over: what could not be kept in it is said, once (PM-4: it failed out of sight, said only by the log).
            val failed = failedHere.distinct().mapNotNull { _index.value.songs[it] }.filter { it.state == KeptState.Failed }
            if (failed.isNotEmpty()) couldNotKeep(failed)
        }
        worker = job
        // (Over as it was begun: nothing may be fetched now, and no service is wanted for that.)
        if (job.isCompleted) return
        _working.value = true
        onWork()
        job.invokeOnCompletion { if (worker === job || worker?.isActive != true) _working.value = false }
    }

    private var filling: Job? = null

    /**
     * The kept songs' covers, words and shapes that are not on the phone yet are fetched
     * (songs kept before they travelled with the song, or whose things could not be fetched
     * then): at the start and when the server is back, if fetching is allowed now.
     */
    fun fillExtras() {
        val e = extras ?: return
        if (filling?.isActive == true) return
        if (!mayFetch()) { extrasOwed = true; return }
        filling = scope.launch { extrasOwed = !e.fill(_index.value.kept.map { it.track }) }
    }

    /**
     * The network changed: what [fillExtras] could not do before is done now. (An app opened
     * away from home, with "Wi-Fi only" on, never fetched the covers it lacked: the songs that
     * waited went on when the Wi-Fi came, and their pictures were asked about at a start only.)
     */
    fun fillExtrasOwed() {
        if (extrasOwed) fillExtras()
    }

    /**
     * The song [id]'s heart is [on] now, as the server has it (saved here): its kept entry
     * says so too, so the pages made of what is kept show it after the app starts again with
     * the server away (OA-3: a heart given after the song was kept showed empty there).
     */
    fun hearted(id: String, on: Boolean) {
        if (_index.value.songs[id]?.track?.favorite ?: return == on) return
        update(id) { it.copy(track = it.track.copy(favorite = on)) }
    }

    /** Songs whose fetching failed are tried again (asked for when the server is back, or by "Try again"). */
    fun retry() {
        val songs = _index.value.songs
        if (songs.values.none { it.state == KeptState.Failed }) return work()
        set(songs.mapValues { (_, s) -> if (s.state == KeptState.Failed) s.copy(state = KeptState.Waiting, error = null, why = null) else s })
        work()
    }

    /** The song [id], which could not be kept, is tried again ("Try again" on its row, "Try keeping again" in its menu). */
    fun retry(id: String) {
        if (_index.value.songs[id]?.state != KeptState.Failed) return work()
        update(id) { it.copy(state = KeptState.Waiting, error = null, why = null) }
        work()
    }

    private fun update(id: String, write: Boolean = true, change: (KeptSong) -> KeptSong) {
        val songs = _index.value.songs
        val s = songs[id] ?: return
        set(songs + (id to change(s)), write)
    }
}

/**
 * A batch of songs being kept, as a whole (OM-6: the notification showed one song's bar,
 * "Saltwater · 4 more", and nothing could pause or stop it): how many of its songs are here
 * and how many it has, and their bytes.
 */
data class BatchProgress(val here: Int = 0, val songs: Int = 0, val hereBytes: Long = 0, val bytes: Long = 0) {
    val left: Int get() = songs - here
}

/** How the batch of [ids] stands among [songs]: a song kept counts whole, one coming in counts what came of it. */
fun batchProgress(songs: Map<String, KeptSong>, ids: Set<String>): BatchProgress {
    var p = BatchProgress()
    for (id in ids) {
        val s = songs[id] ?: continue
        val size = maxOf(s.track.size, 0)
        p = when (s.state) {
            KeptState.Kept -> p.copy(here = p.here + 1, songs = p.songs + 1, hereBytes = p.hereBytes + maxOf(size, s.bytes), bytes = p.bytes + maxOf(size, s.bytes))
            KeptState.Waiting, KeptState.Fetching -> p.copy(songs = p.songs + 1, hereBytes = p.hereBytes + s.bytes.coerceIn(0, size.coerceAtLeast(s.bytes)), bytes = p.bytes + size)
            // (One that could not be kept is not counted as coming: it is said apart.)
            KeptState.Failed -> p
        }
    }
    return p
}

/** What Cancel of a batch asks with: what goes and what stays. */
fun cancelWords(batch: BatchProgress): String {
    val left = batch.left
    val goes = if (left == 1) "1 song not on the phone yet is let go" else "$left songs not on the phone yet are let go"
    val stays = when (batch.here) {
        0 -> ""
        1 -> " The 1 song here stays."
        else -> " The ${batch.here} songs here stay."
    }
    return "$goes, and the albums and playlists they came with are no longer kept up to date.$stays"
}
