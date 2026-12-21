package tv.roxy.tv.music

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import timber.log.Timber
import tv.roxy.tv.api.ApiException
import java.io.File

/*
 * Hearts and songs added to a playlist while the server cannot be reached (offline audit
 * 2026-12-20, OA-3). They were refused there, with words that blamed the server ("That could
 * not be read from the server"), and a heart pressed on a plane went back. Plexamp keeps "an
 * offline rating" until it is sent, Symfonium keeps favourites in its sync queue. Here they
 * are written down on the phone, shown as made, and sent, in the order made, the moment the
 * server answers again (with the listens). An addition to a playlist is replayed as an
 * addition: two of them never undo each other. A heart is the last word of the phone's on
 * that thing: the later one replaces the earlier.
 */

/**
 * One thing made away: a heart ([kind] "heart": [what] "track", "album" or "artist", [id],
 * given or taken back: [on]) or songs added to a playlist ([kind] "add": the playlist [id]
 * and its [name], the songs [tracks]). [profile] and [login]: whose it is; it is sent only
 * while they are the ones signed in (the server takes a heart as the profile's that sends it).
 */
@Serializable
data class Mark(
    val kind: String, val what: String = "", val id: String = "", val on: Boolean = false,
    val name: String = "", val tracks: List<String> = emptyList(),
    val at: Long = 0, val profile: String? = null, val login: String? = null,
) {
    companion object {
        const val HEART = "heart"
        const val ADD = "add"
    }
}

/** At most this many things made away wait, a profile: the oldest go past it. */
const val MARKS_A_PROFILE = 2_000

/**
 * The things made away that wait for the server, in the order made, written down at once
 * (one small file, written whole on a thread of its own, as the listens are).
 */
class MarksLog(
    private val file: File,
    private val disk: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "music-marks-disk").apply { isDaemon = true } },
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private var held: MutableList<Mark>? = null

    private fun list(): MutableList<Mark> = held ?: runCatching { json.decodeFromString(ListSerializer(Mark.serializer()), file.readText()).toMutableList() }.getOrElse { mutableListOf() }.also { held = it }

    @Synchronized fun all(): List<Mark> = list().toList()

    /** [mark] waits for the server. A heart replaces an earlier one of the phone's on the same thing (the later word is the one that counts). */
    @Synchronized fun add(mark: Mark) {
        val l = list()
        if (mark.kind == Mark.HEART) l.removeAll { it.kind == Mark.HEART && it.what == mark.what && it.id == mark.id && it.profile == mark.profile }
        l += mark
        val theirs = l.filter { it.profile == mark.profile }
        if (theirs.size > MARKS_A_PROFILE) l.removeAll(theirs.take(theirs.size - MARKS_A_PROFILE).toSet())
        write(l)
    }

    /** [mark] reached the server, or will never: it waits no more. */
    @Synchronized fun remove(mark: Mark) {
        val l = list()
        if (l.remove(mark)) write(l)
    }

    /** A heart the server took (pressed with it there): one made away before on the same thing waits no more (it would undo it). */
    @Synchronized fun settled(what: String, id: String, profile: String?) {
        val l = list()
        if (l.removeAll { it.kind == Mark.HEART && it.what == what && it.id == id && it.profile == profile }) write(l)
    }

    /** The hearts of [profile] that wait, as what each thing now is on the phone ("track:<id>" to given or not). */
    @Synchronized fun hearts(profile: String?): Map<String, Boolean> = list().filter { it.kind == Mark.HEART && it.profile == profile }.associate { it.what + ":" + it.id to it.on }

    private fun write(l: List<Mark>) {
        val text = json.encodeToString(ListSerializer(Mark.serializer()), l)
        disk.execute { if (!writeWhole(file, text)) Timber.w("music: what was made away could not be written down") }
    }
}

/** What a sending of the things made away came to: how many hearts and playlist changes reached the server, and those it refused. */
data class MarksSent(val hearts: Int = 0, val adds: Int = 0, val refused: List<Pair<Mark, ApiException>> = emptyList()) {
    val any: Boolean get() = hearts + adds > 0
}

/**
 * Sends the things made away that are [mine] (the signed-in login's and profile's), the
 * oldest first: each that the server takes, or refuses, waits no more; a failure to reach
 * it ends the sending, and the rest wait for the next time.
 */
suspend fun sendMarks(log: MarksLog, mine: (Mark) -> Boolean, heart: suspend (Mark) -> Unit, add: suspend (Mark) -> Unit): MarksSent {
    var sent = MarksSent()
    for (m in log.all().filter(mine)) {
        try {
            if (m.kind == Mark.HEART) heart(m) else add(m)
            log.remove(m)
            sent = if (m.kind == Mark.HEART) sent.copy(hearts = sent.hearts + 1) else sent.copy(adds = sent.adds + 1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            // Refused (a playlist deleted elsewhere, signed out): it will not be taken later either.
            Timber.i("music: something made away was refused (%d)", e.code)
            log.remove(m)
            sent = sent.copy(refused = sent.refused + (m to e))
        } catch (e: Exception) {
            Timber.i("music: what was made away waits (%s)", e.message)
            break
        }
    }
    return sent
}

/** Whether [e] is the server not answering (as against its answer, a refusal): what is made away is kept for later then. */
fun noAnswer(e: Throwable): Boolean = e is java.io.IOException && e !is ApiException

/**
 * When something made away goes to the server, in words that blame nobody (OA-3, OA-6):
 * with no network, when the phone is connected again; with one, when Roxy can be reached.
 */
fun whenSent(hasNetwork: Boolean, /** What the device is called: "phone", or "TV" (the hearts are the TV's too). */ place: String = "phone"): String =
    if (hasNetwork) "It goes to Roxy when Roxy can be reached." else "It goes to Roxy when the $place is connected again."

/** What is said of a heart kept for later: "Liked on this phone. It goes to Roxy when the phone is connected again." */
fun heartKeptWords(kind: String, on: Boolean, hasNetwork: Boolean, place: String = "phone"): String {
    val done = if (on) "liked" else "unliked"
    val said = when (kind) { "album" -> "Album $done"; "artist" -> "Artist $done"; else -> done.replaceFirstChar { it.uppercase() } }
    return "$said on this $place. " + whenSent(hasNetwork, place)
}

/** What is said of songs added to a playlist for later. */
fun addKeptWords(songs: Int, playlist: String, hasNetwork: Boolean, place: String = "phone"): String =
    "Added " + (if (songs == 1) "1 song" else "$songs songs") + " to " + playlist + " on this $place. " + whenSent(hasNetwork, place)

/** What is said once the things made away reached the server: "2 hearts and 1 playlist change sent to Roxy". Null: none did. */
fun marksSentWords(sent: MarksSent): String? {
    if (!sent.any) return null
    val parts = listOfNotNull(
        sent.hearts.takeIf { it > 0 }?.let { if (it == 1) "1 heart" else "$it hearts" },
        sent.adds.takeIf { it > 0 }?.let { if (it == 1) "1 playlist change" else "$it playlist changes" },
    )
    return parts.joinToString(" and ") + " made away sent to Roxy"
}

/**
 * What the music side keeps for later while the server cannot be reached, as the app has
 * it: the log, whose it is, and the words. [playlists]: the profile's playlists known on the
 * phone (those kept on it), to add songs to while the server is away.
 */
class Later(
    val log: MarksLog,
    private val profile: () -> String?, private val login: () -> String?,
    private val hasNetwork: () -> Boolean,
    val playlists: () -> List<tv.roxy.tv.api.MusicPlaylist> = { emptyList() },
    private val now: () -> Long = System::currentTimeMillis,
    /** What the device is called in the words: "phone", or "TV" (a heart pressed on the TV is kept for later too). */
    private val place: String = "phone",
) {
    /** A heart pressed with no answer from the server: kept for later. */
    fun heart(what: String, id: String, on: Boolean) = log.add(Mark(Mark.HEART, what, id, on, at = now(), profile = profile(), login = login()))

    /** Songs added to a playlist with no answer from the server: kept for later. */
    fun add(playlistId: String, name: String, tracks: List<String>) = log.add(Mark(Mark.ADD, id = playlistId, name = name, tracks = tracks, at = now(), profile = profile(), login = login()))

    /** A heart the server took: an earlier one made away on the same thing waits no more. */
    fun settled(what: String, id: String) = log.settled(what, id, profile())

    /** Whether [m] is the signed-in login's and profile's to send now. */
    fun mine(m: Mark): Boolean = login() != null && m.profile == profile() && (m.login == null || m.login == login())

    fun heartWords(kind: String, on: Boolean): String = heartKeptWords(kind, on, hasNetwork(), place)
    fun addWords(songs: Int, playlist: String): String = addKeptWords(songs, playlist, hasNetwork(), place)

    /** The line over the list of playlists to add to while the server is away. */
    fun pickWords(): String = "Your playlists on this $place. The songs are added here now. " + whenSent(hasNetwork(), place)
}
