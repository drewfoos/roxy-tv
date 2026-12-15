package tv.roxy.tv.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File

/** Where the player stood in its queue: the song's place in it and the place in the song. */
@Serializable
data class QueuePlace(val index: Int = 0, val positionMs: Long = 0)

/** The queue as it is kept: whose it is, the queue itself (its order, shuffled or not), what follows its end, and where the player stood. */
data class SavedQueue(val profileId: String?, val queue: PlayQueue, val repeat: Repeat, val positionMs: Long)

@Serializable
private data class QueueOnDisk(val profileId: String? = null, val queue: PlayQueue = PlayQueue(), val repeat: Repeat = Repeat.Off)

/**
 * The queue on disk, so that it is still there when the app is opened again: paused, where
 * it stood. Two files, because they change at different paces: the queue (rewritten when
 * the queue itself changes; hundreds of songs are hundreds of kilobytes) and the place in
 * it (rewritten at every song and every few seconds of one; a few bytes).
 *
 * A queue is a profile's: another profile on the same phone does not get it back.
 */
class QueueFiles(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val queueFile = File(dir, "music-queue.json")
    private val placeFile = File(dir, "music-queue-at.json")

    /** Writes the queue down, and its place: [queue]'s own song, at [positionMs] of it. */
    @Synchronized fun save(profileId: String?, queue: PlayQueue, repeat: Repeat, positionMs: Long) {
        write(queueFile, json.encodeToString(QueueOnDisk.serializer(), QueueOnDisk(profileId, queue, repeat)))
        savePlace(QueuePlace(queue.index, positionMs))
    }

    @Synchronized fun savePlace(at: QueuePlace) = write(placeFile, json.encodeToString(QueuePlace.serializer(), at))

    /** The queue that was kept for [profileId], or null: none, another profile's, or files that cannot be read. */
    @Synchronized fun read(profileId: String?): SavedQueue? {
        val kept = runCatching { json.decodeFromString(QueueOnDisk.serializer(), queueFile.readText()) }.getOrNull() ?: return null
        if (kept.queue.entries.isEmpty() || kept.profileId != profileId) return null
        val at = runCatching { json.decodeFromString(QueuePlace.serializer(), placeFile.readText()) }.getOrDefault(QueuePlace())
        // A place past the end (the files are written apart) is the queue's first song.
        if (at.index !in kept.queue.entries.indices) return SavedQueue(kept.profileId, kept.queue.at(0), kept.repeat, 0)
        return SavedQueue(kept.profileId, kept.queue.at(at.index), kept.repeat, at.positionMs.coerceAtLeast(0))
    }

    /** The player was emptied: nothing comes back at the next start. */
    @Synchronized fun forget() {
        queueFile.delete()
        placeFile.delete()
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
}

/**
 * Where a song kept from earlier starts again: where it stood, but a song that had only a
 * few seconds left (or stood past its end) starts over, since "the last three seconds of
 * a song" is not where anyone left off.
 */
fun resumeAt(positionMs: Long, lengthMs: Long): Long = if (lengthMs > 0 && positionMs > lengthMs - 5_000) 0 else positionMs.coerceAtLeast(0)
