package tv.roxy.tv.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.MusicBrowse
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.TracksQuery
import java.io.File

/*
 * Albums, playlists and the liked songs kept on the phone as a whole (Drew 2026-12-20,
 * before a flight: "make downloading bulk music easier especially playlists"). A group's
 * songs are kept songs like any other (Kept.kt: each song names the groups that keep it);
 * what is here is the group itself: its name and picture for the page of what is on the
 * phone, whose it is, and that it FOLLOWS what it is in the library. A song put in a kept
 * playlist, liked while the liked songs are kept, or added to a kept album is fetched; one
 * taken out, unliked or gone is let go by the group, and goes unless something else keeps
 * it. It catches up when the app starts, when the server is back, and right after an edit
 * made in the app (a song added to the playlist, one taken out, a heart).
 */

/** What a group is, as the first part of its key ("album:<id>"). */
const val GROUP_ALBUM = "album"
const val GROUP_PLAYLIST = "playlist"
const val GROUP_LIKED = "liked"

/**
 * Not a group of songs: a profile's word that every playlist of it is kept, those made later
 * too ("Keep every playlist"). Its record names the playlists let go since ([KeptGroup.leftOut]).
 */
const val EVERY_PLAYLIST = "playlists"

fun groupKey(kind: String, id: String): String = "$kind:$id"
fun groupKind(key: String): String = key.substringBefore(':')
fun groupId(key: String): String = key.substringAfter(':', "")

/**
 * A group kept on the phone. [profile]: whose it is, for a playlist and the liked songs
 * (a profile's own: read as another profile, a playlist is not found and the liked songs
 * are another's). [had]: how many songs it kept when it was last brought up to date; a
 * group that had songs and has none left on the phone was let go by something else (a
 * sign-out emptied the kept songs) and is not brought back.
 */
@Serializable
data class KeptGroup(
    val key: String, val title: String = "", val art: List<String> = emptyList(),
    val profile: String? = null, val addedAt: Long = 0, val had: Int = 0,
    /** Of [EVERY_PLAYLIST]'s record: the playlists let go since, which are not taken again. */
    val leftOut: List<String> = emptyList(),
    /**
     * Its songs' ids in its own order, as it was last read: a playlist's page with the server
     * away lists what is here in that order (KeptLibrary). Empty for a group written down before.
     */
    val order: List<String> = emptyList(),
)

/** The kept groups as written down (groups.json). */
@Serializable
internal data class KeptGroupsSaved(val groups: List<KeptGroup> = emptyList())

/** A group as the server has it now: its name, its picture(s), its songs in its order. */
class GroupRead(val title: String, val art: List<String>, val tracks: List<MusicTrack>)

/** How a group stands on the phone: its songs, how many are here, still to come, could not be kept; their sizes. */
data class GroupProgress(val songs: Int = 0, val here: Int = 0, val waiting: Int = 0, val failed: Int = 0, val bytes: Long = 0, val hereBytes: Long = 0) {
    /** Every song of it is on the phone. */
    val whole: Boolean get() = here == songs
    /** Songs of it are being fetched, or wait to be. */
    val moving: Boolean get() = waiting > 0
}

/** How [key]'s songs stand on the phone. */
fun KeptIndex.progressOf(key: String): GroupProgress {
    var p = GroupProgress()
    for (s in songs.values) {
        if (key !in s.groups) continue
        val size = s.track.size.coerceAtLeast(0)
        p = when (s.state) {
            KeptState.Kept -> p.copy(songs = p.songs + 1, here = p.here + 1, bytes = p.bytes + maxOf(size, s.bytes), hereBytes = p.hereBytes + maxOf(size, s.bytes))
            // (What has come of the one being fetched counts as here: the size moves while it comes.)
            KeptState.Waiting, KeptState.Fetching -> p.copy(songs = p.songs + 1, waiting = p.waiting + 1, bytes = p.bytes + size, hereBytes = p.hereBytes + (if (s.state == KeptState.Fetching && size > 0) s.bytes.coerceIn(0L, size) else 0L))
            KeptState.Failed -> p.copy(songs = p.songs + 1, failed = p.failed + 1, bytes = p.bytes + size)
        }
    }
    return p
}

/** Every group some kept song names (an album, a playlist, the liked songs), not a song kept for itself. */
fun KeptIndex.groupKeys(): Set<String> = songs.values.flatMapTo(LinkedHashSet()) { s -> s.groups.filter { it != KEPT_ALONE } }

/** Songs that would be new to the phone if [tracks] were kept, and how big they are together: what a big batch is asked about with. */
fun KeptIndex.newTo(tracks: List<MusicTrack>): Pair<Int, Long> {
    val fresh = tracks.distinctBy { it.id }.filter { songs[it.id]?.state != KeptState.Kept }
    return fresh.size to fresh.sumOf { it.size.coerceAtLeast(0) }
}

/**
 * Reads a group as the server has it now ([key]: album, playlist, the liked songs). Null:
 * there is no such group (404: a playlist deleted, an album that is no more). Anything else
 * that goes wrong is thrown: a read that failed says nothing about the group.
 */
suspend fun readGroup(music: MusicBrowse, key: String): GroupRead? = try {
    val id = groupId(key)
    when (groupKind(key)) {
        GROUP_ALBUM -> music.album(id).let { GroupRead(it.album.title, listOfNotNull(it.album.art), it.tracks) }
        GROUP_PLAYLIST -> music.playlist(id).let { GroupRead(it.playlist.name, it.playlist.art, it.tracks) }
        GROUP_LIKED -> GroupRead("Liked songs", emptyList(), music.allTracks(TracksQuery(favorite = true, sort = "favorited")))
        else -> null
    }
} catch (e: ApiException) {
    if (e.isNotFound) null else throw e
}

/**
 * The groups kept on the phone and their following (see the top of this file). Called on
 * the main thread; the reads suspend. The list of groups is written down behind the
 * caller (groups.json beside the kept songs' index): the songs themselves are written down
 * at once by [songs], and a group whose record did not reach the disk is found again from
 * its songs ([list]: "adopted"), while one let go whose record did is not brought back
 * ([KeptGroup.had]).
 */
class KeptGroups(
    dir: File, val songs: KeptSongs, private val scope: CoroutineScope,
    /** Reads a group from the server ([readGroup]); null when it is not there any more. */
    private val read: suspend (key: String) -> GroupRead?,
    /** Reads one song (a heart given: the liked songs, kept, take it). */
    private val track: suspend (id: String) -> MusicTrack?,
    /** The profile in use: playlists and the liked songs are a profile's. */
    private val profile: () -> String?,
    /** The profile's playlists (for "every playlist", which takes those made later too). */
    private val playlists: suspend () -> List<tv.roxy.tv.api.MusicPlaylist> = { emptyList() },
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val file = File(dir, "groups.json")

    private val _records = MutableStateFlow(load())

    /** The groups as written down, by key. What is shown is [list]: these, and those found from their songs. */
    val records: StateFlow<Map<String, KeptGroup>> = _records

    private val toWrite = Channel<Map<String, KeptGroup>>(Channel.CONFLATED)

    /** Each group's newest question: an answer to an older one is not taken (a heart given since, a page read since). */
    private val asked = HashMap<String, Long>()

    init {
        scope.launch(io) {
            for (next in toWrite) {
                runCatching { writeWhole(file, json.encodeToString(KeptGroupsSaved.serializer(), KeptGroupsSaved(next.values.toList()))) }
                    .onFailure { Timber.w(it, "music: the kept groups could not be written down") }
            }
        }
    }

    private fun load(): Map<String, KeptGroup> =
        runCatching { json.decodeFromString(KeptGroupsSaved.serializer(), file.readText()).groups.associateBy { it.key } }.getOrDefault(emptyMap())

    private fun put(next: Map<String, KeptGroup>) {
        if (next == _records.value) return
        _records.value = next
        toWrite.trySend(next)
    }

    /** The liked songs of the profile in use, as a group's key. */
    fun likedKey(): String = groupKey(GROUP_LIKED, profile().orEmpty())

    /** The key of the word "every playlist of the profile in use is kept". */
    private fun everyKey(): String = groupKey(EVERY_PLAYLIST, profile().orEmpty())

    /** Whether every playlist of the profile in use is kept, those made later too. */
    fun takesEveryPlaylist(): Boolean = everyKey() in _records.value

    /** From now on every playlist of the profile in use is kept, those made later too ([on]); or no longer those made later (the kept ones stay). */
    fun keepEveryPlaylist(on: Boolean) {
        val key = everyKey()
        put(if (on) _records.value + (key to KeptGroup(key, "Every playlist", profile = profile(), addedAt = now())) else _records.value - key)
    }

    /** A playlist made in the app: kept at once when every playlist is. */
    fun madeHere(id: String) {
        if (!takesEveryPlaylist()) return
        scope.launch { takeNew(id) }
    }

    /** A playlist new to "every playlist": read and kept. False: the server could not be reached. */
    private suspend fun takeNew(id: String): Boolean {
        val key = groupKey(GROUP_PLAYLIST, id)
        if (isKept(key)) return true
        val got = try {
            read(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.i("music: a new playlist could not be read to keep it (%s)", e.message)
            return e is ApiException
        } ?: return true
        // Let go meanwhile, or "every playlist" turned off: not taken.
        if (!takesEveryPlaylist() || id in _records.value[everyKey()]?.leftOut.orEmpty() || isKept(key)) return true
        keep(key, got.title, got.art, got.tracks)
        return true
    }

    /** Whether [key] is kept: it was asked for, or songs on the phone are kept as part of it. */
    fun isKept(key: String, index: KeptIndex = songs.index.value, records: Map<String, KeptGroup> = _records.value): Boolean =
        records[key]?.let { !letGoElsewhere(it, index) } ?: index.has(key)

    /** A group that had songs and has none left on the phone: they were let go by something else (a sign-out). */
    private fun letGoElsewhere(g: KeptGroup, index: KeptIndex): Boolean = g.had > 0 && !index.has(g.key)

    /**
     * The groups kept on the phone, the one kept last first: those written down, and those
     * found from their songs alone (kept from a menu by an older build, or written down
     * just before the app went), named as their songs say.
     */
    fun list(index: KeptIndex = songs.index.value, records: Map<String, KeptGroup> = _records.value): List<KeptGroup> {
        val found = index.groupKeys().filter { it !in records }.map { key ->
            val mine = index.songs.values.filter { key in it.groups }
            val title = when (groupKind(key)) {
                GROUP_ALBUM -> mine.firstNotNullOfOrNull { it.track.album?.takeIf { a -> a.isNotBlank() } } ?: "An album"
                GROUP_LIKED -> "Liked songs"
                else -> "A playlist"
            }
            KeptGroup(key, title, mine.mapNotNull { it.track.art }.distinct().take(if (groupKind(key) == GROUP_ALBUM) 1 else 4), addedAt = mine.maxOfOrNull { it.addedAt } ?: 0, had = mine.size)
        }
        return (records.values.filter { groupKind(it.key) != EVERY_PLAYLIST && !letGoElsewhere(it, index) } + found).sortedByDescending { it.addedAt }
    }

    /**
     * Keeps [key] as a whole: [tracks] are its songs now, and from now on it follows what it
     * is in the library. [title] and [art] name it on the page of what is on the phone.
     */
    fun keep(key: String, title: String, art: List<String>, tracks: List<MusicTrack>) {
        newer(key)
        val had = _records.value[key]
        put(_records.value + (key to KeptGroup(key, title, art, profile = had?.profile ?: whoseIs(key), addedAt = had?.addedAt ?: now(), had = tracks.distinctBy { it.id }.size, order = tracks.map { it.id }.distinct())))
        songs.follow(key, tracks)
        counted(key)
        if (groupKind(key) == GROUP_PLAYLIST) leftOut(groupId(key), false)
    }

    /** A playlist let go ([out]) is not taken again by "every playlist"; one kept again is. */
    private fun leftOut(id: String, out: Boolean) {
        val every = _records.value[everyKey()] ?: return
        val next = if (out) (every.leftOut + id).distinct() else every.leftOut - id
        if (next != every.leftOut) put(_records.value + (every.key to every.copy(leftOut = next)))
    }

    /** The profile a group of [key]'s kind is read as: a playlist and the liked songs are the profile's in use; an album is everybody's. */
    private fun whoseIs(key: String): String? = if (groupKind(key) == GROUP_ALBUM) null else profile()

    /** [key] is no longer kept: its songs go, but those kept otherwise. */
    fun letGo(key: String) {
        newer(key)
        // The record goes first: if the app went between the two, the songs would show it kept still (and can be let go
        // again), and never would a group let go be fetched again by the next catching up.
        put(_records.value - key)
        songs.drop(key)
        if (groupKind(key) == GROUP_PLAYLIST) leftOut(groupId(key), true)
    }

    /**
     * What has not come yet is let go (the Cancel of a batch: OM-6): the songs that wait or
     * are coming in go, and the groups they came with are no longer followed (a following
     * group would fetch them again at its next catching up); those groups' songs that are
     * here stay, kept on their own. A playlist so let go is not taken again by "every
     * playlist". Returns how many songs were let go.
     */
    fun cancelComing(): Int {
        val coming = songs.index.value.songs.values.filter { it.state == KeptState.Waiting || it.state == KeptState.Fetching }
        if (coming.isEmpty()) return 0
        val keys = coming.flatMap { it.groups - KEPT_ALONE }.toSet()
        for (k in keys) newer(k)
        put(_records.value - keys)
        for (k in keys) if (groupKind(k) == GROUP_PLAYLIST) leftOut(groupId(k), true)
        songs.cancelComing(keys)
        return coming.size
    }

    /** Whether a group's catching up may read it now: another profile's playlist or liked songs are not read as this one's. */
    private fun readable(g: KeptGroup): Boolean = when (groupKind(g.key)) {
        GROUP_LIKED -> g.key == likedKey()
        GROUP_PLAYLIST -> g.profile == null || g.profile == profile()
        else -> true
    }

    private var questions = 0L

    private fun newer(key: String): Long = (++questions).also { asked[key] = it }

    private var catching = false
    private var again = false

    /**
     * Every kept group is read again and follows what it is now (the app's start, the
     * server back). A read that fails changes nothing, and a failure to reach the server
     * ends the pass (the next return of the server begins another). One pass at a time: one
     * asked for during a pass is made after it.
     */
    suspend fun catchUp() {
        if (catching) { again = true; return }
        catching = true
        try {
            do {
                again = false
                // Every playlist kept: those made since (here or elsewhere) are taken first, but those let go.
                if (takesEveryPlaylist()) {
                    val all = try {
                        playlists()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.i("music: the playlists could not be read (%s)", e.message)
                        if (e !is ApiException) return
                        emptyList()
                    }
                    val out = _records.value[everyKey()]?.leftOut.orEmpty()
                    for (p in all) if (p.id !in out && !takeNew(p.id)) return
                }
                for (g in list()) {
                    if (!readable(g)) continue
                    if (!catchUp(g.key)) break
                }
                // A group that had songs and has none any more was let go by something else: forgotten, not fetched again.
                val index = songs.index.value
                put(_records.value.filterValues { !letGoElsewhere(it, index) })
            } while (again)
        } finally {
            catching = false
        }
    }

    /** [key] alone is read again and follows what it is now (an edit made in the app). False: the server could not be reached. */
    suspend fun catchUp(key: String): Boolean {
        if (!isKept(key)) return true
        val g = list().firstOrNull { it.key == key }
        if (g != null && !readable(g)) return true
        val mine = newer(key)
        val got = try {
            read(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.i("music: kept %s could not be read again (%s)", groupKind(key), e.message)
            return e is ApiException
        }
        // Something newer was said of it meanwhile (it was let go, a heart, a page read later): that stands.
        if (asked[key] != mine || !isKept(key)) return true
        if (got == null) {
            // A playlist that is no more: its songs were all taken out. An album that is not found keeps its songs, which go
            // one by one when they are gone from the library (its id can change while its songs stay).
            // (Only one written down as this profile's: one found from its songs alone may be another profile's.)
            if (groupKind(key) == GROUP_PLAYLIST && _records.value[key]?.let { it.profile == profile() } == true) {
                Timber.i("music: a kept playlist is no more: its songs are let go")
                letGo(key)
            }
            return true
        }
        take(key, got)
        return true
    }

    /** [key] is read again in the background, if it is kept (an edit made in the app). */
    fun refresh(key: String) {
        if (!isKept(key)) return
        scope.launch { catchUp(key) }
    }

    /** A page is about to read [key]: what it reads is newer than any read of it under way. The ticket goes to [seen]. */
    fun asking(key: String): Long = newer(key)

    /**
     * A page read [key] as it is now ([got]): a kept group follows it, and a read of it still
     * under way gives way. [ticket]: from [asking] when the read was sent; a newer word since
     * (a heart saved, another read) stands, and this one is not taken.
     */
    fun seen(key: String, got: GroupRead, ticket: Long? = null) {
        if (!isKept(key)) return
        if (ticket != null && asked[key] != ticket) return
        newer(key)
        take(key, got)
    }

    private fun take(key: String, got: GroupRead) {
        val had = _records.value[key]
        put(_records.value + (key to KeptGroup(key, got.title.ifBlank { had?.title.orEmpty() }, got.art.ifEmpty { had?.art.orEmpty() }, had?.profile ?: whoseIs(key), had?.addedAt ?: now(), had?.had ?: 0, leftOut = had?.leftOut.orEmpty(), order = got.tracks.map { it.id }.distinct())))
        songs.follow(key, got.tracks)
        counted(key)
    }

    /** What [key] keeps now, written down as what it had. */
    private fun counted(key: String) {
        val g = _records.value[key] ?: return
        put(_records.value + (key to g.copy(had = songs.index.value.progressOf(key).songs)))
    }

    /**
     * A heart of [kind] [id] given ([on]) or taken back was saved by the server: the liked
     * songs, when they are kept, take the song at once, or let it go.
     */
    fun hearted(kind: String, id: String, on: Boolean) {
        if (kind != "track") return
        val key = likedKey()
        if (!isKept(key)) return
        newer(key)
        if (!on) {
            songs.dropFrom(key, id)
            counted(key)
            return
        }
        scope.launch {
            val t = try {
                track(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.i("music: a liked song could not be read to keep it (%s)", e.message)
                null
            } ?: return@launch
            if (!isKept(key)) return@launch
            songs.keep(listOf(t), key)
            // The last liked comes first among the liked songs (their order away: KeptLibrary).
            _records.value[key]?.let { g -> put(_records.value + (key to g.copy(order = listOf(t.id) + (g.order - t.id)))) }
            counted(key)
        }
    }
}

/**
 * Why [song] is on the phone, or is coming to it, in a person's words (offline audit
 * 2026-12-20, OM-11: a song kept with a playlist offered "Keep on the phone" in its own menu,
 * and nothing said why it was there): "On this phone with the playlist Flight." [names]:
 * the kept groups' names by key (KeptGroups.list).
 */
fun keptReason(song: KeptSong, names: Map<String, String>): String {
    if (song.state == KeptState.Failed) return "Couldn't be kept. " + (song.why ?: "It could not be fetched.")
    val withs = song.groups.filter { it != KEPT_ALONE }.sortedBy { groupKind(it) }.map { key ->
        val name = names[key]?.takeIf { it.isNotBlank() }
        when (groupKind(key)) {
            GROUP_LIKED -> "your liked songs"
            GROUP_ALBUM -> if (name != null) "the album $name" else "its album"
            else -> if (name != null) "the playlist $name" else "a playlist"
        }
    }
    val parts = listOfNotNull(
        "on its own".takeIf { KEPT_ALONE in song.groups },
        withs.takeIf { it.isNotEmpty() }?.let { w -> "with " + (if (w.size == 1) w[0] else w.dropLast(1).joinToString(", ") + " and " + w.last()) },
    )
    val where = if (song.state == KeptState.Kept) "On this phone" else "Coming to this phone"
    return when (parts.size) {
        0 -> "$where."
        1 -> if (parts[0].startsWith("with")) "$where ${parts[0]}." else "$where, ${parts[0]}."
        else -> "$where, ${parts[0]} and ${parts[1]}."
    }
}
