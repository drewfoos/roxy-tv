package tv.roxy.tv.music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max

/**
 * A picture of the listener's own as the player's background (Namida's "image"
 * background). Chosen with Android's photo picker (no permission: the picker hands over
 * the one picture chosen), made small enough to blur (at most [LONGEST] pixels on its
 * longest side, turned upright), and kept in the app's own folder only: it is never sent
 * anywhere. One picture at a time; choosing another replaces it whole.
 */
object BackdropPicture {
    /** The most pixels on the picture's longest side: the background is blurred, more would only cost memory. */
    const val LONGEST = 1440

    /** The largest file taken as a picture. */
    const val MOST_BYTES = 64 * 1024 * 1024

    private val _version = MutableStateFlow(0)

    /** Moves on each time the picture is replaced or dropped: what shows it reads it again. */
    val version: StateFlow<Int> = _version

    fun file(context: Context): File = File(context.filesDir, "backdrop/picture.jpg")

    fun has(context: Context): Boolean = file(context).isFile

    /** Makes the picture at [uri] the background. False: it could not be read as a picture, or not written (what was there stays). */
    suspend fun take(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val picture = try {
            // Read whole first (a photo is a few megabytes; more than MOST_BYTES is not taken), then decoded from memory, turned upright by its own marks.
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    out.write(chunk, 0, n)
                    if (out.size() > MOST_BYTES) error("larger than $MOST_BYTES bytes")
                }
                out.toByteArray()
            } ?: error("nothing to read")
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                val (w, h) = info.size.width to info.size.height
                val longest = max(w, h)
                if (longest > LONGEST) decoder.setTargetSize(w * LONGEST / longest, h * LONGEST / longest)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (e: Exception) {
            Timber.w(e, "music: the picture chosen for the background could not be read")
            return@withContext false
        }
        val bytes = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        picture.recycle()
        if (!writeBytesWhole(file(context), bytes)) return@withContext false
        _version.value++
        true
    }

    /** The picture as kept, or null when there is none (or it cannot be read). */
    suspend fun load(context: Context): Bitmap? = withContext(Dispatchers.IO) {
        file(context).takeIf { it.isFile }?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }
    }

    /** Lets the picture go. */
    fun forget(context: Context) {
        file(context).delete()
        _version.value++
    }

    /** The picture's bytes put in the file's place whole, or nothing changed (as writeWhole does for text). */
    internal fun writeBytesWhole(file: File, bytes: ByteArray): Boolean {
        val next = File(file.path + ".new")
        return try {
            file.parentFile?.mkdirs()
            FileOutputStream(next).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (e: Exception) {
            Timber.w(e, "music: the background picture could not be written; the one there stays")
            next.delete()
            false
        }
    }
}
