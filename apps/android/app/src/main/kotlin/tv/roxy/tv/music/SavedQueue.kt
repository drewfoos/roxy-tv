package tv.roxy.tv.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import tv.roxy.tv.api.MusicTrack
import java.io.File

/** Where the player stood in its queue: the song's place in it and the place in the song. */
@Serializable
data class QueuePlace(val index: Int = 0, val positionMs: Long = 0)

/** The queue as it is kept: its songs, where the player stood, and whose it is. */
data class SavedQueue(val profileId: String?, val tracks: List<MusicTrack>, val place: QueuePlace)

@Serializable
private data class QueueSongs(val profileId: String? = null, val tracks: List<MusicTrack> = emptyList())

/**
 * The queue on disk, so that it is still there when the app is opened again: paused, where
 * it stood. Two files, because they change at different paces: the songs (rewritten when
 * the queue itself changes; hundreds of songs are hundreds of kilobytes) and the place in
 * them (rewritten at every song and every few seconds of one; a few bytes).
 *
 * A queue is a profile's: another profile on the same phone does not get it back.
 */
class QueueFiles(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val songs = File(dir, "music-queue.json")
    private val place = File(dir, "music-queue-at.json")

    @Synchronized fun saveSongs(profileId: String?, tracks: List<MusicTrack>, at: QueuePlace) {
        write(songs, json.encodeToString(QueueSongs.serializer(), QueueSongs(profileId, tracks)))
        savePlace(at)
    }

    @Synchronized fun savePlace(at: QueuePlace) = write(place, json.encodeToString(QueuePlace.serializer(), at))

    /** The queue that was kept for [profileId], or null: none, another profile's, or files that cannot be read. */
    @Synchronized fun read(profileId: String?): SavedQueue? {
        val kept = runCatching { json.decodeFromString(QueueSongs.serializer(), songs.readText()) }.getOrNull() ?: return null
        if (kept.tracks.isEmpty() || kept.profileId != profileId) return null
        val at = runCatching { json.decodeFromString(QueuePlace.serializer(), place.readText()) }.getOrDefault(QueuePlace())
        // A place past the end (the files are written apart) is the queue's first song.
        val index = at.index.takeIf { it in kept.tracks.indices } ?: return SavedQueue(kept.profileId, kept.tracks, QueuePlace())
        return SavedQueue(kept.profileId, kept.tracks, QueuePlace(index, at.positionMs.coerceAtLeast(0)))
    }

    /** The player was emptied: nothing comes back at the next start. */
    @Synchronized fun forget() {
        songs.delete()
        place.delete()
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
