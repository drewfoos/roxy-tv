package tv.roxy.tv.app

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * What raising `targetSdk` to 37 (Android 17) asks of the app (six-area audit L12), held
 * here so the raise cannot happen without it. Android's own pages are the source.
 *
 * 1. Local network ([LOCAL_NETWORK]). An app that targets 37 reaches nothing on the home
 *    network (the server at a 192.168 address, the discovery beacon on UDP 8096 and its
 *    multicast lock) without this runtime permission (group NEARBY_DEVICES; a person who
 *    granted another of the group is not asked again). Denied, a TCP connection times out
 *    and UDP fails with EPERM. Below 37 Android grants it with INTERNET, and its page says
 *    not to declare or ask for it: so it is declared exactly when the target is 37 or more.
 *    With the raise: ask before the first search for a server and before the first
 *    connection to a private address (ServerFinder, the sign-in page, a saved home address
 *    at start), say "Roxy needs Nearby devices to reach your server at home" in place of
 *    "Can't reach Roxy" when it is denied (a timeout looks like a server away), ask again
 *    from there (Android resets the denial count for this permission), and check on an
 *    Android 17 phone that a Tailscale address (100.64.0.0/10) is or is not "local".
 * 2. Large screens. From 36 on a screen of 600 dp and wider Android ignores the phone's
 *    portrait lock (MainActivity) and the player's landscape; at 36 an app could opt out
 *    with a property, at 37 not. The app has never opted out ([noOptOutFromLargeScreens]),
 *    so 37 changes nothing here: the phone layout already runs sideways on a tablet or an
 *    unfolded phone on Android 16 and later (worth a look there; the TV, 960 x 540 dp, is
 *    not a large screen).
 * 3. Background audio. At 37 audio from the background needs a foreground service with
 *    while-in-use rights: a play the person starts (the app, a notification, a headset or
 *    car button) has them; a play the app starts by itself from the background (the music
 *    coming back when the server is back, audit L5) does not, and is silenced. The music's
 *    own fix (resume by itself only within the service's 10 minutes) makes that so.
 * 4. Also at 37, none of which the app does today: reflection on MessageQueue or changing
 *    `static final` fields, `System.load` of a writable file, implicit URI grants for
 *    ACTION_SEND. Certificate transparency is on for TLS (Roxy is plain HTTP on the home
 *    network and Tailscale; a server behind HTTPS needs a certificate in the CT logs, as a
 *    public one is).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TargetSdkPlanTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val target get() = context.applicationInfo.targetSdkVersion
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    @Test fun theLocalNetworkPermissionIsDeclaredExactlyWhenItIsNeeded() {
        val declared = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().contains(LOCAL_NETWORK)
        assertEquals("ACCESS_LOCAL_NETWORK is declared at targetSdk 37 and above only (see this class)", target >= 37, declared)
    }

    @Test fun noOptOutFromLargeScreens() {
        assertFalse("an opt-out that goes away at 37", manifest.contains("PROPERTY_COMPAT_ALLOW_RESTRICTED_RESIZABILITY"))
        assertFalse(manifest.contains("android.window.PROPERTY_COMPAT_ALLOW_RESTRICTED_RESIZABILITY"))
    }

    @Test fun theRaiseWaitsForThePlan() {
        assertTrue(
            "targetSdk $target: do the steps in TargetSdkPlanTest's comment (local network ask and its refusal on the " +
                "sign-in page, background audio), then let this test know the new target",
            target <= 36,
        )
    }

    private companion object {
        const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
