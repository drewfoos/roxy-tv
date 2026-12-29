package tv.roxy.tv.ui.tv

import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicBrowse
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.ui.phone.music.CoverAsk
import tv.roxy.tv.ui.phone.music.coversReady
import tv.roxy.tv.ui.phone.music.readMusicHome

/*
 * The TV's music read before anybody looks at it. Every list was read when the remote came
 * to it: a third to two thirds of a second of empty places each, on the way down the page's
 * list (measured on a TV, 2026-12-29). Home is read while the app settles after its start,
 * and the lists one after another while Home is looked at, each with the covers its first
 * screen shows. What is read ahead goes where what was read before is kept (ShelfCache): the
 * page shows it at once, and reads again what is old behind that, as it always did.
 */

/** How long after its start the app reads the music's Home: the shows' Home, which the app opens on, goes first. */
internal const val HOME_AHEAD_AFTER_MS = 3_000L

/** How long Home must have been on the screen before the lists are read: its own covers go first. */
internal const val SHELVES_AHEAD_AFTER_MS = 700L

/** Between two lists. */
internal const val SHELVES_AHEAD_GAP_MS = 120L

/** With more songs than this the songs are read when they are looked at, as before: a list of tens of thousands is seconds of work for a TV. */
internal const val SONGS_AHEAD_MOST = 5_000

/** The lists read ahead, in the order the page has them. */
internal val SHELVES_AHEAD = listOf("songs", "albums", "artists", "playlists", "genres")

/** Whose music the page's memory holds: one profile's, on one server. */
internal fun shelfOwner(serverUrl: String?, profileId: String?): String = serverUrl.orEmpty() + "\n" + profileId

/** The music's Home, read into the page's memory. Nothing where it is there already. */
internal suspend fun readTvMusicHomeAhead(app: RoxyApp) {
    val session = app.prefs.session.value
    if (session.profileId == null || !app.prefs.hasMusic.value) return
    val owner = shelfOwner(session.serverUrl, session.profileId)
    ShelfCache.of(owner)
    if (ShelfCache.home != null) return
    try {
        val home = readMusicHome(app.api.music, ShelfCache.seed)
        if (ShelfCache.owner != owner || ShelfCache.home != null) return
        ShelfCache.home = System.currentTimeMillis() to home
        // The covers of the rows it opens with.
        coversReady(app, homeRows(home).take(2).flatMap { row -> row.tiles.take(CARDS_ACROSS).flatMap { tileCovers(it, row.form, cardWidth(row.form)) } }, Density(app.resources.displayMetrics.density))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        timber.log.Timber.i("music: Home was not read ahead (%s)", e.message)
    }
}

/**
 * Reads the lists [ShelfCache] has nothing of, one after another. [covers]: told of the
 * covers a list's first screen shows, once it is read. A list that cannot be read ends it:
 * the rest wait until they are looked at.
 */
internal suspend fun readShelvesAhead(owner: String, songs: Int, music: MusicBrowse, genres: suspend () -> List<MusicGenre>, covers: suspend (List<CoverAsk>) -> Unit, now: () -> Long = System::currentTimeMillis) {
    for (shelf in SHELVES_AHEAD) {
        if (shelf == "songs" && songs > SONGS_AHEAD_MOST) continue
        val order = ShelfCache.orderOf(shelf)
        val key = ShelfCache.keyOf(shelf, order)
        if (ShelfCache.tiles[key] == null) {
            val tiles = try {
                withContext(Dispatchers.Default) { readShelf(shelf, music, order, genres) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                timber.log.Timber.i("music: the lists were not read ahead (%s)", e.message)
                return
            }
            if (ShelfCache.owner != owner) return
            if (ShelfCache.tiles[key] == null) ShelfCache.tiles[key] = now() to tiles
            covers(firstCovers(shelf, tiles))
        }
        delay(SHELVES_AHEAD_GAP_MS)
    }
}

/** The covers a list's first screen shows: its rows, and the one that looks in at the foot. */
internal fun firstCovers(shelf: String, tiles: List<MusicTile>): List<CoverAsk> {
    val form = shelfForm(shelf)
    return tiles.take(across(form) * linesOnScreen(form)).flatMap { tileCovers(it, form, tileWidth(form)) }
}

/** How many lines of a grid of [form] the screen shows, the last one in part. */
internal fun linesOnScreen(form: TileForm): Int = when (form) {
    TileForm.Row -> 8
    TileForm.Name -> 7
    else -> 3
}
