package tv.roxy.tv.ui.phone.music

import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.MainScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.music.Hearts
import tv.roxy.tv.music.NowPlaying
import tv.roxy.tv.music.PlayQueue
import tv.roxy.tv.music.SoundLevel
import tv.roxy.tv.ui.phone.PhoneTheme

/** The open player's moving background (Backdrop.kt) and its menu entries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class BackdropTest {
    @get:Rule val compose = createComposeRule()

    private val song = MusicTrack(id = "t1", title = "Blue Hour", artist = "Mara Voss", durationMs = 187_000, art = "abc123")
    private val hearts = Hearts(MainScope()) { _, _, _ -> }

    @After fun leave() {
        Settings.Global.putFloat(ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        SoundLevel.forget()
    }

    /** The cover as the drawings stand it in: its address is said, so a test reads which picture and at what size. */
    private val standIn = BackdropChoice("cover", moves = true) { url -> Box(Modifier.fillMaxSize().testTag("cover-stand-in").semantics { contentDescription = url }) }

    /** The background moves for ever: the clock is held and moved by hand, or the page is never idle. */
    private fun step() {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
    }

    private fun player(choice: BackdropChoice?) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalHearts provides hearts) {
                PhoneTheme {
                    if (choice == null) {
                        NowPlayingPage(NowPlaying(song, playing = true, index = 0, count = 1), PlayerHands(), queue = PlayQueue.start(listOf(song), 0), onClose = {})
                    } else {
                        CompositionLocalProvider(LocalBackdrop provides choice) {
                            NowPlayingPage(NowPlaying(song, playing = true, index = 0, count = 1), PlayerHands(), queue = PlayQueue.start(listOf(song), 0), onClose = {})
                        }
                    }
                }
            }
        }
        step()
    }

    private fun backdrops() = compose.onAllNodes(SemanticsMatcher("a background") { n -> n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null }?.startsWith("player-backdrop-") == true }, useUnmergedTree = true)

    @Test fun aPageWithNoChoiceWearsNoBackground() {
        player(null)
        backdrops().assertCountEquals(0)
    }

    @Test fun theBackgroundChosenIsWorn() {
        player(BackdropChoice("mesh", moves = false))
        compose.onNodeWithTag("player-backdrop-mesh", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player-mesh", useUnmergedTree = true).assertExists()
    }

    @Test fun offIsNone() {
        player(BackdropChoice("off", moves = true))
        backdrops().assertCountEquals(0)
        assertFalse("nothing to move, nothing listened to", SoundLevel.watched)
    }

    @Test fun theCoverIsTheSongsDrawnSmall() {
        player(standIn)
        compose.onNodeWithTag("player-backdrop-cover", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("cover-stand-in", useUnmergedTree = true).assert(
            SemanticsMatcher("the song's cover at 240 wide") { n -> n.config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription].single().endsWith("/v1/music/art/abc123?w=240") },
        )
    }

    @Test fun theSoundIsListenedToOnlyWhileTheBackgroundShowsAndMovesWithIt() {
        var shown by mutableStateOf(true)
        var moves by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            if (shown) PlayerBackdrop("cover", "abc123", Color.Red, Color.Black, moves, picture = {})
        }
        step()
        assertTrue(SoundLevel.watched)
        moves = false
        step()
        assertFalse("still, it needs no sound", SoundLevel.watched)
        moves = true
        step()
        assertTrue(SoundLevel.watched)
        shown = false
        step()
        assertFalse("the player shut: nobody listens", SoundLevel.watched)
    }

    @Test fun nothingMovesWhereThePhonesAnimationsAreOff() {
        Settings.Global.putFloat(ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        compose.mainClock.autoAdvance = false
        compose.setContent { PlayerBackdrop("mesh", "abc123", Color.Red, Color.Black, moves = true) }
        step()
        compose.onNodeWithTag("player-mesh", useUnmergedTree = true).assertExists()
        assertFalse(SoundLevel.watched)
    }

    @Test fun theMenuGoesRoundTheBackgroundsAndNamesThem() {
        var set = ""
        val names = listOf("cover", "mesh", "off").map { kind -> backdropEntry(kind) { set = it }.let { e -> e.onSelect(); e.detail to set } }
        assertEquals(listOf("Cover" to "mesh", "Colours" to "off", "Off" to "cover"), names)
        assertEquals("anything else is read as none, and leads to the first", "Off" to "cover", backdropEntry("sparkles") { set = it }.let { e -> e.onSelect(); e.detail to set })
        var moves: Boolean? = null
        backdropMovesEntry(true) { moves = it }.let { e -> assertEquals("On", e.detail); e.onSelect() }
        assertEquals(false, moves)
        backdropMovesEntry(false) { moves = it }.let { e -> assertEquals("Off", e.detail); e.onSelect() }
        assertEquals(true, moves)
    }

    @Test fun theWordsReadOverEvenAWhiteCover() {
        fun contrast(a: Color, b: Color): Float {
            val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
            return (hi + 0.05f) / (lo + 0.05f)
        }
        val seeds = listOf(tv.roxy.tv.ui.theme.RoxyColors.accent, Color(0xFFFF0000), Color(0xFFFFFF00), Color(0xFF00FF00), Color(0xFF00FFFF), Color(0xFF0000FF), Color(0xFFFF00FF), Color.White, Color.Black, Color(0xFF808080), Color(0xFF3A2416), Color(0xFFF6D5DE), Color(0xFF060B2A))
        for (seed in seeds) for (kind in listOf("cover", "mesh")) {
            val look = MusicLook(seed)
            // The worst picture there is: a cover all white; a mesh at its lightest colour (a corner is a mix of its four), lifted as on the loudest hit.
            val picture = if (kind == "cover") Color.White else Color.White.copy(alpha = MESH_LIFT).compositeOver(tv.roxy.tv.music.Mesh.palette(seed.toArgb()).map { Color(it) }.maxBy { it.luminance() })
            val dimmed = look.page.copy(alpha = dimOf(kind)).compositeOver(picture)
            // At the top, where the album's name is: the vignette is whole there.
            val top = look.page.copy(alpha = VIGNETTE).compositeOver(dimmed)
            for ((what, words) in listOf("the album" to look.mid, "the count" to look.soft)) {
                val c = contrast(words.compositeOver(top), top)
                assertTrue("${seed.toArgb().toUInt().toString(16)} $kind: $what at the top ($c)", c >= 4.5f)
            }
            // On the panel, at its top, in the vignette's clear middle: the song's name, its artist, the times.
            val panel = panelColours(look, worn = true).first().compositeOver(dimmed)
            val name = contrast(look.text.compositeOver(panel), panel)
            assertTrue("${seed.toArgb().toUInt().toString(16)} $kind: the song's name ($name)", name >= 7f)
            for ((what, words) in listOf("the artist" to look.soft, "the album line" to look.mid)) {
                val c = contrast(words.compositeOver(panel), panel)
                assertTrue("${seed.toArgb().toUInt().toString(16)} $kind: $what ($c)", c >= 4.5f)
            }
            val accent = contrast(look.accent, panel)
            assertTrue("${seed.toArgb().toUInt().toString(16)} $kind: the line of what was heard and the lit buttons ($accent)", accent >= 3f)
        }
    }

    @Test fun aBarePlayerKeepsItsPanelAsItWas() {
        val look = MusicLook(Color(0xFF9A4A32))
        assertEquals(listOf(look.panelTop(0.34f), look.panelFoot(0.10f)), panelColours(look, worn = false))
        assertTrue("worn, it lets the background through", panelColours(look, worn = true).all { it.alpha < 1f })
        assertTrue(backdropWorn("cover") && backdropWorn("mesh") && !backdropWorn("off") && !backdropWorn(""))
    }
}
