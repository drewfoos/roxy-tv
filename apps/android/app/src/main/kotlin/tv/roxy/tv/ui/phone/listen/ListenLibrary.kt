package tv.roxy.tv.ui.phone.listen

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.ListenHome
import tv.roxy.tv.listen.Copy
import tv.roxy.tv.listen.CopyState
import tv.roxy.tv.listen.factsOf
import tv.roxy.tv.listen.heard
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.phone.Chip
import tv.roxy.tv.ui.phone.PhonePad
import tv.roxy.tv.ui.phone.Scene
import tv.roxy.tv.ui.phone.SceneAction
import tv.roxy.tv.ui.phone.TabHeader
import tv.roxy.tv.ui.phone.columnsFor
import tv.roxy.tv.ui.phone.rememberAway
import tv.roxy.tv.ui.theme.RoxyColors

enum class LibraryPart(val label: String) { Podcasts("Podcasts"), Books("Audiobooks"), Kept("On this phone") }

/** The library: the podcasts that are followed, the books, and what is on the phone. [asked]: the part a "See all" led to. */
@Composable
fun ListenLibraryPage(bottomInset: Dp, asked: LibraryPart?, onAsked: () -> Unit, onFind: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val side = app.listen
    val (read, home) = rememberListenHome()
    val kept by side.copies.all.collectAsStateWithLifecycle()
    var part by rememberSaveable { mutableStateOf(LibraryPart.Podcasts) }
    LaunchedEffect(asked) { if (asked != null) { part = asked; onAsked() } }
    // (Each copy with where one is in it, as this phone knows it: the server may be away.)
    val copies = kept.values.sortedByDescending { it.keptAt }.map { c -> c.copy(page = c.page.copy(place = side.asKnownHere(c.page.item))) }
    ListenLibraryBody(part, { part = it }, home, read.error ?: if (home == null && rememberAway()) "" else null, copies, bottomInset, onRetry = { read.again(byHand = true) }, onFind, onRemove = { ids -> side.removeHeard(ids) })
}

/** A size of a copy, as the phone's own settings say it. */
internal fun sizeText(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(java.util.Locale.ROOT, bytes / 1e9)
    bytes >= 1_000_000 -> "${Math.round(bytes / 1e6)} MB"
    else -> "${Math.round(bytes / 1e3).coerceAtLeast(if (bytes > 0) 1 else 0)} kB"
}

/** What a copy's row says under its name: how it stands while it is not all here, else what every row says, and its size. */
internal fun copyFacts(c: Copy): String = when (c.state) {
    CopyState.Waiting -> "Waiting" + if (c.got > 0 && c.part != null) " · ${(c.part!! * 100).toInt()}% here" else ""
    CopyState.Fetching -> c.part?.let { "Downloading · ${(it * 100).toInt()}%" } ?: "Downloading"
    CopyState.Failed -> c.why ?: "It couldn't be downloaded."
    CopyState.Here -> factsOf(c.page.item) + " · " + sizeText(c.got)
}

@Composable
internal fun ListenLibraryBody(part: LibraryPart, onPart: (LibraryPart) -> Unit, home: ListenHome?, error: String?, kept: List<Copy>, bottomInset: Dp, onRetry: () -> Unit, onFind: () -> Unit, onRemove: (List<String>) -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().testTag("listen-library")) {
        TabHeader("Library", cast = false)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PhonePad).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in LibraryPart.entries) Chip(p.label, p == part) { onPart(p) }
        }
        when {
            part == LibraryPart.Kept -> KeptList(kept, bottomInset, onRemove)
            home == null && error != null -> LoadError(error, onRetry = onRetry)
            home == null -> TileBones(columnsFor(3), 4, Modifier.padding(top = 6.dp).testTag("listen-loading"))
            part == LibraryPart.Podcasts && home.shows.isEmpty() -> Scene(
                Icons.Outlined.Podcasts, "No podcasts yet", "Those you follow are here, with their new episodes counted.", bottomInset = bottomInset, tag = "listen-no-shows", main = SceneAction("Find podcasts", Icons.Filled.Search, onClick = onFind),
            )
            part == LibraryPart.Books && home.books.isEmpty() -> Scene(
                Icons.AutoMirrored.Outlined.MenuBook, "No audiobooks yet", "There are free ones to find, read by volunteers. Your own show up here from the folders chosen on the web, under Library settings.", bottomInset = bottomInset, tag = "listen-no-books",
                main = SceneAction("Find audiobooks", Icons.Filled.Search, onClick = onFind),
            )
            else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val columns = columnsFor(3)
                val tile = (maxWidth - PhonePad * 2 - 10.dp * (columns - 1)) / columns
                LazyVerticalGrid(
                    GridCells.Fixed(columns), contentPadding = PaddingValues(start = PhonePad, end = PhonePad, top = 6.dp, bottom = bottomInset + 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxSize().testTag("listen-grid"),
                ) {
                    if (part == LibraryPart.Podcasts) items(home.shows, key = { it.id }) { ShowTile(it, tile) } else items(home.books, key = { it.id }) { BookTile(it, tile) }
                }
            }
        }
    }
}

@Composable
private fun KeptList(kept: List<Copy>, bottomInset: Dp, onRemove: (List<String>) -> Unit) {
    if (kept.isEmpty()) return Scene(
        Icons.Outlined.DownloadForOffline, "Nothing on this phone", "Hold an episode or a book down and keep it here, to hear it without a connection.", bottomInset = bottomInset, tag = "listen-no-kept",
    )
    val over = kept.filter { it.state == CopyState.Here && heard(it.page.item) }.map { it.page.id }
    LazyColumn(contentPadding = PaddingValues(bottom = bottomInset + 20.dp), modifier = Modifier.fillMaxSize().testTag("listen-kept")) {
        item("head") {
            Row(Modifier.fillMaxWidth().padding(start = PhonePad, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${kept.size} here · ${sizeText(kept.sumOf { it.got })}", fontSize = 13.sp, color = RoxyColors.muted, modifier = Modifier.weight(1f).padding(vertical = 9.dp).testTag("listen-kept-says"))
                if (over.isNotEmpty()) WordButton("Remove what's played", tag = "listen-kept-clear") { onRemove(over) }
            }
        }
        items(kept, key = { it.page.id }, contentType = { "row" }) { ItemRow(it.page.item, facts = copyFacts(it)) }
    }
}
