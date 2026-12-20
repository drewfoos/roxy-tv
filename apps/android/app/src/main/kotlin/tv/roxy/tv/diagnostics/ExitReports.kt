package tv.roxy.tv.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import timber.log.Timber
import tv.roxy.tv.BuildConfig
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * How the app's earlier runs ended, when that was not an uncaught Java exception (those are
 * [CrashReports]' and come with their whole stack): the app not answering (an ANR), a crash
 * in native code (libmpv, FFmpeg, libass), a kill for memory while it was in use, and
 * Android 17's memory limiter. None of them left a trace before (six-area audit L6): the
 * freezes the Kodi deep audit found (X1) were seen only on the emulator.
 *
 * Android keeps the last exits of each app (API 30+). At start the ones not reported yet
 * are sent together, as ONE report, through the crash report's way to the server (POST
 * /v1/diagnostics/crash, which the server logs as "client crash", a few a device and then
 * one a minute): the time they were reported up to is kept, and kept back when the server
 * did not take the report, so the next start sends them again.
 */
object ExitReports {
    private const val PREFS = "diagnostics"
    private const val REPORTED_UP_TO = "exitsReportedUpTo"

    /** At most this many exits in one report, the newest. */
    const val MAX_EXITS = 8

    /** A build that reports exits for the first time looks this far back. */
    const val FIRST_LOOK_MS = 7 * 24 * 60 * 60 * 1000L

    /** Android 17 QPR2's own reason for the memory limiter (API 37.2; before it, REASON_OTHER and "MemoryLimiter" in the description). */
    const val REASON_MEMORY_LIMITER = 17

    /** The highest reason this build knows; a newer Android's new reason is reported until it is named here. */
    private const val LAST_KNOWN_REASON = REASON_MEMORY_LIMITER

    /** What is kept of one exit, out of Android's record ([ApplicationExitInfo]): plain values, for tests. */
    data class Exit(
        val at: Long,
        val reason: Int,
        val status: Int = 0,
        val importance: Int = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
        val pssKb: Long = 0,
        val rssKb: Long = 0,
        val description: String? = null,
        /** For an ANR the thread dump as text; for a native crash (API 31+) the tombstone, a protobuf. */
        val trace: (() -> InputStream?)? = null,
    )

    /**
     * Sends the exits of earlier runs not reported yet, as one report, and returns how many
     * it sent (0: none, or the server did not take them). Run off the main thread.
     */
    suspend fun sendNew(context: Context, now: Long = System.currentTimeMillis(), send: suspend (String) -> Unit): Int {
        if (Build.VERSION.SDK_INT < 30) return 0
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val since = prefs.getLong(REPORTED_UP_TO, now - FIRST_LOOK_MS)
        val am = context.getSystemService(ActivityManager::class.java) ?: return 0
        val all = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 0) }
            .onFailure { Timber.w(it, "exit reasons") }.getOrNull().orEmpty()
            .map { it.toExit() }
        val newest = all.maxOfOrNull { it.at } ?: return 0
        if (newest <= since) return 0
        val news = all.filter { it.at > since && reportable(it) }.sortedBy { it.at }.takeLast(MAX_EXITS)
        if (news.isNotEmpty()) {
            val text = report(news, since)
            val sent = runCatching { send(text) }
                .onFailure { Timber.w("exit report not sent: %s", it.message) }
                .isSuccess
            if (!sent) return 0
            Timber.i("exit report sent (%d)", news.size)
        }
        prefs.edit().putLong(REPORTED_UP_TO, newest).apply()
        return news.size
    }

    private fun ApplicationExitInfo.toExit() = Exit(
        at = timestamp, reason = reason, status = status, importance = importance, pssKb = pss, rssKb = rss,
        description = description, trace = { runCatching { traceInputStream }.getOrNull() },
    )

    /**
     * Whether an exit says something went wrong. Not: the app's own end, the person's (swiped
     * away, Force stop), an update, a permission changed, and Android ending a process it had
     * put aside (cached) for memory, which is how a phone works. A Java crash is
     * [CrashReports]' (a stack this has not).
     */
    fun reportable(e: Exit): Boolean {
        val inUse = e.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
        return when (e.reason) {
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            REASON_MEMORY_LIMITER -> true
            ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED -> inUse
            ApplicationExitInfo.REASON_OTHER -> e.description.orEmpty().contains("MemoryLimiter", ignoreCase = true)
            else -> e.reason > LAST_KNOWN_REASON
        }
    }

    fun reasonName(e: Exit): String = when (e.reason) {
        ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "ended for excessive resource use"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "could not start"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "killed for low memory"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by signal ${e.status}"
        REASON_MEMORY_LIMITER -> "killed by the memory limiter"
        ApplicationExitInfo.REASON_OTHER -> if (e.description.orEmpty().contains("MemoryLimiter", ignoreCase = true)) "killed by the memory limiter" else "other"
        else -> "reason ${e.reason}"
    }

    private fun importanceName(i: Int): String = when {
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "on screen"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "foreground service"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "visible"
        i <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "perceptible"
        i < ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "in the background (service)"
        i < ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE -> "cached"
        else -> "gone"
    }

    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx")
    private fun time(ms: Long, zone: ZoneId) = TIME.format(Instant.ofEpochMilli(ms).atZone(zone))

    /** The report's text: which build and device, then each exit, the oldest first. */
    fun report(exits: List<Exit>, since: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val head = "Roxy TV ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.APPLICATION_ID}\n" +
            "${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n" +
            "Earlier runs that did not end well (Android's record, since ${time(since, zone)}):\n"
        val body = exits.joinToString("\n") { describe(it, zone) }
        return scrub(head + body).take(60_000)
    }

    fun describe(e: Exit, zone: ZoneId = ZoneId.systemDefault()): String = buildString {
        append("- ").append(time(e.at, zone)).append(": ").append(reasonName(e))
        append(", ").append(importanceName(e.importance))
        if (e.pssKb > 0) append(", pss ").append(e.pssKb / 1024).append(" MB")
        if (e.rssKb > 0) append(", rss ").append(e.rssKb / 1024).append(" MB")
        e.description?.takeIf { it.isNotBlank() }?.let { append("\n  ").append(it.trim().take(500)) }
        val detail = when (e.reason) {
            ApplicationExitInfo.REASON_ANR -> e.trace?.let { open -> readHead(open, ::anrHead) }
            ApplicationExitInfo.REASON_CRASH_NATIVE -> e.trace?.let { open -> runCatching { open()?.use { Tombstone.summary(readAtMost(it, TOMBSTONE_MAX)) } }.getOrNull() }
            else -> null
        }
        // An ANR's description is its subject already: said once.
        detail?.lines()?.filterNot { it.startsWith("Subject:") && e.description.orEmpty().contains(it.removePrefix("Subject:").trim().take(60)) }
            ?.filter { it.isNotBlank() }?.forEach { append("\n    ").append(it) }
        append('\n')
    }

    private const val TOMBSTONE_MAX = 4 shl 20

    /** The first [max] bytes of [input] (InputStream.readNBytes is API 33). */
    private fun readAtMost(input: InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() < max) {
            val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun readHead(open: () -> InputStream?, pick: (Sequence<String>) -> String): String? =
        runCatching { open()?.bufferedReader()?.use { pick(it.lineSequence()) } }.getOrNull()

    /**
     * The part of an ANR's thread dump worth sending: its subject (what Android waited for)
     * and the main thread's stack, which is what did not answer. The rest (every other
     * thread of the process) can be megabytes.
     */
    fun anrHead(lines: Sequence<String>): String {
        val out = ArrayList<String>()
        var inMain = false
        var frames = 0
        for (l in lines) {
            if (l.startsWith("Subject:")) out += l.trim()
            if (!inMain && l.startsWith("\"main\"")) { inMain = true; out += l; continue }
            if (inMain) {
                if (l.isBlank()) break
                out += l
                if (l.trimStart().startsWith("at ") && ++frames >= 60) { out += "  ..."; break }
            }
        }
        return out.joinToString("\n").take(8_000)
    }

    /** Anything that looks like a sign-in or a key is left out of what is sent (an address in a description, a header). */
    fun scrub(text: String): String = text
        .replace(Regex("""(?i)\b(token|api_key|apikey|key)=[^&\s"']+"""), "$1=…")
        .replace(Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+"""), "Bearer …")

    /**
     * A native crash's tombstone (API 31+: Android's protobuf, `tombstone.proto` of debuggerd)
     * read for its signal, abort message, causes and the crashing thread's frames. Only the
     * few fields named here are read; the rest is stepped over.
     */
    object Tombstone {
        fun summary(bytes: ByteArray): String? = runCatching { read(bytes) }.getOrNull()

        private class Frame(val relPc: Long, val function: String, val offset: Long, val file: String)
        private class Thread(val id: Long, val name: String, val frames: List<Frame>)

        private fun read(b: ByteArray): String? {
            var tid = -1L
            var signal: String? = null
            var abort: String? = null
            val causes = ArrayList<String>()
            val threads = ArrayList<Thread>()
            val top = Reader(b, 0, b.size)
            while (true) {
                val (field, wire) = top.tag() ?: break
                when {
                    field == 6 && wire == 0 -> tid = top.varint()
                    field == 10 && wire == 2 -> signal = signalOf(top.sub())
                    field == 14 && wire == 2 -> abort = top.string()
                    field == 15 && wire == 2 -> top.sub().let { c -> while (true) { val (f, w) = c.tag() ?: break; if (f == 1 && w == 2) causes += c.string() else c.skip(w) } }
                    field == 16 && wire == 2 -> threadOf(top.sub())?.let { threads += it }
                    else -> top.skip(wire)
                }
            }
            if (signal == null && abort == null && threads.isEmpty()) return null
            val crashed = threads.firstOrNull { it.id == tid } ?: threads.firstOrNull()
            return buildString {
                signal?.let { append(it) }
                abort?.takeIf { it.isNotBlank() }?.let { append("\nabort: ").append(it.take(500)) }
                causes.take(3).forEach { append("\ncause: ").append(it.take(300)) }
                if (crashed != null) {
                    append("\nthread \"").append(crashed.name).append("\" (tid ").append(crashed.id).append("):")
                    crashed.frames.take(40).forEachIndexed { i, f ->
                        append("\n  #%02d pc %016x  %s".format(i, f.relPc, f.file.substringAfterLast('/')))
                        if (f.function.isNotEmpty()) append(" (").append(f.function).append('+').append(f.offset).append(')')
                    }
                }
            }.trim()
        }

        private fun signalOf(r: Reader): String {
            var number = 0L; var name = ""; var code = 0L; var codeName = ""; var fault: Long? = null
            while (true) {
                val (f, w) = r.tag() ?: break
                when {
                    f == 1 && w == 0 -> number = r.varint()
                    f == 2 && w == 2 -> name = r.string()
                    f == 3 && w == 0 -> code = r.varint()
                    f == 4 && w == 2 -> codeName = r.string()
                    f == 9 && w == 0 -> fault = r.varint()
                    else -> r.skip(w)
                }
            }
            return "signal $number ($name), code $code ($codeName)" + (fault?.let { ", fault addr 0x%x".format(it) } ?: "")
        }

        /** A map entry of `threads`: key 1, the Thread 2. */
        private fun threadOf(entry: Reader): Thread? {
            var t: Thread? = null
            while (true) {
                val (f, w) = entry.tag() ?: break
                if (f == 2 && w == 2) {
                    val r = entry.sub()
                    var id = 0L; var name = ""; val frames = ArrayList<Frame>()
                    while (true) {
                        val (tf, tw) = r.tag() ?: break
                        when {
                            tf == 1 && tw == 0 -> id = r.varint()
                            tf == 2 && tw == 2 -> name = r.string()
                            tf == 4 && tw == 2 -> frames += frameOf(r.sub())
                            else -> r.skip(tw)
                        }
                    }
                    t = Thread(id, name, frames)
                } else entry.skip(w)
            }
            return t
        }

        private fun frameOf(r: Reader): Frame {
            var relPc = 0L; var function = ""; var offset = 0L; var file = ""
            while (true) {
                val (f, w) = r.tag() ?: break
                when {
                    f == 1 && w == 0 -> relPc = r.varint()
                    f == 4 && w == 2 -> function = r.string()
                    f == 5 && w == 0 -> offset = r.varint()
                    f == 6 && w == 2 -> file = r.string()
                    else -> r.skip(w)
                }
            }
            return Frame(relPc, function, offset, file)
        }

        /** Protocol Buffers' wire format, as little of it as is read here. */
        private class Reader(private val b: ByteArray, private var p: Int, private val end: Int) {
            fun tag(): Pair<Int, Int>? {
                if (p >= end) return null
                val t = varint()
                return (t ushr 3).toInt() to (t and 7).toInt()
            }

            fun varint(): Long {
                var v = 0L
                var shift = 0
                while (true) {
                    check(p < end && shift < 64) { "bad varint" }
                    val x = b[p++].toInt()
                    v = v or ((x and 0x7f).toLong() shl shift)
                    if (x and 0x80 == 0) return v
                    shift += 7
                }
            }

            private fun length(): Int {
                val n = varint()
                check(n >= 0 && n <= end - p) { "bad length" }
                return n.toInt()
            }

            fun sub(): Reader { val n = length(); val r = Reader(b, p, p + n); p += n; return r }
            fun string(): String { val n = length(); val s = String(b, p, n, Charsets.UTF_8); p += n; return s }

            fun skip(wire: Int) {
                when (wire) {
                    0 -> varint()
                    1 -> { check(end - p >= 8); p += 8 }
                    2 -> { val n = length(); p += n }
                    5 -> { check(end - p >= 4); p += 4 }
                    else -> error("wire type $wire")
                }
            }
        }
    }
}
