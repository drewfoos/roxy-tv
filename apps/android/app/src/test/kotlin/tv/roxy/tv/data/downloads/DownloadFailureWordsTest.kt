package tv.roxy.tv.data.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import tv.roxy.tv.api.AWAY_WORDS
import tv.roxy.tv.api.SLOW_WORDS
import java.io.IOException

/**
 * A download that stopped says why in words a person can act on, never the exception or a
 * bare HTTP code (Drew's error rule 6; error audit PV-8): what it stores is what the
 * Downloads pages and a row's menu show.
 */
class DownloadFailureWordsTest {
    private fun words(t: Throwable) = downloadFailureWords(t)

    @Test fun aRefusalSaysWhatItMeans() {
        assertEquals("This video is no longer on the server.", words(DownloadService.SourceGone()))
        assertEquals("The server did not allow this download.", words(DownloadService.PermanentFailure("HTTP 403")))
        assertEquals("Signed out of the server. Sign in again to download this.", words(DownloadService.PermanentFailure("HTTP 401")))
        assertEquals("Not enough free space on this phone.", words(DownloadService.PermanentFailure("Not enough free space")))
        assertEquals("The finished file could not be saved on this phone.", words(DownloadService.PermanentFailure("Could not move the finished file into place")))
        assertEquals("The server refused this download.", words(DownloadService.PermanentFailure("HTTP 410")))
    }

    @Test fun aCutOrASlowAnswerIsSaidPlainly() {
        assertEquals("Roxy had a problem sending this. It will be tried again.", words(IOException("HTTP 503")))
        assertEquals(SLOW_WORDS, words(java.net.SocketTimeoutException("timeout")))
        assertEquals(AWAY_WORDS, words(IOException("unexpected end of stream on http://192.168.1.125:8097/...")))
    }

    @Test fun nothingRawIsEverKept() {
        val raw = listOf(
            DownloadService.PermanentFailure("HTTP 403"), DownloadService.PermanentFailure("HTTP 410"), IOException("HTTP 503"),
            IOException("unexpected end of stream on http://192.168.1.125:8097/v1/stream/abc?token=secret"),
            IllegalStateException("java.lang.IllegalStateException: Expected BEGIN_OBJECT"), NullPointerException(),
        )
        for (t in raw) {
            val w = words(t)
            assertFalse("no HTTP code in \"$w\"", Regex("""HTTP \d""").containsMatchIn(w))
            assertFalse("no address or token in \"$w\"", "192.168" in w || "token" in w)
            assertFalse("no exception's name in \"$w\"", "Exception" in w || "java." in w)
        }
        assertEquals("This download ran into a problem. It will be tried again.", words(NullPointerException("x was null")))
    }
}
