package com.yoruc.mangacracker

import com.yoruc.mangacracker.cutout.PageJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A strip cut into pages comes back together round the long-press, only where the drawing runs over a page's end. */
class PageJoinTest {
    private val w = 200
    private val white = 0xFFFFFFFF.toInt()

    /** A strip of [h] rows: paper, with a "figure" (rows of mixed greys) on rows [f0, f1). */
    private fun strip(h: Int, f0: Int, f1: Int) = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        if (y in f0 until f1 && x in 40..160) { val v = (x * 7 + y * 13) % 200; (0xFF shl 24) or (v shl 16) or (v shl 8) or v } else white
    }

    private fun rows(px: IntArray, y0: Int, y1: Int) = px.copyOfRange(y0 * w, y1 * w)

    /** Pages of the strip at the given cuts; piece() serves them the way the app does. */
    private fun pages(px: IntArray, h: Int, cuts: List<Int>): List<IntArray> = (listOf(0) + cuts + h).zipWithNext().map { (a, b) -> rows(px, a, b) }

    private fun join(pages: List<IntArray>, at: Int, x: Int, y: Int, reach: Int, maxH: Int = 100_000) = runBlocking {
        val cur = pages[at]
        PageJoin.join(PageJoin.Slice(cur, w, cur.size / w, true), x, y, true, true, reach, maxH) { dir, away, want ->
            pages.getOrNull(at + dir * away)?.let { p ->
                val h = p.size / w; val r = want.coerceIn(1, h)
                PageJoin.Slice(if (dir < 0) rows(p, h - r, h) else rows(p, 0, r), w, r, r == h)
            }
        }
    }

    @Test fun plainRowsAreNotArt() {
        val px = strip(100, 40, 60)
        assertFalse(PageJoin.artAt(px, w, 100, 10))
        assertTrue(PageJoin.artAt(px, w, 100, 50))
        // a black gutter with a little noise is plain too
        val black = IntArray(w * 4) { (0xFF shl 24) or ((it % 5) * 0x010101) }
        assertFalse(PageJoin.artAt(black, w, 4, 1))
    }

    @Test fun figureOverTheBottomEdgeComesBackWhole() {
        // figure on rows 300..700, the page ends at 500 in the middle of her
        val h = 1000; val px = strip(h, 300, 700)
        val p = pages(px, h, listOf(500))
        val j = join(p, 0, 100, 400, reach = 400)
        assertEquals(0, j.above)
        assertEquals(300, j.below)                       // 400 wanted below the press, 100 of them were on the page
        assertEquals(400, j.y)
        assertArrayEquals(rows(px, 0, 800), j.px)        // exactly the strip's own rows
    }

    @Test fun figureOverTheTopEdgeComesBackWhole() {
        val h = 1000; val px = strip(h, 300, 700)
        val p = pages(px, h, listOf(500))
        val j = join(p, 1, 100, 100, reach = 400)        // pressed on the second page, row 600 of the strip
        assertEquals(300, j.above)
        assertEquals(400, j.y)
        assertArrayEquals(rows(px, 200, 1000), j.px)
    }

    @Test fun paperAtTheEdgeJoinsNothing() {
        // the figure ends before the page does: the next page is somebody else's
        val h = 1000; val px = strip(h, 100, 400)
        val p = pages(px, h, listOf(500))
        val j = join(p, 0, 100, 300, reach = 600)
        assertEquals(0, j.above + j.below)
        assertEquals(500, j.h)
    }

    @Test fun shortPagesChainAndStopAtPaper() {
        // figure on 150..620 over pages cut at 200, 400, 600, 800: pressed on the first one
        val h = 1000; val px = strip(h, 150, 620)
        val p = pages(px, h, listOf(200, 400, 600, 800))
        val j = join(p, 0, 100, 180, reach = 900)
        // pages 2, 3, 4 come on (the 4th starts with her, ends on paper), the 5th does not
        assertEquals(600, j.below)
        assertArrayEquals(rows(px, 0, 800), j.px)
    }

    @Test fun neverTallerThanAllowed() {
        val h = 1000; val px = strip(h, 300, 900)
        val p = pages(px, h, listOf(500))
        val j = join(p, 0, 100, 400, reach = 900, maxH = 650)
        assertEquals(650, j.h)
    }

    @Test fun anotherWidthIsLeftOff() = runBlocking {
        val px = strip(500, 300, 500)
        val j = PageJoin.join(PageJoin.Slice(px, w, 500, true), 100, 400, true, true, 400, 100_000) { _, _, r -> PageJoin.Slice(IntArray(150 * r), 150, r, false) }
        assertEquals(500, j.h)
    }
}
