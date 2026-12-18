package tv.roxy.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Whether a name and a word fit side by side in [width] ([NameBeside]); if not, the word goes under the name. */
fun fitsBeside(width: Int, gap: Int, nameWants: Int, wordWants: Int): Boolean = nameWants + gap + wordWants <= width

/**
 * A name at the start of a row and a word at its end (a menu's entry and how it stands,
 * a playlist and how many songs it holds); when the two do not fit side by side, the word
 * goes on a line under the name, so neither is cut for the other (only a name or a word
 * longer than the whole row is). It was the word first: measured before the name, it
 * took what it wanted and the name had the rest, and the volume levelling's "Quiet",
 * beside "Songs as loud as each other, a little quieter", was drawn as "…" (Drew
 * 2026-12-18: "starts with a period?").
 */
@Composable
fun NameBeside(name: @Composable () -> Unit, word: @Composable () -> Unit, modifier: Modifier = Modifier, gap: Dp = 12.dp, under: Dp = 2.dp) {
    Layout(contents = listOf(name, word), modifier = modifier) { (names, words), constraints ->
        val n = names.firstOrNull()
        val w = words.firstOrNull()
        val gapPx = if (n != null && w != null) gap.roundToPx() else 0
        val nameWants = n?.maxIntrinsicWidth(Constraints.Infinity) ?: 0
        val wordWants = w?.maxIntrinsicWidth(Constraints.Infinity) ?: 0
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else nameWants + gapPx + wordWants
        val loose = Constraints(maxWidth = width)
        val nameP = n?.measure(loose)
        val wordP = w?.measure(loose)
        val nameH = nameP?.height ?: 0
        val wordH = wordP?.height ?: 0
        if (fitsBeside(width, gapPx, nameWants, wordWants)) {
            val height = maxOf(nameH, wordH).coerceAtLeast(constraints.minHeight)
            layout(width.coerceAtLeast(constraints.minWidth), height) {
                nameP?.placeRelative(0, (height - nameH) / 2)
                wordP?.placeRelative(width - (wordP.width), (height - wordH) / 2)
            }
        } else {
            val between = if (nameP != null && wordP != null) under.roundToPx() else 0
            val height = maxOf(nameH + between + wordH, constraints.minHeight)
            val top = (height - (nameH + between + wordH)) / 2
            layout(width.coerceAtLeast(constraints.minWidth), height) {
                nameP?.placeRelative(0, top)
                wordP?.placeRelative(0, top + nameH + between)
            }
        }
    }
}
