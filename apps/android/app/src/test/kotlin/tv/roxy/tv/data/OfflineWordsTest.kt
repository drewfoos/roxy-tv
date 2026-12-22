package tv.roxy.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's offline notices say which thing is missing, and what still works. */
class OfflineWordsTest {
    @Test fun noNetworkIsOffline() {
        for (link in listOf(Link.Airplane, Link.NoNetwork)) {
            val w = offlineWords(link, downloads = 0)
            assertEquals("You're offline", w.strip)
            assertEquals("You're offline", w.title)
        }
        assertTrue("what to switch off", "Airplane mode is on" in offlineWords(Link.Airplane, 0).body)
        assertTrue("what is missing", "no Wi-Fi or mobile data" in offlineWords(Link.NoNetwork, 0).body)
    }

    @Test fun aNetworkWithoutTheServerSaysTheServer() {
        val w = offlineWords(Link.ServerAway, downloads = 0)
        assertEquals("Can't reach your Roxy server", w.strip)
        assertTrue(w.body, "Tailscale" in w.body)
    }

    @Test fun aNetworkTheSystemFoundNoInternetOnSaysSo() {
        val w = offlineWords(Link.NoInternet, downloads = 0)
        assertEquals("No internet", w.title)
        assertTrue("a plane's Wi-Fi before its page: ${w.body}", "sign in" in w.body)
    }

    // Roxy at home does not need the internet, and a silent server says nothing about it:
    // only the system's own finding (Link.NoInternet) is spoken of.
    @Test fun noOtherNoticeClaimsToKnowAboutTheInternet() {
        val texts = listOf(Link.Airplane, Link.NoNetwork, Link.ServerAway).flatMap { link -> offlineWords(link, 0).let { listOf(it.strip, it.title, it.body, it.short) } } +
            listOf(true, false).flatMap { net -> tvOfflineWords(net).let { listOf(it.pill, it.title, it.body) } }
        for (text in texts) assertTrue(text, "internet" !in text.lowercase() && "is online" !in text)
    }

    @Test fun downloadsOnThePhoneAreMentioned() {
        for (link in Link.entries - Link.Online) {
            assertTrue(offlineWords(link, 3).body.endsWith("\nYour downloads are ready to watch."))
            assertTrue("with none it does not promise any", "Your downloads" !in offlineWords(link, 0).body)
        }
    }

    @Test fun theTvNeverSpeaksOfDownloads() {
        for (net in listOf(true, false)) {
            val w = tvOfflineWords(net)
            for (text in listOf(w.pill, w.title, w.body)) assertTrue(text, "ownload" !in text && "phone" !in text)
        }
        assertTrue("no network is the TV's own problem", "offline" in tvOfflineWords(false).title)
        assertTrue("a network with no answer is the server's", "server" in tvOfflineWords(true).title)
    }
}
