package tv.roxy.tv.ui.phone.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.ui.theme.RoxyColors

/**
 * The music side's colours are all made from one colour, which will be the cover of what
 * plays: whatever that colour is, the page stays dark and what is written on it readable.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MusicLookTest {
    /** Covers of every kind: full colours, pale and dark ones, and those with no colour at all. */
    private val seeds = mapOf(
        "Roxy's blue" to RoxyColors.accent,
        "red" to Color(0xFFFF0000), "yellow" to Color(0xFFFFFF00), "green" to Color(0xFF00FF00), "cyan" to Color(0xFF00FFFF), "blue" to Color(0xFF0000FF), "magenta" to Color(0xFFFF00FF),
        "white" to Color.White, "black" to Color.Black, "grey" to Color(0xFF808080),
        "a dark brown" to Color(0xFF3A2416), "a pale pink" to Color(0xFFF6D5DE), "a deep navy" to Color(0xFF060B2A),
    )

    /** How far apart two colours are for the eye (WCAG): 4.5 is what small text needs. */
    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    /** Words as they are seen: laid over what they are written on. */
    private fun on(words: Color, surface: Color) = words.compositeOver(surface)

    @Test fun thePageAndWhatLiesOnItAreDarkWhateverTheCover() {
        for ((name, seed) in seeds) {
            val look = MusicLook(seed)
            assertTrue("$name: the page is nearly black (${look.page.luminance()})", look.page.luminance() < 0.02f)
            for ((what, surface) in listOf("a card" to look.card, "a row" to look.row, "a raised card" to look.cardHigh, "a sheet" to look.sheet, "the bar" to look.bar)) {
                assertTrue("$name: $what is dark (${surface.luminance()})", surface.luminance() < 0.06f)
            }
            assertTrue("$name: so is what is chosen (${look.pill.luminance()})", look.pill.luminance() < 0.12f)
            val steps = listOf(look.page, look.card, look.cardHigh).map { it.luminance() }
            assertEquals("$name: each surface is lighter than the one it lies on", steps.sorted(), steps)
            assertTrue("$name: and can be told from it", steps.zipWithNext().all { (under, over) -> over - under > 0.003f })
            // What is chosen is told from a card by its colour or by how light it is.
            fun apart(a: Color, b: Color) = kotlin.math.sqrt(listOf(a.red - b.red, a.green - b.green, a.blue - b.blue).map { it * it * 255f * 255f }.sum())
            assertTrue("$name: what is chosen stands out from a card (${apart(look.pill, look.card)})", apart(look.pill, look.card) >= 20f)
        }
    }

    @Test fun wordsAreReadableOnEverySurfaceWhateverTheCover() {
        for ((name, seed) in seeds) {
            val look = MusicLook(seed)
            // A field on the bar is a box that can be told from the bar, under any cover and under none.
            assertTrue("$name: the field stands out from the bar (${look.field.luminance() - look.bar.luminance()})", look.field.luminance() - look.bar.luminance() > 0.008f)
            // What is written in it is words (what is typed, and the hint before anything is): they are read on it as on any surface.
            assertTrue("$name: what is typed in a field (${contrast(on(look.text, look.field), look.field)})", contrast(on(look.text, look.field), look.field) >= 7f)
            assertTrue("$name: a field's hint (${contrast(on(look.soft, look.field), look.field)})", contrast(on(look.soft, look.field), look.field) >= 4.5f)
            for ((what, surface) in listOf("the page" to look.page, "a card" to look.card, "a row" to look.row, "a raised card" to look.cardHigh, "a sheet" to look.sheet, "the bar" to look.bar)) {
                assertTrue("$name: a name on $what (${contrast(on(look.text, surface), surface)})", contrast(on(look.text, surface), surface) >= 7f)
                assertTrue("$name: a row's first line on $what", contrast(on(look.mid, surface), surface) >= 4.5f)
                assertTrue("$name: a second line on $what (${contrast(on(look.soft, surface), surface)})", contrast(on(look.soft, surface), surface) >= 4.5f)
                assertTrue("$name: what stands out on $what (${contrast(look.accent, surface)})", contrast(look.accent, surface) >= 4.5f)
            }
            // A drawing needs less than small words do: 3.
            assertTrue("$name: the current tab's icon on its pill (${contrast(look.accent, look.pill)})", contrast(look.accent, look.pill) >= 3f)
            assertTrue("$name: a word on a button filled with the pale tone (${contrast(look.onAccent, look.accent)})", contrast(look.onAccent, look.accent) >= 4.5f)
            // What is filled with the colour itself (the play button, the row of what plays) is written on in white.
            assertTrue("$name: a word on the colour itself (${contrast(look.onFill, look.fill)})", contrast(look.onFill, look.fill) >= 5.5f)
            assertTrue("$name: a second line there", contrast(on(look.onFill.copy(alpha = 0.8f), look.fill), look.fill) >= 3f)
        }
    }

    // The mark in the corner of a suggestion's cover (music Discover: the Get, the clock, the ring, the check). The cover
    // behind it is any picture, so the mark lies on a disc of its own, and what is drawn on the disc is read on it.
    @Test fun theMarkOnASuggestionsCoverIsReadOnItsDiscWhateverTheCover() {
        for ((name, seed) in seeds) {
            val look = MusicLook(seed)
            for ((what, colours) in listOf("the Get" to markColours(look, pressed = true), "how a get stands" to markColours(look, pressed = false))) {
                assertEquals("$name: $what lies on a solid disc", 1f, colours.disc.alpha)
                assertTrue("$name: $what on its disc (${contrast(on(colours.glyph, colours.disc), colours.disc)})", contrast(on(colours.glyph, colours.disc), colours.disc) >= 3f)
            }
            val disc = markColours(look, pressed = false).disc
            assertTrue("$name: the ring that turns while a song is fetched (${contrast(ringColour(look), disc)})", contrast(ringColour(look), disc) >= 3f)
            assertTrue("$name: the disc of a get's state is dark, as every surface is (${disc.luminance()})", disc.luminance() < 0.06f)
        }
    }

    @Test fun theColourIsTheCoversAndACoverWithNoneGivesGreys() {
        fun hue(c: Color) = FloatArray(3).also { android.graphics.Color.colorToHSV(c.toArgb(), it) }
        val red = MusicLook(Color(0xFFFF0000))
        val blue = MusicLook(Color(0xFF0000FF))
        assertEquals("a red cover's cards are red", 0f, hue(red.card)[0], 2f)
        assertEquals("a blue cover's are blue", 240f, hue(blue.card)[0], 2f)
        assertEquals("and so is what is filled", 240f, hue(blue.fill)[0], 2f)
        assertTrue("and they differ", red.card != blue.card && red.accent != blue.accent && red.row != blue.row && red.page != blue.page)
        for (seed in listOf(Color.White, Color.Black, Color(0xFF808080))) {
            val look = MusicLook(seed)
            for (c in listOf(look.page, look.card, look.row, look.cardHigh, look.pill, look.sheet, look.fill, look.accent)) assertEquals("no colour to take", 0f, hue(c)[1], 0.001f)
        }
    }

    @Test fun aSurfaceIsALittleOfTheColourOverADarkGrey() {
        // The figures of the reference, for a blue as it would fill things (#335599 is its own worked example).
        val look = MusicLook(Color(0xFF335599))
        assertEquals("the fill is the colour, dark enough as it is", Color(0xFF335599), look.fill)
        assertEquals("a card: 11.2% over #232323", Color(0xFF252930), look.card)
        assertEquals("a raised card: 12.8% over #2B2B2B", Color(0xFF2C3039), look.cardHigh)
        assertEquals("a sheet: 6.4% over #0C0C0C", Color(0xFF0E1115), look.sheet)
        assertEquals("words are white made less than white, by how much they matter", listOf(0.82f, 0.71f, 0.67f), listOf(look.text, look.mid, look.soft).map { Math.round(it.alpha * 100) / 100f })
        assertEquals(Color.White, look.text.copy(alpha = 1f))
    }

    @Test fun whileNothingPlaysTheSideWearsTheAppsOwnColours() {
        // No cover to take a colour from: the shows' black page, their grey bar, Roxy's blue. The hat does not change the app's colour.
        val rest = MusicLook.Resting
        assertEquals(listOf(RoxyColors.background, tv.roxy.tv.ui.phone.NavBarGrey, RoxyColors.accent, RoxyColors.surface), listOf(rest.page, rest.bar, rest.accent, rest.card))
        // Under a cover's colour none of that: the bar is a card of the colour.
        val red = MusicLook(Color(0xFF9A4A32))
        assertEquals(0f, red.own)
        assertEquals(red.card, red.bar)
        assertTrue(red.page != RoxyColors.background && red.bar != tv.roxy.tv.ui.phone.NavBarGrey)
        // Half way from one to the other (the fade when a song starts): between the two.
        val half = MusicLook(Color(0xFF9A4A32), own = 0.5f)
        assertEquals(androidx.compose.ui.graphics.lerp(red.page, RoxyColors.background, 0.5f), half.page)
        assertTrue("and a look half way is not the look at either end", half != red && half != MusicLook(Color(0xFF9A4A32), own = 1f))
        assertEquals(MusicLook(RoxyColors.accent), MusicLook.Resting)
        assertEquals("the same colour is the same look", MusicLook(Color(0xFF123456)), MusicLook(Color(0xFF123456)))
        // The colour shown: the cover's once it is known, the one it had while a cover is read, Roxy's again when nothing plays.
        val had = Color(0xFF884422)
        assertEquals(Color(0xFF224488), seedShown(had, Color(0xFF224488), playing = true))
        assertEquals("no flash of blue between two covers", had, seedShown(had, null, playing = true))
        assertEquals(RoxyColors.accent, seedShown(had, Color(0xFF224488), playing = false))
    }

    @Test fun theSongsShapeIsItsLoudestLevelsAsBars() {
        // 400 levels become 80 bars of 5 levels each: the loudest of each stretch, against the loudest of the song.
        val levels = List(400) { i -> if (i == 7) 200 else if (i in 100..104) 100 else 20 }
        val bars = waveBars(levels)
        assertEquals(WAVE_BARS, bars.size)
        assertEquals("the bar the loudest level is in is full", 1f, bars[1], 0.001f)
        assertEquals(0.5f, bars[20], 0.001f)
        assertEquals("a quiet stretch still shows", 0.1f, bars[40], 0.001f)
        // A quiet song has a shape too: its own loudest level is a full bar.
        assertEquals(1f, waveBars(List(400) { 12 }).max(), 0.001f)
        // No levels (not read yet, a song with none): flat, and as many bars. Fewer levels than bars: each is used as often as needed.
        assertEquals(List(WAVE_BARS) { 0f }, waveBars(emptyList()))
        assertEquals(listOf(0.5f, 0.5f, 1f, 1f), waveBars(listOf(50, 100), 4))
        assertEquals(1f, waveBars(listOf(0, 0, 0)).max() + 1f, 0.001f)
        // A bar is played once the song has passed its middle.
        assertEquals(0, barsPlayed(0f))
        assertEquals(40, barsPlayed(0.5f))
        assertEquals(80, barsPlayed(1f))
        assertEquals(80, barsPlayed(7f))
        assertEquals(1, barsPlayed(0.007f))
        assertEquals(0, barsPlayed(0.006f))
    }

    @Test fun theSidesTypefaceIsThereOnlyWhereTheBuildHasIt() {
        // A test run on a computer draws in the app's own face unless it asks for the side's (the drawings do).
        assertEquals(null, musicFont(androidx.test.core.app.ApplicationProvider.getApplicationContext()))
        assertEquals(listOf(400, 500, 600, 700), MUSIC_WEIGHTS)
        assertEquals("ui-fonts/LexendDeca.ttf", MUSIC_FONT_FOLDER + "/" + MUSIC_FONT_FILE)
    }

    @Test fun aMenuEndsWithPlayNextAndAddToQueueSideBySideWhenItHasBoth() {
        fun entries(vararg labels: String) = labels.map { SheetEntry(it) {} }
        val (body, foot) = sheetParts(entries("Play next", "Add to queue", "Add to playlist\u2026", "Start radio"))
        assertEquals(listOf("Add to playlist\u2026", "Start radio"), body.map { it.label })
        assertEquals(listOf("Play next", "Add to queue"), foot.map { it.label })
        // A menu with only one of the two keeps it among its entries: half a foot is no foot.
        val (plain, none) = sheetParts(entries("Play next", "Rename\u2026"))
        assertEquals(listOf("Play next", "Rename\u2026"), plain.map { it.label })
        assertEquals(emptyList<String>(), none.map { it.label })
        // Every entry of a song's menu has a picture before it; one of its own wins.
        for (label in listOf("Play", "Shuffle", "Play next", "Add to queue", "Add to playlist\u2026", "Keep on the phone", "Remove from the phone", "Start radio", "Go to artist", "Go to album", "Volume levelling", "Rename\u2026", "Delete\u2026")) {
            assertTrue("$label has a picture", entryIcon(SheetEntry(label) {}) != null)
        }
        // Every entry any menu of the side makes: none stands without a picture, and no two of these share one by accident of falling through.
        val every = listOf("Add to playlist\u2026", "Add to queue", "Delete", "Delete it for good", "Go to album", "Go to artist", "Keep it", "Keep on the phone", "Like", "Unlike", "Move to next", "Move to the end", "New playlist", "Play", "Play next", "Remove from the phone", "Remove from the queue", "Remove from this playlist", "Rename", "Shuffle", "Start radio", "Volume levelling",
            "Search", "Put in the search box", "Remove from recent searches")
        val list = androidx.compose.material.icons.Icons.AutoMirrored.Outlined.QueueMusic
        assertEquals("only adding to the queue wears the picture of a list", listOf("Add to queue"), every.filter { entryIcon(SheetEntry(it) {}) == list })
        assertTrue("moving a song in the queue has pictures of its own", entryIcon(SheetEntry("Move to the end") {}) != entryIcon(SheetEntry("Move to next") {}))
        assertEquals("a playlist's name, in the list of playlists to add to, has a list's picture", list, entryIcon(SheetEntry("Late drives") {}))
        assertEquals(MusicIcons.Pause, entryIcon(SheetEntry("Play", icon = MusicIcons.Pause) {}))
    }

    @Test fun theLineBeingSungStandsOutAndTheOthersStepBack() {
        assertEquals(listOf(0.25f, 0.4f, 0.5f, 0.95f, 0.5f, 0.4f, 0.25f, 0.25f), (2..9).map { lineStrength(it, lit = 5) })
        assertEquals("before the first line is sung, every line is written alike", listOf(0.82f, 0.82f), listOf(lineStrength(0, -1), lineStrength(7, -1)))
    }

    @Test fun aRowOfTheQueueIsAsTallAsASongsRowAndItsGap() {
        // (It was 72 while a song's row had grown to 78: the row was squeezed, and a carried row's steps were counted short.)
        assertEquals(SongRowHeight + QueueRowGap, QueueRowHeight)
    }

    @Test fun aSongsThirdLineIsItsAlbumAndItsYear() {
        val song = tv.roxy.tv.api.MusicTrack(id = "t", title = "Blue Hour", artist = "Mara Voss")
        assertEquals("Tidelands  \u2022  2021", albumLine(song.copy(album = "Tidelands", year = 2021)))
        assertEquals("Tidelands", albumLine(song.copy(album = "Tidelands")))
        assertEquals("2021", albumLine(song.copy(year = 2021)))
        assertEquals("a single has no third line", "", albumLine(song))
        assertEquals("", albumLine(song.copy(album = "")))
        assertEquals("an album with no name is no album", "2021", albumLine(song.copy(album = "", year = 2021)))
    }

    @Test fun aCoversColourIsKeptOnceReadAndTheOldestGoFirst() {
        CoverSeeds.forget()
        assertEquals(null, CoverSeeds.of("a"))
        for (i in 0..CoverSeeds.MOST) CoverSeeds.keep("art$i", i)
        assertEquals("the first one went to make room", null, CoverSeeds.of("art0"))
        assertEquals(CoverSeeds.MOST, CoverSeeds.of("art" + CoverSeeds.MOST))
        CoverSeeds.forget()
    }
}
