package tv.roxy.tv.listen

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import timber.log.Timber
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenItemPage
import tv.roxy.tv.api.ListenPlace
import tv.roxy.tv.api.PlaceSaid

/** A place as this phone knows it. [at]: when that was; [told]: the server has it (or said it). */
@Serializable data class KeptPlace(val positionMs: Long, val ofMs: Long = 0, val at: Long = 0, val finished: Boolean = false, val told: Boolean = false)

/** What was in the player, whole: it is there again at the next start, with the server away too. */
data class KeptLast(val item: ListenItemPage, val positionMs: Long = 0, val at: Long = 0)

/**
 * Where a profile is in what it hears: every place is written here first, and is marked as
 * told when the server has taken it. Several items may wait to be told (a flight: three
 * episodes), each with its own. What the server said of places is written here as well, so a
 * copy on the phone goes on from the right one with the server away. And what was in the
 * player last.
 *
 * All of it on the main thread; the writing itself is the system's to do.
 */
class ListenPlaces(
    private val kept: SharedPreferences,
    /** The page of what was in the player last, in a file of its own: a place is written every few seconds, and a page of a hundred chapters is not to be written with it. */
    private val pages: SharedPreferences,
    private val profile: () -> String?,
    private val tell: suspend (id: String, said: PlaceSaid, profileId: String) -> ListenPlace,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private fun key(profileId: String, id: String) = "place:$profileId:$id"

    /** Written down: [id] stands at [p], which the server has not said yes to. */
    fun write(id: String, p: KeptPlace) {
        val mine = profile() ?: return
        kept.edit { putString(key(mine, id), json.encodeToString(KeptPlace.serializer(), p)) }
    }

    /** What the server has not been told of [id]; null: it knows all there is. */
    fun of(id: String): KeptPlace? = known(id)?.takeIf { !it.told }

    /** The last place known of [id], told or not. */
    fun known(id: String): KeptPlace? = profile()?.let { read(key(it, id)) }

    /** The server's word on where [item] is: known from now on, unless this phone has a later one. */
    fun learn(item: ListenItem) {
        val mine = profile() ?: return
        val was = known(item.id)
        // (Nothing begun, by the server's word: taken back on another device.)
        val p = item.place ?: run { if (was?.told == true) kept.edit { remove(key(mine, item.id)) }; return }
        val at = instantMs(p.heardAt)
        if (was != null && (!was.told || was.at >= at)) return
        kept.edit { putString(key(mine, item.id), json.encodeToString(KeptPlace.serializer(), KeptPlace(p.positionMs, p.ofMs ?: 0, at, p.finished, told = true))) }
        forgetOld()
    }

    /** The told ones are not kept for ever: the oldest go once there are many. */
    private fun forgetOld() {
        val all = kept.all.keys.filter { it.startsWith("place:") }
        if (all.size <= MOST_KNOWN) return
        val old = all.mapNotNull { k -> read(k)?.takeIf { it.told }?.let { k to it.at } }.sortedBy { it.second }.take(all.size - MOST_KNOWN * 3 / 4)
        kept.edit { for ((k, _) in old) remove(k) }
    }

    private fun read(key: String): KeptPlace? = kept.getString(key, null)?.let { runCatching { json.decodeFromString(KeptPlace.serializer(), it) }.getOrNull() }

    /** The server has the place of [id] that was written at [at]: nothing waits, unless another was written since. */
    fun told(profileId: String, id: String, at: Long) {
        val waits = read(key(profileId, id)) ?: return
        if (!waits.told && waits.at <= at) kept.edit { putString(key(profileId, id), json.encodeToString(KeptPlace.serializer(), waits.copy(told = true))) }
    }

    /** [id] is marked, or begun anew, by hand: what waited of it is no longer so. */
    fun drop(id: String) { profile()?.let { mine -> kept.edit { remove(key(mine, id)) } } }

    private val telling = Mutex()

    /**
     * Tells the server what it has not heard yet, [only] of one item or all of the profile's.
     * Each goes with how long ago it was: where something later is known there, that stays.
     * A place the server refuses for good (its item is gone) is let go of. True: all of it is told.
     */
    suspend fun tellUnsent(only: String? = null): Boolean = telling.withLock {
        val mine = profile() ?: return false
        val head = "place:$mine:"
        var all = true
        for (key in kept.all.keys.filter { it.startsWith(head) && (only == null || it == head + only) }) {
            val p = read(key)?.takeIf { !it.told } ?: continue
            try {
                tell(key.removePrefix(head), PlaceSaid(p.positionMs, p.ofMs, finished = true.takeIf { p.finished }, agoMs = (now() - p.at).coerceAtLeast(0)), mine)
                told(mine, key.removePrefix(head), p.at)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                Timber.i("listen: a place was refused (%d)", e.code)
                if (e.code == 404 || e.code == 400) kept.edit { remove(key) } else all = false
            } catch (e: Exception) {
                Timber.i("listen: a place still waits (%s)", e.message)
                return false // (the server is away: the others wait with it)
            }
        }
        return all
    }

    /** What was in the player last, for the profile in use, and where it stood. */
    var last: KeptLast?
        get() {
            val mine = profile() ?: return null
            val page = pages.getString(mine, null)?.let { runCatching { json.decodeFromString(ListenItemPage.serializer(), it) }.getOrNull() } ?: return null
            val p = read("last:$mine")
            return KeptLast(page, p?.positionMs ?: 0, p?.at ?: 0)
        }
        set(value) {
            val mine = profile() ?: return
            if (value == null) {
                written = null
                pages.edit { remove(mine) }
                kept.edit { remove("last:$mine") }
                return
            }
            if (written != value.item) {
                written = value.item
                pages.edit { putString(mine, json.encodeToString(ListenItemPage.serializer(), value.item)) }
            }
            kept.edit { putString("last:$mine", json.encodeToString(KeptPlace.serializer(), KeptPlace(value.positionMs, at = value.at))) }
        }
    private var written: ListenItemPage? = null

    companion object {
        private const val MOST_KNOWN = 400
        internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
    }
}
