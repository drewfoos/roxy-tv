package tv.roxy.tv.data.downloads

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.data.Session

/**
 * Whether a picture or a video is on the phone is the index's word, which is in memory: every
 * card asked the disk as it was drawn, on the main thread, for items never downloaded too (12
 * reads a card under StrictMode), and every play asked it for the video (six-area audit L10).
 * A saved picture lost behind the app's back is forgotten by a look at the disk after the
 * start, off the main thread.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DownloadsFromTheIndexTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val prefs = Prefs(context, scope)
    private val api = RoxyApi(prefs)
    private lateinit var downloads: Downloads

    private val pictures = mapOf("poster" to "/v1/items/film/images/poster", "backdrop" to "/v1/items/film/images/backdrop")
    private val film = Item(id = "film", type = "movie", title = "Film", hasMedia = true, images = pictures,
        mediaSources = listOf(Item.Source(id = "src", container = "mkv", size = 1_000, isPrimary = true)))
    private val other = Item(id = "other", type = "movie", title = "Other", images = mapOf("poster" to "/v1/items/other/images/poster"))

    init {
        runBlocking { prefs.saveSession(Session(serverUrl = "http://127.0.0.1:9", token = "t", profileId = "p")) }
        downloads = Downloads(context, prefs, scope)
    }

    @After fun stop() { scope.cancel() }

    private fun server(item: Item, type: String = "poster") = api.imageUrl(item, type, 300)!!.also { check(it.startsWith("http")) }

    @Test fun aSavedPictureIsTheIndexsWord() {
        downloads.enqueue(listOf(film), film)
        assertEquals("not saved yet", server(film), downloads.image(api, film, "poster", 300))
        // A file in its place that the index does not name (a fetch cut short before it was marked): not looked for.
        downloads.imageFile("film", "poster").apply { parentFile?.mkdirs(); writeBytes(ByteArray(10)) }
        assertEquals(server(film), downloads.image(api, film, "poster", 300))
        downloads.markTitleImage("film", "poster")
        assertEquals("file://" + downloads.imageFile("film", "poster").path, downloads.image(api, film, "poster", 300))
        assertEquals("an item never downloaded", server(other), downloads.image(api, other, "poster", 300))
    }

    @Test fun aSavedPictureLostFromTheDiskIsForgottenAfterTheStart() {
        downloads.enqueue(listOf(film), film)
        downloads.markTitleImage("film", "poster")
        downloads.update("film") { it.copy(images = it.images + "backdrop") }
        downloads.imageFile("film", "backdrop").apply { parentFile?.mkdirs(); writeBytes(ByteArray(10)) }
        downloads.forgetMissingImages()
        assertEquals("the lost one asks the server", server(film), downloads.image(api, film, "poster", 300))
        assertTrue("the one still there is kept", downloads.image(api, film, "backdrop", 300)!!.startsWith("file://"))
    }

    @Test fun aFinishedDownloadsVideoIsTheIndexsWord() {
        downloads.enqueue(listOf(film), film)
        assertNull("not finished", downloads.localFile("film"))
        downloads.update("film") { it.copy(state = DownloadState.Done, bytesDone = 1_000, bytesTotal = 1_000) }
        // Not looked for on the disk here (the main thread): the player's start looks (playRequest).
        assertNotNull(downloads.localFile("film"))
        assertNull(downloads.localFile("other"))
    }
}
