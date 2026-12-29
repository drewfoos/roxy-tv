package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.AlbumsQuery
import tv.roxy.tv.api.ArtistsQuery
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicApi
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.TracksQuery
import kotlin.random.Random

/**
 * What the phone's music pages read last, kept while the app runs: Home, the Library's four
 * lists in the order each opens in, the Playlists tab. A page opens with it and looks behind
 * it whether anything moved; before, the first visit to each was a page of placeholders
 * until a whole list had come. The lists are read while Home is looked at ([readAhead]).
 *
 * One profile's of one server ([of]). A list holds until the server's counters say that the
 * library moved ([moved]). Everything here is on the main thread.
 */
class MusicLastRead(
    /** Draws Home's albums to explore: the same ones for as long as the app runs. */
    val seed: Long = Random.nextLong(1, 1L shl 52),
) {
    private var owner: String? = null
    private val lists = HashMap<LibrarySection, List<*>>()

    /** The server's counters as they were when the lists were read (null: they were not asked for yet). */
    var counters: Pair<Long?, Long?>? = null
        private set
    var home: MusicHomeData? = null
    var playlists: PlaylistsData? = null

    /** Whose it is from here on: another's is forgotten. */
    fun of(owner: String): MusicLastRead {
        if (this.owner != owner) { this.owner = owner; lists.clear(); counters = null; home = null; playlists = null }
        return this
    }

    /** The server's counters now: the lists read before they moved are forgotten. */
    fun moved(now: Pair<Long?, Long?>) {
        if (counters != null && counters != now) lists.clear()
        counters = now
    }

    /** A list as it was read last; null while it is not known which state of the library it was read in. */
    @Suppress("UNCHECKED_CAST")
    fun <T> list(section: LibrarySection): List<T>? = if (counters == null) null else lists[section] as List<T>?
    fun keep(section: LibrarySection, rows: List<*>) { lists[section] = rows }

    /**
     * Reads the lists that are not here, one after another. [songs]: how many the library
     * has, [most]: with more than that they are read when they are asked for. [covers]: told
     * of the covers a list opens with. One that cannot be read ends it.
     */
    suspend fun readAhead(music: MusicApi, songs: Int, most: Int = SONGS_AHEAD_MOST, covers: suspend (LibrarySection, List<*>) -> Unit = { _, _ -> }) {
        val whose = owner
        try {
            val now = music.version().let { it.shape to it.marks }
            if (owner != whose) return
            moved(now)
            for (section in LibrarySection.entries) {
                if (section in lists || section == LibrarySection.Songs && songs > most) continue
                val rows = withContext(Dispatchers.Default) { readLibrary(section, Order(section.opensIn), music) }
                if (owner != whose || counters != now) return
                if (section !in lists) keep(section, rows)
                covers(section, rows)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.i("music: the library was not read ahead (%s)", e.message)
        }
    }

    companion object {
        /** With more songs than this they are read when the Library is opened, as before. */
        const val SONGS_AHEAD_MOST = 5_000
        /** …and over a line that is paid for by the megabyte, with more than this (some 100 KB on the way). */
        const val SONGS_AHEAD_PAID = 1_000
        /** How long Home must have been there before the lists are read: its own covers go first. */
        const val AHEAD_AFTER_MS = 800L
    }
}

/** One of the Library's lists, read whole in [order]. */
internal suspend fun readLibrary(section: LibrarySection, order: Order, music: MusicApi): List<*> = when (section) {
    LibrarySection.Songs -> readSongs(order, music)
    LibrarySection.Albums -> readAlbums(order, music)
    LibrarySection.Artists -> readArtists(order, music)
    LibrarySection.Genres -> readGenres(music)
}
internal suspend fun readSongs(order: Order, music: MusicApi): List<MusicTrack> = music.allTracks(TracksQuery(sort = order.sort, dir = order.dir))
internal suspend fun readAlbums(order: Order, music: MusicApi): List<MusicAlbum> = music.allAlbums(AlbumsQuery(sort = order.sort, dir = order.dir))
internal suspend fun readArtists(order: Order, music: MusicApi): List<MusicArtist> = music.allArtists(ArtistsQuery(sort = order.sort, dir = order.dir))
/** The genres with the most songs first. */
internal suspend fun readGenres(music: MusicApi): List<MusicGenre> = music.genres().sortedWith(compareByDescending<MusicGenre> { it.trackCount }.thenBy { it.name.lowercase() })

/** The profile whose music [app] shows now, and what was read of it last. */
internal fun lastRead(app: RoxyApp): MusicLastRead = app.prefs.session.value.let { app.musicLastRead.of(it.serverUrl.orEmpty() + "\n" + it.profileId) }

/** The music's Home, read before its side is gone to (the hat's list of sides is open). Nothing where it was read before. */
internal suspend fun readMusicHomeAhead(app: RoxyApp) {
    val last = lastRead(app)
    if (last.home != null) return
    try {
        val home = readMusicHome(app.api.music, last.seed)
        if (lastRead(app) === last && last.home == null) last.home = home
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.i("music: Home was not read ahead (%s)", e.message)
    }
}

/** The covers Home's rows open with, as they are drawn: the first cards of each. */
internal fun homeCovers(d: MusicHomeData, hidden: Set<String>): List<CoverAsk> = buildList {
    fun row(key: String, arts: List<String?>, size: Dp) { if (key !in hidden) arts.take(CARDS_AT_FIRST).forEach { if (it != null) add(CoverAsk(it, size)) } }
    row("mixes", d.topArtists.map { it.art }, MixCardWidth)
    row("quick", d.home.recentlyPlayed.distinctBy { it.id }.map { it.art }, SongCardWidth)
    row("most", d.home.mostPlayed.map { it.art }, SongCardWidth)
    row("added", d.home.recentlyAdded.map { it.album?.art ?: it.track?.art }, AlbumCardWidth)
    row("explore", d.explore.map { it.art }, AlbumCardWidth)
    row("artists", d.topArtists.map { it.art }, ArtistCardWidth - ROUND_RING)
    if ("playlists" !in hidden) d.playlists.take(CARDS_AT_FIRST).forEach { addAll(collageCovers(it.art, AlbumCardWidth)) }
}

/** The covers the first screen of one of the Library's lists shows, on a screen [width] wide. */
internal fun libraryCovers(section: LibrarySection, rows: List<*>, width: Dp): List<CoverAsk> = when (section) {
    LibrarySection.Songs -> rows.take(SONGS_ON_SCREEN).mapNotNull { (it as MusicTrack).art }.map { CoverAsk(it, SongRowCover) }
    LibrarySection.Albums -> rows.take(ALBUMS_ON_SCREEN).mapNotNull { (it as MusicAlbum).art }.map { CoverAsk(it, albumTileWidth(width)) }
    LibrarySection.Artists -> rows.take(ARTISTS_ON_SCREEN).mapNotNull { (it as MusicArtist).art }.map { CoverAsk(it, artistTileWidth(width) - ROUND_RING) }
    LibrarySection.Genres -> emptyList()
}

/** How many cards of a sideways row a phone shows at first, the last one in part. */
private const val CARDS_AT_FIRST = 4
/** How many of each a phone's screen shows (a tall one). */
internal const val SONGS_ON_SCREEN = 10
internal const val ALBUMS_ON_SCREEN = 8
internal const val ARTISTS_ON_SCREEN = 15
