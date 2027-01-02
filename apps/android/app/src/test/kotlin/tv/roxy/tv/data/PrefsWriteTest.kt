package tv.roxy.tv.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The session writers called the way the screens call them: from a scope that the change
 * itself ends (the profile picker goes away when a profile is chosen, Account when signing
 * out). What is on disk afterwards is read by a second [Prefs], as the next start would.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PrefsWriteTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(context, scope)
    private val signedIn = Session(
        serverUrl = "http://server.test", token = "account-token", userName = "drew", isAdmin = true,
        profileAvatarVersion = 3, profileAvatarKey = "k1", acceptedTerms = "1", setupInProgress = true,
    )

    /** Signed out, too: the file is one a process, and the next test's app starts with what is in it. */
    @After fun stop() { runBlocking { prefs.clearSession() }; scope.cancel() }

    private fun onDisk(): Session = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).let { s -> Prefs(context, s).session.value.also { s.cancel() } }

    /** Runs [write] in a scope that is already ended when the writer is called, and waits for it. */
    private fun fromAnEndedScope(write: suspend () -> Unit) {
        val screen = CoroutineScope(Job() + Dispatchers.Unconfined)
        val done = screen.launch { screen.cancel(); write() }
        runBlocking { done.join() }
        assertTrue(done.isCancelled)
    }

    // The finding: the writer changed memory, then the cancelled caller's write to disk was
    // dropped. The picker closed on the chosen profile, the file still had none (the next
    // start asked again), and the next write of anything brought "no profile" back into memory.
    @Test fun aChosenProfileIsWrittenThoughItsScreenIsGone() {
        runBlocking { prefs.saveSession(signedIn) }
        fromAnEndedScope { prefs.selectProfile("p1", "Drew", hasAvatar = false) }
        assertEquals("on disk", "p1", onDisk().profileId)
        runBlocking { prefs.setDownloadsWifiOnly(false) } // (any later write)
        assertEquals("still chosen", "p1", prefs.session.value.profileId)

        fromAnEndedScope { prefs.clearProfile() } // Switch profile
        assertNull(onDisk().profileId)
        assertEquals("the way back is kept", "p1", onDisk().lastProfileId)
    }

    // The same for signing out: a dropped write left the login in the file, so the next start
    // (or the next write of anything) was signed in again.
    @Test fun aSignOutIsWrittenThoughItsScreenIsGone() {
        runBlocking { prefs.saveSession(signedIn.copy(profileId = "p1")); prefs.cacheProfiles("[]") }
        fromAnEndedScope { prefs.clearSession() }
        assertNull("no login on disk", onDisk().token)
        runBlocking { prefs.setDownloadsWifiOnly(true) }
        assertNull("and none comes back", prefs.session.value.token)
    }

    // And signing in: the login screen goes away on the new session.
    @Test fun aSignInIsWrittenThoughItsScreenIsGone() {
        runBlocking { prefs.clearSession() }
        fromAnEndedScope { prefs.saveSession(signedIn) }
        assertEquals(signedIn, onDisk())
    }

    // Signing out left some of the session in the file (admin, the avatar's version and key,
    // setup in progress) and the profiles list in memory: memory said one thing, and the file,
    // which the next start goes by, another.
    @Test fun afterASignOutMemoryAndDiskSayTheSame() {
        runBlocking { prefs.saveSession(signedIn.copy(profileId = "p1")); prefs.cacheProfiles("[]") }
        runBlocking { prefs.clearSession() }
        val empty = Session(serverUrl = "http://server.test")
        assertEquals(empty, prefs.session.value)
        assertNull(prefs.cachedProfiles.value)
        assertEquals(empty, onDisk())
    }

    /** The app's main thread as a list: what is to run there runs one at a time, when the test says so. */
    private class Later : kotlinx.coroutines.CoroutineDispatcher() {
        val waiting = java.util.concurrent.LinkedBlockingQueue<Runnable>()
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { waiting.add(block) }
        /** Runs what comes within [ms], calling [after] after each. */
        fun run(ms: Long, after: () -> Unit = {}) { while (true) { (waiting.poll(ms, java.util.concurrent.TimeUnit.MILLISECONDS) ?: return).run(); after() } }
    }

    // Memory is changed first and the file after it. What the file had said after an earlier
    // write was put into memory when the main thread came to it, over a change not written
    // yet: for a moment the app was on the address, or in the sign-in, it had just left.
    @Test fun aChangeIsNotTakenBackWhileItIsBeingWritten() {
        runBlocking { prefs.saveSession(signedIn.copy(serverUrl = "http://left.test")) }
        val main = Later()
        val late = CoroutineScope(SupervisorJob() + main)
        try {
            val app = Prefs(context, late)
            main.run(300)
            val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
            repeat(40) { n ->
                runBlocking { app.setDownloadsWifiOnly(n % 2 == 0) } // written: its word is on its way
                val url = "http://a$n.test"
                val writing = CoroutineScope(Dispatchers.Unconfined).launch { app.saveSession(signedIn.copy(serverUrl = url)) }
                while (true) { (main.waiting.poll() ?: break).run(); if (app.session.value.serverUrl != url) seen += "$url -> ${app.session.value.serverUrl}" }
                runBlocking { writing.join() }
                main.run(5)
            }
            assertEquals(emptyList<String>(), seen.toList())
        } finally { late.cancel() }
    }

    /** What [p] says of everything it keeps. */
    private fun said(p: Prefs): Map<String, Any?> = Prefs::class.java.methods
        .filter { it.parameterCount == 0 && it.name.startsWith("get") && kotlinx.coroutines.flow.StateFlow::class.java.isAssignableFrom(it.returnType) && it.name != "getSignedOut" }
        .associate { it.name to (it.invoke(p) as kotlinx.coroutines.flow.StateFlow<*>).value }

    /** Everything the app keeps, set: as it is on a new device, or ([other]) each to something else. */
    private suspend fun setAll(other: Boolean) {
        fun <T> pick(first: T, changed: T) = if (other) changed else first
        prefs.clearSession()
        if (other) {
            prefs.saveSession(signedIn.copy(comments = true, musicDiscover = true, profileHasAvatar = true, addresses = listOf("https://b.test"), serverId = "srv"))
            prefs.selectProfile("p1", "Name", hasAvatar = true, avatarKey = "k2")
            prefs.useAddress("https://b.test")
            prefs.cacheProfiles("[1]")
            prefs.pinServer("https://b.test", "srv", "Server")
        }
        prefs.saveSettings(pick(PlayerSettings(), PlayerSettings(
            hwdec = "no", smoothMotion = true, hdrNative = true, audioLangs = listOf("jpn"), subLang = "ger", subMode = "signs", showStats = true, autoplay = false,
            autoSkip = true, skipWindowSec = 15, nextCard = false, passthrough = "off", qualityWifi = "original", qualityMobile = "720p",
        )))
        prefs.setDownloadsWifiOnly(pick(true, false)); prefs.setDismissedUpdate(pick(0, 5)); prefs.setToldUpdate(pick(0, 6))
        prefs.setSide(pick("video", "music")); prefs.setHasMusic(pick(false, true)); prefs.setHasManga(pick(false, true)); prefs.setHasListen(pick(false, true)); prefs.setListenSpeed(pick(1f, 1.5f)); prefs.setListenSkipSilence(pick(false, true)); prefs.setLastSound(pick("music", "listen")); prefs.setMangaLook(pick(tv.roxy.tv.manga.MangaLook(), tv.roxy.tv.manga.MangaLook(shelf = false, sort = "added", whole = false, back = "white", slides = false))); prefs.setMusicLevelling(pick(tv.roxy.tv.music.LEVEL_NORMAL, "quiet")); prefs.setMusicAutoplay(pick(true, false))
        prefs.setMusicMobileQuality(pick(tv.roxy.tv.music.MOBILE_QUALITY_AT_FIRST, "96"))
        prefs.setMusicBackdrop(pick("bokeh", "off")); prefs.setMusicBackdropMoves(pick(true, false)); prefs.setMusicTvBeside(pick("lyrics", "none"))
        prefs.setMusicHomeHidden(pick(emptySet(), setOf("mixes"))); prefs.setMusicVisualisers(pick(setOf("rings", "burst", "particles"), setOf("bars")))
        prefs.setMusicThemeBehind(pick("auto", "rain")); prefs.setMusicThemeOver(pick("none", "rain")); prefs.setMusicThemesAnnounced(pick(emptySet(), setOf("christmas-2026")))
    }

    // Nothing brings memory and the file together again but the next start: whatever is set
    // reads the same from both.
    @Test fun everySettingIsInTheFileAsItIsInMemory() = try {
        runBlocking { setAll(other = false) }
        val atFirst = said(prefs)
        runBlocking { setAll(other = true) }
        val now = said(prefs)
        assertEquals("not set by this test: a new setting goes into setAll", emptySet<String>(), atFirst.filter { (k, v) -> now[k] == v }.keys)
        assertEquals("https://b.test", prefs.session.value.serverUrl)
        val until = System.nanoTime() + 5_000_000_000 // (useAddress writes behind its caller)
        var kept = emptyMap<String, Any?>()
        while (kept != now && System.nanoTime() < until) { val s = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined); kept = said(Prefs(context, s)); s.cancel() }
        assertEquals(now, kept)
    } finally {
        runBlocking { setAll(other = false) } // (the file is one a process: the tests after this one read it)
    }
}
