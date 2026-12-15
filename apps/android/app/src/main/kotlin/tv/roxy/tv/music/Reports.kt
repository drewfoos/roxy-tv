package tv.roxy.tv.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import timber.log.Timber
import tv.roxy.tv.api.ApiException
import java.io.File

/* What the music's player tells the server: the listens it counted, and what it is playing now. */

private const val FOUR_MINUTES = 240_000L

/** While a song plays, the server is told so this often (docs/api/music.md, "Saying what plays"). */
const val PLAYING_EVERY_MS = 15_000L

/**
 * A play of a song counts as a listen once half of it has been heard, or four minutes of
 * a long one (docs/api/music.md). [heardMs] is time the song sounded, not where it stands:
 * time skipped over is not heard. A song whose length is not known never counts, as on
 * the web (`heardEnough` in apps/web/src/music/queue.ts): half of nothing is nothing.
 */
fun listenDue(heardMs: Long, lengthMs: Long): Boolean = lengthMs > 0 && heardMs >= minOf(lengthMs / 2, FOUR_MINUTES)

/** A listen that was counted: the song, when it counted (Unix ms: the server knows the listen by it), and the profile that listened. */
@Serializable
data class Listen(val trackId: String, val at: Long, val profileId: String? = null)

/**
 * The listens that have not reached the server yet, in a file: one counted with the server
 * away (on the road, or with the app closed right after) is sent later, unchanged, and the
 * server takes it for the listen it was by its time. The oldest are let go past [most]:
 * a phone that never sees its server again does not keep a list for ever.
 */
class ListenLog(private val file: File, private val most: Int = 2000) {
    private val json = Json { ignoreUnknownKeys = true }
    private var kept: MutableList<Listen>? = null

    @Synchronized fun all(): List<Listen> = held().toList()

    @Synchronized fun add(listen: Listen) {
        val list = held()
        list += listen
        while (list.size > most) list.removeAt(0)
        write(list)
    }

    @Synchronized fun remove(listen: Listen) {
        val list = held()
        if (list.remove(listen)) write(list)
    }

    private fun held(): MutableList<Listen> = kept ?: run {
        // A file that cannot be read (cut short by a full disk, another build's) is no listens, not a crash.
        runCatching { json.decodeFromString(ListSerializer(Listen.serializer()), file.readText()).toMutableList() }.getOrElse { mutableListOf() }
    }.also { kept = it }

    private fun write(list: List<Listen>) {
        // Whole or not at all: written beside the file, then put in its place.
        runCatching {
            val next = File(file.path + ".new")
            next.writeText(json.encodeToString(ListSerializer(Listen.serializer()), list))
            if (!next.renameTo(file)) { file.delete(); next.renameTo(file) }
        }.onFailure { Timber.w(it, "music: the listens could not be written down") }
    }
}

/**
 * Whether a listen the server did not take is kept for later. Kept: the server could not
 * be reached, was busy or failing, or did not accept the sign-in just now. Let go: the
 * server answered that it will not have it (a song that is gone: 404), which asking again
 * does not change.
 */
fun keptForLater(e: Throwable): Boolean = e !is ApiException || e.code >= 500 || e.code in setOf(401, 403, 408, 429)

/**
 * Sends what [log] holds, the oldest first, one at a time. It stops at the first that has
 * to wait: the rest wait behind it, in their order. Returns how many reached the server.
 */
suspend fun sendListens(log: ListenLog, send: suspend (Listen) -> Unit): Int {
    var sent = 0
    for (listen in log.all()) {
        try {
            send(listen)
            log.remove(listen)
            sent++
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (keptForLater(e)) return sent
            Timber.i("music: a listen the server will not have was let go (%s)", e.message)
            log.remove(listen)
        }
    }
    return sent
}

/**
 * Follows one player and tells the server of it: a listen when a play has earned one, and
 * what plays now (when a song starts, is paused or goes on, [PLAYING_EVERY_MS] apart while
 * it plays, and "stopped" when the player is emptied or goes).
 *
 * It is told what happens ([started], [heard], [playing], [stopped]) and knows nothing of
 * the player itself. A listen is written into [log] before anything is sent, so it is
 * never lost to a server that is away; what plays now is said as it happens, in the order it happened, and a report that
 * does not arrive is not sent again (the next one says where things stand).
 */
class PlayReports(
    private val scope: CoroutineScope,
    private val log: ListenLog,
    private val profile: () -> String?,
    /** Sends the listens that wait in [log] (the app does it, one sending at a time: RoxyApp.sendListens). */
    private val sendListens: () -> Unit,
    private val sendPlaying: suspend (trackId: String?, state: String, positionMs: Long, player: String, seq: Long) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    /** This player's own name to the server: another start of the app is another player. */
    val name: String = "phone-" + java.util.UUID.randomUUID().toString().take(8),
) {
    private var song: String? = null
    private var heardMs = 0L
    private var counted = false
    private var playing = false
    private var sincePlayingSaid = 0L
    private var seq = 0L

    private val says = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        // One report at a time, in the order they were made.
        scope.launch { for (say in says) runCatching { say() }.onFailure { if (it is CancellationException) throw it else Timber.i("music: what plays could not be said (%s)", it.message) } }
    }

    /** A song starts: also the same song once more, which is a play of its own. */
    fun started(trackId: String, positionMs: Long, nowPlaying: Boolean) {
        song = trackId
        heardMs = 0
        counted = false
        playing = nowPlaying
        sincePlayingSaid = 0
        say(if (nowPlaying) "playing" else "paused", positionMs)
    }

    /** [ms] more of the song sounded. [lengthMs]: how long the song is, as far as is known (0: not known). */
    fun heard(ms: Long, positionMs: Long, lengthMs: Long) {
        val id = song ?: return
        if (ms <= 0) return
        heardMs += ms
        if (!counted && listenDue(heardMs, lengthMs)) {
            counted = true
            log.add(Listen(id, at = now(), profileId = profile()))
            Timber.i("music: a listen was counted")
            sendListens()
        }
        sincePlayingSaid += ms
        if (playing && sincePlayingSaid >= PLAYING_EVERY_MS) say("playing", positionMs)
    }

    /** The song was paused, or goes on. */
    fun playing(on: Boolean, positionMs: Long) {
        if (song == null || on == playing) return
        playing = on
        Timber.i("music: the server is told the song %s", if (on) "plays" else "is paused")
        say(if (on) "playing" else "paused", positionMs)
    }

    /** The player was emptied, or is going. */
    fun stopped() {
        if (song == null) return
        song = null
        playing = false
        say("stopped", 0)
    }

    private fun say(state: String, positionMs: Long) {
        sincePlayingSaid = 0
        val id = song
        val n = ++seq
        says.trySend { sendPlaying(id, state, positionMs, name, n) }
    }
}
