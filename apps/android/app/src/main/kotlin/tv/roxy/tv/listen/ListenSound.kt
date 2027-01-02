package tv.roxy.tv.listen

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Another file answers than the one that was begun: a copy fetched anew, with other adverts in it. It is opened from its start again. */
class OtherBytes : IOException("the file was replaced while it played")

/**
 * Reads the sound of an item from the server, and makes sure that all of it is of ONE file.
 *
 * An MP3 is asked for with the table of its places in front (`?seek=frames`, docs/api/music.md),
 * which the server has only once the whole copy is there: an episode begun while it was still
 * being fetched is sent as it is. Asked for again in its middle (a jump) after the last of it had
 * come, the same address answered with the table in front: every place was then some hundred
 * kilobytes, half a minute, beside the one meant. So what the opening at the start was answered
 * with is what every later opening asks for, and one that answers with other bytes is refused
 * ([OtherBytes]): the player loads it anew where it was.
 */
@OptIn(UnstableApi::class)
class OneFileSource(private val upstream: DataSource, private val begun: ConcurrentHashMap<String, Begun>) : DataSource by upstream {
    /** How a file was begun. [tag]: the server's validator of these bytes. */
    data class Begun(val uri: Uri, val tag: String?)

    // (Delegation takes the interface's defaults from the interface, not from [upstream].)
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun addTransferListener(listener: TransferListener) = upstream.addTransferListener(listener)

    override fun open(spec: DataSpec): Long {
        val id = fileOf(spec.uri) ?: return upstream.open(spec)
        val first = begun[id]
        if (spec.position == 0L || first == null) {
            val framed = spec.uri.buildUpon().appendQueryParameter("seek", "frames").build()
            val size = upstream.open(spec.withUri(framed))
            val tag = tag()
            begun[id] = Begun(if (isFramed(tag)) framed else spec.uri, tag)
            return size
        }
        val size = upstream.open(spec.withUri(first.uri))
        val tag = tag()
        if (first.tag != null && tag != first.tag) {
            Timber.i("listen: the file was replaced while it played")
            begun.remove(id)
            upstream.close()
            throw OtherBytes()
        }
        return size
    }

    private fun tag(): String? = upstream.responseHeaders.entries.firstOrNull { it.key.equals("ETag", ignoreCase = true) }?.value?.firstOrNull()

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        private val begun = ConcurrentHashMap<String, Begun>()
        override fun createDataSource(): DataSource = OneFileSource(upstream.createDataSource(), begun)
    }

    companion object {
        /** The id of the listening side's file an address is of; null: another address. */
        fun fileOf(uri: Uri): String? {
            val path = uri.pathSegments
            val at = path.indexOf("listen")
            return path.getOrNull(at + 2)?.takeIf { at >= 0 && path.getOrNull(at + 1) == "files" && uri.scheme?.startsWith("http") == true }
        }

        /** Whether the server's validator is of a file with its table in front. */
        fun isFramed(tag: String?): Boolean = tag?.trim('"')?.endsWith("-frames1") == true
    }
}
