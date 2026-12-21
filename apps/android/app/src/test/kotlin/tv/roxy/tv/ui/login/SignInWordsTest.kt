package tv.roxy.tv.ui.login

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import tv.roxy.tv.api.ApiException

/**
 * What the sign-in says when it fails. It said "Server error: HTTP 429" over the server's
 * own "Too many wrong passwords. Try again in 30 seconds.", "Server error: HTTP 500" with
 * no reference, and "Cannot reach the server: Failed to connect to /192.168.1.50:8097"
 * (an address on a screen Drew may stream); the TV's phone code said "This server cannot
 * sign in by phone yet." for every failure (error audit PV-12, TV-9, EC-10).
 */
class SignInWordsTest {
    @Test fun theSignInSaysWhatHappened() {
        assertEquals("Wrong user name or password.", signInWords(ApiException(401, "invalid username or password")))
        assertEquals("Too many wrong passwords. Try again in 30 seconds.",
            signInWords(ApiException(429, "Too many wrong passwords. Try again in 30 seconds.", "too_many_wrong_passwords", retryAfterSec = 30)))
        assertEquals("Roxy had a problem signing you in. Try again in a moment.\nReference 3c4d5e6f",
            signInWords(ApiException(500, "Something went wrong on the server (reference 3c4d5e6f).", "server_error", ref = "3c4d5e6f")))
        assertEquals("Nothing answers at that address. Check it, and that Roxy is running.", signInWords(java.net.ConnectException("Failed to connect to /192.168.1.50:8097")))
        assertEquals("The server didn't answer in time. Check the address, and that Roxy is running.", signInWords(java.net.SocketTimeoutException("timeout")))
        assertEquals("That address isn't a Roxy server.", signInWords(tv.roxy.tv.api.NotRoxyAnswer()))
        assertEquals("Roxy can't be reached at that address. Check it, and that Roxy is running.", signInWords(ApiException(502, "x", roxy = false)))
        for (t in listOf(java.net.ConnectException("Failed to connect to /192.168.1.50:8097"), java.net.UnknownHostException("roxy.invalid: Name or service not known"))) {
            val s = signInWords(t)
            assertFalse(s, "192.168" in s || "invalid" in s || "HTTP" in s)
        }
    }

    @Test fun theTvSaysWhyItHasNoCode() {
        assertEquals("Can't reach the server. Trying again…", linkStartWords(java.net.ConnectException("Failed to connect to /192.168.1.50:8097")))
        assertEquals("Roxy is busy. Try again in a moment.", linkStartWords(ApiException(429, "Too many sign-in codes are waiting.", "busy", retryAfterSec = 5)))
        assertEquals("Roxy had a problem making a sign-in code. Try again in a moment.\nReference abcd1234", linkStartWords(ApiException(500, "x", "server_error", ref = "abcd1234")))
        assertEquals("only an older server, with no sign-in by phone", "This server cannot sign in by phone yet. Use a user name and password.", linkStartWords(ApiException(404, "not found")))
    }
}
