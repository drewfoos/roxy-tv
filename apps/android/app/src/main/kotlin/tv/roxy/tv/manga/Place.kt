package tv.roxy.tv.manga

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import tv.roxy.tv.api.ApiException
import java.time.Instant

// How far one is in a volume, as the server is told it (PUT /v1/manga/volumes/{id}/progress).
//
// Told a moment after the page stops turning, and at once when the reader closes. A place
// the server has not taken is kept on the phone with the time it was reached and told
// again: while the reader is open, when the server is back, and when manga is next opened.
// The server goes by that time, so an old place never undoes a newer one. The web does the
// same (apps/web/src/manga/place.ts): a change to the rules is made there too.

const val SETTLE_MS = 1_200L
const val AGAIN_FIRST_MS = 4_000L
const val AGAIN_MOST_MS = 30_000L

/** [at]: when it was reached, by this phone's clock. */
@Serializable data class Place(val page: Int, val at: Long)

/** An answer that will be the same however often it is asked: the volume is gone, or has no such page. */
private fun isFinal(t: Throwable): Boolean = t is ApiException && t.code in 400..499 && t.code !in setOf(401, 408, 429)

/**
 * The places the server has not been told of, a drawer for each profile: another one's
 * visit does not tell them as its own. A log out leaves them: they wait for that profile.
 */
class Places(
    private val kept: SharedPreferences,
    private val profile: () -> String,
    private val now: () -> Long = System::currentTimeMillis,
    /** Tells the server: volume, page, when, and whose place it is. */
    private val tell: suspend (id: String, page: Int, readAt: String, profileId: String) -> Unit,
) {
    private val shape = MapSerializer(String.serializer(), Place.serializer())
    private val telling = Mutex()

    @Synchronized private fun drawer(of: String): Map<String, Place> =
        kept.getString(of, null)?.let { runCatching { Json.decodeFromString(shape, it) }.getOrNull() }?.filterValues { it.page >= 0 }.orEmpty()

    @Synchronized internal fun put(of: String, id: String, place: Place?) {
        val all = if (place != null) drawer(of) + (id to place) else drawer(of) - id
        kept.edit { if (all.isEmpty()) remove(of) else putString(of, Json.encodeToString(shape, all)) }
    }

    /** Takes [place] away, unless a later one has come in its stead. */
    @Synchronized private fun told(of: String, id: String, place: Place) { if (drawer(of)[id]?.at == place.at) put(of, id, null) }

    /** The place of a volume the server has not been told of, if there is one. */
    fun unsent(id: String): Place? = drawer(profile())[id]

    /** Whether the server has [place] now, or will never take it. */
    private suspend fun send(of: String, id: String, place: Place): Boolean {
        try {
            tell(id, place.page, Instant.ofEpochMilli(place.at).toString(), of)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isFinal(e)) return false
        }
        told(of, id, place)
        return true
    }

    /** Tells the server the places kept from before. Quiet: what is not taken stays for the next time. */
    suspend fun tellUnsent() = telling.withLock {
        val of = profile()
        for ((id, place) in drawer(of)) if (!send(of, id, place)) break
    }

    /**
     * Reads a page that shows how far one is, once the server knows it: coming out of the
     * reader, the last page turned is still on its way.
     */
    suspend fun <T> after(read: suspend () -> T): T {
        tellUnsent()
        return read()
    }

    /**
     * Keeps one volume's place while it is read, for the profile that reads it now. [scope]
     * outlives the reader: what is told at its closing is told after it. [trouble]: told
     * whether the server has the place, when that changes.
     */
    inner class Keeper(private val id: String, private val pages: Int, private val scope: CoroutineScope, private val trouble: (notSaved: Boolean) -> Unit = {}) {
        private val of = profile()
        private var waiting: Place? = null
        private var sending = false
        private var timer: Job? = null
        private var again = AGAIN_FIRST_MS
        private var closed = false
        private var failing = false

        /** The reader is at this page. The last page is told at once: the volume is read. */
        fun reached(page: Int) {
            waiting = Place(page, now()).also { put(of, id, it) }
            later(settle(page))
        }

        private fun settle(page: Int) = if (page >= pages - 1) 0 else SETTLE_MS

        /** Tells what has not been told, now: the app is being left, or the server is back. */
        fun flush() { if (waiting != null) scope.launch { send() } }

        fun close() {
            closed = true
            timer?.cancel()
            timer = null
            flush()
        }

        private fun later(ms: Long) {
            timer?.cancel()
            timer = if (closed) null else scope.launch { delay(ms); flush() }
        }

        private suspend fun send() {
            val p = waiting ?: return
            if (sending) return
            sending = true
            val ok = try { send(of, id, p) } finally { sending = false }
            if (ok) {
                again = AGAIN_FIRST_MS
                if (waiting === p) waiting = null
                else waiting?.let { if (closed) send() else later(settle(it.page)) }
            } else if (!closed) {
                later(again)
                again = minOf(AGAIN_MOST_MS, again * 2)
            }
            if (failing == ok) {
                failing = !ok
                if (!closed) trouble(!ok)
            }
        }
    }
}
