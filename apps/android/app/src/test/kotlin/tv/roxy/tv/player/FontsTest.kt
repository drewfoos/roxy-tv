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
        fetch = { s, i, into -> synchronized(fetched) { fetched += s to i }; val b = bytes.getValue(i); into(b, b.size) },
        maxBytes = max,
    )

    /** A start that has all of its fonts: their folder. */
    private suspend fun FontStore.folderFor(id: String): java.io.File? = kotlinx.coroutines.coroutineScope {
        folderFor(id, behind = this)?.also { assertNull("none is left to come behind the video", it.rest) }?.dir
    }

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
        // Ten files of one font each (of their own); room for about three fonts. The fonts of
        // files whose folders were forgotten go, the oldest first; those of the folders kept
        // (a file playing reads its own again) stay, whatever the room.
        val many = (1..10).associate { n -> "f$n" to listOf(FontFile(n, "F$n.ttf", 8, FontStore.sha256("OTTO %03d".format(n).toByteArray()))) }
        lists = many
        val s = FontStore(tmp.root, list = { lists.getValue(it) }, fetch = { _, i, into -> val b = "OTTO %03d".format(i).toByteArray(); into(b, b.size) }, maxBytes = 24)
        for (k in many.keys) { s.folderFor(k); Thread.sleep(15) }
        val kept = tmp.root.resolve("kept").listFiles()!!.filter { !it.name.startsWith(".") }.map { it.name }.toSet()
        val newest = (10 - FontStore.FOLDERS_KEPT + 1..10).map { many.getValue("f$it").single().sha256 }.toSet()
        assertEquals("the fonts of the folders kept, and none older", newest, kept)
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
        assertTrue(fontsApartWanted("matroska,webm", 3, local = false))
        assertTrue(fontsApartWanted("mkv", 1, local = false))
        assertFalse("no attachments", fontsApartWanted("matroska,webm", 0, local = false))
        assertFalse("a download", fontsApartWanted("matroska,webm", 3, local = true))
        assertFalse("an MP4", fontsApartWanted("mov,mp4,m4a,3gp,3g2,mj2", 3, local = false))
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
        assertTrue("itemApart = src != null && playerViewWanted(src.container, src.attachments.size, fontsHad = itemFonts != null, local = false, transcoded = false)" in session)
        assertEquals("the first open, and every later one (playFile)", 2, Regex("""softwareVideo = itemSoftware, apart = itemApart, bytesPerSec = fileBytesPerSec(\)|, goOnFrom)""").findAll(session).count())
        assertEquals("a reconnect, a reopen after a refusal, a reload of the item, and one opened beside what plays", 4, Regex("""(?<!fun )playFile\(""").findAll(session).count())
        assertTrue("which is asked for as the same view it is then played as", "transcoded = !file, apart = file && itemApart, bytesPerSec = fileBytesPerSec)" in session)
        assertEquals("every play of the item's own file passes its fonts with the view (the two more are the conversions': they have fonts, and no view)", Regex("""fontsDir = itemFonts""").findAll(session).count(), Regex("""apart = itemApart""").findAll(session).count() + 2)
        assertTrue("a new item starts without it", "        itemApart = false\n" in session.substring(session.indexOf("private fun prepareAndPlay(")).substringBefore("val wantTranscode ="))
        assertTrue("its fonts are still fetched only when it has any", "fontsApartWanted(src.container, src.attachments.size, local = false)" in session)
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
            fetch = { src, i, into -> synchronized(fetched) { fetched += src to i }; Thread.sleep(150); val b = bytes.getValue(i); into(b, b.size) },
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
    // Six-area audit N5: Android forbids apps hard links, so every start copied every font of
    // the file into its folder (294-616 ms on the TV for 44 MB). The folder holds links.
    @Test fun aFilesFolderHoldsLinksNotCopies() = runBlocking {
        val dir = store().folderFor("ep1")!!
        val kept = tmp.root.resolve("kept")
        for (f in dir.listFiles()!!) {
            assertTrue("${f.name} is a link", java.nio.file.Files.isSymbolicLink(f.toPath()))
            assertEquals(kept.canonicalFile, f.canonicalFile.parentFile)
        }
        // libass opens a font by its path: through the link, the font itself.
        assertArrayEquals(bytes.getValue(1), dir.resolve("000.ttf").readBytes())
    }

    // Six-area audit N4: the wait for the fonts was a flat 20 s, and 44 MB of fonts on a
    // 15 Mbit/s link took 25 s: the player gave up and read them all again inside the stream.
    // A fetch that keeps bringing bytes is waited for, however long it takes in all.
    @Test(timeout = 20_000) fun aSlowButMovingFetchIsWaitedFor() = runBlocking {
        val body = ByteArray(33) { 'x'.code.toByte() }
        lists = mapOf("slow" to listOf(FontFile(1, "Big.ttf", body.size.toLong(), FontStore.sha256(body))))
        val s = FontStore(tmp.root, list = { lists.getValue(it) }, stallMs = 300, fetch = { _, _, into ->
            // 33 bytes, one every 50 ms: 1.65 s in all, more than five times the stall limit.
            for (k in body.indices) { kotlinx.coroutines.delay(50); into(body, 1) }
        })
        val began = System.nanoTime()
        val dir = s.folderFor("slow")
        assertNotNull("waited for while it moved", dir)
        assertTrue("it took its time: ${(System.nanoTime() - began) / 1_000_000} ms", System.nanoTime() - began > 1_500_000_000L)
    }

    // ...and a fetch that brings nothing for the limit is stopped, not left running beside the
    // stream: the wait ends (the file then opens with its fonts inside it) and the fetch with it.
    @Test(timeout = 20_000) fun aFetchThatBringsNothingIsStoppedWithTheWait() = runBlocking {
        val stopped = kotlinx.coroutines.CompletableDeferred<Unit>()
        val body = "OTTO one".toByteArray()
        lists = mapOf("stuck" to listOf(FontFile(1, "One.ttf", body.size.toLong(), FontStore.sha256(body)), font(2)))
        val s = FontStore(tmp.root, list = { lists.getValue(it) }, stallMs = 300, fetch = { _, i, into ->
            if (i == 2) { val b = bytes.getValue(2); into(b, b.size) }
            else try { kotlinx.coroutines.awaitCancellation() } finally { stopped.complete(Unit) }
        })
        val began = System.nanoTime()
        assertNull("given up", s.folderFor("stuck"))
        assertTrue("within about the limit: ${(System.nanoTime() - began) / 1_000_000} ms", System.nanoTime() - began < 3_000_000_000L)
        assertTrue("the stuck fetch was stopped", kotlinx.coroutines.withTimeoutOrNull(2_000) { stopped.await() } != null)
        // A font that came whole is kept: the next start has it.
        assertTrue(tmp.root.resolve("kept/${font(2).sha256}").isFile)
    }

    // A font is written to its file as it comes, checked as it passes, never held whole: one
    // that is not what its name says is not kept, and leaves nothing behind.
    @Test fun aFontIsCheckedAsItComesAndNothingIsLeftOfABadOne() = runBlocking {
        lists = mapOf("bad" to listOf(FontFile(1, "One.ttf", 8, FontStore.sha256("OTTO one".toByteArray()))))
        val s = FontStore(tmp.root, list = { lists.getValue(it) }, fetch = { _, _, into -> val b = "OTTO 0ne".toByteArray(); into(b, 4); into(b.copyOfRange(4, 8), 4) })
        assertNull(s.folderFor("bad"))
        assertEquals("no part file left", emptyList<String>(), tmp.root.resolve("kept").listFiles().orEmpty().map { it.name })
    }

    // ---- over a slow line (2026-12-22): an episode with 10.5 MB of fonts stood 45 s on the
    // spinner before anything of the video was asked for. ----

    @Test fun aStartWaitsOnlyForFontsThatAreSoonHere() {
        val mb = 1_000_000L
        assertFalse("a line needs a moment to show its speed", FontStore.startsWithout(1_000, 0, 10 * mb))
        assertTrue("10.5 MB at 1.9 Mbit/s, seen after a second and a half", FontStore.startsWithout(1_500, 350_000, 10_150_000))
        assertFalse("the same fonts at 40 Mbit/s: there in two seconds", FontStore.startsWithout(1_500, 7_500_000, 3 * mb))
        assertFalse("there after two and a half", FontStore.startsWithout(1_500, 3 * mb, 2 * mb))
        assertTrue("there after four and a half", FontStore.startsWithout(1_500, 1 * mb, 2 * mb))
        assertTrue("never longer than three, whatever they promised", FontStore.startsWithout(3_000, 9 * mb, 1))
        assertTrue("nothing at all came", FontStore.startsWithout(1_500, 0, 100))
        assertFalse("nothing is missing", FontStore.startsWithout(9_000, 0, 0))
    }

    /** Fonts whose bytes come when the test says so: how many of each are asked for now, and a gate a font. */
    private inner class Slow(vararg val bodies: ByteArray) {
        val asked = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val now = java.util.concurrent.atomic.AtomicInteger()
        @Volatile var most = 0
        val may = bodies.map { kotlinx.coroutines.CompletableDeferred<Unit>() }
        val files = bodies.mapIndexed { i, b -> FontFile(i, "F$i.ttf", b.size.toLong(), FontStore.sha256(b)) }
        val store = FontStore(tmp.root, list = { files }, againMs = 300, fetch = { _, i, into ->
            asked += i
            most = maxOf(most, now.incrementAndGet())
            try { may[i].await(); for (b in bodies[i]) into(byteArrayOf(b), 1) } finally { now.decrementAndGet() }
        })
    }
    private fun body(n: Int, of: Char) = ByteArray(n) { of.code.toByte() }

    private suspend fun until(what: String, ms: Long = 5_000, done: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!done()) { if (System.nanoTime() > end) throw AssertionError("not within $ms ms: $what"); kotlinx.coroutines.delay(20) }
    }

    @Test(timeout = 30_000) fun aStartGoesOnWithoutTheFontsThatTakeLongAndTheRestFollow() = runBlocking {
        val s = Slow(body(900, 'a'), body(10, 'b'), body(800, 'c'))
        s.may[1].complete(Unit) // the small one comes at once
        val began = System.nanoTime()
        val got = s.store.folderFor("ep", behind = this)!!
        val took = (System.nanoTime() - began) / 1_000_000
        assertTrue("it did not wait for the others: $took ms", took in 1_400..4_000)
        assertEquals("the one that is here, under its own number", listOf("001.ttf"), got.dir.listFiles()!!.map { it.name })
        assertNotNull("the others are still to come", got.rest)
        s.may[0].complete(Unit); s.may[2].complete(Unit)
        val all = got.rest!!.await()!!
        assertTrue("a folder of another name: the player takes no notice of the one it has", all != got.dir)
        assertEquals(listOf("000.ttf", "001.ttf", "002.ttf"), all.listFiles()!!.map { it.name }.sorted())
        assertArrayEquals(s.bodies[0], all.resolve("000.ttf").readBytes())
        // The next start of it has them all, at once.
        val again = s.store.folderFor("ep", behind = this)!!
        assertNull(again.rest)
        assertEquals(3, again.dir.listFiles()!!.size)
    }

    @Test(timeout = 30_000) fun theSmallestFontsComeFirst() = runBlocking {
        // A dialogue's font is small, the large ones are for signs: a start that goes on early has the first.
        val s = Slow(body(60, 'a'), body(50, 'b'), body(40, 'c'), body(30, 'd'), body(20, 'e'), body(10, 'f'))
        val got = s.store.folderFor("ep", behind = this)!!
        assertEquals("four at once, the largest two not yet", setOf(2, 3, 4, 5), s.asked.take(4).toSet())
        got.rest!!.cancel()
    }

    @Test(timeout = 30_000) fun theRestLeavesTheLineToTheVideoAndComesOneAtATime() = runBlocking {
        val s = Slow(body(500, 'a'), body(600, 'b'), body(700, 'c'))
        var room = false
        s.store.room = { room }
        val got = s.store.folderFor("ep", behind = this)!!
        until("what was under way stopped with the start") { s.now.get() == 0 }
        s.asked.clear(); s.most = 0
        kotlinx.coroutines.delay(1_000)
        assertEquals("nothing is asked for while the video needs the line", emptyList<Int>(), s.asked.toList())
        room = true
        until("one is asked for once there is room") { s.asked.isNotEmpty() }
        s.may.forEach { it.complete(Unit) }
        assertEquals(3, got.rest!!.await()!!.listFiles()!!.size)
        assertEquals("one at a time", 1, s.most)
        assertEquals("the smallest first", 0, s.asked.first())
    }

    @Test(timeout = 30_000) fun aFontUnderWayReadsNoFurtherWhileTheVideoNeedsTheLine() = runBlocking {
        val b = body(100, 'x')
        val read = java.util.concurrent.atomic.AtomicInteger()
        var room = true
        val s = FontStore(tmp.root, list = { listOf(FontFile(1, "X.ttf", 100, FontStore.sha256(b))) }, stallMs = 1_000, fetch = { _, _, into ->
            for (x in b) { into(byteArrayOf(x), 1); if (read.incrementAndGet() == 40) room = false }
        })
        s.room = { room }
        val ahead = async(kotlinx.coroutines.Dispatchers.IO) { s.fetchAhead("next") }
        until("it is held in the middle") { read.get() >= 40 }
        kotlinx.coroutines.delay(2_000) // twice what a server that is stuck is given
        assertTrue("held: ${read.get()} of 100", read.get() in 40..41)
        room = true
        ahead.await()
        assertTrue("it went on where it was, and is kept", tmp.root.resolve("kept/${FontStore.sha256(b)}").isFile)
    }

    @Test(timeout = 30_000) fun theNextEpisodesFontsWaitUntilAStartWantsThem() = runBlocking {
        val s = Slow(body(50, 'a'), body(60, 'b'))
        s.may.forEach { it.complete(Unit) }
        s.store.room = { false }
        val ahead = async(kotlinx.coroutines.Dispatchers.IO) { s.store.fetchAhead("next") }
        kotlinx.coroutines.delay(800)
        assertEquals("not beside a video that needs the line", emptyList<Int>(), s.asked.toList())
        // It is opened: the same fonts are wanted now, and come although the line has no room to spare.
        val got = s.store.folderFor("next", behind = this)!!
        assertNull(got.rest)
        assertEquals(2, got.dir.listFiles()!!.size)
        ahead.await()
        assertEquals("each once", listOf(0, 1), s.asked.sorted())
    }

    @Test(timeout = 30_000) fun theRestIsAskedForAgainWhenTheLineDrops() = runBlocking {
        val small = body(5, 's'); val big = body(400, 'b')
        val tries = java.util.concurrent.atomic.AtomicInteger()
        val s = FontStore(tmp.root, list = { listOf(FontFile(1, "S.ttf", 5, FontStore.sha256(small)), FontFile(2, "B.ttf", 400, FontStore.sha256(big))) }, againMs = 200, fetch = { _, i, into ->
            if (i == 1) into(small, 5) else when (tries.incrementAndGet()) {
                1 -> kotlinx.coroutines.awaitCancellation() // so slow that the video starts without it
                2, 3 -> throw IOException("unexpected end of stream")
                else -> into(big, 400)
            }
        })
        val got = s.folderFor("ep", behind = this)!!
        assertEquals(2, got.rest!!.await()!!.listFiles()!!.size)
        assertEquals(4, tries.get())
    }

    @Test(timeout = 30_000) fun aVideoThatIsLeftTakesItsFontsWithIt() = runBlocking {
        val s = Slow(body(500, 'a'))
        val session = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val got = s.store.folderFor("ep", behind = session)!!
        until("asked for again behind the video") { s.asked.size == 2 }
        got.rest!!.cancel()
        until("its download is stopped") { s.now.get() == 0 }
    }

    @Test fun aVideoHasTheLineToSpareOnceItHasReadFarAhead() {
        val r = FontRoom()
        fun look(ahead: Double?, playing: Boolean = true, idle: Boolean = false, disk: Boolean = false): Boolean { r.look(disk, playing, ahead, idle); return r.open }
        assertFalse("nothing is known yet", look(null))
        assertFalse(look(19.0))
        assertTrue(look(21.0))
        assertTrue("it goes on for a while", look(13.0))
        assertFalse(look(11.0))
        assertFalse("and does not come back at once", look(13.0))
        assertTrue("the cache is full (a film whose cache holds less than twenty seconds)", look(6.0, idle = true))
        assertFalse("another file is being opened, or the stream again", look(60.0, playing = false))
        assertTrue("a download needs no line", look(null, playing = false, disk = true))
    }
}
