package tv.roxy.tv.ui.phone.music

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Rules of the music's pages read in their source. A page opens its preferences through the
 * app's context: an activity's looked at its folder on the main thread whenever a page was
 * opened (StrictMode's last disk read on Music Home, the app-life audit's report).
 */
class MusicSourceRulesTest {
    @Test fun aPageOpensItsPreferencesThroughTheAppsContext() {
        val pages = listOf("src/main/kotlin/tv/roxy/tv/ui/phone/music", "src/main/kotlin/tv/roxy/tv/ui/tv").flatMap { dir ->
            File(dir).listFiles { f -> f.name.endsWith(".kt") && (dir.endsWith("music") || f.name.startsWith("TvMusic")) }.orEmpty().toList()
        }
        assertEquals(true, pages.size > 10)
        val wrong = pages.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                if ("getSharedPreferences(" in line && "applicationContext.getSharedPreferences(" !in line) "${f.name}:${i + 1}" else null
            }
        }
        assertEquals("preferences opened through a page's own context", emptyList<String>(), wrong)
    }
}
