package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A phone that changes network mid-episode. The app moves to the server's address that
 * answers (home network, Tailscale) and every request follows; the player did not: mpv kept
 * reading, and reconnecting to, the address it was opened with (desktop mpv with the app's
 * options: "Connection timed out" to the dead address for more than four minutes while the
 * other answered), until the cache ran dry and the stall watch reopened it 45 s later. Now
 * the stream reopens on the new address at once. mpv cannot run here: the rule is tested and
 * the session's side is read in its source. The device check: Tailscale on, leave the Wi-Fi
 * mid-episode, and the log says "server address changed: the stream reopens there".
 */
class AddressFollowTest {
    private val home = "http://192.168.1.125:8097"
    private val tailnet = "http://box.example.ts.net:8097"

    @Test fun theOriginIsSchemeHostAndPort() {
        assertEquals("http://192.168.1.125:8097", AddressFollow.originOf("$home/v1/stream/s1?mt=x"))
        assertEquals("https://roxy.example:443", AddressFollow.originOf("HTTPS://Roxy.Example/v1/stream/s1"))
        assertEquals("http://roxy.example:80", AddressFollow.originOf("http://roxy.example/"))
        assertNull("a file on the device", AddressFollow.originOf("/data/user/0/tv.roxy.tv/files/downloads/e1/video.mkv"))
        assertNull(AddressFollow.originOf("file:///sdcard/x.mkv"))
        assertNull(AddressFollow.originOf(null))
        assertNull(AddressFollow.originOf("not an address at all"))
    }

    @Test fun aStreamFollowsTheServerToItsOtherAddress() {
        assertTrue("left the home Wi-Fi", AddressFollow.reopens("$home/v1/stream/s1?mt=x", tailnet, streaming = true, settled = true))
        assertTrue("came home", AddressFollow.reopens("$tailnet/v1/sources/s1/transcode?h=720", home, streaming = true, settled = true))
    }

    @Test fun nothingReopensWhenNothingMoved() {
        assertFalse("the same address", AddressFollow.reopens("$home/v1/stream/s1?mt=x", "$home/", streaming = true, settled = true))
        assertFalse("a download plays from the phone", AddressFollow.reopens("/data/x/video.mkv", tailnet, streaming = false, settled = true))
        assertFalse("a reconnect, a switch or a wait opens on the new address by itself", AddressFollow.reopens("$home/v1/stream/s1", tailnet, streaming = true, settled = false))
        assertFalse("nothing open yet", AddressFollow.reopens(null, tailnet, streaming = true, settled = true))
    }

    private val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()

    /** The body that follows [name], by brace counting. */
    private fun body(name: String): String {
        val at = session.indexOf(name)
        assertTrue("$name found", at >= 0)
        val open = session.indexOf('{', at)
        var depth = 0
        for (i in open until session.length) when (session[i]) { '{' -> depth++; '}' -> if (--depth == 0) return session.substring(open, i + 1) }
        error("unbalanced $name")
    }

    @Test fun theSessionListensForTheAddressAndReopensWhereItIs() {
        assertTrue("it hears of every move", "app.prefs.session.map { it.serverUrl }.distinctUntilChanged().drop(1).collect { followAddress() }" in session)
        val follow = body("private fun followAddress()")
        assertTrue("the rule decides, on what mpv reads", "AddressFollow.reopens(player.openUrl, now, streaming = !fromDisk, settled = settled)" in follow)
        assertTrue("where it is", "val at = place() ?: return" in follow)
        assertTrue("a conversion starts again there", "restartTranscode(at)" in follow)
        // The file again, from the new address, on its tracks and with its fonts folder (reopenSameItem passes both).
        assertTrue("directUrl = app.api.streamUrl(sid, token)" in follow)
        assertTrue("reopenSameItem(place() ?: at)" in follow)
        val reopen = body("private fun reopenSameItem(at: Double)")
        assertTrue("playFile(directUrl, at.toInt())" in reopen)
        val play = body("private fun playFile(url: String, start: Int, goOnFrom: Double? = null)")
        assertTrue("sid = tracks.sid, aid = tracks.aid" in play && "fontsDir = itemFonts" in play)
        // (A paused video stays paused over any load: PlayerMomentsTest.)
    }
}
