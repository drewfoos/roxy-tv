package tv.roxy.tv.music

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack

/**
 * What a car's screen (Android Auto) needs of the app beside the library's tree
 * (BrowseTest): to find the player's service, the tree's nodes as the session hands them
 * out, covers it can read, and its presses taken for what a row's press is on the phone.
 * There is no car on the machine these tests run on: they hold the parts, the car is the
 * check of the whole.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test fun aCarFindsThePlayersServiceAndIsToldTheAppHasMediaForIt() {
        val pm = context.packageManager
        for (name in listOf("android.media.browse.MediaBrowserService", "androidx.media3.session.MediaLibraryService", "androidx.media3.session.MediaSessionService")) {
            val found = pm.queryIntentServices(Intent(name).setPackage(context.packageName), 0)
            assertTrue("no service answers to $name", found.any { it.serviceInfo.name == MusicService::class.java.name })
        }
        val app = pm.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        assertTrue("Android Auto lists an app only when it says what it is to a car", app.metaData.getInt("com.google.android.gms.car.application") != 0)
        assertNotNull("covers have their provider", pm.resolveContentProvider(context.packageName + ".covers", 0))
    }

    private val cover = { art: String -> CoverProvider.uri("tv.roxy.app", art) }

    @Test fun aNodeIsHandedOutWithItsIdItsNameItsPictureAndWhatItIs() {
        val song = browseItem(BrowseNode("song:album:al1|2|t9", "Blue Hour", "Mara Voss", "0a1b", playable = true, kind = BrowseNode.Kind.Song), cover)
        assertEquals("the id is all a browser says back", "song:album:al1|2|t9", song.mediaId)
        assertNull("it has no address of its own: what it plays is looked up", song.localConfiguration)
        val m = song.mediaMetadata
        assertEquals(listOf<Any?>("Blue Hour", "Mara Voss", "Mara Voss", true, false, MediaMetadata.MEDIA_TYPE_MUSIC), listOf(m.title, m.subtitle, m.artist, m.isPlayable, m.isBrowsable, m.mediaType))
        assertEquals("a picture a browser can read: not the server's address, which wants the sign-in", Uri.parse("content://tv.roxy.app.covers/0a1b"), m.artworkUri)

        val folder = browseItem(BrowseNode(Browse.PLAYLISTS, "Playlists", browsable = true), cover).mediaMetadata
        assertEquals(listOf<Any?>("Playlists", null, null, false, true, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED), listOf(folder.title, folder.artist, folder.artworkUri, folder.isPlayable, folder.isBrowsable, folder.mediaType))
        assertEquals(MediaMetadata.MEDIA_TYPE_ALBUM, browseItem(BrowseNode("album:al1", "Tidelands", "Mara Voss", browsable = true, kind = BrowseNode.Kind.Album), cover).mediaMetadata.mediaType)
        assertEquals(MediaMetadata.MEDIA_TYPE_ARTIST, browseItem(BrowseNode("artist:ar1", "Mara Voss", browsable = true, kind = BrowseNode.Kind.Artist), cover).mediaMetadata.mediaType)
        assertEquals(MediaMetadata.MEDIA_TYPE_PLAYLIST, browseItem(BrowseNode("playlist:pl1", "Late drives", browsable = true, kind = BrowseNode.Kind.Playlist), cover).mediaMetadata.mediaType)
        assertNull("no name of a picture, no picture", browseItem(BrowseNode("album:x", "X", art = "", browsable = true), cover).mediaMetadata.artworkUri)
    }

    @Test fun aLongListIsHandedOutAPageAtATime() {
        val list = (1..25).toList()
        assertEquals((1..10).toList(), MusicService.pageOf(list, 0, 10))
        assertEquals((21..25).toList(), MusicService.pageOf(list, 2, 10))
        assertEquals(emptyList<Int>(), MusicService.pageOf(list, 3, 10))
        assertEquals("a browser that asks for everything at once", list, MusicService.pageOf(list, 0, Int.MAX_VALUE))
        assertEquals(emptyList<Int>(), MusicService.pageOf(list, 1, Int.MAX_VALUE))
        assertEquals(emptyList<Int>(), MusicService.pageOf(list, -1, 10))
        assertEquals(emptyList<Int>(), MusicService.pageOf(list, 0, 0))
    }

    @Test fun onlyThePlayersOwnControllersMayReadCovers() {
        val connected = setOf("com.google.android.projection.gearhead", "com.android.systemui")
        assertTrue("the car", CoverProvider.mayRead("com.google.android.projection.gearhead", "tv.roxy.app", connected))
        assertTrue("the app itself", CoverProvider.mayRead("tv.roxy.app", "tv.roxy.app", emptySet()))
        assertFalse("any other app on the phone could learn which covers the library has", CoverProvider.mayRead("com.example.curious", "tv.roxy.app", connected))
        assertFalse("nobody is connected: nobody but the app", CoverProvider.mayRead("com.google.android.projection.gearhead", "tv.roxy.app", emptySet()))
        assertFalse(CoverProvider.mayRead(null, "tv.roxy.app", connected))
        // A car follows what plays through a connection of its own and may have let go of the one it browsed with:
        // the picture of the song that plays was refused, and the car showed none.
        assertTrue("the car, not connected just now, vouched for by the system as a controller of media", CoverProvider.mayRead("com.google.android.projection.gearhead", "tv.roxy.app", emptySet(), vouched = true))
        assertFalse("nobody named", CoverProvider.mayRead(null, "tv.roxy.app", emptySet(), vouched = true))
        assertFalse("not vouched for and not connected", CoverProvider.mayRead("com.example.curious", "tv.roxy.app", emptySet(), vouched = false))
    }

    @Test fun theProviderAsksTheSystemWhetherTheCallerIsVouchedForAndSaysWhomItRefused() {
        val provider = java.io.File("src/main/kotlin/tv/roxy/tv/music/CoverProvider.kt").readText()
        assertTrue("val vouched = context.checkCallingPermission(MEDIA_CONTROL) == PackageManager.PERMISSION_GRANTED || aCarOfTheSystem(context, callingPackage)" in provider)
        assertTrue("if (!mayRead(callingPackage, context.packageName, MusicService.connected, vouched)) {" in provider)
        assertTrue("Timber.i(\"music: a cover was refused to %s\", callingPackage)" in provider)
        assertEquals("android.permission.MEDIA_CONTENT_CONTROL", CoverProvider.MEDIA_CONTROL)
    }

    // A reader that asks for a cover as a type ("image/jpeg") reaches the provider's own rule (served, or refused and
    // logged): Android's own handling compared the type with the provider's ("image" of any kind) and refused it first,
    // unseen (the car's screen showed no picture for the song that plays, with nothing in the log).
    @Test fun aCoverAskedForAsATypeReachesTheProvidersOwnRule() {
        val provider = org.robolectric.Robolectric.setupContentProvider(CoverProvider::class.java, context.packageName + ".covers")
        val uri = CoverProvider.uri(context.packageName, "0a1b")
        val refused = runCatching { provider.openTypedAssetFile(uri, "image/jpeg", null) }.exceptionOrNull()
        assertTrue("refused by its own rule (nobody named is let in here), not for its type: $refused", refused is SecurityException)
    }

    // Found in the owner's car (2026-12-16, its log): Android Auto asked for the cover of the song that plays, was not
    // connected to the session just then and holds no media permission, and was refused. It may read covers as the
    // system ships it; another app the system ships may not (the owner: "broader than just trusting Android Auto"), nor
    // an app installed as any other under its name.
    @Test fun androidAutoAsTheSystemShipsItMayReadCoversAndNoOtherApp() {
        val shadow = org.robolectric.Shadows.shadowOf(context.packageManager)
        fun installed(name: String, system: Boolean) = shadow.installPackage(android.content.pm.PackageInfo().apply {
            packageName = name
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = name; flags = if (system) android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP else 0 }
        })
        installed("com.google.android.projection.gearhead", system = true)
        installed("com.samsung.android.something", system = true)
        installed("com.example.curious", system = false)
        assertTrue(CoverProvider.aCarOfTheSystem(context, "com.google.android.projection.gearhead"))
        assertFalse("another app the system ships", CoverProvider.aCarOfTheSystem(context, "com.samsung.android.something"))
        assertFalse(CoverProvider.aCarOfTheSystem(context, "com.example.curious"))
        assertFalse(CoverProvider.aCarOfTheSystem(context, null))
    }

    @Test fun anAppInstalledUnderAndroidAutosNameMayNot() {
        org.robolectric.Shadows.shadowOf(context.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = "com.google.android.projection.gearhead"
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "com.google.android.projection.gearhead"; flags = 0 }
        })
        assertFalse(CoverProvider.aCarOfTheSystem(context, "com.google.android.projection.gearhead"))
    }

    @Test fun aCarShowsRoxysOwnColouredIcon() {
        val pm = context.packageManager
        val service = pm.getServiceInfo(android.content.ComponentName(context, MusicService::class.java), 0)
        assertEquals(tv.roxy.tv.R.mipmap.ic_car_launcher, service.icon)
        val app = pm.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        assertEquals("no one-colour mark, which a car draws white", 0, app.metaData.getInt("androidx.car.app.TintableAttributionIcon"))
        assertEquals(tv.roxy.tv.R.style.Theme_Roxy_Car, app.metaData.getInt("com.google.android.gms.car.application.theme"))
        val src = java.io.File("src/main/kotlin/tv/roxy/tv/music/MusicService.kt").readText()
        assertTrue("the notification's small icon is the hat (a status bar's are one colour)", "setSmallIcon(tv.roxy.tv.R.drawable.ic_roxy_mark)" in src)
    }

    @Test fun aCoversNameCannotClimbOutOfItsFolderOrNameAnotherAddress() {
        assertTrue(CoverProvider.artName("0a1b2c3d4e5f60718293a4b5c6d7e8f901234567"))
        assertTrue(CoverProvider.artName("cover-a_1"))
        for (bad in listOf("", "..", "../secret", "a/b", "a?w=1", "a b", "a%2e", "é", "x".repeat(129))) assertFalse("\"$bad\" is no cover's name", CoverProvider.artName(bad))
        assertEquals("content://tv.roxy.app.covers/0a1b", CoverProvider.uri("tv.roxy.app", "0a1b").toString())
    }

    @Test fun whatACarAsksToPlayBecomesTheQueueAsARowsPressMakesItOne() {
        val songs = listOf(MusicTrack(id = "t1", title = "Blue Hour"), MusicTrack(id = "t2", title = "Zero"), MusicTrack(id = "t3", title = "Lanterns"))
        val files = QueueFiles(folder.root)
        val player = MusicPlayer(context, baseUrl = { "http://roxy" }, music = { tv.roxy.tv.RoxyApp.get(context).api.music }, kept = files, profile = { "p-1" }, disk = { it.run() })
        val items = player.adopt(songs, 1, PlayedFrom.album("al-1"))
        assertEquals("the songs as the player takes them, in the list's order", listOf("t1", "t2", "t3"), items.map { it.mediaId })
        assertEquals("http://roxy/v1/music/tracks/t2/stream", items[1].localConfiguration?.uri.toString())
        // The app's pages show it at once, and it is the queue that comes back at the next start.
        val now = player.now.value
        assertEquals(listOf<Any?>("t2", 1, 3, true, PlayedFrom.album("al-1")), listOf(now.track?.id, now.index, now.count, now.loading, now.from))
        assertEquals(listOf("t1", "t2", "t3"), player.queue.value.entries.map { it.track.id })
        assertEquals(listOf<Any?>(1, PlayedFrom.album("al-1")), files.read("p-1")!!.let { listOf(it.queue.index, it.from) })
        assertEquals("nothing to play changes nothing", emptyList<Any>(), player.adopt(emptyList(), 0, null))
        assertEquals("t2", player.now.value.track?.id)
    }

    @Test fun theSongThatPlaysHasAPictureACarCanRead() {
        // What a car shows of the song that plays is fetched by the car: from the app's own cover address, not the server's (which wants the sign-in).
        assertEquals("content://tv.roxy.app.covers/0a1b", coverAddress("tv.roxy.app", "0a1b"))
        assertNull("no picture, no address", coverAddress("tv.roxy.app", null))
        assertNull(coverAddress("tv.roxy.app", ""))
        assertNull("a name that is no cover's", coverAddress("tv.roxy.app", "../up"))
        // And the app's own loader (the notification's picture) knows which cover such an address stands for.
        assertEquals("0a1b", CoverProvider.artOf(Uri.parse("content://tv.roxy.app.covers/0a1b"), "tv.roxy.app"))
        assertNull("another app's address", CoverProvider.artOf(Uri.parse("content://other.app.covers/0a1b"), "tv.roxy.app"))
        assertNull(CoverProvider.artOf(Uri.parse("http://roxy.test/v1/music/art/0a1b"), "tv.roxy.app"))
        assertNull(CoverProvider.artOf(Uri.parse("content://tv.roxy.app.covers/..%2Fup"), "tv.roxy.app"))
        // It asks where it is told to, for such an address.
        val asked = java.util.ArrayList<String>()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain -> asked += chain.request().url.toString(); throw java.io.IOException("no cover here") }.build()
        val covers = CoverLoader(http) { uri -> CoverProvider.artOf(uri, "tv.roxy.app")?.let { "http://roxy.test/v1/music/art/$it?w=640" } }
        runCatching { covers.loadBitmap(Uri.parse("content://tv.roxy.app.covers/0a1b")).get(5, java.util.concurrent.TimeUnit.SECONDS) }
        assertEquals(listOf("http://roxy.test/v1/music/art/0a1b?w=640"), asked.toList())
        assertTrue("an address that stands for nothing fails, and asks nobody", runCatching { covers.loadBitmap(Uri.parse("content://other.app.covers/0a1b")).get(5, java.util.concurrent.TimeUnit.SECONDS) }.isFailure && asked.size == 1)
        covers.close()
    }
}
