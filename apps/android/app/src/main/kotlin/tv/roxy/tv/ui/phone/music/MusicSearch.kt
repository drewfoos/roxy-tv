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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicApi
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicSearch
import tv.roxy.tv.ui.phone.Bone
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.TabHeader

/** What the search page shows under its field. */
sealed interface Found {
    /** Nothing asked for yet. */
    data object Nothing : Found
    data object Searching : Found
    data class Failed(val message: String) : Found
    data class Results(val words: String, val found: MusicSearch) : Found
}

/**
 * Searches the library as the words are typed. The server is asked once the typing has
 * rested for [restMs], not at every letter; an answer to words that have changed
 * meanwhile is not shown; words taken away again empty the page at once.
 */
class MusicSearchViewModel(private val music: MusicApi, private val restMs: Long = 250) : ViewModel() {
    private val _words = MutableStateFlow("")
    val words: StateFlow<String> = _words
    private val _found = MutableStateFlow<Found>(Found.Nothing)
    val found: StateFlow<Found> = _found
    private var job: Job? = null

    fun type(text: String) {
        if (text == _words.value) return
        _words.value = text
        search(rest = true)
    }

    /** Asks again for the words there are (the keyboard's search key, a retry): at once. */
    fun again() = search(rest = false)

    private fun search(rest: Boolean) {
        job?.cancel()
        val asked = _words.value.trim()
        if (asked.isEmpty()) {
            _found.value = Found.Nothing
            return
        }
        // The results of other words do not stand under these.
        if ((_found.value as? Found.Results)?.words != asked) _found.value = Found.Searching
        job = viewModelScope.launch {
            try {
                if (rest) delay(restMs)
                _found.value = Found.Results(asked, music.search(asked))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "music search")
                _found.value = Found.Failed(tv.roxy.tv.data.friendlyError(e, "the search"))
            }
        }
    }
}

/** The music side's Search: a field, and under it a few artists, albums and songs for the words in it. */
@Composable
fun MusicSearchPage(bottomInset: Dp, onOpenAlbum: (MusicAlbum) -> Unit, onOpenArtist: (MusicArtist) -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val vm: MusicSearchViewModel = viewModel { MusicSearchViewModel(app.api.music) }
    val words by vm.words.collectAsStateWithLifecycle()
    val found by vm.found.collectAsStateWithLifecycle()
    MusicSearchBody(words, found, bottomInset, onType = vm::type, onAgain = vm::again, onOpenAlbum = onOpenAlbum, onOpenArtist = onOpenArtist)
}

@Composable
internal fun MusicSearchBody(words: String, found: Found, bottomInset: Dp, onType: (String) -> Unit = {}, onAgain: () -> Unit = {}, onOpenAlbum: (MusicAlbum) -> Unit = {}, onOpenArtist: (MusicArtist) -> Unit = {}) {
    val look = LocalMusicLook.current
    val focus = LocalFocusManager.current
    MusicPage {
        Column(modifier = Modifier.fillMaxSize().imePadding()) {
            // The field stands in the bar itself, a pill lighter than the bar, as the reference's search box does (its bar
            // has no name beside it: the box is the head). On the page, under the bar, its fill was the page's own
            // near-black while nothing played, and it read as no box at all.
            MusicTopBar("Search", search = false) {
            Row(
                modifier = Modifier.weight(1f).padding(start = 2.dp).height(42.dp).clip(CircleShape).background(look.field).padding(start = 14.dp, end = 4.dp).testTag("music-search-box"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Search, contentDescription = null, tint = look.soft, modifier = Modifier.size(22.dp))
                Box(modifier = Modifier.weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                    if (words.isEmpty()) Text("Songs, artists, albums", fontSize = 16.sp, color = look.soft, maxLines = 1)
                    BasicTextField(
                        value = words, onValueChange = onType, singleLine = true,
                        textStyle = TextStyle(color = look.text, fontSize = 16.sp), cursorBrush = SolidColor(look.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onAgain(); focus.clearFocus() }),
                        modifier = Modifier.fillMaxWidth().testTag("music-search-field"),
                    )
                }
                if (words.isNotEmpty()) Icon(
                    Icons.Filled.Close, contentDescription = null, tint = look.soft,
                    modifier = Modifier.size(36.dp).clip(CircleShape).clickable { onType("") }.semantics { contentDescription = "Clear the search" }.padding(8.dp).testTag("music-search-clear"),
                )
            }
            }
            androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
            when (found) {
                Found.Nothing -> Hint("Search your music", "Every word must be found; capitals and accents do not matter.")
                Found.Searching -> Column(modifier = Modifier.fillMaxSize().testTag("music-search-loading"), verticalArrangement = Arrangement.spacedBy(SongRowGap)) {
                    repeat(6) { Bone(Modifier.fillMaxWidth().height(SongRowHeight), shape = androidx.compose.ui.graphics.RectangleShape) }
                }
                is Found.Failed -> tv.roxy.tv.ui.components.LoadError(found.message, onRetry = onAgain)
                is Found.Results -> {
                    val r = found.found
                    if (r.artists.isEmpty() && r.albums.isEmpty() && r.tracks.isEmpty()) Hint("Nothing found", "No song, artist or album has all of “${found.words}” in its name.")
                    else {
                        // A found song plays the found songs from there.
                        val marked = rememberMarked(r.tracks, null)
                        // The reference's search: chips that say how many of each kind were found, and a press on one shows that kind alone.
                        var only by rememberSaveable(found.words) { mutableStateOf<String?>(null) }
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 8.dp).testTag("found-kinds"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((kind, name, n) in listOf(Triple("songs", "Songs", r.tracks.size), Triple("albums", "Albums", r.albums.size), Triple("artists", "Artists", r.artists.size))) {
                                if (n > 0) MusicChip("$name  $n", selected = only == kind, modifier = Modifier.testTag("found-$kind")) { only = if (only == kind) null else kind }
                            }
                        }
                        LazyColumn(modifier = Modifier.fillMaxSize().testTag("music-search-results"), contentPadding = PaddingValues(bottom = bottomInset + 20.dp)) {
                            if (r.albums.isNotEmpty() && showsKind(only, "albums")) item(key = "albums") {
                                RowHead("Albums", Icons.Outlined.Album, count = r.albums.size)
                                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                                    items(r.albums, key = { it.id }) { a -> SquareTile(a.title, a.artist, 106.dp, onClick = { onOpenAlbum(a) }) { Cover(a.art, a.title, it) } }
                                }
                            }
                            if (r.artists.isNotEmpty() && showsKind(only, "artists")) item(key = "artists") {
                                RowHead("Artists", Icons.Outlined.Person, count = r.artists.size)
                                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                                    items(r.artists, key = { it.id }) { a -> SquareTile(a.name, plural(a.trackCount, "song"), 90.dp, round = true, onClick = { onOpenArtist(a) }) { Cover(a.art, a.name, it, shape = CircleShape) } }
                                }
                            }
                            if (r.tracks.isNotEmpty() && showsKind(only, "songs")) {
                                item(key = "songs-head") { RowHead("Songs", Icons.Outlined.MusicNote, count = r.tracks.size) }
                                songs(r.tracks, null, marked)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Words in the middle of the page where there is nothing to list. */
@Composable
private fun Hint(title: String, body: String) {
    val look = LocalMusicLook.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 19.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = look.text, textAlign = TextAlign.Center)
        Text(body, fontSize = 14.sp, lineHeight = 20.sp, color = look.soft, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
    }
}

/** Whether a kind of thing found is shown: all of them while no chip is chosen, else the chosen one alone. */
fun showsKind(only: String?, kind: String): Boolean = only == null || only == kind
