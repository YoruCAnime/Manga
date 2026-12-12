package com.yoruc.mangacracker

import com.yoruc.mangacracker.gif.GifMaker
import com.yoruc.mangacracker.gif.GifOptions
import com.yoruc.mangacracker.gif.GifSize
import com.yoruc.mangacracker.gif.ListFrames
import com.yoruc.mangacracker.gif.Loop
import com.yoruc.mangacracker.gif.LoopFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Perfect loop: the seam is found where the motion comes back, a held drawing isn't doubled, no repeat = fade. */
class GifLoopTest {
    private val w = 160; private val h = 90

    /** A ball going round once every [period] frames (drawn on [hold]s, like anime), [count] frames from [phase]. */
    private fun clip(count: Int, period: Int, hold: Int = 1, phase: Int = 0, drift: Boolean = false) = ListFrames((0 until count).map { k ->
        val q = ((k + phase) / hold) * hold
        val a = 2 * PI * q / period
        val cx = 80 + 50 * cos(a) + (if (drift) k * 0.8 else 0.0); val cy = 45 + 30 * sin(a)
        IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val dx = x - cx; val dy = y - cy
            if (dx * dx + dy * dy < 100) 0xF04060 else (0x203040 + (x / 20) * 0x000800)
        }
    }, w, h, 24.0)

    @Test fun findsTheSeam() {
        // the user's trim: a little more than one round (24 frames), starting 2 frames in
        val f = clip(30, 24, phase = 2)
        val lp = Loop.find(f)!!
        println("[loop] $lp")
        assertEquals("no fade", 0, lp.fade)
        assertEquals("one round", 24, lp.end - lp.start)
        val lf = LoopFrames(f, lp)
        assertEquals("shown + target", 25, lf.count)
        assertTrue("target looks like the start", lf.frame(24).contentEquals(lf.frame(0)))
    }

    @Test fun heldDrawingNotDoubled() {
        // drawn on threes: the round's first drawing comes back as a hold of 3 at the end; the seam is its first frame
        val f = clip(31, 24, hold = 3)
        val lp = Loop.find(f)!!
        println("[loop] held: $lp")
        assertEquals(0, lp.fade)
        assertEquals("ends at the first frame of the end hold", 24, lp.end - lp.start)
    }

    @Test fun noRepeatFades() {
        val f = clip(40, 200, drift = true)
        val lp = Loop.find(f)!!
        println("[loop] none: $lp")
        assertTrue("fades", lp.fade > 0)
        val lf = LoopFrames(f, lp)
        assertTrue("wraps to the start", lf.frame(lf.count - 1).contentEquals(lf.frame(0)))
    }

    @Test fun gifLengths() {
        val f = clip(30, 24, phase = 2)
        for (speed in listOf(1f, 0.5f)) {
            val r = GifMaker(f, GifOptions(speed, false, GifSize.SMALL, 0, loop = true)).make()
            val plain = GifMaker(f, GifOptions(speed, false, GifSize.SMALL, 0)).make()
            println("[loop] speed $speed: loop ${r.durationMs} ms, ${r.frames} frames; plain ${plain.durationMs} ms")
            // one round = 24 frames at 24 fps = 1 s (2 s at half speed), give or take a GIF frame
            assertEquals(1000.0 / speed, r.durationMs.toDouble(), 45.0)
            r.file.delete(); plain.file.delete()
        }
    }
}
