package tv.roxy.tv.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The bar of a list that scrolls: where it begins and how tall it is, in pixels of the part that is seen. */
data class ScrollThumb(val top: Float, val height: Float)

/**
 * The bar for a list of which [seen] pixels are in view and [most] more are not, scrolled
 * down by [at]: as tall as what is seen is of the whole, never under [least], at its place.
 * Null for a list that is in view whole (or was not measured yet): no bar.
 */
fun scrollThumb(seen: Float, at: Int, most: Int, least: Float): ScrollThumb? {
    if (seen <= 0f || most <= 0 || most == Int.MAX_VALUE) return null
    val height = (seen * seen / (seen + most)).coerceAtLeast(least).coerceAtMost(seen)
    return ScrollThumb((seen - height) * (at.toFloat() / most).coerceIn(0f, 1f), height)
}

/**
 * Says that a menu or a sheet can be scrolled: a bar at its right for as long as it is up
 * (one that shows only while a finger moves is seen by those who knew already), and its
 * last row fading into [ground], the menu's own colour, on the side where there is more.
 * (The owner, 2026-12-27: "I had no idea I could scroll".) Goes BEFORE the verticalScroll
 * of [state], so that it is drawn over what is seen of the list and does not move with it.
 */
fun Modifier.showsItScrolls(state: ScrollState, ground: Color, bar: Color = Color.White.copy(alpha = 0.45f)): Modifier = drawWithContent {
    drawContent()
    val margin = 4.dp.toPx()
    val thumb = scrollThumb(size.height - 2 * margin, state.value, state.maxValue, least = 28.dp.toPx()) ?: return@drawWithContent
    val fade = 32.dp.toPx().coerceAtMost(size.height / 3)
    val clear = ground.copy(alpha = 0f)
    // As strong as there is more to see, so that it goes away softly at the list's ends.
    val above = (state.value / fade).coerceIn(0f, 1f)
    val under = ((state.maxValue - state.value) / fade).coerceIn(0f, 1f)
    if (above > 0f) drawRect(Brush.verticalGradient(listOf(ground, clear), startY = 0f, endY = fade), size = Size(size.width, fade), alpha = above)
    if (under > 0f) drawRect(
        Brush.verticalGradient(listOf(clear, ground), startY = size.height - fade, endY = size.height), topLeft = Offset(0f, size.height - fade), size = Size(size.width, fade), alpha = under,
    )
    val wide = 3.dp.toPx()
    drawRoundRect(bar, topLeft = Offset(size.width - wide - margin, margin + thumb.top), size = Size(wide, thumb.height), cornerRadius = CornerRadius(wide / 2))
}
