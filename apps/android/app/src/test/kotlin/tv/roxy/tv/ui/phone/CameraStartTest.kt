package tv.roxy.tv.ui.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The QR scanner's camera: CameraX's provider answers in its own time, and the scanner may
 * be closed before it does (a quick Close on a cold start). The camera must then never be
 * bound: it used to be, to the activity's lifecycle, for a scanner that was gone, and it
 * stayed on until the activity stopped (six-area audit L13).
 */
class CameraStartTest {
    private val bound = mutableListOf<String>()
    private val unbound = mutableListOf<String>()
    private val start = CameraStart<String>(bind = { bound += it }, unbind = { unbound += it })

    @Test fun closedBeforeTheProviderAnsweredTheCameraIsNeverBound() {
        start.end()
        start.ready("provider")
        assertEquals(emptyList<String>(), bound)
        assertEquals(emptyList<String>(), unbound)
    }

    @Test fun closedAfterItIsLetGoOnce() {
        start.ready("provider")
        assertEquals(listOf("provider"), bound)
        start.end()
        start.end()
        assertEquals(listOf("provider"), unbound)
    }

    @Test fun aBindThatFailedIsStillLetGo() {
        val failing = CameraStart<String>(bind = { error("no camera") }, unbind = { unbound += it })
        runCatching { failing.ready("provider") }
        failing.end()
        assertEquals(listOf("provider"), unbound)
    }
}
