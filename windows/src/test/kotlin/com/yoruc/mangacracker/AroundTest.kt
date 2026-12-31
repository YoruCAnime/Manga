package com.yoruc.mangacracker

import com.yoruc.mangacracker.cutout.Mask
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Draw around": outside the loop goes, inside stays as it was. */
class AroundTest {
    @Test fun keepsInsideTheLoop() {
        val w = 40; val h = 30
        val a = FloatArray(w * h) { 1f }
        // a triangle-ish loop drawn by hand (not closed: the last point joins the first)
        Mask.keepInside(a, w, h, floatArrayOf(5f, 5f, 35f, 5f, 35f, 25f, 5f, 25f, 4.5f, 6f))
        assertEquals(0f, a[2 * w + 2], 0f)          // outside, top left
        assertEquals(0f, a[28 * w + 38], 0f)        // outside, bottom right
        assertEquals(1f, a[15 * w + 20], 0f)        // inside
        assertEquals(1f, a[6 * w + 6], 0f)
        val inside = a.count { it > 0.5f }
        println("[around] kept $inside px of ${w * h}")
        assert(inside in 560..640)
    }
}
