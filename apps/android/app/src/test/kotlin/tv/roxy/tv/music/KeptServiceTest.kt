package tv.roxy.tv.music

import android.content.ComponentName
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The service that keeps the app up while songs are kept on the phone (six-area audit M3). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeptServiceTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun itIsADataSyncServiceOfTheAppsOwn() {
        val info = context.packageManager.getServiceInfo(ComponentName(context, KeptService::class.java), 0)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, info.foregroundServiceType)
        assertEquals("no other app may start it", false, info.exported)
    }

    @Test fun anMp3IsKeptAsItIsSentWithItsSeekTable() {
        assertEquals("http://roxy/v1/music/tracks/m/stream?seek=frames", keptUrl("http://roxy", tv.roxy.tv.api.MusicTrack(id = "m", container = "mp3")))
        assertEquals("http://roxy/v1/music/tracks/f/stream", keptUrl("http://roxy", tv.roxy.tv.api.MusicTrack(id = "f", container = "flac")))
    }

    @Test fun itsLineSaysHowManyAreLeftAndWhich() {
        assertEquals("3 songs left", KeptService.keptLine(3, null))
        assertEquals("Song a", KeptService.keptLine(1, "Song a"))
        assertEquals("Song a · 2 more", KeptService.keptLine(3, "Song a"))
        assertEquals("Done", KeptService.keptLine(0, null))
    }
}
