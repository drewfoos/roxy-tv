package tv.roxy.tv.app

import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ViewRootForTest
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.roxy.tv.MainActivity
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.player.PlayerActivity
import tv.roxy.tv.tvDensity
import tv.roxy.tv.tvDpi

/**
 * Every TV draws the same page, whatever its Android says of its density: the pages are laid
 * out for 960x540 dp. A box that said 240 dpi at 1080 lines had everything a quarter smaller,
 * with holes in the lists.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class TvScreenTest {
    private val app = ApplicationProvider.getApplicationContext<RoxyApp>()

    @Before fun signedOut() = kotlinx.coroutines.runBlocking { app.prefs.clearSession() }

    private fun aTv() = shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)

    private fun composeRoot(v: View): ViewRootForTest? = when (v) {
        is ViewRootForTest -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { composeRoot(v.getChildAt(it)) }
        else -> null
    }

    @Test fun theScaleIsTheScreensAndNotWhatItSays() {
        // What these TVs say by themselves, and so nothing changes for them.
        assertEquals("a small TV, 720 lines", 213, tvDpi(1280, 720))
        assertEquals("768 lines", 227, tvDpi(1366, 768))
        assertEquals("1080", 320, tvDpi(1920, 1080))
        assertEquals("4K", 640, tvDpi(3840, 2160))
        assertEquals("8K", 1280, tvDpi(7680, 4320))
        // A picture of another shape has all of the page, with room beside or under it.
        assertEquals("a projector, 4:3", 170, tvDpi(1024, 768))
        assertEquals("a wide one", 320, tvDpi(2560, 1080))
        assertEquals("a box that starts upright", 320, tvDpi(1080, 1920))
    }

    private fun sees(a: Activity) = a.resources.let { r -> "${r.configuration.screenWidthDp}x${r.configuration.screenHeightDp} at ${r.displayMetrics.densityDpi}, ${r.configuration.densityDpi}" }

    private fun pages(expected: String) {
        aTv()
        for (kind in listOf(MainActivity::class.java, PlayerActivity::class.java)) {
            val c = Robolectric.buildActivity(kind).create()
            assertEquals("${kind.simpleName}", expected, sees(c.get()))
            if (kind == MainActivity::class.java) {
                c.start().resume().visible()
                assertEquals("what Compose draws at", expected.substringAfterLast(' ').toInt() / 160f, composeRoot(c.get().window.decorView)!!.density.density, 0.001f)
                c.pause().stop()
            }
            c.destroy()
        }
        assertEquals("the pictures read ahead are as wide as those drawn", expected.substringAfterLast(' ').toInt() / 160f, tvDensity(app), 0.001f)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi") fun aTvAsMostAre() = pages("960x540 at 320, 320")
    @Test @Config(qualifiers = "w1280dp-h720dp-land-television-hdpi") fun aBoxThatDrawsSmall() = pages("960x540 at 320, 320")
    @Test @Config(qualifiers = "w1920dp-h1080dp-land-television-mdpi") fun aBoxThatDrawsTiny() = pages("960x540 at 320, 320")
    @Test @Config(qualifiers = "w640dp-h360dp-land-television-xxhdpi") fun aTvThatDrawsLarge() = pages("960x540 at 320, 320")

    @Test @Config(qualifiers = "w1280dp-h720dp-land-hdpi") fun aTabletIsLeftAsItIs() {
        val c = Robolectric.buildActivity(MainActivity::class.java).create()
        assertEquals(240, c.get().resources.displayMetrics.densityDpi)
        c.destroy()
    }

    /** The box is put on another TV while the app is open: the page is made anew for that one, once. */
    @Test @Config(qualifiers = "w1280dp-h720dp-land-television-hdpi") fun anotherScreenWhileItIsOpen() {
        aTv()
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val made = mutableListOf<Activity>()
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks by none {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) { made += activity }
        })
        // (The system lays the page's own scale over what it tells; the test's activity is given the outcome.)
        fun tells() { c.configurationChange(Configuration(c.get().resources.configuration).apply { keyboard = 3 - keyboard }); shadowOf(Looper.getMainLooper()).idle() }
        tells()
        assertEquals("the same screen", 0, made.size)
        RuntimeEnvironment.setQualifiers("w1280dp-h720dp-land-television-xhdpi") // 2560x1440
        tells()
        assertEquals("made anew", listOf("961x540 at 426, 426"), made.map { sees(it) })
        made.last().finish()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val none = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Application.ActivityLifecycleCallbacks::class.java)) { _, _, _ -> null } as Application.ActivityLifecycleCallbacks
}
