package tv.roxy.tv.ui.phone.listen

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.EpisodesAsked
import tv.roxy.tv.api.ListenBlock
import tv.roxy.tv.api.ListenChange
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenShow
import tv.roxy.tv.api.ListenShowPage
import tv.roxy.tv.listen.Episodes
import tv.roxy.tv.listen.EpisodesOf
import tv.roxy.tv.listen.begun
import tv.roxy.tv.listen.dayOf
import tv.roxy.tv.listen.instantMs
import tv.roxy.tv.listen.troubleOf
import tv.roxy.tv.ui.components.ErrorLines
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.phone.BackCircle
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.BoneLine
import tv.roxy.tv.ui.phone.Chip
import tv.roxy.tv.ui.phone.ButtonGrey
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.PlayButton
import tv.roxy.tv.ui.phone.music.LocalSheet
import tv.roxy.tv.ui.phone.music.LocalToast
import tv.roxy.tv.ui.phone.music.MoreButton
import tv.roxy.tv.ui.phone.rememberAway
import tv.roxy.tv.ui.phone.rememberRead
import tv.roxy.tv.ui.phone.takesTouches
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors
import java.util.Locale

/** What the presses on a podcast's page do. */
internal class ShowHands(val back: () -> Unit = {}, val follow: (Boolean) -> Unit = {}, val menu: () -> Unit = {}, val order: () -> Unit = {}, val again: () -> Unit = {})

/** What Play begins with: one that was begun, else where such a podcast is begun. [list]: the first ones not played, in its order. */
internal fun firstOf(list: List<ListenItem>, oldest: Boolean, new: Int): Pair<String, String>? {
    list.filter(::begun).maxByOrNull { instantMs(it.place?.heardAt) }?.let { return it.id to "Continue" }
    val one = list.firstOrNull { it.part == null } ?: list.firstOrNull() ?: return null
    return one.id to if (!oldest) "Play latest" else if (list.first().id == one.id && new == 0) "Play" else "Play next"
}

/** A podcast, with its episodes. */
@Composable
fun ListenShowView(id: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val side = app.listen
    val sheet = LocalSheet.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val page = rememberRead("listen-show:$id", "this podcast", { side.shows[id] }, { side.shows[id] = it }) { app.api.listen.show(id) }
    val value = page.value
    val oldest = value?.let { it.choices.oldestFirst ?: it.show.serial } ?: false
    val episodes = remember(id) { side.episodesOf(id) }
    // (A page opened anew begins with all of them; one come back to is as it was left.)
    var opened by rememberSaveable(id) { mutableStateOf(false) }
    var words by rememberSaveable(id) { mutableStateOf("") }
    var unfinished by rememberSaveable(id) { mutableStateOf(false) }
    var q by rememberSaveable(id) { mutableStateOf("") }
    LaunchedEffect(words) { if (words.trim() != q) { if (words.isNotBlank()) delay(300); q = words.trim() } }
    LaunchedEffect(value != null, q, oldest, unfinished) { if (value != null) episodes.show(EpisodesOf(q, oldest, unfinished)) }
    // (Kept from the last look at it: shown at once, and read again.)
    LaunchedEffect(episodes) { if (episodes.list != null) episodes.again() }
    val first = rememberRead("listen-first:$id:$oldest", "its first episode", { null }, {}, on = value != null) { app.api.listen.episodes(id, EpisodesAsked(limit = 20, order = if (oldest) "oldest" else "newest", unfinished = true)).episodes }
    val version by side.version.collectAsStateWithLifecycle()
    ReadsWhenChanged(version) { page.again(); episodes.again(); first.again() }
    tv.roxy.tv.ui.components.OnServerBack { episodes.again() }
    // Looked at: its feed is read anew when that was a while ago, and what is new joins the list.
    LaunchedEffect(id) {
        if (opened) return@LaunchedEffect
        opened = true
        val was = side.shows[id]?.show
        val now = runCatching { app.api.listen.refresh(id, now = false) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() ?: return@LaunchedEffect
        if (was == null || now.episodes != was.episodes || now.trouble != was.trouble) { page.again(); episodes.again(); first.again() }
    }
    fun choose(what: ListenChange) {
        val p = page.value ?: return
        page.put(p.copy(choices = what.on(p.choices)))
        scope.launch {
            // (A speed chosen in the player just now goes first: the answer names all that is chosen, and the player follows it.)
            val ok = side.tried("That wasn't saved.") { side.player.speedSaved(); app.api.listen.choose(id, what).let { c -> page.value?.let { page.put(it.copy(choices = c)) }; side.player.chosen(id, c) } }
            if (!ok) page.put(p)
        }
    }
    fun look() {
        val was = page.value?.show?.episodes ?: 0
        scope.launch {
            side.tried("It couldn't be looked at.") {
                val s = app.api.listen.refresh(id, now = true)
                page.again(); episodes.again(); first.again()
                toast.show(if (s.trouble != null) troubleOf(s.trouble) else if (s.episodes > was) "${s.episodes - was} new" else "Nothing new")
            }
        }
    }
    var following by remember(value?.show?.following) { mutableStateOf(value?.show?.following) }
    val hands = ShowHands(
        back = onBack,
        follow = { on -> value?.show?.let { s -> following = on; scope.launch { if (!side.follow(id, s.title, on)) following = !on } } },
        menu = { page.value?.let { p -> sheet.show(showMenu(p.show, p.choices, oldest, sheet::show, ::choose, ::look) { link -> runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link))) }.onFailure { toast.show("There is no app here that opens it") } }) } },
        order = { choose(ListenChange(oldestFirst = !oldest)) },
        again = { page.again(byHand = true) },
    )
    val list = rememberLazyListState()
    ListenShowBody(
        value, page.error ?: if (value == null && rememberAway()) "" else null, following ?: false, first.value?.let { firstOf(it, oldest, value?.show?.new ?: 0) }, remember(episodes.list, version) { episodes.list?.map(side::asKnown) }, episodes, oldest,
        words, { words = it }, unfinished, { unfinished = !unfinished }, list, hands,
    )
}

@Composable
internal fun ListenShowBody(
    page: ListenShowPage?, error: String?, following: Boolean, first: Pair<String, String>?, list: List<ListenItem>?, episodes: Episodes, oldest: Boolean,
    words: String, onWords: (String) -> Unit, unfinished: Boolean, onUnfinished: () -> Unit, state: LazyListState, hands: ShowHands,
) {
    val listen = LocalListen.current
    val foot = tv.roxy.tv.ui.phone.LocalBarsInset.current
    Box(Modifier.fillMaxSize().testTag("listen-show")) {
        when {
            page == null && error != null -> LoadError(error, onRetry = hands.again)
            page == null -> HeadBones()
            else -> {
                // More of a long list as its end comes near.
                val near by remember(state) { derivedStateOf { state.layoutInfo.let { l -> (l.visibleItemsInfo.lastOrNull()?.index ?: 0) >= l.totalItemsCount - 12 } } }
                LaunchedEffect(near, episodes.list?.size, episodes.busy) { if (near && episodes.error == null) episodes.more() }
                LazyColumn(state = state, contentPadding = PaddingValues(bottom = foot + 20.dp), modifier = Modifier.fillMaxSize().testTag("listen-show-list")) {
                    item("head") {
                        Head(page.show.image, page.show.title, over = null, title = page.show.title, by = page.show.author.orEmpty(), facts = showLine(page.show))
                    }
                    item("do") {
                        Row(Modifier.fillMaxWidth().padding(start = PhonePad, end = 8.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            val now = LocalListenNow.current
                            val sounds = first != null && soundsOf(first.first, now) in setOf(Sounds.Playing, Sounds.Waiting)
                            PlayButton(
                                if (sounds) "Pause" else first?.second ?: "Play latest", Modifier.weight(1f).testTag("listen-show-play"), icon = if (sounds) Icons.Filled.Pause else Icons.Filled.PlayArrow, height = 44.dp, pill = true,
                                container = ShowsColors.accent, content = ShowsColors.onAccent, loading = first != null && soundsOf(first.first, now) == Sounds.Opening,
                            ) { if (sounds) listen.pause() else (first?.first ?: list?.firstOrNull()?.id)?.let { listen.play(it, null) } }
                            PlayButton(if (following) "Following" else "Follow", Modifier.testTag("listen-follow"), icon = if (following) Icons.Filled.Check else Icons.Filled.Add, height = 44.dp, pill = true, container = ButtonGrey, content = Color.White) { hands.follow(!following) }
                            MoreButton("Settings of this podcast", size = 44.dp, tag = "listen-show-more", tint = RoxyColors.onBackground, icon = Icons.Filled.MoreHoriz, onClick = hands.menu)
                        }
                    }
                    if (page.show.trouble != null) item("trouble") {
                        Row(Modifier.fillMaxWidth().padding(horizontal = PhonePad).padding(top = 14.dp).testTag("listen-trouble"), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.size(20.dp))
                            Text(troubleOf(page.show.trouble), fontSize = 13.5.sp, lineHeight = 18.sp, color = RoxyColors.muted, modifier = Modifier.padding(start = 10.dp))
                        }
                    }
                    if (page.about.isNotEmpty()) item("about") { About(page.about, Modifier.padding(horizontal = PhonePad).padding(top = 14.dp)) }
                    item("bar") {
                        Column(Modifier.padding(top = 16.dp, bottom = 4.dp)) {
                            PartHead("Episodes")
                            FindField(words, onWords, "Search its episodes", "listen-episodes-search", Modifier.fillMaxWidth().padding(horizontal = PhonePad).padding(top = 4.dp))
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PhonePad).padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Chip("Not played", unfinished, onClick = onUnfinished)
                                Chip(if (oldest) "Oldest first" else "Newest first", false, trailing = Icons.Filled.SwapVert, onClick = hands.order)
                            }
                        }
                    }
                    when {
                        list == null && episodes.error != null -> item("error") { ErrorRow(episodes.error.orEmpty(), episodes::again) }
                        list == null -> item("bones") { RowBones(6, Modifier.padding(top = 16.dp), cover = false) }
                        list.isEmpty() -> item("none") {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 44.dp).testTag("listen-none"), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(if (words.isNotBlank()) "No episode called \"${words.trim()}\"" else if (unfinished) "All of it is played" else "No episodes yet", fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, textAlign = TextAlign.Center)
                                Text(if (words.isNotBlank()) "The search looks through the titles." else if (unfinished) "New episodes show up here as they come." else "They show up here as soon as the podcast has some.", fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.muted, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                        else -> {
                            items(list, key = { it.id }, contentType = { "row" }) { ItemRow(it, ofShow = true) }
                            if (episodes.error != null) item("more-error") { ErrorRow(episodes.error.orEmpty()) { if (episodes.left) episodes.more() else episodes.again() } }
                            else if (episodes.left) item("more") { RowBones(2, Modifier.padding(top = 14.dp), cover = false) }
                        }
                    }
                }
            }
        }
        PageTop(page?.show?.title.orEmpty(), state, hands.back)
    }
}

private fun showLine(s: ListenShow): String = listOf(
    "%,d %s".format(Locale.US, s.episodes, if (s.episodes == 1) "episode" else "episodes"),
    s.latestAt?.let { at -> dayOf(at).let { d -> if (d.isEmpty()) "" else "latest " + if (d == "Today" || d == "Yesterday") d.lowercase() else d } }.orEmpty(),
).filter { it.isNotEmpty() }.joinToString(" · ")

/** The head of a podcast's page, an episode's and a book's: its cover beside its name, in the cover's light. */
@Composable
internal fun Head(image: String?, name: String, over: (@Composable () -> Unit)?, title: String, by: String, facts: String) {
    Box(Modifier.fillMaxWidth()) {
        CoverLight(image, Modifier.matchParentSize(), fades = true)
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = PhonePad, end = PhonePad, top = 56.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            ListenCover(image, name, if (tv.roxy.tv.ui.phone.tight()) 96.dp else 124.dp, shape = RoundedCornerShape(12.dp), words = 13)
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                over?.invoke()
                Text(title, fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 5, overflow = TextOverflow.Ellipsis)
                if (by.isNotEmpty()) Text(by, fontSize = 14.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.82f), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                if (facts.isNotEmpty()) Text(facts, fontSize = 13.sp, lineHeight = 18.sp, color = Color.White.copy(alpha = 0.68f), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** The way back, over the page: on the picture at first, on a strip with the page's name once the page has moved under it. */
@Composable
internal fun PageTop(title: String, state: LazyListState, onBack: () -> Unit) {
    val moved by remember(state) { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 260 } }
    Row(
        Modifier.fillMaxWidth().background(if (moved) RoxyColors.background.copy(alpha = 0.95f) else Color.Transparent).then(if (moved) Modifier.takesTouches() else Modifier).statusBarsPadding().heightIn(min = 52.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BackCircle(onBack)
        if (moved) Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp, end = 12.dp))
    }
}

/** What a podcast says of itself: its first lines, and the rest at a press. */
@Composable
internal fun About(blocks: List<ListenBlock>, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    var long by remember(blocks) { mutableStateOf(false) }
    Column(modifier) {
        if (open) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { for (b in blocks) Note(b) }
        else {
            val words = remember(blocks) { blocks.joinToString(" ") { b -> b.spans.joinToString("") { it.text } } }
            Text(words, fontSize = 14.5.sp, lineHeight = 21.sp, color = RoxyColors.onBackground.copy(alpha = 0.82f), maxLines = 3, overflow = TextOverflow.Ellipsis, onTextLayout = { long = it.hasVisualOverflow })
        }
        if (long || open) WordButton(if (open) "Less" else "More", Modifier.align(Alignment.Start).padding(top = 2.dp), tag = "listen-about-more") { open = !open }
    }
}

@Composable
internal fun ErrorRow(why: String, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = PhonePad, end = 8.dp, top = 10.dp).testTag("listen-row-error"), verticalAlignment = Alignment.CenterVertically) {
        ErrorLines(why, color = RoxyColors.muted, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
        WordButton("Try again", tag = "listen-again", onClick = onRetry)
    }
}

/** Such a page before its answer. */
@Composable
internal fun HeadBones(rows: Int = 5, top: Dp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()) {
    Column(Modifier.fillMaxSize().padding(top = top + 56.dp).testTag("listen-loading")) {
        Row(Modifier.padding(horizontal = PhonePad), verticalAlignment = Alignment.CenterVertically) {
            Bone(Modifier.size(if (tv.roxy.tv.ui.phone.tight()) 96.dp else 124.dp), RoundedCornerShape(12.dp))
            Column(Modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { BoneLine(170.dp, 20.dp); BoneLine(110.dp); BoneLine(130.dp, 12.dp) }
        }
        Bone(Modifier.fillMaxWidth().padding(horizontal = PhonePad).padding(top = 18.dp).height(44.dp), RoundedCornerShape(22.dp))
        RowBones(rows, Modifier.padding(top = 34.dp), cover = false)
    }
}
