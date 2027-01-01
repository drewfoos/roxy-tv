package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicPlay
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.TracksQuery
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.components.ReadsWhenShown
import tv.roxy.tv.ui.phone.PhonePad

/*
 * The pages the music's Home and its Playlists tab lead to, beyond the lists a profile
 * makes: what was listened to, in the order it was (History), the songs played most, the
 * songs that came in last, and the library in figures (Stats). The reference has each of
 * them: its Home's heads have an arrow to the whole of what a row shows a little of, and
 * its Playlists tab begins with History and Most Played as lists that are always there.
 */

/** A place of the music's side that a head's arrow, a card or a button leads to. */
enum class MusicPlace { Stats, History, MostPlayed, Added, Liked, Kept, Playlists, Albums, Artists, Wrapped, /** The Discover page, every row of it (DiscoverPages.kt). */ Discover }

/** Goes to a [MusicPlace]; null where there is nowhere to go (a drawing, a test of something else), and what would lead there is then not drawn. */
val LocalMusicGoTo = staticCompositionLocalOf<((MusicPlace) -> Unit)?> { null }

/**
 * How long ago [iso] (a time as the server writes it) was, in the fewest words: "now",
 * "22 min", "3 h", "5 d". Null for no time, one that cannot be read, one to come, and one
 * more than [days] days back (a mark that old says nothing a row needs).
 */
fun ago(iso: String?, nowMs: Long, days: Int = 30): String? {
    val at = runCatching { java.time.Instant.parse(iso ?: return null).toEpochMilli() }.getOrNull() ?: return null
    val min = (nowMs - at) / 60_000
    return when {
        min < 0 -> null
        min < 1 -> "now"
        min < 60 -> "$min min"
        min < 24 * 60 -> (min / 60).toString() + " h"
        min < days * 24L * 60 -> (min / (24 * 60)).toString() + " d"
        else -> null
    }
}

/** The day a listen was on, as a head over that day's listens: "Today", "Yesterday", or the date. */
fun dayOf(iso: String, nowMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    val at = runCatching { java.time.Instant.parse(iso) }.getOrNull() ?: return ""
    val day = at.atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    return when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> day.format(java.time.format.DateTimeFormatter.ofPattern(if (day.year == today.year) "EEE, d MMM" else "d MMM yyyy", java.util.Locale.ENGLISH))
    }
}

/** The time of day of a listen, as a mark on its row. */
fun timeOf(iso: String, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String? =
    runCatching { java.time.Instant.parse(iso).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("H:mm", java.util.Locale.ENGLISH)) }.getOrNull()

// ---- a list of songs that is always there: the most played, the last to come in

/** The lists of songs that are not a profile's making. [what] is the order the server is asked for, and names the page. */
internal fun songsPageName(what: String): String = if (what == "added") "Recently added" else "Most played"

/** How many songs such a page shows at most: it is the head of a long list, not the library in another order (the Library has that). */
const val MORE_SONGS = 200

@Composable
fun MusicSongsPage(what: String, bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<List<MusicTrack>> = viewModel(key = "music-songs-$what") {
        ReadViewModel(songsPageName(what).lowercase()) { app.api.music.tracks(TracksQuery(sort = if (what == "added") "added" else "plays", played = what != "added", limit = MORE_SONGS)).tracks }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsWhenShown { vm.load() }
    OnServerBack { vm.load() }
    MusicSongsBody(what, state, bottomInset, onBack, onRetry = { vm.load() })
}

@Composable
internal fun MusicSongsBody(what: String, state: Read<List<MusicTrack>>, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}) {
    val look = LocalMusicLook.current
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton() }) { tracks ->
        val marked = rememberMarked(tracks, null)
        val across = songsAcross()
        LazyColumn(state = rememberSongList(across), modifier = Modifier.fillMaxSize().testTag("music-songs-$what"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") { PageName(songsPageName(what), plural(tracks.size, "song"), if (what == "added") Icons.Outlined.LibraryAdd else Icons.AutoMirrored.Outlined.TrendingUp) }
            item(key = "play") { PlayButtons(tracks, null) }
            // The most played say how often, in their cover's corner.
            songs(across, tracks, null, marked, lead = { _, t -> if (what == "added") null else t.playCount.takeIf { it > 0 }?.let { "$it×" } })
            if (tracks.isEmpty()) item(key = "none") {
                Text(if (what == "added") "Songs show up here as they come in." else "Songs you listen to show up here.", fontSize = 14.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp))
            }
        }
    }
}

/** The head of a page that is a list with a name of its own: a picture in the look's colour, the name, what it holds. */
@Composable
internal fun PageName(name: String, holds: String?, icon: ImageVector) {
    val look = LocalMusicLook.current
    Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(54.dp).clip(MusicShape.cover).background(look.pill), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = look.accent, modifier = Modifier.size(26.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(start = 14.dp)) {
            Text(name, fontSize = MusicType.page, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (holds != null) Text(holds, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.soft, modifier = Modifier.testTag("page-holds"))
        }
    }
}

// ---- what was listened to

/** How many listens the History page reads: the last of them, the latest first. */
const val HISTORY_LISTENS = 300

@Composable
fun MusicHistoryPage(bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<List<MusicPlay>> = viewModel(key = "music-history") { ReadViewModel("what you listened to") { app.api.music.plays(HISTORY_LISTENS) } }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsWhenShown { vm.load() }
    OnServerBack { vm.load() }
    MusicHistoryBody(state, bottomInset, onBack, onRetry = { vm.load() })
}

/** A row of the History page: a day's head, or the listen at [place] among them all. */
sealed interface HistoryRow {
    data class Day(val name: String, val listens: Int) : HistoryRow
    data class Listen(val place: Int, val time: String?) : HistoryRow
}

/** The listens (latest first) as the page's rows: each day's under a head that names the day and says how many. */
fun historyRows(plays: List<MusicPlay>, nowMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<HistoryRow> {
    val rows = ArrayList<HistoryRow>()
    var i = 0
    while (i < plays.size) {
        val day = dayOf(plays[i].at, nowMs, zone)
        var end = i
        while (end < plays.size && dayOf(plays[end].at, nowMs, zone) == day) end++
        rows += HistoryRow.Day(day, end - i)
        for (p in i until end) rows += HistoryRow.Listen(p, timeOf(plays[p].at, zone))
        i = end
    }
    return rows
}

@Composable
internal fun MusicHistoryBody(state: Read<List<MusicPlay>>, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}, nowMs: Long = System.currentTimeMillis()) {
    val look = LocalMusicLook.current
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton() }) { plays ->
        // What a press plays: the listens as a list, from the one pressed (a song heard twice is in it twice, as it was heard).
        val tracks = remember(plays) { plays.map { it.track } }
        val rows = remember(plays, nowMs) { historyRows(plays, nowMs) }
        val across = songsAcross()
        // Where its days begin among the listens: each begins a line of its own.
        val days = remember(rows) { rows.indices.filter { rows[it] is HistoryRow.Day } }
        val starts = remember(rows) { days.map { (rows[it + 1] as HistoryRow.Listen).place } }
        val marked = rememberMarked(tracks, null)
        LazyColumn(state = rememberSongList(across, starts), modifier = Modifier.fillMaxSize().testTag("music-history"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") { PageName("History", if (plays.size >= HISTORY_LISTENS) "The last " + plural(plays.size, "listen") else plural(plays.size, "listen"), Icons.Outlined.History) }
            days.forEachIndexed { k, at ->
                item(key = "h$at", contentType = "day") {
                    val day = rows[at] as HistoryRow.Day
                    Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, top = 12.dp, bottom = 8.dp).testTag("history-day"), verticalAlignment = Alignment.CenterVertically) {
                        Text(day.name, fontSize = MusicType.head, fontWeight = FontWeight.Bold, color = look.text)
                        Text("  •  " + day.listens, fontSize = MusicType.head, fontWeight = FontWeight.Bold, color = look.soft)
                    }
                }
                songLines((days.getOrNull(k + 1) ?: rows.size) - at - 1, across, key = { SONG_KEY + (starts[k] + it) }) { i, row ->
                    val listen = rows[at + 1 + i] as HistoryRow.Listen
                    SongRow(tracks, listen.place, marked, null, listen.time, row)
                }
            }
            if (plays.isEmpty()) item(key = "none") {
                Text("Songs you listen to show up here, in the order you heard them.", fontSize = 14.sp, lineHeight = 20.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp))
            }
        }
    }
}

// ---- the library in figures

/** What the Stats page shows: what the library holds, what the profile has of it, and what it plays most. */
data class StatsData(val songs: Int, val albums: Int, val artists: Int, val genres: Int, val playlists: Int, val liked: Int, val played: Int, val most: List<MusicTrack>)

@Composable
fun MusicStatsPage(bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<StatsData> = viewModel(key = "music-stats") {
        ReadViewModel("your music in figures") {
            coroutineScope {
                val home = async { app.api.music.home() }
                val genres = async { runCatching { app.api.music.genres().size }.getOrDefault(0) }
                val playlists = async { runCatching { app.api.music.playlists().size }.getOrDefault(0) }
                val liked = async { runCatching { app.api.music.tracks(TracksQuery(favorite = true, limit = 1)).total }.getOrDefault(0) }
                val played = async { runCatching { app.api.music.tracks(TracksQuery(played = true, limit = 1)).total }.getOrDefault(0) }
                val h = home.await()
                StatsData(h.counts.tracks, h.counts.albums, h.counts.artists, genres.await(), playlists.await(), liked.await(), played.await(), h.mostPlayed.take(10))
            }
        }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsWhenShown { vm.load() }
    OnServerBack { vm.load() }
    MusicStatsBody(state, bottomInset, onBack, onRetry = { vm.load() })
}

/** The figures of the Stats page, in the order they stand, two across. [kept]: how many songs are on the phone. */
fun statFigures(d: StatsData, kept: Int): List<Pair<String, Int>> = listOf(
    "Songs" to d.songs, "Albums" to d.albums, "Artists" to d.artists, "Genres" to d.genres,
    "Playlists" to d.playlists, "Liked songs" to d.liked, "Songs played" to d.played, "On this phone" to kept,
)

private fun statIcon(name: String): ImageVector = when (name) {
    "Albums" -> Icons.Outlined.Album
    "Artists" -> Icons.Outlined.Person
    "Genres" -> Icons.Outlined.Category
    "Playlists" -> MusicIcons.Playlists
    "Liked songs" -> Icons.Filled.Favorite
    "Songs played" -> Icons.Outlined.History
    "On this phone" -> Icons.Filled.DownloadDone
    else -> Icons.Outlined.MusicNote
}

@Composable
internal fun MusicStatsBody(state: Read<StatsData>, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}) {
    val look = LocalMusicLook.current
    val kept = LocalKeptIds.current.size
    val go = LocalMusicGoTo.current
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton() }) { d ->
        val marked = rememberMarked(d.most, null)
        val across = songsAcross()
        LazyColumn(state = rememberSongList(across), modifier = Modifier.fillMaxSize().testTag("music-stats"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") { PageName("Stats", "Your music in figures", MusicIcons.Chart) }
            items(statFigures(d, kept).chunked(2), key = { it.first().first }) { pair ->
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { (name, n) -> FigureCard(name, n, statIcon(name), Modifier.weight(1f)) }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            // Roxy Wrapped under the figures and above Most played, with room on both sides (Drew 2026-12-16); always here, in season or not.
            if (go != null) item(key = "wrapped") { WrappedCard(WrappedSeason.yearOf(LocalTheme.current.now.toLocalDate()), modifier = Modifier.padding(top = 16.dp, bottom = 10.dp)) { go(MusicPlace.Wrapped) } }
            if (d.most.isNotEmpty()) {
                item(key = "most-head") { RowHead("Most played", Icons.AutoMirrored.Outlined.TrendingUp, modifier = Modifier.padding(top = 14.dp)) }
                songs(across, d.most, null, marked, lead = { _, t -> t.playCount.takeIf { it > 0 }?.let { "$it×" } })
            }
        }
    }
}

/** A figure of the Stats page: its picture, what it counts, and the count at the card's end. */
@Composable
private fun FigureCard(name: String, n: Int, icon: ImageVector, modifier: Modifier = Modifier) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.clip(MusicShape.card).background(look.card).testTag("stat").padding(horizontal = 12.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = look.accent.copy(alpha = 0.8f), modifier = Modifier.size(22.dp))
        Text(name, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 10.dp))
        Text("%,d".format(n), fontSize = MusicType.head, fontWeight = FontWeight.Bold, color = look.text, maxLines = 1)
    }
}

// ---- what Home shows

/** A section of Home, as the page that chooses among them names it. */
class HomeSection(val key: String, val name: String, val icon: ImageVector)

/**
 * Home's sections, in the order they stand. The ones whose key begins with "d-" are the
 * rows of Discover (songs the library does not have, from the server's music source), each
 * kind of row a section ([discoverSection]): they are on Home only while the server has a
 * music source.
 */
val HOME_SECTIONS: List<HomeSection> by lazy {
    listOf(
        HomeSection("wrapped", "Your year in music", Icons.Outlined.AutoAwesome),
        HomeSection("mixes", "Mixes", Icons.Outlined.MusicNote), HomeSection("quick", "Jump back in", Icons.Outlined.History),
        HomeSection("most", "Most played", Icons.AutoMirrored.Outlined.TrendingUp), HomeSection("added", "Recently added", Icons.Outlined.LibraryAdd),
        HomeSection("d-history", "Discover: from your history", discoverRowIcon("history")), HomeSection("d-because", "Discover: because you listened", discoverRowIcon("because:")),
        HomeSection("d-more", "Discover: more from your artists", discoverRowIcon("more")), HomeSection("d-like", "Discover: artists like yours", discoverRowIcon("like:")),
        HomeSection("explore", "Explore your albums", Icons.Outlined.Album), HomeSection("artists", "Top artists", Icons.Outlined.Person),
        HomeSection("playlists", "Your playlists", MusicIcons.Playlists),
    )
}

/** The sections Home can show on this server: all of them where it has a music source ([discover]), else all but Discover's. */
fun homeSections(discover: Boolean): List<HomeSection> = if (discover) HOME_SECTIONS else HOME_SECTIONS.filter { !it.key.startsWith("d-") }

/**
 * [hidden] (the sections Home leaves out) after a press on the section [key]: one that is
 * left out is shown again; one that is shown is left out, unless it is the last one shown
 * of [sections] (a Home with nothing on it is not a choice anybody means).
 */
fun homeToggle(hidden: Set<String>, key: String, sections: List<HomeSection> = HOME_SECTIONS): Set<String> = when {
    key in hidden -> hidden - key
    sections.count { it.key !in hidden } <= 1 -> hidden
    else -> hidden + key
}

/**
 * What the choosing of Home's sections asks: each section with how it stands, and a press
 * turns it the other way and asks again ([again]), so several can be changed in one go.
 */
fun homeSectionsAsk(hidden: Set<String>, set: (Set<String>) -> Unit, again: (Set<String>) -> Unit, sections: List<HomeSection> = HOME_SECTIONS): SheetAsk =
    SheetAsk("Home", "What the page shows", sections.map { s ->
        SheetEntry(s.name, icon = s.icon, detail = if (s.key in hidden) "Hidden" else "Shown") { homeToggle(hidden, s.key, sections).let { next -> set(next); again(next) } }
    })
