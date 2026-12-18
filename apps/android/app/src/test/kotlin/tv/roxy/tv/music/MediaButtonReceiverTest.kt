package tv.roxy.tv.music

import android.content.Context
import android.content.Intent
import androidx.media3.session.MediaButtonReceiver
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack

/**
 * A headset's or a keyboard's Play once the music's session has ended (paused and the app
 * left, the phone restarted). Seen on the emulator: Roxy's session named no media button
 * receiver, so after a restart the key went to the launcher and after Back it reached nobody,
 * though the kept queue's resumption (MusicService.onPlaybackResumption) was written. The
 * device check of the whole: restart the phone, `cmd media_session dispatch play`, and
 * `dumpsys media_session` shows the kept queue PLAYING.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediaButtonReceiverTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun androidFindsAReceiverForAMediaKeyThatStartsThePlayersService() {
        val found = context.packageManager.queryBroadcastReceivers(Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(context.packageName), 0)
        val names = found.map { it.activityInfo.name }
        assertEquals("one receiver takes the key: $names", listOf(MusicButtonReceiver::class.java.name), names)
        assertTrue("it is Media3's, which starts the session's service with the key", MediaButtonReceiver::class.java.isAssignableFrom(MusicButtonReceiver::class.java))
        assertTrue("the system's media service must be able to send to it", found.single().activityInfo.exported)
    }

    @Test fun theKeyStartsThePlayerOnlyWhenThereIsAQueueToTakeUp() {
        val files = QueueFiles(folder.root)
        val player = MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, kept = files, profile = { "p-1" }, disk = { it.run() })
        assertFalse("nothing kept: the key does nothing (a service with nothing to play would have no notification)", player.resumable())
        assertFalse(MusicButtonReceiver.wakes(player.resumable()))
        assertFalse("the app could not say", MusicButtonReceiver.wakes(null))

        val songs = listOf(MusicTrack(id = "t1", title = "Blue Hour", durationMs = 200_000, art = "c1"), MusicTrack(id = "t2", title = "Zero", durationMs = 180_000, art = "c2"))
        files.save("p-1", PlayQueue.start(songs, 1), Repeat.Off, 42_000, null)
        assertTrue("a queue kept for the profile in use", player.resumable())
        assertTrue(MusicButtonReceiver.wakes(player.resumable()))
        assertFalse("another profile's queue is not this one's", MusicPlayer(context, baseUrl = { "http://roxy" }, music = { error("not asked") }, kept = files, profile = { "p-2" }, disk = { it.run() }).resumable())

        // Asking does not hand the queue out: the service's own resumption still finds it.
        assertEquals(listOf("t1", "t2"), player.keptItems()?.first?.map { it.mediaId })
    }
}
