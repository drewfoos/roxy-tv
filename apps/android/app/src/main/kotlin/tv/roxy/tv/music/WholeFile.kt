package tv.roxy.tv.music

import timber.log.Timber
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Makes [text] the whole content of [file], or leaves the file as it was, and says which.
 * The text is written beside the file and put in its place in one step (a rename, which
 * replaces what is there or does nothing). What was there is never deleted first: when the
 * step failed (a full disk, a folder that cannot be written), the delete went through and
 * the rename after it did not, and the queue or the listens kept until then were gone.
 */
internal fun writeWhole(file: File, text: String, move: (File, File) -> Unit = ::moveOver): Boolean {
    val next = File(file.path + ".new")
    return try {
        file.parentFile?.mkdirs()
        next.writeText(text)
        move(next, file)
        true
    } catch (e: Exception) {
        Timber.w(e, "music: %s could not be written; what was kept stays as it was", file.name)
        next.delete()
        false
    }
}

private fun moveOver(from: File, to: File) {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
