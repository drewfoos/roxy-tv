package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * How a page of the phone's app fills a screen that is not a phone's. Its columns and cards
 * are made for a phone: three posters across, two and a half cards to a row. The same on a
 * fold that is open, or a tablet, were posters as large as a hand. There a page has more of
 * them, each about the size it has on a phone.
 *
 * Every phone keeps what it has: the widest are 448 dp, and nothing here changes before
 * [WIDEST_PHONE].
 */
internal object Across {
    /** The widest screen that is laid out as a phone's. */
    const val WIDEST_PHONE = 500
    /** The widest phones there are, for the cards of a row: a wider screen shows more cards, not larger ones. */
    private const val CARDS_OF = 448
    /** The screen the columns are made for. */
    private const val USUAL = 400f

    /** Columns on a screen [width] dp wide where a phone has [phone]. */
    fun columns(phone: Int, width: Int): Int = if (width <= WIDEST_PHONE) phone else (phone * width / USUAL).roundToInt().coerceAtLeast(phone)

    /**
     * As wide as a page's words and its buttons get, whatever the screen: a line to read and
     * a button to press are no better a tablet's width long. Wider than every phone.
     */
    val Measure = 560.dp

    /** As wide as a page of settings gets: its switches stand at the end of their rows, and across a tablet they were a screen away from their words. */
    private const val COLUMN = 720

    /** What such a page leaves free at either side on a screen [width] dp wide. */
    fun besideColumn(width: Int): Dp = ((width - COLUMN).coerceAtLeast(0) / 2).dp

    /** The width the cards of a sideways row are measured from. */
    fun cardsFrom(width: Int): Dp = (if (width <= WIDEST_PHONE) width else CARDS_OF).dp
}

/**
 * A button no wider than [Across.Measure], in the middle of the place it is given: one that
 * fills its row would be as long as a tablet is wide.
 */
internal fun Modifier.noWiderThanWords(): Modifier = layout { measurable, c ->
    val most = Across.Measure.roundToPx().coerceAtMost(c.maxWidth)
    val placed = measurable.measure(c.copy(minWidth = c.minWidth.coerceAtMost(most), maxWidth = most))
    val width = placed.width.coerceAtLeast(c.minWidth)
    layout(width, placed.height) { placed.placeRelative((width - placed.width) / 2, 0) }
}

/**
 * What a page of settings leaves free at either side, so that it is a column in the middle of
 * a tablet; nothing on a phone. Inside what scrolls, never around it: a thumb at the screen's
 * edge moves the page too.
 */
@Composable
internal fun besideColumn(): Dp = if (titleWide()) Across.besideColumn(LocalConfiguration.current.screenWidthDp) else 0.dp

/** [PhonePad] on such a page. */
internal val ColumnPad: Dp @Composable get() = PhonePad + besideColumn()

/** Columns here where a phone has [phone]. */
@Composable
internal fun columnsFor(phone: Int): Int = Across.columns(phone, LocalConfiguration.current.screenWidthDp)

/** What the cards of a sideways row are measured from: the screen's width, on a wide one a phone's. */
@Composable
internal fun rowWidth(): Dp = Across.cardsFrom(LocalConfiguration.current.screenWidthDp)

/**
 * How wide an episode's picture is in the list of a season: 150 dp on a phone, less where that
 * left no room for "Dub | Sub" beside it (a phone zoomed in, large text).
 */
internal fun episodeThumb(width: Int, fontScale: Float): Dp = (150 * (width / fontScale) / 360f).coerceIn(112f, 150f).dp

@Composable
internal fun episodeThumb(): Dp = episodeThumb(LocalConfiguration.current.screenWidthDp, LocalDensity.current.fontScale)

/** A screen with less room for words than any phone as it comes: zoomed in, or with large text. What stands in a row stands closer there. */
@Composable
internal fun tight(): Boolean = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 344f

/** How high the window is down to the system's navigation bar (on a tablet or a fold, its row of apps), the clock's strip included. */
@Composable
internal fun roomHeight(): Dp {
    val density = LocalDensity.current
    val under = WindowInsets.navigationBars.getBottom(density)
    return with(density) { (LocalWindowInfo.current.containerSize.height - under).toDp() }
}
