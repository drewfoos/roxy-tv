package tv.roxy.tv.music

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.ui.phone.PhoneTheme
import tv.roxy.tv.ui.phone.music.MusicBar
import tv.roxy.tv.ui.phone.music.MusicColors
import tv.roxy.tv.ui.phone.music.NowPlayingPage
import tv.roxy.tv.ui.phone.music.PlayerHands
import tv.roxy.tv.ui.phone.music.musicBarShown
import tv.roxy.tv.ui.phone.music.played

/**
 * The music's player as the app sees it: what a song is to the player and to the system's
 * controls, who may work the player, what the pages are told of it, and the bar and the
 * now-playing page that show it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class MusicPlayerTest {
    @get:Rule val compose = createComposeRule()

    private val song = MusicTrack(id = "t1", title = "Blue Hour", artist = "Mara Voss, Kite", album = "Tidelands", art = "0a1b", durationMs = 200_000)

    // ---- a song, to the player

    @Test fun aSongIsKnownToThePlayerByItsIdAndFetchedFromTheServerAsTheFileItIs() {
        val item = songItem(song, "http://roxy.test:8097", "http://roxy.test:8097/v1/music/art/0a1b?w=640")
        assertEquals("t1", item.mediaId)
        assertEquals("http://roxy.test:8097/v1/music/tracks/t1/stream", item.localConfiguration?.uri.toString())
        assertEquals("what the notification and the lock screen say", listOf("Blue Hour", "Mara Voss, Kite", "Tidelands"), listOf(item.mediaMetadata.title, item.mediaMetadata.artist, item.mediaMetadata.albumTitle).map { it.toString() })
        assertEquals("http://roxy.test:8097/v1/music/art/0a1b?w=640", item.mediaMetadata.artworkUri.toString())
    }

    @Test fun aSongWithNoCoverHasNoneAndAnIdCannotLeaveItsPlaceInTheAddress() {
        val item = songItem(song.copy(id = "a/b?c d", album = null), "http://roxy.test", null)
        assertNull(item.mediaMetadata.artworkUri)
        assertNull(item.mediaMetadata.albumTitle)
        assertEquals("http://roxy.test/v1/music/tracks/a%2Fb%3Fc%20d/stream", item.localConfiguration?.uri.toString())
    }

    // ---- who may work it, and when it stays

    @Test fun onlyTheAppAndWhatTheSystemVouchesForMayWorkThePlayer() {
        assertTrue("the app itself", MusicService.mayControl("tv.roxy.tv", own = "tv.roxy.tv", trusted = false))
        assertTrue("the system's controls, a headset, a car", MusicService.mayControl("com.android.systemui", own = "tv.roxy.tv", trusted = true))
        assertFalse("another app on the phone", MusicService.mayControl("com.example.other", own = "tv.roxy.tv", trusted = false))
    }

    @Test fun aSongIsMeantToPlayWhileItIsFetchedAndNotAtTheQueuesEndOrWhenTheSystemHoldsItBack() {
        assertTrue("it sounds", MusicService.meantToPlay(true, Player.STATE_READY, suppressed = false))
        assertTrue("still being fetched: it plays, to the server", MusicService.meantToPlay(true, Player.STATE_BUFFERING, suppressed = false))
        assertFalse("paused", MusicService.meantToPlay(false, Player.STATE_READY, suppressed = false))
        assertFalse("the queue's end", MusicService.meantToPlay(true, Player.STATE_ENDED, suppressed = false))
        assertFalse("given up on", MusicService.meantToPlay(true, Player.STATE_IDLE, suppressed = false))
        assertFalse("a call came in", MusicService.meantToPlay(true, Player.STATE_READY, suppressed = true))
    }

    @Test fun aSongsLengthIsThePlayersOwnOnceItKnowsItElseTheLibrarys() {
        assertEquals(201_000L, MusicService.songLength(201_000, 200_000))
        assertEquals("the player does not know yet", 200_000L, MusicService.songLength(androidx.media3.common.C.TIME_UNSET, 200_000))
        assertEquals(200_000L, MusicService.songLength(0, 200_000))
        assertEquals("nobody knows: no listen is counted by it", 0L, MusicService.songLength(androidx.media3.common.C.TIME_UNSET, null))
        assertEquals(0L, MusicService.songLength(androidx.media3.common.C.TIME_UNSET, 0))
        assertEquals("and the player is told the library's, for as long as it has none", 200_000L, songItem(MusicTrack(id = "t", durationMs = 199_000, measuredMs = 200_000), "http://roxy", null).mediaMetadata.durationMs)
        assertNull(songItem(MusicTrack(id = "t"), "http://roxy", null).mediaMetadata.durationMs)
    }

    @Test fun previousStartsTheSongOverOnceItIsThreeSecondsInOrWithNoSongBeforeIt() {
        assertFalse("at once: the song before", MusicService.previousStartsOver(0, hasPrevious = true))
        assertFalse(MusicService.previousStartsOver(3_000, hasPrevious = true))
        assertTrue(MusicService.previousStartsOver(3_001, hasPrevious = true))
        assertTrue("the queue's first song", MusicService.previousStartsOver(0, hasPrevious = false))
    }

    @Test fun theServiceOutlivesTheAppsWindowOnlyForASongThatPlaysOrIsAboutTo() {
        assertTrue("playing", MusicService.staysAfterSwipe(playWhenReady = true, songs = 3))
        assertFalse("paused", MusicService.staysAfterSwipe(playWhenReady = false, songs = 3))
        assertFalse("nothing in it", MusicService.staysAfterSwipe(playWhenReady = true, songs = 0))
    }

    // ---- what the pages are told

    @Test fun thePagesAreToldWhatPlaysAndWhetherItIsStillBeingFetched() {
        val playing = nowPlaying(song, isPlaying = true, playWhenReady = true, state = Player.STATE_READY, index = 2, count = 6)
        assertEquals(NowPlaying(song, playing = true, loading = false, index = 2, count = 6), playing)
        assertTrue(playing.active)
        assertTrue("meant to play, still fetching", nowPlaying(song, isPlaying = false, playWhenReady = true, state = Player.STATE_BUFFERING, index = 0, count = 1).loading)
        assertFalse("paused while it fetches is paused, not loading", nowPlaying(song, isPlaying = false, playWhenReady = false, state = Player.STATE_BUFFERING, index = 0, count = 1).loading)
        assertFalse("an empty player shows no bar", nowPlaying(null, isPlaying = false, playWhenReady = false, state = Player.STATE_IDLE, index = 0, count = 0).active)
    }

    @Test fun onlyOnePlaybackBarIsEverOnScreen() {
        val music = NowPlaying(song, playing = true)
        assertTrue(musicBarShown(music, videoOpen = false))
        assertFalse("a video's player is there, open or docked: its bar, not the music's", musicBarShown(music, videoOpen = true))
        assertFalse("nothing in the player", musicBarShown(NowPlaying(), videoOpen = false))
    }

    @Test fun howFarASongIsIsAShareOfItsLength() {
        assertEquals(0.25f, played(50_000, 200_000), 0.0001f)
        assertEquals("a length not known yet", 0f, played(50_000, 0), 0f)
        assertEquals("never past the end", 1f, played(250_000, 200_000), 0f)
        assertEquals(0f, played(-5, 200_000), 0f)
    }

    // ---- the bar

    private var toggled = 0
    private var nexts = 0
    private var previouses = 0
    private var opened = 0
    private var closed = 0
    private val soughtTo = ArrayList<Long>()
    private val hands = PlayerHands(toggle = { toggled++ }, next = { nexts++ }, previous = { previouses++ }, seekTo = { soughtTo += it }, position = { 50_000 }, duration = { 200_000 })

    private fun bar(now: NowPlaying) {
        compose.mainClock.autoAdvance = false // the bar asks where the song is for as long as it is shown
        compose.setContent { PhoneTheme { MusicColors { MusicBar(now, hands, onOpen = { opened++ }) } } }
        compose.mainClock.advanceTimeBy(100)
    }

    private fun texts(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun theBarSaysWhatPlaysAndPausesItOrGoesOn() {
        bar(NowPlaying(song, playing = true, index = 0, count = 3))
        assertEquals(listOf(1, 1), listOf("Blue Hour", "Mara Voss, Kite").map { texts(it) })
        compose.onAllNodes(hasContentDescription("Pause")).assertCountEquals(1)
        compose.onNodeWithTag("music-bar-toggle").performClick()
        compose.onNodeWithTag("music-bar-next").performClick()
        assertEquals(listOf(1, 1, 0), listOf(toggled, nexts, opened))
    }

    @Test fun aPausedSongsButtonSaysPlayAndAPressElsewhereOnTheBarOpensThePlayer() {
        bar(NowPlaying(song, playing = false, index = 0, count = 3))
        compose.onAllNodes(hasContentDescription("Play")).assertCountEquals(1)
        compose.onAllNodes(hasContentDescription("Now playing: Blue Hour, Mara Voss, Kite. Open the player")).assertCountEquals(1)
        compose.onAllNodes(hasContentDescription("Now playing: Blue Hour, Mara Voss, Kite. Open the player"))[0].performClick()
        assertEquals(1 to 0, opened to toggled)
    }

    @Test fun whileASongIsFetchedTheBarShowsACircleInThePlayButtonsPlace() {
        bar(NowPlaying(song, playing = false, loading = true, index = 0, count = 3))
        compose.onAllNodes(hasTestTag("music-bar-loading"), useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodes(hasTestTag("music-bar-toggle")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("music-bar-next")).assertCountEquals(1)
    }

    @Test fun anEmptyPlayerDrawsNoBar() {
        bar(NowPlaying())
        compose.onAllNodes(hasTestTag("music-bar")).assertCountEquals(0)
    }

    // ---- the now-playing page

    private fun page(now: NowPlaying) {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { MusicColors { NowPlayingPage(now, hands, onClose = { closed++ }) } } }
        compose.mainClock.advanceTimeBy(100)
    }

    @Test fun thePlayerSaysWhichSongOfHowManyAndWhereItIs() {
        page(NowPlaying(song, playing = true, index = 1, count = 6))
        assertEquals(listOf(1, 1, 1), listOf("2 of 6", "Blue Hour", "Mara Voss, Kite").map { texts(it) })
        assertEquals("where it is and how long it is", listOf(1, 1), listOf("0:50", "3:20").map { texts(it) })
    }

    @Test fun itsButtonsWorkThePlayerAndItsArrowPutsItAway() {
        page(NowPlaying(song, playing = true, index = 1, count = 6))
        compose.onNodeWithTag("now-playing-previous").performClick()
        compose.onNodeWithTag("now-playing-toggle").performClick()
        compose.onNodeWithTag("now-playing-next").performClick()
        assertEquals(listOf(1, 1, 1, 0), listOf(previouses, toggled, nexts, closed))
        compose.onNodeWithTag("now-playing-close").performClick()
        assertEquals(1, closed)
    }

    @Test fun lettingGoOfTheLineSendsTheSongThere() {
        page(NowPlaying(song, playing = true, index = 0, count = 1))
        compose.onNodeWithTag("now-playing-seek").performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        compose.mainClock.advanceTimeBy(100)
        assertEquals("once, to half of its length", listOf(100_000L), soughtTo)
    }
}
