package tv.roxy.tv.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The quality playback starts at is Auto (2026-12-26). It was "original", and every settings
 * save carried it: one of before is nobody's choice, one saved since is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class QualityPrefsTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(context, scope)
    @Suppress("UNCHECKED_CAST")
    private val store = Prefs::class.java.getDeclaredField("ds").apply { isAccessible = true }.get(prefs) as DataStore<Preferences>
    private val wifi = stringPreferencesKey("quality_wifi")
    private val mobile = stringPreferencesKey("quality_mobile")
    private val known = booleanPreferencesKey("quality_auto_known")

    @After fun asFound() {
        runBlocking { store.edit { it.remove(wifi); it.remove(mobile); it.remove(known) } }
        scope.cancel()
    }

    /** Wi-Fi's and mobile data's, as the next start reads them. */
    private fun nextStart(): Pair<String, String> = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).let { s ->
        Prefs(context, s).settings.value.let { it.qualityWifi to it.qualityMobile }.also { s.cancel() }
    }

    private fun saved(onWifi: String?, onMobile: String?, byThisApp: Boolean) = runBlocking {
        store.edit {
            if (onWifi == null) it.remove(wifi) else it[wifi] = onWifi
            if (onMobile == null) it.remove(mobile) else it[mobile] = onMobile
            if (byThisApp) it[known] = true else it.remove(known)
        }
        store.data.first()
    }

    @Test fun itStartsAtAuto() {
        saved(null, null, byThisApp = false)
        assertEquals("auto" to "auto", nextStart())
    }

    @Test fun aBestOfBeforeIsAutoAndAnythingElseIsKept() {
        saved("original", "720", byThisApp = false)
        assertEquals("auto" to "720", nextStart())
        saved("original", "original", byThisApp = true)
        assertEquals("original" to "original", nextStart())
    }

    @Test fun aBestChosenSinceIsKept() {
        saved("original", "original", byThisApp = false)
        val now = prefs.settings.value
        assertEquals("auto", now.qualityWifi)
        runBlocking { prefs.saveSettings(now.copy(qualityWifi = "original")) }
        assertEquals("original" to "auto", nextStart())
    }
}
