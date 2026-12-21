package tv.roxy.tv.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The bar's note about the server goes when the music plays again (error audit 2026-12-20,
 * PM-3): after an outage of more than nine minutes, "The server did not answer for a while.
 * Press Play when it is back." stood on the bar in place of the artist with the music playing
 * again, song after song; the six-area L5 fix that brought it cleared only the other note.
 */
class ServerNoteTest {
    @Test fun bothNotesAboutTheServerGoWhenTheMusicPlays() {
        assertTrue(serverNote(NOTE_SERVER_AWAY))
        assertTrue(serverNote(NOTE_SERVER_GONE))
        assertFalse("a song passed over says so for its own time", serverNote(noteCouldNotPlay("Low Tide")))
        assertFalse(serverNote(null))
    }

    private val service = File("src/main/kotlin/tv/roxy/tv/music/MusicService.kt").readText()
    private val app = File("src/main/kotlin/tv/roxy/tv/RoxyApp.kt").readText()

    @Test fun theServiceAndTheAppClearThem() {
        val at = service.indexOf("override fun onIsPlayingChanged(isPlaying: Boolean)")
        val body = service.substring(at, service.indexOf("override fun onPlayerError(", at))
        assertTrue(body, "if (serverNote(app.musicPlayer.note.value)) say(null)" in body)
        assertTrue("and the server back clears the one that asks for Play", "if (musicPlayer.note.value == tv.roxy.tv.music.NOTE_SERVER_GONE) musicPlayer.tell(null)" in app)
    }
}
