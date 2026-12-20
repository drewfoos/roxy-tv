package tv.roxy.tv.data.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Downloads wake for a network after none, and for an unmetered one after only metered ones
 * ("Wi-Fi only"), not for every change the system reports of a network: a Wi-Fi that comes
 * brings several (validated, its signal), and each used to start the download service again
 * (two Wi-Fi off/on cycles: 9 starts, six-area audit L7). And a run that gave up waiting for
 * the server is not made to wait another 30 minutes by every such kick.
 */
class NetworkTurnsTest {
    private val turns = NetworkTurns<String>()

    @Test fun aWifiThatComesWakesTheDownloadsOnce() {
        assertTrue(turns.seen("wifi", unmetered = true))
        // Validated, then its signal moving: the same network, nothing new for the queue.
        repeat(5) { assertFalse(turns.seen("wifi", unmetered = true)) }
    }

    @Test fun twoWifiCyclesAreTwoKicks() {
        var kicks = 0
        repeat(2) { cycle ->
            turns.lost("wifi-$cycle")
            // What the system says of a network that comes: its capabilities, four or five times.
            repeat(5) { if (turns.seen("wifi-${cycle + 1}", unmetered = true)) kicks++ }
        }
        assertEquals(2, kicks)
    }

    @Test fun wifiAfterMobileDataWakesThem() {
        assertTrue("a network after none", turns.seen("cell", unmetered = false))
        assertFalse(turns.seen("cell", unmetered = false))
        assertTrue("the first unmetered one", turns.seen("wifi", unmetered = true))
        assertFalse("mobile data still there changes nothing", turns.seen("cell", unmetered = false))
        turns.lost("wifi")
        assertTrue("Wi-Fi back", turns.seen("wifi", unmetered = true))
    }

    @Test fun aSecondNetworkOfTheSameKindDoesNot() {
        turns.seen("wifi", unmetered = true)
        assertFalse(turns.seen("ethernet", unmetered = true))
        turns.seen("cell", unmetered = false)
        turns.lost("wifi")
        assertFalse("ethernet still there", turns.seen("cell", unmetered = false))
    }

    @Test fun everythingLostThenANetworkWakesThemAgain() {
        turns.seen("cell", unmetered = false)
        turns.lost("cell")
        assertTrue(turns.seen("cell2", unmetered = false))
    }

    @Test fun aRunThatGaveUpOnTheServerIsNotStartedOverByAKick() {
        assertFalse("a network kick during the 30-minute wait", runAgain(queueChanged = false, nudged = true, gaveUpOnServer = true))
        assertTrue("something queued meanwhile still runs", runAgain(queueChanged = true, nudged = false, gaveUpOnServer = true))
        assertTrue("a kick as the queue ran dry is not lost", runAgain(queueChanged = false, nudged = true, gaveUpOnServer = false))
        assertFalse("nothing asked", runAgain(queueChanged = false, nudged = false, gaveUpOnServer = false))
    }
}
