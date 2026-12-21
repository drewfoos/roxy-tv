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

/*
 * What the music's player tells the server: the listens it counted, and what it is playing
 * now. The rules are the web player's (apps/web/src/music: `Heard` in engine.ts, the
 * listens in player.ts, presence.ts), so that a song heard on the phone counts as it
 * would have in the browser: read those before changing one here.
 */

private const val FOUR_MINUTES = 240_000L

/** While a song plays, the server is told so this often (docs/api/music.md, "Saying what plays"). */
const val PLAYING_EVERY_MS = 15_000L

/**
 * The same with the phone's screen off: twice as far apart. Each report wakes the phone's
 * radio, which stays up some seconds after it (on mobile data, a report every 15 s kept it
 * up most of the time, six-area audit M5); with the screen off nobody looks at the phone's
 * own player. The server takes a music player that says nothing for longer as paused.
 */
const val PLAYING_EVERY_DARK_MS = 30_000L

/** How often "still playing" is said: [PLAYING_EVERY_MS], or [PLAYING_EVERY_DARK_MS] with the screen off. */
fun playingEvery(screenOn: Boolean): Long = if (screenOn) PLAYING_EVERY_MS else PLAYING_EVERY_DARK_MS

/** A listen is kept this long at most; the server dates an older one "now" anyway. */
const val LISTEN_KEPT_MS = 30L * 24 * 3600 * 1000

/**
 * How many listens wait for one profile at most: the oldest are let go past it. Two hundred
 * let a long flight's first listens go before it landed (a 14-hour flight is ~210 songs:
 * offline audit OM-12, 2026-12-20); two thousand is a week of listening away, about 200 KB.
 */
const val LISTENS_A_PROFILE = 2000

/** A listen the server has failed on this often is let go: it is not going to count. */
const val LISTEN_TRIES = 5

/**
 * A play of a song counts as a listen once half of it has been heard, or four minutes of
 * a long one (docs/api/music.md). [heardMs] is how much of the song sounded ([Heard]), not
 * where it stands. A song whose length is not known never counts, as on the web
 * (`heardEnough` in apps/web/src/music/queue.ts): half of nothing is nothing.
 */
fun listenDue(heardMs: Long, lengthMs: Long): Boolean = lengthMs > 0 && heardMs >= minOf(lengthMs / 2, FOUR_MINUTES)

/**
 * How much of a song was heard, each part of it counted once: the stretches of the song's
 * own time that sounded. Time skipped over is not heard; a part played twice (dragged
 * back, a chorus listened to again) is heard once; time spent waiting for the song to
 * load is no part of the song. Added up by the clock instead, half a minute looped for
 * two minutes was "half the song".
 */
class Heard {
    /** Merged and in order. */
    private var stretches = listOf<Pair<Long, Long>>()
    private var from: Long? = null

    /** Sound starts coming out at [positionMs] of the song. */
    fun open(positionMs: Long) {
        if (from == null) from = positionMs
    }

    /** Sound stops (a pause, a drag away, the end) at [positionMs]. */
    fun close(positionMs: Long) {
        val a = from ?: return
        from = null
        if (positionMs > a) stretches = with(stretches, a, positionMs)
    }

    /** Milliseconds heard so far; [nowMs] is where the sound is, if it is coming out. */
    fun total(nowMs: Long? = null): Long {
        val a = from
        val all = if (a != null && nowMs != null && nowMs > a) with(stretches, a, nowMs) else stretches
        return all.sumOf { it.second - it.first }
    }

    private fun with(list: List<Pair<Long, Long>>, a: Long, b: Long): List<Pair<Long, Long>> {
        var lo = a
        var hi = b
        val out = ArrayList<Pair<Long, Long>>()
        for ((x, y) in list) {
            if (y < lo || x > hi) out += x to y
            else {
                lo = minOf(lo, x)
                hi = maxOf(hi, y)
            }
        }
        out += lo to hi
        return out.sortedBy { it.first }
    }
}

/**
 * A listen that was counted: the song, when it counted (Unix ms: the server knows the
 * listen by it), the profile that listened, and how often the server failed on it.
 * [login]: whose sign-in it was counted under ([loginOf]): a listen waits through a log out
 * and is sent when that login is signed in again, never under another's (null: counted
 * before listens said so, when a log out still let them go: the sign-in of then).
 */
@Serializable
data class Listen(val trackId: String, val at: Long, val profileId: String? = null, val tries: Int = 0, val login: String? = null) {
    /** The same listen, however often it was tried. */
    fun same(o: Listen): Boolean = trackId == o.trackId && at == o.at && profileId == o.profileId
}

/**
 * The listens that have not reached the server yet, in a file: one counted with the server
 * away (on the road, or with the app closed right after) is sent later, unchanged, and the
 * server takes it for the listen it was by its time. A profile keeps its newest
 * [LISTENS_A_PROFILE], and none longer than [LISTEN_KEPT_MS]: a phone that never sees its
 * server again does not keep a list for ever.
 *
 * The list is held here and written behind the caller, on [disk] (one writing after
 * another, in the order asked): the callers are the player's listener and the sending of
 * listens, both on the main thread, and every writing waits for the storage (it is synced:
 * WholeFile.kt). A pass that sent the two hundred listens a flight left was two hundred
 * of those waits on the main thread (six-area audit M8). Only the newest list matters, so
 * a writing that has not begun gives way to the next: such a pass writes once or twice.
 */
class ListenLog(
    private val file: File,
    private val disk: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "music-listens-disk").apply { isDaemon = true } },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var kept: MutableList<Listen>? = null

    /** The list to write next (null: none waits), or that the file goes ([cleared]); and whether a writing is asked for already. */
    private var toWrite: List<Listen>? = null
    private var cleared = false
    private var asked = false

    @Synchronized fun all(): List<Listen> {
        val oldest = now() - LISTEN_KEPT_MS
        val list = held()
        if (list.removeAll { it.at < oldest }) write(list)
        return list.toList()
    }

    @Synchronized fun add(listen: Listen) {
        val list = held()
        list += listen
        val theirs = list.filter { it.profileId == listen.profileId }
        if (theirs.size > LISTENS_A_PROFILE) list.removeAll(theirs.take(theirs.size - LISTENS_A_PROFILE))
        write(list)
    }

    @Synchronized fun remove(listen: Listen) {
        val list = held()
        if (list.removeAll { it.same(listen) }) write(list)
    }

    /**
     * The server answered each of [listens] with a failure of its own: counted against
     * them, and one it failed on [LISTEN_TRIES] times is let go.
     */
    @Synchronized fun failed(listens: List<Listen>) {
        val list = held()
        val next = list.map { l -> if (listens.any { it.same(l) }) l.copy(tries = l.tries + 1) else l }.filter { it.tries < LISTEN_TRIES }
        list.clear()
        list += next
        write(list)
    }

    /** Every listen goes (a writing not done yet included). A log out does NOT: they wait for that login (Listen.login). */
    @Synchronized fun clear() {
        kept = mutableListOf()
        toWrite = null
        cleared = true
        ask()
    }

    private fun held(): MutableList<Listen> = kept ?: run {
        // A file that cannot be read (cut short by a full disk, another build's) is no listens, not a crash.
        runCatching { json.decodeFromString(ListSerializer(Listen.serializer()), file.readText()).toMutableList() }.getOrElse { mutableListOf() }
    }.also { kept = it }

    private fun write(list: List<Listen>) {
        toWrite = list.toList()
        cleared = false
        ask()
    }

    private fun ask() {
        if (asked) return
        asked = true
        disk.execute(::writeNow)
    }

    /** On [disk]: the newest list asked for, written down (or the file gone). */
    private fun writeNow() {
        val (list, gone) = synchronized(this) {
            asked = false
            (toWrite to cleared).also { toWrite = null; cleared = false }
        }
        if (gone) file.delete()
        // Whole or not at all, and on the disk before it counts (WholeFile.kt): a listen is
        // written a few times an hour and is somebody's history. Not written, they are
        // still held here for as long as the app runs.
        else if (list != null) writeWhole(file, json.encodeToString(ListSerializer(Listen.serializer()), list))
    }
}

/** What an answer to a listen means for the listen (the web's `playAnswer`). */
enum class Answer {
    /** It counted, or the server will never take it: not sent again. */
    Done,

    /** Nothing is wrong with it and nothing can be sent now: the sending ends, all is kept. */
    Later,

    /** The server answered with a failure of its own for THIS listen: it is kept and the others are sent. */
    Failed,
}

/**
 * What a failed sending of a listen means. No answer at all, a sign-in the server did not
 * take just now (401), an app it calls too old (426) and "too many requests" (429) say
 * nothing about the listen: later. Any other refusal is about this listen and stays what
 * it is however often it is asked (the song is gone: 404; the profile it was for is gone:
 * 409, which the phone, unlike the web, can be told of a listen of another profile than
 * the one in use): done. A failure of the server's own (5xx) may be this listen's doing or
 * the server's: [sendListens] tells them apart.
 */
fun listenAnswer(e: Throwable): Answer = when {
    e !is ApiException -> Answer.Later
    e.code == 401 || e.code == 426 || e.code == 429 -> Answer.Later
    e.code in 400..499 -> Answer.Done
    else -> Answer.Failed
}

/**
 * Sends what [log] holds, the oldest first, each once (those counted while this runs too).
 * Returns how many reached the server.
 *
 * One the server fails on does not hold the others up: sent first at every pass, it would
 * keep every later listen waiting behind it for good. It is given up after [LISTEN_TRIES]
 * passes, but only passes in which the server took another listen count against it: with
 * every listen failing (a database that is locked for a while) it is the server, and a
 * few songs later all the kept listens would be gone. "Took" means counted: a listen the
 * server refused (its song is gone) shows a server that answers, not one that can write
 * a listen down.
 */
suspend fun sendListens(log: ListenLog, mine: (Listen) -> Boolean = { true }, send: suspend (Listen) -> Unit): Int {
    val tried = ArrayList<Listen>()
    val failed = ArrayList<Listen>()
    var sent = 0
    var taken = false
    while (true) {
        // Only the signed-in login's ([mine]): another's would be refused as not its profile's, and let go.
        val listen = log.all().firstOrNull { l -> mine(l) && tried.none { it.same(l) } } ?: break
        tried += listen
        val answer = try {
            send(listen)
            sent++
            taken = true
            Answer.Done
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listenAnswer(e).also { if (it == Answer.Done) Timber.i("music: a listen the server will not have was let go (%s)", e.message) }
        }
        when (answer) {
            Answer.Later -> return sent
            Answer.Failed -> failed += listen
            Answer.Done -> log.remove(listen)
        }
    }
    if (taken && failed.isNotEmpty()) log.failed(failed)
    return sent
}

/**
 * When what a player is doing is worth telling the server (the web's presence.ts): a song
 * that starts, a pause and a going on at once; a song that goes on playing, again every
 * [every] ([playingEvery]); "stopped" when the player is emptied or goes.
 *
 * Nothing is said of a queue that was only put back and not played since: it is nobody
 * listening, and every phone with a kept queue would be a paused session on the owner's
 * "Now playing" page.
 */
class Presence(private val send: (trackId: String?, state: String, positionMs: Long) -> Unit, private val now: () -> Long, private val every: () -> Long = { PLAYING_EVERY_MS }) {
    /** What the server was last told this player has (null: nothing, or that it stopped). */
    private var told: Pair<String, Boolean>? = null
    private var toldAt = 0L

    /** The player has the song [id] (null: none), [playing] or paused, at [positionMs]. Called whenever that may have changed, and every second of a song. */
    fun look(id: String?, playing: Boolean, positionMs: Long) {
        if (id == null) return leave()
        val was = told
        if (was == null && !playing) return
        val changed = was == null || was.first != id || was.second != playing
        if (!changed && !(playing && now() - toldAt >= every())) return
        send(id, if (playing) "playing" else "paused", positionMs)
        told = id to playing
        toldAt = now()
    }

    /** The player was emptied, or is going: what was said to be playing here is over. */
    fun leave() {
        if (told != null) send(null, "stopped", 0)
        told = null
    }
}

/**
 * Follows one player and tells the server of it: a listen when a play has earned one, and
 * what plays now ([Presence]).
 *
 * It is told what happens and knows nothing of the player itself. Two things are kept
 * apart: whether sound is coming out ("sounding": what is heard is counted by it) and
 * whether the song is meant to play ("meant": what the server is told, so a song that is
 * still being fetched is "playing", not "paused" and then "playing").
 *
 * A listen is written into [log] before anything is sent, so it is never lost to a server
 * that is away; what plays now is said as it happens, in the order it happened, and a
 * report that does not arrive is not sent again (the next one says where things stand).
 */
class PlayReports(
    private val scope: CoroutineScope,
    private val log: ListenLog,
    private val profile: () -> String?,
    /** Whose sign-in a listen is counted under (Listen.login). */
    private val login: () -> String? = { null },
    /** Sends the listens that wait in [log] (the app does it, one sending at a time: RoxyApp.sendListens). */
    private val sendListens: () -> Unit,
    private val sendPlaying: suspend (trackId: String?, state: String, positionMs: Long, player: String, seq: Long) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    /** This player's own name to the server: another start of the app is another player. */
    val name: String = "phone-" + java.util.UUID.randomUUID().toString().take(8),
    /** How often a song that goes on playing is said again ([playingEvery]). */
    every: () -> Long = { PLAYING_EVERY_MS },
) {
    private var song: String? = null
    private var heard = Heard()
    private var counted = false

    /** How long the song is, as far as is known (0: not known): what the player or the library said last. */
    private var lengthMs = 0L
    private var sounding = false
    private var meant = false

    /** The song played to the queue's end: played again, it is a play of its own. */
    private var over = false
    private var seq = 0L

    private val says = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val presence = Presence({ id, state, at -> val n = ++seq; says.trySend { sendPlaying(id, state, at, name, n) } }, now, every)

    init {
        // One report at a time, in the order they were made.
        scope.launch { for (say in says) runCatching { say() }.onFailure { if (it is CancellationException) throw it else Timber.i("music: what plays could not be said (%s)", it.message) } }
    }

    /**
     * A play begins: another song, or the same song once more (each round of a song on
     * repeat is a play of its own).
     */
    fun started(trackId: String, positionMs: Long, sounding: Boolean, meant: Boolean, lengthMs: Long = 0) {
        song = trackId
        fresh()
        this.lengthMs = lengthMs
        this.sounding = sounding
        this.meant = meant
        if (sounding) heard.open(positionMs)
        presence.look(trackId, meant, positionMs)
    }

    /**
     * The song is begun again from its start by Previous: a play of its own (heard again in
     * full it is another listen; only dragged back, it is still the play already counted).
     * The drag to the start itself is told by [moved], after this.
     */
    fun restarted() {
        if (song != null) again()
    }

    /** Sound started or stopped coming out, or the song is now meant to play or not. */
    fun state(sounding: Boolean, meant: Boolean, positionMs: Long) {
        val id = song ?: return
        if (sounding != this.sounding) {
            this.sounding = sounding
            if (sounding) {
                if (over) again()
                heard.open(positionMs)
            } else {
                heard.close(positionMs)
                look()
            }
        }
        this.meant = meant
        presence.look(id, meant, positionMs)
    }

    /** The song was dragged from [fromMs] to [toMs]: the same play, at another place. */
    fun moved(fromMs: Long, toMs: Long) {
        if (song == null) return
        if (over) again() else {
            heard.close(fromMs)
            look()
        }
        if (sounding) heard.open(toMs)
    }

    /**
     * The song is being left at [positionMs] for another (or for itself once more): what
     * was heard of it up to there is all that will be. Told before [started].
     */
    fun left(positionMs: Long) {
        heard.close(positionMs)
        look()
    }

    /** The queue played to its end and stands on its last song. */
    fun ended(positionMs: Long) {
        heard.close(positionMs)
        look()
        over = true
    }

    /**
     * Asked every second of a song that plays or is meant to. [lengthMs]: how long the song
     * is, as far as is known (0: not known).
     */
    fun tick(positionMs: Long, lengthMs: Long) {
        val id = song ?: return
        if (lengthMs > 0) this.lengthMs = lengthMs
        look(positionMs)
        presence.look(id, meant, positionMs)
    }

    /**
     * Has the play earned its listen? Looked at every second of a song, and whenever its
     * sound stops (a pause, a drag, the song's end, the next song): a play that got to
     * half of the song in the second before a skip was no listen, since nobody had looked.
     * [positionMs]: where the sound is, if it is coming out.
     */
    private fun look(positionMs: Long? = null) {
        val id = song ?: return
        if (counted || !listenDue(heard.total(if (sounding) positionMs else null), lengthMs)) return
        counted = true
        log.add(Listen(id, at = now(), profileId = profile(), login = login()))
        Timber.i("music: a listen was counted")
        sendListens()
    }

    /** The player was emptied, or is going. */
    fun stopped() {
        song = null
        sounding = false
        meant = false
        presence.leave()
    }

    private fun fresh() {
        heard = Heard()
        counted = false
        over = false
        lengthMs = 0
    }

    /** The same song from its start, as a play of its own: it is as long as it was. */
    private fun again() {
        val length = lengthMs
        fresh()
        lengthMs = length
    }
}

/**
 * A sign-in, as listens name it ([Listen.login]): the server (its id, or the address of one
 * that does not say it) and the user. Null when nobody is signed in.
 */
fun loginOf(s: tv.roxy.tv.data.Session): String? = if (!s.isLoggedIn) null else (s.serverId.ifEmpty { s.serverUrl.trimEnd('/') } + "|" + s.userName)

/** Whether [l] is the signed-in [login]'s to send (a listen from before they said so is). */
fun listenIsOf(l: Listen, login: String?): Boolean = login != null && (l.login == null || l.login == login)
