package tv.roxy.tv.ui.phone.manga

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import tv.roxy.tv.manga.MangaLook
import tv.roxy.tv.ui.phone.StandInPages

/** What the tests of the manga pages share: the real app, signed in to a stand-in server, on a clock of the test's. */
abstract class MangaPages : StandInPages<MangaServer>() {
    override val server = MangaServer { says(it) }

    @Before fun plainLook() = runBlocking { app.prefs.setMangaLook(MangaLook()) }
    @After fun lookAsFound() = runBlocking { app.prefs.setMangaLook(MangaLook()) }
}
