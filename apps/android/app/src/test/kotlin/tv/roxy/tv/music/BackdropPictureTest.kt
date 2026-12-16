package tv.roxy.tv.music

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A picture of the listener's own as the player's background (BackdropPicture.kt). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class BackdropPictureTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    @After fun clean() = BackdropPicture.forget(context)

    private fun pictureFile(w: Int, h: Int): Uri {
        val file = File(context.cacheDir, "chosen-${w}x$h.png")
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366CC.toInt()) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(file)
    }

    @Test fun aPictureChosenIsKeptSmallInTheAppsOwnFolder() = runBlocking {
        assertFalse(BackdropPicture.has(context))
        val before = BackdropPicture.version.value
        assertTrue(BackdropPicture.take(context, pictureFile(4000, 3000)))
        assertTrue("kept under the app's own files", BackdropPicture.file(context).path.startsWith(context.filesDir.path))
        val kept = BackdropPicture.load(context)
        assertNotNull(kept)
        assertEquals("its longest side at most ${BackdropPicture.LONGEST}", BackdropPicture.LONGEST, maxOf(kept!!.width, kept.height))
        assertEquals("its shape kept", 4000f / 3000f, kept.width.toFloat() / kept.height, 0.01f)
        assertTrue("what shows it reads it again", BackdropPicture.version.value > before)
    }

    @Test fun aSmallPictureIsKeptAsItIs() = runBlocking {
        assertTrue(BackdropPicture.take(context, pictureFile(300, 500)))
        val kept = BackdropPicture.load(context)!!
        assertEquals(300 to 500, kept.width to kept.height)
    }

    @Test fun somethingThatIsNoPictureLeavesTheOneThereAsItWas() = runBlocking {
        assertTrue(BackdropPicture.take(context, pictureFile(300, 500)))
        val notOne = File(context.cacheDir, "notes.txt").apply { writeText("not a picture") }
        assertFalse(BackdropPicture.take(context, Uri.fromFile(notOne)))
        assertEquals(300, BackdropPicture.load(context)!!.width)
    }

    @Test fun letGoThereIsNone() = runBlocking {
        assertTrue(BackdropPicture.take(context, pictureFile(300, 500)))
        BackdropPicture.forget(context)
        assertFalse(BackdropPicture.has(context))
        assertNull(BackdropPicture.load(context))
    }

    @Test fun aPictureIsReplacedWholeOrNotAtAll() {
        val file = File(context.filesDir, "backdrop-test/picture.jpg")
        assertTrue(BackdropPicture.writeBytesWhole(file, byteArrayOf(1, 2, 3)))
        assertTrue(BackdropPicture.writeBytesWhole(file, byteArrayOf(4, 5)))
        assertEquals(listOf<Byte>(4, 5), file.readBytes().toList())
        assertFalse("nothing left beside it", File(file.path + ".new").exists())
        // A folder in the file's place cannot be written over: the call says so and leaves nothing behind.
        val blocked = File(context.filesDir, "backdrop-test/blocked").apply { mkdirs(); File(this, "inside").writeText("x") }
        assertFalse(BackdropPicture.writeBytesWhole(blocked, byteArrayOf(9)))
        assertFalse(File(blocked.path + ".new").exists())
    }
}
