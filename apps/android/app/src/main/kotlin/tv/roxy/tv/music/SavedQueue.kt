package tv.roxy.tv.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Where the player stood in its queue: the song's place in it and the place in the song.
 * [of] names the writing of the queue this is a place in (QueueFiles fills it in).
 */
@Serializable
data class QueuePlace(val index: Int = 0, val positionMs: Long = 0, val of: Long = 0)

/** The queue as it is kept: whose it is, the queue itself (its order, shuffled or not), what follows its end, and where the player stood. */
data class SavedQueue(val profileId: String, val queue: PlayQueue, val repeat: Repeat, val positionMs: Long, val from: PlayedFrom? = null)

@Serializable
private data class QueueOnDisk(val queue: PlayQueue = PlayQueue(), val repeat: Repeat = Repeat.Off, val written: Long = 0, val from: PlayedFrom? = null)

/**
 * The queue on disk, so that it is still there when the app is opened again: paused, where
 * it stood. Two files, because they change at different paces: the queue (rewritten when
 * the queue itself changes; hundreds of songs are hundreds of kilobytes) and the place in
 * it (rewritten at every song and every few seconds of one; a few bytes).
 *
 * Two files are not written in one step, so each writing of the queue has a number and a
 * place says which writing it is a place in. A place left from the queue before (the app
 * was stopped between the two files) says nothing of this queue, and is not read as "the
 * sixth song, two minutes in" of songs it was never about: the queue then stands on its
 * own song, from the start.
 *
 * Each profile has its own, as on the web: a profile that comes back finds its queue,
 * whatever another played on the same phone meanwhile. (Kept as one file for whoever played
 * last, a child's hour of songs was the end of a parent's album.) With nobody chosen
 * nothing is kept.
 */
class QueueFiles(
    private val dir: File,
    /** Makes a text a file's whole content, or leaves the file as it was ([writeWhole]; [sync]: on the disk before it counts). */
    private val write: (file: File, text: String, sync: Boolean) -> Boolean = { file, text, sync -> writeWhole(file, text, sync) },
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** The number of each profile's queue as it is on disk, once written or read here. */
    private val written = HashMap<String, Long>()

    /**
     * The profiles whose queue could not be written down: what is on disk is the queue from
     * before, and where the player stands now is no place in it.
     */
    private val unwritten = HashSet<String>()

    init {
        // From a build that kept one queue for the whole phone.
        runCatching { File(dir, "music-queue.json").delete(); File(dir, "music-queue-at.json").delete() }
    }

    /** A profile's id as part of a file's name: whatever the id is made of, the name holds letters and digits only. */
    private fun name(profileId: String) = profileId.toByteArray().joinToString("") { "%02x".format(it) }
    private fun queueFile(profileId: String) = File(dir, PREFIX + name(profileId) + ".json")
    private fun placeFile(profileId: String) = File(dir, PREFIX + name(profileId) + "-at.json")

    /** Writes the queue down, and its place: [queue]'s own song, at [positionMs] of it. */
    @Synchronized fun save(profileId: String?, queue: PlayQueue, repeat: Repeat, positionMs: Long, from: PlayedFrom? = null) {
        if (profileId == null) return
        val number = kotlin.random.Random.nextLong()
        // Not written: the queue from before is still the one on disk, with its own place.
        // No place is written from here on until a queue is: with the old queue's number it
        // would be read as a place in the old queue, which is the fault the numbers are for.
        if (!write(queueFile(profileId), json.encodeToString(QueueOnDisk.serializer(), QueueOnDisk(queue, repeat, number, from)), true)) {
            unwritten += profileId
            return
        }
        unwritten -= profileId
        written[profileId] = number
        savePlace(profileId, QueuePlace(queue.index, positionMs))
    }

    @Synchronized fun savePlace(profileId: String?, at: QueuePlace) {
        if (profileId == null || profileId in unwritten) return
        val number = written[profileId] ?: onDisk(profileId)?.written ?: return
        // Written every few seconds of a song and little lost: not waited for on the disk (WholeFile.kt).
        write(placeFile(profileId), json.encodeToString(QueuePlace.serializer(), at.copy(of = number)), false)
    }

    private fun onDisk(profileId: String): QueueOnDisk? =
        runCatching { json.decodeFromString(QueueOnDisk.serializer(), queueFile(profileId).readText()) }.getOrNull()?.also { written[profileId] = it.written }

    /** The queue that was kept for [profileId], or null: none, or files that cannot be read. */
    @Synchronized fun read(profileId: String?): SavedQueue? {
        if (profileId == null) return null
        val kept = onDisk(profileId) ?: return null
        if (kept.queue.entries.isEmpty()) return null
        val at = runCatching { json.decodeFromString(QueuePlace.serializer(), placeFile(profileId).readText()) }.getOrNull()
        // No place that is this queue's (none, one that cannot be read, one of the queue
        // before, one past the end): the song the queue itself was written on, from its start.
        if (at == null || at.of != kept.written || at.index !in kept.queue.entries.indices) {
            val own = kept.queue.index.takeIf { it in kept.queue.entries.indices } ?: 0
            return SavedQueue(profileId, kept.queue.copy(index = own), kept.repeat, 0, kept.from)
        }
        return SavedQueue(profileId, kept.queue.at(at.index), kept.repeat, at.positionMs.coerceAtLeast(0), kept.from)
    }

    /** [profileId]'s player was emptied: nothing comes back at the next start. */
    @Synchronized fun forget(profileId: String?) {
        if (profileId == null) return
        written.remove(profileId)
        unwritten -= profileId
        queueFile(profileId).delete()
        placeFile(profileId).delete()
    }

    /** Nobody is signed in any more: every profile's queue goes (the next to sign in here is someone else). */
    @Synchronized fun forgetAll() {
        written.clear()
        unwritten.clear()
        dir.listFiles { f -> f.name.startsWith(PREFIX) }?.forEach { it.delete() }
    }

    private companion object {
        const val PREFIX = "music-queue-"
    }
}

/**
 * Where a song kept from earlier starts again: where it stood, but a song that had only a
 * few seconds left (or stood past its end) starts over, since "the last three seconds of
 * a song" is not where anyone left off.
 */
fun resumeAt(positionMs: Long, lengthMs: Long): Long = if (lengthMs > 0 && positionMs > lengthMs - 5_000) 0 else positionMs.coerceAtLeast(0)
