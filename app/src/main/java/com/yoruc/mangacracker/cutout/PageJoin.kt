package com.yoruc.mangacracker.cutout

import kotlin.math.abs
import kotlin.math.min

/**
 * A character who runs over the end of a page: manhwa strips are cut into page pictures anywhere, also through a
 * figure. Where the drawing runs over the page's edge (its last row is not plain paper), the rows of the page before
 * or after are put back on, so the cutout sees her whole.
 */
object PageJoin {
    /** Rows of one page; [whole] = these are all of its rows. */
    class Slice(val px: IntArray, val w: Int, val h: Int, val whole: Boolean)
    /** The joined picture and where the long-press is in it; [above] / [below] = rows put on from other pages. */
    class Joined(val px: IntArray, val w: Int, val h: Int, val x: Int, val y: Int, val above: Int, val below: Int)

    /** Is there drawing on this row? Plain paper, a black gutter or a flat colour is none (JPEG noise allowed). */
    fun artAt(px: IntArray, w: Int, h: Int, row: Int): Boolean {
        if (w <= 0 || h <= 0) return false
        val o = row.coerceIn(0, h - 1) * w
        val lum = IntArray(w) { x -> val c = px[o + x]; (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8 }
        val hist = IntArray(256)
        lum.forEach { hist[it]++ }
        var seen = 0; var mid = 0
        while (mid < 255 && seen + hist[mid] < (w + 1) / 2) { seen += hist[mid]; mid++ }
        return lum.count { abs(it - mid) > 24 } > w / 50
    }

    /**
     * [cur] = the rows loaded round the long-press at ([x], [y]); [top] / [bottom] = they reach that end of the page.
     * [reach] = how many rows the cutout wants on each side of the press, [maxH] = the tallest picture to build.
     * [piece] (direction -1 / +1, how many pages away, rows wanted) gives the rows of a neighbour page nearest to this
     * one, or null when there is none.
     */
    suspend fun join(
        cur: Slice, x: Int, y: Int, top: Boolean, bottom: Boolean, reach: Int, maxH: Int,
        piece: suspend (dir: Int, away: Int, rows: Int) -> Slice?,
    ): Joined {
        var room = (maxH - cur.h).coerceAtLeast(0)
        suspend fun side(dir: Int): List<Slice> {
            val out = ArrayList<Slice>()
            var need = reach - (if (dir < 0) y else cur.h - y)
            var open = if (dir < 0) artAt(cur.px, cur.w, cur.h, 1) else artAt(cur.px, cur.w, cur.h, cur.h - 2)
            var away = 1
            while (open && need > 0 && room > 0 && away <= 3) {
                val s = runCatching { piece(dir, away, min(need, room)) }.getOrNull() ?: break
                if (s.w != cur.w || s.h <= 0) break
                out += s; need -= s.h; room -= s.h
                if (!s.whole) break
                open = if (dir < 0) artAt(s.px, s.w, s.h, 1) else artAt(s.px, s.w, s.h, s.h - 2)
                away++
            }
            return out
        }
        val below = if (bottom) side(1) else emptyList()
        val above = if (top) side(-1) else emptyList()
        if (above.isEmpty() && below.isEmpty()) return Joined(cur.px, cur.w, cur.h, x, y, 0, 0)
        val up = above.sumOf { it.h }; val down = below.sumOf { it.h }
        val px = IntArray(cur.w * (up + cur.h + down))
        var at = 0
        // the farthest page first
        (above.asReversed() + cur + below).forEach { s -> s.px.copyInto(px, at, 0, s.w * s.h); at += s.w * s.h }
        return Joined(px, cur.w, up + cur.h + down, x, y + up, up, down)
    }
}
