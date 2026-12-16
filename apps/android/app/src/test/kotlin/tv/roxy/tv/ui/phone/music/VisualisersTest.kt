package tv.roxy.tv.ui.phone.music

import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.MainScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

/** The player's visualisers: the choice, its list, what listens, what is drawn (Visualisers.kt). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xxhdpi")
class VisualisersTest {
    @get:Rule val compose = createComposeRule()

    @After fun leave() {
        Settings.Global.putFloat(ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        SoundLevel.forget()
    }

    private fun step() {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
    }

    @Test fun oneMainStyleAtATimeAndAnyExtras() {
        val c = VisualiserChoice(setOf("bars", "rings"))
        assertEquals("bars", c.main)
        assertEquals("another main style takes its place", setOf("waves", "rings"), c.withMain("waves").on)
        assertEquals(setOf("rings"), c.withMain("none").on)
        assertEquals("an extra goes with it", setOf("bars", "rings", "glow"), c.toggled("glow").on)
        assertEquals(setOf("bars"), c.toggled("rings").on)
        assertTrue(c.needsBands)
        assertFalse("rings and sparks move by the level and the beat alone", VisualiserChoice(setOf("rings", "burst", "particles")).needsBands)
        assertTrue("edge lights read the bands", VisualiserChoice(setOf("edges")).needsBands)
        assertFalse("the cover's colours alone draw nothing", VisualiserChoice(setOf(COVER_COLOURS)).any)
    }

    @Test fun theMenuSumsItUp() {
        assertEquals("Off", VisualiserChoice().summary)
        assertEquals("Bars", VisualiserChoice(setOf("bars")).summary)
        assertEquals("Waves + 2", VisualiserChoice(setOf("waves", "rings", "glow")).summary)
        assertEquals("Beat rings", VisualiserChoice(setOf("rings")).summary)
        assertEquals("3 extras", VisualiserChoice(setOf("rings", "burst", "particles")).summary)
        assertEquals("the reference's start", "3 extras", VisualiserChoice(setOf("rings", "burst", "particles")).summary)
    }

    @Test fun theListMarksWhatIsOnAndAPressChangesIt() {
        var set: VisualiserChoice? = null
        val list = visualiserChoices(VisualiserChoice(setOf("outline", "rings"))) { set = it }
        assertEquals(
            listOf("None", "Bars", "Mirrored bars", "Waves", "Outline", "Edge lights", "Glow", "Beat rings", "Reactive particles", "Particles", "Colours from the cover"),
            list.entries.map { it.label },
        )
        assertEquals(listOf("Outline"), list.entries.filter { it.icon == Icons.Filled.RadioButtonChecked }.map { it.label })
        assertEquals(listOf("Beat rings"), list.entries.filter { it.icon == Icons.Filled.CheckBox }.map { it.label })
        list.entries.first { it.label == "Bars" }.onSelect()
        assertEquals(setOf("bars", "rings"), set!!.on)
        list.entries.first { it.label == "Glow" }.onSelect()
        assertEquals(setOf("outline", "rings", "glow"), set!!.on)
        list.entries.first { it.label == "Colours from the cover" }.onSelect()
        assertTrue(set!!.coverColours)
        var opened = 0
        visualiserEntry(VisualiserChoice(setOf("bars"))) { opened++ }.let { assertEquals("Bars", it.detail); it.onSelect() }
        assertEquals(1, opened)
    }

    @Test fun itListensOnlyToWhatItNeedsAndOnlyWhileItIsThere() {
        var choice by mutableStateOf(VisualiserChoice(setOf("rings")))
        var running: VisualiserState? = null
        compose.mainClock.autoAdvance = false
        compose.setContent { running = rememberVisualiser(choice, playing = true) }
        step()
        assertNotNull(running)
        assertTrue(SoundLevel.watched)
        assertFalse("rings need no bands", SoundLevel.bandsWatched)
        choice = VisualiserChoice(setOf("rings", "bars"))
        step()
        assertTrue(SoundLevel.bandsWatched)
        choice = VisualiserChoice()
        step()
        assertNull("nothing chosen: none", running)
        assertFalse(SoundLevel.watched)
        assertFalse(SoundLevel.bandsWatched)
    }

    @Test fun nothingMovesWhereThePhonesAnimationsAreOff() {
        Settings.Global.putFloat(ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        var running: VisualiserState? = VisualiserState()
        compose.mainClock.autoAdvance = false
        compose.setContent { running = rememberVisualiser(VisualiserChoice(setOf("bars", "rings")), playing = true) }
        step()
        assertNull(running)
        assertFalse(SoundLevel.watched)
    }

    @Test fun aBeatSetsOffARingAndABurstButNotTheCountFoundAtTheFirstLook() {
        val state = VisualiserState()
        state.coverHalf = 150f to 150f
        // A loud start: a beat at once, but it is the first look.
        state.step(0.016f, playing = true, loudness = 0.9f, bands = null, motesOn = false)
        assertTrue("not at the first look", state.rings.rings.none { it.age < tv.roxy.tv.music.VisualiserParts.LIFE })
        repeat(60) { state.step(0.05f, true, 0.2f, null, false) }
        state.step(0.016f, true, 0.95f, null, false)
        assertEquals(1, state.rings.rings.count { it.age < tv.roxy.tv.music.VisualiserParts.LIFE })
        assertEquals(12, state.sparks.sparks.count { it.alive })
        assertTrue(state.moving)
    }

    private val song = MusicTrack(id = "t1", title = "Blue Hour", artist = "Mara Voss", durationMs = 187_000, art = "abc123")

    private fun player(choice: VisualiserChoice) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalHearts provides Hearts(MainScope()) { _, _, _ -> }, LocalVisualiser provides choice) {
                PhoneTheme { NowPlayingPage(NowPlaying(song, playing = true, index = 0, count = 1), PlayerHands(), queue = PlayQueue.start(listOf(song), 0), onClose = {}) }
            }
        }
        step()
    }

    private fun drawn(tag: String) = compose.onAllNodes(androidx.compose.ui.test.hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun eachChosenVisualiserIsDrawnInItsPlace() {
        player(VisualiserChoice(setOf("bars", "edges", "particles", "rings")))
        assertTrue(drawn("visualiser-bars"))
        assertTrue(drawn("visualiser-edges"))
        assertTrue(drawn("visualiser-particles"))
        assertTrue("round the cover", drawn("visualiser-artwork"))
        assertFalse(drawn("visualiser-waves"))
    }

    @Test fun noneChosenNoneDrawn() {
        player(VisualiserChoice())
        for (tag in listOf("visualiser-bars", "visualiser-waves", "visualiser-edges", "visualiser-particles", "visualiser-artwork")) assertFalse(tag, drawn(tag))
    }
}
