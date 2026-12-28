package tv.roxy.tv.ui.phone.music

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RecordingServer
import tv.roxy.tv.data.Session
import tv.roxy.tv.music.GROUP_ALBUM
import tv.roxy.tv.music.GROUP_PLAYLIST
import tv.roxy.tv.music.KeptGroup
import tv.roxy.tv.music.KeptIndex
import tv.roxy.tv.music.KeptLibrary
import tv.roxy.tv.music.KeptSong
import tv.roxy.tv.music.KeptState
import tv.roxy.tv.music.groupKey
import tv.roxy.tv.ui.phone.PhoneTheme
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What is on the phone is shown from the phone at once, with the server there as well (the
 * owner, 2026-12-27, away from home on a slow line: "my downloaded songs … should already have
 * the picture why is it loading"). A kept song's cover was drawn from its copy only with the
 * server away, and the page of a kept playlist stood empty until the server had answered.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class KeptAtOnceTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    /** The slow line: nothing about music is answered until this is let go. */
    private val line = CountDownLatch(1)
    private val server = RecordingServer { r ->
        if (r.path.startsWith("/v1/music")) line.await(20, TimeUnit.SECONDS)
        when (r.path) {
            "/v1/system/info" -> 200 to """{"product":"roxy","id":"srv-1"}"""
            "/v1/music/playlists/pl1" -> 200 to """{"playlist":{"id":"pl1","name":"Flight","trackCount":3},"tracks":[{"id":"t2","title":"Saltwater"},{"id":"t1","title":"Blue Hour"},{"id":"t9","title":"Glasshouse"}]}"""
            else -> 404 to """{"error":"not found"}"""
        }
    }
    private val art = "4e9b258371eb147185f6489d7aa5f204653ebc42"

    @OptIn(coil3.annotation.DelicateCoilApi::class)
    @Before fun signIn() {
        runBlocking { app.prefs.saveSession(Session(serverUrl = server.url, token = "t", profileId = "p1", serverId = "srv-1")) }
        // Robolectric has no ImageDecoder: the plain bitmap decoder reads the pictures, through the app's own client.
        coil3.SingletonImageLoader.setUnsafe(
            coil3.ImageLoader.Builder(app).diskCache { null }.components { add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = { app.api.http })); add(coil3.decode.BitmapFactoryDecoder.Factory()) }.build(),
        )
    }

    @OptIn(coil3.annotation.DelicateCoilApi::class)
    @After fun stop() {
        line.countDown()
        coil3.SingletonImageLoader.reset()
        put(app.keptSongs, "_index", KeptIndex())
        put(app.keptGroups, "_records", emptyMap<String, KeptGroup>())
        coverFile().delete()
        runBlocking { app.prefs.clearSession() }
        server.close()
    }

    private fun put(of: Any, field: String, value: Any) {
        val f = of.javaClass.getDeclaredField(field).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(of) as MutableStateFlow<Any>).value = value
    }

    private fun coverFile() = File(app.filesDir, "music-kept/covers/$art.img")

    /** The cover's copy on the phone: green, which nothing else here is. */
    private fun keepTheCover() {
        val picture = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(GREEN) }
        coverFile().apply { parentFile!!.mkdirs(); outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        app.keptSongs.extras!!.readCovers()
    }

    private fun song(id: String, title: String) = MusicTrack(id = id, title = title, artist = "Kite", artistId = "ar1", albumId = "al1", album = "Tidelands", art = art, durationMs = 180_000, size = 10)
    private val index = KeptIndex(listOf(song("t1", "Blue Hour"), song("t2", "Saltwater")).associate { it.id to KeptSong(it, setOf("playlist:pl1", "album:al1"), KeptState.Kept) })
    private fun group(kind: String, id: String, order: List<String>) = KeptGroup(groupKey(kind, id), "Flight", listOf(art), profile = "p1", had = 2, order = order)

    private fun asked(path: String) = server.seen.filter { it.path.startsWith(path) }

    private fun greenAt(tag: String): Boolean {
        val b = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().asAndroidBitmap()
        return b.getPixel(b.width / 2, b.height / 2) == GREEN
    }

    @Test fun aKeptSongsCoverIsDrawnFromThePhoneWithTheServerThere() {
        keepTheCover()
        compose.setContent {
            PhoneTheme {
                MusicPage {
                    Column {
                        Cover(art, "Saltwater", 46.dp, modifier = Modifier.testTag("row"))
                        Collage(listOf(art, art, art, art), "Flight", 68.dp, modifier = Modifier.testTag("list"))
                        MixCard("Mix 1", "with Kite", art = art) {}
                    }
                }
            }
        }
        compose.waitUntil(10_000) { greenAt("row") && greenAt("list") && greenAt("mix-cover") }
        assertEquals("and nobody is asked for it", emptyList<Any>(), asked("/v1/music/art"))
    }

    @Test fun aPictureLargerThanTheCopyHasTheCopyUnderItUntilItComes() {
        keepTheCover()
        compose.setContent { PhoneTheme { MusicPage { Cover(art, "Saltwater", 340.dp, modifier = Modifier.testTag("player")) } } }
        compose.waitUntil(10_000) { greenAt("player") }
        compose.waitUntil(10_000) { asked("/v1/music/art").isNotEmpty() }
        // Refused, and there is still the picture, not the stand-in for one that is missing.
        line.countDown()
        Thread.sleep(300)
        compose.waitForIdle()
        assertTrue("the copy stays when the larger one does not come", greenAt("player"))
    }

    @Test fun whereACoverIsReadFrom() {
        val here = File("/data/covers/a.img")
        fun from(px: Int, online: Boolean, kept: File?) = artFrom("a", px, online, kept = { kept }, server = { a, w -> "http://roxy/$a?w=$w" })
        assertEquals("on the phone, the server there: the copy", ArtFrom("file:///data/covers/a.img"), from(160, true, here))
        assertEquals("as large as the copy: the copy", ArtFrom("file:///data/covers/a.img"), from(640, true, here))
        assertEquals("larger: the server's, over the copy", ArtFrom("http://roxy/a?w=1280", under = "file:///data/covers/a.img"), from(1280, true, here))
        assertEquals("larger with the server away: the copy", ArtFrom("file:///data/covers/a.img"), from(1280, false, here))
        assertEquals("not on the phone: the server's", ArtFrom("http://roxy/a?w=160"), from(160, true, null))
    }

    @Test fun theCopiesThatAreHereAreKnownWithoutALookAtTheDisk() {
        val extras = app.keptSongs.extras!!
        extras.readCovers()
        assertNull(extras.cover(art))
        keepTheCover()
        assertEquals(coverFile(), extras.cover(art))
        extras.sweep(emptySet())
        assertNull("gone with the last song that showed it", extras.cover(art))
        // One put there behind its back is not looked for: every cover the pages draw asks.
        coverFile().writeText("x")
        assertNull(extras.cover(art))
    }

    @Test fun aKeptPlaylistsPageIsThereBeforeTheServerHasAnswered() {
        put(app.keptSongs, "_index", index)
        put(app.keptGroups, "_records", mapOf("playlist:pl1" to group(GROUP_PLAYLIST, "pl1", listOf("t2", "t1"))))
        compose.setContent { PhoneTheme { MusicPlaylistPage("pl1", 0.dp) {} } }
        compose.waitUntil(10_000) { asked("/v1/music/playlists/pl1").isNotEmpty() }
        compose.waitForIdle()
        fun rows() = listOf("Saltwater", "Blue Hour", "Glasshouse").filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        fun has(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        assertEquals("its songs, from the phone", listOf("Saltwater", "Blue Hour"), rows())
        assertTrue("no empty page", !has("music-page-loading"))
        assertTrue("the server is there: no line that says otherwise", !has("music-away-note"))
        line.countDown()
        compose.waitUntil(10_000) { rows().size == 3 }
    }

    @Test fun whatAPageShowsOfAThingThatIsKept() {
        val answer = Read.Ready("the server's")
        val failed = Read.Failed("no answer")
        fun page(state: Read<String>, away: Boolean = false, whole: Boolean = true, kept: String? = "the phone's") = shown(state, away, { whole }) { kept }
        val phones = Read.Ready("the phone's")
        assertEquals("on its way: the phone's, at once", Shown(phones, unread = true), page(Read.Loading))
        assertEquals("answered: the server's", Shown(answer), page(answer))
        assertEquals("no answer: the phone's, and it says so", Shown(phones, onPhone = true), page(failed))
        assertEquals("a part of it only: waited for", Shown(Read.Loading), page(Read.Loading, whole = false))
        assertEquals("a part of it only: the error, with its way to try again", Shown(failed), page(failed, whole = false))
        assertEquals("the server away: what there is", Shown(phones, onPhone = true), page(answer, away = true, whole = false))
        assertEquals("nothing of it here", Shown(Read.Loading), page(Read.Loading, away = true, kept = null))
    }

    @Test fun aGroupIsWholeOnlyWithEverySongItHadAndItsOrder() {
        fun whole(order: List<String>, songs: KeptIndex = index) = KeptLibrary(songs, listOf(group(GROUP_ALBUM, "al1", order)), "p1").whole("album:al1")
        assertTrue(whole(listOf("t1", "t2")))
        assertTrue("a song of it is not here", !whole(listOf("t1", "t2", "t3")))
        assertTrue("written down before its order was", !whole(emptyList()))
        assertTrue("one still on its way", !whole(listOf("t1", "t2"), KeptIndex(index.songs + ("t2" to index.songs.getValue("t2").copy(state = KeptState.Waiting)))))
        assertTrue("not kept as one", !KeptLibrary(index, emptyList(), "p1").whole("album:al1"))
    }

    // "Aren't checks for downloads like everything else": a kept playlist wore an arrow on a disc.
    @Test fun aKeptPlaylistWearsTheCheckMarkASongDoes() {
        put(app.keptSongs, "_index", index)
        val drawn = HashMap<String, androidx.compose.ui.graphics.ImageBitmap>()
        compose.setContent {
            PhoneTheme {
                MusicPage {
                    androidx.compose.runtime.CompositionLocalProvider(LocalMenus provides menus) {
                        Column {
                            ListKeepButton(GroupRef("playlist:pl1", "Late drives"), songs = 2, read = { emptyList() })
                            androidx.compose.foundation.layout.Box(Modifier.size(48.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                androidx.compose.material3.Icon(Icons.Filled.DownloadDone, null, tint = LocalMusicLook.current.accent, modifier = Modifier.size(22.dp).testTag("check"))
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        for (tag in listOf("list-kept", "check")) drawn[tag] = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage()
        assertEquals(1, compose.onAllNodes(hasContentDescription("Late drives is on this phone"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertTrue("the same mark", drawn.getValue("list-kept").asAndroidBitmap().sameAs(drawn.getValue("check").asAndroidBitmap()))
    }

    private val menus by lazy {
        MusicMenus(PlayerHands(), SheetHost(), NameHost(), ToastHost(), MusicGo(), app.api.music, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), kept = app.keptSongs, groups = app.keptGroups)
    }

    private companion object {
        const val GREEN = 0xFF10C040.toInt()
    }
}
