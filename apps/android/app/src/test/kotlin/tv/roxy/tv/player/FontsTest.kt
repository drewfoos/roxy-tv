package tv.roxy.tv.player

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.roxy.tv.api.FontFile
import java.io.IOException

/**
 * A file's fonts apart (Fonts.kt): fetched once by their content, handed to the player as a
 * folder of that file's fonts, and anything that goes wrong is "open it as before".
 */
class FontsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val bytes = mapOf(1 to "OTTO one".toByteArray(), 2 to "OTTO two".toByteArray(), 3 to "OTTO three".toByteArray())
    private fun font(i: Int, name: String = "F$i.ttf", body: ByteArray = bytes.getValue(i)) = FontFile(i, name, body.size.toLong(), FontStore.sha256(body))

    private val fetched = mutableListOf<Pair<String, Int>>()
    private var lists = mapOf(
        "ep1" to listOf(font(1), font(2, "Two.otf")),
        "ep2" to listOf(font(1), font(3)), // shares font 1 with ep1
    )
    private fun store(max: Long = FontStore.MAX_BYTES) = FontStore(
        tmp.root,
        list = { lists[it] ?: throw IOException("HTTP 404") },
        fetch = { s, i -> synchronized(fetched) { fetched += s to i }; bytes.getValue(i) },
        maxBytes = max,
    )

    @Test fun aFilesFontsAreGivenAsAFolderOfThemOnly() = runBlocking {
        val dir = store().folderFor("ep1")
        assertNotNull(dir)
        val files = dir!!.listFiles()!!.sortedBy { it.name }
        assertEquals(listOf("000.ttf", "001.otf"), files.map { it.name })
        assertArrayEquals(bytes.getValue(1), files[0].readBytes())
        assertArrayEquals(bytes.getValue(2), files[1].readBytes())
    }

    @Test fun aFontIsFetchedOnceForEveryFileThatCarriesIt() = runBlocking {
        val s = store()
        s.folderFor("ep1")
        s.folderFor("ep2")
        s.folderFor("ep1")
        assertEquals("font 1 once, 2 once, 3 once", 3, fetched.size)
        assertEquals(listOf("000.ttf", "001.ttf"), s.folderFor("ep2")!!.listFiles()!!.map { it.name }.sorted())
    }

    @Test fun fontsFetchedAheadNeedNoFetchWhenTheFileOpens() = runBlocking {
        val s = store()
        s.fetchAhead("ep2")
        val before = fetched.size
        assertNotNull(s.folderFor("ep2"))
        assertEquals(before, fetched.size)
    }

    @Test fun aFontThatIsNotWhatItsNameSaysOpensTheFileAsBefore() = runBlocking {
        lists = mapOf("bad" to listOf(font(1), FontFile(2, "Two.otf", 8, FontStore.sha256("something else".toByteArray()))))
        assertNull(store().folderFor("bad"))
        assertFalse("not kept", tmp.root.resolve("kept").listFiles().orEmpty().any { it.name == FontStore.sha256("something else".toByteArray()) })
    }

    @Test fun anOlderServerOpensTheFileAsBefore() = runBlocking {
        assertNull(store().folderFor("a file the server has no font list for"))
    }

    @Test fun keptFontsBeyondTheirRoomGoTheOldestFirst() = runBlocking {
        val s = store(max = 10)
        val one = s.folderFor("ep1")!!
        Thread.sleep(20)
        s.folderFor("ep2")
        val kept = tmp.root.resolve("kept").listFiles()!!.filter { !it.name.startsWith(".") }
        assertTrue("within the room: ${kept.map { it.length() }}", kept.sumOf { it.length() } <= 10 || kept.size == 1)
        // The folder a file was given keeps its fonts whatever is let go.
        assertEquals(2, one.listFiles()!!.size)
    }

    @Test fun onlyTheLastFewFoldersAreKept() = runBlocking {
        val many = (1..10).associate { "f$it" to listOf(font(1)) }
        lists = many
        val s = store()
        for (k in many.keys) { s.folderFor(k); Thread.sleep(5) }
        val folders = tmp.root.resolve("now").listFiles()!!.filter { it.isDirectory }
        assertEquals(FontStore.FOLDERS_KEPT, folders.size)
        assertTrue("the newest is among them", folders.any { it.name == "f10" })
    }

    @Test fun whichFilesOpenWithTheirFontsApart() {
        assertTrue(fontsApartWanted("matroska,webm", 3, local = false, transcoded = false))
        assertTrue(fontsApartWanted("mkv", 1, local = false, transcoded = false))
        assertFalse("no attachments", fontsApartWanted("matroska,webm", 0, local = false, transcoded = false))
        assertFalse("a download", fontsApartWanted("matroska,webm", 3, local = true, transcoded = false))
        assertFalse("a conversion", fontsApartWanted("matroska,webm", 3, local = false, transcoded = true))
        assertFalse("an MP4", fontsApartWanted("mov,mp4,m4a,3gp,3g2,mj2", 3, local = false, transcoded = false))
    }

    // Kodi audit 2026-12-19 (demux 1): 1,975 of the library's 2,392 Matroska files carry
    // mkvmerge's statistics tags after their last frame, and every player went to the end of
    // the file and back for them at every open: three connections instead of one. The
    // server's view for players (attachments=apart) no longer points at them, so the app
    // asks for that view for every Matroska file, with fonts in it or without.
    @Test fun everyMatroskaStreamAsksForThePlayerView() {
        assertTrue("no attachments at all", playerViewWanted("matroska,webm", 0, fontsHad = false, local = false, transcoded = false))
        assertTrue("mkv", playerViewWanted("mkv", 0, fontsHad = false, local = false, transcoded = false))
        assertTrue("fonts, and they are at hand apart", playerViewWanted("matroska,webm", 8, fontsHad = true, local = false, transcoded = false))
        // Its fonts could not be had apart (no answer in time, a fetch that failed): the file as it is, its fonts inside it.
        assertFalse(playerViewWanted("matroska,webm", 8, fontsHad = false, local = false, transcoded = false))
        assertFalse("a download is the file", playerViewWanted("matroska,webm", 0, fontsHad = false, local = true, transcoded = false))
        assertFalse("a conversion is the server's own stream", playerViewWanted("matroska,webm", 0, fontsHad = false, local = false, transcoded = true))
        assertFalse("an MP4 has no such view", playerViewWanted("mov,mp4,m4a,3gp,3g2,mj2", 0, fontsHad = false, local = false, transcoded = false))
        assertFalse("a container the server did not say", playerViewWanted(null, 0, fontsHad = false, local = false, transcoded = false))
    }

    // The session's side, in its source (it needs a server to run): the view is asked for by
    // what the server already says of the file (its container, its attachments), so it works
    // against a server from before the view hid the tags (which answers a file without
    // attachments with the file itself), and every reload of the file opens the same way.
    @Test fun theSessionAsksForTheViewAndReloadsTheSameWay() {
        val session = java.io.File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("itemApart = src != null && playerViewWanted(src.container, src.attachments.size, fontsHad = itemFonts != null, local = false, transcoded = transcoding)" in session)
        assertEquals("the first open, a reconnect and a reload of the item", 3, Regex("""fontsDir = itemFonts, softwareVideo = itemSoftware,\s+apart = itemApart, bytesPerSec = fileBytesPerSec\)""").findAll(session).count())
        assertEquals("every play of the item's own file passes its fonts with the view", Regex("""fontsDir = itemFonts""").findAll(session).count(), Regex("""apart = itemApart""").findAll(session).count())
        assertTrue("a new item starts without it", "        itemApart = false\n" in session.substring(session.indexOf("private fun prepareAndPlay(")).substringBefore("val wantTranscode ="))
        assertTrue("its fonts are still fetched only when it has any", "fontsApartWanted(src.container, src.attachments.size, local = false, transcoded = false)" in session)
        val mpv = java.io.File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()
        assertTrue("never for a conversion", "pendingApart = apart && !transcoded" in mpv)
    }

    @Test fun theAddressAFileOpensOn() {
        assertEquals("http://s/v1/stream/a?mt=t&attachments=apart", apartAddress("http://s/v1/stream/a?mt=t", apart = true, transcoded = false))
        assertEquals("http://s/v1/stream/a?attachments=apart", apartAddress("http://s/v1/stream/a", apart = true, transcoded = false))
        assertEquals("not asked for: as it is", "http://s/v1/stream/a", apartAddress("http://s/v1/stream/a", apart = false, transcoded = false))
        assertEquals("a conversion: as it is", "http://s/t?x=1", apartAddress("http://s/t?x=1", apart = true, transcoded = true))
        assertEquals("a file on the device: as it is", "/data/ep.mkv", apartAddress("/data/ep.mkv", apart = true, transcoded = false))
        assertEquals("not twice", "http://s/a?attachments=apart", apartAddress("http://s/a?attachments=apart", apart = true, transcoded = false))
        assertEquals("a load made again from its own address keeps the view", "http://s/a?attachments=apart", apartAddress("http://s/a?attachments=apart", apart = false, transcoded = false))
    }

    // The next episode's fonts fetched ahead while this one's are fetched to play: a font
    // both carry was fetched twice at once. One fetch; both have it.
    @Test fun aFontAskedForTwiceAtOnceIsFetchedOnce() = runBlocking {
        val s = FontStore(
            tmp.root,
            list = { lists.getValue(it) },
            fetch = { src, i -> synchronized(fetched) { fetched += src to i }; Thread.sleep(150); bytes.getValue(i) },
        )
        val a = async(kotlinx.coroutines.Dispatchers.IO) { s.folderFor("ep1") }
        val b = async(kotlinx.coroutines.Dispatchers.IO) { s.fetchAhead("ep2") }
        assertNotNull(a.await()); b.await()
        assertEquals("font 1 is ep1's and ep2's: ${fetched}", 1, fetched.count { it.second == 1 })
        assertNotNull(s.folderFor("ep2"))
    }

    // Kept fonts let go while a file plays: its folder still holds them, whole.
    @Test fun aPlayingFilesFontsOutliveTheirKeptCopies() = runBlocking {
        val s = store(max = 1)
        val dir = s.folderFor("ep1")!!
        s.folderFor("ep2")
        dir.listFiles()!!.sortedBy { it.name }.zip(listOf(1, 2)).forEach { (f, i) -> assertArrayEquals(bytes.getValue(i), f.readBytes()) }
    }

    // Every reload of a file opened with its fonts apart opens it the same way: a reconnect,
    // a reopen (passthrough, the original quality again); a conversion never.
    @Test fun everyReloadKeepsTheFontsApart() {
        val src = java.io.File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        val plays = Regex("""player\.play\(([^\n]*)""").findAll(src).map { it.groupValues[1] }.toList()
        val direct = plays.filter { "transcoded = true" !in it && "transcodeUrl" !in it && "player.play(url, start)" != "player.play(" + it }
        assertTrue("found the session's loads: $plays", direct.size >= 3)
        for (p in direct) assertTrue("a load of the file without its fonts: player.play($p", "fontsDir = itemFonts" in p || p.startsWith("url, start, sid = itemPreload.sid") || p == "url, start)")
    }
}
