package tv.roxy.tv.music

import android.media.AudioTrack
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.data.Compat
import tv.roxy.tv.data.Session
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** A stretch of one song that came out of the loudspeaker: from second [from] of it to second [to] (both sounded), between the moments [began] and [ended] (ms). */
internal data class Sounded(val song: Int, val from: Int, var to: Int, val began: Long, var ended: Long) {
    override fun toString() = "song $song $from-$to s (${began / 1000.0}-${ended / 1000.0})"
}

/**
 * The loudspeaker: what came out of it, and when, by the test's clock. Every sample of a song
 * of [SongServer] says which song it is of and where in it, so what is HEARD is known, not only
 * what the player says of itself. (The stand-in Robolectric has takes a whole song in at once
 * and calls it played.)
 */
internal object Speaker {
    val heard = mutableListOf<Sounded>()
    /** How long it had nothing to play though it was asked to, in all (ms). */
    var gaps = 0L

    private val tracks = java.util.concurrent.CopyOnWriteArrayList<PacedAudioTrack>()
    fun opened(t: PacedAudioTrack) { if (t !in tracks) tracks += t }
    fun closed(t: PacedAudioTrack) { tracks -= t }

    fun forget() { tracks.clear(); synchronized(this) { heard.clear(); gaps = 0 } }

    /** What the open tracks have played by now is taken in (else it is when the player next asks one of them). */
    fun catchUp() = tracks.forEach { it.catchUp() }

    @Synchronized fun sounds(samples: ShortArray, at: Long, rate: Int) {
        var i = 0
        while (i < samples.size) {
            val v = samples[i].toInt()
            var j = i
            while (j < samples.size && samples[j].toInt() == v) j++
            val a = at + i * 1000L / rate
            val b = at + j * 1000L / rate
            val song = v / 1000
            val second = v % 1000
            val last = heard.lastOrNull()
            if (last != null && last.song == song && (second == last.to || second == last.to + 1) && a - last.ended <= 60) { last.to = second; last.ended = b }
            // (The player lets a song rise from silence for its first 20 ms: those samples say nothing.)
            else if (j - i >= rate / 100) heard += Sounded(song, second, second, a, b)
            i = j
        }
    }

    @Synchronized fun since(ms: Long): List<Sounded> = heard.filter { it.ended > ms }.map { it.copy() }
}

/** The player's own clock, which is the test's too (its nanoseconds were the machine's: where a song stands lagged seconds behind what was heard). */
@Implements(androidx.media3.common.util.SystemClock::class)
internal class MusicClock {
    @Implementation fun nanoTime(): Long = SystemClock.elapsedRealtimeNanos()
}

/** A track of the phone's sound output that takes what fits and plays it at its own speed, by the test's clock. */
@Implements(AudioTrack::class)
internal class PacedAudioTrack : ShadowAudioTrack() {
    @org.robolectric.annotation.RealObject lateinit var track: AudioTrack
    private val rate get() = track.sampleRate
    private var frameBytes = 2
    /** What it holds, in frames: as much as the player asked for (half a second). */
    private val capacity by lazy { org.robolectric.util.ReflectionHelpers.getField<Int>(track, "mNativeBufferSizeInBytes") / frameBytes }
    private var volume = 1f
    private val waiting = ArrayDeque<ByteArray>()
    private var waitingBytes = 0
    private var played = 0L
    private var going = false
    private var stopped = false
    private var last = 0L
    private var left = 0L // thousandths of a frame

    @Synchronized fun catchUp() {
        val now = SystemClock.elapsedRealtime()
        if (going && now > last) {
            val due = (now - last) * rate + left
            var frames = (due / 1000).toInt()
            left = due % 1000
            val has = waitingBytes / frameBytes
            if (frames > has) { Speaker.gaps += (frames - has) * 1000L / rate; frames = has }
            if (frames > 0) {
                val out = ByteBuffer.allocate(frames * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
                while (out.hasRemaining()) {
                    val chunk = waiting.removeFirst()
                    val n = minOf(chunk.size, out.remaining())
                    out.put(chunk, 0, n)
                    if (n < chunk.size) waiting.addFirst(chunk.copyOfRange(n, chunk.size))
                }
                out.flip()
                waitingBytes -= frames * frameBytes
                val samples = ShortArray(frames).also { out.asShortBuffer().get(it) }
                // (Turned all the way down, it plays and nobody hears it.)
                if (volume > 0f) Speaker.sounds(samples, last, rate)
                played += frames
            }
        }
        last = now
    }

    @Implementation protected fun native_start() { catchUp(); going = true; stopped = false; Speaker.opened(this) }
    @Implementation protected fun native_pause() { catchUp(); if (!stopped) going = false }
    /** What it holds is played out, as the phone's does: from here on only its volume can silence it, a pause does nothing. */
    @Implementation protected fun native_stop() { catchUp(); stopped = true }
    @Implementation protected fun native_setVolume(left: Float, right: Float) { catchUp(); volume = maxOf(left, right) }
    @Implementation protected fun native_release() { catchUp(); going = false; waiting.clear(); waitingBytes = 0; Speaker.closed(this) }
    @Implementation override fun flush() { catchUp(); waiting.clear(); waitingBytes = 0; played = 0; left = 0 }
    @Implementation override fun getPlaybackHeadPosition(): Int { catchUp(); return played.toInt() }
    @Implementation protected fun native_get_timestamp(out: LongArray): Int = -1
    @Implementation protected fun write(data: ByteBuffer, size: Int, mode: Int): Int {
        catchUp()
        val n = minOf(size, (capacity * frameBytes - waitingBytes).coerceAtLeast(0)) / frameBytes * frameBytes
        if (n > 0) waiting.addLast(ByteArray(n).also { data.get(it) })
        waitingBytes += n
        return n
    }
}

/**
 * A Roxy server with [count] songs (t1, t2, …), each as long as [seconds] says, whose every
 * sample says what it is a sample of ([samples] of them a second, 16 bits each). And the line to it, which can be slow, dead or gone.
 */
internal class SongServer(val count: Int, val seconds: (Int) -> Int, val samples: (Int) -> Int = { RATE }) : AutoCloseable {
    enum class Line {
        Well,
        /** Every connection is closed as it is made, and those that were open are cut. */
        Away,
        /** Nothing comes through any more, and nothing says so. */
        Dead,
    }

    @Volatile var line = Line.Well
    /** Bytes a second of the test's clock for each connection; 0: as fast as it goes. A second of a song is 16,000. */
    @Volatile var rate = 0
    /** Songs answered with this status instead. */
    val refused = ConcurrentHashMap<String, Int>()
    /** Songs whose every connection is cut as it begins. */
    val drops: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** The song's connection is cut each time this many bytes of it have come (0: not). */
    @Volatile var cutEvery = 0
    /** What a radio answers. */
    @Volatile var radio: List<Int> = emptyList()

    fun track(n: Int) = MusicTrack(id = "t$n", title = "Song $n", artist = "Artist", durationMs = seconds(n) * 1000L, container = "wav", bitrate = samples(n) * 16)
    val tracks = (1..count).map(::track)

    /** The listens the server took: the song and when. */
    val listens = CopyOnWriteArrayList<Pair<String, Long>>()
    /** What it was told plays: state and song. */
    val told = CopyOnWriteArrayList<Pair<String, String?>>()
    /** The songs asked for, with the byte each asking began at. */
    val asked = CopyOnWriteArrayList<Pair<String, Long>>()
    /** The songs asked for as conversions, with their kbit/s. */
    val lighter = CopyOnWriteArrayList<Pair<String, Int>>()

    /** Song [n] as a sound file of [rate] samples a second: 8000 is the song itself (128 kbit/s), fewer a conversion of it. */
    private fun wav(n: Int, rate: Int): ByteArray = wavs.getOrPut(n to rate) {
        val secs = seconds(n)
        val data = ByteBuffer.allocate(secs * rate * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in 0 until secs) { val v = (n * 1000 + s).toShort(); repeat(rate) { data.putShort(v) } }
        val head = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        head.put("RIFF".toByteArray()).putInt(36 + data.capacity()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(data.capacity())
        head.array() + data.array()
    }
    private val wavs = ConcurrentHashMap<Pair<Int, Int>, ByteArray>()

    private val threads = Executors.newCachedThreadPool()
    @Volatile private var closed = false
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex -> try { answer(ex) } catch (_: java.io.IOException) { } finally { ex.close() } }
        executor = threads
        start()
    }
    val url = "http://127.0.0.1:${server.address.port}"

    private fun now() = SystemClock.elapsedRealtime()

    /** Waits out a dead line; false: the connection is over. */
    private fun through(givesUpAfter: Long): Boolean {
        val since = now()
        while (line == Line.Dead && !closed) {
            if (now() - since > givesUpAfter) return false
            Thread.sleep(1)
        }
        return line == Line.Well && !closed
    }

    private fun json(ex: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
    }

    private fun answer(ex: HttpExchange) {
        val path = ex.requestURI.path
        val query = ex.requestURI.query.orEmpty().split("&").filter { "=" in it }.associate { it.substringBefore("=") to it.substringAfter("=") }
        val body = ex.requestBody.readBytes().decodeToString()
        val probe = path == "/v1/system/info"
        if (!through(if (probe) 3_000 else 30_000)) return
        val song = Regex("/v1/music/tracks/t(\\d+)/(\\w+)").matchEntire(path)
        when {
            probe -> json(ex, 200, """{"product":"roxy","id":"srv","name":"Test","api":{"level":${Compat.CLIENT_LEVEL},"minClient":1}}""")
            song != null && song.groupValues[2] == "stream" -> stream(ex, song.groupValues[1].toInt(), query["bitrate"]?.toInt())
            song != null && song.groupValues[2] == "played" -> {
                val at = Regex("\"at\":(\\d+)").find(body)!!.groupValues[1].toLong()
                val listen = "t${song.groupValues[1]}" to at
                if (listen !in listens) listens += listen
                json(ex, 200, """{"counted":true}""")
            }
            path == "/v1/music/playing" -> {
                told += Regex("\"state\":\"(\\w+)\"").find(body)!!.groupValues[1] to Regex("\"trackId\":\"(\\w+)\"").find(body)?.groupValues?.get(1)
                json(ex, 204, "")
            }
            path == "/v1/music/radio" -> json(ex, 200, """{"tracks":${list(radio.map(::track))}}""")
            path == "/v1/music/tracks" -> {
                val ids = query["ids"]?.split(",")
                val found = tracks.filter { ids == null || it.id in ids }
                json(ex, 200, """{"total":${found.size},"tracks":${list(found)}}""")
            }
            else -> json(ex, 404, """{"error":"no"}""")
        }
    }

    private fun list(l: List<MusicTrack>) = Json.encodeToString(ListSerializer(MusicTrack.serializer()), l)

    private fun stream(ex: HttpExchange, n: Int, kbps: Int?) {
        val from = ex.requestHeaders.getFirst("Range")?.let { Regex("bytes=(\\d+)-").find(it)?.groupValues?.get(1)?.toLong() } ?: 0
        asked += "t$n" to from
        refused["t$n"]?.let { return json(ex, it, """{"error":"no such song","code":"file_gone"}""") }
        val all = wav(n, kbps?.let { it * 1000 / 16 } ?: samples(n))
        kbps?.let { lighter += "t$n" to it }
        ex.responseHeaders.add("Content-Type", "audio/wav")
        ex.responseHeaders.add("Accept-Ranges", "bytes")
        if (from > 0) ex.responseHeaders.add("Content-Range", "bytes $from-${all.size - 1}/${all.size}")
        ex.sendResponseHeaders(if (from > 0) 206 else 200, all.size - from)
        var at = from.toInt()
        var since = now()
        var sent = 0L
        while (at < all.size) {
            val r = rate
            if (line == Line.Dead) { if (!through(30_000)) return; since = now(); sent = 0 }
            if (line != Line.Well || closed) return
            if (cutEvery > 0 && at - from >= cutEvery || "t$n" in drops) return
            if (r > 0 && sent > (now() - since) * r / 1000) { Thread.sleep(1); continue }
            val k = minOf(if (r > 0) 2_000 else 16_000, all.size - at)
            ex.responseBody.write(all, at, k)
            ex.responseBody.flush()
            at += k
            sent += k
        }
    }

    override fun close() { closed = true; server.stop(0); threads.shutdownNow() }

    companion object { const val RATE = 8000 }
}

/** Whether the listener is told by [note] that a song could not be played. */
internal fun saysNotPlayed(note: String): Boolean = note == noteCouldNotPlay(null) || note.startsWith(noteCouldNotPlay("x").substringBefore("x"))

/**
 * The phone's music whole: the app, its player's service, the queue the pages see, a server
 * with songs and a loudspeaker that knows what it plays. The clock is the test's ([run]).
 */
internal class MusicWorld(count: Int = 8, seconds: (Int) -> Int = { 20 }, autoplay: Boolean = false, samples: (Int) -> Int = { SongServer.RATE }) : AutoCloseable {
    val app: RoxyApp = ApplicationProvider.getApplicationContext()
    val server = SongServer(count, seconds, samples)
    val songs get() = server.tracks
    val music: MusicPlayer get() = app.musicPlayer
    private var service: ServiceController<MusicService>? = null
    /** Everything the listener was told, in order. */
    val notes = mutableListOf<String>()
    private var noted: String? = null
    private val main = shadowOf(Looper.getMainLooper())

    private val log = if (System.getenv("ROXY_MUSIC_LOG") == null) null else object : timber.log.Timber.Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) = println("%8.1f  %s".format(SystemClock.elapsedRealtime() / 1000.0, message.lineSequence().first()))
    }.also { timber.log.Timber.plant(it) }

    init {
        Speaker.forget()
        runBlocking {
            app.prefs.saveSession(Session(serverUrl = server.url, token = "t", userName = "viewer", profileId = "p", lastProfileId = "p", serverId = "srv"))
            app.prefs.setMusicLevelling("off")
            app.prefs.setMusicAutoplay(autoplay)
            app.prefs.setDownloadsWifiOnly(false)
        }
        shadowOf(app).apply {
            declareActionUnbindable(MediaLibraryService.SERVICE_INTERFACE); declareActionUnbindable(MediaSessionService.SERVICE_INTERFACE); declareActionUnbindable("android.media.browse.MediaBrowserService")
        }
        val own: () -> SessionToken = { session!!.token }
        // Robolectric binds the app's handle to nothing: it is handed the running service's session instead.
        MusicPlayer::class.java.getDeclaredField("session").apply { isAccessible = true }.set(music, own)
        app.server.setForeground(true)
        settle()
    }

    private val session: MediaLibraryService.MediaLibrarySession?
        get() = service?.let { MusicService::class.java.getDeclaredField("session").apply { isAccessible = true }.get(it.get()) as MediaLibraryService.MediaLibrarySession? }

    /** What the system's controls work: the session's player. */
    val controls: Player get() = session!!.player
    val exo: ExoPlayer get() = (controls as ForwardingPlayer).wrappedPlayer as ExoPlayer
    val serviceUp get() = service != null

    /** The player's service runs, as the system starts it for whatever asks for it. */
    fun startService() { if (service == null) service = Robolectric.buildService(MusicService::class.java).also { service = it }.create(); settle() }
    /** The system ends it. */
    fun endService() { service?.destroy(); service = null; settle() }

    /** The profile [id] is chosen on this phone. */
    fun profile(id: String) { runBlocking { app.prefs.selectProfile(id, id, false) }; run(200) }

    /** A car's screen (or a spoken request) plays [tracks] from [index], as the session does it once it knows what was asked for. */
    fun car(tracks: List<MusicTrack>, index: Int) = controls.run {
        setMediaItems(music.adopt(tracks, index, null), index, 0)
        prepare()
        play()
    }

    /**
     * What is under way is done, a millisecond after it was asked for. (Asked and done in the
     * same one, the app's handle on the player takes the answer for older than its question,
     * and says a place that stands still until the next one, up to three seconds.)
     */
    fun settle() { org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1)); done() }
    private fun done() = repeat(4) { service?.let { shadowOf(exo.playbackLooper).idle() }; main.idle() }

    /** [ms] go by. The answers of the server come over the real loopback: a moment is left for them. */
    fun run(ms: Long) {
        var gone = 0L
        while (gone < ms) {
            main.idleFor(Duration.ofMillis(STEP))
            service?.let { shadowOf(exo.playbackLooper).idle() }
            main.idle()
            Speaker.catchUp()
            Thread.sleep(1)
            answered()
            gone += STEP
            music.note.value.let { n -> if (n != null && n != noted) notes += n; noted = n }
        }
    }

    /**
     * What is asked of the server has its answer before more of the test's time goes by: a busy machine took longer for it
     * than the app waits, in a clock that runs fifty times as fast, and the app went on as if the server were away. (On a
     * dead line no answer comes, and the app is to wait.) The look for the server goes past the app's other calls, by a
     * client of its own: it comes once in thirty seconds while the server is away, and one that was late missed the test's end.
     */
    private fun answered() {
        fun underWay() = app.api.http.dispatcher.runningCallsCount() + app.api.probe.dispatcher.runningCallsCount() > 0
        if (server.line == SongServer.Line.Dead || !underWay()) return
        val since = System.nanoTime()
        while (underWay() && System.nanoTime() - since < 500_000_000) Thread.sleep(1)
        Thread.sleep(1) // (and whoever asked has heard it)
    }

    /** Time goes by until [done], [ms] at most; whether it came. */
    fun until(ms: Long, done: () -> Boolean): Boolean {
        var gone = 0L
        while (gone < ms && !done()) { run(STEP); gone += STEP }
        return done()
    }

    val now get() = SystemClock.elapsedRealtime()
    fun inPlayer() = (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).mediaId }
    fun inQueue() = music.queue.value.entries.map { it.track.id }

    override fun close() {
        endService()
        // (The sign-in is one per process: this app, still there while the next test runs, would send that one's server its listens.)
        app.listens.clear()
        runBlocking { app.prefs.clearSession() }
        settle()
        app.scope.cancel()
        server.close()
        log?.let { timber.log.Timber.uproot(it) }
    }

    companion object { const val STEP = 50L }
}
