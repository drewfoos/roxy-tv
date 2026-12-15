package tv.roxy.tv.music

import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Makes [text] the whole content of [file], or leaves the file as it was, and says which.
 * The text is written beside the file and put in its place in one step (a rename, which
 * replaces what is there or does nothing). What was there is never deleted first: when the
 * step failed (a full disk, a folder that cannot be written), the delete went through and
 * the rename after it did not, and the queue or the listens kept until then were gone.
 *
 * With [sync] the new text is on the disk itself before it takes the file's place. A
 * rename can reach the disk before the bytes it names do: after a sudden loss of power the
 * file was then there under its name and empty, with the old content gone as well. Synced
 * first, what is found afterwards is the old file or the new one, whole. (The folder is
 * not synced after the rename: that could at worst bring the old file back, which is the
 * other of the two.) It costs a wait on the storage, so what is written every few seconds
 * and is little lost (the place in a song) goes without.
 */
internal fun writeWhole(
    file: File, text: String, sync: Boolean = true,
    move: (File, File) -> Unit = ::moveOver, toDisk: (FileOutputStream) -> Unit = { it.fd.sync() },
): Boolean {
    val next = File(file.path + ".new")
    return try {
        file.parentFile?.mkdirs()
        FileOutputStream(next).use { out ->
            out.write(text.toByteArray())
            out.flush()
            if (sync) toDisk(out)
        }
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
