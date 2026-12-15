package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.PlaylistDetail
import tv.roxy.tv.api.TracksQuery
import tv.roxy.tv.music.PlayedFrom
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.TabHeader

/* The music side's Playlists tab, a playlist's page, and the liked songs. All of it is the profile's own. */

/** What the Playlists tab shows: how many songs the profile likes, and its playlists. */
data class PlaylistsData(val liked: Int, val playlists: List<MusicPlaylist>)

/**
 * The profile's playlists, with its liked songs at the top as the list they are. Playlists
 * are made and filled from a song's own menu, which comes with the player.
 */
@Composable
fun MusicPlaylistsPage(bottomInset: Dp, onOpenPlaylist: (MusicPlaylist) -> Unit, onOpenLiked: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<PlaylistsData> = viewModel(key = "music-playlists") {
        ReadViewModel("your playlists") {
            // How many are liked is the total of a list asked for with no rows to speak of.
            PlaylistsData(liked = app.api.music.tracks(TracksQuery(favorite = true, limit = 1)).total, playlists = app.api.music.playlists())
        }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }
    OnServerBack { vm.load() }
    MusicPlaylistsBody(state, bottomInset, onRetry = { vm.load() }, onOpenPlaylist, onOpenLiked)
}

/** The first row under the liked songs: makes a playlist (its name is asked for). */
@Composable
private fun NewPlaylistCard(onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Row(modifier = Modifier.fillMaxWidth().tile(onClick).cardShape(look).padding(10.dp).testTag("playlist-new"), verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(54.dp).clip(MusicShape.smallCover).background(look.pill), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Add, contentDescription = null, tint = look.accent, modifier = Modifier.size(26.dp))
        }
        Text("New playlist", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = look.text, modifier = Modifier.padding(horizontal = 14.dp))
    }
}

@Composable
internal fun MusicPlaylistsBody(state: Read<PlaylistsData>, bottomInset: Dp, onRetry: () -> Unit = {}, onOpenPlaylist: (MusicPlaylist) -> Unit = {}, onOpenLiked: () -> Unit = {}) {
    val look = LocalMusicLook.current
    val menus = LocalMenus.current
    MusicPage {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            TabHeader("Playlists", cast = false)
            when (state) {
                Read.Loading -> Column(modifier = Modifier.fillMaxSize().padding(horizontal = PhonePad).testTag("music-page-loading"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(6) { Bone(Modifier.fillMaxWidth().height(72.dp), shape = MusicShape.card) }
                }
                is Read.Failed -> Column(modifier = Modifier.fillMaxSize()) {
                    KeptCard(Modifier.padding(horizontal = PhonePad))
                    LoadError(state.message, onRetry = onRetry)
                }
                is Read.Ready -> LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-playlists"), contentPadding = PaddingValues(start = PhonePad, end = PhonePad, bottom = bottomInset + 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item(key = "liked") {
                        ListCard("Liked songs", plural(state.value.liked, "song"), onClick = onOpenLiked, modifier = Modifier.testTag("playlist-liked")) { LikedCover(it) }
                    }
                    if (menus != null) item(key = "new") { NewPlaylistCard { menus.newPlaylist(changed = onRetry) } }
                    item(key = "kept") { KeptCard() }
                    items(state.value.playlists, key = { it.id }) { p ->
                        ListCard(p.name, listOf(plural(p.trackCount, "song"), longDuration(p.durationMs)).joinToString("  ·  "), onClick = { onOpenPlaylist(p) }) { Collage(p.art, p.name, it, shape = MusicShape.smallCover) }
                    }
                    if (state.value.playlists.isEmpty()) item(key = "none") {
                        Text(
                            "No playlists yet. Make one here, or from a song's menu.",
                            fontSize = 14.sp, lineHeight = 20.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 36.dp),
                        )
                    }
                }
            }
        }
    }
}

/** A list (a playlist, the liked songs) as a card: its cover, its name, what it holds. */
@Composable
private fun ListCard(name: String, holds: String, onClick: () -> Unit, modifier: Modifier = Modifier, cover: @Composable (Dp) -> Unit) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.fillMaxWidth().tile(onClick).cardShape(look).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        cover(54.dp)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(name, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(holds, fontSize = 12.sp, lineHeight = 16.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The liked songs' cover: a heart on the look's own colour. */
@Composable
private fun LikedCover(size: Dp, modifier: Modifier = Modifier, shape: androidx.compose.ui.graphics.Shape = MusicShape.smallCover) {
    val look = LocalMusicLook.current
    Box(modifier = modifier.size(size).clip(shape).background(look.pill), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Favorite, contentDescription = null, tint = look.accent, modifier = Modifier.size(size * 0.46f))
    }
}

/** The head of a list's page: its cover, its name, what it holds. */
@Composable
private fun ListHead(name: String, holds: String, cover: @Composable (Dp) -> Unit) {
    val look = LocalMusicLook.current
    val size = (LocalConfiguration.current.screenWidthDp.dp * 0.5f).coerceAtMost(230.dp)
    Column(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, bottom = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        cover(size)
        Text(name, fontSize = 23.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = look.text, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 18.dp))
        Text(holds, fontSize = 13.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
    }
}

/** What a list of songs holds, in words. */
private fun holds(tracks: List<MusicTrack>): String = listOf(plural(tracks.size, "song"), longDuration(tracks.sumOf { it.measuredMs ?: it.durationMs })).joinToString("  ·  ")

// ---- a playlist

/** A playlist: its songs in its own order, each with its place. A song can be in it twice. */
@Composable
fun MusicPlaylistPage(playlistId: String, bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<PlaylistDetail> = viewModel(key = "music-playlist:$playlistId") { ReadViewModel("the playlist") { app.api.music.playlist(playlistId) } }
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }
    OnServerBack { vm.load() }
    MusicPlaylistBody(state, bottomInset, onBack, onRetry = { vm.load() })
}

@Composable
internal fun MusicPlaylistBody(state: Read<PlaylistDetail>, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}) {
    val look = LocalMusicLook.current
    val menus = LocalMenus.current
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton() }, art = (state as? Read.Ready)?.value?.playlist?.art?.firstOrNull()) { d ->
        val from = remember(d.playlist.id) { PlayedFrom.playlist(d.playlist.id) }
        // A song taken out is gone from the page at once, before the server has said so (and back if it says no).
        var takenOut by remember(d) { mutableStateOf(setOf<Long>()) }
        val tracks = remember(d, takenOut) { d.tracks.filter { it.entryId == null || it.entryId !in takenOut } }
        val marked = rememberMarked(tracks, from)
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-playlist"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") { ListHead(d.playlist.name, holds(tracks)) { Collage(d.playlist.art, d.playlist.name, it, shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) } }
            item(key = "play") { PlayButtons(tracks, from) { PageMore(d.playlist.name, null, from, tracks) } }
            // A playlist's own things to do are there with no song in it too.
            if (menus != null) item(key = "own") {
                Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    menus.playlistOwn(d.playlist, changed = onRetry, gone = onBack).forEach { e ->
                        Text(
                            e.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (e.danger) look.accent else look.text,
                            modifier = Modifier.clip(CircleShape).background(look.pill).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = e.onSelect).padding(horizontal = 16.dp, vertical = 9.dp).testTag("playlist-" + e.label.lowercase()),
                        )
                    }
                }
            }
            songs(
                tracks, from, marked,
                extra = { _, t -> t.entryId?.let { id -> menus?.takeOut(d.playlist.id, id, removed = { takenOut = takenOut + id }, back = { takenOut = takenOut - id }, changed = onRetry) }?.let(::listOf) ?: emptyList() },
            ) { i, _ -> (i + 1).toString() }
            if (tracks.isEmpty()) item(key = "none") {
                Text("Nothing in this playlist yet.", fontSize = 14.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp))
            }
        }
    }
}

// ---- the liked songs

/** Every song the profile likes, the last one liked first. */
@Composable
fun MusicLikedPage(bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<List<MusicTrack>> = viewModel(key = "music-liked") { ReadViewModel("your liked songs") { app.api.music.allTracks(TracksQuery(favorite = true, sort = "favorited")) } }
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }
    OnServerBack { vm.load() }
    MusicLikedBody(state, bottomInset, onBack, onRetry = { vm.load() })
}

@Composable
internal fun MusicLikedBody(state: Read<List<MusicTrack>>, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}) {
    val look = LocalMusicLook.current
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton() }) { tracks ->
        val marked = rememberMarked(tracks, null)
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-liked"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") { ListHead("Liked songs", holds(tracks)) { LikedCover(it, shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) } }
            item(key = "play") { PlayButtons(tracks, null) }
            songs(tracks, null, marked)
            if (tracks.isEmpty()) item(key = "none") {
                Text("Songs you give a heart show up here.", fontSize = 14.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp))
            }
        }
    }
}
