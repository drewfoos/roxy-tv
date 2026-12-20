package tv.roxy.tv.music

import kotlinx.serialization.Serializable
import tv.roxy.tv.api.MusicTrack
import kotlin.random.Random

/**
 * A place in the queue: a song with a key of its own that stays with it wherever it is
 * moved. A song can be in a queue twice, and a row that is dragged, or the row after one
 * that was taken out, has to stay itself (the web's `entryKey`).
 */
@Serializable
data class QueueEntry(val key: Long, val track: MusicTrack)

/**
 * What a queue was started from, when it is one thing: an album, an artist or a playlist.
 * Its page's Play is then a Pause that goes on instead of starting it again from the top,
 * and its rows know which of them plays. Songs gathered otherwise (all songs, the liked
 * ones, a search, a radio) are started from nothing.
 */
@Serializable
data class PlayedFrom(val kind: String, val id: String) {
    companion object {
        fun album(id: String) = PlayedFrom("album", id)
        fun artist(id: String) = PlayedFrom("artist", id)
        fun playlist(id: String) = PlayedFrom("playlist", id)
    }
}

/** What follows a queue's last song: nothing, the queue again, or the same song again. */
@Serializable
enum class Repeat {
    Off, All, One;

    /** The mode a press on the repeat button goes to. */
    fun next(): Repeat = entries[(ordinal + 1) % entries.size]
}

/**
 * The queue: the songs in the order they will play, the one that plays (or is paused on;
 * -1 for an empty queue), and the order from before shuffle was turned on ([unshuffled]:
 * null while it is off).
 *
 * These are the rules of the web's queue (apps/web/src/music/queue.ts), kept the same so
 * that a queue behaves alike on both: read that file's comments and tests before changing
 * one here. Shuffle is done here and not by the player, so the queue on screen is the
 * order that plays and the queue kept on disk is that order too.
 *
 * Every change returns the queue after it; a queue is never changed in place.
 */
@Serializable
data class PlayQueue(val entries: List<QueueEntry> = emptyList(), val index: Int = -1, val unshuffled: List<QueueEntry>? = null, val lastKey: Long = 0) {
    val current: QueueEntry? get() = entries.getOrNull(index)
    val shuffled: Boolean get() = unshuffled != null

    /** The song at [at] plays now (the player moved on, or a row was pressed). */
    fun at(at: Int): PlayQueue = if (at in entries.indices && at != index) copy(index = at) else this

    /**
     * Shuffle turned on or off while a queue plays. On: what is still to come is shuffled,
     * what was played stays where it was. Off: the order from before, at the same song.
     */
    fun shuffle(on: Boolean, random: Random = Random.Default): PlayQueue {
        if (index < 0) return this
        if (on) {
            if (unshuffled != null) return this
            return copy(entries = entries.take(index + 1) + entries.drop(index + 1).shuffled(random), unshuffled = entries)
        }
        val before = unshuffled ?: return this
        val at = before.indexOfFirst { it.key == entries[index].key }
        // The two lists no longer hold the same entries: the order from before does not say
        // where everything goes, so the order as it is now stays.
        if (at < 0 || before.size != entries.size) return copy(unshuffled = null)
        return copy(entries = before, index = at, unshuffled = null)
    }

    /**
     * The index to play after the song ends by itself ([auto]) or Next is pressed. null:
     * nothing follows (the end of the queue with repeat off). Repeat-one holds only for a
     * song ending by itself: a press on Next always moves on.
     */
    fun nextIndex(repeat: Repeat, auto: Boolean): Int? = when {
        index < 0 -> null
        auto && repeat == Repeat.One -> index
        index + 1 < entries.size -> index + 1
        else -> if (repeat == Repeat.Off) null else 0
    }

    /** The index Previous goes to: it wraps to the end only when the queue repeats. */
    fun previousIndex(repeat: Repeat): Int? = when {
        index < 0 -> null
        index > 0 -> index - 1
        else -> if (repeat == Repeat.All) entries.lastIndex else null
    }

    /** Songs put right after the one that plays ("Play next"), or as the queue when there is none. See [added]. */
    fun playNext(tracks: List<MusicTrack>): PlayQueue = added(tracks, next = true).queue

    /** Songs put at the end ("Add to queue"). See [added]. */
    fun playLast(tracks: List<MusicTrack>): PlayQueue = added(tracks, next = false).queue

    /**
     * Songs put in the queue, each once: right after the one that plays ([next]) or at the
     * end. A song the queue holds already is MOVED there and not added again: its entry
     * leaves its place (the first one still to come, or else the last one played) and keeps
     * its key. The song that plays stays where it is. (The owner, 2026-12-20: "Play next" on
     * a song already in the queue put it in twice.) In the order from before the shuffle the
     * new ones go to the end (where else is not said) and the moved ones stay where they were.
     * The web's `addSongs` (queue.ts).
     */
    fun added(tracks: List<MusicTrack>, next: Boolean): Added {
        val once = tracks.distinctBy { it.id }
        if (once.isEmpty()) return Added(this, -1, 0, emptyList())
        if (index < 0) {
            val made = once.mapIndexed { i, t -> QueueEntry(lastKey + 1 + i, t) }
            return Added(PlayQueue(made, 0, null, lastKey + made.size), 0, made.size, emptyList())
        }
        val playing = entries[index]
        val moved = mutableListOf<Int>()
        val fresh = mutableListOf<QueueEntry>()
        val block = mutableListOf<QueueEntry>()
        var key = lastKey
        for (t in once) {
            if (t.id == playing.track.id) continue
            val at = heldAt(t.id)
            if (at >= 0) {
                moved += at
                block += entries[at]
            } else {
                val entry = QueueEntry(++key, t)
                fresh += entry
                block += entry
            }
        }
        if (block.isEmpty()) return Added(this, -1, 0, emptyList())
        val gone = moved.map { entries[it].key }.toSet()
        val rest = entries.filter { it.key !in gone }
        val now = rest.indexOfFirst { it.key == playing.key }
        val at = if (next) now + 1 else rest.size
        return Added(copy(entries = rest.take(at) + block + rest.drop(at), index = now, unshuffled = unshuffled?.plus(fresh), lastKey = key), at, block.size, moved.sorted())
    }

    /** Where the queue holds the song [id] for [added]: its first entry still to come, else its last one played; -1 for none. */
    private fun heldAt(id: String): Int {
        for (i in index + 1 until entries.size) if (entries[i].track.id == id) return i
        for (i in index - 1 downTo 0) if (entries[i].track.id == id) return i
        return -1
    }

    /**
     * What [added] did: the queue after it; the songs handed in stand together at [at]
     * ([size] of them); [moved]: where the entries that were moved stood before (in this
     * queue, ascending): the player takes those out and puts the block in.
     */
    class Added(val queue: PlayQueue, val at: Int, val size: Int, val moved: List<Int>)

    /**
     * The entry at [at] taken out. Taking out the one that plays moves on to the song that
     * followed it (the player must load another song: [Removed.changed]); the last one
     * leaves an empty queue.
     */
    fun removeAt(at: Int): Removed {
        if (at !in entries.indices) return Removed(this, false)
        val gone = entries[at]
        val left = entries.filterIndexed { i, _ -> i != at }
        if (left.isEmpty()) return Removed(PlayQueue(lastKey = lastKey), true)
        val before = unshuffled?.filter { it.key != gone.key }
        return when {
            at < index -> Removed(copy(entries = left, index = index - 1, unshuffled = before), false)
            at > index -> Removed(copy(entries = left, unshuffled = before), false)
            else -> Removed(copy(entries = left, index = index.coerceAtMost(left.lastIndex), unshuffled = before), true)
        }
    }

    class Removed(val queue: PlayQueue, val changed: Boolean)

    /**
     * The first [n] entries taken out, songs already played only (at most as many as come
     * before the one that plays): room made at the head of a queue that would grow without
     * end (autoplay). The song that plays stays the one that plays.
     */
    fun dropPlayed(n: Int): PlayQueue {
        val k = n.coerceAtMost(index)
        if (k <= 0) return this
        val gone = entries.take(k).map { it.key }.toSet()
        return copy(entries = entries.drop(k), index = index - k, unshuffled = unshuffled?.filter { it.key !in gone })
    }

    /**
     * The queue with its songs as the server has them now ([found], by id): a song that is
     * gone is left out, and the others are what the server says of them today (a heart, a
     * measured length, another cover). The song that plays stays the one that plays; when
     * it is gone itself, the queue's first song is ([Refreshed.moved]: the place in the
     * old song is no place in this one).
     */
    fun refreshed(found: Map<String, MusicTrack>): Refreshed {
        fun now(list: List<QueueEntry>) = list.mapNotNull { e -> found[e.track.id]?.let { e.copy(track = it) } }
        val left = now(entries)
        if (left.isEmpty()) return Refreshed(PlayQueue(lastKey = lastKey), true)
        val at = left.indexOfFirst { it.key == current?.key }
        return Refreshed(copy(entries = left, index = if (at < 0) 0 else at, unshuffled = unshuffled?.let(::now)), at < 0)
    }

    class Refreshed(val queue: PlayQueue, val moved: Boolean)

    /**
     * The entry at [from] moved to [to] (where it ends up). The song that plays stays the
     * song that plays, wherever it or the others go. An order made by hand is the order:
     * there is no "before shuffle" to go back to.
     */
    fun move(from: Int, to: Int): PlayQueue {
        if (from !in entries.indices || to !in entries.indices || from == to) return this
        val list = entries.toMutableList().apply { add(to, removeAt(from)) }
        val now = when {
            from == index -> to
            from < index && to >= index -> index - 1
            from > index && to <= index -> index + 1
            else -> index
        }
        return copy(entries = list, index = now, unshuffled = null)
    }

    companion object {
        /**
         * A new queue: [tracks] starting at [start]. With [shuffle] the chosen song still
         * plays first and the rest follow in a random order. Its entries are numbered on
         * from [after] (the last number of the queue before it): a row's menu left open over
         * a new queue then finds no entry of its number there, instead of another song.
         */
        fun start(tracks: List<MusicTrack>, start: Int, shuffle: Boolean = false, random: Random = Random.Default, after: Long = 0): PlayQueue {
            if (tracks.isEmpty()) return PlayQueue(lastKey = after)
            val entries = tracks.mapIndexed { i, t -> QueueEntry(after + i + 1L, t) }
            val at = start.coerceIn(entries.indices)
            val last = after + entries.size
            if (!shuffle) return PlayQueue(entries, at, null, last)
            return PlayQueue(listOf(entries[at]) + entries.filterIndexed { i, _ -> i != at }.shuffled(random), 0, entries, last)
        }
    }
}
