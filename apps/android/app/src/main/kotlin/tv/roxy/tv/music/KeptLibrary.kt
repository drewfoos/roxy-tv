package tv.roxy.tv.music

import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.ArtistDetail
import tv.roxy.tv.api.ArtistRef
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicGenre
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicSearch
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.PlaylistDetail
import java.text.Normalizer

/*
 * The music side with the server away: a library made of what is kept on the phone
 * (offline audit 2026-12-20, OM-2). Away from the server (a flight), the music side's pages
 * showed the shows' offline page everywhere but "On this phone", though every kept song
 * carries its whole entry of the library (title, artists, album, its place on it, cover,
 * genres, length). Plexamp and Finamp show their downloads as a library of their own when
 * offline, and hide what is not there: a row that cannot play offers nothing on a plane.
 *
 * Everything here is worked out from the kept songs' index and the kept groups (their names,
 * pictures and order), with no server: pure, so it is tested without a phone.
 */

/** Text as a search compares it: lower case, the accents off (as the library's search). */
private val MARKS = Regex("\\p{M}+")
internal fun fold(s: String): String = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFKD), "").lowercase()

/** A name as it is sorted: lower case, no accents, an article before a space left out (as the server's sort names). */
internal fun sortKey(s: String): String {
    val f = fold(s.trim())
    for (a in ARTICLES) if (f.startsWith(a) && f.length > a.length) return f.substring(a.length)
    return f
}

private val ARTICLES = listOf("the ", "a ", "an ")

/** The artists a song credits, the main one first (its tagged artist when the library names none). */
fun creditsOf(t: MusicTrack): List<ArtistRef> =
    t.artists.filter { it.id.isNotEmpty() }.ifEmpty { if (t.artistId.isNotEmpty()) listOf(ArtistRef(t.artistId, t.artist)) else emptyList() }

/**
 * What is kept on the phone, as a library: its songs, albums, artists, genres and
 * playlists, a page of each, and a search over them. [groups]: the kept groups as
 * KeptGroups.list gives them; [profile]: the profile in use (a playlist and the liked songs
 * are a profile's own).
 */
class KeptLibrary(private val index: KeptIndex, private val groups: List<KeptGroup> = emptyList(), private val profile: String? = null) {
    /** The kept songs (their copies whole on the phone), the one kept last first. */
    private val kept: List<KeptSong> = index.kept

    /** The songs that are on the phone, the one kept last first. */
    val tracks: List<MusicTrack> = kept.map { it.track }

    private val byId: Map<String, KeptSong> = kept.associateBy { it.track.id }

    val isEmpty: Boolean get() = kept.isEmpty()

    /** The songs in an order of the library's (the server's names for its sorts: title, artist, album, added, plays, year, duration), [dir] "asc" or "desc" (null: the sort's own way). */
    fun songs(sort: String = "title", dir: String? = null): List<MusicTrack> {
        val byTitle = compareBy<MusicTrack> { sortKey(it.title) }
        val c: Comparator<MusicTrack> = when (sort) {
            "artist" -> compareBy<MusicTrack> { sortKey(it.artist) }.thenBy { sortKey(it.album.orEmpty()) }.thenBy { it.disc ?: 0 }.thenBy { it.track ?: 0 }
            "album" -> compareBy<MusicTrack> { sortKey(it.album.orEmpty()) }.thenBy { it.disc ?: 0 }.thenBy { it.track ?: 0 }
            "added" -> compareBy<MusicTrack> { it.addedAt }.then(byTitle)
            "plays" -> compareBy<MusicTrack> { it.playCount }.then(byTitle)
            "year" -> compareBy<MusicTrack> { it.year ?: 0 }.then(byTitle)
            "duration" -> compareBy<MusicTrack> { it.measuredMs ?: it.durationMs }.then(byTitle)
            else -> byTitle
        }
        return tracks.sortedWith(if (down(sort, dir)) c.reversed() else c)
    }

    /** The albums the kept songs are of (an album holds the songs of it that are here). */
    val albums: List<MusicAlbum> by lazy {
        tracks.filter { !it.albumId.isNullOrEmpty() }.groupBy { it.albumId!! }.map { (id, songs) -> albumOf(id, songs) }
    }

    private fun albumOf(id: String, songs: List<MusicTrack>): MusicAlbum {
        val first = albumOrder(songs).first()
        // The album's own name and picture, as its kept record has them when it is kept whole.
        val record = groups.firstOrNull { it.key == groupKey(GROUP_ALBUM, id) }
        return MusicAlbum(
            id = id, title = first.album?.takeIf { it.isNotBlank() } ?: record?.title.orEmpty(),
            artistId = creditsOf(first).firstOrNull()?.id.orEmpty(), artist = first.albumArtist?.takeIf { it.isNotBlank() } ?: first.artist,
            year = songs.firstNotNullOfOrNull { it.year }, art = record?.art?.firstOrNull() ?: songs.firstNotNullOfOrNull { it.art },
            trackCount = songs.size, durationMs = songs.sumOf { it.measuredMs ?: it.durationMs },
            genres = songs.flatMap { it.genres }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key },
        )
    }

    /** An album's songs in its own order: by disc, then by their places on it. */
    private fun albumOrder(songs: List<MusicTrack>): List<MusicTrack> = songs.sortedWith(compareBy<MusicTrack> { it.disc ?: 0 }.thenBy { it.track ?: Int.MAX_VALUE }.thenBy { sortKey(it.title) })

    fun albums(sort: String = "artist", dir: String? = null): List<MusicAlbum> {
        val byTitle = compareBy<MusicAlbum> { sortKey(it.title) }
        val c: Comparator<MusicAlbum> = when (sort) {
            "title" -> byTitle
            "year" -> compareBy<MusicAlbum> { it.year ?: 0 }.then(byTitle)
            "added" -> compareBy<MusicAlbum> { a -> addedOf(tracks.filter { it.albumId == a.id }) }.then(byTitle)
            "plays" -> compareBy<MusicAlbum> { a -> tracks.filter { it.albumId == a.id }.sumOf { it.playCount } }.then(byTitle)
            "recent" -> compareBy<MusicAlbum> { a -> tracks.filter { it.albumId == a.id }.maxOfOrNull { it.lastPlayedAt.orEmpty() }.orEmpty() }.then(byTitle)
            else -> compareBy<MusicAlbum> { sortKey(it.artist) }.thenBy { it.year ?: 0 }.then(byTitle)
        }
        return albums.sortedWith(if (down(sort, dir)) c.reversed() else c)
    }

    private fun addedOf(songs: List<MusicTrack>): String = songs.maxOfOrNull { it.addedAt }.orEmpty()

    /** An album as far as it is on the phone: null when none of its songs is. */
    fun album(id: String): AlbumDetail? {
        val songs = tracks.filter { it.albumId == id }
        if (songs.isEmpty()) return null
        return AlbumDetail(albumOf(id, songs), albumOrder(songs))
    }

    /** The artists the kept songs credit, each with the songs of theirs that are here. */
    val artists: List<MusicArtist> by lazy {
        val names = LinkedHashMap<String, String>()
        val songs = LinkedHashMap<String, MutableList<MusicTrack>>()
        for (t in tracks) for (a in creditsOf(t)) {
            names.putIfAbsent(a.id, a.name)
            songs.getOrPut(a.id) { ArrayList() } += t
        }
        songs.map { (id, mine) ->
            MusicArtist(
                id = id, name = names[id].orEmpty(),
                // No picture of the artist is kept: the cover of a song of theirs stands for it, as it is the one there is.
                art = mine.firstNotNullOfOrNull { it.art }, trackCount = mine.size,
                albumCount = mine.mapNotNull { it.albumId?.takeIf { a -> a.isNotEmpty() } }.distinct().size,
                playCount = mine.sumOf { it.playCount },
            )
        }
    }

    fun artists(sort: String = "name", dir: String? = null): List<MusicArtist> {
        val byName = compareBy<MusicArtist> { sortKey(it.name) }
        val c: Comparator<MusicArtist> = when (sort) {
            "plays" -> compareBy<MusicArtist> { it.playCount }.then(byName)
            "tracks" -> compareBy<MusicArtist> { it.trackCount }.then(byName)
            "recent" -> compareBy<MusicArtist> { a -> tracks.filter { t -> creditsOf(t).any { it.id == a.id } }.maxOfOrNull { it.lastPlayedAt.orEmpty() }.orEmpty() }.then(byName)
            else -> byName
        }
        return artists.sortedWith(if (down(sort, dir)) c.reversed() else c)
    }

    /** An artist as far as they are on the phone: their songs here (the most played first) and the albums those are of. */
    fun artist(id: String): ArtistDetail? {
        val artist = artists.firstOrNull { it.id == id } ?: return null
        val songs = tracks.filter { t -> creditsOf(t).any { it.id == id } }.sortedWith(compareByDescending<MusicTrack> { it.playCount }.thenBy { sortKey(it.title) })
        val theirs = songs.mapNotNull { it.albumId?.takeIf { a -> a.isNotEmpty() } }.distinct()
        return ArtistDetail(artist, songs, albums.filter { it.id in theirs }.sortedByDescending { it.year ?: 0 })
    }

    /** The genres the kept songs name, the one with the most songs first. */
    val genres: List<MusicGenre> by lazy {
        val songs = LinkedHashMap<String, MutableList<MusicTrack>>()
        val names = HashMap<String, String>()
        for (t in tracks) for (g in t.genres.filter { it.isNotBlank() }) {
            val key = fold(g.trim())
            names.putIfAbsent(key, g.trim())
            songs.getOrPut(key) { ArrayList() } += t
        }
        songs.map { (key, mine) -> MusicGenre(names[key].orEmpty(), mine.size, mine.mapNotNull { it.albumId?.takeIf { a -> a.isNotEmpty() } }.distinct().size) }
            .sortedWith(compareByDescending<MusicGenre> { it.trackCount }.thenBy { it.name.lowercase() })
    }

    /** A genre's songs here (by artist) and its albums here (oldest first). */
    fun genre(name: String): Pair<List<MusicAlbum>, List<MusicTrack>> {
        val key = fold(name.trim())
        val songs = tracks.filter { t -> t.genres.any { fold(it.trim()) == key } }
        val theirs = songs.mapNotNull { it.albumId?.takeIf { a -> a.isNotEmpty() } }.toSet()
        return albums.filter { it.id in theirs }.sortedBy { it.year ?: 0 } to songs.sortedWith(compareBy<MusicTrack> { sortKey(it.artist) }.thenBy { sortKey(it.title) })
    }

    /** A group's songs that are here, in the group's own order (as it was last read), else in the order they were kept. */
    private fun songsOf(group: KeptGroup): List<MusicTrack> {
        val order = group.order.withIndex().associate { (i, id) -> id to i }
        return kept.filter { group.key in it.groups }
            .sortedWith(compareBy<KeptSong> { order[it.track.id] ?: Int.MAX_VALUE }.thenBy { it.addedAt })
            .map { it.track }
    }

    /** The profile's playlists kept on the phone (one found from its songs alone counts as the profile's). */
    val playlists: List<MusicPlaylist> by lazy {
        groups.filter { groupKind(it.key) == GROUP_PLAYLIST && (it.profile == null || it.profile == profile) }.mapNotNull { g ->
            val songs = songsOf(g)
            if (songs.isEmpty()) null
            else MusicPlaylist(id = groupId(g.key), name = g.title, trackCount = songs.size, durationMs = songs.sumOf { it.measuredMs ?: it.durationMs }, art = g.art.ifEmpty { songs.mapNotNull { it.art }.distinct().take(4) })
        }
    }

    /** A playlist as far as it is on the phone: null when it is not kept, or none of its songs is here yet. */
    fun playlist(id: String): PlaylistDetail? {
        val list = playlists.firstOrNull { it.id == id } ?: return null
        val g = groups.first { it.key == groupKey(GROUP_PLAYLIST, id) }
        return PlaylistDetail(list, songsOf(g))
    }

    /**
     * The liked songs that are here: the profile's liked songs as kept whole (in the order
     * liked), and any other kept song the library last said is liked.
     */
    fun liked(): List<MusicTrack> {
        val whole = groups.firstOrNull { it.key == groupKey(GROUP_LIKED, profile.orEmpty()) }?.let(::songsOf).orEmpty()
        val ids = whole.mapTo(HashSet()) { it.id }
        return whole + tracks.filter { it.favorite && it.id !in ids }
    }

    /**
     * Whether the group [key] (an album, a playlist, the liked songs) is kept and every song of
     * it is here, as many as it had and in its own order: its page is then drawn from the phone
     * at once, whatever the line is like.
     */
    fun whole(key: String): Boolean {
        val order = groups.firstOrNull { it.key == key }?.order.orEmpty()
        return order.isNotEmpty() && index.progressOf(key).let { it.whole && it.songs >= order.size }
    }

    /** Whether the song [id] is here. */
    fun has(id: String): Boolean = id in byId

    /**
     * What is here for [words]: every word must be found (in a song's title, artist or
     * album; an album's name or artist; an artist's name), capitals and accents aside, as the
     * library's search has it.
     */
    fun search(words: String): MusicSearch {
        val want = fold(words).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (want.isEmpty()) return MusicSearch()
        fun hits(vararg of: String?): Boolean {
            val text = fold(of.filterNotNull().joinToString(" "))
            return want.all { it in text }
        }
        return MusicSearch(
            artists = artists(sort = "name").filter { hits(it.name) },
            albums = albums(sort = "title").filter { hits(it.title, it.artist) },
            tracks = songs(sort = "title").filter { t -> hits(t.title, t.artist, t.album, creditsOf(t).joinToString(" ") { it.name }) },
        )
    }

    companion object {
        /** Which sorts run down by their own way (the server's: the newest, the most played first). */
        private val DOWN_FIRST = setOf("added", "plays", "recent", "favorited", "year", "tracks", "albums")

        /** Whether a list in [sort], asked [dir], runs down. */
        fun down(sort: String, dir: String?): Boolean = (dir ?: if (sort in DOWN_FIRST) "desc" else "asc") == "desc"
    }
}

/** The words of the music side's own page for the server away: what is wrong, and what still plays. */
data class MusicAwayWords(val title: String, val body: String)

/**
 * What is wrong in the words both sides have for it ([link]: with no network it says so, and
 * never that the server failed, OA-6), and on the next line the music's own: the songs kept
 * on this phone ([kept]: how many there are), never the shows' downloads (OM-2).
 */
fun musicAwayWords(link: tv.roxy.tv.data.Link, kept: Int): MusicAwayWords {
    val (title, why) = tv.roxy.tv.data.linkWords(link)
    val still = when (kept) {
        0 -> "No songs are kept on this phone yet."
        1 -> "The song on this phone is ready to play."
        else -> "The %,d songs on this phone are ready to play.".format(kept)
    }
    return MusicAwayWords(title, "$why\n$still")
}

/** The quiet line over a page made of what is kept, while the server is away. */
const val SHOWING_KEPT = "Showing what's on this phone"
