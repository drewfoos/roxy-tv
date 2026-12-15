package tv.roxy.tv.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.AlbumDetail
import tv.roxy.tv.api.AlbumsQuery
import tv.roxy.tv.api.ArtistDetail
import tv.roxy.tv.api.ArtistsQuery
import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicBrowse
import tv.roxy.tv.api.MusicHome
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicSearch
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.PlaylistDetail
import tv.roxy.tv.api.TracksQuery

/**
 * The library as a tree for what browses it through the player's session (a car's screen):
 * what each node holds, and what a pressed song's id plays.
 */
class BrowseTest {
    private fun song(id: String, title: String = "Song $id") = MusicTrack(id = id, title = title, artist = "Kite", art = "cover-$id")
    private val a = song("a")
    private val b = song("b")
    private val c = song("c")
    private val album = MusicAlbum(id = "al1", title = "Tidelands", artist = "Mara Voss", art = "0a1b")
    private val artist = MusicArtist(id = "ar1", name = "Mara Voss", art = "99aa")
    private val drives = MusicPlaylist(id = "pl1", name = "Late drives", art = listOf("p1", "p2"))

    private val asked = ArrayList<String>()
    private var albumSongs = listOf(a, b, c)
    private var found = MusicSearch(artists = listOf(artist), albums = listOf(album), tracks = listOf(c, a))
    private var recent = listOf(b, b, a)
    private val server = object : MusicBrowse {
        override suspend fun home(): MusicHome { asked += "home"; return MusicHome(recentlyPlayed = recent) }
        override suspend fun playlists(): List<MusicPlaylist> { asked += "playlists"; return listOf(drives) }
        override suspend fun playlist(id: String): PlaylistDetail { asked += "playlist $id"; return PlaylistDetail(drives, listOf(a.copy(entryId = 1), b.copy(entryId = 2), a.copy(entryId = 3))) }
        override suspend fun allAlbums(q: AlbumsQuery): List<MusicAlbum> { asked += "albums by ${q.sort}"; return listOf(album) }
        override suspend fun album(id: String): AlbumDetail { asked += "album $id"; return AlbumDetail(album, albumSongs) }
        override suspend fun allArtists(q: ArtistsQuery): List<MusicArtist> { asked += "artists"; return listOf(artist) }
        override suspend fun artist(id: String): ArtistDetail { asked += "artist $id"; return ArtistDetail(artist, listOf(c, b)) }
        override suspend fun allTracks(q: TracksQuery): List<MusicTrack> { asked += "tracks favorite=${q.favorite} by ${q.sort}"; return listOf(c) }
        override suspend fun search(words: String): MusicSearch { asked += "search $words"; return found }
    }
    private val browse = Browse(server)

    private fun children(id: String) = runBlocking { browse.children(id) }
    private fun play(id: String) = runBlocking { browse.play(id) }
    private fun ids(p: BrowsePlay?) = p?.let { it.tracks.joinToString("") { t -> t.id } + " from " + it.index + " of " + (it.from?.let { f -> f.kind + ":" + f.id } ?: "nothing") }

    @Test fun theRootHasWhatWasPlayedLastThePlaylistsTheAlbumsAndTheArtists() {
        val root = children(Browse.ROOT)!!
        assertEquals(listOf("Jump back in", "Playlists", "Albums", "Artists"), root.map { it.title })
        assertTrue("four at most: a car shows no more as tabs", root.size <= 4 && root.all { it.browsable && !it.playable })
        assertEquals("nothing is asked of the server for it", emptyList<String>(), asked)
    }

    @Test fun thePlaylistsStartWithTheLikedSongsAndEachOpens() {
        val lists = children(Browse.PLAYLISTS)!!
        assertEquals(listOf("Liked songs", "Late drives"), lists.map { it.title })
        assertTrue(lists.all { it.browsable && !it.playable && it.kind == BrowseNode.Kind.Playlist })
        assertEquals("a playlist's picture is its first song's", "p1", lists[1].art)
        assertEquals(listOf("Song c"), children(lists[0].id)!!.map { it.title })
        assertEquals(listOf("playlists", "tracks favorite=true by favorited"), asked)
    }

    @Test fun albumsAndArtistsAreListedAndOpenToTheirSongs() {
        val albums = children(Browse.ALBUMS)!!
        assertEquals(listOf("Tidelands" to "Mara Voss"), albums.map { it.title to it.subtitle })
        assertEquals(listOf("0a1b", true, BrowseNode.Kind.Album), albums[0].let { listOf(it.art, it.browsable, it.kind) })
        val songs = children(albums[0].id)!!
        assertEquals(listOf("Song a", "Song b", "Song c"), songs.map { it.title })
        assertTrue(songs.all { it.playable && !it.browsable && it.subtitle == "Kite" && it.kind == BrowseNode.Kind.Song })
        assertEquals("cover-a", songs[0].art)
        val artists = children(Browse.ARTISTS)!!
        assertEquals(listOf("Mara Voss"), artists.map { it.title })
        assertEquals(listOf("Song c", "Song b"), children(artists[0].id)!!.map { it.title })
        assertEquals(listOf("albums by artist", "album al1", "artists", "artist ar1"), asked)
    }

    @Test fun aPressedSongPlaysTheListItWasInFromItselfAndSaysWhatThatListIs() {
        val songs = children("album:al1")!!
        assertEquals("abc from 1 of album:al1", ids(play(songs[1].id)))
        assertEquals("cb from 0 of artist:ar1", ids(play(children("artist:ar1")!![0].id)))
        assertEquals("the liked songs are not one thing that plays", "c from 0 of nothing", ids(play(children(Browse.LIKED)!![0].id)))
        assertEquals("the press did not ask for the list again", listOf("album al1", "artist ar1", "tracks favorite=true by favorited"), asked)
    }

    @Test fun aSongThatIsInAPlaylistTwiceIsTwoRowsAndEachPlaysFromItsOwnPlace() {
        val rows = children("playlist:pl1")!!
        assertEquals("every row has an id of its own", 3, rows.map { it.id }.toSet().size)
        assertEquals("aba from 0 of playlist:pl1", ids(play(rows[0].id)))
        assertEquals("aba from 2 of playlist:pl1", ids(play(rows[2].id)))
    }

    @Test fun whatWasPlayedLastHasEachSongOnce() {
        assertEquals(listOf("Song b", "Song a"), children(Browse.RECENT)!!.map { it.title })
        assertEquals("ba from 1 of nothing", ids(play(children(Browse.RECENT)!![1].id)))
    }

    @Test fun aListThatChangedSinceItWasShownIsStillPlayedFromThePressedSong() {
        val pressed = children("album:al1")!![2].id // Song c, third
        browse.forget() // shown a while ago
        albumSongs = listOf(song("new"), a, b, c) // a song came in before it
        assertEquals("the song that was pressed, not whatever lies third now", "newabc from 3 of album:al1", ids(play(pressed)))
        browse.forget()
        albumSongs = listOf(a, b) // and now it is gone
        assertNull(play(pressed))
    }

    @Test fun aSearchListsTheSongsFirstAndAFoundSongPlaysTheFoundSongs() {
        val results = runBlocking { browse.search("blue") }
        assertEquals(listOf("Song c", "Song a", "Tidelands", "Mara Voss"), results.map { it.title })
        assertEquals(listOf(true, true, false, false), results.map { it.playable })
        assertEquals("ca from 1 of nothing", ids(play(results[1].id)))
        assertEquals("asked once", listOf("search blue"), asked)
        assertEquals("an album among the results opens as any album does", "abc from 0 of album:al1", ids(play(children(results[2].id)!![0].id)))
    }

    @Test fun wordsSearchedForCannotBreakAFoundSongsId() {
        val results = runBlocking { browse.search("this|that") }
        assertEquals("ca from 0 of nothing", ids(play(results[0].id)))
    }

    @Test fun aSpokenRequestPlaysTheSongsFoundElseAnAlbumElseAnArtistsSongs() {
        assertEquals("ca from 0 of nothing", ids(runBlocking { browse.spoken(" blue hour ") }))
        assertEquals("search blue hour", asked.last())
        found = found.copy(tracks = emptyList())
        assertEquals("abc from 0 of album:al1", ids(runBlocking { browse.spoken("tidelands") }))
        found = found.copy(albums = emptyList())
        assertEquals("cb from 0 of artist:ar1", ids(runBlocking { browse.spoken("mara voss") }))
    }

    @Test fun nothingSaidOrNothingFoundPlaysWhatWasPlayedLast() {
        assertEquals("ba from 0 of nothing", ids(runBlocking { browse.spoken("") }))
        found = MusicSearch()
        assertEquals("ba from 0 of nothing", ids(runBlocking { browse.spoken("no such thing") }))
        browse.forget()
        recent = emptyList()
        assertNull("and with nothing played yet there is nothing to play", runBlocking { browse.spoken("") })
    }

    @Test fun anIdThatIsNoNodeIsNothing() {
        assertNull(children("nope"))
        assertNull("a folder is not a song", play("album:al1"))
        assertNull(play("song:album:al1"))
        assertNull(play("song:nope|0|a"))
        assertNull(play(""))
    }

    @Test fun onlyTheLastFewListsAreKeptAndForgettingAsksAgain() {
        children("album:al1")
        children("album:al1")
        assertEquals("shown twice, asked once", 1, asked.count { it == "album al1" })
        browse.forget()
        children("album:al1")
        assertEquals(2, asked.count { it == "album al1" })
        // Many other lists shown since: the old one is asked for again.
        repeat(9) { children("artist:x$it") }
        children("album:al1")
        assertEquals(3, asked.count { it == "album al1" })
    }
}
