package tv.roxy.tv.ui.phone

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import android.content.Intent
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.downloads.DownloadState
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.ui.components.showsItScrolls
import tv.roxy.tv.ui.components.ProgressBar
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.readsAhead
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/*
 * Phone building blocks, Netflix-style: Material 3 supplies the theme, ripples, bottom
 * bar, dialogs and switches; the pieces that give the look (hero card, poster rows, the
 * white Play button, episode rows) are drawn here by hand so nothing reads as stock
 * Material.
 */

val PhonePad = 16.dp
val PosterW = 108.dp
val ThumbW = 156.dp

/** Netflix's secondary-button grey and chip grey. */
val ButtonGrey = Color(0xFF2B2B2B)
val ChipGrey = Color(0xFF333333)

@Composable
fun PhoneTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color.White,
            onPrimary = Color.Black,
            secondary = ShowsColors.accent,
            background = RoxyColors.background,
            onBackground = RoxyColors.onBackground,
            surface = RoxyColors.surface,
            onSurface = RoxyColors.onBackground,
            surfaceVariant = RoxyColors.surfaceHigh,
            onSurfaceVariant = RoxyColors.muted,
            error = RoxyColors.error,
        ),
        content = content,
    )
}

/** 2:3 poster, no caption (grids). Progress belongs to episodes and Continue Watching, not to a title's poster. */
@Composable
fun PosterTile(item: Item, api: RoxyApi, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(RoxyColors.surfaceHigh).readsAhead(item).clickable(onClick = onClick),
    ) {
        RoxyImage(api.imageUrl(item, "poster", widthPx(PosterW) * 2), item.title, modifier = Modifier.fillMaxSize(), placeholderTextSize = 12)
        DownloadCorner(item, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
    }
}

/**
 * Big title card for rows (shows and movies): 2:3 poster sized so two and a half fit
 * across the screen, the name under it, then "Dub | Sub" with the three-dot menu on the
 * right. A downloaded title shown while the server is away passes its saved [image], its
 * own [caption] ("3 episodes") and no [menu] (every entry in it needs the server).
 */
@Composable
fun TitleCard(item: Item, api: RoxyApi, width: Dp, image: String? = null, caption: String? = null, menu: Boolean = true, onClick: () -> Unit) {
    Column(modifier = Modifier.width(width)) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).background(RoxyColors.surfaceHigh).readsAhead(item).clickable(onClick = onClick),
        ) {
            RoxyImage(image ?: api.imageUrl(item, "poster", widthPx(width)), item.title, modifier = Modifier.fillMaxSize(), placeholderTextSize = 14)
            DownloadCorner(item, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        // One line, so every card in a row is the same height (the full name is on the title page).
        Text(item.title, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            Text(
                caption ?: audioBadge(item) ?: listOfNotNull(item.year?.toString(), if (item.isMovie) "Movie" else null).joinToString("  ·  "),
                fontSize = 12.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            if (menu) CardMenu(item, api, onPlay = onClick)
        }
    }
}

/**
 * 16:9 card (episodes, and movies in the Recently added row): play badge, progress,
 * Dub | Sub pill, then a caption with the three-dot menu on the right.
 */
@Composable
fun ThumbTile(item: Item, api: RoxyApi, width: Dp = ThumbW, onClick: () -> Unit) {
    val isMovie = item.isMovie
    Column(modifier = Modifier.width(width)) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(RoxyColors.surfaceHigh).readsAhead(item).clickable(onClick = onClick),
        ) {
            val url = if (isMovie) api.imageUrl(item, "backdrop", widthPx(width)) ?: api.imageUrl(item, "poster", widthPx(width)) else api.imageUrl(item, "thumb", widthPx(width))
            RoxyImage(url, item.episodeCode.ifEmpty { item.title }, modifier = Modifier.fillMaxSize(), placeholderTextSize = 12)
            PlayBadge(size = 38.dp, modifier = Modifier.align(Alignment.Center))
            audioBadge(item)?.let { BadgePill(it, modifier = Modifier.align(Alignment.TopStart).padding(6.dp)) }
            DownloadCorner(item, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp))
            ProgressBar(item.progressFraction, modifier = Modifier.align(Alignment.BottomCenter))
        }
        Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 6.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(if (isMovie) item.title else item.seriesTitle ?: item.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = if (isMovie) listOfNotNull(item.year?.toString(), "Movie").joinToString("  ·  ") else listOf(item.episodeCode, item.title).filter { it.isNotEmpty() }.joinToString("  ")
                Text(sub, fontSize = 12.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            CardMenu(item, api, onPlay = onClick, modifier = Modifier.padding(start = 4.dp))
        }
    }
}

/**
 * Continue Watching on the phone (Crunchyroll's): one card nearly fills the width (the next
 * peeks in at the right, so swiping is obvious), everything on the picture: the episode's
 * own still (a movie's scene backdrop) darkened along the bottom, a play button at the
 * bottom-left beside the show's name and the episode, what is left at the bottom-right, the
 * menu at the top-right and the progress bar along the bottom edge.
 */
@Composable
fun ContinueRow(
    title: String, items: List<Item>, api: RoxyApi, onClick: (Item) -> Unit, modifier: Modifier = Modifier,
    /** The picture of a card (type, width in px) when it is not the server's: the saved copy of a download. */
    image: ((Item, String, Int) -> String?)? = null,
    /** False while the server is away: everything in the menu needs it. */
    menu: Boolean = true,
    /** "Remove from Continue Watching" in a card's menu (none: not offered). */
    onRemove: ((Item) -> Unit)? = null,
) {
    val cardWidth = rowWidth() - PhonePad - 44.dp
    Column(modifier = modifier.fillMaxWidth()) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.padding(start = PhonePad, bottom = 10.dp))
        // Snaps card to card, so a swipe never leaves one half off the screen.
        val state = rememberLazyListState()
        KeepsItsStart(state, items.map { it.id })
        LazyRow(state = state, flingBehavior = rememberSnapFlingBehavior(state), contentPadding = PaddingValues(horizontal = PhonePad), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.id }) { item ->
                ContinueCard(item, api, width = cardWidth, image = image, menu = menu, onClick = { onClick(item) }, onRemove = onRemove?.let { { it(item) } })
            }
        }
    }
}

@Composable
private fun ContinueCard(item: Item, api: RoxyApi, width: Dp, image: ((Item, String, Int) -> String?)?, menu: Boolean, onClick: () -> Unit, onRemove: (() -> Unit)? = null) {
    val isMovie = item.isMovie
    // Square corners: the progress bar runs along the bottom edge, and rounded corners
    // clipped its ends.
    Box(modifier = Modifier.width(width).aspectRatio(16f / 9f).background(RoxyColors.surfaceHigh).clickable(onClick = onClick)) {
        // At the width drawn: asked for at twice it, a film's card was sent a 1,920 px
        // backdrop (317 KB) where 960 px (104 KB) fills it.
        val px = widthPx(width)
        val pick = image ?: { i, type, w -> api.imageUrl(i, type, w) }
        val url = if (isMovie) pick(item, "backdrop", px) ?: pick(item, "poster", px) else pick(item, "thumb", px)
        RoxyImage(url, item.seriesTitle ?: item.title, modifier = Modifier.fillMaxSize(), placeholderTextSize = 0)
        // Dark along the bottom (the text's ground) and a little at the top (the menu's).
        Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x59000000), 0.25f to Color.Transparent, 0.5f to Color.Transparent, 1f to Color(0xD9000000))))
        Row(modifier = Modifier.align(Alignment.TopStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            audioBadge(item)?.let { BadgePill(it) }
            DownloadCorner(item)
        }
        if (menu) CardMenu(item, api, onPlay = onClick, tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 6.dp), onRemoveFromContinue = onRemove)
        Row(modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 12.dp, end = 10.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.size(46.dp).clip(CircleShape).background(Color(0xCC1A1A1A)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(30.dp))
            }
            // The name on a line of its own, nearly the card's width; the episode under it,
            // with what is left at the right of that line (Crunchyroll's).
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                Text(if (isMovie) item.title else item.seriesTitle ?: item.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                    Text(continueLine(item), fontSize = 14.sp, color = Color(0xFFD0D0D0), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp))
                    // "23m left" part-way, the length ("24m") for one not started yet.
                    tv.roxy.tv.ui.tv.minutesLabel(item)
                        ?.let { Text(it, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 3.dp)) }
                }
            }
        }
        ProgressBar(item.progressFraction, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

/**
 * The second line of a Continue Watching card: "S2 · Episode 5", the season in its short
 * form before the episode (a card says which show and which episode, and with several
 * seasons "Episode 5" alone does not say which). No episode title. A special, or an
 * episode whose season is not known, has no season to name: "Episode 3". Empty for a
 * film, which has no episode.
 */
fun continueLine(item: Item): String {
    if (!item.isEpisode) return ""
    val n = item.indexAired ?: item.indexAbsolute ?: return ""
    val season = item.seasonAired?.takeIf { it > 0 } ?: return "Episode $n"
    return "S$season · Episode $n"
}

/** The activity a page is drawn in, through whatever its context is wrapped in (a dialog's theme). */
internal tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** The app is on its way into the PiP window, or is it (see MainActivity.pipLeaving). */
@Composable
internal fun leftForPip(): Boolean {
    val context = LocalContext.current
    val main = remember(context) { context.findActivity() as? tv.roxy.tv.MainActivity }
    return main != null && (main.pipLeaving || main.inPip)
}

/**
 * Beside a window a page opens over itself (a menu, File info, a sheet): closes it when
 * the app is left for the PiP window. The system makes that window by shrinking the
 * app's as it is, and whatever lies over the picture shrinks with it and stays over it:
 * File info, open when Home was swiped, sat in the small window on top of the video.
 */
@Composable
internal fun ClosedForPip(open: Boolean = true, onClose: () -> Unit) {
    val gone = leftForPip()
    val close = androidx.compose.runtime.rememberUpdatedState(onClose)
    LaunchedEffect(gone, open) { if (gone && open) close.value() }
}

/**
 * Inside a window a page opens over itself (a menu, a dialog, a sheet): tells the
 * activity when that window loses the focus it had. It is the only word the app gets
 * that it is being left while such a window is open (MainActivity.ownWindowLostFocus).
 * Draws nothing.
 */
@Composable
internal fun TellsWhenUnfocused(tell: ((android.view.View) -> Unit)? = null) {
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val view = androidx.compose.ui.platform.LocalView.current
    val main = remember(view) { view.context.findActivity() as? tv.roxy.tv.MainActivity }
    var had by remember { mutableStateOf(false) }
    LaunchedEffect(focused) {
        if (focused) had = true
        else if (had) (tell ?: { root -> main?.ownWindowLostFocus(root) })(view.rootView)
    }
}

/** The app's menus: [DropdownMenu] in the app's colour, closed when the app is left for the PiP window ([ClosedForPip], [TellsWhenUnfocused]). */
@Composable
internal fun PageMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    ClosedForPip(open = expanded, onClose = onDismissRequest)
    val scroll = androidx.compose.foundation.rememberScrollState()
    DropdownMenu(
        expanded = expanded, onDismissRequest = onDismissRequest, containerColor = ShowsColors.cardHigh, scrollState = scroll,
        modifier = Modifier.showsItScrolls(scroll, ShowsColors.cardHigh),
    ) {
        TellsWhenUnfocused()
        content()
    }
}

/** Translucent ring with a play triangle, drawn over thumbnails. */
@Composable
fun PlayBadge(size: Dp = 40.dp, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(size).clip(CircleShape).background(Color(0x66000000)).border(1.5.dp, Color.White.copy(alpha = 0.9f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.6f))
    }
}

/**
 * Titled horizontal row: big [TitleCard]s for shows and movies, 16:9 [ThumbTile]s for
 * episodes (Continue Watching); both sized so two and a half fit across a phone's screen.
 */
@Composable
fun PhoneRow(title: String, items: List<Item>, api: RoxyApi, onClick: (Item) -> Unit, modifier: Modifier = Modifier) {
    val cardWidth = ((rowWidth() - PhonePad - 10.dp * 2) / 2.5f)
    Column(modifier = modifier.fillMaxWidth()) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.padding(start = PhonePad, bottom = 10.dp))
        val state = rememberLazyListState()
        KeepsItsStart(state, items.map { it.id })
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = PhonePad), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.id }) { item ->
                if (item.isEpisode) ThumbTile(item, api, width = cardWidth, onClick = { onClick(item) })
                else TitleCard(item, api, width = cardWidth, onClick = { onClick(item) })
            }
        }
    }
}

/** White primary button: black icon and bold label. [pill] rounds it fully (the hero); otherwise 4 dp corners (Netflix). */
@Composable
fun PlayButton(
    /** Null: the words are not known yet. The button keeps its place and shape with a faint line for them, so nothing is shown that a moment later reads differently. */
    text: String?,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Filled.PlayArrow,
    height: Dp = 42.dp,
    pill: Boolean = false,
    /** Its corners, when it is not a pill. */
    corner: Dp = 4.dp,
    container: Color = Color.White,
    content: Color = Color.Black,
    /** Something the words depend on is being read: the loading circle stands alone in the button until it is known. */
    loading: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier.noWiderThanWords().height(height).clip(RoundedCornerShape(if (pill) height / 2 else corner)).background(container).clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            tv.roxy.tv.ui.components.LoadingCircle(22.dp, color = content, tag = "button-loading")
            return@Row
        }
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(6.dp))
        if (text == null) Box(Modifier.width(154.dp).height(12.dp).clip(RoundedCornerShape(6.dp)).background(content.copy(alpha = 0.22f)).testTag("play-words-pending"))
        // (A little smaller before it is cut: "Continue Volume 12" on a phone zoomed in.)
        else Text(text, color = content, autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 15.sp, stepSize = 0.5.sp), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Dark text on the brand blue (the hat's colour), like Crunchyroll's black-on-orange. */
val OnBrand = Color(0xFF07182B)

/**
 * The hero's action pair, reused on title pages: blue pill Play / Resume filling the row
 * and the round bookmark beside it.
 */
@Composable
fun PlayAndSaveRow(label: String?, item: Item, api: RoxyApi, modifier: Modifier = Modifier, onPlay: () -> Unit, onSaved: () -> Unit = {}) {
    Row(modifier = modifier.widthIn(max = Across.Measure).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        PlayButton(label, modifier = Modifier.weight(1f), height = 44.dp, pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent, onClick = onPlay)
        SaveButton(item, api, onSaved = onSaved)
    }
}

/**
 * "Dub | Sub" from a playable item's audio tracks: English plus another language =
 * Dub | Sub (KonoSuba, or Toy Story with its extra dubs), another language only = Sub,
 * English only = Dub for animation and nothing otherwise. Null when the streams are
 * unknown (series resolved from the library carry no sources).
 */
fun audioBadge(play: Item?): String? {
    if (play == null) return null
    val fromServer = play.audioLanguages.map { it.lowercase() }
    val langs = (if (fromServer.isNotEmpty()) fromServer else play.primarySource?.streams.orEmpty().filter { it.type == "audio" }.mapNotNull { it.language?.lowercase() })
        .filter { it != "und" }.distinct()
    if (langs.isEmpty()) return null
    val eng = langs.any { it == "eng" || it == "en" }
    val other = langs.any { it != "eng" && it != "en" }
    // Anime = matched on AniList (the server says so); a Pixar film is "Animation" but not anime.
    val anime = play.isAnime || play.genres.any { it.equals("Anime", true) }
    return when {
        // Anime: the Dub / Sub vocabulary.
        anime && eng && other -> "Dub | Sub"
        anime && other -> "Sub"
        anime -> "Dub"
        // Everything else: the language names ("English", "English, French").
        else -> langs.take(3).joinToString(", ") { languageName(it) }
    }
}

/**
 * The audio line on an episode (or film) row, as Crunchyroll's: "Dub | Sub", "Sub" or "Dub"
 * for anime. Anything else only when it has more than one language ("English, French"):
 * "English" on every row of an English show says nothing. None on extras (trailers and
 * the like) or when the audio is unknown.
 */
fun rowAudioLabel(item: Item): String? {
    if (item.type == "extra") return null
    val label = audioBadge(item) ?: return null
    val anime = item.isAnime || item.genres.any { it.equals("Anime", true) }
    return if (anime || label.contains(", ")) label else null
}

/** "eng" → "English", via the platform's ISO 639 tables; unknown codes are shown upper-cased. */
fun languageName(code: String): String {
    val name = runCatching { java.util.Locale(code).getDisplayLanguage(java.util.Locale.ENGLISH) }.getOrNull()
    return if (name.isNullOrEmpty() || name.equals(code, ignoreCase = true)) code.uppercase() else name
}

/**
 * The facts line under a title: "★ 8.5 · 2016 · 4 Seasons · 31 Episodes · 24m". The
 * rating leads in the brand blue; the rest is muted. One line, so the title block reads
 * as a single taper: title, tagline, genres, facts.
 */
@Composable
fun FactsLine(facts: List<String>, modifier: Modifier = Modifier, age: String? = null, audio: String? = null) {
    val rest = facts.filter { it.isNotBlank() }
    if (rest.isEmpty() && age == null && audio == null) return
    // The age badge leads the line, then the audio ("Dub | Sub"), then the facts:
    // "14+ · Dub | Sub · 2023 · 2 Seasons". The stars have a line of their own (RatingLine).
    val size = if (tight()) 12.sp else 13.sp
    Row(modifier = modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    if (age != null) {
        AgePill(age, small = true)
        if (rest.isNotEmpty() || audio != null) Text("  ·  ", fontSize = size, color = Color.White.copy(alpha = 0.72f))
    }
    // (One line: where it does not fit, large text on a small screen, it is a little smaller. "1" stood on one line there and "Season" on the next.)
    Text(
        (listOfNotNull(audio) + rest).joinToString("  ·  "),
        autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = size, stepSize = 0.5.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = Color.White.copy(alpha = 0.72f), textAlign = TextAlign.Center,
    )
    }
}

/**
 * A title page's rating, on a line of its own between the facts and the genres: the
 * stars out of five, then how many ratings they come from, in the same grey as the facts
 * and the genres around it (white stars stood out as the one bright thing in the block).
 * "★ 3.8 (4K)". Nothing without a score.
 */
@Composable
fun RatingLine(outOfTen: Double?, count: Int?, modifier: Modifier = Modifier) {
    val stars = tv.roxy.tv.ui.starScore(outOfTen) ?: return
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("★ $stars") }
            tv.roxy.tv.ui.ratingCountLabel(count)?.let { append(" $it") }
        },
        fontSize = 13.sp, color = Color.White.copy(alpha = 0.72f), textAlign = TextAlign.Center, maxLines = 1,
        modifier = modifier.padding(top = 8.dp).testTag("rating-line"),
    )
}

/**
 * A tab's header: its name at the left, Cast and Search at the right (Home's icons), and
 * the crossed-out cloud before them while the server is away (OfflineMark). Where
 * the app has another side to go to, the hat that switches sides leads the name, as it
 * leads Home: it is on every tab, so a side is never more than one press away.
 */
@Composable
fun TabHeader(
    title: String, onSearch: (() -> Unit)? = null, modifier: Modifier = Modifier, cast: Boolean = true,
    /** What stands in the name's place, between the hat and what is at the row's end (a tab whose head is a choice of lists). It takes the room itself. */
    middle: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
    /** The picture of the search: the music's side has its own, in the hand of the icons under it. */
    glass: ImageVector = Icons.Filled.Search,
) {
    Row(modifier = modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (canSwitchSides()) {
            SideHat(size = 28.dp)
            Spacer(Modifier.size(8.dp))
        }
        if (middle != null) middle()
        else {
            Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground)
            Spacer(Modifier.weight(1f))
        }
        OfflineMark(if (cast) Modifier.padding(end = 10.dp) else Modifier)
        if (cast) CastIcon()
        if (onSearch != null) {
            Spacer(Modifier.size(18.dp))
            Icon(glass, contentDescription = "Search", tint = Color.White, modifier = Modifier.size(26.dp).clickable(onClick = onSearch))
        }
    }
}

/**
 * Every touch inside it is this layer's, and none reaches what lies under it: what it
 * holds still gets its presses first. A layer over a page (the bars at the screen's foot,
 * the queue over the player) catches touches only where something in it does: a press on
 * its margins, its gaps, or the strip over the system's bar went through to the row under
 * it (Drew 2026-12-16: Home pressed on the music's Library started the song under the bar).
 */
fun Modifier.takesTouches(): Modifier = pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }

/**
 * A row that scrolls sideways and stood at its start stays at its start when its cards
 * change ([keys]: theirs, in order): a card that comes first (a title just watched, a song
 * just heard) is seen. A lazy row keeps the card it showed first in view, and the new one
 * waited out of view at the left (2026-12-16). A row scrolled along stays where it was.
 */
@Composable
fun KeepsItsStart(state: androidx.compose.foundation.lazy.LazyListState, keys: List<Any>) {
    // Whether it stood at its start is written down as it moves: by the time the new cards are drawn the row has
    // already gone after the card it showed first, so it cannot be asked then.
    val atStart = remember { booleanArrayOf(true) }
    LaunchedEffect(state) { androidx.compose.runtime.snapshotFlow { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 }.collect { atStart[0] = it } }
    val seen = remember { arrayOf<List<Any>?>(null) }
    androidx.compose.runtime.SideEffect {
        val before = seen[0]
        seen[0] = keys
        if (before != null && before != keys && atStart[0]) state.requestScrollToItem(0)
    }
}

/** Small translucent pill over a card ("Dub | Sub"). */
@Composable
fun BadgePill(text: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 2.dp)) {
        Text(text, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * The three-dot menu on a card: Watch now, Download (every episode of a show, or the
 * episode / movie itself), Add to Watchlist (the show, for an episode), Mark as watched,
 * Remove from Continue Watching (Continue Watching's cards: [onRemoveFromContinue]),
 * Share (TMDB / AniList page when known, else the title).
 */
@Composable
fun CardMenu(item: Item, api: RoxyApi, onPlay: () -> Unit, modifier: Modifier = Modifier, tint: Color = RoxyColors.muted, onRemoveFromContinue: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    val startDownload = rememberDownloadStarter()
    // What this phone already holds: an episode or movie that is downloaded (or on its way)
    // offers Delete / Cancel instead of Download; a show with some episodes here offers the rest.
    val app = RoxyApp.get(context)
    val downloads = app.downloads
    // Every card has this menu: closed, it follows the index without progress ticks; open,
    // the live one (Cancel shows the percentage).
    val index by (if (open) downloads.index else downloads.settled).collectAsStateWithLifecycle()
    val entry = if (item.isSeries) null else index.entries[item.id]
    val seriesHas = if (item.isSeries) index.entries.values.count { it.titleId == item.id } else 0
    var confirmDelete by remember { mutableStateOf(false) }
    val downloadLabel = when {
        item.isSeries && seriesHas > 0 -> "Download remaining episodes"
        item.isSeries -> "Download all episodes"
        item.isEpisode -> "Download episode"
        else -> "Download"
    }
    if (confirmDelete && entry != null) {
        ConfirmDialog(
            title = "Delete download?",
            text = "${if (item.isEpisode) listOfNotNull(item.seriesTitle, item.episodeCode.takeIf { it.isNotEmpty() }).joinToString(" ") else item.title} will be removed from this phone.",
            confirm = "Delete",
            onConfirm = { confirmDelete = false; downloads.delete(item.id) },
            onDismiss = { confirmDelete = false },
        )
    }
    /** Resolve what the card stands for into downloadable items plus the title snapshot, then queue them. */
    fun download() = scope.launch {
        runCatching {
            when {
                item.isSeries -> {
                    val eps = api.allItems(type = "episode", parent = item.id, recursive = true, includeSources = true, sort = "index").items
                    eps.groupBy { it.seasonAired ?: 0 }.forEach { (season, list) ->
                        startDownload(list, item, if (season == 0) "Specials" else "Season $season")
                    }
                }
                item.isEpisode -> {
                    val full = if (item.mediaSources.isEmpty()) api.item(item.id) else item
                    val series = item.seriesId?.let { api.item(it) } ?: full
                    startDownload(listOf(full), series, full.seasonAired?.let { if (it == 0) "Specials" else "Season $it" })
                }
                else -> {
                    val full = if (item.mediaSources.isEmpty()) api.item(item.id) else item
                    startDownload(listOf(full), full, null)
                }
            }
        }.onFailure { Timber.w(it, "download from card failed") }
    }
    Box(modifier = modifier) {
        Icon(
            Icons.Filled.MoreVert, contentDescription = "More", tint = tint,
            modifier = Modifier.size(22.dp).clickable { open = true },
        )
        PageMenu(expanded = open, onDismissRequest = { open = false }) {
            if (item.isPlayable || item.isSeries) {
                DropdownMenuItem(text = { Text("Watch now", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.PlayArrow, null, tint = Color.White) }, onClick = { open = false; onPlay() })
                when (entry?.state) {
                    null -> DropdownMenuItem(text = { Text(downloadLabel, color = Color.White) }, leadingIcon = { Icon(Icons.Outlined.ArrowCircleDown, null, tint = Color.White) }, onClick = { open = false; download() })
                    DownloadState.Done -> DropdownMenuItem(text = { Text("Delete download", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Delete, null, tint = Color.White) }, onClick = { open = false; confirmDelete = true })
                    DownloadState.Failed -> DropdownMenuItem(text = { Text("Retry download", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Refresh, null, tint = Color.White) }, onClick = { open = false; downloads.resume(item.id) })
                    else -> DropdownMenuItem(
                        text = { Text("Cancel download  ·  ${(entry.fraction * 100).toInt()}%", color = Color.White) },
                        leadingIcon = { Icon(Icons.Filled.Close, null, tint = Color.White) },
                        onClick = { open = false; downloads.delete(item.id) },
                    )
                }
            }
            // The Watchlist holds shows and movies: an episode's card saves its show. Whether
            // it is saved already comes from the card, or (for an episode) the show itself.
            val target = if (item.isEpisode) item.seriesId ?: item.id else item.id
            var saved by remember(target, item.userData?.isFavorite) { mutableStateOf(if (item.isEpisode) null else item.userData?.isFavorite == true) }
            LaunchedEffect(open, target) {
                // An episode's show can be saved or removed elsewhere: look it up on every open.
                if (open && (saved == null || item.isEpisode)) runCatching { api.item(target).userData?.isFavorite == true }.getOrNull()?.let { saved = it }
            }
            val isSaved = saved == true
            DropdownMenuItem(
                text = { Text(if (isSaved) "Remove from Watchlist" else "Add to Watchlist", color = Color.White) },
                leadingIcon = { Icon(if (isSaved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, null, tint = Color.White) },
                onClick = {
                    open = false
                    val want = !isSaved
                    scope.launch { app.setWatchlist(target, want).onSuccess { saved = want } }
                },
            )
            if (item.isPlayable) {
                val watched = item.isWatched // a rewatch under way is in progress, not watched
                DropdownMenuItem(
                    text = { Text(if (watched) "Mark as unwatched" else "Mark as watched", color = Color.White) },
                    leadingIcon = { Icon(if (watched) Icons.Outlined.RemoveDone else Icons.Filled.CheckCircle, null, tint = Color.White) },
                    onClick = { open = false; scope.launch { app.markWatched(item.id, !watched) } },
                )
            } else if (item.isSeries) {
                // A show's own flag isn't kept (its progress is its episodes'), so offer both.
                DropdownMenuItem(
                    text = { Text("Mark all as watched", color = Color.White) },
                    leadingIcon = { Icon(Icons.Filled.CheckCircle, null, tint = Color.White) },
                    onClick = { open = false; scope.launch { app.markWatched(item.id, true) } },
                )
                DropdownMenuItem(
                    text = { Text("Mark all as unwatched", color = Color.White) },
                    leadingIcon = { Icon(Icons.Outlined.RemoveDone, null, tint = Color.White) },
                    onClick = { open = false; scope.launch { app.markWatched(item.id, false) } },
                )
            }
            if (onRemoveFromContinue != null) {
                DropdownMenuItem(
                    text = { Text("Remove from Continue Watching", color = Color.White) },
                    leadingIcon = { Icon(Icons.Filled.Close, null, tint = Color.White) },
                    onClick = { open = false; onRemoveFromContinue() },
                )
            }
            DropdownMenuItem(
                text = { Text("Share", color = Color.White) },
                leadingIcon = { Icon(Icons.Filled.Share, null, tint = Color.White) },
                onClick = {
                    open = false
                    val name = if (item.isEpisode) listOfNotNull(item.seriesTitle, item.episodeCode.takeIf { it.isNotEmpty() }, item.title).joinToString(" ") else item.title
                    val text = listOfNotNull(name, item.shareUrl).joinToString("\n")
                    val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
                    context.startActivity(Intent.createChooser(send, "Share"))
                },
            )
        }
    }
}

/** Round bookmark in the brand blue: adds the show to the Watchlist (favourite); filled once saved. */
@Composable
fun SaveButton(item: Item, api: RoxyApi, onSaved: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val app = RoxyApp.get(LocalContext.current)
    var on by remember(item.id, item.userData?.isFavorite) { mutableStateOf(item.userData?.isFavorite == true) }
    Box(
        modifier = Modifier.size(44.dp).clip(CircleShape).border(2.dp, ShowsColors.accent, CircleShape).clickable {
            val want = !on
            on = want
            scope.launch {
                app.setWatchlist(item.id, want)
                    .onFailure { on = !want }
                    .onSuccess { onSaved() }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (on) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, contentDescription = if (on) "Saved" else "Save", tint = ShowsColors.accent, modifier = Modifier.size(24.dp))
    }
}

/** Netflix's grey secondary button. */
@Composable
fun GreyButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, loading: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier = modifier.height(42.dp).clip(RoundedCornerShape(4.dp)).background(ButtonGrey).clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            // The words' usual room, so the button beside it does not move when they come.
            Box(Modifier.width(132.dp), contentAlignment = Alignment.Center) { tv.roxy.tv.ui.components.LoadingCircle(20.dp, color = Color.White, tag = "button-loading") }
            return@Row
        }
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A chip of a row of choices, in the music side's look (Drew 2026-12-16: "carry it over"):
 * a hairline frame in Roxy's blue, and a breath of the blue inside the one that is chosen;
 * its size and room are what they were, so no page moves. [trailing] adds an icon (a
 * dropdown arrow).
 */
@Composable
fun Chip(text: String, selected: Boolean, trailing: ImageVector? = null, onClick: () -> Unit) {
    val on by androidx.compose.animation.core.animateFloatAsState(if (selected) 1f else 0f, androidx.compose.animation.core.tween(200), label = "chip")
    val words = if (selected) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.71f)
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier.height(34.dp).clip(shape).background(ShowsColors.accent.copy(alpha = 0.18f * on))
            .border(1.dp, ShowsColors.accent.copy(alpha = 0.22f + 0.38f * on), shape)
            .clickable(onClick = onClick).semantics { this.selected = selected }.padding(start = 16.dp, end = if (trailing != null) 8.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = words, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        if (trailing != null) Icon(trailing, contentDescription = null, tint = words, modifier = Modifier.size(20.dp))
    }
}

/** Back button: a plain white arrow (no backing circle, the owner's preference); the ripple stays round. */
@Composable
fun BackCircle(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White, modifier = Modifier.size(24.dp))
    }
}

/** Section heading inside a detail page or Settings. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = modifier.padding(horizontal = PhonePad, vertical = 8.dp))
}

/** Small "watched" tick shown on episodes the user has finished. */
@Composable
fun WatchedCheck(modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Icon(Icons.Filled.CheckCircle, contentDescription = "Watched", tint = Color.White, modifier = modifier.size(size))
}

/* ---------- Skeletons ----------
 * Shimmering placeholders shaped like the content they stand in for, so a screen never
 * says "Loading…". They will change as the layouts change; keep each next to the screen
 * it mirrors. */

@Composable
fun shimmerBrush(): Brush {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val x by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "shimmerX",
    )
    val width = 900f
    val start = -width + x * (2400f + width)
    return Brush.linearGradient(
        colors = listOf(Color(0xFF1C1C24), Color(0xFF2A2A34), Color(0xFF1C1C24)),
        start = Offset(start, 0f), end = Offset(start + width, 0f),
    )
}

/** One shimmering block. */
@Composable
fun Bone(modifier: Modifier, shape: Shape = RoundedCornerShape(6.dp)) {
    Box(modifier = modifier.clip(shape).background(shimmerBrush()))
}

/** A text line placeholder. */
@Composable
fun BoneLine(width: Dp, height: Dp = 14.dp, modifier: Modifier = Modifier) {
    Bone(modifier.width(width).height(height), shape = RoundedCornerShape(4.dp))
}

/** Skeleton for a poster row: title line plus three and a half posters. */
@Composable
fun RowSkeleton(modifier: Modifier = Modifier, thumbs: Boolean = false) {
    Column(modifier = modifier.fillMaxWidth()) {
        BoneLine(width = 150.dp, height = 18.dp, modifier = Modifier.padding(start = PhonePad, bottom = 10.dp))
        Row(modifier = Modifier.padding(start = PhonePad), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(columnsFor(4)) {
                if (thumbs) Bone(Modifier.width(ThumbW).aspectRatio(16f / 9f))
                else Bone(Modifier.width(PosterW).aspectRatio(2f / 3f))
            }
        }
    }
}

/** Skeleton for a grid of posters, three across on a phone. */
@Composable
fun GridSkeleton(modifier: Modifier = Modifier, rows: Int = 4) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = PhonePad), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(columnsFor(3)) { Bone(Modifier.weight(1f).aspectRatio(2f / 3f)) }
            }
        }
    }
}
