package tv.roxy.tv.manga

import android.os.SystemClock
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The server has the page and cannot give it: it is damaged in its file, or it is gone. Asking again brings the same. */
class PageDamaged(message: String) : IOException(message)

/**
 * Manga's pages on this phone, as the server sent them: a page read is not fetched again
 * for turning back to it or for opening the volume the next evening. A folder of files in
 * the system's cache, at most [most] bytes of them, the ones not looked at for longest
 * gone first. (Files of their own and not the picture loader's: a page is opened in parts
 * and at more than one size, for which its file is needed.)
 *
 * What is kept for reading offline, when that comes, is another folder that is asked
 * first; nothing here is it.
 */
class PageFiles(
    private val dir: File,
    private val http: () -> OkHttpClient,
    private val line: Line,
    /** What a page at an address is kept under: the same at each of the server's addresses. */
    private val keyOf: (url: String) -> String = { it },
    private val most: Long = 300L * 1024 * 1024,
) {
    private val part = AtomicInteger()
    private val since = AtomicInteger()

    private fun fileOf(url: String): File =
        File(dir, MessageDigest.getInstance("SHA-1").digest(keyOf(url).toByteArray()).joinToString("") { "%02x".format(it) })

    fun has(url: String): Boolean = fileOf(url).exists()

    /** Its file did not hold a picture: fetched anew the next time. */
    fun forget(url: String) { fileOf(url).delete() }

    /** The page's file, fetched if it is not here. Cancelled, the download stops at once. */
    suspend fun file(url: String): File = withContext(Dispatchers.IO) {
        val file = fileOf(url)
        if (file.exists()) { file.setLastModified(System.currentTimeMillis()); return@withContext file }
        dir.mkdirs()
        val coming = File(dir, file.name + "." + part.incrementAndGet() + PART)
        val call = http().newCall(Request.Builder().url(url).get().build())
        val done = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { if (!done.get()) call.cancel() }
        }
        try {
            call.execute().use { r ->
                if (r.code == 404 || r.code == 422) throw PageDamaged("HTTP ${r.code}")
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                val from = SystemClock.elapsedRealtime()
                val bytes = coming.outputStream().use { r.body.byteStream().copyTo(it, 64 * 1024) }
                line.add(from, SystemClock.elapsedRealtime(), bytes)
            }
            ensureActive()
            if (!coming.renameTo(file) && !file.exists()) throw IOException("a page could not be kept")
            if (since.getAndIncrement() % 40 == 0) trim()
            file
        } catch (e: IOException) {
            ensureActive() // stopped because nobody waits for it: that is a cancellation
            throw e
        } finally {
            done.set(true)
            watcher.cancel()
            coming.delete()
        }
    }

    /** Lets the oldest go when there is too much, and what a download that was cut off left. */
    internal fun trim() {
        val all = dir.listFiles().orEmpty()
        val old = System.currentTimeMillis() - 60 * 60_000
        val (parts, pages) = all.partition { it.name.endsWith(PART) }
        parts.filter { it.lastModified() < old }.forEach { it.delete() }
        var total = pages.sumOf { it.length() }
        if (total <= most) return
        for (f in pages.sortedBy { it.lastModified() }) {
            if (total <= most * 4 / 5) break
            total -= f.length()
            f.delete()
        }
    }

    private companion object { const val PART = ".part" }
}
