package tv.roxy.tv.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File

/**
 * What a profile searched the music for on this phone, as YouTube Music keeps it (the
 * owner, 2026-12-16: "search should have recently searched like yt music has"): the words
 * searched, and the songs, albums and artists opened from what they found, the latest
 * first. Kept on the phone, a file a profile; a search counts when it was meant (the
 * keyboard's search key, or something found was opened or played), never at every letter
 * typed.
 */
@Serializable
data class RecentSearch(
    val words: List<String> = emptyList(),
    val opened: List<RecentItem> = emptyList(),
) {
    /** [searched] put first (one that was there moves up: capitals and spaces do not make another). */
    fun searched(searched: String): RecentSearch {
        val w = searched.trim().replace(Regex("\\s+"), " ")
        if (w.isEmpty()) return this
        return copy(words = (listOf(w) + words.filterNot { it.equals(w, ignoreCase = true) }).take(KEPT))
    }

    /** [item] put first (one that was there moves up). */
    fun opened(item: RecentItem): RecentSearch =
        copy(opened = (listOf(item) + opened.filterNot { it.kind == item.kind && it.id == item.id }).take(KEPT))

    fun withoutWords(gone: String) = copy(words = words.filterNot { it == gone })
    fun withoutItem(gone: RecentItem) = copy(opened = opened.filterNot { it.kind == gone.kind && it.id == gone.id })

    val isEmpty: Boolean get() = words.isEmpty() && opened.isEmpty()

    companion object {
        /** How many of each are kept. */
        const val KEPT = 12
    }
}

/** A song, an album or an artist opened from a search, as it was shown. */
@Serializable
data class RecentItem(
    /** "track", "album" or "artist". */
    val kind: String,
    val id: String,
    val title: String,
    /** Under the title: the artist (of a song, an album); nothing (of an artist). */
    val subtitle: String = "",
    val art: String? = null,
)

/** The profiles' recent searches on this phone, a file each in [dir]. */
class RecentSearches(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun fileOf(profile: String) = File(dir, profile.filter { it.isLetterOrDigit() || it == '-' } + ".json")

    /** The profile's (nothing for none, or a file that cannot be read). Reads the disk: off the main thread. */
    fun read(profile: String?): RecentSearch {
        if (profile.isNullOrEmpty()) return RecentSearch()
        val f = fileOf(profile)
        if (!f.exists()) return RecentSearch()
        return try {
            json.decodeFromString(RecentSearch.serializer(), f.readText())
        } catch (e: Exception) {
            Timber.w(e, "music: the recent searches could not be read")
            RecentSearch()
        }
    }

    /** Keeps the profile's. Writes the disk: off the main thread. */
    fun write(profile: String?, recent: RecentSearch) {
        if (profile.isNullOrEmpty()) return
        writeWhole(fileOf(profile), json.encodeToString(RecentSearch.serializer(), recent), sync = false)
    }
}
