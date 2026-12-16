package tv.roxy.tv.music

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** How loud what plays is, as the player's moving background reads it (SoundLevel.kt). */
class SoundLevelTest {
    @After fun quiet() = SoundLevel.forget()

    private fun shorts(vararg v: Int) = ByteBuffer.allocate(v.size * 2).order(ByteOrder.nativeOrder()).also { b -> v.forEach { b.putShort(it.toShort()) }; b.flip() }
    private fun floats(vararg v: Float) = ByteBuffer.allocate(v.size * 4).order(ByteOrder.nativeOrder()).also { b -> v.forEach { b.putFloat(it) }; b.flip() }

    @Test fun silenceIsNothingAndFullScaleIsAll() {
        assertEquals(0f, SoundLevel.of(shorts(0, 0, 0, 0), float = false), 0f)
        assertEquals(0f, SoundLevel.of(floats(0f, 0f), float = true), 0f)
        assertEquals(1f, SoundLevel.of(shorts(32767, -32768, 32767, -32768), float = false), 0.001f)
        assertEquals(1f, SoundLevel.of(floats(1f, -1f, 1f, -1f), float = true), 0.0001f)
        assertEquals("nothing to read is nothing", 0f, SoundLevel.of(shorts(), float = false), 0f)
    }

    @Test fun theLevelIsTheLoudnessInDecibelsOverTheLastFifty() {
        // 0.1 of full scale is -20 dBFS: 30 of the 50 decibels the level spans.
        assertEquals(0.6f, SoundLevel.of(floats(0.1f, -0.1f, 0.1f, -0.1f), float = true), 0.001f)
        assertEquals(0.6f, SoundLevel.of(shorts(3277, -3277, 3277, -3277), float = false), 0.001f)
        // -60 dBFS is under the floor: still silence to the picture.
        assertEquals(0f, SoundLevel.of(floats(0.001f, -0.001f), float = true), 0f)
        assertEquals("the buffer is read, not used up", 8, shorts(1, 2, 3, 4).also { SoundLevel.of(it, false) }.remaining())
    }

    @Test fun samplesAreReadOnlyWhileSomebodyLooks() {
        assertFalse(SoundLevel.watched)
        val one = SoundLevel.watch()
        val two = SoundLevel.watch()
        assertTrue(SoundLevel.watched)
        one()
        one()
        assertTrue("an end said twice ends one look", SoundLevel.watched)
        SoundLevel.say(0.8f)
        two()
        assertFalse(SoundLevel.watched)
        assertEquals("the last to stop looking leaves silence behind", 0f, SoundLevel.now(), 0f)
    }

    @Test fun aLevelSaidLongAgoIsSilence() {
        assertEquals("nothing said yet", 0f, SoundLevel.now(), 0f)
        SoundLevel.say(0.7f, atNs = 1_000_000_000L)
        assertEquals(0.7f, SoundLevel.now(atNs = 1_000_000_000L + SoundLevel.STALE_NS), 0f)
        assertEquals("paused, stopped, or at the queue's end: nothing goes through the sound path", 0f, SoundLevel.now(atNs = 1_000_000_001L + SoundLevel.STALE_NS), 0f)
    }

    @Test fun theTimelineSaysTheLevelOfWhatIsHeardNow() {
        val heard = LevelTimeline(size = 4)
        assertNull("nothing handed on yet", heard.at(0))
        heard.add(1_000, 0.2f)
        heard.add(2_000, 0.9f)
        heard.add(3_000, 0.4f)
        assertNull("nothing heard before the first buffer's time", heard.at(999))
        assertEquals(0.2f, heard.at(1_000))
        assertEquals("handed on, not yet heard: the one before stands", 0.9f, heard.at(2_999))
        assertEquals(0.4f, heard.at(10_000))
        heard.add(4_000, 0.1f)
        heard.add(5_000, 0.3f)
        assertNull("written over in the ring", heard.at(1_500))
        assertEquals(0.9f, heard.at(2_500))
        heard.clear()
        assertNull("a seek forgets", heard.at(10_000))
    }
}
