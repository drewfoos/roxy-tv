package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.DiscoverAlbumPage
import tv.roxy.tv.api.DiscoverArtistPage
import tv.roxy.tv.api.DiscoverCard
import tv.roxy.tv.api.DiscoverLimits
import tv.roxy.tv.api.DiscoverPage
import tv.roxy.tv.api.MusicDiscoverRow
import tv.roxy.tv.api.DiscoverSimilar
import tv.roxy.tv.api.DiscoverSource
import tv.roxy.tv.music.DiscoverRows
import tv.roxy.tv.music.Gets
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.components.ReadsWhenShown
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.PhonePad

/*
 * The pages of the music side's Discover: the page behind Home's rows (every row whole,
 * and the songs being fetched), and the pages of an artist, an album and "more like this"
 * at the source. The web's are apps/web/src/pages/MusicDiscover.tsx. All of it is there
 * only while the server says a music source is set up.
 */

/** Why the source gave nothing when it was last asked, for whoever looks at its rows of before; null: it answered. */
fun sourceWords(source: DiscoverSource): String? = when (source.problem) {
    "away" -> "The music source is not answering. These are its suggestions from before."
    "key" -> "The music source refuses this server’s key. These are its suggestions from before."
    "later" -> "The music source is holding back for now. These are its suggestions from before."
    else -> null
}

/** How many gets the profile has of how many it may have: "1 of 3 at once · 4 of 50 today". */
fun limitsWords(limits: DiscoverLimits): String = "${limits.underWay} of ${limits.atOnce} at once  ·  ${limits.today} of ${limits.perDay} today"

/** A row's name as a chip has room for it. */
fun discoverChip(row: MusicDiscoverRow): String = when (discoverSection(row.key)) {
    "d-history" -> "History"
    "d-because" -> row.title.removePrefix("Because you listened to ").ifEmpty { row.title }
    "d-more" -> "Your artists"
    else -> row.title
}

/** The rows a page shows: what was hidden here left out, a row with nothing left not there, and a key that comes again taken once (a row is a section of the page under its key). */
fun shownRows(rows: List<MusicDiscoverRow>, shown: (List<DiscoverCard>) -> List<DiscoverCard>): List<MusicDiscoverRow> =
    rows.map { r -> r.copy(items = shown(r.items)) }.filter { it.items.isNotEmpty() }.distinctBy { it.key }

/** The rows' store as a page's state: the rows once there are any to show, a failure only while there are none. */
internal fun readOf(state: DiscoverRows.State): Read<DiscoverPage> = when {
    state.page != null -> Read.Ready(state.page)
    state.failed != null -> Read.Failed(state.failed)
    else -> Read.Loading
}

/** A few words across a page: what the source's rows are, a hint. */
@Composable
private fun Note(words: String, modifier: Modifier = Modifier) {
    val look = LocalMusicLook.current
    Text(
        words, fontSize = MusicType.small, lineHeight = 16.sp, color = look.soft,
        modifier = modifier.fillMaxWidth().padding(horizontal = PhonePad).padding(bottom = 12.dp).clip(MusicShape.card).background(look.card).padding(horizontal = 12.dp, vertical = 10.dp).testTag("discover-note"),
    )
}

/** Suggested songs as rows of a list, each with its own Get. [numbers]: 1, 2, 3 down the list. */
internal fun LazyListScope.discoverSongs(cards: List<DiscoverCard>, gets: Gets.Now, canGet: Boolean, key: String, numbers: Boolean = false) {
    items(cards.size, key = { key + ":" + cards[it].name + ":" + it }, contentType = { "suggestion" }) { i ->
        DiscoverSongRow(cards[i], gets.of(cards[i]), canGet, Modifier.songRow(), lead = if (numbers) (i + 1).toString() else null)
    }
}

// ---- the page behind Home's rows

/**
 * The Discover page: the songs being fetched with what can be done about each, then the
 * profile's rows whole. Songs are rows of a list here (their Get at the row's end, how
 * their get stands in whole words); albums and artists stay cards in a row. [row]: the row
 * whose arrow on Home led here; the page opens on that one alone, and its chips lead to
 * the others.
 */
@Composable
fun MusicDiscoverPage(row: String?, bottomInset: Dp, onBack: () -> Unit) {
    val hands = LocalDiscover.current
    if (hands == null) {
        // The server has no music source (any more): there is nothing here.
        MusicDiscoverBody(Read.Failed("This server has no music source set up."), Gets.Now(), bottomInset, onBack)
        return
    }
    val rows by hands.store.rows.state.collectAsStateWithLifecycle()
    val gets by hands.store.gets.now.collectAsStateWithLifecycle()
    val hidden by hands.store.hidden.version.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { hands.store.rows.want() }
    OnServerBack { hands.store.rows.read() }
    val state = remember(rows, hidden) { readOf(rows).let { r -> if (r is Read.Ready) Read.Ready(r.value.copy(rows = shownRows(r.value.rows, hands.store.hidden::shown))) else r } }
    MusicDiscoverBody(state, gets, bottomInset, onBack, onRetry = { hands.store.rows.read() }, row = row)
}

@Composable
internal fun MusicDiscoverBody(
    state: Read<DiscoverPage>, gets: Gets.Now, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {},
    row: String? = null, nowMs: Long = System.currentTimeMillis(),
) {
    val look = LocalMusicLook.current
    ReadPage(state, onBack, onRetry, skeleton = { DiscoverSkeleton() }) { d ->
        val rows = remember(d.rows) { shownRows(d.rows) { it } }
        val open = gets.open
        // The row the page shows alone (a chip pressed, or the row whose arrow led here); null: all of them.
        var only by rememberSaveable { mutableStateOf(row) }
        val shown = rows.filter { only == null || rows.none { r -> r.key == only } || it.key == only }
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-discover"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") { PageName("Discover", "Songs you do not have yet", Icons.Outlined.Explore) }
            sourceWords(d.source)?.let { words -> item(key = "problem") { Note(words) } }
            if (open.isNotEmpty()) {
                item(key = "gets-head") {
                    RowHead("Being fetched", Icons.Outlined.Schedule, count = open.size)
                    (gets.limits ?: d.limits)?.let { Text(limitsWords(it), fontSize = MusicType.small, color = look.soft, modifier = Modifier.padding(start = PhonePad, end = PhonePad, bottom = 8.dp).testTag("discover-limits")) }
                }
                items(open.size, key = { "get:" + open[it].id }, contentType = { "get" }) { GetRow(open[it], nowMs = nowMs) }
                item(key = "gets-foot") { androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp)) }
            }
            if (rows.size > 1) item(key = "chips") {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 12.dp).testTag("discover-chips"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rows.forEach { r -> MusicChip(discoverChip(r) + "  " + r.items.size, selected = only == r.key, modifier = Modifier.testTag("discover-chip")) { only = if (only == r.key) null else r.key } }
                }
            }
            for (r in shown) {
                val songs = r.items.filter { it.kind == "song" }
                val places = r.items.filter { it.kind != "song" }
                item(key = "head:" + r.key) { RowHead(r.title, discoverRowIcon(r.key), count = r.items.size, modifier = Modifier.padding(top = 4.dp)) }
                discoverSongs(songs, gets, d.source.canGet, key = r.key)
                if (places.isNotEmpty()) item(key = "cards:" + r.key) { DiscoverCards(places, gets, d.source.canGet, Modifier.padding(bottom = 16.dp)) }
                else item(key = "foot:" + r.key) { androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp)) }
            }
            if (rows.isEmpty()) item(key = "none") {
                // The server is still making the rows: said, with the rows' places under it. Else there is nothing to suggest, and why.
                if (d.making) Column(modifier = Modifier.testTag("discover-making")) {
                    Note("Looking for songs you do not have yet…")
                    repeat(4) { Bone(Modifier.fillMaxWidth().padding(bottom = SongRowGap).height(SongRowHeight), shape = androidx.compose.ui.graphics.RectangleShape) }
                } else Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp).testTag("discover-none")) {
                    Text("Nothing to suggest yet", fontSize = 19.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = look.text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    Text(
                        "Suggestions are made from what you listen to: play some songs, like a few, or bring in a listening history under Account.",
                        fontSize = 14.sp, lineHeight = 20.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

/** The Discover page before it is read: its name's place, then rows. */
@Composable
private fun DiscoverSkeleton() {
    Column(modifier = Modifier.fillMaxSize().testTag("music-page-loading")) {
        Bone(Modifier.padding(start = PhonePad, bottom = 22.dp).fillMaxWidth(0.5f).height(54.dp), shape = MusicShape.cover)
        repeat(6) { Bone(Modifier.fillMaxWidth().padding(bottom = SongRowGap).height(SongRowHeight), shape = androidx.compose.ui.graphics.RectangleShape) }
    }
}

// ---- an artist at the source

/** A page of the source's is read when it comes to the front, and again when the server is back; its cards go by the one store of gets, which is read once for it. */
@Composable
private fun <T : Any> ReadsItself(vm: ReadViewModel<T>) {
    val hands = LocalDiscover.current
    ReadsWhenShown { vm.load(); hands?.store?.gets?.want() }
    OnServerBack { vm.load() }
}

/** How the profile's gets stand, and what was hidden here, for a page of the source's. */
@Composable
private fun rememberGets(): Pair<Gets.Now, (List<DiscoverCard>) -> List<DiscoverCard>> {
    val hands = LocalDiscover.current ?: return Gets.Now() to { it }
    val gets by hands.store.gets.now.collectAsStateWithLifecycle()
    // (Read here so that the page is drawn again when something is hidden or shown again.)
    val hidden by hands.store.hidden.version.collectAsStateWithLifecycle()
    return gets to remember(hidden) { { cards: List<DiscoverCard> -> hands.store.hidden.shown(cards) } }
}

/**
 * An artist at the source: their top songs (each with its own Get; one the library has is
 * the library's own row, and plays), their singles and albums newest first, and artists
 * like them. Nothing of theirs is left out here; only among the artists like them is what
 * the profile hid.
 */
@Composable
fun MusicDiscoverArtistPage(ref: String, bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<DiscoverArtistPage> = viewModel(key = "music-discover-artist:$ref") { ReadViewModel("the artist") { app.api.music.discoverArtist(ref) } }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsItself(vm)
    val (gets, shown) = rememberGets()
    MusicDiscoverArtistBody(state, gets, bottomInset, onBack, { vm.load() }, shown)
}

@Composable
internal fun MusicDiscoverArtistBody(state: Read<DiscoverArtistPage>, gets: Gets.Now, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}, shown: (List<DiscoverCard>) -> List<DiscoverCard> = { it }) {
    val look = LocalMusicLook.current
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton(round = true) }) { d ->
        val a = d.artist
        val similar = shown(d.similar)
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-discover-artist"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") { PageHead(a.art, a.title, null, facts = if (a.inLibrary) "Some of their songs are in your library" else "Not in your library", round = true, suggested = true) }
            if (d.songs.isNotEmpty()) {
                item(key = "songs-head") { RowHead("Top songs", Icons.Outlined.MusicNote, count = d.songs.size) }
                discoverSongs(d.songs, gets, d.canGet, key = "top", numbers = true)
                item(key = "songs-foot") { androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp)) }
            }
            if (d.singles.isNotEmpty()) item(key = "singles") {
                RowHead("Singles and EPs", Icons.Outlined.Album, count = d.singles.size)
                DiscoverCards(d.singles, gets, d.canGet, Modifier.padding(bottom = 16.dp), tag = "discover-singles")
            }
            if (d.albums.isNotEmpty()) item(key = "albums") {
                RowHead("Albums", Icons.Outlined.LibraryMusic, count = d.albums.size)
                DiscoverCards(d.albums, gets, d.canGet, Modifier.padding(bottom = 16.dp), tag = "discover-albums")
            }
            if (similar.isNotEmpty()) item(key = "similar") {
                RowHead("Artists like " + a.title, Icons.Outlined.Groups, count = similar.size)
                DiscoverCards(similar, gets, d.canGet, Modifier.padding(bottom = 16.dp), tag = "discover-similar")
            }
            if (d.songs.isEmpty() && d.singles.isEmpty() && d.albums.isEmpty() && d.similar.isEmpty()) item(key = "none") {
                Text("The music source has nothing of this artist.", fontSize = 14.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp))
            }
        }
    }
}

// ---- an album at the source

/** What an album's head says of what it holds: "Single · 2026 · 4 songs, 1 in your library". */
fun discoverAlbumFacts(d: DiscoverAlbumPage): String {
    val has = d.songs.count { it.track != null }
    return listOf(releaseFacts(d.album), plural(d.songs.size, "song") + if (has > 0) ", $has in your library" else "").joinToString("  ·  ")
}

/** An album at the source: its songs in the album's order. There is no getting of an album: each song has its own Get. */
@Composable
fun MusicDiscoverAlbumPage(ref: String, bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<DiscoverAlbumPage> = viewModel(key = "music-discover-album:$ref") { ReadViewModel("the album") { app.api.music.discoverAlbum(ref) } }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsItself(vm)
    val (gets, _) = rememberGets()
    MusicDiscoverAlbumBody(state, gets, bottomInset, onBack, { vm.load() })
}

@Composable
internal fun MusicDiscoverAlbumBody(state: Read<DiscoverAlbumPage>, gets: Gets.Now, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}) {
    val hands = LocalDiscover.current
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton() }, banner = !tv.roxy.tv.ui.phone.titleWide()) { d ->
        val al = d.album
        val artist = al.artists.firstOrNull { !it.ref.isNullOrEmpty() }?.ref
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-discover-album"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") {
                PageHead(al.art, al.title, al.credit, facts = discoverAlbumFacts(d), suggested = true, onSecond = if (artist != null && hands != null) ({ hands.go.artist(artist) }) else null)
            }
            if (d.canGet && d.songs.any { it.track == null }) item(key = "note") { Note("Songs are fetched one at a time: each has its own Get.") }
            discoverSongs(d.songs, gets, d.canGet, key = "album", numbers = true)
        }
    }
}

// ---- more like a song

/** The songs like a suggested song that the library lacks. */
@Composable
fun MusicDiscoverLikePage(ref: String, bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<DiscoverSimilar> = viewModel(key = "music-discover-like:$ref") { ReadViewModel("the songs like this one") { app.api.music.discoverSimilar(ref) } }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsItself(vm)
    val (gets, shown) = rememberGets()
    MusicDiscoverLikeBody(state, gets, bottomInset, onBack, { vm.load() }, shown)
}

@Composable
internal fun MusicDiscoverLikeBody(state: Read<DiscoverSimilar>, gets: Gets.Now, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}, shown: (List<DiscoverCard>) -> List<DiscoverCard> = { it }) {
    val look = LocalMusicLook.current
    ReadPage(state, onBack, onRetry, skeleton = { DiscoverSkeleton() }) { d ->
        val items = shown(d.items)
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-discover-like"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") { PageName("More like " + d.song.title, if (items.isEmpty()) null else plural(items.size, "song"), Icons.Outlined.AutoAwesome) }
            discoverSongs(items, gets, d.canGet, key = "like")
            if (items.isEmpty()) item(key = "none") {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp).testTag("discover-none")) {
                    Text("Nothing more like it that you do not have", fontSize = 19.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = look.text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    Text("The music source knows no songs like this one that are not in your library already.", fontSize = 14.sp, lineHeight = 20.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
        }
    }
}
