package tv.roxy.tv.player

import android.os.Looper
import android.view.Surface
import dev.jdtech.mpv.MPVLib
import timber.log.Timber
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * The way into libmpv, for the player: every set and every command is made on one thread
 * of the player's own, in the order it was asked for, and the thread that asked goes on at
 * once. mpv answers a call when its core thread next has a moment: while it opens a file
 * that is a third of a second, during a heavy seek more, and when a decoder stalls it is
 * never (Kodi audit, 2026-12-19). The app's main thread made every call itself and waited
 * each time; it now waits for one thing only, and not for long: for mpv to let go of a
 * surface that Android is about to destroy ([detachSurface], [detachOsdSurface]).
 *
 * What mpv is at any moment is not asked here either: it is read from [mirror], which mpv
 * fills by itself (MpvMirror). A value set here that mpv also reports is put there at once,
 * so the app reads what it has just chosen.
 *
 * Three kinds of call are made where they are called, by the thread that calls them:
 *  - the player's start ([setOptionString], [init], the observers), from inside [post];
 *  - [now], the few reads that are not observed (the stats overlay, a file's facts once it
 *    is loaded): never on the main thread;
 *  - [commandNow], for a command that waits on the network (adding a subtitle file).
 */
internal class MpvCalls(private val lib: MPVLib, private val mirror: MpvMirror) {
    private val thread: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "mpv-calls").also { it.isDaemon = true; mine = it } }
    @Volatile private var mine: Thread? = null
    @Volatile private var ended = false
    /** mpv did not answer within [waitMs] and has not answered since: nothing more is waited for until it does. */
    @Volatile private var stuck = false

    /** [block] on the calls' thread, after everything asked before it. Nothing after [end]. */
    fun post(block: () -> Unit) {
        if (ended) return
        try {
            thread.execute {
                runCatching(block).onFailure { Timber.w(it, "a call into mpv failed") }
                stuck = false
            }
        } catch (e: RejectedExecutionException) {
            // The player ended meanwhile: there is no mpv to call.
        }
    }

    fun setPropertyString(name: String, value: String) = set(name, value, MPVLib.MpvFormat.MPV_FORMAT_STRING) { lib.setPropertyString(name, value) }
    fun setPropertyInt(name: String, value: Int) = set(name, value.toLong(), MPVLib.MpvFormat.MPV_FORMAT_INT64) { lib.setPropertyInt(name, value) }
    fun setPropertyDouble(name: String, value: Double) = set(name, value, MPVLib.MpvFormat.MPV_FORMAT_DOUBLE) { lib.setPropertyDouble(name, value) }
    fun setPropertyBoolean(name: String, value: Boolean) = set(name, value, MPVLib.MpvFormat.MPV_FORMAT_FLAG) { lib.setPropertyBoolean(name, value) }

    private fun set(name: String, value: Any, format: Int, call: () -> Unit) {
        // Only a value mpv reports in the same form: what is read back is then what mpv will say.
        val mirrored = mirror.observedAs(name) == format
        if (mirrored) mirror.asked(name, value)
        post { call(); if (mirrored) mirror.answered(name, value) }
    }

    fun command(cmd: Array<String>) = post { lib.command(cmd) }

    fun attachSurface(surface: Surface) = post { lib.attachSurface(surface) }
    fun attachOsdSurface(surface: Surface) = post { lib.attachOsdSurface(surface) }

    /** Returns when mpv has let go of the video's surface (or did not within [waitMs]: see [wait]). */
    fun detachSurface() = wait("the surface") { lib.detachSurface() }

    /** Returns when mpv has let go of the subtitle surface. */
    fun detachOsdSurface() = wait("the subtitle surface") { lib.detachOsdSurface() }

    /**
     * [block] after everything asked before it, and the caller waits for it: Android destroys
     * a surface when the call that announces it returns, so mpv must have let go of it by
     * then. The wait has an end ([waitMs]): an mpv that does not answer (a decoder that
     * stalls) held the main thread for good, which Android shows as "isn't responding" and
     * never recovers from. Given up, the surface goes while mpv may still hold it (its
     * window is counted, so nothing is freed under it; drawing to it fails) and the app
     * stays alive to close the player. Kodi's waits on its player are bounded the same way.
     */
    private fun wait(what: String, block: () -> Unit) {
        if (ended) return
        if (onCallsThread()) { runCatching(block); return }
        val done = CountDownLatch(1)
        post { try { block() } finally { done.countDown() } }
        if (stuck) return
        val began = System.nanoTime()
        if (!done.await(waitMs, TimeUnit.MILLISECONDS)) {
            stuck = true
            Timber.e("mpv did not let go of %s in %d ms: it is not waited for", what, waitMs)
        } else {
            val ms = (System.nanoTime() - began) / 1_000_000
            if (ms > 250) Timber.w("mpv took %d ms to let go of %s", ms, what)
        }
    }

    // ---- made where they are called ----

    fun setOptionString(name: String, value: String): Int = lib.setOptionString(name, value)
    fun init() = lib.init()
    fun addObserver(o: MPVLib.EventObserver) = lib.addObserver(o)
    fun addLogObserver(o: MPVLib.LogObserver) = lib.addLogObserver(o)
    fun removeObserver(o: MPVLib.EventObserver) = lib.removeObserver(o)
    fun removeLogObserver(o: MPVLib.LogObserver) = lib.removeLogObserver(o)
    fun observeProperty(name: String, format: Int) = lib.observeProperty(name, format)
    fun destroy() = lib.destroy()

    /** A command made by the thread that calls, which waits for it: never the main thread. */
    fun commandNow(cmd: Array<String>) { notOnMain(cmd.firstOrNull().orEmpty()); lib.command(cmd) }

    /** mpv asked itself, by the thread that calls, which waits for the answer: never the main thread. */
    val now = Now()

    inner class Now {
        fun string(name: String): String? { notOnMain(name); return lib.getPropertyString(name) }
        fun int(name: String): Int? { notOnMain(name); return lib.getPropertyInt(name) }
        fun double(name: String): Double? { notOnMain(name); return lib.getPropertyDouble(name) }
        fun bool(name: String): Boolean? { notOnMain(name); return lib.getPropertyBoolean(name) }
    }

    private fun notOnMain(what: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) Timber.e(IllegalStateException(what), "the main thread is asking mpv for %s and waits for it", what)
    }

    private fun onCallsThread() = Thread.currentThread() === mine

    /** Waits (at most [ms]) until everything asked so far has been made; false when it has not. For the tests of what is asked. */
    internal fun drained(ms: Long): Boolean {
        val done = CountDownLatch(1)
        try { thread.execute { done.countDown() } } catch (e: RejectedExecutionException) { return thread.awaitTermination(ms, TimeUnit.MILLISECONDS) }
        return done.await(ms, TimeUnit.MILLISECONDS)
    }

    /** The player's end: [last] is made after everything asked before it, and nothing after. */
    fun end(last: () -> Unit) {
        if (ended) return
        post(last)
        ended = true
        thread.shutdown()
    }

    companion object {
        /** How long the main thread waits for mpv to let go of a surface. Letting go takes under a tenth of a second (the picture is given up first: MpvPlayer.givePictureUp). */
        @Volatile var waitMs = 2_000L
    }
}
