package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * The media token goes in a header, never in the address mpv's log prints (six-area audit N8).
 * A refused open moved it into the address for the rest of the player's life, the fallback
 * meant for a server from before 2026-10-31; a 401 or 403 from a token that ran out or was
 * taken back did it as well. Now only a server that may be that old gets it: not one that
 * already took the header from this player, nor one that says an API level.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class TokenInHeaderTest {
    private fun loads(r: PlayerOverStandIn): List<String> = r.lib.calls.filter { it.kind == "command" && it.name == "loadfile" }.map { (it.value as List<*>)[1].toString() }

    @Test fun aRefusalAfterTheHeaderWorkedKeepsTheTokenInTheHeader() {
        val r = PlayerOverStandIn().playing("http://127.0.0.1:9/v1/stream/one?mt=first")
        r.lib.refuseLoads = 1
        r.player.play("http://127.0.0.1:9/v1/stream/two?mt=second")
        r.settle()
        val urls = loads(r)
        assertEquals("no second try with the token in the address: $urls", 2, urls.size)
        assertFalse(urls.toString(), urls.any { "mt=" in it })
        // The next file still sends it in the header.
        r.player.play("http://127.0.0.1:9/v1/stream/three?mt=third")
        r.settle()
        assertEquals("X-Roxy-Media-Token: third", r.lib.sets("http-header-fields").last())
        assertFalse(loads(r).last().contains("mt="))
        r.player.destroy(); r.settle()
    }

    @Test fun aServerThatSaysItsLevelNeverGetsTheTokenInTheAddress() {
        val r = PlayerOverStandIn()
        r.player.serverApiLevel = { 1 }
        r.lib.refuseLoads = 1
        r.playing("http://127.0.0.1:9/v1/stream/one?mt=first")
        assertFalse(loads(r).toString(), loads(r).any { "mt=" in it })
        r.player.destroy(); r.settle()
    }

    @Test fun aServerThatMayBeOldStillGetsItAtTheFirstRefusal() {
        val r = PlayerOverStandIn()
        r.lib.refuseLoads = 1
        r.playing("http://127.0.0.1:9/v1/stream/one?mt=first")
        val urls = loads(r)
        assertEquals(2, urls.size)
        assertTrue("the second try carries it in the address: $urls", urls[1].endsWith("?mt=first"))
        r.player.destroy(); r.settle()
    }

    @Test fun theRule() {
        assertTrue(tokenGoesIntoTheUrl(refused4xx = true, headerWorked = false, serverApiLevel = null))
        assertTrue("a server that says no level is from before the rule", tokenGoesIntoTheUrl(refused4xx = true, headerWorked = false, serverApiLevel = 0))
        assertFalse(tokenGoesIntoTheUrl(refused4xx = true, headerWorked = false, serverApiLevel = 1))
        assertFalse(tokenGoesIntoTheUrl(refused4xx = true, headerWorked = true, serverApiLevel = null))
        assertFalse(tokenGoesIntoTheUrl(refused4xx = false, headerWorked = false, serverApiLevel = null))
    }
}
