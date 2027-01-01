package tv.roxy.tv.ui.phone

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenuItem
import tv.roxy.tv.ui.castLanguageLabel
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.CastMember
import tv.roxy.tv.api.ItemDetails
import tv.roxy.tv.data.downloads.formatBytes
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import tv.roxy.tv.ui.shownCast
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/**
 * The "More details" page (Crunchyroll's): a short backdrop, then everything there is to
 * know about the title in labelled rows: the full synopsis, Details (original title,
 * status, aired, network, studio, country, episodes, runtime, ratings), Audio &
 * subtitles and Video from the files on the server, the cast with photos, keywords, and
 * links to the provider pages.
 */
@Composable
fun PhoneDetails(itemId: String, fallbackTitle: String, onBack: () -> Unit, onOpenPerson: (CastMember) -> Unit = {}, discover: Pair<String, Int>? = null) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    // The title's page had it with it: shown at once, and read again behind.
    var details by remember(itemId, discover) { mutableStateOf(app.pages.rememberedDetails(itemId, discover)) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(itemId, discover) {
        // A Discover title (type, TMDB id) may not be in the library; the server fills the
        // same page from TMDB.
        runCatching { if (discover != null) app.api.discoverMoreDetails(discover.first, discover.second) else app.api.itemDetails(itemId) }
            .onSuccess { details = it }
            .onFailure { t -> Timber.w(t, "details"); error = t.message }
    }
    val d = details
    if (d == null) {
        if (error != null) Column(modifier = Modifier.fillMaxSize().statusBarsPadding().padding(PhonePad)) { BackCircle(onBack); Text(error ?: "", color = RoxyColors.error, modifier = Modifier.padding(top = 16.dp)) }
        else DetailSkeleton(onBack)
        return
    }
    val item = d.item
    val x = d.tmdb
    val f = d.facts

    // Same strip as the title page (X at the left, the name beside it) over a plain list
    // of facts; the art stays on the title page.
    Box(modifier = Modifier.fillMaxSize()) {
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + HeaderRow
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = top).navigationBarsPadding().padding(bottom = 24.dp)) {
            androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(220.dp).testTag("details-art")) {
                // The width the picture is drawn at: a 16:9 picture filling this box needs the box's
                // width, or its height's 16:9 if that is wider (asked for at 2 x 420 dp, it was 2,560 px).
                val px = widthPx(maxOf(maxWidth, maxHeight * 16f / 9f))
                RoxyImage(tv.roxy.tv.api.tmdbSized(d.backdrop, px) ?: app.api.imageUrl(item, "backdrop", px) ?: app.api.imageUrl(item, "poster", px), item.title, modifier = Modifier.fillMaxSize(), placeholderTextSize = 14)
                Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to RoxyColors.background)))
            }
            DetailsSections(d, onOpenPerson = onOpenPerson)
            Column(modifier = Modifier.padding(horizontal = PhonePad)) {
                Spacer(Modifier.height(16.dp))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().background(RoxyColors.background).statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeaderIcon(Icons.Filled.Close, "Close", onClick = onBack)
            Text(item.title.ifEmpty { fallbackTitle }, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 6.dp))
        }
    }
}

/**
 * Everything the "More details" page lists, from the synopsis down to the links. Used by
 * that page and inline on a Discover movie page (a movie has no seasons, so its page has
 * room for the details itself).
 */
@Composable
internal fun DetailsSections(d: ItemDetails, onOpenPerson: (CastMember) -> Unit = {}, showTagline: Boolean = true, showStory: Boolean = true) {
    val context = LocalContext.current
    val item = d.item
    val x = d.tmdb
    val f = d.facts
    Column {
    Column(modifier = Modifier.padding(horizontal = PhonePad)) {
        x?.tagline?.takeIf { showTagline && it.isNotBlank() }?.let { Text(it, fontSize = 14.sp, fontStyle = FontStyle.Italic, color = RoxyColors.muted, modifier = Modifier.padding(top = 8.dp)) }

        item.overview?.takeIf { showStory && it.isNotBlank() }?.let {
            DetailSection("Synopsis")
            Text(it, fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.onBackground.copy(alpha = 0.9f))
        }

    }
    CastSection(d, onOpenPerson = onOpenPerson) { DetailSection("Cast") }
    Column(modifier = Modifier.padding(horizontal = PhonePad)) {
        DetailSection("Details")
        DetailRow("Original title", x?.originalTitle)
        DetailRow("Type", when { item.isMovie -> "Movie"; item.isAnime -> "Anime series"; else -> "Series" })
        tv.roxy.tv.ui.crewLines(d).forEach { (label, names) -> DetailRow(label, names) }
        DetailRow("Status", (x?.status ?: item.status)?.takeIf { it.isNotBlank() }?.let { statusLabel(it) })
        DetailRow(if (item.isMovie) "Released" else "First aired", x?.firstAired?.takeIf { it.isNotBlank() } ?: item.premiered)
        DetailRow("Last aired", x?.lastAired?.takeIf { it.isNotBlank() && !item.isMovie })
        DetailRow(if (x?.networks.orEmpty().size > 1) "Networks" else "Network", x?.networks?.joinToString(", "))
        // TMDB's first production company is the animation studio; the library's
        // "studio" field sometimes holds the network instead, so it is the fallback.
        val studio = x?.companies?.firstOrNull() ?: item.studio?.takeIf { it.isNotBlank() && it !in x?.networks.orEmpty() }
        DetailRow("Studio", studio)
        DetailRow("Production", x?.companies?.drop(1)?.take(4)?.joinToString(", "))
        DetailRow("Country", x?.countries?.joinToString(", "))
        DetailRow("Spoken languages", x?.languages?.joinToString(", "))
        DetailRow("Seasons", (item.seasonCount ?: x?.seasons)?.takeIf { it > 0 }?.toString())
        DetailRow("Episodes", x?.episodes?.takeIf { it > 0 }?.toString())
        DetailRow(if (item.isMovie) "Runtime" else "Episode length", x?.runtimeMinutes?.takeIf { it > 0 }?.let { if (item.isMovie) "${it / 60}h ${it % 60}m".removePrefix("0h ") else "$it min" } ?: item.runtimeMinutes?.let { "$it min" })
        DetailRow("Genres", item.genres.joinToString(", "))
        DetailRow("Rating", tv.roxy.tv.ui.ratingLine(item.communityRating, item.ratingCount))
        DetailRow("Content rating", item.officialRating)
        DetailRow("Added to library", item.dateCreated?.take(10)?.takeIf { !it.startsWith("0001") }) // not in the library: no date

        // Languages only: codecs and resolutions differ from episode to episode (each
        // row's three-dot menu has that file's facts).
        if (f != null && f.files > 0) {
            DetailSection("Audio & subtitles")
            DetailRow("Audio", f.audio.joinToString(", ") { languageName(it) }.ifEmpty { null })
            DetailRow("Subtitles", f.subtitles.joinToString(", ") { languageName(it) }.ifEmpty { null })
            DetailRow(if (item.isMovie) "File" else "Files", "${f.files}  ·  ${formatBytes(f.bytes)}")
        }

        if (!x?.keywords.isNullOrEmpty()) {
            DetailSection("Keywords")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                x!!.keywords.forEach { k ->
                    Text(k, fontSize = 12.sp, color = RoxyColors.onBackground, modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(ChipGrey).padding(horizontal = 12.dp, vertical = 6.dp))
                }
            }
        }
        val links = listOf("tmdb" to "TMDB", "anilist" to "AniList", "mal" to "MyAnimeList", "imdb" to "IMDb", "tvdb" to "TheTVDB").mapNotNull { (k, label) -> d.links[k]?.let { label to it } } +
            listOfNotNull(x?.homepage?.takeIf { it.isNotBlank() }?.let { "Official site" to it })
        if (links.isNotEmpty()) {
            DetailSection("Links")
            links.forEach { (label, url) ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, fontSize = 14.sp, color = ShowsColors.accent, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Icon(Icons.Filled.OpenInNew, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
    }
}

/**
 * A title's cast under its [heading]. An anime with more than one voice cast (Japanese
 * and a dub) gets a switch beside the heading; it starts on the one the server names,
 * the dub's for someone who listens to the dub. Nothing at all without a cast.
 */
/**
 * Which language's cast is shown: the app's chip, a size down (it sits beside a heading,
 * not in a row of its own), opening the list of every language the title has a cast in.
 */
@Composable
private fun CastLanguagePicker(shown: tv.roxy.tv.ui.ShownCast, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        Row(
            modifier = Modifier.testTag("cast-languages").height(28.dp).clip(RoundedCornerShape(14.dp)).background(ChipGrey).clickable(onClickLabel = "Cast language") { open = true }.padding(start = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(shown.name.ifBlank { shown.language }, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Icon(Icons.Filled.ArrowDropDown, null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
        PageMenu(expanded = open, onDismissRequest = { open = false }) {
            shown.groups.forEach { g ->
                val on = g.language == shown.language
                DropdownMenuItem(
                    text = { Text(castLanguageLabel(g), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal) },
                    modifier = Modifier.testTag("cast-language-" + g.language).semantics { selected = on },
                    onClick = { open = false; onPick(g.language) },
                )
            }
        }
    }
}

@Composable
internal fun CastSection(d: ItemDetails, onOpenPerson: (CastMember) -> Unit = {}, heading: @Composable () -> Unit) {
    // The pick belongs to this title: another title starts on its own default.
    var picked by rememberSaveable(d.item.id) { mutableStateOf<String?>(null) }
    val shown = shownCast(d, picked)
    if (shown.members.isEmpty()) return
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad), verticalAlignment = Alignment.Bottom) {
        Box(modifier = Modifier.weight(1f)) { heading() }
        if (shown.groups.isNotEmpty()) CastLanguagePicker(shown, modifier = Modifier.padding(start = 12.dp, bottom = 5.dp)) { picked = it }
    }
    CastRow(shown.members, modifier = Modifier.padding(top = 4.dp), language = shown.language, onClick = onOpenPerson)
}

/** The cast as round photos with name and role, scrolling sideways (More details, and a movie's player page). */
@Composable
internal fun CastRow(cast: List<CastMember>, modifier: Modifier = Modifier, language: String = "", onClick: (CastMember) -> Unit = {}) {
    // Another language's cast is another row: it starts at its first person.
    val state = remember(language) { LazyListState() }
    LazyRow(state = state, contentPadding = PaddingValues(horizontal = PhonePad), horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = modifier) {
        items(cast.distinctBy { it.name + "\u0000" + it.character }, key = { it.name + "\u0000" + it.character }) { c ->
            Column(modifier = Modifier.width(84.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = c.tmdbId > 0) { onClick(c) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(modifier = Modifier.size(72.dp).clip(CircleShape).background(RoxyColors.surfaceHigh), contentAlignment = Alignment.Center) {
                    if (c.photo != null) AsyncImage(model = c.photo, contentDescription = c.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Text(c.name.take(1), color = RoxyColors.muted, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                Text(c.name, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                if (c.character.isNotBlank()) Text(c.character, fontSize = 11.sp, lineHeight = 14.sp, color = RoxyColors.muted, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun DetailSection(title: String) {
    Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.padding(top = 22.dp, bottom = 8.dp))
}

/** Label on the left, value on the right; skipped when there is no value. */
@Composable
private fun DetailRow(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Text(label, fontSize = 13.sp, color = RoxyColors.muted, modifier = Modifier.width(128.dp))
        Text(value, fontSize = 13.sp, lineHeight = 18.sp, color = RoxyColors.onBackground, modifier = Modifier.weight(1f))
    }
}

private fun statusLabel(status: String): String = when (status.trim().lowercase()) {
    "returning series", "continuing" -> "Airing"
    "ended" -> "Ended"
    "canceled", "cancelled" -> "Cancelled"
    "in production", "planned", "post production", "upcoming" -> "Upcoming"
    "released" -> "Released"
    else -> status
}
