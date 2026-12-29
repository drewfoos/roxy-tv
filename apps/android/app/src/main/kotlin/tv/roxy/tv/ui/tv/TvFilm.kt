@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package tv.roxy.tv.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.FilmPage
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.ItemDetails
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.tmdbSized
import tv.roxy.tv.ui.Alike
import tv.roxy.tv.ui.PictureAsk
import tv.roxy.tv.ui.alikeOf
import tv.roxy.tv.ui.castLine
import tv.roxy.tv.ui.components.ProgressBar
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.retryEachFrame
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.crewLines
import tv.roxy.tv.ui.detail.MovieSides
import tv.roxy.tv.ui.detail.MovieViewModel
import tv.roxy.tv.ui.extraKind
import tv.roxy.tv.ui.filmLeft
import tv.roxy.tv.ui.filmLength
import tv.roxy.tv.ui.pages
import tv.roxy.tv.ui.filmPicture
import tv.roxy.tv.ui.filmPlayLabel
import tv.roxy.tv.ui.filmYear
import tv.roxy.tv.ui.phone.OnUserDataChanged
import tv.roxy.tv.ui.phone.ageLabel
import tv.roxy.tv.ui.phone.audioBadge
import tv.roxy.tv.ui.phone.friendlyDate
import tv.roxy.tv.ui.phone.languageName
import tv.roxy.tv.ui.phone.setWatchlist
import tv.roxy.tv.ui.playItem
import tv.roxy.tv.ui.ratingLine
import tv.roxy.tv.ui.theme.RoxyColors

/*
 * A film's page, in the form Netflix gives one: a film has no episodes to list, so there
 * are no tabs and no list holding the film a second time. Its picture stands at the right
 * and fades into the ground where the words are: its logo, the facts, the story, who is in
 * it, and one row of buttons. The first row of what is like it shows its head at the foot of the screen, and
 * Down goes on through the rows: what is like it, the extras, and everything known about
 * it at the end.
 */

/** Text, buttons and cards begin here: a film's page has no rail. */
private val FilmSide = 48.dp
/** The buttons' block; the first row's name shows under it. */
private val FilmTop = 466.dp
/** A row with the remote on it stands this far down the page: as much as is left free over it, so nothing cut shows above it. */
private val FilmRowPin = 28.dp
private val FilmCopy = 470.dp
/** The film's picture at the right, and the box its logo stands in. */
private val FilmPictureWidth = 780.dp
private val FilmLogoWidth = 280.dp
private val FilmLogoHeight = 118.dp

private fun filmPictureUrl(api: RoxyApi, movie: Item, widthPx: Int) = api.imageUrl(movie, "backdrop", widthPx) ?: api.imageUrl(movie, "thumb", widthPx)
private fun alikePoster(api: RoxyApi, a: Alike, widthPx: Int) = a.item?.let { api.imageUrl(it, "poster", widthPx) } ?: tmdbSized(a.found?.poster, widthPx)

/** The pictures [TvFilmPage] opens with, as it asks for them ([tv.roxy.tv.ui.PagesAhead] fetches them before it does). */
internal fun tvFilmPictures(api: RoxyApi, movie: Item, density: Density): List<PictureAsk> = with(density) {
    val width = FilmPictureWidth.roundToPx()
    listOfNotNull(
        filmPictureUrl(api, movie, width)?.let { PictureAsk(it, width, width * 9 / 16) },
        api.imageUrl(movie, "logo", FilmLogoWidth.roundToPx(), FilmLogoHeight.roundToPx())?.let { PictureAsk(it, FilmLogoWidth.roundToPx(), FilmLogoHeight.roundToPx(), fills = false) },
    )
}

/** The posters under it that show when it opens. */
internal fun tvFilmPosters(api: RoxyApi, page: FilmPage, density: Density): List<PictureAsk> = with(density) {
    val width = TvDims.PosterCardWidth.roundToPx()
    alikeOf(page.partOf, page.similar.orEmpty()).take(POSTERS_SHOWN).mapNotNull { a -> alikePoster(api, a, width)?.let { PictureAsk(it, width, width * 3 / 2) } }
}
private const val POSTERS_SHOWN = 7

private const val PLAY = "film/play"
private const val RESTART = "film/restart"
private const val ABOUT = "about/all"

/** Film: its picture, what it is and its buttons, then what is like it, its extras and all that is known about it. */
@Composable
fun TvMovie(movieId: String, fallbackTitle: String, onOpenSeries: (Item) -> Unit, onOpenMovie: (Item) -> Unit, onOpenDiscover: (type: String, tmdbId: Int) -> Unit = { _, _ -> }) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val vm: MovieViewModel = viewModel(key = "movie:$movieId") { MovieViewModel(app.api, movieId, app.pages, initial = app.items[movieId]) }
    val state by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }
    OnUserDataChanged { vm.load() }

    val movie = state.movie
    if (movie == null) {
        if (state.loading) Box(Modifier.fillMaxSize()) else tv.roxy.tv.ui.components.LoadError(state.error ?: "Not found", onRetry = { vm.load() })
        return
    }
    fun play(item: Item, fromStart: Boolean = false) = scope.launch { playItem(context, item, fromStart).onFailure { Timber.w(it, "play failed") } }

    var menu by remember { mutableStateOf(false) }
    if (menu) TvItemMenu(movie, onDismiss = { menu = false }) // (starting over has a button of its own)
    var titleMenuFor by remember { mutableStateOf<Item?>(null) }
    fun open(t: Item) = if (t.isMovie) onOpenMovie(t) else onOpenSeries(t)
    titleMenuFor?.let { t -> TvTitleMenu(t, onDismiss = { titleMenuFor = null }, onOpen = { open(t) }) }

    tv.roxy.tv.ui.PageMarks(movieId, "words" to (movie.overview != null || !state.loading), "cast" to state.sides.detailsKnown, "row" to (state.sides.alike != null))
    TvFilmPage(
        movie, app.api, sides = state.sides,
        onPlay = { play(movie) }, onStartOver = { play(movie, fromStart = true) },
        onWatchlist = { scope.launch { app.setWatchlist(movie.id, movie.userData?.isFavorite != true) } },
        onMenu = { menu = true }, onPlayExtra = { play(it) }, onHold = { titleMenuFor = it },
        onOpen = { a ->
            val here = a.here
            val found = a.found
            when {
                here != null -> open(here)
                found != null -> onOpenDiscover(found.type, found.tmdbId)
            }
        },
    )
}

/** The page itself, from what was read. What is like the film holds its row's place while it is being read. */
@Composable
internal fun TvFilmPage(
    movie: Item, api: RoxyApi, sides: MovieSides,
    onPlay: () -> Unit, onStartOver: () -> Unit, onWatchlist: () -> Unit, onMenu: () -> Unit,
    onOpen: (Alike) -> Unit, onHold: (Item) -> Unit, onPlayExtra: (Item) -> Unit,
) {
    val alike = sides.alike
    val extras = sides.extras
    val memory = rememberFocusMemory()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val pin = with(LocalDensity.current) { FilmRowPin.roundToPx() }
    // The rows there are, in order; the last is what is known about the film. The one being
    // read keeps its place among them, with nothing in it the remote could go to.
    val rows = remember(alike == null, alike.isNullOrEmpty(), extras.isEmpty()) {
        buildList {
            if (alike == null || alike.isNotEmpty()) add("alike")
            if (extras.isNotEmpty()) add("extras")
            add("about")
        }
    }
    // Which row the page stands at (0: the buttons), read by the scroll and by Back alone.
    val at = remember { mutableStateOf(0 to 0) }
    fun stand(row: Int) { at.value = row to at.value.second + 1 }
    LaunchedEffect(listState, pin) { snapshotFlow { at.value }.collectLatest { (i, n) -> if (n == 0) return@collectLatest; if (i == 0) listState.animateScrollToItem(0) else listState.animateScrollToItem(i, -pin) } }

    // The card each row had last, for Up and Down between rows.
    val lastIn = remember { HashMap<String, String>() }
    fun keysOf(row: String): List<String> = when (row) {
        "alike" -> alike.orEmpty().map { "alike/${it.key}" }
        "extras" -> extras.map { "extras/${it.id}" }
        else -> listOf(ABOUT)
    }
    /** Where the remote goes in the first row from [from] on that has something to go to, [step] by [step]; the buttons above them all. */
    fun toward(from: Int, step: Int): String? {
        var i = from
        while (i in rows.indices) {
            val keys = keysOf(rows[i])
            (lastIn[rows[i]]?.takeIf { it in keys } ?: keys.firstOrNull())?.let { return it }
            i += step
        }
        return if (i < 0) PLAY else null
    }

    // The remote starts on Play, or where it was when the page comes back.
    LaunchedEffect(movie.id) {
        val row = memory.key?.let { k -> rows.indexOfFirst { k.startsWith("$it/") } } ?: -1
        if (row >= 0) { listState.scrollToItem(row + 1, -pin); at.value = row + 1 to 0 }
        retryEachFrame("film page: first focus") { memory.restore(PLAY) }
    }
    // "Start over" goes when the film is no longer begun (watched to its end): the remote was on it.
    val started = (movie.userData?.positionMs ?: 0L) > 0
    LaunchedEffect(started) { if (!started && memory.key == RESTART) { memory.key = PLAY; retryEachFrame("film page: play after the end") { memory.restore(PLAY) } } }

    Box(
        // Back from the rows goes up to the buttons first; a second Back leaves the page.
        modifier = Modifier.fillMaxSize().onPreviewKeyEvent { ev ->
            if (ev.key != Key.Back || at.value.first == 0) return@onPreviewKeyEvent false
            if (ev.type == KeyEventType.KeyUp) {
                // (Not stand(0): its slow scroll would end the quick one here, and with it the way to Play.)
                at.value = 0 to 0
                scope.launch { listState.scrollToItem(0); retryEachFrame("film page: Back to the buttons") { memory.tryFocus(PLAY) } }
            }
            true
        },
    ) {
        FilmPicture(movie, api, gone = { if (listState.firstVisibleItemIndex > 0) 1f else (listState.firstVisibleItemScrollOffset / (listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 1).coerceAtLeast(1).toFloat() * 1.6f).coerceIn(0f, 1f) })
        CompositionLocalProvider(LocalBringIntoViewSpec provides NoBringIntoView) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
                item(key = "top") {
                    FilmHead(
                        movie, api, sides.details, sides.detailsKnown, memory,
                        onPlay = onPlay, onStartOver = onStartOver, onWatchlist = onWatchlist, onMenu = onMenu,
                        onFocused = { stand(0) }, down = { toward(0, 1) },
                    )
                }
                itemsIndexed(rows, key = { _, r -> r }) { i, row ->
                    val up = { toward(i - 1, -1) }
                    val down = { toward(i + 1, 1) }
                    val focused = { key: String -> lastIn[row] = key; stand(i + 1) }
                    when (row) {
                        "alike" -> FilmRow("More like this", alike?.size ?: 0, { "alike/${alike!![it].key}" }, memory, up, down, focused, waiting = alike == null) { n, mod, onFocus ->
                            AlikeCard(alike!![n], api, mod, onFocus, onOpen, onHold)
                        }
                        "extras" -> FilmRow("Extras", extras.size, { "extras/${extras[it].id}" }, memory, up, down, focused) { n, mod, onFocus ->
                            val x = extras[n]
                            ThumbCard(x, api, width = ExtraWidth, captionHeight = 62.dp, titleLines = 1, secondLine = extraKind(x).takeIf { it != x.title }, onClick = { onPlayExtra(x) }, modifier = mod, onFocused = onFocus, lineUnderTitle = true)
                        }
                        else -> AboutFilm(movie, sides.details, Modifier.focusKey(memory, ABOUT).moveVertically(memory, up = up, down = { null }), onFocused = { focused(ABOUT) })
                    }
                }
            }
        }
    }
}

private val ExtraWidth = 232.dp

/**
 * The film's picture, set to the right so that what it shows stands beside the words and not
 * under them, and fading into the ground at its left and its foot; [gone] of it is put out as
 * the rows come up over it.
 */
@Composable
private fun FilmPicture(movie: Item, api: RoxyApi, gone: () -> Float) {
    Box(
        modifier = Modifier.fillMaxSize().drawWithContent {
            val out = gone()
            // Out altogether, it is not drawn at all: the rows scroll over plain ground.
            if (out < 1f) drawContent()
            if (out > 0f) drawRect(RoxyColors.background, alpha = out)
        },
    ) {
        Box(modifier = Modifier.align(Alignment.TopEnd).width(FilmPictureWidth).aspectRatio(16f / 9f).testTag("film-picture")) {
            RoxyImage(filmPictureUrl(api, movie, widthPx(FilmPictureWidth)), "", modifier = Modifier.fillMaxSize(), placeholderTextSize = 0)
            val ground = RoxyColors.background
            // (The words end 0.44 of the way across it.)
            Box(modifier = Modifier.fillMaxHeight().fillMaxWidth(0.72f).background(Brush.horizontalGradient(0f to ground, 0.3f to ground.copy(alpha = 0.9f), 0.62f to ground.copy(alpha = 0.66f), 1f to Color.Transparent)))
            Box(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.5f).background(Brush.verticalGradient(0f to Color.Transparent, 0.65f to ground.copy(alpha = 0.72f), 1f to ground)))
        }
    }
}

/** What the film is and its buttons, standing on the block's foot. */
@Composable
private fun FilmHead(
    movie: Item, api: RoxyApi, details: ItemDetails?, detailsKnown: Boolean, memory: FocusMemory,
    onPlay: () -> Unit, onStartOver: () -> Unit, onWatchlist: () -> Unit, onMenu: () -> Unit, onFocused: () -> Unit, down: () -> String?,
) {
    Column(modifier = Modifier.fillMaxWidth().height(FilmTop).padding(start = FilmSide, bottom = FilmRowPin), verticalArrangement = Arrangement.Bottom) {
        Box(modifier = Modifier.weight(1f, fill = false).heightIn(max = 130.dp).widthIn(max = FilmCopy), contentAlignment = Alignment.BottomStart) {
            val logo = api.imageUrl(movie, "logo", widthPx(FilmLogoWidth), widthPx(FilmLogoHeight))
            if (logo != null) AsyncImage(model = logo, contentDescription = movie.title, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart, modifier = Modifier.width(FilmLogoWidth).height(FilmLogoHeight))
            else Text(movie.title, fontSize = 36.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TvShadowed)
        }
        Spacer(Modifier.height(14.dp))
        FilmFactsLine(movie)
        Text(movie.overview.orEmpty(), color = TvCopy, fontSize = 16.sp, lineHeight = 21.sp, minLines = 3, maxLines = 3, overflow = TextOverflow.Ellipsis, style = TvShadowed, modifier = Modifier.padding(top = 10.dp).width(FilmCopy))
        // Who is in it and who made it: read a moment after the page, so their two lines keep their place.
        Column(modifier = Modifier.padding(top = 10.dp).width(FilmCopy).height(40.dp)) {
            val lines = listOfNotNull(castLine(details, max = 4)?.let { "Starring" to it.second }) + crewLines(details).take(1)
            if (!detailsKnown) {
                repeat(2) { Box(Modifier.padding(top = 5.dp, bottom = 5.dp).width(if (it == 0) 300.dp else 160.dp).height(10.dp).clip(RoundedCornerShape(5.dp)).background(Color.White.copy(alpha = 0.12f)).testTag("film-credits-pending")) }
            } else lines.take(2).forEach { (label, names) ->
                Text("$label: $names", color = TvSubtle, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TvShadowed)
            }
        }
        filmLeft(movie)?.let { left ->
            Row(modifier = Modifier.padding(top = 14.dp).testTag("film-progress"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(260.dp).height(4.dp).clip(RoundedCornerShape(2.dp))) { ProgressBar(movie.progressFraction ?: 0f, modifier = Modifier.fillMaxSize()) }
                Text(left, color = TvCopy, fontSize = 14.sp, lineHeight = 18.sp, style = TvShadowed, modifier = Modifier.padding(start = 12.dp))
            }
        }
        Row(modifier = Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            fun key(k: String) = Modifier.focusKey(memory, k).moveVertically(memory, up = { null }, down = down)
            FilmButton(filmPlayLabel(movie), Icons.Filled.PlayArrow, onClick = { if (movie.isPlayable) onPlay() }, onFocused = onFocused, modifier = key(PLAY).alpha(if (movie.isPlayable) 1f else 0.5f))
            if ((movie.userData?.positionMs ?: 0L) > 0) FilmButton("Start over", Icons.Filled.Replay, onClick = onStartOver, onFocused = onFocused, modifier = key(RESTART))
            // The same words either way, the sign says it: the buttons beside it stand still.
            val saved = movie.userData?.isFavorite == true
            FilmButton("Watchlist", if (saved) Icons.Filled.Check else Icons.Outlined.Add, onClick = onWatchlist, onFocused = onFocused, modifier = key("film/watchlist"), says = if (saved) "On your Watchlist" else "Not on your Watchlist")
            FilmButton("More", Icons.Filled.MoreHoriz, onClick = onMenu, onFocused = onFocused, modifier = key("film/more"))
        }
    }
}

/** "2016  PG-13  2h 10m  1080p  ★ 3.8 (4K)  Dub | Sub" and the genres: a film's facts, the ones known. */
@Composable
private fun FilmFactsLine(movie: Item) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        @Composable fun word(t: String) = Text(t, color = TvCopy, fontSize = 15.sp, lineHeight = 20.sp, maxLines = 1, style = TvShadowed)
        filmYear(movie)?.let { word(it) }
        movie.officialRating?.takeIf { it.isNotBlank() }?.let { AgePill(ageLabel(it)) }
        filmLength(movie.runtimeMinutes)?.let { word(it) }
        ratingLine(movie.communityRating, movie.ratingCount)?.let { word(it) }
        audioBadge(movie)?.let { word(it) }
        filmPicture(movie)?.let { word(it) }
    }
    val genres = movie.genres.take(3).joinToString("  ·  ")
    if (genres.isNotEmpty()) Text(genres, color = TvSubtle, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TvShadowed, modifier = Modifier.padding(top = 4.dp).widthIn(max = FilmCopy))
}

/** One of the film's buttons: grey over the picture, white with dark words under the remote. */
@Composable
internal fun FilmButton(text: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, onFocused: (() -> Unit)? = null, says: String? = null) {
    TvFocusable(onClick = onClick, modifier = modifier, focusedBackground = Color.White, background = Color(0x38FFFFFF), shape = RoundedCornerShape(5.dp), onFocused = onFocused) { focused ->
        val color = if (focused) Color(0xFF111114) else Color.White
        Row(modifier = Modifier.height(42.dp).padding(start = 14.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = says, tint = color, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, color = color, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** A named row of [count] cards; the card under the remote stands at the row's beginning, as in every row of the TV. */
@Composable
private fun FilmRow(
    title: String, count: Int, keyOf: (Int) -> String, memory: FocusMemory, up: () -> String?, down: () -> String?, onFocused: (String) -> Unit,
    waiting: Boolean = false, card: @Composable (n: Int, modifier: Modifier, onFocused: () -> Unit) -> Unit,
) {
    val upNow by rememberUpdatedState(up)
    val downNow by rememberUpdatedState(down)
    val focusedNow by rememberUpdatedState(onFocused)
    val rowState = rememberLazyListState()
    val pivot = remember { mutableStateOf(-1 to 0) }
    LaunchedEffect(rowState) { snapshotFlow { pivot.value }.collectLatest { (i, _) -> if (i >= 0) rowState.animateScrollToItem(i) } }
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = FilmRowPin)) {
        Text(title, color = RoxyColors.onBackground, fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.padding(start = FilmSide, bottom = 6.dp))
        if (waiting) {
            val pulse = rememberSkeletonPulse()
            Row(modifier = Modifier.padding(start = FilmSide, top = TvDims.FocusBorder).height(TvDims.PosterCardWidth * 1.5f + TvDims.PosterCaption + TvDims.FocusBorder).testTag("film-row-pending"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(6) { SkeletonBlock(pulse, Modifier.width(TvDims.PosterCardWidth).aspectRatio(2f / 3f), radius = 2.dp) }
            }
            return@Column
        }
        LazyRow(state = rowState, contentPadding = PaddingValues(start = FilmSide - TvDims.FocusBorder, end = FilmSide)) {
            items(count, key = { keyOf(it) }) { n ->
                val key = keyOf(n)
                val mod = remember(key) { Modifier.focusKey(memory, key).moveVertically(memory, up = { upNow() }, down = { downNow() }) }
                card(n, mod) { pivot.value = n to pivot.value.second + 1; focusedNow(key) }
            }
        }
    }
}

@Composable
private fun AlikeCard(a: Alike, api: RoxyApi, modifier: Modifier, onFocused: () -> Unit, onOpen: (Alike) -> Unit, onHold: (Item) -> Unit) {
    val item = a.item
    val found = a.found
    // (Its page is read while the remote stands on it, whichever card it has.)
    val pages = pages()
    if (item != null) PosterCard(item, api, width = TvDims.PosterCardWidth, captionHeight = TvDims.PosterCaption, onClick = { onOpen(a) }, modifier = modifier, onFocused = onFocused, onLongClick = { onHold(item) })
    else if (found != null) UrlPosterCard(
        title = found.title, url = found.poster, width = TvDims.PosterCardWidth, captionHeight = TvDims.PosterCaption, modifier = modifier,
        onFocused = { pages?.ahead?.rest(pages.of(a)); onFocused() },
        note = if (found.inLibrary) null else "Not in library", onClick = { onOpen(a) },
    )
}

/** All that is known about the film, the page's last block: the whole story at the left, the facts beside it. The remote stands on it as a whole. */
@Composable
private fun AboutFilm(movie: Item, details: ItemDetails?, modifier: Modifier, onFocused: () -> Unit) {
    val facts = buildList {
        addAll(crewLines(details))
        castLine(details, max = 12)?.let { add(it) }
        if (movie.genres.isNotEmpty()) add("Genres" to movie.genres.joinToString(", "))
        (details?.tmdb?.firstAired?.takeIf { it.isNotBlank() } ?: movie.premiered?.take(10) ?: filmYear(movie))?.let { add("Released" to (friendlyDate(it) ?: it)) }
        filmLength(movie.runtimeMinutes)?.let { add("Length" to it) }
        (details?.facts?.audio?.takeIf { it.isNotEmpty() } ?: movie.audioLanguages).takeIf { it.isNotEmpty() }?.let { add("Sound" to it.joinToString(", ") { l -> languageName(l) }) }
        details?.facts?.subtitles?.takeIf { it.isNotEmpty() }?.let { add("Subtitles" to it.joinToString(", ") { l -> languageName(l) }) }
        movie.studio?.takeIf { it.isNotBlank() }?.let { add("Studio" to it) }
    }
    TvFocusable(onClick = {}, onFocused = onFocused, modifier = modifier.fillMaxWidth().testTag("film-about")) { focused ->
        Column(modifier = Modifier.padding(start = FilmSide, end = FilmSide, bottom = 8.dp)) {
            Text("About ${movie.title}", color = if (focused) RoxyColors.onBackground else TvSubtle, fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                Text(movie.overview.orEmpty(), color = TvCopy, fontSize = 16.sp, lineHeight = 23.sp, modifier = Modifier.weight(1f))
                Column(modifier = Modifier.weight(1f)) {
                    facts.forEach { (k, v) ->
                        Row(modifier = Modifier.padding(bottom = 8.dp)) {
                            Text(k, color = RoxyColors.muted, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.width(96.dp))
                            Text(v, color = RoxyColors.onBackground, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
