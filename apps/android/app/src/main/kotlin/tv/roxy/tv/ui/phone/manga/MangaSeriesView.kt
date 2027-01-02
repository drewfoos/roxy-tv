package tv.roxy.tv.ui.phone.manga

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MangaAnime
import tv.roxy.tv.api.MangaChange
import tv.roxy.tv.api.MangaEdition
import tv.roxy.tv.api.MangaSeries
import tv.roxy.tv.api.MangaSeriesPage
import tv.roxy.tv.api.MangaVolume
import tv.roxy.tv.manga.MangaLook
import tv.roxy.tv.manga.Run
import tv.roxy.tv.manga.openEdition
import tv.roxy.tv.manga.readNext
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.phone.BackCircle
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.Chip
import tv.roxy.tv.ui.phone.ConfirmDialog
import tv.roxy.tv.ui.phone.PageMenu
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.PlayButton
import tv.roxy.tv.ui.phone.rememberAway
import tv.roxy.tv.ui.phone.rememberRead
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/** What the presses of a series' page do. */
class MangaSeriesHands(
    val back: () -> Unit,
    val read: (volumeId: String) -> Unit,
    val anime: (MangaAnime) -> Unit = {},
    val genre: (String) -> Unit = {},
    val save: (Boolean) -> Unit = {},
    val edition: (MangaEdition) -> Unit = {},
    /** Marks these volumes read, or not read (which forgets the places in them). */
    val mark: (List<MangaVolume>, read: Boolean) -> Unit = { _, _ -> },
    val look: (MangaLook) -> Unit = {},
)

/** A series: what it is about, and its volumes by edition. */
@Composable
fun MangaSeriesView(id: String, title: String, onBack: () -> Unit, onRead: (String) -> Unit, onOpenAnime: (MangaAnime) -> Unit, onGenre: (String) -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val reading = app.manga
    val look by app.prefs.mangaLook.collectAsStateWithLifecycle()
    val read = rememberRead(id, "this series", { reading.series[id] }, { reading.series[id] = it }) { reading.places.after { app.api.manga.series(id) } }
    var marking by remember { mutableStateOf(false) }

    /** [change] shown at once; taken back, and said, when the server did not take it. */
    fun choose(what: String, change: MangaChange) {
        val was = read.value ?: return
        fun with(p: MangaSeriesPage, on: Boolean?) = p.copy(choices = change.on(p.choices), series = if (on != null) p.series.copy(favorite = on) else p.series)
        read.put(with(was, change.favorite))
        app.scope.launch {
            try {
                app.api.manga.choose(id, change)
                if (change.favorite != null) read.again()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                read.value?.let { now -> read.put(now.copy(choices = was.choices, series = now.series.copy(favorite = was.series.favorite))) }
                app.saveFailures.tell(what, e)
            }
        }
    }
    val hands = MangaSeriesHands(
        onBack, onRead, onOpenAnime, onGenre,
        save = { on -> choose(if (on) "Couldn't save \"${read.value?.series?.title}\"" else "Couldn't take \"${read.value?.series?.title}\" off your saved manga", MangaChange(favorite = on)) },
        edition = { e -> choose("Couldn't keep the edition you chose", MangaChange(editionId = e.id)) },
        mark = { list, to ->
            if (!marking) {
                marking = true
                app.scope.launch {
                    try {
                        app.api.manga.mark(list.map { it.id }, to)
                        read.again()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        app.saveFailures.tell("Couldn't mark ${if (list.size == 1) "\"${list[0].name}\"" else "${list.size} volumes"} as ${if (to) "read" else "not read"}", e)
                    } finally {
                        marking = false
                    }
                }
            }
        },
        look = { app.scope.launch { app.prefs.setMangaLook(it) } },
    )
    // The series as a list has it: the page's head is there before its own answer.
    val seed = remember(id) { reading.homes[""]?.series?.find { it.id == id } ?: MangaSeries(id, title) }
    MangaSeriesBody(read.value, seed, read.error ?: if (read.value == null && rememberAway()) "" else null, marking, look, hands) { read.again() }
}

@Composable
internal fun MangaSeriesBody(page: MangaSeriesPage?, seed: MangaSeries, error: String?, marking: Boolean, look: MangaLook, hands: MangaSeriesHands, onRetry: () -> Unit) {
    if (page == null && error != null) {
        Box(Modifier.fillMaxSize().statusBarsPadding()) {
            LoadError(error, onRetry = onRetry)
            BackCircle(hands.back, Modifier.padding(12.dp))
        }
        return
    }
    val series = page?.series ?: seed
    val list = rememberLazyListState()
    val state = rememberShelf()
    var newest by rememberSaveable { mutableStateOf(false) }
    val editions = page?.editions.orEmpty().filter { it.kind != "extra" }
    val extras = page?.editions.orEmpty().filter { it.kind == "extra" }
    val edition = page?.let(::openEdition)
    val foot = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    BoxWithConstraints(Modifier.fillMaxSize().testTag("manga-series")) {
        val room = maxWidth - PhonePad * 2
        val wide = maxWidth >= 600.dp
        val pad = Modifier.padding(horizontal = PhonePad)
        val volumes = remember(edition, newest) { edition?.volumes.orEmpty().let { if (newest) it.reversed() else it } }
        val boards = rememberBoards(remember(edition, volumes) { listOfNotNull(edition?.let { Run(it.id, volumes, backs = it.backs, of = it.volumes) }) }, room)
        val extraBoards = extras.filter { editions.isNotEmpty() }.map { e -> e to rememberBoards(remember(e) { listOf(Run(e.id, e.volumes, backs = e.backs)) }, room) }
        fun markIn(e: MangaEdition): Mark = { v, upTo, read -> hands.mark(if (upTo) e.volumes.take(e.volumes.indexOfFirst { it.id == v.id } + 1) else listOf(v), read) }
        fun shelfOf(e: MangaEdition) = ShelfHands(open = { hands.read(it.id) }, label = series.title, menu = { v, close -> VolumeMenu(v, markIn(e), close) })
        LazyColumn(
            state = list, contentPadding = PaddingValues(bottom = foot + 28.dp),
            modifier = Modifier.fillMaxSize().putsBooksBack(state).testTag("manga-series-list"),
        ) {
            item("head") { Head(page, series, edition, wide, hands) }
            if (page == null) items(2, key = { "bone-$it" }) { Bone(pad.padding(top = 26.dp).fillMaxWidth().height(176.dp)) }
            if (edition != null) {
                item("volumes") {
                    Column(Modifier.padding(top = 26.dp)) {
                        if (editions.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PhonePad).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (e in editions) Box(Modifier.testTag("manga-edition-" + e.id)) { Chip("${e.name}  ${e.volumes.size}", selected = e.id == edition.id) { if (e.id != edition.id) hands.edition(e) } }
                        }
                        Row(pad, verticalAlignment = Alignment.CenterVertically) {
                            // (One weight for both: with a second one beside the name, half the room left stayed empty at the end.)
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (editions.isEmpty()) edition.name else "Volumes", fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                Text("${volumes.size}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.muted, modifier = Modifier.padding(start = 8.dp))
                            }
                            if (volumes.size > 1) Row(
                                Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClickLabel = "turn the order") { newest = !newest }.padding(horizontal = 8.dp).testTag("manga-order"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(if (newest) Icons.Filled.ArrowUpward else Icons.Filled.ArrowDownward, contentDescription = null, tint = ShowsColors.accent, modifier = Modifier.size(16.dp))
                                Text(if (newest) "Newest" else "Oldest", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent, modifier = Modifier.padding(start = 4.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            ShelfSwitch(look.shelf, onChange = { hands.look(look.copy(shelf = it)) })
                        }
                    }
                }
                val dim = pad.alpha(if (marking) 0.55f else 1f)
                volumes(edition, volumes, boards, look, room, state, shelfOf(edition), markIn(edition), hands, dim)
                for ((e, b) in extraBoards) {
                    item("extra-" + e.id) {
                        Row(pad.padding(top = 30.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(e.name, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            Text("${e.volumes.size}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.muted, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                    volumes(e, e.volumes, b, look, room, state, shelfOf(e), markIn(e), hands, dim)
                }
            }
        }
        // Back stays in reach; the name comes with it once the page's own is out of sight.
        val past by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 700 } }
        Row(Modifier.fillMaxWidth().background(if (past) RoxyColors.background.copy(alpha = 0.94f) else Color.Transparent).statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            BackCircle(hands.back)
            if (past) Text(series.title, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp, end = 12.dp))
        }
    }
}

private fun LazyListScope.volumes(e: MangaEdition, volumes: List<MangaVolume>, boards: Boards, look: MangaLook, room: androidx.compose.ui.unit.Dp, state: ShelfState, shelf: ShelfHands, mark: Mark, hands: MangaSeriesHands, modifier: Modifier) {
    if (look.shelf) boardItems("board-" + e.id, boards, state, shelf, modifier)
    else {
        val (columns, cover) = gridOf(room)
        item("grid-" + e.id) { Spacer(Modifier.height(14.dp)) }
        items(volumes.chunked(columns), key = { "row-" + it.first().id }, contentType = { "covers" }) { row ->
            GridRow(row, columns, modifier.padding(bottom = 14.dp)) { v, m -> VolumeTile(v, cover, m, mark) { hands.read(v.id) } }
        }
    }
}

/** The cover over the series' banner, what it is, and what one can do. In a wide window the words stand beside the cover. */
@Composable
private fun Head(page: MangaSeriesPage?, s: MangaSeries, edition: MangaEdition?, wide: Boolean, hands: MangaSeriesHands) {
    val app = RoxyApp.get(LocalContext.current)
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val picture = s.cover ?: edition?.volumes?.firstOrNull()?.cover
    Box {
        Backdrop(s, Modifier.fillMaxWidth().height(if (wide) top + 230.dp else top + 330.dp))
        if (wide) Row(Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, top = top + 56.dp)) {
            Cover(picture?.let { app.api.manga.artUrl(it, widthPx(170.dp)) }, s.title, 170)
            Column(Modifier.weight(1f).padding(start = 22.dp)) { Words(page, s, edition, start = true, hands) }
        } else Column(Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, top = top + 54.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Cover(picture?.let { app.api.manga.artUrl(it, widthPx(170.dp)) }, s.title, 170)
            Spacer(Modifier.height(16.dp))
            Words(page, s, edition, start = false, hands)
        }
    }
}

@Composable
private fun Cover(url: String?, title: String, width: Int) {
    RoxyImage(url, title, Modifier.width(width.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Words(page: MangaSeriesPage?, s: MangaSeries, edition: MangaEdition?, start: Boolean, hands: MangaSeriesHands) {
    val align = if (start) TextAlign.Start else TextAlign.Center
    val volumes = edition?.volumes.orEmpty()
    val read = volumes.count { it.progress?.finished == true }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (start) Alignment.Start else Alignment.CenterHorizontally) {
        Text(s.title, fontSize = 25.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = Color.White, textAlign = align)
        if (!s.otherTitle.isNullOrBlank()) Text(s.otherTitle, fontSize = 14.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.62f), textAlign = align, modifier = Modifier.padding(top = 3.dp))
        val facts = listOfNotNull(tv.roxy.tv.ui.ratingLine(s.score), s.year?.toString(), s.status)
        if (facts.isNotEmpty()) Text(facts.joinToString("  ·  "), fontSize = 14.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.78f), textAlign = align, modifier = Modifier.padding(top = 9.dp))
        if (s.authors.isNotEmpty()) Text(s.authors.map { it.name }.distinct().joinToString(", "), fontSize = 13.sp, lineHeight = 18.sp, color = Color.White.copy(alpha = 0.62f), textAlign = align, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            val next = page?.let { readNext(it, edition) }
            // (No volumes: nothing to press. Not known yet: the button keeps its place.)
            if (page == null || next != null) PlayButton(
                next?.label, Modifier.weight(1f, fill = !start).testTag("manga-read"), icon = Icons.AutoMirrored.Filled.MenuBook, height = 46.dp, pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent,
            ) { if (next != null) hands.read(next.volume.id) }
            Box(
                Modifier.padding(start = 10.dp).size(46.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable(role = Role.Button) { if (page != null) hands.save(!s.favorite) }
                    .semantics { contentDescription = if (s.favorite) "Remove from saved" else "Save" }.testTag("manga-save"),
                contentAlignment = Alignment.Center,
            ) { Icon(if (s.favorite) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, contentDescription = null, tint = ShowsColors.accent, modifier = Modifier.size(24.dp)) }
            if (volumes.isNotEmpty()) More(volumes, read, hands)
        }
        if (read > 0) Row(Modifier.padding(top = 14.dp).fillMaxWidth(if (start) 0.7f else 1f), verticalAlignment = Alignment.CenterVertically) {
            Bar(read.toFloat() / volumes.size, Modifier.weight(1f))
            Text(if (read == volumes.size) "All read" else "$read of ${volumes.size} read", fontSize = 13.sp, color = Color.White.copy(alpha = 0.72f), modifier = Modifier.padding(start = 12.dp))
        }
        s.overview?.takeIf { it.isNotBlank() }?.let { about ->
            var whole by rememberSaveable { mutableStateOf(false) }
            var cut by remember { mutableStateOf(false) }
            Text(
                // (Its empty lines are for reading all of it; in four lines they are lines lost.)
                if (whole) about else remember(about) { about.trim().replace(Regex("\\n\\s*\\n"), "\n") }, fontSize = 14.sp, lineHeight = 21.sp, color = RoxyColors.onBackground.copy(alpha = 0.9f), maxLines = if (whole) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!whole) cut = it.hasVisualOverflow }, modifier = Modifier.padding(top = 16.dp).fillMaxWidth(),
            )
            if (cut || whole) Text(
                if (whole) "Fewer details" else "More details", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = ShowsColors.accent,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { whole = !whole }.padding(horizontal = 6.dp, vertical = 9.dp),
            )
        }
        if (s.genres.isNotEmpty()) FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, if (start) Alignment.Start else Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (g in s.genres) Text(
                g, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFDCDCE2),
                modifier = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).clickable(role = Role.Button, onClickLabel = "look for more of it") { hands.genre(g) }.padding(horizontal = 13.dp, vertical = 7.dp),
            )
        }
        val anime = page?.anime.orEmpty()
        if (anime.isNotEmpty()) Column(Modifier.padding(top = 16.dp), horizontalAlignment = if (start) Alignment.Start else Alignment.CenterHorizontally) {
            Text("Watch the anime", fontSize = 13.sp, color = RoxyColors.muted)
            for (a in anime) Row(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { hands.anime(a) }.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = ShowsColors.accent, modifier = Modifier.size(20.dp))
                Text(a.title, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent, modifier = Modifier.padding(start = 4.dp))
            }
        }
    }
}

@Composable
private fun More(volumes: List<MangaVolume>, read: Int, hands: MangaSeriesHands) {
    var open by remember { mutableStateOf(false) }
    var sure by remember { mutableStateOf(false) }
    Box {
        Box(Modifier.padding(start = 4.dp).size(44.dp).clip(CircleShape).clickable(role = Role.Button) { open = true }.semantics { contentDescription = "More" }.testTag("manga-more"), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.MoreVert, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        }
        PageMenu(expanded = open, onDismissRequest = { open = false }) {
            if (read < volumes.size) MenuLine("Mark all as read") { open = false; hands.mark(volumes, true) }
            if (volumes.any { it.progress != null }) MenuLine("Mark all as not read") { open = false; sure = true }
        }
    }
    if (sure) ConfirmDialog("Mark all as not read?", "Your place in each of the ${volumes.size} volumes is forgotten.", "Mark as not read", onConfirm = { sure = false; hands.mark(volumes, false) }, onDismiss = { sure = false })
}
