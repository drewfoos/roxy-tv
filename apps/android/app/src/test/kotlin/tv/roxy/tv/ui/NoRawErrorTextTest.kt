package tv.roxy.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * No page of the TV, the sign-in, the profiles, the setup or the phone's account and server
 * pages puts an exception's own text on screen: it goes through the one mapping
 * (friendlyError / adminError / errorWords, docs/api/errors.md). 43 places did (error audit
 * EC-4, PV-3, PV-17, TV-8): "HTTP 409 POST /v1/…: {json}", a proxy's HTML, "Failed to
 * connect to /192.168.1.125:8097".
 */
class NoRawErrorTextTest {
    private val root = File("src/main/kotlin/tv/roxy/tv")
    /** This fixer's pages (the music side's and the Downloads pages' have their own owners: see the report). */
    private val pages = listOf("ui/tv", "ui/login", "ui/profiles", "ui/setup", "ui/home") .flatMap { File(root, it).walk().filter { f -> f.extension == "kt" }.toList() } +
        listOf("PhoneAccount", "PhoneArrSettings", "PhoneArtPicker", "PhoneChangePassword", "PhoneFanartSettings", "PhoneLegal", "PhoneLibrarySettings",
            "PhoneLinkTv", "PhoneMediaFolders", "PhoneRequests", "PhoneServerAddresses", "PhoneTranscodingSettings", "PhoneUsers", "PhoneWebhooks")
            .map { File(root, "ui/phone/$it.kt") }
    private val raw = Regex("""(?:[Ee]rror|[Nn]otice|[Mm]essage)\s*=\s*(?:t|e|it|err)\.message\b|"[^"]*\$\{(?:t|e|it|err)\.message|(?:friendlyError|adminError)\([^)]*\)\?\.""")
    // (The last: the mapping's words cut up again, as "substringAfter(": ")" did to the raw line before.)

    @Test fun noPageShowsAnExceptionsOwnText() {
        val found = pages.filter { it.name != "TvMusic.kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line -> if (raw.containsMatchIn(line) && "Timber" !in line) "${f.relativeTo(root)}:${i + 1}: ${line.trim()}" else null }
        }
        assertEquals(emptyList<String>(), found)
    }
}
