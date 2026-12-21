package tv.roxy.tv.data.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item

/**
 * A download waiting for Wi-Fi starts when the Wi-Fi is back, and when "Wi-Fi only" is
 * turned off (error audit 2026-12-20, PV-7: it waited on until something else was queued).
 *
 * Why NetworkTurnsTest did not catch it: it holds the rule "a Wi-Fi that comes is a turn,
 * its validation and its signal are not", and the rule holds. What it never had in it is the
 * moment: the Wi-Fi's first report comes while the phone still goes over mobile data, and
 * the queue, woken then, asks the system's ACTIVE network ([Downloads.isUnmetered]): mobile
 * data. It went back to waiting, and the moment the Wi-Fi took over (its validation, which
 * L7 made a non-event) woke nothing. Here the system is played as it is: every network's
 * callbacks hear the Wi-Fi first, the default network's hear it when it takes over, and the
 * queue is asked at each wake what the service would ask.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [WifiReturnKickTest.DefaultCallbacksKnown::class])
class WifiReturnKickTest {
    /** The system's ConnectivityManager, with which callbacks were registered for the default network known. */
    @Implements(ConnectivityManager::class)
    class DefaultCallbacksKnown : ShadowConnectivityManager() {
        @Implementation
        override fun registerDefaultNetworkCallback(networkCallback: ConnectivityManager.NetworkCallback) {
            defaults += networkCallback
            super.registerDefaultNetworkCallback(networkCallback)
        }

        companion object {
            val defaults: MutableSet<ConnectivityManager.NetworkCallback> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
        }
    }

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()
    private val cm get() = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val shadow get() = shadowOf(cm)

    /** This test's app's callbacks: those for the default network, and those for every network. */
    private fun forDefault() = shadow.networkCallbacks.filter { it in DefaultCallbacksKnown.defaults }
    private fun forEvery() = shadow.networkCallbacks.filter { it !in DefaultCallbacksKnown.defaults }

    private fun caps(unmetered: Boolean, validated: Boolean): NetworkCapabilities = ShadowNetworkCapabilities.newInstance().also { c ->
        val sh = shadowOf(c)
        sh.addTransportType(if (unmetered) NetworkCapabilities.TRANSPORT_WIFI else NetworkCapabilities.TRANSPORT_CELLULAR)
        sh.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (unmetered) sh.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        if (validated) sh.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** The phone goes over [type] from now: the active (default) network, with [c] as its capabilities. */
    private fun activeIs(type: Int, c: NetworkCapabilities): Network {
        shadow.setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED))
        val n = cm.activeNetwork!!
        shadow.setNetworkCapabilities(n, c)
        return n
    }

    /** What the download service does when it is started: it asks the queue for its next download. */
    private val handedOut = ArrayList<String?>()
    private fun serviceRuns() {
        val started = shadowOf(app)
        while (true) {
            val i = started.nextStartedService ?: break
            if (i.component?.className == DownloadService::class.java.name) handedOut += app.downloads.nextToFetch()?.itemId
        }
    }

    private fun state() = app.downloads.entry("e1")?.state

    @Before fun setUp() {
        runBlocking { app.prefs.setDownloadsWifiOnly(true) }
        // On mobile data.
        val cell = activeIs(android.net.ConnectivityManager.TYPE_MOBILE, caps(unmetered = false, validated = true))
        forDefault().forEach { it.onAvailable(cell); it.onCapabilitiesChanged(cell, caps(false, true)) }
        val src = Item.Source(id = "src", container = "mkv", size = 5_000_000, isPrimary = true)
        app.downloads.enqueue(listOf(Item(id = "e1", type = "episode", title = "e1", seriesId = "show", hasMedia = true, mediaSources = listOf(src))), Item(id = "show", type = "series", title = "Show"))
        serviceRuns()
        assertEquals("on mobile data it waits for Wi-Fi", DownloadState.WaitingForWifi, state())
        handedOut.clear()
    }

    @After fun tearDown() { app.downloads.delete("e1") }

    @Test fun theWifiTakingOverStartsWhatWaitedForIt() {
        // The Wi-Fi is there, not yet in use: every network's callbacks hear it; the phone still goes over mobile data.
        val wifi = org.robolectric.shadows.ShadowNetwork.newInstance(1)
        forEvery().forEach { it.onAvailable(wifi); it.onCapabilitiesChanged(wifi, caps(unmetered = true, validated = false)) }
        serviceRuns()
        assertTrue("nothing handed out while the phone goes over mobile data", handedOut.all { it == null })
        // Found to work, it takes over: validated for every network's callbacks, the new default for the default's.
        val now = activeIs(android.net.ConnectivityManager.TYPE_WIFI, caps(unmetered = true, validated = true))
        forEvery().forEach { it.onCapabilitiesChanged(now, caps(true, true)) }
        forDefault().forEach { it.onAvailable(now); it.onCapabilitiesChanged(now, caps(true, true)) }
        serviceRuns()
        assertEquals("the waiting download is handed to the service", "e1", handedOut.lastOrNull())
        // Its signal moving afterwards wakes nothing more (L7).
        handedOut.clear()
        repeat(4) { forDefault().forEach { it.onCapabilitiesChanged(now, caps(true, true)) } }
        serviceRuns()
        assertTrue(handedOut.isEmpty())
    }

    @Test fun turningWifiOnlyOffStartsWhatWaitedForIt() {
        runBlocking { app.prefs.setDownloadsWifiOnly(false) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        serviceRuns()
        assertTrue("the waiting download is handed to the service: $handedOut", "e1" in handedOut)
    }
}
