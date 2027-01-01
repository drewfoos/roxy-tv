package tv.roxy.tv.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import tv.roxy.tv.data.downloads.formatBytes
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.filled.Replay
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.outlined.ManageSearch
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.DiscoverDetail
import tv.roxy.tv.api.DiscoverItem
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.ui.components.ProgressBar
import tv.roxy.tv.ui.components.ReadsWhenShown
import tv.roxy.tv.ui.components.RoxyImage
import tv.roxy.tv.ui.components.widthPx
import tv.roxy.tv.ui.detail.SeriesUiState
import tv.roxy.tv.ui.detail.SeriesViewModel
import tv.roxy.tv.ui.detail.rowNumber
import tv.roxy.tv.ui.playItem
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors
import kotlin.math.roundToInt

/**
 * Netflix's phone title page: 16:9 backdrop, title and meta, full-width Play, My List,
 * synopsis, a season **dropdown** (One Piece has 40), then the episode list with watched
 * ticks. Same [SeriesViewModel] as the TV screen; shimmer skeleton while loading.
 */
@Composable
fun PhoneSeries(
    seriesId: String,
    fallbackTitle: String,
    onBack: () -> Unit,
    onOpenMovie: (Item) -> Unit,
    onOpenSeries: (Item) -> Unit,
    onOpenDetails: (Item) -> Unit = {},
    onOpenEpisode: (Item) -> Unit = {},
    onOpenDiscover: (DiscoverItem) -> Unit = {},
) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val vm: SeriesViewModel = viewModel(key = "series:$seriesId") { SeriesViewModel(app.api, seriesId, initial = app.items[seriesId], profile = app.prefs.session.value.profileId, pages = app.pages) }
    val state by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    ReadsWhenShown { vm.load() }
    OnUserDataChanged { vm.load() }

    val series = state.series
    // The server is away and the page (or its episode list) could not load: what is on the
    // phone stands in, like the big apps' "downloaded episodes only" title page.
    val online by app.server.online.collectAsStateWithLifecycle()
    val dlIndex by app.downloads.settled.collectAsStateWithLifecycle()
    val hasDownloads = remember(dlIndex) { dlIndex.entries.values.any { it.titleId == seriesId && it.isDone } }
    // (Loading or not: with the server away nothing is coming, and the downloads are here.)
    if (!online && hasDownloads && (series == null || state.episodesError != null || state.episodes.isEmpty())) {
        tv.roxy.tv.ui.components.OnServerBack { vm.load(); vm.retryEpisodes() }
        PhoneDownloadedTitle(titleId = seriesId, onBack = onBack, offlineNote = true)
        return
    }
    if (series == null) {
        if (state.loading && online) DetailSkeleton(onBack) else Box(Modifier.fillMaxSize().statusBarsPadding()) {
            tv.roxy.tv.ui.components.LoadError(state.error ?: "Not found", onRetry = { vm.load() })
            BackCircle(onBack, modifier = Modifier.padding(12.dp))
        }
        return
    }

    fun play(item: Item) = scope.launch { playItem(context, item).onFailure { Timber.w(it, "play failed") } }
    val startDownload = rememberDownloadStarter()
    // Seasons TMDB knows that the library lacks (Discover's list), so the dropdown shows
    // the whole show and a missing season can be requested from here.
    val tmdbId = series.providerIds["tmdb"]?.toIntOrNull()
    // It comes with the page; from a server that does not send it along, and when what came
    // is hours old, it is asked for here, once per show.
    var asked by remember(series.id) { mutableStateOf<DiscoverDetail?>(null) }
    var providerAnswered by remember(series.id) { mutableStateOf(tmdbId == null) }
    LaunchedEffect(series.id, state.loading) {
        if (tmdbId == null || state.loading || state.discover?.stale == false) return@LaunchedEffect
        runCatching { app.api.discoverDetail("tv", tmdbId) }.onSuccess { asked = it }
        providerAnswered = true
    }
    val ofProvider = state.discover?.takeIf { !it.stale } ?: asked ?: state.discover
    // The season count in TVDB's numbering (what Sonarr uses): TMDB merges some shows'
    // seasons into one (The Apothecary Diaries reads "1 Season" there).
    // Remembered per show (seasonCounts): the header says the card's count at first and this
    // one when it is read; the second time the page opens it says the right one at once.
    val tvdbSeasons = ofProvider?.seasonCount?.takeIf { it > 0 } ?: remember(series.id) { seasonCounts.get(series.id) }
    LaunchedEffect(series.id, ofProvider?.seasonCount) { ofProvider?.seasonCount?.takeIf { it > 0 }?.let { seasonCounts.put(series.id, it) } }
    // Episodes per season (TVDB numbering) for the Seasons page's counts.
    val seasonEpisodes = remember(ofProvider) { ofProvider?.seasons.orEmpty().associate { it.number to it.episodes } }
    var selectedExtra by rememberSaveable(series.id) { mutableStateOf<Int?>(null) }
    // Which of its seasons the library lacks is worked out from what is on hand.
    val extraSeasons = remember(ofProvider, state.seasons) {
        val have = state.seasons.mapNotNull { it.indexAired }.toSet()
        ofProvider?.seasons.orEmpty().filter { it.number !in have && it.number != 0 }
    }
    // Null while the season list is still being read: the row shows a placeholder, never a
    // name that is replaced a moment later.
    val seasonName = seriesSeasonLabel(state, selectedExtra)
    val seasonLabel = seasonName ?: "Episodes"
    fun download(items: List<Item>) = startDownload(items, series, seasonLabel.takeIf { it != "Episodes" })
    val playable = state.episodes.filter { it.isPlayable }
    // Across all seasons (the list below shows one); the season's own pick until it is known.
    val next = state.upNext ?: playable.firstOrNull { (it.userData?.positionMs ?: 0) > 0 }
        ?: playable.firstOrNull { it.userData?.played != true }
        ?: playable.firstOrNull()
    val label = seriesPlayLabel(state, next)
    val listState = rememberLazyListState()
    val alike = columnsFor(2) // (as DiscoverGridRow has them)
    val wide = titleWide()
    val across = if (wide) TitleWide.episodesAcross(LocalConfiguration.current.screenWidthDp) else 1
    EpisodesStay(listState, state.episodes, across)
    val logo = titleLogo(app.api, series)
    remember(logo) { tv.roxy.tv.ui.PageClock.names(seriesId, "logo", logo) }
    tv.roxy.tv.ui.PageMarks(
        seriesId, "words" to !titleInfoPending(series, state.loading), "seasons" to (seasonName != null && (ofProvider != null || providerAnswered)), "play" to (label != null),
        "episodes" to (state.episodes.isNotEmpty() && !state.episodesLoading),
    )

    TitlePageScaffold(
        item = series, api = app.api, listState = listState, onBack = onBack,
        playLabel = label, onPlay = { next?.let { play(it) } }, onSaved = { vm.load() },
        onMarkWatched = { on -> scope.launch { app.markWatched(series.id, on) } },
        onArtChanged = { vm.load() },
    ) { bottomInset ->
        // Crunchyroll's order: key art with the logo, the facts and synopsis centred, a tab
        // strip (Episodes / Movies & OVAs), the season row, then the episodes. The header is
        // drawn from the card that opened the page; the season row, "Download all" and the
        // episodes hold their places as placeholders until they are known, so nothing on
        // the page says one thing and then another, and nothing below is pushed down.
        // Two tabs. The franchise's films and the OVAs are entries in the season list, in
        // release order (GET /v1/items/{id}/sections), not a page of their own.
        val tabs = listOf("Episodes", "More like this")
        // "More like this": TMDB's recommendations, with the page or fetched the first time the tab is opened.
        var moreLike by rememberSaveable(seriesId) { mutableStateOf(false) }
        var askedSimilar by remember(seriesId) { mutableStateOf<List<DiscoverItem>?>(null) }
        val similar = state.similar ?: askedSimilar
        LaunchedEffect(moreLike, series.id, similar == null) { if (moreLike && similar == null) askedSimilar = runCatching { app.api.similar(series.id) }.getOrDefault(emptyList()) }
        val selectedTab = if (moreLike) 1 else 0
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomInset)) {
            val badge = audioBadge(series) ?: audioBadge(playable.firstOrNull())
            // The provider's count (3 for KonoSuba) even when the library holds fewer; known from the list item, so it never pops in.
            val seasonCount = tvdbSeasons ?: series.seasonCount ?: state.seasons.size
            if (wide) item(key = "wide") {
                WideTitleHero(series, app.api) {
                    WideSeriesWords(series, app.api, badge, seasonCount, pending = state.loading, playLabel = label, onPlay = { next?.let { play(it) } }, onSaved = { vm.load() }, onMoreDetails = { onOpenDetails(series) })
                }
            }
            if (!wide) item(key = "banner") { TitleBanner(series, app.api, listState) }
            if (!wide) item(key = "info") {
                TitleInfo(
                    item = series, api = app.api,
                    badge = badge, seasons = seasonCount,
                    pending = state.loading,
                    onMoreDetails = { onOpenDetails(series) },
                )
            }
            item(key = "tabs") {
                // The strip paints its own gap, or the pinned banner shows through it.
                SectionTabs(tabs, selectedTab, modifier = Modifier.background(RoxyColors.background).padding(top = 22.dp)) { i -> moreLike = i == 1 }
            }
            if (moreLike) {
                val list = similar
                when {
                    list == null -> item(key = "similar-wait") { Row(modifier = Modifier.fillMaxWidth().padding(start = PhonePad, end = PhonePad, top = 18.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { repeat(alike) { Bone(Modifier.weight(1f).aspectRatio(2f / 3f)) } } }
                    list.isEmpty() -> item(key = "similar-none") { Text("Nothing to suggest for this title yet.", color = RoxyColors.muted, fontSize = 13.sp, modifier = Modifier.padding(PhonePad)) }
                    else -> { item(key = "similar-top") { Spacer(Modifier.height(10.dp)) }; items(list.chunked(alike), key = { row -> "sim:" + row.joinToString("|") { it.tmdbId.toString() } }) { row ->
                        DiscoverGridRow(row) { c ->
                            val id = c.libraryItemId
                            if (id != null) { if (c.isMovie) onOpenMovie(Item(id = id, type = "movie", title = c.title)) else onOpenSeries(Item(id = id, type = "series", title = c.title)) }
                            else onOpenDiscover(c)
                        }
                    } }
                }
            } else {
                if (seasonName == null || state.seasons.isNotEmpty() || extraSeasons.isNotEmpty()) {
                    item(key = "seasons") {
                        var seasonsOpen by remember { mutableStateOf(false) }
                        if (seasonsOpen) {
                            // Crunchyroll's: a full page of seasons, each with its episode count.
                            val entries = buildList {
                                state.seasons.forEachIndexed { i, season ->
                                    val n = season.indexAired
                                    // A group of specials or a film: the server's count for the entry.
                                    val count = state.sectionCounts[season.id] ?: (n?.let { seasonEpisodes[it] } ?: 0).takeIf { it > 0 }
                                        ?: if (selectedExtra == null && i == state.selectedSeason && !state.showExtras) state.episodes.size else 0
                                    add(SeasonEntry("s$i", season.title.ifEmpty { "Season ${n ?: i + 1}" }, state.sectionLabels[season.id] ?: episodesLabel(count), selected = selectedExtra == null && !state.showExtras && i == state.selectedSeason))
                                }
                                extraSeasons.forEach { sn ->
                                    val coming = seasonComing(sn.airDate)
                                    add(
                                        if (coming != null) SeasonEntry("x${sn.number}", sn.name.ifEmpty { "Season ${sn.number}" }, coming, selected = false, enabled = false)
                                        else SeasonEntry("x${sn.number}", sn.name.ifEmpty { "Season ${sn.number}" }, episodesLabel(sn.episodes), selected = selectedExtra == sn.number, note = if (sn.requested) "Requested" else "Not in your library"),
                                    )
                                }
                                if (state.extras.isNotEmpty()) add(SeasonEntry("extras", "Extras", "${state.extras.size} ${if (state.extras.size == 1) "Video" else "Videos"}", selected = state.showExtras && selectedExtra == null))
                            }
                            SeasonsPage(entries, onDismiss = { seasonsOpen = false }, onPick = { e ->
                                seasonsOpen = false
                                when {
                                    e.key == "extras" -> { selectedExtra = null; vm.selectExtras() }
                                    e.key.startsWith("x") -> selectedExtra = e.key.drop(1).toInt()
                                    else -> { selectedExtra = null; vm.selectSeason(e.key.drop(1).toInt()) }
                                }
                            })
                        }
                        SeasonRow(
                            label = seasonName,
                            onOpen = { seasonsOpen = true },
                            trailing = {
                                // Season download lives at the end of the season row as an icon, not a row of its own.
                                // Its place is held while the episodes are on their way.
                                if (downloadAllPending(state, selectedExtra)) BoneLine(width = 112.dp, height = 14.dp, modifier = Modifier.testTag("download-all-pending"))
                                else if (selectedExtra == null && !state.showExtras && state.episodes.any { it.isPlayable }) SeasonDownloadRow(state.episodes, seasonLabel, onDownloadAll = ::download, compact = true)
                            },
                        )
                    }
                }
                val extra = extraSeasons.firstOrNull { it.number == selectedExtra }
                if (state.showExtras && selectedExtra == null) {
                    item(key = "extras-top") { Spacer(Modifier.height(6.dp)) }
                    if (wide) items(state.extras.chunked(across), key = { "extras:" + it.first().id }) { row ->
                        EpisodeCards(row, across) { x, place ->
                            EpisodeCard(x, app.api, place, onClick = { scope.launch { playItem(context, x) } }, onDownload = { download(listOf(x)) }, onMarkWatched = { on -> scope.launch { app.markWatched(x.id, on) } })
                        }
                    }
                    else items(state.extras, key = { "extra:" + it.id }) { x ->
                        PhoneEpisodeRow(
                            x, app.api,
                            onClick = { scope.launch { playItem(context, x) } },
                            onDownload = { download(listOf(x)) },
                            onMarkWatched = { on -> scope.launch { app.markWatched(x.id, on) } },
                        )
                    }
                } else if (extra != null && tmdbId != null) {
                    item(key = "extra-season") {
                        Column {
                            Text(
                                listOfNotNull(extra.episodes.takeIf { it > 0 }?.let { "$it episodes" }, extra.airDate?.take(4)).joinToString("  ·  ").ifEmpty { "Season ${extra.number}" },
                                fontSize = 13.sp, color = RoxyColors.muted, modifier = Modifier.padding(horizontal = PhonePad, vertical = 4.dp),
                            )
                            RequestSeasonRow(tmdbId, extra.number, "Season ${extra.number}")
                        }
                    }
                } else {
                    if (state.episodesError != null && !state.episodesLoading) {
                        // The list could not be read: said, with Try again (not "no episodes").
                        item(key = "eps-error") {
                            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 8.dp).background(RoxyColors.surfaceHigh, RoundedCornerShape(6.dp)).padding(12.dp)) {
                                Text("Couldn't load the episodes.", fontSize = 14.sp, color = RoxyColors.onBackground)
                                Text(state.episodesError.orEmpty(), fontSize = 12.sp, color = RoxyColors.muted, modifier = Modifier.padding(top = 2.dp))
                                Text("Try again", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = ShowsColors.accent, modifier = Modifier.padding(top = 6.dp).clickable { vm.retryEpisodes() }.padding(vertical = 4.dp))
                            }
                        }
                    } else if (state.episodesLoading && state.episodes.isEmpty()) {
                        // On their way (a season picked, a retry): rows of shimmer, not a blank.
                        items(if (wide) 2 else 3, key = { "eps-skeleton-$it" }) { if (wide) EpisodeCardsWaiting(across) else EpisodeRowSkeleton() }
                    } else if (!state.episodesLoading && !state.loading && state.episodes.isEmpty() && !state.episodesIncomplete) {
                        item(key = "eps-empty") { Text("No episodes in this season.", color = RoxyColors.muted, modifier = Modifier.padding(PhonePad)) }
                    } else if (state.episodes.isNotEmpty() && state.episodes.none { it.isPlayable }) {
                        // Nothing on disk for this season (provider placeholders only): offer to request it.
                        val seasonNumber = state.seasons.getOrNull(state.selectedSeason)?.indexAired
                        if (tmdbId != null && seasonNumber != null) item(key = "season-request") { RequestSeasonRow(tmdbId, seasonNumber, seasonLabel) }
                    }
                    // Part of the list did not load (episodeRows): said, with a retry, rather
                    // than the rows passing for the whole season.
                    if (state.episodesIncomplete && !state.episodesLoading) item(key = "eps-incomplete") {
                        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 8.dp).background(RoxyColors.surfaceHigh, RoundedCornerShape(6.dp)).padding(12.dp)) {
                            Text("Some episodes could not be loaded (${state.episodes.size} of ${state.episodesExpected}).", fontSize = 14.sp, color = RoxyColors.onBackground)
                            Text("Try again", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = ShowsColors.accent, modifier = Modifier.padding(top = 6.dp).clickable { vm.retryEpisodes() }.padding(vertical = 4.dp))
                        }
                    }
                    if (wide) items(state.episodes.chunked(across), key = ::episodesKey) { row ->
                        EpisodeCards(row, across) { ep, place ->
                            EpisodeCard(
                                ep, app.api, place,
                                onClick = { if (ep.isPlayable) onOpenEpisode(ep) },
                                onDownload = { download(listOf(ep)) },
                                onMarkWatched = { on -> scope.launch { app.markWatched(ep.id, on) } },
                                number = state.rowNumber(ep),
                            )
                        }
                    }
                    else items(state.episodes, key = { it.id }) { ep ->
                        PhoneEpisodeRow(
                            ep, app.api,
                            onClick = { if (ep.isPlayable) onOpenEpisode(ep) },
                            onDownload = { download(listOf(ep)) },
                            onMarkWatched = { on -> scope.launch { app.markWatched(ep.id, on) } },
                            number = state.rowNumber(ep),
                        )
                    }
                }
            }
        }
    }
}

/** Crunchyroll's tab strip: bold labels, a brand-colour underline under the open one, a hairline across. */
@Composable
fun SectionTabs(tabs: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    // The grey divider runs under the tabs and the blue underline sits on it, not above it.
    Box(modifier = modifier.fillMaxWidth()) {
        Box(modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(1.dp).background(RoxyColors.surfaceHigh))
        // (Scrolls where they do not fit, large text on a small screen: "Downloads" stood in a column of its letters.)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = PhonePad)) {
            tabs.forEachIndexed { i, tab ->
                val on = i == selected
                Column(modifier = Modifier.width(IntrinsicSize.Max).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(i) }.padding(end = if (tight()) 18.dp else 28.dp)) {
                    Text(tab, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = if (on) RoxyColors.onBackground else RoxyColors.muted, maxLines = 1, softWrap = false, modifier = Modifier.padding(vertical = 10.dp))
                    Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(if (on) ShowsColors.accent else Color.Transparent))
                }
            }
        }
    }
}

/** The season list has not been read yet (a page opened from a card shows its header at once). */
internal fun seasonsPending(state: SeriesUiState): Boolean = state.loading && state.seasons.isEmpty()

/**
 * The season selector's name. Null while the season list is still being read: the page
 * used to say "Episodes" (its word for a show without seasons) and then "Season 1".
 */
internal fun seriesSeasonLabel(state: SeriesUiState, selectedExtra: Int?): String? = when {
    selectedExtra != null -> "Season $selectedExtra"
    state.showExtras -> "Extras"
    seasonsPending(state) -> null
    state.seasons.isEmpty() -> "Episodes"
    else -> state.seasons[state.selectedSeason.coerceIn(0, state.seasons.lastIndex)].let { it.title.ifEmpty { "Season ${it.indexAired ?: state.selectedSeason + 1}" } }
}

/** "Download all" is not known yet (it depends on the episodes): its place is held. */
internal fun downloadAllPending(state: SeriesUiState, selectedExtra: Int?): Boolean =
    selectedExtra == null && !state.showExtras && state.episodes.isEmpty() && state.episodesError == null && (state.episodesLoading || seasonsPending(state))

/**
 * Play's words. Null while they are not final: the server has not said what comes next
 * (or there is nothing to go by yet) and the page is still loading. The button used to
 * say "Play" and then "Start watching S01E01".
 */
internal fun seriesPlayLabel(state: SeriesUiState, next: Item?): String? = when {
    (next == null || !state.upNextKnown) && (state.loading || state.episodesLoading) -> null
    next == null -> "Nothing to play yet"
    (next.userData?.positionMs ?: 0) > 0 -> "Resume ${next.episodeCode}"
    else -> "Start watching ${next.episodeCode}".trim()
}

/** Full-width season selector under the tabs: the name with a caret opens [menu]; [trailing] sits at the right end. A null [label] is a placeholder of the same height. */
@Composable
internal fun SeasonRow(label: String?, onOpen: () -> Unit, trailing: @Composable () -> Unit) {
    // Solid, like the tab strip: the pinned banner must not show through it.
    Column(modifier = Modifier.background(RoxyColors.background)) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad), verticalAlignment = Alignment.CenterVertically) {
            // The name takes what [trailing] leaves and is cut with an ellipsis: a film's long
            // name ("Rascal Does Not Dream of a Dreaming Girl") used to take the whole row and
            // squeeze "Download all" into a column of single letters.
            Box(Modifier.weight(1f)) {
                if (label == null) Box(Modifier.height(48.dp), contentAlignment = Alignment.CenterStart) { BoneLine(width = 96.dp, height = 16.dp, modifier = Modifier.testTag("season-name-pending")) }
                else Row(
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onOpen).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = "Choose season", tint = RoxyColors.onBackground)
                }
            }
            trailing()
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(RoxyColors.surfaceHigh))
    }
}

/**
 * Height of the banner at the top of a title page, on a screen [screen] high: what a phone of
 * today has room for. On a low one (16:9) it is lower, or a film's Play lay under the fold.
 * (In steps: the pictures are also asked for before the page is drawn, by PhonePages, from a
 * height that may or may not have the system's bars in it.)
 */
internal fun bannerHeight(screen: Dp): Dp = if (screen >= 680.dp) 520.dp else if (screen >= 480.dp) 420.dp else 320.dp

@Composable
internal fun bannerHeight(): Dp = bannerHeight(LocalConfiguration.current.screenHeightDp.dp)

/**
 * Crunchyroll's title page frame: the scrolling content, a pinned back button over the
 * banner, and the Play / Resume pill with the bookmark always sitting at the bottom.
 * [content] receives the bottom inset the list must leave for that bar.
 */
@Composable
fun TitlePageScaffold(
    item: Item,
    api: RoxyApi,
    listState: LazyListState,
    onBack: () -> Unit,
    /** Null while the words are not final (see [seriesPlayLabel]). */
    playLabel: String?,
    onPlay: () -> Unit,
    onSaved: () -> Unit,
    /** The three-dot menu's "Mark … as watched / unwatched"; null hides the menu. */
    onMarkWatched: ((Boolean) -> Unit)? = null,
    markAll: Boolean = true,
    /** After the admin picked new art: reload so the page shows it. */
    onArtChanged: () -> Unit = {},
    /** False: the page has its buttons in itself (a film's), and nothing stands at its foot. (A [TitleWide] page's are beside its picture; once they are scrolled away, Play is in the strip.) */
    bar: Boolean = true,
    content: @Composable (bottomInset: Dp) -> Unit,
) {
    val isAdmin = RoxyApp.get(LocalContext.current).prefs.session.collectAsStateWithLifecycle().value.isAdmin
    var pickArt by remember { mutableStateOf<String?>(null) } // "backdrop" | "poster" | "logo" | "hero"
    val cache = RoxyApp.get(LocalContext.current).items
    // New art: every list that showed the old URL refetches on its next resume.
    pickArt?.let { type -> ArtPickerDialog(item, type, onDismiss = { pickArt = null }, onChanged = { cache.touch(); onArtChanged() }) }
    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val barHeight = 44.dp + 24.dp
    val wide = titleWide()
    // The strip is clear over the banner and only goes solid as the picture itself goes
    // black (it fades into it); the name fades in once the logo block has scrolled under it.
    val density = LocalDensity.current
    // The strip stays clear (over the banner's top fade) until the logo reaches it, then
    // goes solid over a short scroll, just before the name fades in (Crunchyroll's).
    val banner = if (wide) titleWideHeight() else bannerHeight()
    val titleFromPx = with(density) { (banner - LogoOverlap + 30.dp).toPx() }
    val stripPx = with(density) { (if (wide) 44.dp else 70.dp).toPx() }
    val stripFromPx = if (wide) 0f else titleFromPx - stripPx // (a wide page's words begin right under the strip)
    val headerAlpha by remember(stripFromPx, stripPx) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f else ((listState.firstVisibleItemScrollOffset - stripFromPx) / stripPx).coerceIn(0f, 1f)
        }
    }
    val titleOverPx = with(density) { 70.dp.toPx() }
    val titleAlpha by remember(titleFromPx, titleOverPx) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f else ((listState.firstVisibleItemScrollOffset - titleFromPx) / titleOverPx).coerceIn(0f, 1f)
        }
    }
    val headPx = with(density) { (banner - HeaderRow).toPx() }
    val playAway by remember(headPx) { derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > headPx } }
    Box(modifier = Modifier.fillMaxSize()) {
        content((if (bar && !wide) barHeight else 0.dp) + navInset + 8.dp)
        // Crunchyroll's header: a plain white X at the left, Cast and the three-dot menu
        // at the right, over the banner's top fade; the strip turns solid once scrolled.
        // A short fade under the solid strip, so text slides under it instead of being cut.
        Box(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(top = HeaderRow).height(18.dp).alpha(headerAlpha)
            .background(Brush.verticalGradient(0f to RoxyColors.background, 1f to Color.Transparent)))
        Row(
            // Its touches are its own (takesTouches): a press beside its buttons went through to the page scrolled under it.
            modifier = Modifier.fillMaxWidth().background(RoxyColors.background.copy(alpha = headerAlpha)).statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp).takesTouches(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeaderIcon(Icons.Filled.Close, "Close", onClick = onBack)
            // The name takes the strip over once the banner (which carries the logo) is gone.
            Text(
                item.title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 6.dp).alpha(titleAlpha),
            )
            if (wide && playAway && playLabel != null) PlayButton(playLabel, modifier = Modifier.padding(end = 8.dp).testTag("strip-play"), height = 36.dp, pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent, onClick = onPlay)
            Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) { CastIcon() }
            if (onMarkWatched != null) {
                Box {
                    var open by remember { mutableStateOf(false) }
                    HeaderIcon(Icons.Filled.MoreVert, "More", onClick = { open = true })
                    PageMenu(expanded = open, onDismissRequest = { open = false }) {
                        val what = if (markAll) "all" else "movie"
                        DropdownMenuItem(text = { Text("Mark $what as watched", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Check, null, tint = Color.White) }, onClick = { open = false; onMarkWatched(true) })
                        DropdownMenuItem(text = { Text("Mark $what as unwatched", color = Color.White) }, leadingIcon = { Icon(Icons.Outlined.RemoveDone, null, tint = Color.White) }, onClick = { open = false; onMarkWatched(false) })
                        if (isAdmin) {
                            val app = RoxyApp.get(LocalContext.current)
                            // Admin only: fix the match, or type the details (custom shows).
                            DropdownMenuItem(text = { Text("Identify", color = Color.White) }, leadingIcon = { Icon(Icons.Outlined.ManageSearch, null, tint = Color.White) }, onClick = { open = false; app.openTitleAdmin?.invoke(item, "identify") })
                            DropdownMenuItem(text = { Text("Edit details", color = Color.White) }, leadingIcon = { Icon(Icons.Filled.Edit, null, tint = Color.White) }, onClick = { open = false; app.openTitleAdmin?.invoke(item, "edit") })
                            // Admin only: swap the art for any the providers hold (TMDB, fanart.tv).
                            ArtChoices.forEach { (words, type) ->
                                DropdownMenuItem(text = { Text(words, color = Color.White) }, leadingIcon = { Icon(Icons.Outlined.Image, null, tint = Color.White) }, onClick = { open = false; pickArt = type })
                            }
                        }
                    }
                }
            }
        }
        // Sticky actions: the same pill + bookmark as the hero, on a dark pane over the list.
        if (bar && !wide) Box(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(0f to Color.Transparent, 0.35f to RoxyColors.background.copy(alpha = 0.96f), 1f to RoxyColors.background))
                .navigationBarsPadding().padding(start = PhonePad, end = PhonePad, top = 24.dp, bottom = 12.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            PlayAndSaveRow(playLabel, item, api, onPlay = onPlay, onSaved = onSaved)
        }
    }
}

/**
 * The title menu's art entries (admins), each opening [ArtPickerDialog] for its kind. The
 * vertical banner ("hero") is the picture the phone's banners take ([PhoneBanner]); it
 * was "Home banner" while only Home's carousel took it.
 */
internal val ArtChoices = listOf("Change banner" to "backdrop", "Change poster" to "poster", "Change logo" to "logo", "Change vertical banner" to "hero")

/** The quiet white the facts, genres and year share; the star rating is a shade brighter. */
val FactsGrey = Color.White.copy(alpha = 0.72f)

/** Crunchyroll's age badge: short label on a grey block. */
@Composable
internal fun AgePill(text: String, small: Boolean = false) {
    Box(modifier = Modifier.clip(RoundedCornerShape(3.dp)).background(Color(0xFF4A4A52)).padding(horizontal = if (small) 5.dp else 6.dp, vertical = if (small) 1.dp else 2.dp)) {
        // Tight line height: the theme's tall default made the block taller than the text beside it.
        Text(text, fontSize = if (small) 10.sp else 11.sp, lineHeight = if (small) 12.sp else 13.sp, fontWeight = FontWeight.Bold, color = Color.White, letterSpacing = 0.5.sp)
    }
}

/**
 * The rating as the board issued it (TV-Y7, TV-14, PG-13), not folded into short badges:
 * "ALL" for TV-Y7 claimed a 7+ show was for everyone. Only spelling is tidied.
 */
internal fun ageLabel(rating: String): String {
    val r = rating.trim().uppercase().removePrefix("US-")
    return when {
        r == "PG13" -> "PG-13"
        r == "NC17" -> "NC-17"
        r.startsWith("TV") || r in setOf("G", "PG", "PG-13", "R", "NC-17", "NR") -> r
        else -> rating.trim()
    }
}

/** A 44 dp white glyph for the title page header (no circle behind it, like Crunchyroll's). */
@Composable
internal fun HeaderIcon(icon: ImageVector, description: String, tint: Color = Color.White, onClick: (() -> Unit)? = null) {
    Icon(
        icon, contentDescription = description, tint = tint,
        modifier = Modifier.size(44.dp).clip(CircleShape).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(10.dp),
    )
}

/** The header strip's height below the status bar: the X, Cast and menu row. */
internal val HeaderRow = 52.dp

/**
 * Full-bleed key art starting just above the X, with the status bar black above it and a
 * short fade at its top edge: the title's vertical banner, else its backdrop cropped tall
 * ([PhoneBanner], the phone's one rule for banners). Pinned where it is while the page
 * scrolls over it, dimming to black on the way, like Crunchyroll's: the content brings its
 * own fade (see [TitleInfo]), so nothing bright is ever under the text. The logo is not
 * here; it scrolls with the content.
 */
@Composable
fun TitleBanner(item: Item, api: RoxyApi, listState: LazyListState) {
    // Start from whichever rendition of this art a list already loaded (Home's slide, the
    // card's poster), so the banner is never a grey box mid-slide.
    val wide = PhoneBanner.wide(LocalConfiguration.current.screenWidthDp, bannerHeight().value.toInt())
    TitleBannerArt(item.title, listState, warm = PhoneBanner.warm(api, item, wide)) { w, h -> PhoneBanner.of(api, item, w, h) }
}

/**
 * [TitleBanner]'s frame around any picture: [pick] is handed the banner's size in px and
 * names the picture at the width it is drawn. Discover's title pages pass TMDB's art (its
 * vertical banner the server keeps, else TMDB's backdrop; nothing is saved).
 */
@Composable
fun TitleBannerArt(title: String, listState: LazyListState, warm: String? = null, pick: (boxW: Int, boxH: Int) -> String?) {
    val top = (WindowInsets.statusBars.asPaddingValues().calculateTopPadding() - 6.dp).coerceAtLeast(0.dp)
    PinnedBanner(listState, top) {
        // The box is the banner's own (the screen's width, [bannerHeight]): known before the
        // first picture is asked for, so it is asked for once, at its drawn width.
        BoxWithConstraints(modifier = Modifier.fillMaxSize().testTag("title-banner")) {
            RoxyImage(pick(constraints.maxWidth, constraints.maxHeight), title, modifier = Modifier.fillMaxSize(), placeholderTextSize = 16, placeholderKey = warm)
        }
        // A short fade from the black status bar into the art, which the X and icons sit on.
        val fadePx = with(LocalDensity.current) { (HeaderRow + 40.dp).toPx() }
        Box(modifier = Modifier.matchParentSize().background(Brush.verticalGradient(colorStops = arrayOf(0f to Color.Black, 0.35f to Color(0x99000000), 1f to Color.Transparent), startY = 0f, endY = fadePx)))
    }
}

/**
 * A title page's picture, the first item of its list: it stays where it is and darkens
 * steadily as the page slides up over it (Crunchyroll's), nearly black by the time the
 * logo reaches the header.
 *
 * The page slides over it, so whatever in the list does not paint its own ground lets it
 * through: the title block under it is solid, the rows after that are not (a film's own
 * row, episodes, headings), and on a page with a short title block they reached the
 * picture while it was still half there. So the picture ends at the title block's foot
 * ([bannerFoot]): nothing under that block has it behind it, whatever the row.
 */
@Composable
internal fun PinnedBanner(listState: LazyListState, top: Dp = 0.dp, content: @Composable BoxScope.() -> Unit) {
    val height = bannerHeight()
    val heightPx = with(LocalDensity.current) { height.toPx() }
    val topPx = with(LocalDensity.current) { top.toPx() }
    Box(
        modifier = Modifier.fillMaxWidth().padding(top = top).height(height).graphicsLayer {
            val off = if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset.toFloat() else heightPx
            translationY = off
            // Gone by the time the header turns solid (the logo reaching it).
            alpha = (1f - off / (heightPx - LogoOverlap.toPx() + 30.dp.toPx())).coerceIn(0f, 1f)
        }.drawWithContent {
            val foot = bannerFoot(listState)?.let { it - topPx }
            if (foot == null || foot >= size.height) drawContent()
            else if (foot > 0f) clipRect(bottom = foot) { this@drawWithContent.drawContent() }
        },
        content = content,
    )
}

/**
 * Where the title block (the item after the picture) ends, in the list's own measure;
 * null when it is not on screen. The picture is pinned to the list's top while it is the
 * first item, so this is also where it is cut off.
 */
internal fun bannerFoot(listState: LazyListState): Float? {
    if (listState.firstVisibleItemIndex != 0) return null
    val block = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 1 } ?: return null
    return (block.offset + block.size).toFloat()
}

/** The title block has nothing to say yet: the page is being read and the card that opened it carried only a name. */
internal fun titleInfoPending(item: Item, pending: Boolean): Boolean =
    pending && item.overview.isNullOrBlank() && item.genres.isEmpty() && item.communityRating == null && item.officialRating == null

/** A show's season count in TheTVDB's numbering as last read, by series id. */
internal val seasonCounts = tv.roxy.tv.ui.detail.PageMemory<Int>(200)

/** How far the logo block (and its fade) reaches up over the banner. */
internal val LogoOverlap = 230.dp

/**
 * Reports a shorter height than the content and places it that much higher, so a list
 * item can sit over the foot of the one above it (the logo over the banner's fade).
 */
private fun Modifier.pullUp(by: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val up = by.roundToPx()
    layout(placeable.width, (placeable.height - up).coerceAtLeast(0)) { placeable.placeRelative(0, -up) }
}

/**
 * The title block under (and reaching into) the banner, Crunchyroll's order: the logo
 * (or name) on the banner's faded foot with "14+  Dub | Sub", the year and the season
 * count under it; then the star rating on its own line ("★ 3.8 (4K)"), the genres, the
 * synopsis (tap to expand) and
 * "More details".
 */
@Composable
fun TitleInfo(item: Item, api: RoxyApi, badge: String?, seasons: Int = 0, extra: String? = null, pending: Boolean = false, onMoreDetails: (() -> Unit)? = null) {
    TitleLogoColumn(logo = titleLogo(api, item), title = item.title) {
        // Opened with only a name to go by (a link, a suggestion's card) and not read yet:
        // the lines' places are held, so they do not appear from nothing under the logo.
        if (titleInfoPending(item, pending)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.testTag("title-info-pending")) {
                BoneLine(width = 190.dp, height = 13.dp, modifier = Modifier.padding(top = 10.dp))
                BoneLine(width = 84.dp, height = 13.dp, modifier = Modifier.padding(top = 11.dp))
                BoneLine(width = 170.dp, height = 13.dp, modifier = Modifier.padding(top = 11.dp))
                Spacer(Modifier.height(20.dp))
                repeat(3) { BoneLine(width = if (it == 2) 220.dp else 320.dp, height = 12.dp, modifier = Modifier.padding(top = 8.dp)) }
                Spacer(Modifier.height(38.dp))
            }
            return@TitleLogoColumn
        }
        FactsLine(
            age = item.officialRating?.let { ageLabel(it) },
            audio = badge,
            facts = listOfNotNull(
                (item.year ?: item.premiered?.take(4)?.toIntOrNull())?.toString(),
                seasons.takeIf { it > 0 }?.let { if (it == 1) "1 Season" else "$it Seasons" },
                extra,
            ),
        )
        RatingLine(item.communityRating, item.ratingCount)
        val genres = item.genres.take(3).joinToString(", ")
        if (genres.isNotEmpty()) Text(genres, fontSize = 13.sp, color = FactsGrey, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        item.overview?.takeIf { it.isNotBlank() }?.let {
            Text(
                it, fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.onBackground.copy(alpha = 0.9f), textAlign = TextAlign.Center,
                maxLines = 3, overflow = TextOverflow.Ellipsis, // the whole text is on "More details"
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            )
        }
        // Crunchyroll's "More details": a centred link in the brand colour, not a button.
        if (onMoreDetails != null) {
            Text(
                "More details", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent,
                modifier = Modifier.padding(top = 10.dp).clickable(onClick = onMoreDetails).padding(vertical = 4.dp, horizontal = 8.dp),
            )
        }
    }
}

/** The box a title page's logo stands in: this much of the page's width, and this high. */
private const val LOGO_ACROSS = 0.7f
private val LogoTall = 84.dp

/** That box on this [screen], in px. */
internal fun titleLogoBox(screen: android.util.DisplayMetrics): Pair<Int, Int> =
    if (TitleWide.on(minOf(screen.widthPixels, screen.heightPixels) / screen.density)) (TitleWide.LogoWide.value * screen.density).roundToInt() to (TitleWide.LogoTall.value * screen.density).roundToInt()
    else ((screen.widthPixels - 2 * PhonePad.value * screen.density) * LOGO_ACROSS).roundToInt() to (LogoTall.value * screen.density).roundToInt()

/** A library title's logo as its page asks for it: no larger than it is drawn. */
@Composable
internal fun titleLogo(api: RoxyApi, item: Item): String? {
    val (w, h) = titleLogoBox(androidx.compose.ui.platform.LocalContext.current.resources.displayMetrics)
    return api.imageUrl(item, "logo", w, h)
}

/**
 * The logo (or name) on the banner's faded foot with the audio badge under it, then
 * [content] on solid black. Shared by the library and Discover title pages.
 */
@Composable
fun TitleLogoColumn(logo: String?, title: String, badge: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().pullUp(LogoOverlap), horizontalAlignment = Alignment.CenterHorizontally) {
        // The fade belongs to the content, not the picture: transparent at the top, black
        // by the logo's foot, so it rides up with the logo and the "14+" line below it is
        // always on solid black.
        Column(
            modifier = Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(0f to Color.Transparent, 0.42f to RoxyColors.background.copy(alpha = 0.75f), 0.62f to RoxyColors.background, 1f to RoxyColors.background))
                .padding(horizontal = PhonePad).padding(top = 120.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (logo != null) {
                AsyncImage(model = logo, contentDescription = title, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth(LOGO_ACROSS).heightIn(max = LogoTall).testTag("title-logo"))
            } else {
                Text(title, fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, textAlign = TextAlign.Center)
            }
            if (badge != null) Text(badge, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.9f), modifier = Modifier.padding(top = 14.dp))
        }
        // Solid from here down: the pinned picture is still fading behind the page, and
        // only the gradient above the logo is meant to show it.
        Box(modifier = Modifier.fillMaxWidth().background(RoxyColors.background).padding(horizontal = PhonePad), contentAlignment = Alignment.TopCenter) {
            Column(modifier = Modifier.widthIn(max = Across.Measure).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, content = content)
        }
    }
}

/** Title page while it loads: banner, centred title lines and three episode rows as shimmer. */
@Composable
fun DetailSkeleton(onBack: () -> Unit) {
    if (titleWide()) return WideSkeleton(onBack)
    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Bone(Modifier.fillMaxWidth().height(bannerHeight()), shape = RoundedCornerShape(0.dp))
            BackCircle(onBack, modifier = Modifier.statusBarsPadding().padding(12.dp))
        }
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad), horizontalAlignment = Alignment.CenterHorizontally) {
            BoneLine(width = 240.dp, height = 22.dp, modifier = Modifier.padding(top = 4.dp))
            BoneLine(width = 200.dp, height = 12.dp, modifier = Modifier.padding(top = 12.dp))
            BoneLine(width = 80.dp, height = 12.dp, modifier = Modifier.padding(top = 10.dp))
            BoneLine(width = 320.dp, height = 12.dp, modifier = Modifier.padding(top = 18.dp))
            BoneLine(width = 300.dp, height = 12.dp, modifier = Modifier.padding(top = 6.dp))
            BoneLine(width = 220.dp, height = 12.dp, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(24.dp))
        repeat(2) { EpisodeRowSkeleton() }
    }
}

@Composable
private fun EpisodeRowSkeleton() {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Bone(Modifier.width(episodeThumb()).aspectRatio(16f / 9f), shape = RoundedCornerShape(4.dp))
            Column(Modifier.weight(1f)) { Bone(Modifier.fillMaxWidth(0.9f).height(14.dp), shape = RoundedCornerShape(4.dp)); BoneLine(width = 60.dp, height = 11.dp, modifier = Modifier.padding(top = 8.dp)) }
        }
    }
}

/** Netflix's episode row: thumb with a play badge, "N. Title", runtime and a watched tick, the download control, then the synopsis. */
@Composable
internal fun PhoneEpisodeRow(
    ep: Item, api: RoxyApi, onClick: () -> Unit, onDownload: () -> Unit, onMarkWatched: (Boolean) -> Unit, number: Int? = ep.indexAired ?: ep.indexAbsolute,
    /** What the row says instead of "3. Its name", where the season is not over it. */
    name: String? = null,
) {
    val thumbWidth = episodeThumb()
    val placeholder = !ep.isPlayable
    Column(
        modifier = Modifier.fillMaxWidth().clickable(enabled = !placeholder, onClick = onClick).padding(horizontal = PhonePad, vertical = 10.dp).alpha(if (placeholder) 0.45f else 1f),
    ) {
        // Crunchyroll's row: the name with the audio, download and menu line just under it,
        // centred on the thumbnail; no synopsis in the list.
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            EpisodeStill(ep, api, thumbWidth, mark = 34.dp)
            // The name and the audio/download line as one block, centred on the thumbnail
            // (Crunchyroll's), rather than the name at the top and the line at the bottom.
            EpisodeWords(ep, api, number, onDownload, onMarkWatched, modifier = Modifier.weight(1f).heightIn(min = thumbWidth * 9f / 16f), name = name)
        }
    }
}

/** An episode's picture [width] wide: play or watch again ([mark] large), how far it was watched, and its length. */
@Composable
internal fun EpisodeStill(ep: Item, api: RoxyApi, width: Dp, mark: Dp) {
    val watched = ep.isWatched
    val positionMs = ep.userData?.positionMs ?: 0L
    val runtimeMs = ep.runtimeMs ?: 0L
    // Crunchyroll's thumbnail tag: the length, "7m left" once started, "Watched" when done.
    val tag = when {
        watched -> "Watched"
        positionMs > 0 && runtimeMs > positionMs -> "${((runtimeMs - positionMs) / 60000L + 1).coerceAtLeast(1)}m left"
        else -> ep.runtimeMinutes?.let { "${it}m" }
    }
    Box(modifier = Modifier.width(width).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp)).background(RoxyColors.surfaceHigh)) {
        RoxyImage(api.imageUrl(ep, "thumb", widthPx(width)) ?: api.imageUrl(ep, "backdrop", widthPx(width)), ep.episodeCode.ifEmpty { ep.title }, modifier = Modifier.fillMaxSize().alpha(if (watched) 0.45f else 1f), placeholderTextSize = 12)
        if (ep.isPlayable) {
            if (watched) ReplayBadge(size = mark, modifier = Modifier.align(Alignment.Center)) else PlayBadge(size = mark, modifier = Modifier.align(Alignment.Center))
            if (!watched) ProgressBar(ep.progressFraction, modifier = Modifier.align(Alignment.BottomCenter))
            if (tag != null) ThumbTag(tag, modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp))
        }
    }
}

/** An episode's number and name, and under them why it cannot be played or its audio, the download and the menu. */
@Composable
internal fun EpisodeWords(ep: Item, api: RoxyApi, number: Int?, onDownload: () -> Unit, onMarkWatched: (Boolean) -> Unit, modifier: Modifier = Modifier, name: String? = null) {
    val placeholder = !ep.isPlayable
    val badge = when (ep.availability) {
        "missing" -> "Not in your library"
        "unaired" -> ep.airDate?.let { friendlyDate(it) }?.let { "Not released · $it" } ?: "Not released yet"
        else -> null
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.Center) {
        Text(name ?: ((number?.let { "$it. " } ?: "") + ep.title), fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = RoxyColors.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val sub = listOfNotNull(
            badge,
            if (placeholder && ep.availability == "missing") ep.airDate?.let { friendlyDate(it) }?.let { "Aired $it" } else null,
        ).joinToString("  ·  ")
        if (sub.isNotEmpty()) Text(sub, fontSize = 12.sp, color = RoxyColors.muted, modifier = Modifier.padding(top = 3.dp))
        if (!placeholder) {
            Spacer(Modifier.height(2.dp))
            // Crunchyroll's line: the audio ("Dub | Sub") at the left, the download and
            // the menu at the right, all on one centre line.
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(rowAudioLabel(ep) ?: "", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                DownloadButton(ep, onDownload = onDownload, size = 24.dp)
                EpisodeMenu(ep, api, onMarkWatched = onMarkWatched)
            }
        }
    }
}

/** Small translucent label in a thumbnail's corner ("24m", "7m left", "Watched"). */
@Composable
private fun ThumbTag(text: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.clip(RoundedCornerShape(3.dp)).background(Color(0xB3000000)).padding(horizontal = 5.dp, vertical = 2.dp)) {
        Text(text, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** The play badge's twin for a watched episode: a replay arrow. */
@Composable
private fun ReplayBadge(size: Dp, modifier: Modifier = Modifier) {
    Box(modifier = modifier.size(size).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Replay, contentDescription = "Watch again", tint = Color.White, modifier = Modifier.size(size * 0.6f))
    }
}

/**
 * The three dots on an episode: mark it watched or unwatched, and the file's facts
 * (codec, resolution, tracks, size), since episodes come from different releases.
 */
@Composable
internal fun EpisodeMenu(ep: Item, api: RoxyApi, onMarkWatched: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    Box(modifier) {
        Icon(Icons.Filled.MoreHoriz, contentDescription = "More", tint = RoxyColors.onBackground.copy(alpha = 0.85f), modifier = Modifier.size(36.dp).clip(CircleShape).clickable { open = true }.padding(6.dp))
        PageMenu(expanded = open, onDismissRequest = { open = false }) {
            val watched = ep.isWatched // a rewatch under way is in progress, not watched
            DropdownMenuItem(
                text = { Text(if (watched) "Mark as unwatched" else "Mark as watched", color = Color.White) },
                leadingIcon = { Icon(if (watched) Icons.Outlined.RemoveDone else Icons.Filled.Check, null, tint = Color.White) },
                onClick = { open = false; onMarkWatched(!watched) },
            )
            DropdownMenuItem(text = { Text("File info", color = Color.White) }, leadingIcon = { Icon(Icons.Outlined.Info, null, tint = Color.White) }, onClick = { open = false; info = true })
        }
    }
    if (info) {
        // On the player's page a video plays under it: see [ClosedForPip].
        ClosedForPip { info = false }
        EpisodeInfoDialog(ep, api) { info = false }
    }
}

@Composable
internal fun EpisodeInfoDialog(ep: Item, api: RoxyApi, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = RoxyColors.surfaceHigh, titleContentColor = RoxyColors.onBackground, textContentColor = RoxyColors.onBackground,
        title = { Text(listOfNotNull(ep.episodeCode.takeIf { it.isNotEmpty() }, ep.title.takeIf { it.isNotBlank() }).joinToString("  ·  "), fontSize = 17.sp) },
        text = {
            TellsWhenUnfocused()
            EpisodeInfoBody(ep, api)
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = Color.White) } },
    )
}

/**
 * What File info says of an episode. A list may hand over an episode without its file (the
 * player page's Next Episode row did): it asks for the episode then, as the TV's File
 * info does, rather than show "? 8-bit 0x0" and "none" for a file that is fine.
 *
 * Apart from the dialog it is shown in, so that a test can hold it: under Robolectric a
 * dialog's own window does not reliably draw again after its first picture (only in the
 * first test of a JVM that opens one), and the test of "the ask failed" went red on CI
 * whenever another dialog had been tested before it.
 */
@Composable
internal fun EpisodeInfoBody(ep: Item, api: RoxyApi) {
    var item by remember(ep.id) { mutableStateOf(ep) }
    var failed by remember(ep.id) { mutableStateOf(false) }
    LaunchedEffect(ep.id) {
        if (ep.mediaSources.isEmpty()) runCatching { api.item(ep.id) }.onSuccess { item = it }.onFailure { failed = true }
    }
    val src = item.primarySource
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            item.mediaSources.isNotEmpty() -> {
                val e = with(api) { item.toEpisode() }
                InfoLine("Video", e.videoLine)
                InfoLine("Tracks", e.tracksLine)
                InfoLine("Size", src?.size?.takeIf { it > 0 }?.let { formatBytes(it) })
                InfoLine("Container", src?.container)
                val flags = listOfNotNull(if (e.isHi10p) "Hi10P" else null, if (e.hasAss) "ASS subtitles" else null).joinToString(", ")
                if (flags.isNotEmpty()) InfoLine("Notes", flags)
            }
            failed -> Text("Couldn't load the file's details.", fontSize = 14.sp, color = RoxyColors.muted, modifier = Modifier.testTag("file-info-failed"))
            else -> Text("Loading…", fontSize = 14.sp, color = RoxyColors.muted, modifier = Modifier.testTag("file-info-loading"))
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Column {
        Text(label, fontSize = 11.sp, color = RoxyColors.muted)
        Text(value, fontSize = 13.sp, lineHeight = 18.sp, color = RoxyColors.onBackground, fontFamily = FontFamily.Monospace)
    }
}

/**
 * The library's twin of Discover's season request: a season the server knows about but
 * has no files for gets a Request row here, so nobody has to leave the show's page.
 * State comes from the same request list Discover shows.
 */
@Composable
private fun RequestSeasonRow(tmdbId: Int, season: Int, label: String) {
    val app = RoxyApp.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    var requested by remember(tmdbId, season) { mutableStateOf<Boolean?>(null) }
    var enabled by remember(tmdbId) { mutableStateOf(true) }
    var setupPrompt by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // The request's own status: "approval" waits for an admin; failed / declined can be asked again.
    var status by remember(tmdbId, season) { mutableStateOf<String?>(null) }
    // Announced but not aired: "requested" means Sonarr grabs it when it airs, not now.
    var notOut by remember(tmdbId, season) { mutableStateOf<String?>(null) }
    fun take(r: tv.roxy.tv.api.RequestRow?) {
        status = r?.status
        val dead = r?.status == "failed" || r?.status == "declined"
        if (dead) { requested = false; error = r?.error?.takeIf { it.isNotBlank() }?.let { "Request ${r.status} · $it" } ?: "Request ${r?.status}" }
    }
    LaunchedEffect(tmdbId, season) {
        runCatching { app.api.discoverDetail("tv", tmdbId) }
            .onSuccess { d ->
                val sn = d.seasons.firstOrNull { it.number == season }
                requested = sn?.requested ?: false; enabled = d.requestsEnabled; if (requested == true) take(d.request)
                notOut = if (sn?.notOut == true) sn.airDate?.takeIf { it.length >= 10 }?.let { friendlyDate(it) }?.let { "Not out yet · airs $it" } ?: "Not out yet" else null
            }
            .onFailure { requested = false }
    }
    if (setupPrompt) RequestsSetupDialog("tv", onDismiss = { setupPrompt = false })
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = requested == false && !busy) {
            if (!enabled) { setupPrompt = true; return@clickable }
            busy = true
            error = null
            scope.launch {
                runCatching { app.api.discoverRequest("tv", tmdbId, listOf(season)) }
                    .onSuccess { r -> requested = true; take(r) }
                    .onFailure { t -> error = tv.roxy.tv.data.friendlyError(t) }
                busy = false
            }
        }.padding(horizontal = PhonePad, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val on = requested == true
        Icon(if (on) Icons.Outlined.Schedule else Icons.Outlined.AddCircleOutline, contentDescription = null, tint = if (on) RoxyColors.muted else ShowsColors.accent, modifier = Modifier.size(22.dp))
        Column(modifier = Modifier.padding(start = 10.dp)) {
            Text(
                when { requested == null -> "Checking…"; on -> "$label requested"; busy -> "Requesting…"; status == "failed" || status == "declined" -> "Request $label again"; else -> "Request $label" },
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (on) RoxyColors.muted else ShowsColors.accent,
            )
            Text(error ?: when { on && status == "approval" -> "Waiting for an admin to approve"; on && status == "pending" -> "Waiting for Sonarr"; on && notOut != null -> "$notOut · Sonarr grabs it when it airs"; on -> "Sonarr is fetching it"; !enabled -> "Not in your library · requests need Sonarr"; notOut != null -> "$notOut · request it to get it when it airs"; else -> "Not in your library yet" }, fontSize = 12.sp, color = if (error != null) RoxyColors.error else RoxyColors.muted)
        }
    }
}

