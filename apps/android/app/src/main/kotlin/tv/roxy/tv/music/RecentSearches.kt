package tv.roxy.tv.music

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/**
 * The recent searches while the app runs: what the search page shows of them, and when
 * something opened from a search is put among them.
 *
 * That is once it was HAD, not when it was pressed (the owner, 2026-12-27: a song pressed
 * went to the front of the recent searches "even if the song can't play due to
 * connection"): a song when it sounds, an album or an artist when its page is there. What
 * could not be had leaves the list as it was. The app holds this and not the page, since a
 * song on a slow line can begin after the page was left.
 *
 * Everything here is called on the main thread.
 */
class SearchedMusic(
    private val files: RecentSearches,
    /** What the player is doing. */
    private val now: StateFlow<NowPlaying>,
    /** The profile in use: what is changed is its own. */
    private val profile: () -> String?,
    private val scope: CoroutineScope,
    /** Where the files are read and written: one thing after another, in the order asked. */
    private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {
    private class Held(val recent: MutableStateFlow<RecentSearch>, val read: Job)
    private val held = HashMap<String?, Held>()

    private fun heldFor(whose: String?): Held = held.getOrPut(whose) {
        val recent = MutableStateFlow(RecentSearch())
        Held(recent, scope.launch { recent.value = withContext(io) { files.read(whose) } })
    }

    /** What [whose] searched last, following every change (nothing until the file is read). */
    fun recent(whose: String?): StateFlow<RecentSearch> = heldFor(whose).recent

    /** Changes what the profile in use searched last, on the phone as well; never before what was kept is read. */
    fun change(how: (RecentSearch) -> RecentSearch) {
        val whose = profile()
        val h = heldFor(whose)
        scope.launch {
            h.read.join()
            val next = how(h.recent.value)
            if (next == h.recent.value) return@launch
            h.recent.value = next
            withContext(io) { files.write(whose, next) }
        }
    }

    /** The song pressed last, being waited for until it sounds. */
    private var sounding: Job? = null

    /** The album or artist opened last whose page is not there yet, and the profile that opened it. */
    private var opening: Pair<String?, RecentItem>? = null

    /**
     * [item] was opened from the search. A song: call it once the song is in the player. It
     * counts when it sounds, also after a wait for the server; not when the player goes on
     * to another song without it, or another is pressed.
     */
    fun opened(item: RecentItem) {
        sounding?.cancel()
        opening = null
        if (item.kind != "track") {
            opening = profile() to item
            return
        }
        sounding = scope.launch {
            val then = now.first { it.playing || it.track?.id != item.id }
            if (then.track?.id == item.id) change { it.opened(item) }
        }
    }

    /** The page of this album or artist is there with what it is about: if a search opened it, it counts. */
    fun shown(kind: String, id: String) {
        val (whose, item) = opening ?: return
        if (item.kind != kind || item.id != id) return
        opening = null
        if (whose == profile()) change { it.opened(item) }
    }
}
