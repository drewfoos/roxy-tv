package tv.roxy.tv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.roxy.tv.RoxyApp
import java.io.File

/**
 * The first read of a SharedPreferences file waits until Android has loaded it, on the
 * thread that reads: Music Home's ("roxy-wrapped") waited 665 ms on the main thread on the
 * emulator (six-area audit L10). Every file the app opens by name is asked for at the start,
 * off the main thread, so it is loaded before a page or the player reads it. A new one must
 * be added to [RoxyApp.PREFS_READ_AHEAD].
 */
class PrefsReadAheadTest {
    private val opened = Regex("""getSharedPreferences\(\s*"([^"]+)"""")

    @Test fun everyPreferencesFileTheAppOpensByNameIsReadAhead() {
        val names = File("src/main/kotlin").walk().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> opened.findAll(f.readText()).map { it.groupValues[1] } }
            .toSortedSet()
        assertTrue("the source was not found", names.isNotEmpty())
        // (The launcher's Watch Next files, tv/WatchNext.kt, are named by constants and read in the background only.)
        assertEquals("opened, not read ahead", emptySet<String>(), names - RoxyApp.PREFS_READ_AHEAD.toSet())
        assertEquals("read ahead, opened nowhere", emptySet<String>(), RoxyApp.PREFS_READ_AHEAD.toSet() - names)
    }
}
