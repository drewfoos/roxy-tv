package tv.roxy.tv.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.TrickplayManifest

/**
 * Seek-preview thumbnails for one source: the server's manifest, its sheets fetched on
 * demand (a sheet is ~600 KB of JPEG and holds 100 tiles, 1000 s of the file), and the tiles
 * cut out of them.
 *
 * What is drawn is a tile's own picture ([tile]), never its sheet: a sheet drawn with a
 * source rectangle went to the GPU whole the first time, 3200x1800 for one 320x180 tile.
 * Measured on the TV (0.8.20): that upload took 37.5 ms of the render thread at the first
 * preview of each sheet, while mpv held the same GPU.
 *
 * And what is kept is bounded: the sheets as the server sent them (their JPEG), at most
 * [SHEETS_DECODED] of them decoded at a time, in 16 bits a pixel (a preview needs no more),
 * and the last [TILES_KEPT] tiles. Every sheet was kept decoded in 32 bits, 23 MB each, until
 * the item changed: one scrub cost 25 MB of native memory and a two-hour film could hold
 * 184 MB on a TV with 0.66 GB free while it plays (lifecycle audit, L3). [close] lets all of
 * it go when the session is done with this source.
 */
class TrickplayPreview internal constructor(
    val manifest: TrickplayManifest,
    private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    /** The bytes of sheet n (a picture the platform decodes). */
    private val fetchSheet: suspend (Int) -> ByteArray,
) {
    constructor(api: RoxyApi, sourceId: String, manifest: TrickplayManifest) :
        this(manifest, fetchSheet = { n -> api.bytes(api.trickplaySheetUrl(sourceId, n)) })

    // Written on the IO thread, read from the main thread when the bar draws.
    private val fetched = ConcurrentHashMap<Int, ByteArray>()
    /** The sheets that did not come, and when. */
    private val failed = ConcurrentHashMap<Int, Long>()
    private val lock = Mutex()
    @Volatile private var closed = false
    /** The sheets decoded lately, newest last (let go here, by [load], not by the map). */
    private val decoded = LinkedHashMap<Int, Bitmap>(SHEETS_DECODED + 1, 0.75f, true)
    /** The tiles cut lately, newest last; a scrub walks them in order. */
    private val tiles = kept<ImageBitmap>(TILES_KEPT)

    /** How many sheets are decoded now (for the tests). */
    internal val sheetsDecoded: Int get() = synchronized(decoded) { decoded.size }

    /** Tile [index] cut out of its sheet, fetching and decoding the sheet on first use; null while unavailable. */
    suspend fun tile(index: Int): ImageBitmap? {
        if (closed || index < 0 || index >= manifest.count) return null
        cachedTile(index)?.let { return it }
        val n = manifest.sheetOf(index)
        if (!load(n)) return null
        return withContext(Dispatchers.Default) {
            // Cut while the sheet is held: a sheet let go is recycled under the same hold.
            synchronized(decoded) {
                val sheet = decoded[n] ?: return@withContext null
                val x = manifest.columnOf(index) * manifest.width
                val y = manifest.rowOf(index) * manifest.height
                // A sheet smaller than its manifest says (the last one of a file may hold fewer rows).
                if (manifest.width <= 0 || manifest.height <= 0 || x + manifest.width > sheet.width || y + manifest.height > sheet.height) return@withContext null
                // (A sheet of one tile would come back as itself, and go with the sheet.)
                val cut = Bitmap.createBitmap(sheet, x, y, manifest.width, manifest.height).let { if (it === sheet) sheet.copy(sheet.config ?: Bitmap.Config.RGB_565, false) else it }
                cut.asImageBitmap().also { img -> synchronized(tiles) { tiles[index] = img } }
            }
        }
    }

    /** Tile [index] if it was cut already (for a synchronous draw). */
    fun cachedTile(index: Int): ImageBitmap? = synchronized(tiles) { tiles[index] }

    /** Lets every sheet and tile go: the session is done with this source. */
    fun close() {
        closed = true
        synchronized(decoded) { decoded.values.forEach { it.recycle() }; decoded.clear() }
        synchronized(tiles) { tiles.clear() }
        fetched.clear()
    }

    /** Sheet n decoded and held among the [SHEETS_DECODED] newest, fetching it on first use; false while unavailable. */
    private suspend fun load(n: Int): Boolean {
        if (n < 0 || n >= manifest.sheets) return false
        if (synchronized(decoded) { decoded[n] } != null) return true
        if (failed[n]?.let { now() - it < AGAIN_MS } == true) return false
        return lock.withLock {
            if (synchronized(decoded) { decoded[n] } != null) return@withLock true
            val sheet = withContext(Dispatchers.IO) {
                runCatching {
                    // Kept although nobody waits for it any more: a scrub gives a tile up at
                    // every step, and the call goes on to its end in any case. On a slow line a
                    // moving finger had the same sheet fetched again and again, and saw none.
                    val bytes = fetched[n] ?: withContext(NonCancellable) { fetchSheet(n).also { if (!closed) fetched[n] = it } }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })!!
                }.onFailure {
                    // A cancelled load (the scrub moved to another sheet, the bar went away)
                    // is not a failure: the sheet must stay loadable for the next request.
                    if (it is CancellationException) throw it
                    Timber.w(it, "trickplay sheet %d failed", n); failed[n] = now()
                }.getOrNull()
            } ?: return@withLock false
            synchronized(decoded) {
                if (closed) { sheet.recycle(); return@withLock false }
                decoded[n] = sheet
                // The oldest goes at once, not when the collector gets to it (23 MB a sheet before, 11.5 now).
                while (decoded.size > SHEETS_DECODED) decoded.remove(decoded.keys.first())?.recycle()
            }
            true
        }
    }

    internal companion object {
        /** Two sheets: a scrub across a sheet's edge keeps both sides (11.5 MB each in 16 bits). */
        const val SHEETS_DECODED = 2
        /** About 2.8 MB of 320x180 tiles: a long scrub's worth. */
        const val TILES_KEPT = 24
        /** A sheet that did not come is asked for again after this long: not at every step of a scrub, and not never. */
        const val AGAIN_MS = 10_000L

        private fun <T> kept(most: Int) = object : LinkedHashMap<Int, T>(most, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, T>?) = size > most
        }
    }
}
