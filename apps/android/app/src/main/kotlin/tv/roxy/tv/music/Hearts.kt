package tv.roxy.tv.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * The hearts pressed on this phone, as the web keeps them (apps/web/src/music/Parts.tsx,
 * `useFavorite`): a press shows at once, in every place that draws that song, album or
 * artist, and is then told to the server.
 *
 * A list read before the press still says the old thing, so the pressed word wins over
 * what a list was loaded with. But not for ever: it wins until an answer that was ASKED
 * FOR after the press was saved says otherwise, and then the server's word is taken (a
 * like taken back on another device stayed a like here, whatever was read). [tick] is
 * the count that puts a question and a saving in order.
 *
 * A heart the server did not take goes back, and is SAID ([notSaved]: the app tells its
 * shells, which say it where the person is): it went back with only a log line before, from
 * the row, the song's menu, the notification and the car alike (error audit 2026-12-20,
 * PM-1, TV-14). Whatever says the press was done says so once it was ([toggle]'s saved).
 *
 * They are a profile's: [forget] when the profile is another.
 * Everything here is called on the main thread.
 */
class Hearts(
    private val scope: CoroutineScope,
    /** A press of [kind] meant to make it [on] was not saved, because of the failure given: it went back, and this says so. */
    private val notSaved: (kind: String, on: Boolean, e: Throwable) -> Unit = { _, _, _ -> },
    private val save: suspend (kind: String, id: String, on: Boolean) -> Unit,
) {
    /** [saved]: when the server had it ([tick]); null while it is being told. */
    private class Mark(var on: Boolean, var saved: Long?)

    private val marks = HashMap<String, Mark>()
    private var ticks = 0L

    private val _version = MutableStateFlow(0)

    /** Grows whenever a heart may show otherwise: what draws hearts reads it. */
    val version: StateFlow<Int> = _version

    /** A count that grows with every question put to the server and every answer taken note of: which of two words about the same thing is the later. */
    fun tick(): Long = ++ticks

    /** Whether it is a favourite: what was pressed here since, else what its list was [loaded] with. */
    fun isOn(kind: String, id: String, loaded: Boolean): Boolean = marks["$kind:$id"]?.on ?: loaded

    /**
     * The heart of [kind] [id] is pressed: shown at once, then told to the server. Not saved,
     * it goes back to what it was (unless it was pressed again since), and that is said
     * ([notSaved], then [failed]). [saved]: once the server has it, for what says it was done.
     */
    fun toggle(kind: String, id: String, loaded: Boolean, saved: (() -> Unit)? = null, failed: ((Throwable) -> Unit)? = null) {
        val key = "$kind:$id"
        val before = marks[key]
        val was = before?.on ?: loaded
        val mine = Mark(!was, null)
        marks[key] = mine
        _version.value++
        scope.launch {
            try {
                save(kind, id, mine.on)
                mine.saved = tick()
                saved?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.i("music: a heart was not saved (%s)", e.message)
                // Pressed again since: that press is the one that counts, and its own saving says how it went.
                if (marks[key] !== mine) return@launch
                marks[key] = before ?: Mark(was, tick())
                _version.value++
                notSaved(kind, mine.on, e)
                failed?.invoke(e)
            }
        }
    }

    /**
     * Rows of an answer that was asked for at [asked]: where the answer is the later word
     * (asked after a press here was saved), it is the server's that counts from now on.
     */
    fun seen(asked: Long, kind: String, rows: List<Pair<String, Boolean>>) {
        if (marks.isEmpty()) return
        var changed = false
        for ((id, favorite) in rows) {
            val mark = marks["$kind:$id"] ?: continue
            val saved = mark.saved ?: continue
            if (asked < saved) continue // asked before the press was saved: the older word
            if (mark.on != favorite) changed = true
            mark.on = favorite
        }
        if (changed) _version.value++
    }

    /** The profile is another (or nobody is signed in): what was pressed was the other's. */
    fun forget() {
        if (marks.isEmpty()) return
        marks.clear()
        _version.value++
    }
}

/** What a heart that was not saved failed to do, as the first half of its words (SaveFailures): "Couldn't add it to your liked songs". */
fun heartNotSaved(kind: String, on: Boolean): String {
    val list = when (kind) { "album" -> "liked albums"; "artist" -> "liked artists"; else -> "liked songs" }
    return if (on) "Couldn't add it to your $list" else "Couldn't take it from your $list"
}
