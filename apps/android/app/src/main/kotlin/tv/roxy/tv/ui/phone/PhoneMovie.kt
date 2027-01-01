package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import tv.roxy.tv.api.DiscoverItem
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.ui.components.ReadsWhenShown
import tv.roxy.tv.ui.detail.MovieViewModel
import tv.roxy.tv.ui.filmPlayLabel
import tv.roxy.tv.ui.playItem
import tv.roxy.tv.ui.theme.RoxyColors

/**
 * The film page's tabs. What is like the film is always there; its extras (trailers, deleted
 * scenes) are known a moment after the page opens, so their tab comes last and moves nothing.
 */
internal fun filmTabs(extras: Boolean): List<String> = listOf("More like this") + if (extras) listOf("Extras") else emptyList()

/** A film's page: its vertical banner, its facts and buttons ([FilmInfo]), then what is like it and its extras. */
@Composable
fun PhoneMovie(movieId: String, fallbackTitle: String, onBack: () -> Unit, onOpenSeries: (Item) -> Unit, onOpenDetails: (Item) -> Unit = {}, onOpenMovie: (Item) -> Unit = {}, onOpenDiscover: (DiscoverItem) -> Unit = {}) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val vm: MovieViewModel = viewModel(key = "movie:$movieId") { MovieViewModel(app.api, movieId, app.pages, initial = app.items[movieId]) }
    val state by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    ReadsWhenShown { vm.load() }
    OnUserDataChanged { vm.load() }

    val movie = state.movie
    // The server is away and the page could not load: the download on the phone stands in.
    val online by app.server.online.collectAsStateWithLifecycle()
    val dlIndex by app.downloads.settled.collectAsStateWithLifecycle()
    if (movie == null && !online && dlIndex.entries[movieId]?.isDone == true) {
        tv.roxy.tv.ui.components.OnServerBack { vm.load() }
        PhoneDownloadedTitle(titleId = dlIndex.entries[movieId]?.titleId ?: movieId, onBack = onBack, offlineNote = true)
        return
    }
    if (movie == null) {
        if (state.loading && online) DetailSkeleton(onBack)
        else Box(Modifier.fillMaxSize().statusBarsPadding()) {
            tv.roxy.tv.ui.components.LoadError(state.error ?: "Not found", onRetry = { vm.load() })
            BackCircle(onBack, modifier = Modifier.padding(12.dp))
        }
        return
    }

    tv.roxy.tv.ui.PageMarks(movieId, "words" to !titleInfoPending(movie, state.loading), "cast" to state.sides.detailsKnown, "row" to (state.sides.alike != null))
    val listState = rememberLazyListState()
    val startDownload = rememberDownloadStarter()
    fun play(item: Item) { scope.launch { playItem(context, item).onFailure { Timber.w(it, "play failed") } } }

    val wide = titleWide()
    TitlePageScaffold(
        item = movie, api = app.api, listState = listState, onBack = onBack,
        playLabel = filmPlayLabel(movie), onPlay = { if (movie.isPlayable) play(movie) }, onSaved = {}, bar = false,
        onMarkWatched = { on -> scope.launch { app.markWatched(movie.id, on) } },
        markAll = false,
        onArtChanged = { vm.load() },
    ) { bottomInset ->
        val sides = state.sides
        val tabs = filmTabs(extras = sides.extras.isNotEmpty())
        var tab by rememberSaveable(movie.id) { mutableStateOf(0) }
        val shown = tab.coerceIn(0, tabs.size - 1)
        val across = alikeAcross()
        val cards = TitleWide.episodesAcross(LocalConfiguration.current.screenWidthDp)
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomInset)) {
            if (wide) item(key = "wide") {
                WideTitleHero(movie, app.api) {
                    WideFilmWords(
                        movie, app.api, details = sides.details, detailsKnown = sides.detailsKnown, pending = state.loading,
                        onPlay = { play(movie) }, onDownload = { startDownload(listOf(movie), movie, null) }, onDetails = { onOpenDetails(movie) },
                    )
                }
            }
            if (!wide) item(key = "banner") { TitleBanner(movie, app.api, listState) }
            if (!wide) item(key = "info") {
                FilmInfo(
                    movie, app.api, details = sides.details, detailsKnown = sides.detailsKnown, pending = state.loading,
                    onPlay = { play(movie) }, onDownload = { startDownload(listOf(movie), movie, null) }, onDetails = { onOpenDetails(movie) },
                )
            }
            item(key = "tabs") { SectionTabs(tabs, shown, modifier = Modifier.background(RoxyColors.background).padding(top = 14.dp)) { tab = it } }
            if (tabs[shown] == "Extras") {
                item(key = "extras-top") { Spacer(Modifier.height(8.dp)) }
                if (wide) items(sides.extras.chunked(cards), key = { "extras:" + it.first().id }) { row ->
                    EpisodeCards(row, cards) { x, place -> EpisodeCard(x, app.api, place, onClick = { play(x) }, onDownload = { startDownload(listOf(x), movie, null) }, onMarkWatched = { on -> scope.launch { app.markWatched(x.id, on) } }) }
                }
                else items(sides.extras, key = { "extra:" + it.id }) { x ->
                    PhoneEpisodeRow(
                        x, app.api,
                        onClick = { play(x) },
                        onDownload = { startDownload(listOf(x), movie, null) },
                        onMarkWatched = { on -> scope.launch { app.markWatched(x.id, on) } },
                    )
                }
            } else {
                val alike = sides.alike
                when {
                    alike == null -> item(key = "alike-wait") { AlikeWaiting() }
                    alike.isEmpty() && sides.similarFailed -> item(key = "alike-failed") {
                        Text("What is like this could not be read. Tap to try again.", color = RoxyColors.muted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().clickable { vm.load() }.padding(PhonePad))
                    }
                    alike.isEmpty() -> item(key = "alike-none") { Text("Nothing to suggest for this title yet.", color = RoxyColors.muted, fontSize = 13.sp, modifier = Modifier.padding(PhonePad)) }
                    else -> {
                        item(key = "alike-top") { Spacer(Modifier.height(8.dp)) }
                        items(alike.chunked(across), key = { row -> "alike:" + row.joinToString("|") { it.key } }) { row ->
                            AlikeRow(row, app.api) { a ->
                                val found = a.found
                                val here = a.here
                                when {
                                    here != null -> if (here.isMovie) onOpenMovie(here) else onOpenSeries(here)
                                    found != null -> onOpenDiscover(found)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
