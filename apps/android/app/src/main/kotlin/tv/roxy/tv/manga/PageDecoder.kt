package tv.roxy.tv.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import tv.roxy.tv.api.PageSize
import java.io.File
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The highest piece of a page drawn as one picture: a webtoon's page is eight screens high, more than one may be. */
const val SLICE_PX = 2048

/** The most pixels one picture of a page may have (64 MB): some pages are 4074 x 3056. */
private const val MOST_PIXELS = 16_000_000

/** In how many pieces a page drawn [height] pixels high is opened. */
fun slicesOf(height: Float): Int = maxOf(1, ceil(height / SLICE_PX).toInt())

/** The size a picture of [w] x [h] is opened at to be drawn [width] wide: never larger than it is, nor than memory should hold. */
fun decodedSize(w: Int, h: Int, width: Int): PageSize {
    var scale = minOf(1f, width.toFloat() / w)
    if (w * scale * h * scale > MOST_PIXELS) scale = sqrt(MOST_PIXELS.toFloat() / w / h)
    return PageSize(maxOf(1, (w * scale).roundToInt()), maxOf(1, (h * scale).roundToInt()))
}

/** By how much a piece of a page [has] pixels wide is thinned as it is read to be drawn [width] wide: a power of two, never to less than it is drawn at. */
fun sampleFor(has: Int, width: Int): Int {
    var by = 1
    while (has / (by * 2) >= width) by *= 2
    return by
}

/** Opens pages' files as pictures, at the size they are drawn at and two at a time, off the main thread. */
object PageDecoder {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val hands = Dispatchers.Default.limitedParallelism(2)

    /** What the file's picture measures; null: it is none. */
    suspend fun measure(file: File): PageSize? = withContext(hands) {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        PageSize(o.outWidth, o.outHeight).takeIf { it.known }
    }

    /** Piece [slice] of [of] of the page in [file], from its top, to be drawn [width] pixels wide. Throws [IOException] when the file holds no picture. */
    suspend fun open(file: File, width: Int, slice: Int = 0, of: Int = 1): Bitmap = withContext(hands) {
        // (The finer readers are the phone's own: on a computer they take the test's process down with them.)
        if (tv.roxy.tv.RoxyApp.underUnitTest()) return@withContext plain(file, width, slice, of) ?: throw IOException("not a picture")
        try {
            if (of <= 1) whole(file, width) else piece(file, width, slice, of)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // (a picture cut short, or of a kind the finer readers do not know)
            plain(file, width, slice, of) ?: throw IOException("not a picture this phone can open", e)
        }
    }

    private fun whole(file: File, width: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val to = decodedSize(info.size.width, info.size.height, width)
            decoder.setTargetSize(to.w, to.h)
        }

    /** Android's oldest way: it opens what there is of a picture that ends too soon, and a piece only by way of the whole. */
    private fun plain(file: File, width: Int, slice: Int, of: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val to = decodedSize(o.outWidth, o.outHeight, width)
        val read = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sampleFor(o.outWidth, to.w) }) ?: return null
        val top = (read.height.toLong() * slice / of).toInt()
        val part = if (of > 1) Bitmap.createBitmap(read, 0, top, read.width, (read.height.toLong() * (slice + 1) / of).toInt() - top) else read
        return if (part.width <= to.w) part else Bitmap.createScaledBitmap(part, to.w, maxOf(1, part.height * to.w / part.width), true)
    }

    private fun piece(file: File, width: Int, slice: Int, of: Int): Bitmap {
        @Suppress("DEPRECATION")
        val reader = if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(file.path) else BitmapRegionDecoder.newInstance(file.path, false)
        reader ?: throw IOException("not a picture this phone can open in pieces")
        try {
            val top = (reader.height.toLong() * slice / of).toInt()
            val bottom = (reader.height.toLong() * (slice + 1) / of).toInt()
            val how = BitmapFactory.Options().apply {
                inSampleSize = sampleFor(reader.width, width)
                inPreferredConfig = Bitmap.Config.HARDWARE
            }
            return reader.decodeRegion(Rect(0, top, reader.width, bottom), how) ?: throw IOException("a piece of a page could not be opened")
        } finally {
            reader.recycle()
        }
    }
}
