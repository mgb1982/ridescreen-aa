// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AaWindowLayoutTest {
    @Test fun windowAndColumnDoNotOverlapAndStayInside() {
        for ((w, h) in listOf(1024 to 464, 1280 to 535, 800 to 416, 1024 to 425)) {
            val win = AaWindowLayout.window(w, h)
            val col = AaWindowLayout.column(w, h)
            assertTrue(win.x >= 0 && win.y >= 0 && win.x + win.w <= w && win.y + win.h <= h)
            assertTrue(col.x >= win.x + win.w)
            assertTrue(col.x + col.w <= w && col.y + col.h <= h)
            assertTrue("column too narrow at ${w}x$h", col.w >= w / 4)
        }
    }

    @Test fun designRectangleLandsWhereTheDesignIsDrawn() {
        val s = AaWindowLayout.PackScreen(22f, 120f, 260f, 170f, cover = true)
        // 800x416: the design space itself
        AaWindowLayout.fromDesign(s, 800, 416).let { assertEquals(22, it.x); assertEquals(120, it.y); assertEquals(260, it.w); assertEquals(170, it.h) }
        // 1024x464 (125X): scale 464/416, centred sideways
        val k = 464 / 416f; val dx = (1024 - 800 * k) / 2f
        AaWindowLayout.fromDesign(s, 1024, 464).let {
            assertEquals(Math.round(dx + 22 * k), it.x); assertEquals(Math.round(120 * k), it.y)
            assertEquals(Math.round(dx + 282 * k) - it.x, it.w); assertEquals(Math.round(290 * k) - it.y, it.h)
        }
        // a rectangle past the canvas is clamped, never empty
        // A portrait version is 400x508: on 592x752 it fills the width and is centred, two pixels of a line to spare.
        AaWindowLayout.fromDesign(AaWindowLayout.PackScreen(10f, 30f, 380f, 320f, true, 400f, 508f), 592, 752).let {
            assertEquals(15, it.x); assertEquals(44, it.y); assertEquals(562, it.w); assertEquals(474, it.h)
        }
        AaWindowLayout.fromDesign(AaWindowLayout.PackScreen(700f, 380f, 400f, 200f, false), 800, 416).let {
            assertTrue(it.w >= 1 && it.h >= 1 && it.x + it.w <= 800 && it.y + it.h <= 416)
        }
    }

    @Test fun activeIsThePackRectangleWhileADesignAsksForIt() {
        try {
            AaWindowLayout.packScreen = null
            AaWindowLayout.active(1024, 464).let { a -> val w = AaWindowLayout.window(1024, 464); assertEquals(w.x, a.x); assertEquals(w.w, a.w) }
            AaWindowLayout.packScreen = AaWindowLayout.PackScreen(22f, 120f, 260f, 170f, true)
            assertEquals(260, AaWindowLayout.active(800, 416).w)
        } finally { AaWindowLayout.packScreen = null }
    }

    @Test fun coverFillsTheBoxAndTouchesMapBack() {
        val win = AaWindowLayout.Box(100, 50, 300, 200)
        for ((fw, fh) in listOf(800 to 480, 1280 to 400, 480 to 800)) for (crop in listOf(0, 25)) {
            val p = AaWindowLayout.placeCover(win, fw, fh, crop)
            assertEquals(win.x, p.clip.x); assertEquals(win.w, p.clip.w); assertEquals(win.h, p.clip.h)
            // the picture covers the whole box
            assertTrue(p.draw.x <= win.x && p.draw.x + p.draw.w >= win.x + win.w)
            assertTrue(p.draw.y <= win.y && p.draw.y + p.draw.h >= win.y + win.h)
            // same scale both ways (nothing stretched)
            assertEquals(p.draw.w.toDouble() / fw, p.draw.h.toDouble() / fh, 0.01)
            // a touch in the middle of the box lands inside the picture; outside the box it is not Android Auto's
            val mid = AaWindowLayout.windowToSource(p, fw, fh, win.x + win.w / 2, win.y + win.h / 2)!!
            assertTrue(mid.first in 0 until fw && mid.second in 0 until fh)
            assertEquals(null, AaWindowLayout.windowToSource(p, fw, fh, win.x - 1, win.y + 10))
        }
    }

    @Test fun fitLetterboxesWithoutCropping() {
        val box = AaWindowLayout.Box(10, 10, 600, 400)
        val f = AaWindowLayout.fit(box, 800, 480)   // 5:3 into 3:2 → full width, bars top/bottom
        assertEquals(600, f.w)
        assertEquals(360, f.h)
        assertEquals(10, f.x)
        assertEquals(30, f.y)
    }

    @Test fun fitWithUnknownSourceKeepsTheBox() {
        val box = AaWindowLayout.Box(1, 2, 3, 4)
        assertEquals(3, AaWindowLayout.fit(box, 0, 0).w)
    }

    @Test fun windowAndColumnStayAboveTheDashStrip() {
        for ((w, h) in listOf(800 to 416, 1024 to 464, 1280 to 535)) {
            val win = AaWindowLayout.window(w, h)
            val col = AaWindowLayout.column(w, h)
            assertTrue("window runs under the strip at ${w}x$h", win.y + win.h <= AaWindowLayout.visibleBottom(w, h))
            assertTrue("column runs under the raised strip at ${w}x$h", col.y + col.h <= AaWindowLayout.visibleBottomRight(w, h))
            assertTrue(win.h > h / 2 && col.h > h / 2)
        }
    }

    @Test fun the125xWindowFitsAndroidAutoAlmostExactly() {
        // 800x416 canvas: window ~500x314 (aspect 1.59) for a 800x480 Android Auto (1.67): nearly no dead band.
        val win = AaWindowLayout.window(800, 416)
        assertEquals(320, AaWindowLayout.visibleBottom(800, 416) - 6)
        val f = AaWindowLayout.fit(win, 800, 480)
        assertTrue("dead band ${win.h - f.h}px", win.h - f.h <= 20)
        assertEquals(win.w, f.w)
    }

    private val win125 = AaWindowLayout.window(800, 416)

    @Test fun noCropIsThePlainFit() {
        val p = AaWindowLayout.placeZoomed(win125, 800, 480, 0, 0)
        val f = AaWindowLayout.fit(win125, 800, 480)
        assertEquals(f.w, p.draw.w); assertEquals(f.h, p.draw.h); assertEquals(f.x, p.clip.x); assertEquals(f.y, p.clip.y)
    }

    @Test fun bottomBarIsCutAndNothingLeavesTheWindow() {
        val p = AaWindowLayout.placeZoomed(win125, 800, 480, 25)
        assertTrue(p.clip.x >= win125.x && p.clip.y >= win125.y)
        assertTrue(p.clip.x + p.clip.w <= win125.x + win125.w && p.clip.y + p.clip.h <= win125.y + win125.h)
        val hidden = (p.draw.y + p.draw.h) - (p.clip.y + p.clip.h)
        assertTrue("hidden ${hidden}px of ${p.draw.h}", hidden >= p.draw.h * 22 / 100 && hidden <= p.draw.h * 28 / 100)
        assertTrue("top of the picture stays", p.draw.y == p.clip.y)
    }

    @Test fun zoomFillsMoreOfTheWindowButCutsLittleSideways() {
        val plain = AaWindowLayout.placeZoomed(win125, 800, 480, 25, 0)
        val zoom = AaWindowLayout.placeZoomed(win125, 800, 480, 25)
        assertTrue(zoom.clip.h > plain.clip.h)
        val cutSide = (zoom.draw.w - zoom.clip.w) * 100 / zoom.draw.w
        assertTrue("cut $cutSide% sideways", cutSide <= AaWindowLayout.MAX_SIDE_CROP_PCT)
    }

    @Test fun touchesMapThroughTheZoom() {
        val p = AaWindowLayout.placeZoomed(win125, 800, 480, 25)
        val c = p.clip
        val top = AaWindowLayout.windowToSource(p, 800, 480, c.x + c.w / 2, c.y)!!
        assertTrue(top.second <= 2)
        val bottom = AaWindowLayout.windowToSource(p, 800, 480, c.x + c.w / 2, c.y + c.h - 1)!!
        assertTrue("bottom of the visible part is ${bottom.second} of 480", bottom.second in 340..365)
        assertEquals(null, AaWindowLayout.windowToSource(p, 800, 480, c.x - 1, c.y))
        assertEquals(null, AaWindowLayout.windowToSource(p, 800, 480, c.x, c.y + c.h))
    }

    @Test fun unknownFrameKeepsTheWindow() {
        assertEquals(win125.w, AaWindowLayout.placeZoomed(win125, 0, 0, 25).clip.w)
    }

    @Test fun theStripCoversTheWholeMapButNotADesignsRectangleAboveIt() {
        val whole = AaWindowLayout.cover(AaWindowLayout.Box(0, 0, 800, 416), 800, 416)
        assertEquals(90, whole.left)
        assertEquals(132, whole.right)   // the strip steps up under the dash's own speed
        val group = AaWindowLayout.cover(AaWindowLayout.Box(16, 16, 384, 304), 800, 416)
        assertEquals(0, group.left)
        assertEquals(0, group.right)     // the limit goes in the corner, not 66 px above it (ride of 16 Dec 2026)
        val low = AaWindowLayout.cover(AaWindowLayout.Box(16, 16, 384, 330), 800, 416)
        assertEquals(20, low.right)      // it doesn't reach the step: as much as on the left
    }

    @Test fun theFullScreenMapTakesTheWholeDash() {
        val before = AaWindowLayout.packScreen
        try {
            AaWindowLayout.packScreen = AaWindowLayout.PackScreen(16f, 16f, 384f, 304f, true)
            AaWindowLayout.whole = true
            val b = AaWindowLayout.active(1024, 464)
            assertEquals(listOf(0, 0, 1024, 464), listOf(b.x, b.y, b.w, b.h))
        } finally { AaWindowLayout.whole = false; AaWindowLayout.packScreen = before }
        assertEquals(win125.w, AaWindowLayout.active(800, 416).w)
    }
}
