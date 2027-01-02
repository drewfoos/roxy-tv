package tv.roxy.tv.data

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.api.RoxyApi

/**
 * A phone with no Wi-Fi and no mobile data is offline, and the app knows it by itself (Drew
 * 2026-12-22, after a flight: "if the phone has literally no wifi or mobile data it should be
 * able to pick that out"). It asked the server instead and waited for silence, 3.5 s at a time
 * at every page; and with Tailscale on it did not even see that there was no network, because
 * a VPN stays up in airplane mode and is "the active network" to the system.
 *
 * The server here always answers, so nothing but the missing network can make it away.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NoNetworkTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val shadow = shadowOf(cm)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val server = RecordingServer { 200 to """{"product":"roxy","id":"srv-1"}""" }
    private val prefs = Prefs(context, scope)
    private val api by lazy { RoxyApi(prefs) }

    @Before fun signedIn() {
        runBlocking { prefs.saveSession(Session(serverUrl = server.url, token = "t")) }
        // The store tells of what it held before a moment later, over the sign-in: wait until that is past.
        var steady = 0
        while (steady < 8) { Thread.sleep(10); steady = if (prefs.session.value.isLoggedIn) steady + 1 else 0 }
        shadow.clearAllNetworks(); shadow.setActiveNetworkInfo(null)
        airplane(false); wifiSwitch(0)
    }
    @After fun stop() { server.close(); scope.cancel(); airplane(false); wifiSwitch(0) }

    private fun airplane(on: Boolean) { Settings.Global.putInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, if (on) 1 else 0) }

    /** The system's Wi-Fi setting: 0 off, 1 on, 2 on in airplane mode, 3 kept off by it. */
    private fun wifiSwitch(v: Int) { Settings.Global.putInt(context.contentResolver, Settings.Global.WIFI_ON, v) }

    private fun caps(transport: Int, validated: Boolean = true) = ShadowNetworkCapabilities.newInstance().also {
        shadowOf(it).addTransportType(transport)
        shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (validated) shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** A network the phone has, as the system lists it; [active]: the one it calls the active network (which the stand-in finds by the network's number being its type). */
    private fun up(type: Int, transport: Int, active: Boolean = true, validated: Boolean = true): Network {
        val n = ShadowNetwork.newInstance(type)
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED)
        shadow.addNetwork(n, info)
        if (active) shadow.setActiveNetworkInfo(info)
        shadow.setNetworkCapabilities(n, caps(transport, validated))
        return n
    }
    private fun wifi() = up(ConnectivityManager.TYPE_WIFI, NetworkCapabilities.TRANSPORT_WIFI)
    private fun tailscale() = up(ConnectivityManager.TYPE_VPN, NetworkCapabilities.TRANSPORT_VPN)

    private fun status() = ServerStatus(context, api, prefs, scope)
    private fun gone(n: Network) { shadow.removeNetwork(n); shadow.networkCallbacks.forEach { it.onLost(n) } }
    private fun <T> timed(block: () -> T): Pair<T, Long> { val t = System.nanoTime(); return block() to (System.nanoTime() - t) / 1_000_000 }

    @Test fun anAppOpenedInAirplaneModeIsOfflineFromItsFirstMoment() {
        airplane(true)
        val s = status()
        assertFalse(s.hasNetwork.value)
        assertFalse("away without having asked", s.online.value)
        assertEquals(Link.Airplane, s.link)
    }

    @Test fun tailscaleAloneIsNoNetwork() {
        airplane(true)
        tailscale()
        assertTrue("the system calls the VPN the active network", cm.getNetworkCapabilities(cm.activeNetwork)!!.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        val s = status()
        assertEquals(Link.Airplane, s.link)
    }

    @Test fun tailscaleOverWifiIsANetwork() {
        wifi(); tailscale()
        val s = status()
        assertTrue(s.hasNetwork.value)
        assertEquals(Link.Online, s.link)
    }

    @Test fun airplaneModeWithTheWifiOnIsOnline() {
        airplane(true); wifi()
        val s = status()
        assertEquals("a plane that has Wi-Fi", Link.Online, s.link)
        assertTrue("and calls go out", runBlocking { runCatching { api.home() } }.isSuccess)
    }

    // Drew 2026-12-22: "you can have airplane mode on and still have wifi".
    @Test fun fromOneWifiToAnotherInAirplaneModeIsNotOffline() {
        airplane(true); wifiSwitch(2)
        val n = wifi()
        val s = status()
        gone(n)
        assertTrue("the next one may be a moment away", s.hasNetwork.value)
        val next = wifi()
        shadow.networkCallbacks.forEach { it.onAvailable(next) }
        Thread.sleep(GONE_AFTER_MS + 400)
        assertEquals(Link.Online, s.link)
    }

    @Test fun wifiTurnedOnInAirplaneModeBringsRoxyBack() {
        airplane(true)
        val s = status()
        // (In front, as it is while somebody turns the Wi-Fi on. Else a look still under way as the network comes can be the last one here,
        // where several threads are at it: the app has one.)
        s.setForeground(true)
        assertEquals(Link.Airplane, s.link)
        wifiSwitch(2)
        val n = wifi()
        shadow.networkCallbacks.forEach { it.onAvailable(n) }
        val until = System.currentTimeMillis() + 15_000
        while (!s.online.value && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals("with airplane mode still on", Link.Online, s.link)
        assertTrue(s.airplane.value)
    }

    @Test fun aWifiInAirplaneModeWithRoxySilentIsNotCalledAirplaneMode() {
        assertEquals(Link.ServerAway, linkOf(online = false, hasNetwork = true, airplane = true, internet = true))
    }

    @Test fun theLastNetworkGoneIsOfflineWithoutAskingTheServer() {
        val n = wifi()
        val s = status()
        airplane(true)
        s.setForeground(true) // (the broadcast is the system's: here the app looks when it comes to the front)
        gone(n)
        assertEquals("known at once in airplane mode, though this server would answer", Link.Airplane, s.link)
    }

    @Test fun aWifiLeftForMobileDataIsNotOffline() {
        val n = wifi()
        val s = status()
        gone(n)
        assertTrue("none for a moment is not offline", s.hasNetwork.value)
        val cell = up(ConnectivityManager.TYPE_MOBILE, NetworkCapabilities.TRANSPORT_CELLULAR)
        shadow.networkCallbacks.forEach { it.onAvailable(cell) }
        Thread.sleep(GONE_AFTER_MS + 400)
        assertTrue(s.hasNetwork.value)
        assertTrue(s.online.value)
    }

    @Test fun aWifiThatGoesWithNothingAfterItIsOfflineSoon() {
        val n = wifi()
        val s = status()
        gone(n)
        Thread.sleep(GONE_AFTER_MS + 400)
        assertEquals(Link.NoNetwork, s.link)
    }

    @Test fun aCallWithNoNetworkFailsAtOnce() {
        airplane(true); tailscale()
        val s = status()
        val (failed, ms) = timed { runBlocking { runCatching { api.home() } }.isFailure }
        assertTrue(failed)
        assertTrue("$ms ms", ms < 1_000)
        assertFalse("and never left the phone (the look for the server is its own)", "/v1/home" in server.seen.map { it.path })
        // Nor later, when what was found of the server is long out of date: there is still no network.
        val until = System.currentTimeMillis() + 5_000
        while (server.seen.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(10)
        Thread.sleep(200)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(2))
        assertTrue(runBlocking { runCatching { api.home() } }.isFailure)
        assertFalse("/v1/home" in server.seen.map { it.path })
        assertFalse(s.online.value)
    }

    @Test fun theNetworkBackFindsTheServerAgain() {
        airplane(true)
        val s = status()
        assertFalse(s.online.value)
        airplane(false)
        val n = wifi()
        shadow.networkCallbacks.forEach { it.onAvailable(n) }
        val until = System.currentTimeMillis() + 15_000
        while (!s.online.value && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(Link.Online, s.link)
        assertEquals("pages are told", 1, s.backOnline.value)
    }

    @Test fun nobodySignedInIsNotToldTheServerIsAway() {
        runBlocking { prefs.clearSession() }
        airplane(true)
        val s = status()
        assertTrue("there is no server to be away", s.online.value)
        assertFalse(s.hasNetwork.value)
    }

    // ---- the rules themselves

    @Test fun whatIsInTheWayIsNamed() {
        assertEquals(Link.Online, linkOf(online = true, hasNetwork = true, airplane = true, internet = false))
        assertEquals(Link.Airplane, linkOf(online = false, hasNetwork = false, airplane = true, internet = true))
        assertEquals(Link.NoNetwork, linkOf(online = false, hasNetwork = false, airplane = false, internet = true))
        assertEquals("a plane's Wi-Fi before its page", Link.NoInternet, linkOf(online = false, hasNetwork = true, airplane = true, internet = false))
        assertEquals(Link.ServerAway, linkOf(online = false, hasNetwork = true, airplane = false, internet = true))
    }

    @Test fun aNetworkIsUselessOnlyWhenTheSystemHasSaidSoOfAll() {
        val n = Networks<String>()
        n.up("wifi")
        assertTrue("just come up: not said yet", n.internet)
        n.internet("wifi", false)
        assertFalse(n.internet)
        n.up("wifi")
        assertFalse("heard of again, what was found stands", n.internet)
        n.up("cell")
        assertTrue(n.internet)
        n.lost("wifi"); n.lost("cell")
        assertFalse(n.any)
        assertTrue("with none at all it is the network that is missing", n.internet)
    }

    @Test fun onlyANetworkThatCarriesCallsCounts() {
        assertTrue(carries(caps(NetworkCapabilities.TRANSPORT_WIFI, validated = false)))
        assertTrue(carries(caps(NetworkCapabilities.TRANSPORT_CELLULAR)))
        assertFalse(carries(caps(NetworkCapabilities.TRANSPORT_VPN)))
        assertFalse("the phone's own line for calls", carries(ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR) }))
    }
}
