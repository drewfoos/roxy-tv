package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.LibraryAddCheck
import androidx.compose.material.icons.outlined.PhonelinkErase
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.data.downloads.formatBytes
import tv.roxy.tv.music.GROUP_ALBUM
import tv.roxy.tv.music.GROUP_LIKED
import tv.roxy.tv.music.GROUP_PLAYLIST
import tv.roxy.tv.music.GroupProgress
import tv.roxy.tv.music.KeptGroup
import tv.roxy.tv.music.KeptGroups
import tv.roxy.tv.music.KeptIndex
import tv.roxy.tv.music.groupKey
import tv.roxy.tv.music.groupKind
import tv.roxy.tv.music.newTo
import tv.roxy.tv.music.progressOf
import tv.roxy.tv.ui.phone.PhonePad

/*
 * Keeping a whole album, playlist or the liked songs on the phone, as the pages offer it
 * (music/KeptGroups.kt is what it does): a button in a page's row of small buttons that
 * says how it stands, a question before a big batch with how many songs and how much room,
 * a question before letting go, the Playlists tab's way to keep several at once, and the
 * groups on the page of what is on the phone.
 */

/** What is kept as one: its key (KeptGroups), its name and picture(s) as the page of what is on the phone shows them. */
data class GroupRef(val key: String, val title: String, val art: List<String> = emptyList())

/** A batch bigger than this many songs new to the phone is asked about first. */
const val BIG_BATCH_SONGS = 25

/** ... or bigger than this (a 24-bit album is most of a gigabyte). */
const val BIG_BATCH_BYTES = 300L * 1024 * 1024

/** Whether keeping [songs] songs of [bytes] new to the phone is asked about first. */
fun bigBatch(songs: Int, bytes: Long): Boolean = songs > BIG_BATCH_SONGS || bytes > BIG_BATCH_BYTES

/** "40 songs, about 380 MB": what a batch brings to the phone. */
fun batchSays(songs: Int, bytes: Long): String = plural(songs, "song") + if (bytes > 0) ", about " + formatBytes(bytes) else ""

/** How a group stands, as one line of a page's head; null when it is not kept. */
fun keptLine(kept: Boolean, p: GroupProgress): String? = when {
    !kept -> null
    p.songs == 0 || p.whole -> "On this phone"
    p.moving -> "Keeping ${p.here} of ${p.songs} on this phone"
    else -> "${p.here} of ${p.songs} on this phone"
}

/** How a group stands, said in full (what a button says to a screen reader, a row of the page of what is on the phone). */
fun progressSays(p: GroupProgress): String = when {
    p.songs == 0 -> "No songs yet"
    p.whole -> plural(p.songs, "song") + "  ·  " + formatBytes(p.hereBytes)
    p.hereBytes <= 0 -> "${p.here} of ${plural(p.songs, "song")}  ·  ${formatBytes(p.bytes)}"
    else -> "${p.here} of ${plural(p.songs, "song")}  ·  ${formatBytes(p.hereBytes)} of ${formatBytes(p.bytes)}"
}

/**
 * What the pages' keep buttons, the menus and the Playlists tab ask of the kept groups:
 * keeping one (asked about first when it is big), letting one go (asked about first,
 * always), keeping several playlists. Made by the menus ([MusicMenus.keep]).
 */
class KeepHands(val groups: KeptGroups, private val sheet: SheetHost, private val toast: ToastHost, private val scope: CoroutineScope) {
    /** The page's keep button: not kept, it keeps [tracks] (a big batch asked about first); kept or on its way, it asks before letting go. */
    fun press(ref: GroupRef, tracks: List<MusicTrack>) {
        if (groups.isKept(ref.key)) askToLetGo(ref) else keep(ref, tracks)
    }

    /** Keeps [ref] with its songs [tracks], asking first when they are a big batch. [after]: once it was answered (the list it was chosen from shows again). */
    fun keep(ref: GroupRef, tracks: List<MusicTrack>, after: () -> Unit = {}) {
        val (songs, bytes) = groups.songs.index.value.newTo(tracks)
        // A tile's menu has no picture of it: its songs' (an album's cover; a playlist's first four, as its collage).
        val art = ref.art.ifEmpty { tracks.mapNotNull { it.art }.distinct().take(if (groupKind(ref.key) == GROUP_ALBUM) 1 else 4) }
        val go = {
            groups.keep(ref.key, ref.title, art, tracks)
            // When they will come, if not now (error audit 2026-12-20, PM-5: "Keeping 6 songs" while they only waited for Wi-Fi).
            toast.show(if (songs == 0) "Kept on the phone" else keepingWords(batchSays(songs, bytes), groups.songs.waitsNow()))
            after()
        }
        if (!bigBatch(songs, bytes)) return go()
        sheet.show(
            SheetAsk(
                "Keep " + ref.title + " on the phone?", null, art = art.firstOrNull(),
                note = batchSays(songs, bytes) + " to fetch. Songs added to it later are fetched too.",
                entries = listOf(SheetEntry("Keep them", icon = Icons.Outlined.DownloadForOffline) { go() }, SheetEntry("Not now", icon = Icons.Outlined.Close) { after() }),
            ),
        )
    }

    /** The groups whose songs are being read to keep them: a row says so, and pressing it again does not ask twice. */
    private val reading = mutableStateMapOf<String, Unit>()

    fun isReading(key: String): Boolean = key in reading

    /** Keeps [ref], its songs read first ([tracks]: a tile's menu, a row of the Playlists tab have not got them). A read that fails is said, and nothing is kept. */
    fun keep(ref: GroupRef, tracks: suspend () -> List<MusicTrack>, after: () -> Unit = {}) {
        if (isReading(ref.key)) return
        reading[ref.key] = Unit
        scope.launch {
            val t = try {
                tracks()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast.show("That could not be read from the server")
                return@launch
            } finally {
                reading.remove(ref.key)
            }
            keep(ref, t, after)
        }
    }

    /** Asks before [ref]'s songs go from the phone (those kept otherwise stay), saying how far it is. */
    fun askToLetGo(ref: GroupRef, after: () -> Unit = {}) {
        val p = groups.songs.index.value.progressOf(ref.key)
        val note = when {
            p.songs == 0 -> "Nothing of it is on the phone yet."
            p.moving -> "${p.here} of ${plural(p.songs, "song")} are here and the rest are on their way. They go from the phone, unless kept otherwise."
            else -> "Its ${plural(p.songs, "song")} (${formatBytes(p.hereBytes)}) go from the phone, unless kept otherwise."
        }
        sheet.show(
            SheetAsk(
                "Remove " + ref.title + " from the phone?", null, art = ref.art.firstOrNull(), note = note,
                // "Keep it" lies where "Remove" lay: a second press of the same finger keeps (as a playlist's Delete).
                entries = listOf(
                    SheetEntry("Remove from the phone", icon = Icons.Outlined.PhonelinkErase, danger = true, second = true) { groups.letGo(ref.key); toast.show("Removed from the phone"); after() },
                    SheetEntry("Keep it") { after() },
                ),
            ),
        )
    }

    /**
     * The Playlists tab's way to keep several at once: every playlist with a box that says
     * whether it is kept (a press keeps it, or asks before letting it go, and the list is
     * shown again), and "Keep every playlist" at its head. [read]: a playlist's songs.
     */
    fun choosePlaylists(lists: List<MusicPlaylist>, read: suspend (MusicPlaylist) -> List<MusicTrack>) {
        val index = groups.songs.index.value
        val notKept = lists.filter { !groups.isKept(groupKey(GROUP_PLAYLIST, it.id), index) }
        val again = { choosePlaylists(lists, read) }
        sheet.show(
            SheetAsk(
                "Keep playlists on the phone", "They follow their changes",
                entries = listOf(
                    // Every playlist, those made later too; once on, the same place says so and a press turns it off (what is kept stays).
                    if (groups.takesEveryPlaylist()) SheetEntry("New playlists are kept too", icon = Icons.Filled.CheckBox) {
                        groups.keepEveryPlaylist(false)
                        toast.show("New playlists are no longer kept by themselves")
                        again()
                    } else SheetEntry("Keep every playlist", icon = Icons.Outlined.LibraryAddCheck, detail = if (notKept.isEmpty()) "New ones too" else plural(notKept.size, "playlist") + ", and new ones") {
                        if (notKept.isEmpty()) { groups.keepEveryPlaylist(true); toast.show("New playlists will be kept too"); again() } else keepAll(notKept, read)
                    },
                ) + lists.map { list ->
                    val key = groupKey(GROUP_PLAYLIST, list.id)
                    val on = groups.isKept(key, index)
                    val p = index.progressOf(key)
                    SheetEntry(
                        list.name, icon = if (on) Icons.Filled.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                        detail = if (on && p.moving) "${p.here} of ${p.songs}" else plural(list.trackCount, "song"),
                    ) {
                        val ref = GroupRef(key, list.name, list.art)
                        if (on) askToLetGo(ref, after = again) else keep(ref, tracks = { read(list) }, after = again)
                    }
                },
            ),
        )
    }

    /** Keeps every one of [lists]: their songs read first (said while it lasts), then asked about with how many and how much. */
    fun keepAll(lists: List<MusicPlaylist>, read: suspend (MusicPlaylist) -> List<MusicTrack>) {
        scope.launch {
            toast.hold("Reading " + plural(lists.size, "playlist") + "…")
            val got = ArrayList<Pair<MusicPlaylist, List<MusicTrack>>>()
            try {
                for (l in lists) got += l to read(l)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast.letGo()
                toast.show("The playlists could not be read from the server")
                return@launch
            }
            toast.letGo()
            val (songs, bytes) = groups.songs.index.value.newTo(got.flatMap { it.second })
            val go = {
                for ((l, t) in got) groups.keep(groupKey(GROUP_PLAYLIST, l.id), l.name, l.art, t)
                groups.keepEveryPlaylist(true)
                toast.show(keepingWords(plural(got.size, "playlist"), groups.songs.waitsNow()))
            }
            sheet.show(
                SheetAsk(
                    "Keep " + plural(got.size, "playlist") + " on the phone?", null,
                    note = batchSays(songs, bytes) + " to fetch. Songs added to them later are fetched too, and playlists made later.",
                    entries = listOf(SheetEntry("Keep them all", icon = Icons.Outlined.DownloadForOffline) { go() }, SheetEntry("Not now", icon = Icons.Outlined.Close) {}),
                ),
            )
        }
    }
}

/** How a group stands for a page: whether it is kept, and how far. Null where nothing can be kept (no store: a page drawn on its own). */
@Composable
fun rememberKept(key: String): Pair<Boolean, GroupProgress>? {
    val hands = LocalMenus.current?.keep ?: return null
    val index by hands.groups.songs.index.collectAsStateWithLifecycle()
    val records by hands.groups.records.collectAsStateWithLifecycle()
    return remember(index, records, key) { hands.groups.isKept(key, index, records) to index.progressOf(key) }
}

/** A ring that fills as [done] of a whole goes (0..1). */
@Composable
fun KeepRing(done: Float, size: Dp, color: Color, modifier: Modifier = Modifier, stroke: Dp = 2.5.dp) {
    Canvas(modifier = modifier.size(size)) {
        val w = stroke.toPx()
        val inset = w / 2
        val box = Size(this.size.width - w, this.size.height - w)
        drawArc(color.copy(alpha = 0.22f), 0f, 360f, useCenter = false, topLeft = Offset(inset, inset), size = box, style = Stroke(w))
        // At least a sliver: a ring that has begun shows that it has.
        drawArc(color, -90f, 360f * done.coerceIn(0.03f, 1f), useCenter = false, topLeft = Offset(inset, inset), size = box, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/**
 * A page's keep button, in its row of small buttons: not kept (an arrow in a ring's
 * outline), keeping (a ring that fills: here of all), or kept (the check mark every
 * download wears, a song's row and a film's card alike). A press keeps, or asks before
 * letting go. Nothing where nothing can be kept.
 */
@Composable
fun KeepButton(ref: GroupRef, tracks: List<MusicTrack>) {
    val hands = LocalMenus.current?.keep ?: return
    val (kept, p) = rememberKept(ref.key) ?: return
    val look = LocalMusicLook.current
    // Kept but not all here (on its way, or songs of it could not be kept): the ring, filled as far as it is.
    val keeping = kept && !p.whole
    val says = when {
        kept && p.moving -> "Keeping on the phone: ${p.here} of ${p.songs}"
        keeping -> "On this phone: ${p.here} of ${p.songs}"
        kept -> "On this phone"
        else -> "Keep on the phone"
    }
    Box(modifier = Modifier.size(48.dp).tile { hands.press(ref, tracks) }.semantics { contentDescription = says }.testTag("page-keep"), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier.width(48.dp).height(36.dp).clip(MusicShape.button).background(if (kept && !keeping) look.pill else look.tint).border(0.5.dp, look.line, MusicShape.button),
            contentAlignment = Alignment.Center,
        ) {
            when {
                keeping -> Box(contentAlignment = Alignment.Center, modifier = Modifier.testTag("keep-ring")) {
                    KeepRing(if (p.songs == 0) 0f else p.here / p.songs.toFloat(), 24.dp, look.accent)
                    Icon(Icons.Filled.ArrowDownward, contentDescription = null, tint = look.accent, modifier = Modifier.size(12.dp))
                }
                kept -> Icon(Icons.Filled.DownloadDone, contentDescription = null, tint = look.accent, modifier = Modifier.size(22.dp).testTag("keep-done"))
                else -> Icon(Icons.Outlined.DownloadForOffline, contentDescription = null, tint = look.accent, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/**
 * A playlist's keep button at the end of its row on the Playlists tab, so that a list is
 * kept and let go without opening it (the owner, 2026-12-27): the download's arrow while
 * it is not on the phone, a circle that turns while its songs are read, a ring while they
 * come, the check mark every download wears when they are here. A press keeps it (a big
 * batch is asked about first), or asks before letting it go: what the button on its page
 * does. [read]: its songs; null with the server away, when only what is kept has a button.
 */
@Composable
fun ListKeepButton(ref: GroupRef, songs: Int, read: (suspend () -> List<MusicTrack>)?, modifier: Modifier = Modifier) {
    val hands = LocalMenus.current?.keep ?: return
    val (kept, p) = rememberKept(ref.key) ?: return
    // Nothing to keep in an empty list; and none to be had with the server away.
    if (!kept && (read == null || songs == 0)) return
    val look = LocalMusicLook.current
    val reading = !kept && hands.isReading(ref.key)
    val says = when {
        reading -> "Reading ${ref.title}"
        !kept -> "Keep ${ref.title} on the phone"
        p.whole -> "${ref.title} is on this phone"
        p.moving -> "Keeping ${ref.title} on the phone: ${p.here} of ${p.songs}"
        else -> "${ref.title} is on this phone: ${p.here} of ${p.songs}"
    }
    Box(
        modifier = modifier.size(48.dp).tile { if (kept) hands.askToLetGo(ref) else if (read != null) hands.keep(ref, read) }.semantics { contentDescription = says }.testTag("list-keep"),
        contentAlignment = Alignment.Center,
    ) {
        when {
            reading -> tv.roxy.tv.ui.components.LoadingCircle(20.dp, color = look.accent, tag = "list-reading")
            !kept -> Icon(Icons.Outlined.DownloadForOffline, contentDescription = null, tint = look.mid, modifier = Modifier.size(22.dp).testTag("list-not-kept"))
            p.whole -> Icon(Icons.Filled.DownloadDone, contentDescription = null, tint = look.accent, modifier = Modifier.size(22.dp).testTag("list-kept"))
            else -> KeepRing(if (p.songs == 0) 0f else p.here / p.songs.toFloat(), 20.dp, look.accent, Modifier.testTag("list-keeping"), stroke = 2.dp)
        }
    }
}

/**
 * The groups on the page of what is on the phone: each with its picture, its name and how
 * it stands (here of all, and how big), a press to its page and a way to let it go whole.
 */
internal fun LazyListScope.keptGroups(across: Int, groups: List<KeptGroup>, index: KeptIndex, onOpen: (KeptGroup) -> Unit, onLetGo: (KeptGroup) -> Unit) {
    if (groups.isEmpty()) return
    item(key = "groups-head") { RowHead("Albums and playlists", MusicIcons.Playlists, count = groups.size) }
    lines(groups.size, across, 0.dp, key = { "group:" + groups[it].key }, contentType = "group") { i, row ->
        val g = groups[i]
        KeptGroupRow(g, index.progressOf(g.key), row, onOpen = { onOpen(g) }, onLetGo = { onLetGo(g) })
    }
    item(key = "groups-foot") { androidx.compose.foundation.layout.Spacer(Modifier.height(14.dp)) }
}

@Composable
private fun KeptGroupRow(g: KeptGroup, p: GroupProgress, modifier: Modifier, onOpen: () -> Unit, onLetGo: () -> Unit) {
    val look = LocalMusicLook.current
    Row(modifier = modifier.fillMaxWidth().tile(onOpen).padding(start = PhonePad, end = 4.dp, top = 6.dp, bottom = 6.dp).testTag("kept-group"), verticalAlignment = Alignment.CenterVertically) {
        if (groupKind(g.key) == GROUP_LIKED) {
            Box(modifier = Modifier.size(52.dp).clip(MusicShape.smallCover).background(look.pill), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Favorite, contentDescription = null, tint = look.accent, modifier = Modifier.size(24.dp))
            }
        } else Collage(g.art, g.title, 52.dp, shape = MusicShape.smallCover)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(g.title, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.mid, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(kindSays(g.key), progressSays(p)).joinToString("  ·  "), fontSize = MusicType.small, lineHeight = 15.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("kept-group-says"),
            )
        }
        if (p.moving) KeepRing(if (p.songs == 0) 0f else p.here / p.songs.toFloat(), 20.dp, look.accent, Modifier.padding(end = 4.dp).testTag("kept-group-ring"))
        MoreButton("Remove ${g.title} from the phone", tag = "kept-group-remove", icon = Icons.Outlined.PhonelinkErase, onClick = onLetGo)
    }
}

/** What kind of group it is, said before how it stands. */
private fun kindSays(key: String): String? = when (groupKind(key)) {
    GROUP_ALBUM -> "Album"
    GROUP_PLAYLIST -> "Playlist"
    else -> null
}
