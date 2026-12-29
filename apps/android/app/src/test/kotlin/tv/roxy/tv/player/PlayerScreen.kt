package tv.roxy.tv.player

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.WindowRecomposerFactory
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowSystemClock
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.PlayerSettings
import tv.roxy.tv.data.Session
import java.time.Duration

/**
 * The real player on its real page, for tests of what a viewer sees and presses: the TV's
 * activity, or the phone's page around a session, over the stand-in for libmpv and with a
 * stand-in server that has a show of [EPISODES] episodes. Keys and fingers go in where
 * Android puts them (the activity, the window), and what is on the screen is read from the
 * page's semantics, so a test says "the seek bar has the remote" and not which function ran.
 *
 * Time passes by [pass] only; while a file plays its clock goes with it, as mpv's does.
 */
internal class PlayerScreen(private val server: Shows, settings: PlayerSettings = PlayerSettings()) : AutoCloseable {
    /** The server: every episode is [EPISODE_SEC] long, with an intro at 1:30 and credits from 22:30 to its end. */
    class Shows(var chapters: Boolean = true, var outro: Boolean = true) : AutoCloseable {
        /** What the server says to a file's HEAD: its status, and the code in its headers. */
        @Volatile var head: Pair<Int, String?> = 200 to null
        /** Closed: the server keeps an episode's facts to itself until it is opened (a slow line). */
        @Volatile var facts: java.util.concurrent.CountDownLatch? = null
        val http = RecordingServer(answerHeaders = { s -> if (s.method == "HEAD") listOfNotNull(head.second?.let { "X-Roxy-Code" to it }).toMap() else emptyMap() }) { s ->
            val ep = Regex("/v1/items/e(\\d+)$").find(s.path)?.groupValues?.get(1)?.toInt()
            val src = Regex("/v1/sources/([0-9a-f-]{36})$").find(s.path)?.groupValues?.get(1)
            when {
                s.path == "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv","name":"Test","api":{"level":${tv.roxy.tv.data.Compat.CLIENT_LEVEL},"minClient":1}}"""
                s.method == "HEAD" -> head.first to ""
                s.path == "/v1/auth/me" -> 200 to """{"id":"u","name":"viewer"}"""
                s.path.endsWith("/token") -> 200 to """{"token":"mt","expiresAt":"2099-01-01T00:00:00Z"}"""
                ep != null -> { facts?.await(20, java.util.concurrent.TimeUnit.SECONDS); 200 to episode(ep) }
                src != null -> 200 to source(src)
                s.path == "/v1/items" -> 200 to """{"items":[${(1..EPISODES).joinToString(",") { episode(it) }}],"total":$EPISODES}"""
                s.path.endsWith("/trickplay") -> 404 to "{}"
                else -> 200 to "{}"
            }
        }

        private fun source(id: String): String {
            val segments = listOfNotNull("""{"type":"intro","startMs":90000,"endMs":180000}""", if (outro) """{"type":"outro","startMs":1350000,"endMs":${EPISODE_SEC * 1000}}""" else null)
            val marks = if (chapters) listOf("""{"startMs":0,"title":"Prologue"}""", """{"startMs":180000,"title":"Part A"}""", """{"startMs":700000,"title":"Part B"}""") else emptyList()
            return """{"id":"$id","container":"matroska,webm","size":4000000000,"durationMs":${EPISODE_SEC * 1000},"isPrimary":true,
                "streams":[{"index":0,"type":"video","codec":"h264","width":1920,"height":1080},{"index":1,"type":"audio","codec":"aac","language":"jpn"},{"index":2,"type":"subtitle","codec":"ass","language":"eng","title":"Dialogue"}],
                "segments":$segments,"chapters":$marks}"""
        }

        private fun episode(n: Int) = """{"id":"e$n","type":"episode","title":"Episode $n","seriesId":"show","seriesTitle":"Show","seasonAired":1,"indexAired":$n,"watchOrder":$n,"hasMedia":true,"mediaSources":[${source(sourceId(n))}]}"""

        override fun close() = http.close()
    }

    companion object {
        const val EPISODES = 5
        const val EPISODE_SEC = 1440
        fun sourceId(n: Int) = "00000000-0000-0000-0000-%012d".format(n)
    }

    val app: RoxyApp = ApplicationProvider.getApplicationContext()
    private var controller: ActivityController<out ComponentActivity>? = null
    val activity: ComponentActivity get() = controller!!.get()
    lateinit var session: PlayerSession; private set
    lateinit var lib: MPVLib; private set
    /** The phone page's state, as its host says it. */
    var fullscreen by mutableStateOf(true)
    var inPip by mutableStateOf(false)
    /** The player was left (Back, the arrow, the end). */
    var left = false; private set
    val gone: Boolean get() = left || activity.isFinishing
    /** The file's clock goes on while it plays (see [pass]); false to hold it, as a starved stream is. */
    var playsOn = true
    /** At a file's end mpv's own pause is heard before the end is. */
    var pausesFirst = false
    /** How long an open file takes to its first picture: a conversion says 0:00 until then, as mpv does of one. */
    var pictureAfterMs = 200L
    /** The line has room for a second stream: another quality is opened beside the one that plays (ChangeOver), and is here after [besideAfterMs] (below 0: it cannot be opened). */
    var beside = false
    var besideAfterMs = 800L
    private var besideIn = -1L
    private var besidesSeen = 0
    private var loadsSeen = 0
    private var pictureIn = -1L

    /** What mpv does of itself in [LOOK_MS]: the first picture of a file that was opened, then its clock. */
    private fun mpvGoesOn() {
        if (!::lib.isInitialized || session.destroyed || !session.player.settled() || !lib.initialised || lib.destroyed) return
        lib.settle()
        lib.say("demuxer-cache-duration", if (beside) 30.0 else null)
        if (lib.aheads.size != besidesSeen) { besidesSeen = lib.aheads.size; besideIn = maxOf(besideAfterMs, 0L); lib.aheadHas(0.0) }
        if (besideIn >= 0) { besideIn -= LOOK_MS; if (besideIn < 0) lib.aheadHas(if (besideAfterMs < 0) -1.0 else 20.0) }
        if (lib.loads != loadsSeen) { loadsSeen = lib.loads; pictureIn = if (lib.refuseLoads > 0) -1 else if (lib.tookAhead) 0 else pictureAfterMs }
        if (pictureIn >= 0) {
            pictureIn -= LOOK_MS
            if (pictureIn < 0) {
                val url = lib.calls.last { it.kind == "command" && it.name == "loadfile" }.let { (it.value as List<*>)[1].toString() }
                val conversion = Regex("/transcode\\?.*start=([0-9.]+)").find(url)
                // (One that was open beside the last goes on from the place it is told.)
                conversion?.let { lib.say("time-pos", lib.now("start")?.toString()?.toDoubleOrNull() ?: it.groupValues[1].toDouble()) }
                // A conversion has no length of its own; a file's is not the server's to the last digit.
                lib.say("duration", if (conversion != null) null else EPISODE_SEC + 0.023)
                lib.say("eof-reached", false)
                lib.send(MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART)
            }
        } else {
            val at = lib.getPropertyDouble("time-pos")
            if (playsOn && at != null && lib.getPropertyBoolean("pause") == false && lib.getPropertyBoolean("seeking") != true && lib.getPropertyBoolean("eof-reached") != true) {
                val to = (at + LOOK_MS / 1000.0).coerceAtMost(EPISODE_SEC.toDouble())
                lib.say("time-pos", to)
                // The last picture stands and mpv pauses by itself (keep-open), told in the order it likes.
                if (to >= EPISODE_SEC) (if (pausesFirst) listOf("pause", "eof-reached") else listOf("eof-reached", "pause")).forEach { lib.say(it, true) }
            }
        }
        lib.settle()
    }

    /**
     * The page is composed on this test's own clock. Compose has one dispatcher a process,
     * which keeps in mind that it has asked for a turn: a test that ends in between
     * (PipLeavingTest, whose activities are never closed) leaves it waiting for good, and no
     * page after it was ever drawn anew. Its effects also waited by the wall's clock. Here a
     * frame is a message a sixtieth of a second away, and so is a wait of a page's effect.
     */
    @OptIn(InternalComposeUiApi::class)
    private fun composeOnThisClock() {
        val main = Handler(Looper.getMainLooper())
        val frames = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = suspendCancellableCoroutine { waiting ->
                main.postDelayed({ if (waiting.isActive) waiting.resumeWith(runCatching { onFrame(SystemClock.uptimeMillis() * 1_000_000) }) }, FRAME_MS)
            }
        }
        val context = main.asCoroutineDispatcher() + frames
        WindowRecomposerPolicy.setFactory { root -> root.createLifecycleAwareWindowRecomposer(context) }
    }

    init {
        composeOnThisClock()
        runBlocking {
            app.prefs.saveSession(Session(serverUrl = server.http.url, token = "t", userName = "viewer", profileId = "p", lastProfileId = "p", serverId = "srv"))
            app.prefs.saveSettings(settings)
        }
    }

    /** The TV's player on episode [n], from [start] seconds. [playing] false: opened, no surface yet. */
    fun tv(n: Int = 1, start: Int = 0, playing: Boolean = true): PlayerScreen {
        val intent = PlayerActivity.intent(app, "${server.http.url}/v1/stream/${sourceId(n)}?mt=mt", "Episode $n", "e$n", sourceId(n), start, app.prefs.settings.value, subtitleLine = "Show  S01E%02d".format(n), episode = true, seriesId = "show")
        val c = Robolectric.buildActivity(PlayerActivity::class.java, intent).setup().windowFocusChanged(true)
        controller = c
        session = PlayerActivity::class.java.getDeclaredField("session").apply { isAccessible = true }.get(c.get()) as PlayerSession
        lib = MPVLib.newest().also { it.holdsPicture = true }
        return began(playing)
    }

    /** The phone's player (sideways when [fullscreen]) on episode [n], in a page of its own. */
    fun phone(n: Int = 1, start: Int = 0, playing: Boolean = true): PlayerScreen {
        val c = Robolectric.buildActivity(ComponentActivity::class.java).setup().windowFocusChanged(true)
        controller = c
        val host = object : PlayerSession.Host {
            override fun back() { left = true }
            override fun ended() {}
            override val fullscreen: Boolean get() = this@PlayerScreen.fullscreen
            override val inPip: Boolean get() = this@PlayerScreen.inPip
            override fun toggleFullscreen() { this@PlayerScreen.fullscreen = !this@PlayerScreen.fullscreen }
        }
        val params = PlayerSession.Params(url = "${server.http.url}/v1/stream/${sourceId(n)}?mt=mt", title = "Episode $n", subtitleLine = "Show  S01E%02d".format(n), itemId = "e$n", sourceId = sourceId(n),
            startSeconds = start, local = false, hwdec = "auto", vo = "gpu", subMode = "full", forceSid = 0, audioLangs = listOf("jpn"), subLangs = listOf("eng"), anime = true, showStats = false)
        session = PlayerSession(activity, app, params, activity.lifecycleScope, host).also { it.refreshUi() }
        lib = MPVLib.newest().also { it.holdsPicture = true }
        activity.setContent { PlayerSurface(session, Modifier.fillMaxSize()) }
        return began(playing)
    }

    /** The phone's player page itself, upright (the dock, the page under the video), on episode [n]; [arrived] once there is a player. */
    val dock = tv.roxy.tv.ui.phone.PlayerDock()
    fun page(n: Int = 1): PlayerScreen {
        val c = Robolectric.buildActivity(ComponentActivity::class.java).setup().windowFocusChanged(true)
        controller = c
        dock.open("e$n", "Episode $n")
        activity.setContent {
            dock.request?.let { r -> androidx.compose.runtime.key(r.key) { tv.roxy.tv.ui.phone.PhoneTheme { tv.roxy.tv.ui.phone.PhoneEpisode(r.id, r.title, dock = dock, onOpenEpisode = {}) } } }
        }
        pass(100)
        return this
    }

    fun arrived(): PlayerScreen {
        check(until(15_000) { app.remote.activePlayer != null }) { "no player" }
        session = app.remote.activePlayer!!
        lib = MPVLib.newest().also { it.holdsPicture = true }
        loadsSeen = 0; pictureIn = -1
        return this
    }

    /** The main thread goes on, a task at a time, and stops the moment there is a player: no frame has been drawn since. */
    fun theMomentThereIsAPlayer() {
        val looper = shadowOf(Looper.getMainLooper())
        for (i in 1..20_000) {
            if (app.remote.activePlayer != null) return
            if (looper.isIdle) { Thread.sleep(1); ShadowSystemClock.advanceBy(Duration.ofMillis(1)) } else { looper.runOneTask(); Snapshot.sendApplyNotifications() }
        }
        error("no player")
    }

    /** The page has another player than the one looked at so far: that one from now on, with a surface. */
    fun follow() {
        val now = app.remote.activePlayer ?: return
        if (now.destroyed || (::session.isInitialized && now === session)) return
        arrived()
        pass(100) // its picture has a place on the page a frame or two after
        if (!now.destroyed) surfaceMade()
    }

    /** All that is said and marked on the screen, for a failure's words. */
    fun said(): List<String> = nodes().flatMap { words(it) }

    private fun began(playing: Boolean): PlayerScreen {
        pass(500)
        if (playing) { surfaceMade(); until(15_000) { lib.loads > 0 && session.ui.hasNext }; pass(1_000) }
        return this
    }

    /** The page's surface is there (Robolectric's own never says so). */
    fun surfaceMade() {
        val holder = FakeHolder()
        for (sv in surfaces(activity.window.decorView)) for (cb in shadowOf(sv).fakeSurfaceHolder.callbacks.toList()) { cb.surfaceCreated(holder); cb.surfaceChanged(holder, 1, 1920, 1080) }
        settle()
    }

    private fun surfaces(v: View, out: MutableList<SurfaceView> = mutableListOf()): List<SurfaceView> {
        if (v is SurfaceView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) surfaces(v.getChildAt(i), out)
        return out
    }

    // ---- time ----

    /**
     * The main thread for [ms], a task at a time, with what a frame leaves to be laid out
     * laid out right after it. Android does that in the same frame; Robolectric draws
     * nothing, and Compose leaves a layout that changes no size to the drawing: a part put
     * on the page (the seek bar, as a list closes) was not there until something else
     * changed, and an effect that asked for its focus came before it.
     */
    private fun run(ms: Long) {
        val looper = shadowOf(Looper.getMainLooper())
        val end = SystemClock.uptimeMillis() + ms
        var tasks = 0
        fun layOut() { for (v in android.view.inspector.WindowInspector.getGlobalWindowViews()) for (r in roots(v)) if (r is ViewRootForTest && r.hasPendingMeasureOrLayout) r.measureAndLayoutForTest() }
        Snapshot.sendApplyNotifications()
        while (true) {
            val next = looper.nextScheduledTaskTime.toMillis()
            if (next > end || (next == 0L && looper.isIdle)) break // (0 is also what a message put at the front of the queue says)
            looper.runOneTask()
            Snapshot.sendApplyNotifications()
            layOut()
            check(tasks++ < 100_000) { "the main thread is never done" }
        }
        // The rest of the time goes by with nothing in it. (Never `idleFor`: a frame of the
        // system's here moves the clock itself, so what asks for them for ever is always due
        // and it never returns.)
        (end - SystemClock.uptimeMillis()).takeIf { it > 0 }?.let { ShadowSystemClock.advanceBy(Duration.ofMillis(it)) }
    }

    /** What was asked of mpv is made and heard; no time passes. */
    fun settle() {
        repeat(2) {
            if (!::lib.isInitialized) { run(0); return@repeat }
            if (!session.destroyed) session.player.settled()
            if (lib.initialised && !lib.destroyed) lib.settle()
            run(0)
        }
    }

    /** [ms] go by, in looks of [LOOK_MS]; [each] after every one. */
    fun pass(ms: Long, each: () -> Unit = {}) {
        var gone = 0L
        while (gone < ms) {
            mpvGoesOn()
            run(LOOK_MS)
            Thread.sleep(2) // the network's threads
            gone += LOOK_MS
            each()
        }
    }

    fun until(ms: Long, done: () -> Boolean): Boolean {
        var gone = 0L
        while (gone < ms && !done()) { pass(LOOK_MS); Thread.sleep(3); gone += LOOK_MS }
        return done()
    }

    // ---- what is on the screen ----

    fun nodes(): List<SemanticsNode> = android.view.inspector.WindowInspector.getGlobalWindowViews().flatMap { roots(it) }.flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }

    private fun roots(v: View, out: MutableList<RootForTest> = mutableListOf()): List<RootForTest> {
        if (v is RootForTest) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) roots(v.getChildAt(i), out)
        return out
    }

    private fun words(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty() + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.TestTag))
    private fun wordsWithin(n: SemanticsNode): List<String> = words(n) + n.children.flatMap { wordsWithin(it) }

    /** A node that says [what]: a text, a description or a test's tag. */
    fun node(what: String): SemanticsNode? = nodes().firstOrNull { what in words(it) }
    fun shows(what: String): Boolean = node(what) != null
    fun texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text)?.map { t -> t.text }.orEmpty() }

    /** What has the remote: the words of the focused node and of what is in it; null when nothing has. */
    fun focus(): String? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }?.let { wordsWithin(it).joinToString(" ").ifEmpty { "(nameless)" } }

    // ---- what a viewer does ----

    /** A press of the remote's [code] key ([held]: that many repeats too). */
    fun key(code: Int, held: Int = 0) {
        val t = SystemClock.uptimeMillis()
        for (r in 0..held) { activity.dispatchKeyEvent(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, code, r)); settle() }
        activity.dispatchKeyEvent(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
        settle()
        pass(LOOK_MS)
    }

    private var downAt = 0L
    fun finger(action: Int, at: Offset) {
        if (action == MotionEvent.ACTION_DOWN) downAt = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
        activity.dispatchTouchEvent(e)
        e.recycle()
        settle()
    }

    fun tap(at: Offset) { finger(MotionEvent.ACTION_DOWN, at); pass(LOOK_MS); finger(MotionEvent.ACTION_UP, at); pass(400) }
    fun tap(what: String) = tap(middle(what))
    fun doubleTap(at: Offset) {
        finger(MotionEvent.ACTION_DOWN, at); run(20L); finger(MotionEvent.ACTION_UP, at)
        run(80L)
        finger(MotionEvent.ACTION_DOWN, at); run(20L); finger(MotionEvent.ACTION_UP, at)
        pass(LOOK_MS)
    }

    fun middle(what: String): Offset = checkNotNull(node(what)) { "nothing says \"$what\": ${nodes().flatMap { words(it) }}" }.boundsInRoot.center
    /** A place on the player at [x] and [y] of its width and height. */
    fun at(x: Float, y: Float): Offset = Offset(activity.window.decorView.width * x, activity.window.decorView.height * y)

    /** The stream mpv reads breaks off. */
    fun streamDrops() { lib.say("time-pos", null); lib.say("duration", null); lib.send(MPVLib.MpvEvent.MPV_EVENT_END_FILE); settle() }

    override fun close() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        if (this::session.isInitialized) runCatching { session.destroy() }
        run(0)
        @OptIn(InternalComposeUiApi::class) WindowRecomposerPolicy.setFactory(WindowRecomposerFactory.LifecycleAware)
        runCatching { server.close() }
        runBlocking { app.prefs.clearSession(); app.prefs.saveSettings(PlayerSettings()) }
    }
}

internal const val LOOK_MS = 50L
private const val FRAME_MS = 16L
