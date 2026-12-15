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
    private fun lines(name: String, draw: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
            path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = draw)
        }.build()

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

    val Next: ImageVector by lazy {
        lines("next") { moveTo(17.8f, 5.8f); lineTo(17.8f, 18.2f); moveTo(5.6f, 5.9f); lineTo(14.4f, 12f); lineTo(5.6f, 18.1f); close() }
    }
}
