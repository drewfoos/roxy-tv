package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * The player's own controls, drawn as lines with round ends and nothing filled: the airy
 * kind of drawing the reference's look has (its icons are a set of their own, which is
 * not ours to take; these few are drawn here, from nothing but a triangle and two bars).
 */
object MusicIcons {
    private fun lines(name: String, width: Float = 1.7f, filled: Boolean = false, draw: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
            path(fill = if (filled) SolidColor(Color.Black) else null, stroke = SolidColor(Color.Black), strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = draw)
        }.build()

    /** A ring about ([cx], [cy]). */
    private fun PathBuilder.ring(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy); arcToRelative(r, r, 0f, true, true, 2 * r, 0f); arcToRelative(r, r, 0f, true, true, -2 * r, 0f); close()
    }

    /** A frame with three bars in it: the library in figures. */
    val Chart: ImageVector by lazy {
        lines("chart") {
            moveTo(7f, 4f); lineTo(17f, 4f); quadTo(20f, 4f, 20f, 7f); lineTo(20f, 17f); quadTo(20f, 20f, 17f, 20f); lineTo(7f, 20f)
            quadTo(4f, 20f, 4f, 17f); lineTo(4f, 7f); quadTo(4f, 4f, 7f, 4f); close()
            moveTo(8.2f, 16.4f); lineTo(8.2f, 12.8f); moveTo(12f, 16.4f); lineTo(12f, 7.8f); moveTo(15.8f, 16.4f); lineTo(15.8f, 10.6f)
        }
    }

    /** Two lines across, each with a knob at a place of its own: something is chosen. */
    val Sliders: ImageVector by lazy {
        lines("sliders") {
            moveTo(3.7f, 7.2f); lineTo(11.4f, 7.2f); moveTo(17.4f, 7.2f); lineTo(20.3f, 7.2f); ring(14.4f, 7.2f, 3f)
            moveTo(3.7f, 16.8f); lineTo(6.6f, 16.8f); moveTo(12.6f, 16.8f); lineTo(20.3f, 16.8f); ring(9.6f, 16.8f, 3f)
        }
    }

    /** Three small rings, one over the other: what more can be done with a row. Light, where three filled dots weigh on every row of a list. */
    val More: ImageVector by lazy {
        lines("more", width = 1.3f) { for (cy in listOf(5.4f, 12f, 18.6f)) ring(12f, cy, 1.55f) }
    }

    val Play: ImageVector by lazy {
        lines("play") { moveTo(8.2f, 5.6f); lineTo(18.6f, 12f); lineTo(8.2f, 18.4f); close() }
    }

    /** Two upright bars with round corners. */
    val Pause: ImageVector by lazy {
        lines("pause") {
            for (x in listOf(6.6f, 14f)) {
                moveTo(x + 1.3f, 5.2f); lineTo(x + 2.1f, 5.2f); quadTo(x + 3.4f, 5.2f, x + 3.4f, 6.5f); lineTo(x + 3.4f, 17.5f); quadTo(x + 3.4f, 18.8f, x + 2.1f, 18.8f)
                lineTo(x + 1.3f, 18.8f); quadTo(x, 18.8f, x, 17.5f); lineTo(x, 6.5f); quadTo(x, 5.2f, x + 1.3f, 5.2f); close()
            }
        }
    }

    val Previous: ImageVector by lazy {
        lines("previous") { moveTo(6.2f, 5.8f); lineTo(6.2f, 18.2f); moveTo(18.4f, 5.9f); lineTo(9.6f, 12f); lineTo(18.4f, 18.1f); close() }
    }

    /**
     * The tabs of the music's bar, in the same hand: a house, a note in a frame, lines with a
     * note, a glass. They stand in a row, so each is as large as the next to the eye: about 18
     * of the 24 each way, a frame a little less than what comes to a point or is round
     * (MusicIconSizeTest; the owner, 2026-12-27: "feel like they are different size").
     */
    val Home: ImageVector by lazy {
        lines("home") {
            moveTo(3.7f, 10.4f); lineTo(12f, 3.7f); lineTo(20.3f, 10.4f); lineTo(20.3f, 18.5f); quadTo(20.3f, 20.2f, 18.6f, 20.2f); lineTo(5.4f, 20.2f); quadTo(3.7f, 20.2f, 3.7f, 18.5f); close()
            moveTo(9.7f, 20.2f); lineTo(9.7f, 14.6f); lineTo(14.3f, 14.6f); lineTo(14.3f, 20.2f)
        }
    }

    val Library: ImageVector by lazy {
        lines("library") {
            moveTo(6.4f, 4f); lineTo(17.6f, 4f); quadTo(20f, 4f, 20f, 6.4f); lineTo(20f, 17.6f); quadTo(20f, 20f, 17.6f, 20f); lineTo(6.4f, 20f); quadTo(4f, 20f, 4f, 17.6f); lineTo(4f, 6.4f); quadTo(4f, 4f, 6.4f, 4f); close()
            moveTo(13.2f, 14.6f); lineTo(13.2f, 8f); lineTo(16.2f, 9f)
            moveTo(13.2f, 14.6f); arcTo(1.9f, 1.9f, 0f, true, true, 9.4f, 14.6f); arcTo(1.9f, 1.9f, 0f, true, true, 13.2f, 14.6f)
        }
    }

    val Playlists: ImageVector by lazy {
        lines("playlists") {
            moveTo(3.7f, 4.4f); lineTo(16.6f, 4.4f)
            moveTo(3.7f, 10.9f); lineTo(13f, 10.9f)
            moveTo(3.7f, 17.4f); lineTo(9f, 17.4f)
            moveTo(17.4f, 17.9f); lineTo(17.4f, 9.4f); lineTo(20.3f, 10.5f)
            moveTo(17.4f, 17.9f); arcTo(2f, 2f, 0f, true, true, 13.4f, 17.9f); arcTo(2f, 2f, 0f, true, true, 17.4f, 17.9f)
        }
    }

    val Search: ImageVector by lazy {
        lines("search") {
            moveTo(17.9f, 10.8f); arcTo(7.1f, 7.1f, 0f, true, true, 3.7f, 10.8f); arcTo(7.1f, 7.1f, 0f, true, true, 17.9f, 10.8f)
            moveTo(16f, 16f); lineTo(20.3f, 20.3f)
        }
    }

    val Next: ImageVector by lazy {
        lines("next") { moveTo(17.8f, 5.8f); lineTo(17.8f, 18.2f); moveTo(5.6f, 5.9f); lineTo(14.4f, 12f); lineTo(5.6f, 18.1f); close() }
    }

    // The row at the open player's foot, in the same hand as the row over it (the owner, 2026-12-27: "they feel like they
    // are from different icon libraries"; they were the stock set's: two with sharp corners, two with a heavy filled note).

    /** Two ways that cross, each with an arrow's head: a random order. */
    val Shuffle: ImageVector by lazy {
        lines("shuffle") {
            moveTo(4f, 7.2f); lineTo(6.2f, 7.2f); quadTo(8.2f, 7.2f, 9.4f, 8.8f); lineTo(14.2f, 15.2f); quadTo(15.4f, 16.8f, 17.4f, 16.8f); lineTo(20f, 16.8f)
            moveTo(4f, 16.8f); lineTo(6.2f, 16.8f); quadTo(8.2f, 16.8f, 9.4f, 15.2f); lineTo(10f, 14.4f)
            moveTo(13.6f, 9.6f); lineTo(14.2f, 8.8f); quadTo(15.4f, 7.2f, 17.4f, 7.2f); lineTo(20f, 7.2f)
            moveTo(17.6f, 4.8f); lineTo(20f, 7.2f); lineTo(17.6f, 9.6f)
            moveTo(17.6f, 14.4f); lineTo(20f, 16.8f); lineTo(17.6f, 19.2f)
        }
    }

    /** A round of two halves, each with an arrow's head. */
    private fun PathBuilder.round() {
        moveTo(4f, 11.4f); lineTo(4f, 10.2f); quadTo(4f, 7f, 7.2f, 7f); lineTo(20f, 7f)
        moveTo(17.6f, 4.6f); lineTo(20f, 7f); lineTo(17.6f, 9.4f)
        moveTo(20f, 12.6f); lineTo(20f, 13.8f); quadTo(20f, 17f, 16.8f, 17f); lineTo(4f, 17f)
        moveTo(6.4f, 14.6f); lineTo(4f, 17f); lineTo(6.4f, 19.4f)
    }

    val Repeat: ImageVector by lazy { lines("repeat") { round() } }

    /** The round with a 1 in it: the one song again. */
    val RepeatOne: ImageVector by lazy { lines("repeat one") { round(); moveTo(11f, 10.9f); lineTo(12.4f, 10.1f); lineTo(12.4f, 14f) } }

    /** What is said, in lines, with a note at its corner: a song's words. */
    val Lyrics: ImageVector by lazy {
        lines("lyrics") {
            moveTo(12.4f, 4.6f); lineTo(6.4f, 4.6f); quadTo(4f, 4.6f, 4f, 7f); lineTo(4f, 19.6f); lineTo(7.4f, 16.6f); lineTo(17.6f, 16.6f); quadTo(20f, 16.6f, 20f, 14.2f); lineTo(20f, 13.4f)
            moveTo(7.8f, 8.6f); lineTo(11.6f, 8.6f)
            moveTo(7.8f, 12.4f); lineTo(12.4f, 12.4f)
            moveTo(18.2f, 9.6f); lineTo(18.2f, 3.8f); lineTo(20.6f, 4.8f)
            moveTo(18.2f, 9.6f); arcTo(1.5f, 1.5f, 0f, true, true, 15.2f, 9.6f); arcTo(1.5f, 1.5f, 0f, true, true, 18.2f, 9.6f)
        }
    }

    /** What is up next: the songs in lines, with a note (the same drawing as the lists of songs have). */
    val Queue: ImageVector get() = Playlists

    private fun PathBuilder.heart() {
        moveTo(12f, 19.5f); curveTo(12f, 19.5f, 3.9f, 14.7f, 3.9f, 9.3f); curveTo(3.9f, 6.7f, 5.9f, 4.9f, 8.1f, 4.9f); curveTo(9.8f, 4.9f, 11.2f, 5.8f, 12f, 7.2f)
        curveTo(12.8f, 5.8f, 14.2f, 4.9f, 15.9f, 4.9f); curveTo(18.1f, 4.9f, 20.1f, 6.7f, 20.1f, 9.3f); curveTo(20.1f, 14.7f, 12f, 19.5f, 12f, 19.5f); close()
    }

    /** Not liked: a heart's line; and liked: the same heart, full. */
    val Heart: ImageVector by lazy { lines("heart") { heart() } }
    val HeartFull: ImageVector by lazy { lines("heart full", filled = true) { heart() } }

    /** Puts away what lies over the page. */
    val Down: ImageVector by lazy { lines("down") { moveTo(6f, 9.2f); lineTo(12f, 15.2f); lineTo(18f, 9.2f) } }
}
