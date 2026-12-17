package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The seek bar's loaded band (Drew 2026-12-17, "show downloads as fully loaded"): a download
 * playing from the phone shows the whole episode loaded; a stream shows how far mpv read ahead.
 */
class LoadedBandTest {
    @Test fun aDownloadIsLoadedToTheEnd() {
        // mpv opens a file without its read-ahead cache: it had read a second past the dot.
        assertEquals(1440.0, loadedToSec(fromDisk = true, durationSec = 1440.0, cacheEndSec = 301.0), 0.0)
        assertEquals("before its length is known", 0.0, loadedToSec(fromDisk = true, durationSec = 0.0, cacheEndSec = null), 0.0)
    }

    @Test fun aStreamIsLoadedAsFarAsItWasReadAhead() {
        assertEquals(360.0, loadedToSec(fromDisk = false, durationSec = 1440.0, cacheEndSec = 360.0), 0.0)
        assertEquals(0.0, loadedToSec(fromDisk = false, durationSec = 1440.0, cacheEndSec = null), 0.0)
    }
}
