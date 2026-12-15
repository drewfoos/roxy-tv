package tv.roxy.tv.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File

/** Where the player stood in its queue: the song's place in it and the place in the song. */
@Serializable
data class QueuePlace(val index: Int = 0, val positionMs: Long = 0)

/** The queue as it is kept: whose it is, the queue itself (its order, shuffled or not), what follows its end, and where the player stood. */
data class SavedQueue(val profileId: String, val queue: PlayQueue, val repeat: Repeat, val positionMs: Long)

@Serializable
private data class QueueOnDisk(val queue: PlayQueue = PlayQueue(), val repeat: Repeat = Repeat.Off)

/**
 * The queue on disk, so that it is still there when the app is opened again: paused, where
 * it stood. Two files, because they change at different paces: the queue (rewritten when
 * the queue itself changes; hundreds of songs are hundreds of kilobytes) and the place in
 * it (rewritten at every song and every few seconds of one; a few bytes).
 *
 * Each profile has its own, as on the web: a profile that comes back finds its queue,
 * whatever another played on the same phone meanwhile. (Kept as one file for whoever played
 * last, a child's hour of songs was the end of a parent's album.) With nobody chosen
 * nothing is kept.
 */
class QueueFiles(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    init {
        // From a build that kept one queue for the whole phone.
        runCatching { File(dir, "music-queue.json").delete(); File(dir, "music-queue-at.json").delete() }
    }

    /** A profile's id as part of a file's name: whatever the id is made of, the name holds letters and digits only. */
    private fun name(profileId: String) = profileId.toByteArray().joinToString("") { "%02x".format(it) }
    private fun queueFile(profileId: String) = File(dir, PREFIX + name(profileId) + ".json")
    private fun placeFile(profileId: String) = File(dir, PREFIX + name(profileId) + "-at.json")

    /** Writes the queue down, and its place: [queue]'s own song, at [positionMs] of it. */
    @Synchronized fun save(profileId: String?, queue: PlayQueue, repeat: Repeat, positionMs: Long) {
        if (profileId == null) return
        write(queueFile(profileId), json.encodeToString(QueueOnDisk.serializer(), QueueOnDisk(queue, repeat)))
        savePlace(profileId, QueuePlace(queue.index, positionMs))
    }

    @Synchronized fun savePlace(profileId: String?, at: QueuePlace) {
        if (profileId != null) write(placeFile(profileId), json.encodeToString(QueuePlace.serializer(), at))
    }

    /** The queue that was kept for [profileId], or null: none, or files that cannot be read. */
    @Synchronized fun read(profileId: String?): SavedQueue? {
        if (profileId == null) return null
        val kept = runCatching { json.decodeFromString(QueueOnDisk.serializer(), queueFile(profileId).readText()) }.getOrNull() ?: return null
        if (kept.queue.entries.isEmpty()) return null
        val at = runCatching { json.decodeFromString(QueuePlace.serializer(), placeFile(profileId).readText()) }.getOrDefault(QueuePlace())
        // A place past the end (the files are written apart) is the queue's first song.
        if (at.index !in kept.queue.entries.indices) return SavedQueue(profileId, kept.queue.at(0), kept.repeat, 0)
        return SavedQueue(profileId, kept.queue.at(at.index), kept.repeat, at.positionMs.coerceAtLeast(0))
    }

    /** [profileId]'s player was emptied: nothing comes back at the next start. */
    @Synchronized fun forget(profileId: String?) {
        if (profileId == null) return
        queueFile(profileId).delete()
        placeFile(profileId).delete()
    }

    /** Nobody is signed in any more: every profile's queue goes (the next to sign in here is someone else). */
    @Synchronized fun forgetAll() {
        dir.listFiles { f -> f.name.startsWith(PREFIX) }?.forEach { it.delete() }
    }

    private fun write(file: File, text: String) {
        // Whole or not at all: written beside the file, then put in its place.
        runCatching {
            dir.mkdirs()
            val next = File(file.path + ".new")
            next.writeText(text)
            if (!next.renameTo(file)) { file.delete(); next.renameTo(file) }
        }.onFailure { Timber.w(it, "music: the queue could not be written down") }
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
