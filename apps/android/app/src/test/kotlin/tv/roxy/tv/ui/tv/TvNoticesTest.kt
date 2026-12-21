package tv.roxy.tv.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.data.UpdateNotSent
import tv.roxy.tv.data.installFailureWords
import tv.roxy.tv.data.updateFailureWords
import java.io.File

/**
 * The TV's notices that covered the page or spoke in raw words (error audit TV-12, TV-15,
 * OA-8; PV-22 on the phone shares the words).
 */
class TvNoticesTest {
    private val src = File("src/main/kotlin/tv/roxy/tv")

    @Test fun anUpdateThatFailedSaysWhyInWords() {
        assertEquals("The server doesn't have this build any more.", updateFailureWords(UpdateNotSent(404)))
        assertEquals("The download stopped. Check the connection and try again.", updateFailureWords(java.net.ProtocolException("unexpected end of stream")))
        assertEquals("There isn't room for the update on this device.", updateFailureWords(java.io.IOException("/data/user/0/tv.roxy.tv/cache/updates/roxy-tv-update.apk: open failed: ENOSPC (No space left on device)")))
        assertEquals("Roxy had a problem sending the update. Try again in a moment.", updateFailureWords(UpdateNotSent(500)))
        for (t in listOf(UpdateNotSent(404), UpdateNotSent(503), java.io.IOException("open failed: ENOSPC /data/user/0/x"))) {
            val w = updateFailureWords(t)
            assertFalse(w, "HTTP" in w || "/data/" in w || "ENOSPC" in w)
        }
        assertEquals("There isn't room on this device to install the update.", installFailureWords(android.content.pm.PackageInstaller.STATUS_FAILURE_STORAGE))
        assertFalse("INSTALL_FAILED" in installFailureWords(android.content.pm.PackageInstaller.STATUS_FAILURE))
    }

    @Test fun aFailedUpdatesNoticeLeavesTheFootOfThePageLikeAnOffer() {
        val rail = File(src, "ui/tv/TvRail.kt").readText()
        assertTrue("a failure leaves as an offer does", "val passing = state is UpdateState.Available || state is UpdateState.Failed" in rail)
        assertTrue("its title by its stage", "if (state.installing) \"Android didn't install the update\" else \"The update didn't download\"" in rail)
        assertEquals(15_000L, NOTICE_SHOWN_MS)
    }

    @Test fun thePlayersLineGoesUnderTheTopBarWhileTheControlsAreUp() {
        val surface = File(src, "player/PlayerSurface.kt").readText()
        assertTrue(surface, "top = if (underTopBar) TV_TOP_BAR_CLEAR else 32.dp" in surface)
        assertTrue("val underTopBar = session.ui.fullscreen == null && session.controlsVisible" in surface)
    }

    @Test fun theOfflinePillStandsAtTheTopRightOnTheTv() {
        val banner = File(src, "ui/components/ServerBanner.kt").readText()
        assertTrue("contentAlignment = if (tv) Alignment.TopEnd else Alignment.TopCenter" in banner)
    }
}
