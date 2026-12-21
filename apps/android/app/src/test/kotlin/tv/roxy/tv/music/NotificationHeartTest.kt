package tv.roxy.tv.music

import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The heart beside the system's controls of the music (the notification, the lock screen,
 * a car): filled when the song that plays is liked, and a press on it likes or unlikes the
 * song as a heart anywhere in the app does. There is no system's notification where these
 * tests run: they hold the button, the command and how the service is wired to them; the
 * phone is the check of the whole.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationHeartTest {
    @Test fun theHeartIsFilledWhenTheSongIsLikedAndSaysWhatAPressDoes() {
        val liked = MusicService.heartButton(true)!!
        assertEquals(CommandButton.ICON_HEART_FILLED, liked.icon)
        assertEquals("Unlike", liked.displayName)
        val not = MusicService.heartButton(false)!!
        assertEquals(CommandButton.ICON_HEART_UNFILLED, not.icon)
        assertEquals("Like", not.displayName)
        for (b in listOf(liked, not)) {
            assertEquals(MusicService.HEART_COMMAND, b.sessionCommand?.customAction)
            assertEquals("after previous, play and next, which are the system's", CommandButton.SLOT_OVERFLOW, b.slots[0])
        }
        assertNull("no song, no heart", MusicService.heartButton(null))
    }

    @Test fun aControllerLetInMaySendTheHeartAndStillBrowse() {
        val commands = MusicService.withHeart(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS)
        assertTrue(commands.contains(SessionCommand(MusicService.HEART_COMMAND, android.os.Bundle.EMPTY)))
        assertTrue("a car still browses the library", commands.contains(SessionCommand.COMMAND_CODE_LIBRARY_GET_CHILDREN))
    }

    private val service = File("src/main/kotlin/tv/roxy/tv/music/MusicService.kt").readText()

    @Test fun thePressLikesTheSongThatPlaysAsAHeartInTheAppDoes() {
        val at = service.indexOf("override fun onCustomCommand(")
        val body = service.substring(at, service.indexOf("override fun onDisconnected(", at))
        assertTrue(body, "HEART_COMMAND -> {" in body && "else -> return super.onCustomCommand(session, controller, customCommand, args)" in body)
        assertTrue(body, "app.hearts.toggle(\"track\", track.id, track.favorite, failed = { e ->" in body)
        // Not saved, what pressed it (a car, the lock screen) is told, besides the app's pages (error audit 2026-12-20, PM-1).
        assertTrue(body, "sendError(SessionError(SessionError.ERROR_IO, tv.roxy.tv.data.notSavedWords(heartNotSaved(\"track\", want), e)))" in body)
        assertTrue("let in with the heart's command", ".setAvailableSessionCommands(withHeart(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS))" in service)
    }

    @Test fun theHeartFollowsTheSongAndAHeartPressedAnywhere() {
        assertTrue("combine(app.musicPlayer.now.map { it.track to it.shuffled }.distinctUntilChanged(), app.hearts.version) { (track, shuffled), _ ->" in service)
        assertTrue("track?.let { app.hearts.isOn(\"track\", it.id, it.favorite) } to (track?.let { shuffled })" in service)
        assertTrue(".collect { (on, shuffled) -> session?.setMediaButtonPreferences(controlsBeside(on, shuffled)) }" in service)
        assertTrue("and stops with the service", "hearting?.cancel()" in service)
    }

    // Found in the audit of the queue: the Assistant, a watch or a car could turn the player's own shuffle or repeat on,
    // and the order that played was not the order on screen. Only the app sets them.
    @Test fun onlyTheAppSetsShuffleAndRepeatOnThePlayer() {
        val app = MusicService.playerCommandsFor(app = true)
        val other = MusicService.playerCommandsFor(app = false)
        assertTrue(app.contains(androidx.media3.common.Player.COMMAND_SET_SHUFFLE_MODE) && app.contains(androidx.media3.common.Player.COMMAND_SET_REPEAT_MODE))
        assertTrue("not for another", !other.contains(androidx.media3.common.Player.COMMAND_SET_SHUFFLE_MODE) && !other.contains(androidx.media3.common.Player.COMMAND_SET_REPEAT_MODE))
        assertTrue("which still plays, pauses and skips", other.contains(androidx.media3.common.Player.COMMAND_PLAY_PAUSE) && other.contains(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(".setAvailablePlayerCommands(playerCommandsFor(app = controller.packageName == packageName && !session.isMediaNotificationController(controller)))" in service)
    }

    // The owner, after YouTube Music's notification: "I hate the pause play not being centered". The phone's media
    // controls draw the first button beside them on the left and the second on the right: the heart and shuffle.
    @Test fun theHeartAndShuffleStandEitherSideSoPlayIsInTheMiddle() {
        val buttons = MusicService.controlsBeside(liked = true, shuffled = false)
        assertEquals(listOf(MusicService.HEART_COMMAND, MusicService.SHUFFLE_COMMAND), buttons.map { it.sessionCommand?.customAction })
        assertEquals(CommandButton.ICON_SHUFFLE_OFF, buttons[1].icon)
        assertEquals("Shuffle", buttons[1].displayName)
        assertEquals("lit while shuffled", CommandButton.ICON_SHUFFLE_ON, MusicService.controlsBeside(liked = false, shuffled = true)[1].icon)
        assertEquals("nothing with no song", emptyList<CommandButton>(), MusicService.controlsBeside(null, null))
        assertTrue("a controller may send it", MusicService.withHeart(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS).contains(SessionCommand(MusicService.SHUFFLE_COMMAND, android.os.Bundle.EMPTY)))
    }

    @Test fun shuffleFromTheControlsShufflesTheAppsQueue() {
        val at = service.indexOf("override fun onCustomCommand(")
        val body = service.substring(at, service.indexOf("override fun onDisconnected(", at))
        assertTrue(body, "SHUFFLE_COMMAND -> if (now.track != null) app.musicPlayer.shuffle(!now.shuffled)" in body)
    }

    // The owner, on the queue's last song: "the heart is different and the next button goes away". With no next song
    // the phone's controls drew the other buttons into its place; the session asks them to keep both places.
    @Test fun previousAndNextKeepTheirPlacesWhenThereIsNone() {
        val kept = MusicService.slotsKept()
        assertTrue(kept.getBoolean(androidx.media3.session.MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT))
        assertTrue(kept.getBoolean(androidx.media3.session.MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV))
        assertTrue(".setSessionExtras(slotsKept())" in service)
    }
}
