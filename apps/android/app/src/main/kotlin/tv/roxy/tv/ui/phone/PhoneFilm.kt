package tv.roxy.tv.ui.phone

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.ItemDetails
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.tmdbSized
import tv.roxy.tv.ui.Alike
import tv.roxy.tv.ui.castLine
import tv.roxy.tv.ui.components.ProgressBar
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.crewLines
import tv.roxy.tv.ui.filmLeft
import tv.roxy.tv.ui.filmLength
import tv.roxy.tv.ui.filmPicture
import tv.roxy.tv.ui.filmPlayLabel
import tv.roxy.tv.ui.filmYear
import tv.roxy.tv.ui.ratingLine
import tv.roxy.tv.ui.pages
import tv.roxy.tv.ui.readsAhead
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/**
 * What stands under a film's banner, in the order Netflix gives it on a phone: the name
 * and the facts, Play and Download across the page, the story, who is in it, and a row of
 * small signs (Watchlist, Watched, Details, Share). A film is one video: the page holds
 * its buttons itself, with no list of one row under a tab and no bar at the foot.
 */
@Composable
internal fun FilmInfo(
    movie: Item, api: RoxyApi, details: ItemDetails?, detailsKnown: Boolean, pending: Boolean,
    onPlay: () -> Unit, onDownload: () -> Unit, onDetails: () -> Unit,
) {
    TitleLogoColumn(logo = titleLogo(api, movie), title = movie.title) {
        if (titleInfoPending(movie, pending)) {
            // Opened with only a name to go by: everything's place is held.
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.testTag("title-info-pending")) {
                BoneLine(width = 190.dp, height = 13.dp, modifier = Modifier.padding(top = 10.dp))
                BoneLine(width = 220.dp, height = 13.dp, modifier = Modifier.padding(top = 11.dp))
                repeat(2) { Bone(Modifier.padding(top = if (it == 0) 18.dp else 8.dp).fillMaxWidth().height(FilmButtonHeight), shape = RoundedCornerShape(FilmButtonCorner)) }
                repeat(3) { BoneLine(width = if (it == 2) 220.dp else 340.dp, height = 12.dp, modifier = Modifier.align(Alignment.Start).padding(top = if (it == 0) 18.dp else 8.dp)) }
                Spacer(Modifier.height(110.dp))
            }
            return@TitleLogoColumn
        }
        FactsLine(age = movie.officialRating?.takeIf { it.isNotBlank() }?.let { ageLabel(it) }, audio = null, facts = listOfNotNull(filmYear(movie), filmLength(movie.runtimeMinutes), audioBadge(movie), filmPicture(movie)))
        val about = listOfNotNull(ratingLine(movie.communityRating, movie.ratingCount), movie.genres.take(3).joinToString(", ").ifEmpty { null }).joinToString("  ·  ")
        if (about.isNotEmpty()) Text(about, fontSize = 13.sp, color = FactsGrey, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp).testTag("rating-line"))

        filmLeft(movie)?.let { left ->
            Row(modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag("film-progress"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp))) { ProgressBar(movie.progressFraction ?: 0f) }
                Text(left, fontSize = 12.sp, color = FactsGrey, modifier = Modifier.padding(start = 12.dp))
            }
        }
        PlayButton(filmPlayLabel(movie), modifier = Modifier.fillMaxWidth().padding(top = if (filmLeft(movie) != null) 12.dp else 18.dp).testTag("film-play"), height = FilmButtonHeight, corner = FilmButtonCorner, container = ShowsColors.accent, content = ShowsColors.onAccent, onClick = { if (movie.isPlayable) onPlay() })
        DownloadWideButton(movie, onDownload = onDownload, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("film-download"))

        movie.overview?.takeIf { it.isNotBlank() }?.let { story ->
            var whole by rememberSaveable(movie.id) { mutableStateOf(false) }
            Text(
                story, fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.onBackground.copy(alpha = 0.92f),
                maxLines = if (whole) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp).clickable(onClickLabel = if (whole) "Show less" else "Show all of it") { whole = !whole }.testTag("film-story"),
            )
        }
        FilmCredits(details, detailsKnown, onDetails)
        FilmSigns(movie, onDetails)
    }
}

/** What stands beside a film's picture on a wide page ([TitleWide]): [FilmInfo]'s, with the buttons in one line under them. */
@Composable
internal fun WideFilmWords(
    movie: Item, api: RoxyApi, details: ItemDetails?, detailsKnown: Boolean, pending: Boolean,
    onPlay: () -> Unit, onDownload: () -> Unit, onDetails: () -> Unit,
) {
    if (titleInfoPending(movie, pending)) WideWordsWaiting()
    else {
        FactsLine(age = movie.officialRating?.takeIf { it.isNotBlank() }?.let { ageLabel(it) }, audio = null, facts = listOfNotNull(filmYear(movie), filmLength(movie.runtimeMinutes), audioBadge(movie), filmPicture(movie)))
        WideAbout(movie.communityRating, movie.ratingCount, movie.genres)
        movie.overview?.takeIf { it.isNotBlank() }?.let { WideStory(it, lines = 3, opens = movie.id) }
        Box(Modifier.widthIn(max = TitleWide.Words)) { FilmCredits(details, detailsKnown, onDetails) }
        filmLeft(movie)?.let { left ->
            Row(modifier = Modifier.width(WideFilmButton * 2 + 12.dp).padding(top = 12.dp).testTag("film-progress"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp))) { ProgressBar(movie.progressFraction ?: 0f) }
                Text(left, fontSize = 12.sp, color = FactsGrey, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
    WideButtons {
        PlayButton(filmPlayLabel(movie), modifier = Modifier.width(WideFilmButton).testTag("film-play"), height = FilmButtonHeight, pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent, onClick = { if (movie.isPlayable) onPlay() })
        DownloadWideButton(movie, onDownload = onDownload, modifier = Modifier.width(WideFilmButton).testTag("film-download"), corner = FilmButtonHeight / 2)
        FilmSigns(movie, onDetails, modifier = Modifier)
    }
}

private val WideFilmButton = 210.dp

internal val FilmButtonHeight = 46.dp
internal val FilmButtonCorner = 6.dp

/** Who is in it and who made it, small, a line each; a press opens everything about the film. Read a moment after the page: the lines' place is held. */
@Composable
private fun FilmCredits(details: ItemDetails?, known: Boolean, onDetails: () -> Unit) {
    val lines = listOfNotNull(castLine(details, max = 4)?.let { "Starring" to it.second }) + crewLines(details).take(1)
    if (known && lines.isEmpty()) return
    Column(modifier = Modifier.fillMaxWidth().clickable(enabled = known, onClick = onDetails).padding(top = 10.dp).heightIn(min = 36.dp).testTag("film-credits")) {
        if (!known) repeat(2) { BoneLine(width = if (it == 0) 280.dp else 150.dp, height = 11.dp, modifier = Modifier.padding(top = 4.dp, bottom = 3.dp)) }
        else lines.forEach { (label, names) ->
            Text(
                buildAnnotatedString { append("$label: "); withStyle(SpanStyle(color = Color.White.copy(alpha = 0.8f))) { append(names) } },
                fontSize = 12.sp, lineHeight = 18.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The small signs under the story, from the left as Netflix's: what can be done with the film beside playing it. */
@Composable
private fun FilmSigns(movie: Item, onDetails: () -> Unit, modifier: Modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val scope = rememberCoroutineScope()
    // Shown as pressed at once, and put back if the server did not take it (which is said by itself).
    var saved by remember(movie.id, movie.userData?.isFavorite) { mutableStateOf(movie.userData?.isFavorite == true) }
    var watched by remember(movie.id, movie.isWatched) { mutableStateOf(movie.isWatched) }
    Row(modifier = modifier) {
        FilmSign(if (saved) Icons.Filled.Check else Icons.Outlined.Add, "Watchlist", if (saved) "On your Watchlist" else "Add to Watchlist") {
            val want = !saved
            saved = want
            scope.launch { app.setWatchlist(movie.id, want).onFailure { saved = !want } }
        }
        FilmSign(if (watched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle, "Watched", if (watched) "Mark as unwatched" else "Mark as watched", lit = watched) {
            val want = !watched
            watched = want
            scope.launch { app.markWatched(movie.id, want).onFailure { watched = !want } }
        }
        FilmSign(Icons.Outlined.Info, "Details", "Details", onClick = onDetails)
        FilmSign(Icons.Outlined.Share, "Share", "Share") {
            val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, listOfNotNull(movie.title, movie.shareUrl).joinToString("\n")) }
            context.startActivity(Intent.createChooser(send, "Share"))
        }
    }
}

@Composable
private fun FilmSign(icon: ImageVector, words: String, says: String, lit: Boolean = false, onClick: () -> Unit) {
    Column(
        modifier = Modifier.width(80.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).semantics(mergeDescendants = true) { contentDescription = says }.padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = if (lit) ShowsColors.accent else Color.White, modifier = Modifier.size(25.dp))
        Text(words, fontSize = 11.sp, lineHeight = 13.sp, color = RoxyColors.muted, maxLines = 1)
    }
}

/** Posters across under "More like this": three on a phone, as Netflix's. */
@Composable
internal fun alikeAcross(): Int = columnsFor(3)
private val AlikeGap = 10.dp

/** A row of what is like the film: a poster, the library's tick on it, its name in one line. */
@Composable
internal fun AlikeRow(row: List<Alike>, api: RoxyApi, onOpen: (Alike) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(AlikeGap)) {
        row.forEach { a ->
            val title = a.item?.title ?: a.found?.title.orEmpty()
            Column(modifier = Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).readsAhead(pages()?.of(a)).clickable(role = Role.Button) { onOpen(a) }) {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(RoxyColors.surfaceHigh)) {
                    val url = a.item?.let { api.imageUrl(it, "poster", widthPx(maxWidth)) } ?: tmdbSized(a.found?.poster, widthPx(maxWidth))
                    if (url != null) AsyncImage(model = url, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    StatusBadge(a.item != null || a.found?.inLibrary == true, a.found?.requestStatus, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
                }
                Text(title, fontSize = 12.sp, lineHeight = 16.sp, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp, bottom = 4.dp))
            }
        }
        repeat(alikeAcross() - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

/** The first posters' places while they are being read. */
@Composable
internal fun AlikeWaiting() {
    Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, top = 14.dp, bottom = 8.dp).testTag("alike-pending"), horizontalArrangement = Arrangement.spacedBy(AlikeGap)) {
        repeat(alikeAcross()) { Bone(Modifier.weight(1f).aspectRatio(2f / 3f)) }
    }
}
