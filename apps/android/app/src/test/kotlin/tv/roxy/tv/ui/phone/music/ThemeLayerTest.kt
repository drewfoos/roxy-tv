package tv.roxy.tv.ui.phone.music

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.music.SoundLevel
import tv.roxy.tv.music.Themes
import tv.roxy.tv.ui.phone.PhoneTheme
import java.time.LocalDateTime

/** The themes on the phone: the menu's lists, a page's layer, the shared fields (ThemeLayer.kt). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class ThemeLayerTest {
    @get:Rule val compose = createComposeRule()

    @After fun leave() = SoundLevel.forget()

    private val december = LocalDateTime.of(2026, 12, 16, 12, 0)
    private val june = LocalDateTime.of(2026, 6, 1, 12, 0)

    @Test fun theMenuSaysWhatTheCalendarGivesAndListsEveryTheme() {
        assertEquals("By the calendar: Christmas", themeEntry(Themes.AUTO, december, over = false) {}.detail)
        assertEquals("By the calendar", themeEntry(Themes.AUTO, june, over = false) {}.detail)
        assertEquals("Rain", themeEntry("rain", december, over = true) {}.detail)
        assertEquals("Theme over everything", themeEntry(Themes.NONE, december, over = true) {}.label)
        var set = ""
        val list = themeChoices("sakura", over = false) { set = it }
        assertEquals(
            listOf("By the calendar", "None", "Particles", "Fireflies", "Starfield", "Galaxy", "Aurora", "Deep ocean", "Rain", "Sakura", "Fireworks", "Christmas", "Halloween", "Ramadan"),
            list.entries.map { it.label },
        )
        assertEquals(listOf("Sakura"), list.entries.filter { it.icon == Icons.Filled.RadioButtonChecked }.map { it.label })
        list.entries.first { it.label == "Galaxy" }.onSelect()
        assertEquals("galaxy", set)
    }

    private fun page(choice: ThemeChoice) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalTheme provides choice) { PhoneTheme { MusicPage { } } }
        }
        compose.mainClock.advanceTimeBy(200)
    }

    private fun drawn(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun aMusicPageWearsTheThemeBehindIt() {
        page(ThemeChoice(behind = "rain", now = june))
        assertTrue(drawn("theme-behind-rain"))
    }

    @Test fun byTheCalendarAPageWearsTheSeasons() {
        page(ThemeChoice(behind = Themes.AUTO, now = december))
        assertTrue(drawn("theme-behind-christmas"))
    }

    @Test fun outOfSeasonOrNoneNothing() {
        page(ThemeChoice(behind = Themes.AUTO, now = june))
        assertFalse(compose.onAllNodes(hasTestTag("theme-behind-christmas"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertFalse(drawn("theme-behind-none"))
    }

    @Test fun aThemeThatMovesWithTheMusicListensAndOneThatDoesNotDoesNot() {
        page(ThemeChoice(behind = "aurora", now = june))
        assertFalse("the aurora's stars do not move with the music", SoundLevel.watched)
    }

    @Test fun rainListens() {
        page(ThemeChoice(behind = "rain", now = june))
        assertTrue(SoundLevel.watched)
    }

    @Test fun pagesShareOneFieldATheme() {
        val fields = ThemeFields()
        val a = fields.of("rain", over = false)
        assertSame("a page opened shows the particles where they were", a, fields.of("rain", over = false))
        assertTrue("another layer, another field", a !== fields.of("rain", over = true))
        val f = a!!
        fields.step(f, 1_000_000_000L, 400f, 800f, playing = false)
        val once = f.time
        fields.step(f, 1_000_000_000L, 400f, 800f, playing = false)
        assertEquals("two pages showing it in one frame step it once", once, f.time, 0f)
        fields.step(f, 1_016_000_000L, 400f, 800f, playing = false)
        assertTrue(f.time > once)
    }

    @Test fun theCalendarFollowsThePhonesZone() {
        // A flight: the phone's zone changes while the app is open; the day and hour shown move with it.
        val was = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Pacific/Pago_Pago"))
            var now: java.time.LocalDateTime? = null
            compose.setContent { now = rememberCalendarNow() }
            compose.waitForIdle()
            val before = now!!
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Pacific/Kiritimati"))
            androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>().sendBroadcast(android.content.Intent(android.content.Intent.ACTION_TIMEZONE_CHANGED))
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            compose.waitForIdle()
            // Kiritimati is a day ahead of Pago Pago, to the hour.
            val ahead = java.time.Duration.between(before, now!!).toHours()
            assertTrue("moved with the zone: $before -> $now", ahead in 23..25)
        } finally {
            java.util.TimeZone.setDefault(was)
        }
    }
}
