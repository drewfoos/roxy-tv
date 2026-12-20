package tv.roxy.tv.player

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * What mpv last said of itself: the values of the properties the player observes, kept as
 * they arrive on mpv's event thread, for any thread to read without asking mpv.
 *
 * Asking is what the app's main thread must not do. A read of a property (and a set, and a
 * command) is answered by mpv's core thread at its next pause between two pieces of work:
 * while it opens a file and its output that was 211-335 ms, during an exact seek decoded
 * in software up to 392 ms, and for ever when a decoder stalls (measured, Kodi audit
 * 2026-12-19). The controls asked about sixteen things every half second on the main
 * thread, and every one of them waited. Kodi's rule is that the screen never waits for the
 * player: its player publishes its state and the screen reads what was published.
 *
 * [observed]: the properties mpv is asked to report (name to mpv's format of it). Reading
 * any other name here is a slip in the code, said in the log, and answers nothing.
 *
 * A value the app has asked mpv to take ([asked]) is what is read until mpv has it
 * ([answered]): a mute pressed shows at once, though mpv hears of it a moment later.
 *
 * mpv's track list is observed as one text (JSON, as mpv prints it) and its parts are read
 * by the names mpv gives them: `track-list/count`, `track-list/N/<field>` and, for the
 * track that plays, `current-tracks/<type>/<field>`.
 */
internal class MpvMirror(private val observed: Map<String, Int>) {
    private val said = ConcurrentHashMap<String, Any>()
    private val asked = ConcurrentHashMap<String, Any>()

    @Volatile private var tracks: List<JsonObject> = emptyList()
    /** A track asked for and not yet answered, by type ("sub", "audio"): its id (0: none) and which asking it was. */
    private val askedTracks = ConcurrentHashMap<String, Pair<Int, Long>>()
    private val askings = AtomicLong()
    private val slips = ConcurrentHashMap.newKeySet<String>()

    /** mpv's format of [name] as it is observed; null when it is not. */
    fun observedAs(name: String): Int? = observed[name]

    /** mpv said [name] is [value] now (null: it has none). An event, or a read made off the main thread. */
    fun said(name: String, value: Any?) {
        if (name == TRACKS) { tracks = parseTracks(value as? String); return }
        if (value == null) said.remove(name) else said[name] = value
    }

    /** The app asked mpv to make [name] [value]: read as that from now on. */
    fun asked(name: String, value: Any) { asked[name] = value }

    /** mpv has taken [value] for [name] (the set returned). */
    fun answered(name: String, value: Any) {
        said[name] = value
        asked.remove(name, value)
    }

    /** The app asked mpv for track [id] of [type] (0: none): that is the track that plays, to every reader, from now on. */
    fun askedTrack(type: String, id: Int): Long = askings.incrementAndGet().also { askedTracks[type] = id.coerceAtLeast(0) to it }

    /** mpv was told ([asking]); [list] is its track list as read after that. */
    fun trackAnswered(type: String, asking: Long, list: String?) {
        if (list != null) tracks = parseTracks(list)
        askedTracks.computeIfPresent(type) { _, v -> if (v.second == asking) null else v }
    }

    operator fun get(name: String): Any? = when {
        name.startsWith("track-list/") -> trackValue(name.substring("track-list/".length))
        name.startsWith("current-tracks/") -> name.substring("current-tracks/".length).let { rest ->
            playing(rest.substringBefore('/'))?.let { valueOf(it[rest.substringAfter('/', "")]) }
        }
        name in observed -> asked[name] ?: said[name]
        else -> { if (slips.add(name)) Timber.e(IllegalStateException(name), "mpv's %s is not observed: it cannot be read here", name); null }
    }

    fun string(name: String): String? = get(name) as? String
    fun long(name: String): Long? = (get(name) as? Number)?.toLong()
    fun double(name: String): Double? = (get(name) as? Number)?.toDouble()
    fun bool(name: String): Boolean? = get(name) as? Boolean

    private fun trackValue(rest: String): Any? {
        val list = tracks
        if (rest == "count") return list.size.toLong()
        val at = rest.substringBefore('/').toIntOrNull() ?: return null
        return valueOf(list.getOrNull(at)?.get(rest.substringAfter('/', "")))
    }

    /** The track of [type] that plays: the one asked for until mpv answers, else the one mpv marks as selected. */
    private fun playing(type: String): JsonObject? {
        val list = tracks
        askedTracks[type]?.let { (id, _) -> return if (id <= 0) null else list.firstOrNull { typeOf(it) == type && idOf(it) == id } }
        return list.firstOrNull { typeOf(it) == type && valueOf(it["selected"]) == true && (valueOf(it["main-selection"]) as? Long ?: 0L) == 0L }
    }

    private fun typeOf(t: JsonObject) = valueOf(t["type"]) as? String
    private fun idOf(t: JsonObject) = (valueOf(t["id"]) as? Number)?.toInt()

    private fun valueOf(e: kotlinx.serialization.json.JsonElement?): Any? {
        val p = e as? JsonPrimitive ?: return null
        if (p.isString) return p.content
        return p.booleanOrNull ?: p.longOrNull ?: p.doubleOrNull
    }

    private fun parseTracks(text: String?): List<JsonObject> {
        if (text.isNullOrEmpty()) return emptyList()
        return runCatching { (Json.parseToJsonElement(text) as JsonArray).map { it as JsonObject } }
            .onFailure { Timber.w("mpv's track list could not be read (%d characters): %s", text.length, it.message) }
            .getOrDefault(emptyList())
    }

    companion object {
        /** mpv's track list: observed as text, read by its parts (see the class). */
        const val TRACKS = "track-list"
    }
}
