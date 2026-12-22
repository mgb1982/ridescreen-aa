package dev.zanderp.opencfmoto

import dev.zanderp.opencfmoto.TallLayout.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TallLayoutTest {
    @Test fun onlyClearlyPortraitDashesAreTall() {
        assertTrue(TallLayout.isTall(480, 736))
        assertTrue(TallLayout.isTall(592, 752))
        assertTrue(TallLayout.isTall(800, 951))
        assertFalse(TallLayout.isTall(720, 712))
        assertFalse(TallLayout.isTall(544, 512))
        assertFalse(TallLayout.isTall(800, 416))
        assertFalse(TallLayout.isTall(0, 0))
    }

    private val shapes = listOf(480 to 736, 592 to 752, 800 to 951, 460 to 750, 800 to 920)
    private val layouts = listOf(
        listOf(listOf(Size(328f, 330f)), listOf(Size(160f, 160f), Size(160f, 160f))),
        listOf(listOf(Size(376f, 76f)), listOf(Size(376f, 158f)), listOf(Size(200f, 106f), Size(117f, 76f))),
        listOf(listOf(Size(320f, 284f))),
        listOf(listOf(Size(92f, 96f), Size(190f, 190f), Size(92f, 96f))),
    )

    @Test fun nothingLeavesTheDashOrOverlaps() {
        for ((w, h) in shapes) for (rows in layouts) for (n in 0..9) {
            val th = TallLayout.height(w, h)
            val r = TallLayout.solve(rows, n, th)
            assertEquals(n, r.cards.size)
            var y = TallLayout.TOP
            rows.forEachIndexed { i, row ->
                var x = 0f
                row.forEachIndexed { j, s ->
                    val p = r.rows[i][j]
                    assertTrue("${w}x$h $n", p.x >= x - .1f && p.y >= y - .1f)
                    x = p.x + s.w * p.k
                    assertTrue("${w}x$h $n right $x", x <= TallLayout.W + .1f)
                }
                y = row.indices.maxOf { r.rows[i][it].y + row[it].h * r.rows[i][it].k }
            }
            assertTrue("${w}x$h $n bottom $y", y <= th)
            for (b in r.cards) assertTrue("${w}x$h $n card", b.y >= y - .1f && b.bottom <= th && b.x >= 0f && b.right <= TallLayout.W)
        }
    }

    @Test fun hidingCardsMakesTheDialsBigger() {
        val th = TallLayout.height(592, 752)
        assertTrue(TallLayout.solve(layouts[0], 0, th).rows[0][0].k > TallLayout.solve(layouts[0], 5, th).rows[0][0].k)
    }

    @Test fun aRowAtFullWidthLetsTheOthersGrow() {
        val r = TallLayout.solve(listOf(listOf(Size(380f, 40f)), listOf(Size(200f, 200f))), 0, 613f)
        assertEquals(1f, r.rows[0][0].k, .001f)
        assertTrue(r.rows[1][0].k > 1.3f)
    }

    @Test fun emptyRowsAreSkipped() {
        val r = TallLayout.solve(listOf(emptyList(), listOf(Size(100f, 100f))), 2, 613f)
        assertTrue(r.rows[0].isEmpty())
        assertEquals(1, r.rows[1].size)
        assertTrue(TallLayout.solve(emptyList(), 0, 613f).cards.isEmpty())
    }

    @Test fun windowOnTopAndTheDataUnderIt() {
        for ((w, h) in shapes) {
            val win = AaWindowLayout.window(w, h)
            val col = AaWindowLayout.column(w, h)
            assertTrue(win.w > w * .94)
            assertTrue(col.y >= win.y + win.h && col.y + col.h <= h)
            val rows = AaColumnLayout.rows(col, 4, tall = true)
            assertEquals(4, rows.cards.size)
            assertTrue(rows.bar.x >= rows.speed.right)
            for (b in rows.cards) assertTrue(b.y >= rows.speed.bottom && b.bottom <= h && b.right <= w)
            AaWindowLayout.cover(AaWindowLayout.Box(0, 0, w, h), w, h).let { assertEquals(0, it.left); assertEquals(0, it.right) }
            assertEquals(0, MapCover.bottomPx(h, w))
        }
        assertEquals(90, MapCover.bottomPx(416, 800))
    }

    @Test fun groupScreenFitsWithItsMapOnTop() {
        for ((w, h) in shapes) {
            val th = TallLayout.height(w, h)
            val p = TallGroup.place(th)
            assertTrue(p.rows in 2..4 && p.rowH >= 34f)
            assertTrue("${w}x$h ${p.windowH}", p.windowH >= 190f)
            assertTrue(p.headerY >= 4f + p.windowH && p.listY >= p.headerY + 76f && p.footerY >= p.listY + p.listH && p.footerY + 32f <= th)
            val win = TallGroup.window(w, h)
            assertTrue(win.x > 0 && win.x + win.w < w && (win.y + win.h) * 400f / w < p.headerY)
        }
        assertEquals(4, TallGroup.place(TallLayout.height(480, 736)).rows)
    }

    @Test fun theLineStartsAtTheRider() {
        val pts = (0..10).map { GpxPoint(40.0, 3.0 + it * .001) }
        val nav = GpxNav(GpxTrack("t", pts, emptyList()))
        // A little past the third point, then a little before the sixth: in both cases the line begins there.
        for ((lon, next) in listOf(3.0022 to 3, 3.0048 to 5)) {
            val p = nav.progress(40.00001, lon)!!
            val ahead = nav.pointsAhead(p)
            assertEquals(lon, ahead.first().lon, 1e-6)
            assertEquals(pts[next], ahead[1])
            assertEquals(pts.last(), ahead.last())
        }
        val end = nav.pointsAhead(nav.progress(40.0, 3.0101)!!)
        assertEquals(pts.last().lon, end.last().lon, 1e-9)
    }
}
