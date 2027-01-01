package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.Brush
import tv.roxy.tv.ui.components.ReadsWhenShown
import tv.roxy.tv.ui.components.RoxyImage
import androidx.compose.foundation.border
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.outlined.DownloadForOffline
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
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.PhonePad

/* The music side's Playlists tab, a playlist's page, and the liked songs. All of it is the profile's own. */

/** What the Playlists tab shows: how many songs the profile likes, and its playlists. */
data class PlaylistsData(val liked: Int, val playlists: List<MusicPlaylist>, /** How many songs the profile has listened to. */ val played: Int = 0)

/**
 * The profile's playlists, with its liked songs at the top as the list they are. Playlists
 * are made and filled from a song's own menu, which comes with the player.
 */
@Composable
fun MusicPlaylistsPage(bottomInset: Dp, onOpenPlaylist: (MusicPlaylist) -> Unit, onOpenLiked: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<PlaylistsData> = viewModel(key = "music-playlists") {
        ReadViewModel("your playlists", remembered = lastRead(app).playlists) {
            // How many are liked is the total of a list asked for with no rows to speak of.
            PlaylistsData(
                liked = app.api.music.tracks(TracksQuery(favorite = true, limit = 1)).total, playlists = app.api.music.playlists(),
                played = runCatching { app.api.music.tracks(TracksQuery(played = true, limit = 1)).total }.getOrDefault(0),
            ).also { lastRead(app).playlists = it }
        }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }
    OnServerBack { vm.load() }
    // The server away: the playlists kept on the phone, and the liked songs that are here (OM-2).
    val away = rememberMusicAway()
    val kept = rememberKeptLibrary()
    val here = remember(away, kept) { if (away && !kept.isEmpty) PlaylistsData(liked = kept.liked().size, playlists = kept.playlists) else null }
    MusicPlaylistsBody(here?.let { Read.Ready(it) } ?: state, bottomInset, onRetry = { vm.load() }, onOpenPlaylist, onOpenLiked, readList = { app.api.music.playlist(it.id).tracks }, onPhone = here != null)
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
internal fun MusicPlaylistsBody(
    state: Read<PlaylistsData>, bottomInset: Dp, onRetry: () -> Unit = {}, onOpenPlaylist: (MusicPlaylist) -> Unit = {}, onOpenLiked: () -> Unit = {},
    /** A playlist's songs, read for keeping several at once (KeepHands.choosePlaylists); null: no way to keep them from here. */
    readList: (suspend (MusicPlaylist) -> List<MusicTrack>)? = null,
    /** The playlists kept on the phone, the server away: a line says so, and nothing that needs the server is offered. */
    onPhone: Boolean = false,
) {
    val look = LocalMusicLook.current
    val menus = LocalMenus.current
    MusicPage {
        Column(modifier = Modifier.fillMaxSize()) {
            MusicTopBar("Playlists")
            androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
            when (state) {
                Read.Loading -> if (rememberMusicAway()) MusicAwayPage(onRetry) else Column(modifier = Modifier.fillMaxSize().padding(horizontal = PhonePad).testTag("music-page-loading"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val across = songsAcross()
                    repeat(6) { Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) { repeat(across) { Bone(Modifier.weight(1f).height(72.dp), shape = MusicShape.card) } } }
                }
                is Read.Failed -> MusicLoadError(state.message, onRetry = onRetry)
                is Read.Ready -> { val across = songsAcross(); LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-playlists"), contentPadding = PaddingValues(start = PhonePad, end = PhonePad, bottom = bottomInset + 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // As the reference's tab begins: a bar that says how many lists there are, with the way to a new one at
                    // its end; then the lists that are always there, two across, each with a picture in a colour of its
                    // own and how many songs it holds at its end.
                    if (onPhone) item(key = "away") { AwayNote(inset = 0.dp) }
                    item(key = "block") {
                        val go = LocalMusicGoTo.current
                        val openKept = LocalOpenKept.current
                        val kept = LocalKeptIds.current.size
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Row(modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(look.accent.copy(alpha = 0.08f)).padding(horizontal = 8.dp, vertical = 7.dp).testTag("playlists-count"), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(MusicIcons.Playlists, contentDescription = null, tint = look.mid, modifier = Modifier.size(16.dp))
                                    Text(if (tv.roxy.tv.ui.phone.tight()) "${state.value.playlists.size}" else plural(state.value.playlists.size, "playlist"), fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.mid, modifier = Modifier.padding(start = 5.dp))
                                }
                                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                                // Keeping several playlists on the phone at once: a list of them to tick, with "every playlist" at its head.
                                val keep = menus?.keep?.takeIf { !onPhone }
                                if (keep != null && readList != null && state.value.playlists.isNotEmpty()) Row(
                                    modifier = Modifier.padding(end = 8.dp).height(34.dp).clip(MusicShape.button).background(look.tint).border(0.5.dp, look.line, MusicShape.button)
                                        .tile { keep.choosePlaylists(state.value.playlists, readList) }.padding(start = 10.dp, end = 14.dp).testTag("playlists-keep"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(androidx.compose.material.icons.Icons.Outlined.DownloadForOffline, contentDescription = null, tint = look.mid, modifier = Modifier.size(18.dp))
                                    Text("Keep", fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.mid, modifier = Modifier.padding(start = 6.dp))
                                }
                                if (menus != null && !onPhone) Row(
                                    modifier = Modifier.height(34.dp).clip(MusicShape.button).background(look.tint).border(0.5.dp, look.line, MusicShape.button).tile { menus.newPlaylist(changed = onRetry) }
                                        .padding(start = 12.dp, end = 16.dp).testTag("playlist-new"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Filled.Add, contentDescription = null, tint = look.mid, modifier = Modifier.size(18.dp))
                                    Text("Add", fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.mid, modifier = Modifier.padding(start = 6.dp))
                                }
                            }
                            // (History and Most played are the server's: not while it is away.)
                            if (!onPhone) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BlockCard("History", null, Icons.Outlined.History, androidx.compose.ui.graphics.Color(0xFF9BA1A6), Modifier.weight(1f).testTag("playlist-history")) { go?.invoke(MusicPlace.History) }
                                BlockCard("Most played", null, Icons.AutoMirrored.Outlined.TrendingUp, androidx.compose.ui.graphics.Color(0xFF46A758), Modifier.weight(1f).testTag("playlist-most"), count = state.value.played) { go?.invoke(MusicPlace.MostPlayed) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BlockCard("Liked songs", null, Icons.Filled.Favorite, androidx.compose.ui.graphics.Color(0xFFE5484D), Modifier.weight(1f).testTag("playlist-liked"), count = state.value.liked, onClick = onOpenLiked)
                                BlockCard("On this phone", null, Icons.Filled.DownloadDone, androidx.compose.ui.graphics.Color(0xFF3E9BE9), Modifier.weight(1f).testTag("playlist-kept"), count = kept) { openKept?.invoke() }
                            }
                        }
                    }
                    lines(state.value.playlists.size, across, 18.dp, key = { state.value.playlists[it].id }, contentType = "playlist") { i, row ->
                        val p = state.value.playlists[i]
                        ListCard(p.name, listOf(plural(p.trackCount, "song"), longDuration(p.durationMs)).joinToString("  ·  "), onClick = { onOpenPlaylist(p) }, modifier = row, keep = {
                            ListKeepButton(GroupRef(tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_PLAYLIST, p.id), p.name, p.art), p.trackCount, read = readList?.takeIf { !onPhone }?.let { r -> { r(p) } }, modifier = Modifier.offset(x = 11.dp))
                        }) { Collage(p.art, p.name, it, shape = MusicShape.smallCover) }
                    }
                    if (state.value.playlists.isEmpty()) item(key = "none") {
                        Text(
                            if (onPhone) "No playlist is kept on this phone. A playlist's page has Keep: a kept playlist is here with the server away too." else "No playlists yet. Make one here, or from a song's menu.",
                            fontSize = 14.sp, lineHeight = 20.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 36.dp),
                        )
                    }
                } }
            }
        }
    }
}

/**
 * One of the small cards at the head of the Playlists tab: a picture in a colour of its
 * own (a heart is red wherever it stands, whatever the cover), a name and a line under it.
 */
@Composable
internal fun BlockCard(
    name: String, holds: String?, icon: androidx.compose.ui.graphics.vector.ImageVector, tint: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier,
    /** How many it holds, said at the card's end as the reference's cards say it. */
    count: Int? = null,
    onClick: () -> Unit,
) {
    val look = LocalMusicLook.current
    val tight = tv.roxy.tv.ui.phone.tight()
    Row(modifier = modifier.tile(onClick).clip(MusicShape.card).background(look.card).padding(horizontal = if (tight) 8.dp else 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = tint.copy(alpha = 0.86f), modifier = Modifier.size(if (tight) 20.dp else 24.dp))
        Column(modifier = Modifier.weight(1f).padding(start = if (tight) 6.dp else 10.dp)) {
            Text(name, autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MusicType.medium, stepSize = 0.5.sp), lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.oneLine(17.sp))
            if (holds != null) Text(holds, fontSize = MusicType.small, lineHeight = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.oneLine(15.sp))
        }
        if (count != null) Text("%,d".format(count), fontSize = if (tight) MusicType.small else MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.Bold, color = look.soft, maxLines = 1, modifier = Modifier.padding(start = 4.dp).testTag("block-count"))
    }
}

/** A list (a playlist) as a row: its cover, its name, what it holds. */
@Composable
private fun ListCard(name: String, holds: String, onClick: () -> Unit, modifier: Modifier = Modifier, /** At its end: how it stands on the phone, and the way to keep it (ListKeepButton). */ keep: @Composable () -> Unit = {}, cover: @Composable (Dp) -> Unit) {
    val look = LocalMusicLook.current
    // The reference's playlist row: no card behind it; the collage of its covers in a rounded frame with a soft shadow, the name and what it holds beside it.
    Row(modifier = modifier.fillMaxWidth().tile(onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.shadow(5.dp, RoundedCornerShape(18.dp), clip = false).clip(RoundedCornerShape(18.dp)).background(look.cardHigh).padding(3.dp)) { cover(68.dp) }
        Column(modifier = Modifier.weight(1f).padding(start = 14.dp, end = 4.dp)) {
            Text(name, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(holds, fontSize = MusicType.small, lineHeight = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        keep()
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
private fun ListHead(name: String, holds: String, arts: List<String> = emptyList(), /** How it stands on the phone, when it is kept there whole (keptLine). */ kept: String? = null, /** The page's buttons, where the head has them (WideHead). */ buttons: (@Composable () -> Unit)? = null, cover: @Composable (Dp) -> Unit) {
    val look = LocalMusicLook.current
    if (tv.roxy.tv.ui.phone.titleWide()) {
        WideHead(name, null, holds, kept, buttons = buttons) { size -> Box(modifier = Modifier.shadow(6.dp, RoundedCornerShape(18.dp), clip = false).clip(RoundedCornerShape(18.dp)).background(look.cardHigh).padding(3.dp)) { cover(size - 6.dp) } }
        return
    }
    val screen = LocalConfiguration.current
    val wide = screen.screenWidthDp.dp
    // The reference's head for a playlist: a strip of its covers across the page, fading into it; over the strip's foot the
    // collage in its frame, and the name and what it holds beside it. A list with too few covers for a strip has the frame and the name alone.
    val strip = if (arts.size >= 4) (wide * 0.34f).coerceIn(96.dp, maxOf(96.dp, screen.screenHeightDp.dp * 0.25f)) else 0.dp
    val square = (wide * 0.34f).coerceIn(96.dp, 200.dp)
    Box(modifier = Modifier.fillMaxWidth().height(if (strip > 0.dp) strip + square * 0.55f else square + 8.dp).testTag("list-head")) {
        if (strip > 0.dp) {
            val app = RoxyApp.get(LocalContext.current)
            Row(modifier = Modifier.fillMaxWidth().height(strip)) {
                arts.take(5).forEach { a -> RoxyImage(artAddress(a, 320), name, modifier = Modifier.weight(1f).fillMaxHeight(), placeholderTextSize = 0) }
            }
            Box(modifier = Modifier.fillMaxWidth().height(strip).background(Brush.verticalGradient(0.2f to androidx.compose.ui.graphics.Color.Transparent, 1f to look.page)))
        }
        Row(modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 18.dp, end = 18.dp), verticalAlignment = Alignment.Bottom) {
            Box(modifier = Modifier.shadow(6.dp, RoundedCornerShape(18.dp), clip = false).clip(RoundedCornerShape(18.dp)).background(look.cardHigh).padding(3.dp)) { cover(square - 6.dp) }
            Column(modifier = Modifier.weight(1f).padding(start = 14.dp, bottom = 10.dp)) {
                Text(name, fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(holds, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.soft, modifier = Modifier.padding(top = 3.dp))
                if (kept != null) Text(kept, fontSize = MusicType.small, fontWeight = FontWeight.SemiBold, color = look.accent, maxLines = 1, modifier = Modifier.padding(top = 2.dp).testTag("page-kept"))
            }
        }
    }
    androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
}

/** What a list of songs holds, in words. */
private fun holds(tracks: List<MusicTrack>): String = listOf(plural(tracks.size, "song"), longDuration(tracks.sumOf { it.measuredMs ?: it.durationMs })).joinToString("  ·  ")

// ---- a playlist

/** A playlist: its songs in its own order, each with its place. A song can be in it twice. */
@Composable
fun MusicPlaylistPage(playlistId: String, bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: ReadViewModel<PlaylistDetail> = viewModel(key = "music-playlist:$playlistId") {
        ReadViewModel("the playlist") {
            // Kept on the phone whole: it follows what it is now (songs added elsewhere are fetched, those taken out let go).
            val key = tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_PLAYLIST, playlistId)
            val ticket = app.keptGroups.asking(key)
            app.api.music.playlist(playlistId).also { app.keptGroups.seen(key, tv.roxy.tv.music.GroupRead(it.playlist.name, it.playlist.art, it.tracks), ticket) }
        }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsWhenShown { vm.load() }
    OnServerBack { vm.load() }
    // On the phone whole, or the server away: the playlist's songs that are on the phone, in its order (OM-2; see shown).
    val away = rememberMusicAway()
    val kept = rememberKeptLibrary()
    val page = remember(state, away, kept, playlistId) { shown(state, away, { kept.whole(tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_PLAYLIST, playlistId)) }) { kept.playlist(playlistId) } }
    MusicPlaylistBody(page.state, bottomInset, onBack, onRetry = { vm.load() }, onPhone = page.onPhone)
}

/** [onPhone]: the playlist as far as it is kept on the phone, the server away (a line says so; it is not changed from here). */
@Composable
internal fun MusicPlaylistBody(state: Read<PlaylistDetail>, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}, onPhone: Boolean = false) {
    val look = LocalMusicLook.current
    val menus = LocalMenus.current
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton() }, art = (state as? Read.Ready)?.value?.playlist?.art?.firstOrNull()) { d ->
        val from = remember(d.playlist.id) { PlayedFrom.playlist(d.playlist.id) }
        // A song taken out is gone from the page at once, before the server has said so (and back if it says no).
        var takenOut by remember(d) { mutableStateOf(setOf<Long>()) }
        val tracks = remember(d, takenOut) { d.tracks.filter { it.entryId == null || it.entryId !in takenOut } }
        val marked = rememberMarked(tracks, from)
        val across = songsAcross()
        val keep = remember(d.playlist.id, d.playlist.name, d.playlist.art) { GroupRef(tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_PLAYLIST, d.playlist.id), d.playlist.name, d.playlist.art) }
        val kept = rememberKept(keep.key)
        // A playlist's own things to do (Rename, Delete) are at the end of its page's menu, not a row of their own (the owner,
        // 2026-12-20: "rename and delete should be in the three dots"). A playlist with no song has no Play row: its menu
        // stands alone where the row's would be, with those two in it.
        val own = if (onPhone) emptyList() else menus?.playlistOwn(d.playlist, changed = onRetry, gone = onBack).orEmpty()
        val wide = tv.roxy.tv.ui.phone.titleWide()
        val buttons = @Composable {
            if (tracks.isNotEmpty()) PlayButtons(tracks, from, keep = keep.takeIf { !onPhone }, inHead = wide) { PageMore(d.playlist.name, null, from, tracks, extra = own) }
            else if (menus != null && !onPhone) Row(modifier = if (wide) Modifier else Modifier.fillMaxWidth().padding(start = PhonePad, end = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.End) {
                MoreButton("More for " + d.playlist.name, size = 46.dp, tag = "page-more") { menus.sheet.show(SheetAsk(d.playlist.name, null, own)) }
            }
        }
        LazyColumn(state = rememberSongList(across), modifier = Modifier.fillMaxSize().testTag("music-playlist"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") { ListHead(d.playlist.name, holds(tracks), arts = tracks.mapNotNull { it.art }.distinct(), kept = kept?.let { (on, p) -> keptLine(on, p) }, buttons = buttons) { Collage(d.playlist.art, d.playlist.name, it, shape = androidx.compose.foundation.shape.RoundedCornerShape(15.dp)) } }
            if (onPhone) item(key = "away") { AwayNote(Modifier.padding(bottom = 6.dp)) }
            if (!wide) item(key = "play") { buttons() }
            songs(
                across, tracks, from, marked,
                extra = { _, t -> t.entryId?.takeIf { !onPhone }?.let { id -> menus?.takeOut(d.playlist.id, id, removed = { takenOut = takenOut + id }, back = { takenOut = takenOut - id }, changed = onRetry) }?.let(::listOf) ?: emptyList() },
                lead = { i, _ -> (i + 1).toString() },
            )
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
    val vm: ReadViewModel<List<MusicTrack>> = viewModel(key = "music-liked") {
        ReadViewModel("your liked songs") {
            // Kept on the phone whole: they follow the hearts given and taken elsewhere.
            val key = app.keptGroups.likedKey()
            val ticket = app.keptGroups.asking(key)
            app.api.music.allTracks(TracksQuery(favorite = true, sort = "favorited")).also { app.keptGroups.seen(key, tv.roxy.tv.music.GroupRead("Liked songs", emptyList(), it), ticket) }
        }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    ReadsWhenShown { vm.load() }
    OnServerBack { vm.load() }
    // On the phone whole, or the server away: the liked songs that are on the phone (OM-2; see shown).
    val away = rememberMusicAway()
    val kept = rememberKeptLibrary()
    val page = remember(state, away, kept) { shown(state, away, { kept.whole(app.keptGroups.likedKey()) }) { kept.liked().takeIf { it.isNotEmpty() } } }
    MusicLikedBody(page.state, bottomInset, onBack, onRetry = { vm.load() }, onPhone = page.onPhone)
}

@Composable
internal fun MusicLikedBody(state: Read<List<MusicTrack>>, bottomInset: Dp, onBack: () -> Unit = {}, onRetry: () -> Unit = {}, onPhone: Boolean = false) {
    val look = LocalMusicLook.current
    // The liked songs are the profile's own: kept whole, they are its, and follow its hearts.
    val likedKey = LocalMenus.current?.keep?.groups?.likedKey()
    ReadPage(state, onBack, onRetry, skeleton = { PageSkeleton() }) { tracks ->
        val marked = rememberMarked(tracks, null)
        val across = songsAcross()
        val keep = remember(likedKey) { likedKey?.let { GroupRef(it, "Liked songs") } }
        val kept = keep?.let { rememberKept(it.key) }
        val wide = tv.roxy.tv.ui.phone.titleWide()
        val buttons = @Composable { PlayButtons(tracks, null, keep = keep.takeIf { !onPhone }, inHead = wide) }
        LazyColumn(state = rememberSongList(across), modifier = Modifier.fillMaxSize().testTag("music-liked"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
            item(key = "head") { ListHead("Liked songs", holds(tracks), arts = tracks.mapNotNull { it.art }.distinct(), kept = kept?.let { (on, p) -> keptLine(on, p) }, buttons = buttons) { LikedCover(it, shape = androidx.compose.foundation.shape.RoundedCornerShape(15.dp)) } }
            if (onPhone) item(key = "away") { AwayNote(Modifier.padding(bottom = 6.dp)) }
            if (!wide) item(key = "play") { buttons() }
            songs(across, tracks, null, marked)
            if (tracks.isEmpty()) item(key = "none") {
                Text("Songs you give a heart show up here.", fontSize = 14.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(32.dp))
            }
        }
    }
}
