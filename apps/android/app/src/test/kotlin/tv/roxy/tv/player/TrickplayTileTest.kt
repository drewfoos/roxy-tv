package tv.roxy.tv.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.graphics.asAndroidBitmap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.api.TrickplayManifest
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/**
 * Seek previews on the TV. A preview draws the tile's own picture, never its sheet: drawn
 * with a source rectangle, a 3200x1800 sheet went to the GPU whole at the first preview,
 * 37.5 ms of the TV's render thread (0.8.20) while mpv held the same GPU. And what is kept
 * is bounded: every sheet stayed decoded at 23 MB until the item changed (lifecycle audit
 * L3: 184 MB for a two-hour film).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrickplayTileTest {
    // Four sheets of 4x3 tiles of 32x18, the last one with two rows only; each tile its own colour.
    private val manifest = TrickplayManifest(intervalMs = 10_000, width = 32, height = 18, columns = 4, rows = 3, count = 48, sheets = 4)
    private fun colourOf(tile: Int) = Color.rgb((10 * tile) % 256, (255 - 5 * tile) % 256, (37 * tile) % 256)
    private val fetches = mutableListOf<Int>()

    private fun sheetBytes(n: Int): ByteArray {
        fetches += n
        val rows = if (n == manifest.sheets - 1) 2 else 3
        val sheet = Bitmap.createBitmap(manifest.width * manifest.columns, manifest.height * rows, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        val paint = Paint()
        for (r in 0 until rows) for (c in 0 until manifest.columns) {
            paint.color = colourOf(n * manifest.perSheet + r * manifest.columns + c)
            canvas.drawRect((c * manifest.width).toFloat(), (r * manifest.height).toFloat(), ((c + 1) * manifest.width).toFloat(), ((r + 1) * manifest.height).toFloat(), paint)
        }
        return ByteArrayOutputStream().also { sheet.compress(Bitmap.CompressFormat.JPEG, 100, it) }.toByteArray()
    }

    private val preview = TrickplayPreview(manifest) { n -> sheetBytes(n) }

    /** Within what a JPEG (as the server sends) in 16 bits a pixel keeps of a colour. */
    private fun assertNear(what: String, want: Int, got: Int) {
        val near = abs(Color.red(want) - Color.red(got)) <= 12 && abs(Color.green(want) - Color.green(got)) <= 12 && abs(Color.blue(want) - Color.blue(got)) <= 12
        assertTrue("$what: ${Integer.toHexString(want)} != ${Integer.toHexString(got)}", near)
    }

    @Test fun aTileIsItsOwnPicture() = runBlocking {
        for (tile in listOf(0, 5, 11, 12, 17, 41)) {
            val img = preview.tile(tile)!!.asAndroidBitmap()
            assertEquals("tile $tile is a tile's size, not its sheet's", manifest.width to manifest.height, img.width to img.height)
            assertNear("tile $tile shows itself", colourOf(tile), img.getPixel(manifest.width / 2, manifest.height / 2))
        }
    }

    @Test fun aTileCutIsKeptForTheNextDraw() = runBlocking {
        assertNull(preview.cachedTile(6))
        val first = preview.tile(6)
        assertSame(first, preview.cachedTile(6))
        assertSame(first, preview.tile(6))
    }

    @Test fun aTileTheSheetDoesNotHoldIsNone() = runBlocking {
        // Tile 45 would be on the third row of the last sheet, which has two.
        assertNull(preview.tile(45))
        assertNull(preview.tile(48))
        assertNull(preview.tile(-1))
    }

    @Test fun aScrubAcrossTheFilmKeepsTwoSheetsInSixteenBits() = runBlocking {
        for (tile in 0 until 44 step 3) preview.tile(tile)
        assertEquals("two sheets decoded at most", TrickplayPreview.SHEETS_DECODED, preview.sheetsDecoded)
        assertEquals("in 16 bits", Bitmap.Config.RGB_565, preview.tile(1)!!.asAndroidBitmap().config)
        // Back to the start: the first sheet is decoded again from what the server sent, not fetched again.
        assertNear("tile 2 again", colourOf(2), preview.tile(2)!!.asAndroidBitmap().getPixel(3, 3))
        assertEquals("each sheet fetched once", listOf(0, 1, 2, 3), fetches)
    }

    @Test fun closedItKeepsNothing() = runBlocking {
        preview.tile(3); preview.tile(20)
        preview.close()
        assertEquals(0, preview.sheetsDecoded)
        assertNull(preview.cachedTile(3))
        assertNull("and makes nothing more", preview.tile(30))
        assertEquals(0, preview.sheetsDecoded)
    }
}
