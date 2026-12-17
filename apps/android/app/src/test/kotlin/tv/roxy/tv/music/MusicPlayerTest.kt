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
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import tv.roxy.tv.ui.phone.music.BarSwipe
import tv.roxy.tv.ui.phone.music.barSwipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import org.junit.Test
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.geometry.Offset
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

    @Test fun aSongIsLookedAtEverySecondWhileItSoundsAndWhileItIsMeantToAndDoesNot() {
        assertTrue(MusicService.ticks(sounding = true, meant = true))
        assertTrue("it buffers: the server is still to hear that it plays", MusicService.ticks(sounding = false, meant = true))
        assertFalse("paused, or at the queue's end", MusicService.ticks(sounding = false, meant = false))
    }

    // ---- covers for the system's controls

    @Test fun aCoverIsNotReadPastWhatACoverCanBe() {
        val ten = okio.Buffer().write(ByteArray(10) { it.toByte() })
        assertEquals(10, readAtMost(ten, 10).size)
        val more = okio.Buffer().write(ByteArray(11))
        assertTrue("an answer that goes on is refused, not read into memory to its end", runCatching { readAtMost(more, 10) }.exceptionOrNull() is java.io.IOException)
        assertEquals(0, readAtMost(okio.Buffer(), 10).size)
    }

    @Test fun aPictureLargerThanACoverNeedsToBeIsReadAtAFraction() {
        assertEquals("what the app asks for: every pixel", 1, coverSample(640, 640, 1024))
        assertEquals(1, coverSample(1024, 1024, 1024))
        assertEquals(2, coverSample(1025, 10, 1024))
        assertEquals("a 4K picture: a quarter each way", 4, coverSample(3840, 2160, 1024))
        assertEquals("the longer side counts, whichever it is", 8, coverSample(10, 5000, 1024))
    }

    @Test fun theCoverLoadersThreadEndsWithTheServiceAndALoadAskedAfterIsAnAnswerNotACrash() {
        fun threads() = Thread.getAllStackTraces().keys.count { it.name == "music-cover" && it.isAlive }
        val before = threads()
        val covers = CoverLoader(okhttp3.OkHttpClient())
        runCatching { covers.decodeBitmap(ByteArray(8)).get(5, java.util.concurrent.TimeUnit.SECONDS) }
        assertEquals("(a load was made on its thread)", before + 1, threads())
        covers.close()
        val until = System.currentTimeMillis() + 5_000
        while (threads() > before && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals("a thread that waited for ever was one more for every start of the player's service", before, threads())
        val late = covers.decodeBitmap(ByteArray(8))
        assertTrue(late.isDone)
        assertTrue(runCatching { late.get() }.isFailure)
    }

    @Test fun aCoverAskedForAndNotLoadedWhenTheLoaderEndsIsAnsweredNotLeftWaiting() {
        // The first load holds the loader's one thread; the second waits behind it.
        val held = java.util.concurrent.CountDownLatch(1)
        val started = java.util.concurrent.CountDownLatch(1)
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { started.countDown(); held.await(); throw java.io.IOException("no cover") }.build()
        val covers = CoverLoader(http)
        val first = covers.loadBitmap(android.net.Uri.parse("http://roxy.invalid/a"))
        assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val second = covers.loadBitmap(android.net.Uri.parse("http://roxy.invalid/b"))
        covers.close()
        assertTrue("its asker waited for an answer nobody was going to give", second.isDone)
        assertTrue(runCatching { second.get() }.isFailure)
        held.countDown()
        assertTrue("and the one that was being loaded ends too", runCatching { first.get(5, java.util.concurrent.TimeUnit.SECONDS) }.isFailure)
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
    private var cleared = 0
    // Where the song is: a seek moves it at once, as the real player's controller does (it says the place sought
    // before the player has got there).
    private var at = 50_000L
    private val hands = PlayerHands(toggle = { toggled++ }, next = { nexts++ }, previous = { previouses++ }, seekTo = { soughtTo += it; at = it }, position = { at }, duration = { 200_000 }, clear = { cleared++ })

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

    @Test fun aSongThatIsStillFetchedHasACircleRoundItsButtonAndCanBePaused() {
        bar(NowPlaying(song, playing = false, loading = true, index = 0, count = 3))
        compose.onAllNodes(hasTestTag("music-bar-loading"), useUnmergedTree = true).assertCountEquals(1)
        // The button shows what was asked for, and is still a button: a song that will not load can be stopped.
        compose.onNode(hasTestTag("music-bar-toggle") and hasContentDescription("Pause")).performClick()
        assertEquals(1, toggled)
        compose.onAllNodes(hasTestTag("music-bar-next")).assertCountEquals(1)
    }

    @Test fun whatThePlayerHasToSayTakesTheArtistsLineOnTheBar() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { MusicColors { MusicBar(NowPlaying(song, playing = false, index = 0, count = 3), hands, note = NOTE_SERVER_AWAY, onOpen = {}) } } }
        compose.mainClock.advanceTimeBy(100)
        compose.onNode(hasTestTag("music-bar-note") and hasText(NOTE_SERVER_AWAY), useUnmergedTree = true).assertExists()
        compose.onAllNodes(hasText(song.artist), useUnmergedTree = true).assertCountEquals(0)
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

    @Test fun theBarGoesBackASongAndOnToTheNext() {
        bar(NowPlaying(song, playing = true, index = 1, count = 3))
        compose.onNodeWithTag("music-bar-previous").performClick()
        compose.onNodeWithTag("music-bar-next").performClick()
        assertEquals("previous, then next", listOf(1, 1), listOf(previouses, nexts))
    }

    @Test fun theClosedPlayerIsSwipedToASideToCloseAndPressedToOpen() {
        // The rule: far enough to either side it goes; anything less it stays.
        assertEquals(listOf(BarSwipe.Away, BarSwipe.Away, BarSwipe.Stay, BarSwipe.Stay), listOf(96f, -120f, 95f, -40f).map { barSwipe(it, far = 96f) })
        bar(NowPlaying(song, playing = true, index = 0, count = 3))
        // Up and down do nothing to it: the page under it is what scrolls.
        compose.onNodeWithTag("music-bar").performTouchInput { swipeDown(startY = centerY, endY = centerY + 400f, durationMillis = 200) }
        compose.onNodeWithTag("music-bar").performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f, durationMillis = 200) }
        compose.mainClock.advanceTimeBy(600)
        assertEquals("neither closed nor opened", listOf(0, 0), listOf(cleared, opened))
        // A press opens it.
        compose.onNodeWithTag("music-bar").performClick()
        assertEquals(1, opened)
        // A swipe to a side closes it: the music ends.
        compose.onNodeWithTag("music-bar").performTouchInput { swipeLeft(startX = centerX + 300f, endX = centerX - 500f, durationMillis = 200) }
        compose.mainClock.advanceTimeBy(600)
        assertEquals(1, cleared)
        compose.onNodeWithTag("music-bar").performTouchInput { swipeRight(startX = centerX - 300f, endX = centerX + 500f, durationMillis = 200) }
        compose.mainClock.advanceTimeBy(600)
        assertEquals(2, cleared)
        assertEquals("and a swipe is no press", 1, opened)
    }

    @Test fun theLineOfWhereTheSongIsBeginsUnderThePicturesCorner() {
        bar(NowPlaying(song, playing = true, index = 0, count = 3))
        val picture = compose.onNodeWithTag("music-bar-cover", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val line = compose.onNodeWithTag("music-bar-line", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals("it starts where the picture starts", picture.left.value, line.left.value, 0.6f)
    }

    @Test fun theBarsSwipeIsNotTheQueuesClear() {
        // The shell is told of the swipe (it keeps the queue for one Undo); the player is not simply emptied under it.
        var dismissed = 0
        compose.mainClock.autoAdvance = false
        compose.setContent { PhoneTheme { MusicColors { MusicBar(NowPlaying(song, playing = true, index = 0, count = 3), hands, onDismiss = { dismissed++ }, onOpen = { opened++ }) } } }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithTag("music-bar").performTouchInput { swipeLeft(startX = centerX + 300f, endX = centerX - 500f, durationMillis = 200) }
        compose.mainClock.advanceTimeBy(600)
        assertEquals(listOf(1, 0), listOf(dismissed, cleared))
    }

    @Test fun aSwipeDownOnTheOpenPlayerPutsItAwayAndASmallOneDoesNot() {
        page(NowPlaying(song, playing = true, index = 1, count = 6))
        compose.onNodeWithTag("now-playing").performTouchInput { swipeDown(startY = centerY, endY = centerY + 60f, durationMillis = 200) }
        compose.mainClock.advanceTimeBy(600)
        assertEquals("let go too soon: it stays", 0, closed)
        compose.onNodeWithTag("now-playing").performTouchInput { swipeDown(startY = centerY - 300f, endY = centerY + 700f, durationMillis = 200) }
        compose.mainClock.advanceTimeBy(600)
        assertEquals(1, closed)
    }

    @Test fun thePlayerSaysWhichSongOfHowManyAndWhereItIs() {
        page(NowPlaying(song, playing = true, index = 1, count = 6))
        assertEquals("which song of how many, over the album it is of", listOf(1, 1, 1, 1), listOf("2/6", "Tidelands", "Blue Hour", "Mara Voss, Kite").map { texts(it) })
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

    // The line let go of stays where it was let go: the page read the song's place again only every quarter of a
    // second, and in between the line went back to where the song had been, then forward (Drew 2026-12-17: "dragging
    // on the slider causes a flash"). One frame after the finger lifts it already says the new place.
    @Test fun theLineLetGoOfDoesNotGoBackFirst() {
        page(NowPlaying(song, playing = true, index = 0, count = 1))
        compose.mainClock.advanceTimeBy(300) // past a reading of the place: the next is a quarter of a second off
        assertEquals("where the song was", 1, texts("0:50"))
        compose.onNodeWithTag("now-playing-seek").performTouchInput {
            down(Offset(width * 0.25f, centerY))
            moveTo(Offset(width * 0.6f, centerY))
            moveTo(Offset(width * 0.9f, centerY))
            up()
        }
        // Drawn by the next frame: before the page's next look at the song (the gesture leaves the clock at 448 ms, the
        // looks are a quarter of a second apart: the next is at 500). (A held clock is told of what the lift changed.)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        repeat(2) { compose.mainClock.advanceTimeBy(16) }
        assertEquals("let go at nine tenths of 3:20: it says 3:00 at once", listOf(1, 0), listOf(texts("3:00"), texts("0:50")))
        compose.mainClock.advanceTimeBy(600)
        assertEquals("and keeps saying it", 1, texts("3:00"))
    }

    // The open player takes the keyboard's focus from what is under it: the Search tab's field kept it, and the keyboard
    // came up over the player when the app was come back to (Drew 2026-12-17). What is looked at is that the field is
    // told it lost its focus: the test's window is not in touch mode, where Android hands the first thing that can
    // have the focus its focus back at once (a phone that is touched is in touch mode, and the field stays without).
    @Test fun theOpenPlayerTakesTheKeyboardFromThePageUnderIt() {
        val open = androidx.compose.runtime.mutableStateOf(false)
        val field = androidx.compose.ui.focus.FocusRequester()
        val told = ArrayList<Boolean>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PhoneTheme {
                MusicColors {
                    androidx.compose.foundation.layout.Box {
                        androidx.compose.foundation.text.BasicTextField("", {}, modifier = androidx.compose.ui.Modifier.focusRequester(field).onFocusChanged { told += it.isFocused }.testTag("under-field"))
                        if (open.value) NowPlayingPage(NowPlaying(song, playing = true, index = 0, count = 1), hands, onClose = { closed++ })
                    }
                }
            }
        }
        repeat(6) { compose.mainClock.advanceTimeBy(16) }
        compose.runOnIdle { field.requestFocus() }
        repeat(6) { compose.mainClock.advanceTimeBy(16) }
        compose.onNodeWithTag("under-field").assertIsFocused()
        val before = told.size
        repeat(6) { compose.mainClock.advanceTimeBy(16) }
        assertEquals("nothing takes it while the player is not open", before, told.size)
        open.value = true
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        repeat(6) { compose.mainClock.advanceTimeBy(16) } // frame by frame: one long step runs one frame
        assertTrue("the field lost its focus when the player opened: $told", told.drop(before).contains(false))
    }

    @Test fun lettingGoOfTheLineSendsTheSongThere() {
        page(NowPlaying(song, playing = true, index = 0, count = 1))
        compose.onNodeWithTag("now-playing-seek").performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        compose.mainClock.advanceTimeBy(100)
        assertEquals("once, to half of its length", listOf(100_000L), soughtTo)
    }
}
