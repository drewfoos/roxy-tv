package tv.roxy.tv.listen

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A file is read from one and the same copy of it, from the first byte to the last. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class OneFileSourceTest {
    private val opened = ArrayList<String>()
    private var closed = 0
    /** What the server answers with: an address, and the validator it says for it. */
    private var tagOf: (Uri) -> String? = { null }

    private inner class Server : DataSource {
        private var tag: String? = null
        override fun open(spec: DataSpec): Long { opened += spec.uri.toString() + "@" + spec.position; tag = tagOf(spec.uri); return 100 }
        override fun getResponseHeaders() = tag?.let { mapOf("etag" to listOf(it)) }.orEmpty()
        override fun read(buffer: ByteArray, offset: Int, length: Int) = C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = null
        override fun close() { closed++ }
        override fun addTransferListener(listener: TransferListener) {}
    }

    private val factory = OneFileSource.Factory { Server() }
    private val file = Uri.parse("http://roxy.test/v1/listen/files/f1")
    private fun open(at: Long, uri: Uri = file) { factory.createDataSource().open(DataSpec.Builder().setUri(uri).setPosition(at).build()) }
    private fun framed(uri: Uri) = uri.getQueryParameter("seek") == "frames"

    @Test fun `begun with its table in front, it is asked for that way in its middle too`() {
        tagOf = { if (framed(it)) "\"a-frames1\"" else "\"a\"" }
        open(0); open(5000)
        assertEquals(listOf("$file?seek=frames@0", "$file?seek=frames@5000"), opened)
    }

    // Begun while the server was still fetching it, it came without the table; asked for the same way after that,
    // it came with one, and every place was half a minute beside the one meant.
    @Test fun `begun before the server had all of it, it stays the file it was`() {
        var whole = false
        tagOf = { if (framed(it) && whole) "\"a-frames1\"" else "\"a\"" }
        open(0); whole = true; open(5000)
        assertEquals("$file@5000", opened.last())
        open(0); open(7000)
        assertEquals("begun anew, it is the better one from then on", "$file?seek=frames@7000", opened.last())
    }

    @Test fun `another file in its place is refused, and begun anew it is taken`() {
        tagOf = { "\"a\"" }; open(0); tagOf = { "\"b\"" }
        try { open(5000); fail("the bytes of another file were taken") } catch (_: OtherBytes) { }
        assertEquals("and let go of", 1, closed)
        open(0); open(5000)
        // Begun anew in its middle (a file whose places are known already): taken as well.
        tagOf = { "\"c\"" }
        try { open(6000); fail("the bytes of another file were taken") } catch (_: OtherBytes) { }
        open(7000); open(8000)
    }

    @Test fun `each file is one by itself, and what is no file of the server's goes through as it is`() {
        tagOf = { "\"a\"" }; open(0)
        tagOf = { "\"b\"" }; open(0, Uri.parse("http://roxy.test/v1/listen/files/f2")); open(10, Uri.parse("http://roxy.test/v1/listen/files/f2"))
        open(0, Uri.parse("file:///data/kept/f1")); assertEquals("file:///data/kept/f1@0", opened.last())
        assertNull(OneFileSource.fileOf(Uri.parse("http://roxy.test/v1/music/files/f1"))); assertEquals("f1", OneFileSource.fileOf(file))
        assertEquals("under a path of its own too", "f1", OneFileSource.fileOf(Uri.parse("https://home.test/roxy/v1/listen/files/f1")))
        assertTrue(OneFileSource.isFramed("\"x-frames1\"")); assertTrue(!OneFileSource.isFramed(null))
    }
}
