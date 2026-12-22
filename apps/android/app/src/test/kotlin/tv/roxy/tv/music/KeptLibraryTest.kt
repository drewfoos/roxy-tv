package tv.roxy.tv.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.api.ArtistRef
import tv.roxy.tv.api.MusicTrack

/**
 * The music side with the server away is a library made of what is kept on the phone
 * (offline audit 2026-12-20, OM-2): its songs, albums, artists, genres, playlists and
 * liked songs, each page of them, and a search, all from the kept songs' index and the kept
 * groups, with no server.
 */
class KeptLibraryTest {
    private fun t(id: String, title: String, album: String? = null, albumId: String? = null, track: Int? = null, disc: Int? = null, artist: String = "Kite", artistId: String = "ar-kite", plays: Int = 0, genres: List<String> = emptyList(), favorite: Boolean = false, year: Int? = null, credits: List<ArtistRef> = emptyList()) =
        MusicTrack(id = id, title = title, artist = artist, artistId = artistId, artists = credits, album = album, albumId = albumId, track = track, disc = disc, playCount = plays, genres = genres, favorite = favorite, year = year, durationMs = 200_000, art = "art-" + (albumId ?: id))

    private val blue = t("t1", "Blue Hour", "Tidelands", "al1", track = 2, plays = 9, genres = listOf("Dream Pop"), year = 2021)
    private val salt = t("t2", "Saltwater", "Tidelands", "al1", track = 1, plays = 3, genres = listOf("dream pop"), year = 2021)
    private val lanterns = t("t3", "Lanterns", "Tidelands", "al1", track = 1, disc = 2, year = 2021)
    private val zero = t("t4", "Zéro", "Northern Line", "al2", track = 1, artist = "Mara Voss & Kite", artistId = "ar-mara", credits = listOf(ArtistRef("ar-mara", "Mara Voss"), ArtistRef("ar-kite", "Kite")), favorite = true, year = 2019)
    private val away = t("t5", "The Away Song", artist = "Mara Voss", artistId = "ar-mara")

    /** Kept: the five, one by one (the last kept first in the index's own order); [notHere] waits still. */
    private fun index(vararg songs: MusicTrack, notHere: List<MusicTrack> = emptyList(), groups: Map<String, Set<String>> = emptyMap()) = KeptIndex(
        songs.mapIndexed { i, s -> s.id to KeptSong(s, groups[s.id] ?: setOf(KEPT_ALONE), KeptState.Kept, addedAt = 100L + i) }.toMap() +
            notHere.associate { it.id to KeptSong(it, setOf(KEPT_ALONE), KeptState.Waiting, addedAt = 1L) },
    )

    @Test fun onlySongsThatAreOnThePhoneAreInIt() {
        val lib = KeptLibrary(index(blue, salt, notHere = listOf(zero)))
        assertEquals("the one kept last first", listOf("t2", "t1"), lib.tracks.map { it.id })
        assertFalse("one still to come is not here", lib.has("t4"))
        assertTrue(KeptLibrary(KeptIndex()).isEmpty)
    }

    @Test fun songsAreSortedAsTheLibrarySortsThem() {
        val lib = KeptLibrary(index(blue, salt, zero, away))
        assertEquals("by title, an article and an accent aside", listOf("The Away Song", "Blue Hour", "Saltwater", "Zéro"), lib.songs("title").map { it.title })
        assertEquals("plays: the most played first, as the server's own way", listOf("t1", "t2"), lib.songs("plays").take(2).map { it.id })
        assertEquals("turned around", listOf("Zéro", "Saltwater", "Blue Hour", "The Away Song"), lib.songs("title", "desc").map { it.title })
    }

    @Test fun anAlbumHoldsItsSongsThatAreHereInItsOwnOrder() {
        val lib = KeptLibrary(index(blue, lanterns, salt, zero))
        assertEquals(setOf("al1", "al2"), lib.albums.map { it.id }.toSet())
        val tide = lib.album("al1")!!
        assertEquals("Tidelands", tide.album.title)
        assertEquals(3, tide.album.trackCount)
        assertEquals("by disc, then by place", listOf("Saltwater", "Blue Hour", "Lanterns"), tide.tracks.map { it.title })
        assertEquals("art-al1", tide.album.art)
        assertNull("an album none of whose songs is here", lib.album("al9"))
    }

    @Test fun anArtistIsEveryoneASongCredits() {
        val lib = KeptLibrary(index(blue, zero, away))
        assertEquals(setOf("ar-kite", "ar-mara"), lib.artists.map { it.id }.toSet())
        val mara = lib.artist("ar-mara")!!
        assertEquals("Mara Voss", mara.artist.name)
        assertEquals(setOf("t4", "t5"), mara.tracks.map { it.id }.toSet())
        assertEquals("the albums of their songs that are here", listOf("al2"), mara.albums.map { it.id })
        assertEquals("a guest on a song has it too", setOf("t1", "t4"), lib.artist("ar-kite")!!.tracks.map { it.id }.toSet())
        assertNull(lib.artist("ar-nobody"))
    }

    @Test fun genresAreOneWhateverTheirCapitals() {
        val lib = KeptLibrary(index(blue, salt, zero))
        assertEquals("one genre, as the server folds them", listOf("dream pop" to 2), lib.genres.map { it.name.lowercase() to it.trackCount })
        assertEquals(listOf("t1", "t2"), lib.genre("dream pop").second.map { it.id }.sorted())
    }

    @Test fun aPlaylistIsItsSongsThatAreHereInItsOwnOrder() {
        val flight = KeptGroup(groupKey(GROUP_PLAYLIST, "pl1"), "Flight", profile = "p1", order = listOf("t4", "t2", "t9", "t1"))
        val other = KeptGroup(groupKey(GROUP_PLAYLIST, "pl2"), "Hers", profile = "p2")
        val idx = index(blue, salt, zero, groups = mapOf("t1" to setOf("playlist:pl1"), "t2" to setOf("playlist:pl1", "playlist:pl2"), "t4" to setOf("playlist:pl1")))
        val lib = KeptLibrary(idx, listOf(flight, other), profile = "p1")
        assertEquals("the profile's own playlists only", listOf("Flight"), lib.playlists.map { it.name })
        assertEquals(3, lib.playlists.single().trackCount)
        assertEquals("in the playlist's order (t9 is not here)", listOf("t4", "t2", "t1"), lib.playlist("pl1")!!.tracks.map { it.id })
        assertNull("another profile's", lib.playlist("pl2"))
    }

    @Test fun theLikedSongsAreTheKeptLikedSongsAndAnyKeptSongLiked() {
        val liked = KeptGroup(groupKey(GROUP_LIKED, "p1"), "Liked songs", profile = "p1", order = listOf("t2", "t1"))
        val idx = index(blue, salt, zero, groups = mapOf("t1" to setOf("liked:p1"), "t2" to setOf("liked:p1")))
        assertEquals("in the order liked, then a song kept otherwise that the library said is liked", listOf("t2", "t1", "t4"), KeptLibrary(idx, listOf(liked), "p1").liked().map { it.id })
    }

    @Test fun theSearchFindsEveryWordCapitalsAndAccentsAside() {
        val lib = KeptLibrary(index(blue, salt, zero, away))
        assertEquals(listOf("t4"), lib.search("zero").tracks.map { it.id })
        assertEquals("every word, anywhere in the title, artist or album", listOf("t1"), lib.search("hour tidelands").tracks.map { it.id })
        assertEquals(listOf("al2"), lib.search("northern").albums.map { it.id })
        assertEquals(listOf("ar-mara"), lib.search("mara").artists.map { it.id })
        assertTrue(lib.search("   ").tracks.isEmpty())
        assertTrue("nothing that is not on the phone", lib.search("glasshouse").tracks.isEmpty())
    }

    @Test fun theWordsWithNoNetworkSayNoNetworkAndPointAtTheMusic() {
        val off = musicAwayWords(tv.roxy.tv.data.Link.Airplane, kept = 12)
        assertEquals("You're offline", off.title)
        assertFalse("no server to blame on a plane", "server" in off.body.lowercase())
        assertTrue(off.body, "12 songs on this phone" in off.body)
        val away = musicAwayWords(tv.roxy.tv.data.Link.ServerAway, kept = 0)
        assertTrue(away.body, "isn't answering" in away.body)
        for (w in listOf(off, away)) {
            assertFalse("never the shows' words", "Episodes" in w.body || "download" in w.body.lowercase())
        }
        val one = musicAwayWords(tv.roxy.tv.data.Link.NoNetwork, 1).body
        assertTrue(one, "The song on this phone is ready" in one)
    }
}
