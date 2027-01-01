package dev.jdtech.mpv

import android.content.Context
import android.os.Looper
import android.view.Surface
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A stand-in for the player library's class of this name, for unit tests only. The real one
 * (in the AAR, app/libs) loads native code when it is first touched, which no unit test has;
 * a class of the same name among the tests is found before the AAR's, so MpvPlayer and
 * PlayerSession run here against this one. It has the real class's methods (MpvStandInTest
 * holds the two side by side) and does what the player needs of mpv to be told apart from
 * nothing: properties that are kept and reported to observers from a thread of its own (as
 * libmpv's event thread does, under the observers' lock), a file that "loads" with a few
 * tracks, and a record of every call with the thread that made it.
 *
 * What a test looks at: [calls] (and [onMain]), [say] to make mpv report something, [hold]
 * for an mpv whose core is busy and answers nothing meanwhile, [settle] to wait for the
 * events on their way.
 */
@Suppress("unused", "UNUSED_PARAMETER", "MemberVisibilityCanBePrivate")
class MPVLib private constructor() {
    /** One call into mpv: its kind (get, set, command, option, surface, start, end), what it named, and who made it. */
    class Call(val kind: String, val name: String, val value: Any?, val thread: String, val main: Boolean) {
        override fun toString() = "$kind $name" + (if (value != null) "=$value" else "") + " [$thread]"
    }

    companion object {
        /** Every stand-in made in this JVM, newest last. */
        val made = CopyOnWriteArrayList<MPVLib>()

        @JvmStatic
        fun create(context: Context): MPVLib? = MPVLib().also { made += it; it.note("start", "create", null) }

        fun newest(): MPVLib = made.last()
    }

    val calls = CopyOnWriteArrayList<Call>()
    /** The calls the main thread made, but for the making of the player ([create]). */
    val onMain: List<Call> get() = calls.filter { it.main && it.name != "create" }
    fun sets(name: String): List<Any?> = calls.filter { it.kind == "set" && it.name == name }.map { it.value }
    /** The sets and commands and surface calls in the order mpv got them, as "name=value" (a command by its first word). */
    fun told(): List<String> = calls.filter { it.kind in setOf("set", "command", "surface") }.map { if (it.kind == "set") "${it.name}=${it.value}" else it.name }

    private fun note(kind: String, name: String, value: Any?) {
        val main = runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)
        calls += Call(kind, name, value, Thread.currentThread().name, main)
    }

    private val observers = mutableListOf<EventObserver>()
    private val logObservers = mutableListOf<LogObserver>()
    private val props = ConcurrentHashMap<String, Any>()
    private val observed = ConcurrentHashMap<String, Int>()
    private val events = LinkedBlockingQueue<() -> Unit>()
    @Volatile private var thread: Thread? = null
    @Volatile private var alive = true
    @Volatile var destroyed = false; private set
    @Volatile var initialised = false; private set
    /**
     * What a file does, step by step, for tests of the moments between two states: told of
     * every command and set in place of the quick answers below (tv.roxy.tv.player.SlowMpv).
     */
    interface Core {
        fun command(cmd: List<String>)
        fun set(name: String, value: Any)
    }
    @Volatile var core: Core? = null
    /** While set, mpv's core is busy: every call into it waits until the latch opens. */
    @Volatile private var held: CountDownLatch? = null

    /** The tracks of the file that is loaded, as mpv lists them (id, type and what a test gives them). */
    val tracks = CopyOnWriteArrayList<MutableMap<String, Any>>()
    /** What a `loadfile` loads: a film with one sound track and one subtitle track, unless a test says otherwise. */
    @Volatile var nextTracks: List<Map<String, Any>> = listOf(
        mapOf("id" to 1, "type" to "video", "codec" to "h264"),
        mapOf("id" to 1, "type" to "audio", "codec" to "aac", "lang" to "jpn", "demux-channel-count" to 2, "demux-samplerate" to 48000),
        mapOf("id" to 1, "type" to "sub", "codec" to "ass", "lang" to "eng", "title" to "Dialogue"),
    )
    @Volatile var loads = 0; private set
    /** The next this many `loadfile`s are refused by the server (see [refusal]): they end without opening. */
    @Volatile var refuseLoads = 0
    /** A file that loads shows nothing yet: no playback-restart, as mpv says none before the first picture (the test sends it). */
    @Volatile var holdsPicture = false
    /** What mpv's log says of a refused open. */
    @Volatile var refusal = "http: HTTP error 401 Unauthorized"

    init {
        props["pause"] = false; props["idle-active"] = true; props["core-idle"] = true; props["mute"] = false
        props["speed"] = 1.0; props["panscan"] = 0.0; props["eof-reached"] = false; props["seeking"] = false; props["paused-for-cache"] = false
    }

    /** mpv's core is busy from now until [release]: every call into it waits. */
    fun hold() { held = CountDownLatch(1) }
    fun release() { held?.countDown(); held = null }
    private fun core() {
        val latch = held ?: return
        // The main thread must never be the one that waits (a test that makes it wait fails here, and does not hang).
        if (runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)) {
            if (!latch.await(1, TimeUnit.SECONDS)) throw AssertionError("the main thread called into mpv and waited for it while its core was busy")
        } else latch.await(30, TimeUnit.SECONDS)
    }

    // ---- a stream opened beside the one that plays (`open-ahead`, our mpv/0022) ----

    /** The one there is: read from [from] on, its keyframes at [firstKey] and every [gop] seconds after it. */
    class Ahead(val url: String, val from: Double, val firstKey: Double, val gop: Double, @Volatile var held: Double)
    @Volatile var ahead: Ahead? = null; private set
    /** Every address one was asked for of. */
    val aheads = CopyOnWriteArrayList<String>()
    /** How much of one is here as soon as it is asked for (0: it opens, 20: all mpv reads of it; below 0: it cannot be opened). */
    @Volatile var aheadHolds = 20.0
    /** The last `loadfile` went on with what was opened beside. */
    @Volatile var tookAhead = false; private set

    /** [seconds] of it are here (below 0: it could not be opened). */
    fun aheadHas(seconds: Double) { ahead?.held = seconds; sayAhead() }

    private fun askAhead(url: String, start: Double?) {
        val from = start ?: url.substringAfter("start=", "0").substringBefore('&').toDouble()
        aheads += url
        // (A file is read from the keyframe before the place it is asked for at: one every 5 s.)
        ahead = Ahead(url, from, if (start == null) from else kotlin.math.floor(start / 5) * 5, if (start == null) 10.0 else 5.0, aheadHolds)
        sayAhead()
    }

    private fun sayAhead() {
        val a = ahead
        val at = props["time-pos"] as? Double
        val keys = if (a == null || a.held <= 0) emptyList() else generateSequence(a.firstKey) { it + a.gop }.takeWhile { it <= a.from + a.held }.toList()
        for ((name, v) in listOf("open-ahead" to a?.held, "open-ahead-last" to at?.let { p -> keys.lastOrNull { it <= p } }, "open-ahead-next" to at?.let { p -> keys.firstOrNull { it > p } }))
            if (props[name] != v) { if (v == null) props.remove(name) else props[name] = v; report(name) }
    }

    // ---- what a test makes mpv do ----

    /** mpv's [name] becomes [value] (null: not available), and its observers hear of it. */
    fun say(name: String, value: Any?) {
        if (value == null) props.remove(name) else props[name] = value
        report(name)
        if (name == "time-pos" && ahead != null) sayAhead()
    }

    /** What mpv's [name] is now, for a test. */
    fun now(name: String): Any? = props[name]

    /** The file's tracks as [nextTracks] has them, each kind opened on what the options ask, as mpv opens them. */
    fun openTracks() {
        tracks.clear()
        for (t in nextTracks) tracks += t.toMutableMap().also { m ->
            val asked = props[when (m["type"]) { "audio" -> "aid"; "sub" -> "sid"; else -> "vid" }]?.toString()
            m["selected"] = when (asked) { "no" -> false; null, "auto" -> m["type"] != "sub" && m["id"] == 1; else -> asked == m["id"].toString() }
        }
        report("track-list")
    }

    fun send(id: Int) = events.put { synchronized(observers) { for (o in observers.toList()) o.event(id) } }
    fun log(prefix: String, level: Int, text: String) = events.put { synchronized(logObservers) { for (o in logObservers.toList()) o.logMessage(prefix, level, text) } }

    /** Waits until every event on its way has been heard. (The app ends a player on a thread of its own, perhaps just now: nobody hears anything then.) */
    fun settle() {
        val done = CountDownLatch(1)
        events.put { done.countDown() }
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done.await(20, TimeUnit.MILLISECONDS)) {
            if (!alive && thread?.isAlive != true) return
            check(System.nanoTime() < until) { "the stand-in's events did not settle" }
        }
    }

    private fun tracksText(): String = JsonArray(tracks.map { t -> JsonObject(t.mapValues { (_, v) -> when (v) { is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) } }) }).toString()

    private fun report(name: String) {
        val format = observed[name] ?: return
        events.put {
            val v = if (name == "track-list") tracksText() else props[name]
            synchronized(observers) {
                for (o in observers.toList()) when {
                    v == null -> o.eventProperty(name)
                    format == MpvFormat.MPV_FORMAT_FLAG -> o.eventProperty(name, v as Boolean)
                    format == MpvFormat.MPV_FORMAT_INT64 -> o.eventProperty(name, (v as Number).toLong())
                    format == MpvFormat.MPV_FORMAT_DOUBLE -> o.eventProperty(name, (v as Number).toDouble())
                    format == MpvFormat.MPV_FORMAT_STRING -> o.eventProperty(name, v.toString())
                    else -> o.eventProperty(name)
                }
            }
        }
    }

    private fun select(type: String, id: Int) {
        for (t in tracks) if (t["type"] == type) t["selected"] = (t["id"] == id)
        report("track-list")
    }

    // ---- the library's own methods ----

    fun init() {
        note("start", "init", null)
        initialised = true
        thread = Thread({ while (alive) runCatching { events.take()() } }, "stand-in mpv events").apply { isDaemon = true; start() }
    }

    fun destroy() {
        note("end", "destroy", null)
        core()
        check(!destroyed) { "destroyed twice" }
        alive = false
        events.put {}
        thread?.join(5_000)
        destroyed = true
    }

    fun attachSurface(surface: Surface) { note("surface", "attach", null); core() }
    fun detachSurface() { note("surface", "detach", null); core() }
    fun attachOsdSurface(surface: Surface) { note("surface", "attach-osd", null); core() }
    fun detachOsdSurface() { note("surface", "detach-osd", null); core() }

    fun command(cmd: Array<String>) {
        check(!destroyed) { "command after destroy: ${cmd.firstOrNull()}" }
        note("command", cmd.firstOrNull().orEmpty(), cmd.toList())
        core()
        if (cmd.firstOrNull() == "open-ahead") { if (cmd[1].isEmpty()) { ahead = null; sayAhead() } else askAhead(cmd[1], cmd.getOrNull(2)?.toDouble()); return }
        if (cmd.firstOrNull() == "loadfile") { tookAhead = ahead?.let { it.url == cmd[1] && it.held > 0 } == true; ahead = null; sayAhead() }
        // (A subtitle file is added here for a test's own core too: it has nothing to do with the file's moments.)
        if (cmd.firstOrNull() != "sub-add") core?.let { if (cmd.firstOrNull() == "loadfile") loads++; it.command(cmd.toList()); return }
        when (cmd.firstOrNull()) {
            "loadfile" -> {
                loads++
                // A server that refuses the open: mpv says so in its log, and the file ends unopened.
                if (refuseLoads > 0) {
                    refuseLoads--
                    send(MpvEvent.MPV_EVENT_START_FILE)
                    log("ffmpeg", MpvLogLevel.MPV_LOG_LEVEL_WARN, refusal)
                    send(MpvEvent.MPV_EVENT_END_FILE)
                    return
                }
                send(MpvEvent.MPV_EVENT_START_FILE)
                openTracks()
                props["idle-active"] = false; props["core-idle"] = false
                props["time-pos"] = props["start"]?.toString()?.toDoubleOrNull() ?: 0.0
                props["duration"] = 1440.0
                props["container-fps"] = 23.976
                report("idle-active"); report("duration")
                send(MpvEvent.MPV_EVENT_FILE_LOADED)
                report("time-pos"); report("core-idle"); report("container-fps")
                if (!holdsPicture) send(MpvEvent.MPV_EVENT_PLAYBACK_RESTART)
            }
            "stop" -> { props["idle-active"] = true; props.remove("time-pos"); send(MpvEvent.MPV_EVENT_END_FILE); report("idle-active"); report("time-pos") }
            "seek" -> {
                val by = cmd.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                props["time-pos"] = if (cmd.getOrNull(2)?.startsWith("absolute") == true) by else ((props["time-pos"] as? Double) ?: 0.0) + by
                send(MpvEvent.MPV_EVENT_SEEK); report("time-pos"); send(MpvEvent.MPV_EVENT_PLAYBACK_RESTART)
            }
            "sub-add" -> {
                tracks += mutableMapOf("id" to (tracks.count { it["type"] == "sub" } + 1), "type" to "sub", "codec" to "subrip", "external" to true, "title" to (cmd.getOrNull(3) ?: ""), "lang" to (cmd.getOrNull(4) ?: ""), "selected" to false)
                report("track-list")
            }
        }
    }

    fun setOptionString(name: String, value: String): Int { note("option", name, value); props[name] = value; return 0 }

    private fun get(name: String): Any? {
        check(!destroyed) { "read after destroy: $name" }
        note("get", name, null)
        core()
        return if (name == "track-list") tracksText() else props[name]
    }

    private fun set(name: String, value: Any) {
        check(!destroyed) { "set after destroy: $name" }
        note("set", name, value)
        core()
        props[name] = value
        when (name) {
            "sid" -> select("sub", (value as? Number)?.toInt() ?: 0)
            "aid" -> select("audio", (value as? Number)?.toInt() ?: 0)
            "vid" -> select("video", if (value == "no") 0 else 1)
        }
        report(name)
        core?.set(name, value)
    }

    fun getPropertyInt(property: String): Int? = (get(property) as? Number)?.toInt()
    fun setPropertyInt(property: String, value: Int) = set(property, value)
    fun getPropertyDouble(property: String): Double? = (get(property) as? Number)?.toDouble()
    fun setPropertyDouble(property: String, value: Double) = set(property, value)
    fun getPropertyBoolean(property: String): Boolean? = get(property) as? Boolean
    fun setPropertyBoolean(property: String, value: Boolean) = set(property, value)
    fun getPropertyString(property: String): String? = get(property)?.toString()
    fun setPropertyString(property: String, value: String) = set(property, value)

    fun observeProperty(property: String, format: Int) {
        note("start", "observe", property)
        observed[property] = format
        report(property) // libmpv reports each once when it is asked to
    }

    fun addObserver(o: EventObserver) { synchronized(observers) { observers.add(o) } }
    fun removeObserver(o: EventObserver) { synchronized(observers) { observers.remove(o) } }
    fun addLogObserver(o: LogObserver) { synchronized(logObservers) { logObservers.add(o) } }
    fun removeLogObserver(o: LogObserver) { synchronized(logObservers) { logObservers.remove(o) } }

    // The real class's own dispatchers (its native code calls them): here for the same shape.
    fun eventProperty(property: String, value: Long) {}
    fun eventProperty(property: String, value: Double) {}
    fun eventProperty(property: String, value: Boolean) {}
    fun eventProperty(property: String, value: String) {}
    fun eventProperty(property: String) {}
    fun event(eventId: Int) {}
    fun logMessage(prefix: String, level: Int, text: String) {}

    interface EventObserver {
        fun eventProperty(property: String)
        fun eventProperty(property: String, value: Long)
        fun eventProperty(property: String, value: Double)
        fun eventProperty(property: String, value: Boolean)
        fun eventProperty(property: String, value: String)
        fun event(eventId: Int)
    }

    interface LogObserver {
        fun logMessage(prefix: String, level: Int, text: String)
    }

    object MpvFormat {
        const val MPV_FORMAT_NONE: Int = 0
        const val MPV_FORMAT_STRING: Int = 1
        const val MPV_FORMAT_OSD_STRING: Int = 2
        const val MPV_FORMAT_FLAG: Int = 3
        const val MPV_FORMAT_INT64: Int = 4
        const val MPV_FORMAT_DOUBLE: Int = 5
        const val MPV_FORMAT_NODE: Int = 6
        const val MPV_FORMAT_NODE_ARRAY: Int = 7
        const val MPV_FORMAT_NODE_MAP: Int = 8
        const val MPV_FORMAT_BYTE_ARRAY: Int = 9
    }

    object MpvEvent {
        const val MPV_EVENT_NONE: Int = 0
        const val MPV_EVENT_SHUTDOWN: Int = 1
        const val MPV_EVENT_LOG_MESSAGE: Int = 2
        const val MPV_EVENT_GET_PROPERTY_REPLY: Int = 3
        const val MPV_EVENT_SET_PROPERTY_REPLY: Int = 4
        const val MPV_EVENT_COMMAND_REPLY: Int = 5
        const val MPV_EVENT_START_FILE: Int = 6
        const val MPV_EVENT_END_FILE: Int = 7
        const val MPV_EVENT_FILE_LOADED: Int = 8
        const val MPV_EVENT_IDLE: Int = 11
        const val MPV_EVENT_TICK: Int = 14
        const val MPV_EVENT_CLIENT_MESSAGE: Int = 16
        const val MPV_EVENT_VIDEO_RECONFIG: Int = 17
        const val MPV_EVENT_AUDIO_RECONFIG: Int = 18
        const val MPV_EVENT_SEEK: Int = 20
        const val MPV_EVENT_PLAYBACK_RESTART: Int = 21
        const val MPV_EVENT_PROPERTY_CHANGE: Int = 22
        const val MPV_EVENT_QUEUE_OVERFLOW: Int = 24
        const val MPV_EVENT_HOOK: Int = 25
    }

    object MpvLogLevel {
        const val MPV_LOG_LEVEL_NONE: Int = 0
        const val MPV_LOG_LEVEL_FATAL: Int = 10
        const val MPV_LOG_LEVEL_ERROR: Int = 20
        const val MPV_LOG_LEVEL_WARN: Int = 30
        const val MPV_LOG_LEVEL_INFO: Int = 40
        const val MPV_LOG_LEVEL_V: Int = 50
        const val MPV_LOG_LEVEL_DEBUG: Int = 60
        const val MPV_LOG_LEVEL_TRACE: Int = 70
    }
}
