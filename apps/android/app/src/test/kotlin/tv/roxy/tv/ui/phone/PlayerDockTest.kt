package tv.roxy.tv.ui.phone

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player's place in the phone app: open over the pages, docked as a small floating
 * picture, or gone. And the way between open and docked: where the picture is, and where a
 * finger letting go leaves it.
 */
class PlayerDockTest {
    @Test fun openedItCoversTheAppAndCanBeDockedOpenedAgainAndClosed() {
        val dock = PlayerDock()
        assertFalse(dock.isOpen)
        dock.minimize() // nothing to dock: nothing happens
        assertFalse(dock.mini)
        dock.expand()
        assertNull(dock.request)

        dock.open("e3", "Three", fromStart = true, startMs = 5_000)
        assertEquals(DockRequest("e3", "Three", true, 5_000, key = 1), dock.request)
        assertFalse("a player just opened is open, not docked", dock.mini)
        dock.minimize()
        assertTrue(dock.mini && dock.isOpen)
        dock.expand()
        assertFalse(dock.mini)
        dock.minimize()
        dock.close()
        assertFalse(dock.isOpen || dock.mini)
    }

    // Opening something while a player is docked opens it (the new one), and every opening
    // is a player of its own, the same episode again included.
    @Test fun anotherOpeningIsAnotherPlayerAndOpensIt() {
        val dock = PlayerDock()
        dock.open("e3", "Three")
        dock.minimize()
        dock.open("e4", "Four")
        assertFalse(dock.mini)
        assertEquals("e4", dock.request?.id)
        assertEquals(-1L, dock.request?.startMs)
        val first = dock.request!!.key
        dock.open("e4", "Four")
        assertNotEquals(first, dock.request!!.key)
    }

    // The system ending the app in the background does not end the player: it is restored as it was.
    @Test fun itIsKeptAsItWas() {
        val scope = SaverScope { true }
        // (Nothing is saved for a dock with no player in it: it is made anew, empty.)
        fun again(d: PlayerDock) = with(PlayerDock.Saver) { scope.save(d) }?.let { PlayerDock.Saver.restore(it)!! } ?: PlayerDock()
        val dock = PlayerDock().apply { open("e3", "Three", fromStart = true, startMs = 9_000); minimize() }
        val back = again(dock)
        assertEquals(dock.request, back.request)
        assertTrue(back.mini)
        back.open("e4", "Four")
        assertTrue("keys go on from where they were", back.request!!.key > dock.request!!.key)
        assertNull(again(PlayerDock()).request)
    }

    // An opening over pages in use comes up from below, once; one that takes an open player's place is simply there.
    @Test fun onlyAnOpeningOverThePagesRises() {
        val dock = PlayerDock()
        dock.open("e3", "Three")
        val first = dock.request!!.key
        assertTrue("opened from a page", dock.rises(first))
        assertFalse("asked again (the page was drawn anew): it has risen", dock.rises(first))

        dock.open("e4", "Four") // the next episode's row, on the open player
        assertFalse("in an open player's place", dock.rises(dock.request!!.key))

        dock.minimize()
        dock.open("e5", "Five") // a row of the page under the docked player
        assertTrue("over the pages again", dock.rises(dock.request!!.key))

        val scope = SaverScope { true }
        val back = PlayerDock.Saver.restore(with(PlayerDock.Saver) { scope.save(PlayerDock().apply { open("e3", "Three") }) }!!)!!
        assertFalse("restored with the app, it is where it was", back.rises(back.request!!.key))
    }

    private val room = DockRoom(left = 0f, top = 100f, right = 1000f, bottom = 2000f)

    @Test fun thePictureGoesFromThePagesTopToACardInTheLowerCorner() {
        val open = DockLayout.open(screenW = 1000f, top = 100f, aspect = 16f / 9f)
        assertEquals(DockFrame(0f, 100f, 1000f, 562.5f), open)
        val mini = DockLayout.mini(DockCorner.BottomEnd, screenW = 1000f, room = room, margin = 20f, aspect = 16f / 9f)
        assertEquals("not quite half the screen wide", 480f, mini.w)
        assertEquals(270f, mini.h)
        assertEquals("a margin in from the right", 980f, mini.right)
        assertEquals("and above what stands at the bottom", 1980f, mini.bottom)
        assertEquals(open, DockLayout.between(open, mini, 0f))
        assertEquals(mini, DockLayout.between(open, mini, 1f))
        // Past either end there is nowhere further to go.
        assertEquals(open, DockLayout.between(open, mini, -0.3f))
        assertEquals(mini, DockLayout.between(open, mini, 1.7f))
        assertEquals(mini.y - open.y, DockLayout.travel(open, mini))
        // A film wider than the screen's 16:9 box, a 4:3 show: open and docked the picture has the file's shape.
        assertEquals(1000f / 2.39f, DockLayout.open(1000f, 100f, 2.39f).h, 0.01f)
        assertEquals(750f, DockLayout.open(1000f, 100f, 4f / 3f).h, 0.01f)
        assertEquals(360f, DockLayout.mini(DockCorner.BottomEnd, 1000f, room, 20f, 4f / 3f).h, 0.01f)
    }

    /** It shrinks and goes down evenly; sideways it starts late (it shrinks about its middle first) and is never off the screen. */
    @Test fun onTheWayItShrinksAboutItsMiddleBeforeItHeadsForItsCorner() {
        val open = DockLayout.open(1000f, 100f, 16f / 9f)
        val mini = DockLayout.mini(DockCorner.BottomEnd, 1000f, room, 20f, 16f / 9f)
        val half = DockLayout.between(open, mini, 0.5f)
        assertEquals((open.w + mini.w) / 2, half.w, 0.01f)
        assertEquals((open.y + mini.y) / 2, half.y, 0.01f)
        assertEquals("its shape is kept", 16f / 9f, half.w / half.h, 0.001f)
        // A quarter of the way down its middle has gone a sixteenth of the way across.
        val early = DockLayout.between(open, mini, 0.25f)
        assertEquals(open.centreX + (mini.centreX - open.centreX) / 16f, early.centreX, 0.01f)
        assertTrue("room at its left by then: ${early.x}", early.x > 50f)
        assertTrue("and at its right: ${early.right}", early.right < 960f)
        var last = open
        for (i in 1..100) {
            val f = DockLayout.between(open, mini, i / 100f)
            assertTrue("inside the screen at $i: $f", f.x >= 0f && f.right <= 1000.001f)
            assertTrue("smaller and lower at every step ($i)", f.w < last.w && f.y > last.y)
            last = f
        }
    }

    @Test fun theDockedPictureHasFourCornersToRestIn() {
        fun at(c: DockCorner) = DockLayout.mini(c, 1000f, room, 20f, 16f / 9f)
        assertEquals(20f to 120f, at(DockCorner.TopStart).let { it.x to it.y })
        assertEquals(980f to 120f, at(DockCorner.TopEnd).let { it.right to it.y })
        assertEquals(20f to 1980f, at(DockCorner.BottomStart).let { it.x to it.bottom })
        assertEquals(980f to 1980f, at(DockCorner.BottomEnd).let { it.right to it.bottom })
        // What stands at the bottom (the bar, the keyboard) lifts the lower corners, not the upper ones.
        val keyboardUp = room.copy(bottom = 1200f)
        assertEquals(1180f, DockLayout.mini(DockCorner.BottomEnd, 1000f, keyboardUp, 20f, 16f / 9f).bottom)
        assertEquals(120f, DockLayout.mini(DockCorner.TopEnd, 1000f, keyboardUp, 20f, 16f / 9f).y)
    }

    @Test fun letGoItRestsInTheCornerItIsNearestOrThrownTowards() {
        val rest = DockLayout.mini(DockCorner.BottomEnd, 1000f, room, 20f, 16f / 9f)
        fun from(dx: Float, dy: Float, vx: Float = 0f, vy: Float = 0f) = DockLayout.cornerFor(rest.movedBy(dx, dy), vx, vy, room)
        assertEquals("barely moved", DockCorner.BottomEnd, from(-60f, -40f))
        assertEquals("carried past the middle", DockCorner.BottomStart, from(-300f, 0f))
        assertEquals(DockCorner.TopEnd, from(0f, -900f))
        assertEquals(DockCorner.TopStart, from(-300f, -900f))
        assertEquals("pulled down it comes back: nothing closes it but its button", DockCorner.BottomEnd, from(0f, 400f))
        // A throw counts for where it is going, not where it was let go.
        assertEquals(DockCorner.BottomStart, from(-60f, 0f, vx = -3000f))
        assertEquals(DockCorner.TopEnd, from(0f, -100f, vy = -6000f))
        assertEquals("a slow drift does not carry it across", DockCorner.BottomEnd, from(-60f, 0f, vx = -300f))
    }

    @Test fun aDragSettlesByItsFlingOrElseAtTheNearerEnd() {
        val fling = 1500f
        assertEquals(1f, DockLayout.settle(0.1f, velocity = 2000f, flingPx = fling))  // flung down from the top
        assertEquals(0f, DockLayout.settle(0.9f, velocity = -2000f, flingPx = fling)) // flung up from the bottom
        assertEquals(0f, DockLayout.settle(0.3f, velocity = 200f, flingPx = fling))   // let go near the top
        assertEquals(1f, DockLayout.settle(0.5f, velocity = 0f, flingPx = fling))
        assertEquals(1f, DockLayout.settle(0.8f, velocity = -200f, flingPx = fling))  // let go near the bottom
    }

    // The page fades first, the card's own parts come last, so the two are never read through each other.
    @Test fun thePageGoesBeforeTheCardsOwnPartsCome() {
        for (i in 0..20) {
            val p = i / 20f
            assertTrue("at $p", DockLayout.pageAlpha(p) == 0f || DockLayout.cardAlpha(p) == 0f)
        }
        assertEquals(1f, DockLayout.pageAlpha(0f))
        assertEquals(0.5f, DockLayout.pageAlpha(0.175f), 0.001f)
        assertEquals("gone a third of the way down", 0f, DockLayout.pageAlpha(0.35f))
        assertEquals(0f, DockLayout.cardAlpha(0.9f))
        assertEquals(0.5f, DockLayout.cardAlpha(0.95f), 0.001f)
        assertEquals(1f, DockLayout.cardAlpha(1f))
        assertEquals(listOf(1f, 0.5f, 0f), listOf(0f, 0.5f, 1f).map { DockLayout.groundAlpha(it) })
        // Square while open, round from half way.
        assertEquals(listOf(0f, 0.5f, 1f, 1f), listOf(0f, 0.25f, 0.5f, 1f).map { DockLayout.rounding(it) })
    }

    /** A tablet lying on its side: the picture at the screen's width left the page a strip of 50 dp. (Pixels are dp here.) */
    @Test fun onATabletLyingOnItsSideThePageStandsBesideThePicture() {
        val wide = 16f / 9f
        fun beside(w: Int, h: Int, aspect: Float = wide) = DockLayout.beside(w.toFloat(), h.toFloat(), 24f, aspect, 1f)
        for ((w, h) in listOf(320 to 693, 384 to 832, 448 to 997, 707 to 823, 800 to 1280)) assertEquals("upright, $w x $h: under it", 0f, beside(w, h))
        for ((w, h) in listOf(384 to 380, 640 to 360, 780 to 360)) assertEquals("half a phone's screen, $w x $h: as ever", 0f, beside(w, h))
        for ((w, h) in listOf(1280 to 800, 1024 to 768, 823 to 707)) for (aspect in listOf(wide, 2.39f, 4f / 3f)) {
            val page = beside(w, h, aspect)
            val picture = DockLayout.open(w.toFloat(), 24f, aspect, h.toFloat(), page)
            if (page == 0f) { assertTrue("$w x $h at $aspect: room under it", h - picture.bottom >= h * 0.35f); continue }
            assertTrue("the page is as wide as a phone's: $page", page in 340f..420f)
            assertTrue("the picture ends where the page begins, and above the foot: $picture", picture.right <= w - page + 0.5f && picture.bottom <= h + 0.5f)
            assertEquals("and has its own shape", aspect, picture.w / picture.h, 0.01f)
        }
        assertEquals(420f, beside(1280, 800))
    }
}
