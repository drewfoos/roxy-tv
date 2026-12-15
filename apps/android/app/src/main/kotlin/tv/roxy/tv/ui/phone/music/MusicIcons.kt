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
    private fun lines(name: String, width: Float = 1.7f, draw: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
            path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = draw)
        }.build()

    /** A ring about ([cx], [cy]). */
    private fun PathBuilder.ring(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy); arcToRelative(r, r, 0f, true, true, 2 * r, 0f); arcToRelative(r, r, 0f, true, true, -2 * r, 0f); close()
    }

    /** A frame with three bars in it: the library in figures. */
    val Chart: ImageVector by lazy {
        lines("chart") {
            moveTo(7f, 3.5f); lineTo(17f, 3.5f); quadTo(20.5f, 3.5f, 20.5f, 7f); lineTo(20.5f, 17f); quadTo(20.5f, 20.5f, 17f, 20.5f); lineTo(7f, 20.5f)
            quadTo(3.5f, 20.5f, 3.5f, 17f); lineTo(3.5f, 7f); quadTo(3.5f, 3.5f, 7f, 3.5f); close()
            moveTo(8.2f, 16.4f); lineTo(8.2f, 12.8f); moveTo(12f, 16.4f); lineTo(12f, 7.8f); moveTo(15.8f, 16.4f); lineTo(15.8f, 10.6f)
        }
    }

    /** Two lines across, each with a knob at a place of its own: something is chosen. */
    val Sliders: ImageVector by lazy {
        lines("sliders") {
            moveTo(4f, 8f); lineTo(11.2f, 8f); moveTo(16.8f, 8f); lineTo(20f, 8f); ring(14f, 8f, 2.6f)
            moveTo(4f, 16f); lineTo(7.2f, 16f); moveTo(12.8f, 16f); lineTo(20f, 16f); ring(10f, 16f, 2.6f)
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

    /** The tabs of the music's bar, in the same hand: a house, a note in a frame, lines with a note, a glass. */
    val Home: ImageVector by lazy {
        lines("home") {
            moveTo(4f, 10.6f); lineTo(12f, 4.2f); lineTo(20f, 10.6f); lineTo(20f, 18.4f); quadTo(20f, 20f, 18.4f, 20f); lineTo(5.6f, 20f); quadTo(4f, 20f, 4f, 18.4f); close()
            moveTo(9.8f, 20f); lineTo(9.8f, 14.6f); lineTo(14.2f, 14.6f); lineTo(14.2f, 20f)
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
            moveTo(4f, 6.8f); lineTo(14f, 6.8f)
            moveTo(4f, 11.6f); lineTo(14f, 11.6f)
            moveTo(4f, 16.4f); lineTo(10f, 16.4f)
            moveTo(17.6f, 17f); lineTo(17.6f, 9.6f); lineTo(20.2f, 10.6f)
            moveTo(17.6f, 17f); arcTo(1.7f, 1.7f, 0f, true, true, 14.2f, 17f); arcTo(1.7f, 1.7f, 0f, true, true, 17.6f, 17f)
        }
    }

    val Search: ImageVector by lazy {
        lines("search") {
            moveTo(17.4f, 10.9f); arcTo(6.5f, 6.5f, 0f, true, true, 4.4f, 10.9f); arcTo(6.5f, 6.5f, 0f, true, true, 17.4f, 10.9f)
            moveTo(15.7f, 15.7f); lineTo(20f, 20f)
        }
    }

    val Next: ImageVector by lazy {
        lines("next") { moveTo(17.8f, 5.8f); lineTo(17.8f, 18.2f); moveTo(5.6f, 5.9f); lineTo(14.4f, 12f); lineTo(5.6f, 18.1f); close() }
    }
}
