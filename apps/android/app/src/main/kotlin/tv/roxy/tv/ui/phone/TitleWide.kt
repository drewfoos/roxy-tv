package tv.roxy.tv.ui.phone

import android.util.DisplayMetrics
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.ratingLine
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors
import kotlin.math.roundToInt

/**
 * A title's page (a series, a film, a title of Discover) on a tablet or a fold that is open.
 *
 * The phone's page has a vertical picture, the words centred under it and a button the width
 * of the page at its foot. On a screen this wide that was a strip of a picture with an empty
 * page under it. Here the wide picture stands at the right, whole, and runs out into the page
 * at the left, where the logo, the facts, the story and the buttons are (the TV's page has
 * them so too); the episodes under it are cards beside each other.
 *
 * No phone has it, however it is held: it goes by the window's SMALLER side. (A phone turned
 * for a video is 832 dp across, and its title's page is still behind the player.)
 */
internal object TitleWide {
    fun on(smallestDp: Float): Boolean = Turning.big(smallestDp)

    /**
     * How high the picture is on a window [width] by [screen]: what is under it is begun on the
     * same screen. In steps, as [bannerHeight] is and for its reason.
     */
    fun height(width: Dp, screen: Dp): Dp = minOf(width * 0.8f, if (screen >= 940.dp) 560.dp else if (screen >= 680.dp) 500.dp else if (screen >= 560.dp) 420.dp else 340.dp)

    /** How wide the picture is: as wide as it is high enough for, uncut, and no wider than the page. */
    fun across(width: Float, height: Float, aspect: Float): Float = minOf(width, height * aspect)

    /** The picture's box on this [screen] in px, for who asks for it before the page is there. */
    fun box(screen: DisplayMetrics, aspect: Float): Pair<Int, Int> {
        val height = height((screen.widthPixels / screen.density).dp, (screen.heightPixels / screen.density).dp).value * screen.density
        return across(screen.widthPixels.toFloat(), height, aspect).roundToInt() to height.roundToInt()
    }

    /** The widest the words beside the picture get. */
    val Words = 520.dp
    val LogoWide = 340.dp
    /** The narrowest Play is, whatever it says. */
    val PlayLeast = 230.dp
    val LogoTall = 92.dp

    /** Episodes beside each other on a page [width] dp wide: a card is 250 to 350 dp. */
    fun episodesAcross(width: Int): Int = (width / 290f).roundToInt().coerceAtLeast(2)
}

/** Whether a title's page is laid out as [TitleWide] here. */
@Composable
internal fun titleWide(): Boolean = TitleWide.on(LocalConfiguration.current.smallestScreenWidthDp.toFloat())

@Composable
internal fun titleWideHeight(): Dp = LocalConfiguration.current.let { TitleWide.height(it.screenWidthDp.dp, it.screenHeightDp.dp) }

/** A library title's: its picture's shape goes by which it has (a poster stands whole at the right, where there is no wide one). */
@Composable
internal fun WideTitleHero(item: Item, api: RoxyApi, words: @Composable ColumnScope.() -> Unit) {
    val aspect = PhoneBanner.aspect(PhoneBanner.kindOf(item, wide = true) ?: "backdrop")
    WideTitleHero(titleLogo(api, item), item.title, aspect, warm = PhoneBanner.warm(api, item, wide = true), pick = { w, h -> PhoneBanner.of(api, item, w, h) }, words = words)
}

/** The head of the page: the picture ([pick] is handed its size in px), the logo or the name, and under it [words], [foot] over its lower edge. */
@Composable
internal fun WideTitleHero(logo: String?, title: String, aspect: Float, warm: String? = null, foot: Dp = 6.dp, pick: (boxW: Int, boxH: Int) -> String?, words: @Composable ColumnScope.() -> Unit) {
    val height = titleWideHeight()
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().testTag("title-wide")) {
        val across = TitleWide.across(maxWidth.value, height.value, aspect).dp
        val beside = across < maxWidth
        Box(modifier = Modifier.align(Alignment.TopEnd).width(across).height(height)) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize().testTag("title-banner")) {
                RoxyImage(pick(constraints.maxWidth, constraints.maxHeight), title, modifier = Modifier.fillMaxSize(), placeholderTextSize = 16, placeholderKey = warm)
            }
            val ground = RoxyColors.background
            // Into the page at the left, where the words are, and at its foot; dark at the top, under the clock and the buttons.
            // (A picture as wide as the page is over the words: it is dark from that corner, and who is at its top left stays to be seen.)
            Box(modifier = Modifier.matchParentSize().drawBehind {
                drawRect(
                    if (beside) Brush.horizontalGradient(0f to ground, 0.12f to ground.copy(alpha = 0.82f), 0.3f to ground.copy(alpha = 0.4f), 0.55f to Color.Transparent)
                    else Brush.linearGradient(0f to ground.copy(alpha = 0.95f), 0.4f to ground.copy(alpha = 0.72f), 0.62f to ground.copy(alpha = 0.36f), 0.85f to Color.Transparent, start = Offset(0f, size.height), end = Offset(size.width * 0.8f, 0f)),
                )
            })
            Box(modifier = Modifier.matchParentSize().background(Brush.verticalGradient(0f to ground.copy(alpha = 0.6f), 0.2f to Color.Transparent, 0.55f to Color.Transparent, 0.86f to ground.copy(alpha = 0.8f), 1f to ground)))
        }
        Column(
            modifier = Modifier.heightIn(min = height).statusBarsPadding().padding(top = HeaderRow).padding(horizontal = PhonePad).padding(bottom = foot),
            verticalArrangement = Arrangement.Bottom,
        ) {
            if (logo != null) AsyncImage(model = logo, contentDescription = title, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart, modifier = Modifier.widthIn(max = TitleWide.LogoWide).fillMaxWidth().height(TitleWide.LogoTall).testTag("title-logo"))
            else Text(title, fontSize = 32.sp, lineHeight = 37.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = TitleWide.Words))
            Spacer(Modifier.height(6.dp))
            words()
        }
    }
}

/** The stars and the genres, one line. */
@Composable
internal fun WideAbout(outOfTen: Double?, count: Int?, genres: List<String>) {
    val about = listOfNotNull(ratingLine(outOfTen, count), genres.take(3).joinToString(", ").ifEmpty { null }).joinToString("  ·  ")
    if (about.isNotEmpty()) Text(about, fontSize = 13.sp, color = FactsGrey, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp).testTag("rating-line"))
}

/** The story as far as [lines] go; with [opens] (the title's id) a press shows all of it, where no other place of the page has it whole. */
@Composable
internal fun WideStory(story: String, lines: Int, opens: String? = null) {
    var whole by rememberSaveable(opens) { mutableStateOf(false) }
    val press = if (opens != null) Modifier.clickable(onClickLabel = if (whole) "Show less" else "Show all of it") { whole = !whole }.testTag("film-story") else Modifier
    Text(story, fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.onBackground.copy(alpha = 0.92f), maxLines = if (whole) Int.MAX_VALUE else lines, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = TitleWide.Words).padding(top = 12.dp).then(press))
}

/** The words' places while the page is read and only the name is known. */
@Composable
internal fun WideWordsWaiting() {
    Column(modifier = Modifier.testTag("title-info-pending")) {
        BoneLine(width = 210.dp, height = 13.dp, modifier = Modifier.padding(top = 10.dp))
        BoneLine(width = 260.dp, height = 13.dp, modifier = Modifier.padding(top = 11.dp))
        repeat(3) { BoneLine(width = if (it == 2) 260.dp else 480.dp, height = 12.dp, modifier = Modifier.padding(top = if (it == 0) 18.dp else 8.dp)) }
    }
}

/** What stands beside a series' picture: the facts, the story, and Play with the bookmark. */
@Composable
internal fun WideSeriesWords(item: Item, api: RoxyApi, badge: String?, seasons: Int, pending: Boolean, playLabel: String?, onPlay: () -> Unit, onSaved: () -> Unit, onMoreDetails: () -> Unit) {
    if (titleInfoPending(item, pending)) WideWordsWaiting()
    else {
        FactsLine(
            age = item.officialRating?.let { ageLabel(it) }, audio = badge,
            facts = listOfNotNull((item.year ?: item.premiered?.take(4)?.toIntOrNull())?.toString(), seasons.takeIf { it > 0 }?.let { if (it == 1) "1 Season" else "$it Seasons" }),
        )
        WideAbout(item.communityRating, item.ratingCount, item.genres)
        item.overview?.takeIf { it.isNotBlank() }?.let { WideStory(it, lines = 3) } // the whole text is on "More details"
        Text("More details", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent, modifier = Modifier.padding(top = 6.dp).clickable(onClick = onMoreDetails).padding(vertical = 6.dp))
    }
    WidePlay(playLabel, item, api, onSaved, onPlay)
}

/** Play, as wide as its words and no wider, with the bookmark beside it ([PlayAndSaveRow] is a phone's, across the page). */
@Composable
internal fun WidePlay(label: String?, item: Item, api: RoxyApi, onSaved: () -> Unit = {}, onPlay: () -> Unit) {
    Row(modifier = Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        PlayButton(label, modifier = Modifier.widthIn(min = TitleWide.PlayLeast), height = 44.dp, pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent, onClick = onPlay)
        SaveButton(item, api, onSaved = onSaved)
    }
}

/** Buttons beside each other, and on a second line where the page is too narrow for them all. */
@Composable
internal fun WideButtons(content: @Composable () -> Unit) {
    FlowRow(modifier = Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) { content() }
}

/** One line of a season's episodes as cards, [across] to a full line. */
@Composable
internal fun EpisodeCards(row: List<Item>, across: Int, card: @Composable (Item, Modifier) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(CardGap)) {
        row.forEach { card(it, Modifier.weight(1f)) }
        repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

private val CardGap = 14.dp

/** An episode as a card: its picture over its name, the audio, the download and the menu ([PhoneEpisodeRow] has them beside each other). */
@Composable
internal fun EpisodeCard(ep: Item, api: RoxyApi, modifier: Modifier = Modifier, onClick: () -> Unit, onDownload: () -> Unit, onMarkWatched: (Boolean) -> Unit, number: Int? = ep.indexAired ?: ep.indexAbsolute) {
    val placeholder = !ep.isPlayable
    Column(modifier = modifier.clickable(enabled = !placeholder, onClick = onClick).alpha(if (placeholder) 0.45f else 1f).testTag("episode-card")) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) { EpisodeStill(ep, api, maxWidth, mark = 42.dp) }
        EpisodeWords(ep, api, number, onDownload, onMarkWatched, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    }
}

/** A line of cards on their way. */
@Composable
internal fun EpisodeCardsWaiting(across: Int) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(CardGap)) {
        repeat(across) {
            Column(Modifier.weight(1f)) {
                Bone(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                BoneLine(width = 150.dp, height = 13.dp, modifier = Modifier.padding(top = 10.dp))
                BoneLine(width = 70.dp, height = 11.dp, modifier = Modifier.padding(top = 9.dp, bottom = 18.dp))
            }
        }
    }
}

/** The key of a line of episodes in its list. */
internal fun episodesKey(row: List<Item>): String = EPISODES + row.first().id
private const val EPISODES = "eps:"

/**
 * The episode at the top stays there when the page is turned and has more or fewer of them to
 * a line: a list keeps its place by the line's number, and the tenth line is another one then.
 */
@Composable
internal fun EpisodesStay(list: LazyListState, episodes: List<Item>, across: Int) {
    val was = remember { intArrayOf(across) }
    SideEffect {
        if (was[0] == across) return@SideEffect
        val top = list.layoutInfo.visibleItemsInfo.firstOrNull { it.offset + it.size > 0 && (it.key as? String)?.startsWith(EPISODES) == true }
        val n = top?.let { t -> episodes.indexOfFirst { it.id == (t.key as String).removePrefix(EPISODES) } } ?: -1
        if (top != null && n >= 0 && list.firstVisibleItemIndex >= top.index) list.requestScrollToItem(top.index - n / was[0] + n / across)
        was[0] = across
    }
}

/** A title's page while it loads. */
@Composable
internal fun WideSkeleton(onBack: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth().height(titleWideHeight())) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val across = TitleWide.across(maxWidth.value, maxHeight.value, 16f / 9f).dp
                Bone(Modifier.align(Alignment.TopEnd).width(across).height(maxHeight))
                Box(Modifier.align(Alignment.TopEnd).width(across).height(maxHeight).background(Brush.horizontalGradient(0f to RoxyColors.background, 0.6f to Color.Transparent)))
            }
            BackCircle(onBack, modifier = Modifier.statusBarsPadding().padding(12.dp))
            Column(Modifier.align(Alignment.BottomStart).padding(horizontal = PhonePad).padding(bottom = 6.dp)) {
                BoneLine(width = 280.dp, height = 40.dp)
                WideWordsWaiting()
                Bone(Modifier.padding(top = 22.dp).size(230.dp, 44.dp))
            }
        }
        Spacer(Modifier.height(70.dp))
        EpisodeCardsWaiting(TitleWide.episodesAcross(LocalConfiguration.current.screenWidthDp))
    }
}
