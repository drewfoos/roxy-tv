package tv.roxy.tv.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.PlayerSettings
import tv.roxy.tv.data.Session
import tv.roxy.tv.data.downloads.DownloadEntry
import tv.roxy.tv.data.downloads.DownloadIndex
import tv.roxy.tv.data.downloads.DownloadState
import tv.roxy.tv.ui.PlayRequest
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What a Roxy server answers about a show of three episodes (i1..i3), each a file of two sound and two subtitle tracks (s1..s3). */
internal class ShowServer(private val segments: String = """[{"type":"intro","startMs":60000,"endMs":150000}]""", signsOnly: Boolean = false,
    /** How large episode n's file is, in bytes: with its 24 minutes, its rate. */
    private val fileBytes: (Int) -> Long = { 6_000_000_000 },
    /** The picture is interlaced: this app cannot show the file as it is. */
    interlaced: Boolean = false,
    /** The sound is 5.1. */
    surround: Boolean = false) : AutoCloseable {
    private val six = if (surround) ",\"channels\":6" else ""
    private val video = """{"index":0,"type":"video","codec":"h264","width":1920,"height":1080${if (interlaced) ",\"fieldOrder\":\"tt\"" else ""}}"""
    /** The server does not answer: every connection to it is closed on the app. */
    @Volatile var away = false
    private val held = ConcurrentHashMap<String, CountDownLatch>()
    /** The addresses that end in [path] are answered only once they are [free]. */
    fun hold(path: String) { held[path] = CountDownLatch(1) }
    fun free(path: String) { held.remove(path)?.countDown() }
    /** Requests whose answer is held. */
    val waiting = java.util.concurrent.atomic.AtomicInteger(0)
    /** What the server answers a HEAD of the file with (RoxyApi.whyRefused): the status, and its code. */
    @Volatile var head: Pair<Int, String?> = 200 to null

    private val streams = if (signsOnly) """[$video,{"index":1,"type":"audio","codec":"aac","language":"eng","title":"English Dub"},
        {"index":2,"type":"subtitle","codec":"ass","language":"eng","title":"English Signs","isDefault":true},
        {"index":1000,"type":"subtitle","codec":"ass","language":"eng","title":"Full Subtitles","isExternal":true}]""" else
        """[$video,{"index":1,"type":"audio","codec":"aac"$six,"language":"jpn","title":"Japanese"},
        {"index":2,"type":"audio","codec":"aac"$six,"language":"eng","title":"English"},{"index":3,"type":"subtitle","codec":"ass","language":"eng","title":"Dialogue"},
        {"index":4,"type":"subtitle","codec":"ass","language":"eng","title":"Signs"}]"""
    /** Episodes whose file is another one by now: its id (the same one: another file under the same name). */
    val replaced = ConcurrentHashMap<Int, String>()
    /** Of those, the ones whose new file has its sound the other way round: 1 the dub (with no title), 2 the Japanese. */
    val turned: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    /** Episodes that have no file (any more): the library has no such item, as after its last file went. */
    val gone: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    /** Of those, the ones whose item was made anew with the file, under another id ("i1n"); the old id still names it (GetItemOrMoved). */
    val anew: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private fun idOf(n: Int) = if (n in anew) "i${n}n" else "i$n"
    /** How many times episode n's file was replaced: the media token is for one of them (server/internal/api/mediatoken.go, anotherFile). */
    val version = ConcurrentHashMap<Int, Int>()
    /** Addresses that end so are answered with 500. */
    val failing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private fun version(source: String) = version[source[1].digitToInt()] ?: 0
    /** What the server answers to [asked], a stream or a conversion: null when it sends it. */
    fun refuses(asked: SlowMpv.Asked): Int? {
        val source = Regex("/(s\\d[a-z]*)[/?]").find("${asked.url}?")?.groupValues?.get(1) ?: return null
        return if (!has(source)) 404 else if ((asked.token.orEmpty().removePrefix("tok").toIntOrNull() ?: 0) != version(source)) 403 else null
    }
    /** Episode [n]'s file as the page that was pressed read it with the item. */
    fun source(n: Int) = """{"id":"${sourceOf(n)}",${sourceFields(n)},"segments":$segments}"""
    private fun sourceFields(n: Int) = """"container":"matroska,webm","size":${fileBytes(n) + 1_000 * (version[n] ?: 0)},"durationMs":${if (replaced.containsKey(n)) 1450000 else 1440000},"streams":${if (n in turned) turnedStreams else streams}"""
    private val turnedStreams = """[$video,{"index":1,"type":"audio","codec":"aac","language":"eng"},{"index":2,"type":"audio","codec":"aac","language":"jpn","isDefault":true},
        {"index":3,"type":"subtitle","codec":"ass","language":"eng"}]"""
    private fun sourceOf(n: Int) = replaced[n] ?: "s$n"
    /** The library has this file ("s1", or "s1b": the one that took its place). */
    private fun has(source: String) = source[1].digitToInt().let { it !in gone && source == sourceOf(it) }
    private fun last(path: String) = path.substringAfterLast('/')
    fun item(n: Int) = """{"id":"${idOf(n)}","type":"episode","title":"Episode $n","seriesId":"show","seasonAired":1,"indexAired":$n,"runtimeMs":1440000,"hasMedia":true,${if (n in turned) "\"userData\":{\"audioIndex\":2}," else ""}
        "mediaSources":[{"id":"${sourceOf(n)}","isPrimary":true,${sourceFields(n)},"segments":$segments}]}"""
    private fun refusedHead(path: String): Pair<Int, String?> = if (path.startsWith("/v1/stream/s") && !has(last(path))) 404 to "file_gone" else head
    val server = RecordingServer(answerHeaders = { r -> if (r.method == "HEAD") listOfNotNull(refusedHead(r.path).second?.let { "X-Roxy-Code" to it }).toMap() else emptyMap() }) { r ->
        held.entries.firstOrNull { r.path.endsWith(it.key) }?.value?.let { waiting.incrementAndGet(); it.await(30, TimeUnit.SECONDS); waiting.decrementAndGet() }
        when {
            away -> 0 to ""
            failing.any { r.path.endsWith(it) } -> 500 to ""
            r.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1","api":{"level":1,"minClient":0}}"""
            r.method == "HEAD" -> refusedHead(r.path).first to ""
            r.path.startsWith("/v1/sources/s") && !has(r.path.split('/')[3]) -> 404 to """{"error":"This video is no longer in the library.","code":"file_gone"}"""
            r.path.startsWith("/v1/items/i") && last(r.path)[1].digitToInt() in gone -> 404 to """{"error":"not found"}"""
            r.path.endsWith("/token") -> 200 to """{"token":"tok${version(r.path.split('/')[3])}","expiresAt":"2099-01-01T00:00:00Z"}"""
            r.path.startsWith("/v1/sources/") && r.path.count { it == '/' } == 3 -> 200 to """{"id":"${last(r.path)}",${sourceFields(last(r.path)[1].digitToInt())},"segments":$segments}"""
            r.path.endsWith("/subtitles/1000") -> 200 to "[Script Info]"
            r.path == "/v1/items" -> 200 to """{"items":[${(1..3).filter { it !in gone }.joinToString(",") { item(it) }}],"total":3}"""
            r.path.startsWith("/v1/items/i") && r.path.count { it == '/' } == 3 -> 200 to item(last(r.path)[1].digitToInt())
            r.path == "/v1/me/progress" || r.path.startsWith("/v1/me/") -> 204 to ""
            else -> 404 to """{"error":"no"}"""
        }
    }

    override fun close() { held.values.forEach { it.countDown() }; server.close() }
}

/** The process's queue of reports runs on the first test's application, whose main thread is gone after it: a new one. */
internal fun newReportQueue() = ProgressReporter.SendQueue::class.java.getDeclaredField("shared").apply { isAccessible = true }.set(null, null)

/**
 * A player session of a show of three episodes over [SlowMpv] and a stand-in server, for tests
 * of the moments between two states. The clock is the test's ([idle]); the server answers over
 * the real loopback, at once unless it is [away] or told to [hold] an address.
 */
internal class PlayerWorld(
    quality: String = "original", start: Int = 0, episode: Int = 1, fullscreen: Boolean? = null,
    startPaused: Boolean = false, segments: String = """[{"type":"intro","startMs":60000,"endMs":150000}]""",
    /** What the settings are changed to first. */
    settings: (PlayerSettings) -> PlayerSettings = { it },
    /** The first item's saved tracks (the file's stream numbers). */
    audioIndex: Int? = null, subtitleIndex: Int? = null,
    /** The episodes are on the phone, and played from there. */
    downloaded: Boolean = false,
    /** Those of them that are ([comesToThePhone] and [goesFromThePhone] change it). */
    onPhone: Set<Int> = if (downloaded) setOf(1, 2, 3) else emptySet(),
    /** Each file is a dub with a signs track, and the full subtitles are a file beside it. */
    signsOnly: Boolean = false,
    /** What the settings say of subtitles (PlayerSettings.subMode). */
    subMode: String = "full",
    /** How large episode n's file is, in bytes. */
    fileBytes: (Int) -> Long = { 6_000_000_000 },
    /**
     * Another quality is opened beside the one that plays where it can be (see [ChangeOver]).
     * Not unless a test says so: the moments of a stream opened in the place of another are
     * tested by changing the quality, and are still those of a slow line, a pause, a seek.
     */
    beside: Boolean = false,
    interlaced: Boolean = false,
    /** The kind of address and network this server is reached over (see LineMemory); null: as it is, this machine's own. */
    way: String? = null,
    /** The sound is 5.1. */
    surround: Boolean = false,
    /**
     * As on a TV: the first episode's file is known already (the page that was pressed read it), and the session's
     * work runs at once where nothing has to be waited for, inside its constructor too (the activity's own scope).
     */
    atHand: Boolean = false,
) : AutoCloseable {
    val app: RoxyApp = ApplicationProvider.getApplicationContext()

    private val show = ShowServer(segments, signsOnly, fileBytes, interlaced, surround)
    val server: RecordingServer get() = show.server
    var away by show::away
    var head by show::head
    val failing get() = show.failing
    fun hold(path: String) = show.hold(path)
    fun free(path: String) = show.free(path)

    /** Episode [n]'s file is gone from the server: deleted, its item with it. What plays of it goes on for as long as it is held. */
    fun goesFromTheServer(n: Int) { show.gone += n; seeksGoByTheServer() }

    /**
     * Episode [n] has another file on the server by now ("s1b"; [sameName]: under the old one's name, so with its id).
     * [turned]: with its sound tracks the other way round, and the choice saved for it read by the old file's numbers.
     * [anew]: the old file was deleted before the new one was there, as an import does: the item went with it and was made anew.
     */
    fun isReplaced(n: Int, sameName: Boolean = false, turned: Boolean = false, anew: Boolean = false) {
        if (anew) show.anew += n
        if (turned) {
            show.turned += n
            lib.nextTracks = listOf(
                mapOf("id" to 1, "type" to "video", "codec" to "h264", "ff-index" to 0),
                mapOf("id" to 1, "type" to "audio", "codec" to "aac", "lang" to "eng", "demux-channel-count" to 2, "demux-samplerate" to 48000, "ff-index" to 1),
                mapOf("id" to 2, "type" to "audio", "codec" to "aac", "lang" to "jpn", "default" to true, "demux-channel-count" to 2, "demux-samplerate" to 48000, "ff-index" to 2),
                mapOf("id" to 1, "type" to "sub", "codec" to "ass", "lang" to "eng", "ff-index" to 3),
            )
        }
        goesFromTheServer(n)
        show.replaced[n] = (show.replaced[n] ?: "s$n") + if (sameName) "" else "b"
        show.version[n] = (show.version[n] ?: 0) + 1
        show.gone -= n
    }
    /** Episodes with no file on the server. */
    val gone: Set<Int> get() = show.gone

    /** Seeks go as the server's files do: one out of what is held fails while the server is [away], or once the file that is open is not the one it has. */
    fun seeksGoByTheServer() { mpv.seekFails = { !it.url.startsWith("/") && !it.conversion && (away || show.refuses(it) != null) } }

    /** Whether what mpv is opening can be opened: null, or the server's status; -1: a file that is not on the phone any more. */
    fun refusal(): Int? = mpv.current?.let { f -> if (f.url.startsWith("/")) (-1).takeIf { !java.io.File(f.url).exists() } else show.refuses(f) }

    /** What the host was asked for. */
    val hostCalls = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val scope = CoroutineScope(SupervisorJob() + if (atHand) Dispatchers.Main.immediate else Dispatchers.Main)
    val session: PlayerSession
    val mpv: SlowMpv
    val lib: MPVLib
    val holder = FakeHolder()

    /** The player's log, with the test's clock, on standard output: `ROXY_PLAYER_LOG=1`. */
    private val log = if (System.getenv("ROXY_PLAYER_LOG") == null) null else object : timber.log.Timber.Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) =
            println("%8.1f  %s".format(android.os.SystemClock.elapsedRealtime() / 1000.0, message.lineSequence().first()) + (t?.let { "  [$it]" } ?: ""))
    }.also { timber.log.Timber.plant(it) }

    init {
        ChangeOver.allowed = beside
        newReportQueue()
        runBlocking {
            app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", lastProfileId = "p1", serverId = "srv-1"))
            app.prefs.saveSettings(settings(app.prefs.settings.value.copy(qualityWifi = quality, qualityMobile = quality, autoSkip = false)))
        }
        val host = object : PlayerSession.Host {
            override fun back() { hostCalls += "back" }
            override fun ended() { hostCalls += "ended" }
            override fun nowPlaying(req: PlayRequest) { hostCalls += "now ${req.item.id}" }
            override val fullscreen: Boolean? = fullscreen
        }
        onPhone.forEach { comesToThePhone(it) }
        val file = if (episode in onPhone) app.downloads.localFile("i$episode")!!.path else null
        val params = PlayerSession.Params(url = file ?: "${server.url}/v1/stream/s$episode?mt=x", title = "Episode $episode", subtitleLine = "", itemId = "i$episode", sourceId = "s$episode",
            startSeconds = start, local = file != null, hwdec = "auto", vo = "gpu", subMode = subMode, forceSid = 0, audioLangs = listOf("jpn"), subLangs = listOf("eng"),
            anime = true, showStats = false, startPaused = startPaused, audioIndex = audioIndex, subtitleIndex = subtitleIndex)
        if (atHand && file == null) app.fetchedSources.put(kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(show.source(episode)))
        session = PlayerSession(app, app, params, scope, host)
        if (way != null) session.lineWay = { way }
        lib = MPVLib.newest()
        lib.nextTracks = if (signsOnly) listOf(
            mapOf("id" to 1, "type" to "video", "codec" to "h264", "ff-index" to 0),
            mapOf("id" to 1, "type" to "audio", "codec" to "aac", "lang" to "eng", "title" to "English Dub", "demux-channel-count" to 2, "demux-samplerate" to 48000, "ff-index" to 1),
            mapOf("id" to 1, "type" to "sub", "codec" to "ass", "lang" to "eng", "title" to "English Signs", "default" to true, "ff-index" to 2),
        ) else listOf(
            mapOf("id" to 1, "type" to "video", "codec" to "h264", "ff-index" to 0),
            mapOf("id" to 1, "type" to "audio", "codec" to "aac", "lang" to "jpn", "title" to "Japanese", "demux-channel-count" to if (surround) 6 else 2, "demux-samplerate" to 48000, "ff-index" to 1),
            mapOf("id" to 2, "type" to "audio", "codec" to "aac", "lang" to "eng", "title" to "English", "demux-channel-count" to if (surround) 6 else 2, "demux-samplerate" to 48000, "ff-index" to 2),
            mapOf("id" to 1, "type" to "sub", "codec" to "ass", "lang" to "eng", "title" to "Dialogue", "ff-index" to 3),
            mapOf("id" to 2, "type" to "sub", "codec" to "ass", "lang" to "eng", "title" to "Signs", "ff-index" to 4),
        )
        mpv = SlowMpv(lib)
    }

    /** Episode [n]'s download is done: in the downloads' index, with a file. */
    fun comesToThePhone(n: Int) {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val entry = DownloadEntry(itemId = "i$n", sourceId = "s$n", item = json.decodeFromString<Item>(show.item(n)), titleId = "show", seasonNumber = 1, state = DownloadState.Done)
        app.downloads.videoFile(entry).apply { parentFile?.mkdirs(); writeText("video") }
        index(app.downloads.index.value.let { it.copy(entries = it.entries + ("i$n" to entry)) })
    }

    /** Episode [n]'s download is deleted. */
    fun goesFromThePhone(n: Int) {
        app.downloads.entry("i$n")?.let { app.downloads.videoFile(it).delete() }
        index(app.downloads.index.value.let { it.copy(entries = it.entries - "i$n") })
    }

    @Suppress("UNCHECKED_CAST")
    private fun index(i: DownloadIndex) {
        val f = app.downloads.javaClass.getDeclaredField("_index").apply { isAccessible = true }
        (f.get(app.downloads) as kotlinx.coroutines.flow.MutableStateFlow<DownloadIndex>).value = i
    }

    /** Everything asked of mpv made, its events heard, what they left for the main thread done; the clock stands. */
    fun settle() {
        repeat(3) {
            if (!session.destroyed) { session.player.settled(); lib.settle() }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** The clock goes on by [ms]; the video plays with it, when it plays. */
    fun idle(ms: Long, step: Long = 100, each: () -> Unit = {}) {
        settle()
        var left = ms
        while (left > 0) {
            val by = minOf(step, left)
            mpv.plays(by / 1000.0)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(by))
            Thread.sleep(1)
            settle()
            each()
            left -= by
        }
    }

    /** The clock stands while the server's answers come in. */
    fun answers(ms: Long = 3_000, until: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!until() && System.currentTimeMillis() < end) { settle(); Thread.sleep(3) }
        settle()
    }

    /**
     * What the app's background threads are at: work under way and work not begun yet. An
     * answer on its way is a thread that waits for it, and one about to be asked for is work
     * in the queue, however busy the machine is.
     */
    private fun atWork(): Int {
        val state = (Dispatchers.Default as kotlinx.coroutines.ExecutorCoroutineDispatcher).executor.toString()
        fun n(what: String) = Regex("$what = (\\d+)").find(state)?.groupValues?.get(1)?.toInt() ?: 0
        return n("CPU") + n("blocking") + n("global CPU queue size") + n("global blocking queue size")
    }

    /** The clock stands while something asked of the server is on its way: an answer takes no time in the test's own. */
    fun answered() { if (atWork() > show.waiting.get()) quiet() }

    /** Until nothing is asked of the server any more (the clock stands). */
    fun quiet() {
        var same = 0
        var seen = -1
        val end = System.currentTimeMillis() + 5_000
        while (same < 3 && System.currentTimeMillis() < end) {
            settle(); Thread.sleep(2)
            val now = server.seen.size + mpv.asked.size
            // (An answer that is held is not waited for: the test lets it go later.)
            if (now == seen && atWork() <= show.waiting.get()) same++ else { same = 0; seen = now }
        }
        if (same < 3) println("the app's threads did not come to rest: ${(Dispatchers.Default as kotlinx.coroutines.ExecutorCoroutineDispatcher).executor}")
        settle()
    }

    /** The surface is there and the first file is asked of mpv. */
    fun shown(): PlayerWorld {
        session.player.surfaceCreated(holder)
        answers { mpv.asked.isNotEmpty() }
        check(mpv.asked.isNotEmpty()) { "nothing was asked of mpv" }
        quiet()
        return this
    }

    /** The file being opened opens, has its picture and plays for [seconds]. */
    fun plays(seconds: Double = 1.0): PlayerWorld {
        mpv.opened(); settle()
        mpv.picture(); settle()
        idle((seconds * 1000).toLong())
        return this
    }

    val shown: Double get() = session.position.positionSec
    val lastAsked: String get() = mpv.asked.last().url
    /** Where the last file asked for begins: a conversion's own start, a file's `start`. */
    val askedAt: Double get() = mpv.asked.last().at
    val pausedNow: Boolean get() = lib.now("pause") == true

    /** The reports the server was sent: (item, place in seconds). */
    fun reports(): List<Pair<String, Double>> = server.seen.filter { it.path == "/v1/me/progress" }.map { r ->
        Regex(""""itemId":"([^"]+)"""").find(r.body)!!.groupValues[1] to Regex(""""positionMs":(\d+)""").find(r.body)!!.groupValues[1].toLong() / 1000.0
    }

    /** The reports that wait on the phone for the server, the newest last: (item, place in seconds). */
    fun queued(): List<Pair<String, Double>> = app.downloads.index.value.pendingProgress.sortedBy { it.at }.map { it.itemId to it.positionMs / 1000.0 }

    override fun close() {
        ChangeOver.allowed = true
        runCatching { session.destroy(); scope.cancel() }
        log?.let { timber.log.Timber.uproot(it) }
        shadowOf(Looper.getMainLooper()).idle()
        show.close()
        index(DownloadIndex())
        runBlocking { app.prefs.clearSession(); app.prefs.saveSettings(PlayerSettings()) }
    }
}
