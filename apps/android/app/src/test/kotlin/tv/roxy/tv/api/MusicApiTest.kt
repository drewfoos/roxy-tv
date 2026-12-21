package tv.roxy.tv.api

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session
import java.io.IOException

/**
 * The music library as the server sends it (docs/api/music.md): the app reads each answer
 * as it is, asks for a list the way the server takes it, and reads a list longer than a
 * page to its end. The answers here are made up, in the server's own shape.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MusicApiTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    /** A song with everything the server can say of one. */
    private val whole = """{"id":"t-full","title":"Blue Hour","artist":"Mara Voss, Kite","artistId":"ar-1",
        "artists":[{"id":"ar-1","name":"Mara Voss"},{"id":"ar-2","name":"Kite"}],
        "albumId":"al-1","album":"Tidelands","albumArtist":"Mara Voss","disc":1,"track":3,"year":2021,
        "genres":["Dream Pop","Shoegaze"],"durationMs":201500,"container":"flac","codec":"flac","bitrate":2890000,
        "sampleRate":96000,"bitDepth":24,"channels":2,"lossless":true,"size":72811234,"art":"0a1b2c3d4e5f60718293a4b5c6d7e8f901234567",
        "lyrics":"lrc","gainTrack":-7.25,"gainAlbum":-6.5,"loudness":-10.8,"peak":-0.3,"albumLoudness":-11.4,"albumPeak":-0.1,
        "measuredMs":201433,"favorite":true,"playCount":12,"lastPlayedAt":"2026-12-01T19:04:05Z","addedAt":"2026-03-02T10:00:00Z"}"""

    /** One with only what every song has: no album, never measured, never played. */
    private val bare = """{"id":"t-bare","title":"Untitled 4","artist":"Kite","artistId":"ar-2","durationMs":95000,
        "container":"mp3","codec":"mp3","lossless":false,"size":3800000,"favorite":false,"playCount":0,"addedAt":"2026-05-06T07:08:09Z"}"""

    private val album = """{"id":"al-1","title":"Tidelands","artistId":"ar-1","artist":"Mara Voss","year":2021,
        "art":"0a1b2c3d4e5f60718293a4b5c6d7e8f901234567","trackCount":9,"durationMs":2400000,"addedAt":"2026-03-02T10:00:00Z",
        "favorite":false,"genres":["Dream Pop"],"playCount":40,"lastPlayedAt":"2026-12-01T19:04:05Z"}"""

    private val artist = """{"id":"ar-1","name":"Mara Voss","art":"99aa","trackCount":14,"albumCount":2,"favorite":true,"playCount":51}"""

    /** A thousand songs: a page that came full. */
    private fun fullPage(from: Int) = (from until from + 1000).joinToString(",") { """{"id":"t$it","title":"Song $it","artist":"Kite","artistId":"ar-2","durationMs":1000,"container":"mp3","codec":"mp3","lossless":false,"size":1,"favorite":false,"playCount":0,"addedAt":"2026-01-01T00:00:00Z"}""" }

    private val server = RecordingServer { r ->
        when (r.path) {
            "/v1/music" -> 200 to """{"counts":{"tracks":816,"albums":57,"artists":300},"scanning":false,"version":4411,"shape":903,"marks":77,
                "recentlyAdded":[{"album":$album},{"track":$bare}],"recentlyPlayed":[$whole],"mostPlayed":[$whole,$bare]}"""
            "/v1/music/tracks" -> when {
                r.query.contains("ids=") -> 200 to """{"total":2,"tracks":[$bare,$whole],"version":5,"shape":3}"""
                r.query.contains("album=al-long") && r.query.contains("offset=1000") -> 200 to """{"total":1002,"tracks":[$whole,$bare],"version":5,"shape":3}"""
                r.query.contains("album=al-long") -> 200 to """{"total":1002,"tracks":[${fullPage(0)}],"version":5,"shape":3}"""
                r.query.contains("sort=random") -> 200 to """{"total":2,"tracks":[$bare,$whole],"version":5,"shape":3,"seed":6001234567890123}"""
                else -> 200 to """{"total":2,"tracks":[$whole,$bare],"version":5,"shape":3}"""
            }
            "/v1/music/albums" -> 200 to """{"total":1,"albums":[$album],"version":5,"shape":3}"""
            "/v1/music/artists" -> 200 to """{"total":1,"artists":[$artist],"version":5,"shape":3}"""
            "/v1/music/genres" -> 200 to """{"genres":[{"name":"Dream Pop","trackCount":31,"albumCount":4},{"name":"Shoegaze","trackCount":9,"albumCount":1}],"version":5,"shape":3}"""
            "/v1/music/albums/al-1" -> 200 to """{"album":$album,"tracks":[$whole]}"""
            "/v1/music/albums/al-long" -> 200 to """{"album":$album,"tracks":[${fullPage(0)}]}"""
            "/v1/music/artists/ar-1" -> 200 to """{"artist":$artist,"tracks":[$whole],"albums":[$album]}"""
            "/v1/music/playlists" -> if (r.method == "POST") (if (r.body.contains("\"Full\"")) 400 to """{"error":"You have as many playlists as a profile can have.","code":"too_many_playlists"}""" else 201 to """{"id":"pl-9","name":"Morning walks","trackCount":2,"durationMs":296500,"art":["0a1b"]}""")
            else 200 to """{"playlists":[{"id":"pl-1","name":"Late drives","trackCount":2,"durationMs":296500,"art":["0a1b","0c2d"],"createdAt":"2026-06-01T00:00:00Z","updatedAt":"2026-06-02T00:00:00Z"}]}"""
            "/v1/music/playlists/pl-1" -> if (r.method == "PATCH") 200 to """{"id":"pl-1","name":"Night drives","trackCount":2,"durationMs":296500,"art":[]}""" else if (r.method == "DELETE") 204 to "" else 200 to """{"playlist":{"id":"pl-1","name":"Late drives","trackCount":2,"durationMs":296500,"art":[],"createdAt":"2026-06-01T00:00:00Z","updatedAt":"2026-06-02T00:00:00Z"},
                "tracks":[${bare.replaceFirst("{", """{"entryId":31,""")},${bare.replaceFirst("{", """{"entryId":32,""")}]}"""
            "/v1/music/search" -> 200 to """{"artists":[$artist],"albums":[],"tracks":[$bare]}"""
            "/v1/music/tracks/t-full/played" -> 200 to (if (r.body.contains("777")) """{"playCount":13,"counted":true}""" else """{"playCount":13,"counted":false}""")
            "/v1/music/tracks/gone/played" -> 404 to """{"error":"No such song.","code":"not_found"}"""
            "/v1/music/playing" -> 204 to ""
            "/v1/music/tracks/t-full/lyrics" -> 200 to """{"source":"lrc","synced":true,"lines":[{"ms":0,"text":"The light goes down"},{"ms":4000,"text":"over the water"},{"ms":9000,"text":""}]}"""
            "/v1/music/tracks/t-bare/lyrics" -> 404 to """{"error":"This song has no lyrics.","code":"not_found"}"""
            "/v1/music/radio" -> if (r.query.contains("artist=gone")) 404 to """{"error":"No such artist.","code":"not_found"}""" else 200 to """{"tracks":[$bare,$whole],"seed":42}"""
            "/v1/music/playlists/pl-1/remove" -> 200 to """{"id":"pl-1","name":"Late drives","trackCount":1,"durationMs":0,"art":[]}"""
            "/v1/music/playlists/pl-1/tracks" -> 200 to """{"id":"pl-1","name":"Late drives","trackCount":4,"durationMs":0,"art":[],"added":[{"entryId":33,"trackId":"t-full"},{"entryId":34,"trackId":"t-bare"}]}"""
            "/v1/music/favorites/track/t-full", "/v1/music/favorites/album/al-1" -> 204 to ""
            "/v1/music/favorites/artist/gone" -> 404 to """{"error":"No such artist.","code":"not_found"}"""
            "/v1/music/albums/gone" -> 404 to """{"error":"No such album.","code":"not_found"}"""
            "/v1/music/albums/portal" -> 200 to "<html>Sign in to the hotel's Wi-Fi</html>"
            else -> 404 to """{"error":"not found"}"""
        }
    }
    private val prefs = Prefs(context, scope)
    private val api = RoxyApi(prefs)
    private val music get() = api.music

    init {
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "account-token", profileId = "p-1")) }
    }

    @After fun stop() { server.close(); scope.cancel() }

    private fun asked(path: String) = server.seen.filter { it.path == path }.map { it.query }

    @Test fun theLibrarysHomeIsReadAsTheServerSendsIt() {
        val h = runBlocking { music.home() }
        assertEquals(MusicCounts(tracks = 816, albums = 57, artists = 300), h.counts)
        assertEquals("the counters a client that keeps lists compares", listOf<Long?>(4411, 903, 77), listOf(h.version, h.shape, h.marks))
        assertFalse(h.scanning)
        assertEquals("an album that came in is one tile, a lone song another", listOf("al-1", null), h.recentlyAdded.map { it.album?.id })
        assertEquals(listOf(null, "t-bare"), h.recentlyAdded.map { it.track?.id })
        assertEquals(listOf("t-full"), h.recentlyPlayed.map { it.id })
        assertEquals(listOf("t-full", "t-bare"), h.mostPlayed.map { it.id })
    }

    @Test fun theSignInAndTheProfileGoWithAMusicCall() {
        runBlocking { music.home() }
        val r = server.seen.last { it.path == "/v1/music" }
        assertEquals("Bearer account-token", r.header("Authorization"))
        assertEquals("favourites and listens are a profile's", "p-1", r.header("X-Roxy-Profile"))
    }

    @Test fun aSongCarriesEverythingTheServerSaysOfIt() {
        val t = runBlocking { music.tracks() }.tracks.first()
        assertEquals(listOf("t-full", "Blue Hour", "Mara Voss, Kite", "ar-1"), listOf(t.id, t.title, t.artist, t.artistId))
        assertEquals("everyone credited, the main artist first", listOf(ArtistRef("ar-1", "Mara Voss"), ArtistRef("ar-2", "Kite")), t.artists)
        assertEquals(listOf<Any?>("al-1", "Tidelands", "Mara Voss", 1, 3, 2021), listOf(t.albumId, t.album, t.albumArtist, t.disc, t.track, t.year))
        assertEquals(listOf("Dream Pop", "Shoegaze"), t.genres)
        assertEquals(listOf<Any?>(201500L, 72811234L, "flac", "flac", 2890000, 96000, 24, 2, true), listOf(t.durationMs, t.size, t.container, t.codec, t.bitrate, t.sampleRate, t.bitDepth, t.channels, t.lossless))
        assertEquals("0a1b2c3d4e5f60718293a4b5c6d7e8f901234567", t.art)
        assertEquals("lrc", t.lyrics)
        assertEquals("what the levelling goes by", listOf<Double?>(-7.25, -6.5, -10.8, -0.3, -11.4, -0.1), listOf(t.gainTrack, t.gainAlbum, t.loudness, t.peak, t.albumLoudness, t.albumPeak))
        assertEquals("how long the sound really is", 201433L, t.measuredMs)
        assertEquals(listOf<Any?>(true, 12, "2026-12-01T19:04:05Z", "2026-03-02T10:00:00Z"), listOf(t.favorite, t.playCount, t.lastPlayedAt, t.addedAt))
        assertNull("only a playlist's songs have a place", t.entryId)
    }

    @Test fun whatTheServerLeavesOutIsNotMadeUp() {
        val t = runBlocking { music.tracks() }.tracks[1]
        assertEquals("t-bare", t.id)
        assertEquals("a song with no album has none", listOf<Any?>(null, null, null, null, null, null), listOf(t.albumId, t.album, t.albumArtist, t.disc, t.track, t.year))
        assertEquals("one not measured yet has no loudness: the player must not level it by a made-up 0", listOf<Double?>(null, null, null, null, null, null), listOf(t.gainTrack, t.gainAlbum, t.loudness, t.peak, t.albumLoudness, t.albumPeak))
        assertNull(t.measuredMs)
        assertEquals(listOf<Any?>(null, null, null, null, null, null), listOf(t.art, t.lyrics, t.bitrate, t.sampleRate, t.bitDepth, t.lastPlayedAt))
        assertTrue(t.artists.isEmpty() && t.genres.isEmpty())
    }

    @Test fun aListIsAskedForTheWayTheServerTakesIt() {
        runBlocking {
            music.tracks(TracksQuery(sort = "added", favorite = true, limit = 50))
            music.albums(AlbumsQuery(sort = "year", dir = "asc", artist = "ar-1", singles = true))
            music.artists(ArtistsQuery(sort = "tracks", limit = 12))
        }
        assertEquals("sort=added&favorite=1&limit=50", asked("/v1/music/tracks").last())
        assertEquals("sort=year&dir=asc&artist=ar-1&singles=1", asked("/v1/music/albums").last())
        assertEquals("sort=tracks&limit=12", asked("/v1/music/artists").last())
    }

    @Test fun albumsArtistsGenresAndPlaylistsAreRead() {
        val a = runBlocking { music.albums() }.albums.single()
        assertEquals(listOf<Any?>("al-1", "Tidelands", "ar-1", "Mara Voss", 2021, 9, 2400000L, listOf("Dream Pop"), 40), listOf(a.id, a.title, a.artistId, a.artist, a.year, a.trackCount, a.durationMs, a.genres, a.playCount))
        val ar = runBlocking { music.artists() }.artists.single()
        assertEquals(listOf<Any?>("ar-1", "Mara Voss", "99aa", 14, 2, true, 51, null), listOf(ar.id, ar.name, ar.art, ar.trackCount, ar.albumCount, ar.favorite, ar.playCount, ar.lastPlayedAt))
        assertEquals(listOf(MusicGenre("Dream Pop", 31, 4), MusicGenre("Shoegaze", 9, 1)), runBlocking { music.genres() })
        val p = runBlocking { music.playlists() }.single()
        assertEquals(listOf<Any?>("pl-1", "Late drives", 2, 296500L, listOf("0a1b", "0c2d")), listOf(p.id, p.name, p.trackCount, p.durationMs, p.art))
    }

    @Test fun anAlbumsAndAnArtistsPageComeWithTheirSongs() {
        val al = runBlocking { music.album("al-1") }
        assertEquals("Tidelands" to listOf("t-full"), al.album.title to al.tracks.map { it.id })
        val ar = runBlocking { music.artist("ar-1") }
        assertEquals(listOf<Any?>("Mara Voss", listOf("t-full"), listOf("al-1")), listOf(ar.artist.name, ar.tracks.map { it.id }, ar.albums.map { it.id }))
    }

    @Test fun anAlbumLongerThanAPageIsReadToItsEnd() {
        val al = runBlocking { music.album("al-long") }
        assertEquals("the page that came full is read on as a list of the album's songs", 1002, al.tracks.size)
        assertEquals(listOf("t0", "t999", "t-full", "t-bare"), listOf(al.tracks[0].id, al.tracks[999].id, al.tracks[1000].id, al.tracks[1001].id))
        assertEquals("in the album's own order, a page at a time", listOf("sort=album&album=al-long&limit=1000&offset=0", "sort=album&album=al-long&limit=1000&offset=1000"), asked("/v1/music/tracks"))
    }

    @Test fun aSongHasItsPlaceInAPlaylist() {
        val p = runBlocking { music.playlist("pl-1") }
        assertEquals("the same song twice is two places", listOf("t-bare" to 31L, "t-bare" to 32L), p.tracks.map { it.id to it.entryId })
        assertEquals("Late drives", p.playlist.name)
    }

    @Test fun aSearchSendsItsWordsAndReadsAFewOfEach() {
        val s = runBlocking { music.search("mara voss") }
        assertEquals("q=mara+voss", asked("/v1/music/search").single())
        assertEquals(listOf(listOf("ar-1"), emptyList(), listOf("t-bare")), listOf(s.artists.map { it.id }, s.albums.map { it.id }, s.tracks.map { it.id }))
    }

    @Test fun aListenIsSentWithTheMomentItCountedAndTheAnswerSaysWhetherItDid() {
        val first = runBlocking { music.played("t-full", at = 777) }
        assertEquals(Played(playCount = 13, counted = true), first)
        val sent = server.seen.last { it.path == "/v1/music/tracks/t-full/played" }
        assertEquals("POST" to """{"at":777}""", sent.method to sent.body)
        assertEquals("the profile in use", "p-1", sent.header("X-Roxy-Profile"))
        assertEquals("the same listen sent again is not counted twice", false, runBlocking { music.played("t-full", at = 778) }.counted)
    }

    @Test fun songsAreAskedForByIdAHundredAndFiftyAtATime() {
        // 320 ids, one of them twice: three requests, each id once.
        val ids = (1..320).map { "t$it" } + "t7"
        val found = runBlocking { music.tracksByIds(ids) }
        val asked = asked("/v1/music/tracks").filter { it.contains("ids=") }
        assertEquals("five hundred ids are more address than a proxy in front of the server may take", listOf(150, 150, 20), asked.map { q -> java.net.URLDecoder.decode(q.substringAfter("ids=").substringBefore("&"), "UTF-8").split(",").size })
        assertEquals((1..320).map { "t$it" }, asked.flatMap { q -> java.net.URLDecoder.decode(q.substringAfter("ids=").substringBefore("&"), "UTF-8").split(",") })
        assertTrue("and each asks for as many songs as it names", asked.all { it.contains("limit=150") })
        assertEquals("what comes back is what is there", listOf("t-bare", "t-full", "t-bare", "t-full", "t-bare", "t-full"), found.map { it.id })
        assertEquals("asked for nothing, nothing is asked", emptyList<MusicTrack>(), runBlocking { music.tracksByIds(emptyList()) })
        assertEquals(3, asked("/v1/music/tracks").count { it.contains("ids=") })
    }

    @Test fun aPlaylistIsMadeWithItsNameAndTheSongsItStartsWith() {
        val made = runBlocking { music.createPlaylist("Morning walks", listOf("t-full", "t-bare")) }
        val sent = server.seen.last { it.path == "/v1/music/playlists" && it.method == "POST" }
        assertEquals("""{"name":"Morning walks","trackIds":["t-full","t-bare"]}""", sent.body)
        assertEquals(listOf("pl-9", "Morning walks", 2), listOf(made.id, made.name, made.trackCount))
        // A name that needs escaping goes as it is, and a playlist can start empty.
        runBlocking { music.createPlaylist("Rock \"n\" roll") }
        assertEquals("""{"name":"Rock \"n\" roll","trackIds":[]}""", server.seen.last { it.method == "POST" }.body)
        val refused = runCatching { runBlocking { music.createPlaylist("Full") } }.exceptionOrNull() as ApiException
        assertEquals("the server's own words, for the window that asked for the name", "You have as many playlists as a profile can have.", refused.message)
    }

    @Test fun aPlaylistIsRenamedDeletedAndRidOfAnEntryByItsOwnId() {
        val renamed = runBlocking { music.renamePlaylist("pl-1", "Night drives") }
        val patch = server.seen.last { it.path == "/v1/music/playlists/pl-1" }
        assertEquals(listOf("PATCH", """{"name":"Night drives"}""", "Night drives"), listOf(patch.method, patch.body, renamed.name))
        val after = runBlocking { music.removeFromPlaylist("pl-1", listOf(32L)) }
        val remove = server.seen.last { it.path == "/v1/music/playlists/pl-1/remove" }
        assertEquals(listOf<Any?>("POST", """{"entryIds":[32]}""", 1), listOf(remove.method, remove.body, after.trackCount))
        runBlocking { music.deletePlaylist("pl-1") }
        assertEquals("DELETE", server.seen.last { it.path == "/v1/music/playlists/pl-1" }.method)
    }

    @Test fun songsAreAddedToAPlaylistInTheOrderGiven() {
        val after = runBlocking { music.addToPlaylist("pl-1", listOf("t-full", "t-bare")) }
        val sent = server.seen.last { it.path == "/v1/music/playlists/pl-1/tracks" }
        assertEquals("POST" to """{"trackIds":["t-full","t-bare"]}""", sent.method to sent.body)
        assertEquals(4, after.trackCount)
    }

    @Test fun aRadioIsAskedForByTheOneThingItIsMadeOfAndItsSongsAreSaidLikeAnyAnswers() {
        val seen = ArrayList<String>()
        music.rowsSeen = { _, kind, rows -> seen += kind + " " + rows.joinToString(",") { it.first } }
        val radio = runBlocking { music.radio(RadioOf("album", "al-1")) }
        assertEquals("album=al-1&limit=50", asked("/v1/music/radio").last())
        assertEquals(listOf("t-bare", "t-full"), radio.map { it.id })
        assertEquals("a heart in a radio gives way to the server's like any other", listOf("track t-bare,t-full"), seen)
        runBlocking { music.radio(RadioOf("track", "t-full"), limit = 20) }
        assertEquals("track=t-full&limit=20", asked("/v1/music/radio").last())
        // A mix asks with its seed, so the same mix is the same songs.
        runBlocking { music.radio(RadioOf("artist", "ar-1", seed = 77L)) }
        assertEquals("artist=ar-1&limit=50&seed=77", asked("/v1/music/radio").last())
        assertEquals(404, (runCatching { runBlocking { music.radio(RadioOf("artist", "gone")) } }.exceptionOrNull() as ApiException).code)
    }

    @Test fun aSongsWordsComeWithWhenEachLineStarts() {
        val words = runBlocking { music.lyrics("t-full") }
        assertEquals(listOf<Any?>("lrc", true, false), listOf(words.source, words.synced, words.cut))
        assertEquals(listOf(0L to "The light goes down", 4000L to "over the water", 9000L to ""), words.lines.map { it.ms to it.text })
        assertEquals("a song that has none is a refusal the caller can tell", 404, (runCatching { runBlocking { music.lyrics("t-bare") } }.exceptionOrNull() as ApiException).code)
    }

    @Test fun aHeartIsGivenWithAPostAndTakenBackWithADelete() {
        runBlocking { music.favorite("track", "t-full", on = true); music.favorite("album", "al-1", on = false) }
        assertEquals(listOf("POST /v1/music/favorites/track/t-full", "DELETE /v1/music/favorites/album/al-1"), server.seen.filter { it.path.startsWith("/v1/music/favorites/") }.map { it.method + " " + it.path })
        val refused = runCatching { runBlocking { music.favorite("artist", "gone", on = true) } }.exceptionOrNull()
        assertEquals("what is not there to be shown cannot be given a heart: the caller is told", 404, (refused as ApiException).code)
    }

    @Test fun everyAnswerSaysWhichSongsAlbumsAndArtistsItHoldsAndWhenItWasAskedFor() {
        var ticks = 100L
        val seen = ArrayList<String>()
        val askedSoFar = ArrayList<Int>()
        music.tick = { askedSoFar += server.seen.size; ++ticks }
        music.rowsSeen = { asked, kind, rows -> seen += "$asked $kind " + rows.joinToString(",") { (id, on) -> id + (if (on) "+" else "-") } }
        val before = server.seen.size
        runBlocking {
            music.tracks()
            // The count is taken when the question is put, not when the answer comes: a heart saved in between is the later word.
            assertEquals(before, askedSoFar.single())
            music.album("al-1")
            music.artist("ar-1")
            music.search("blue")
            music.home()
            music.playlist("pl-1")
            music.albums()
            music.artists()
            music.genres() // holds none of them: nothing is said
        }
        assertEquals(
            listOf(
                "101 track t-full+,t-bare-",
                "102 track t-full+", "102 album al-1-",
                "103 track t-full+", "103 album al-1-", "103 artist ar-1+",
                "104 track t-bare-", "104 artist ar-1+",
                "105 track t-full+,t-full+,t-bare-,t-bare-", "105 album al-1-",
                "106 track t-bare-,t-bare-",
                "107 album al-1-",
                "108 artist ar-1+",
            ),
            seen,
        )
        // Nobody listening: nothing is counted or said, and the answers are what they were.
        music.rowsSeen = null
        assertEquals(2, runBlocking { music.tracks() }.tracks.size)
        assertEquals(108L, ticks)
    }

    @Test fun aListenKeptFromEarlierGoesToTheProfileThatMadeIt() {
        runBlocking { music.played("t-full", at = 777, profileId = "p-other") }
        assertEquals("p-other", server.seen.last { it.path == "/v1/music/tracks/t-full/played" }.header("X-Roxy-Profile"))
    }

    @Test fun aListenOfASongThatIsGoneIsARefusalTheCallerCanTellFromAServerAway() {
        try {
            runBlocking { music.played("gone", at = 1) }
            fail("a song that is not there")
        } catch (e: ApiException) {
            assertEquals(404, e.code)
        }
    }

    @Test fun whatPlaysIsSaidWithThePlayersNameAndItsReportsNumber() {
        runBlocking {
            music.playing("t-full", "playing", positionMs = 42_000, player = "phone-1a2b", seq = 7)
            music.playing(null, "stopped", positionMs = 0, player = "phone-1a2b", seq = 8)
        }
        val (playing, stopped) = server.seen.filter { it.path == "/v1/music/playing" }.map { it.body }
        assertEquals("""{"trackId":"t-full","positionMs":42000,"state":"playing","player":"phone-1a2b","seq":7}""", playing)
        assertEquals("a player that stopped names no song", """{"state":"stopped","player":"phone-1a2b","seq":8}""", stopped)
    }

    @Test fun aRandomListSaysTheOrderItWasDrawnIn() {
        val p = runBlocking { music.tracks(TracksQuery(sort = "random")) }
        assertEquals("a seed of 53 bits is read whole", 6001234567890123L, p.seed)
        assertEquals(listOf("t-bare", "t-full"), p.tracks.map { it.id })
    }

    @Test fun aCoversAddressNamesThePictureAndItsWidth() {
        assertEquals(server.url + "/v1/music/art/0a1b2c3d4e5f60718293a4b5c6d7e8f901234567?w=320", music.artUrl("0a1b2c3d4e5f60718293a4b5c6d7e8f901234567", 320))
        assertEquals(server.url + "/v1/music/art/99aa", music.artUrl("99aa"))
        assertNull("no picture", music.artUrl(null, 320))
        // A name is letters and digits. One that is not would be written into an address as it is.
        for (bad in listOf("", "a/b", "../auth/me", "99aa?w=9999", "99aa#x", "a b", "é")) assertNull("\"$bad\" names no picture", music.artUrl(bad, 320))
    }

    @Test fun aRefusalIsTheSameErrorAsEveryOtherCalls() {
        try {
            runBlocking { music.album("gone") }
            fail("an album that is not there")
        } catch (e: ApiException) {
            assertTrue(e.isNotFound)
            assertEquals("the server's own words and its name for the refusal", "No such album." to "not_found", e.message to e.errorCode)
        }
    }

    @Test fun anAnswerThatIsNotRoxysIsANetworkFailure() {
        try {
            runBlocking { music.album("portal") }
            fail("a page that is not JSON")
        } catch (e: ApiException) {
            fail("not a refusal by the server: $e")
        } catch (e: IOException) {
            // Said as what it is, and never with the address asked (error audit PV-12, rule 9).
            assertTrue(e is NotRoxyAnswer)
            assertFalse(e.message.orEmpty().contains("/v1/"))
        }
    }
}
