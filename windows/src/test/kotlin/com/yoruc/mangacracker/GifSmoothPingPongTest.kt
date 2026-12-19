package com.yoruc.mangacracker

import com.yoruc.mangacracker.gif.GifMaker
import com.yoruc.mangacracker.gif.GifOptions
import com.yoruc.mangacracker.gif.GifSize
import com.yoruc.mangacracker.gif.ListFrames
import com.yoruc.mangacracker.gif.Pick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** "Ping-pong + smooth loop": forward and back, slowing gently into each turn instead of bouncing. */
class GifSmoothPingPongTest {
    private fun glide(n: Int): ListFrames {
        val w = 160; val h = 90
        return ListFrames(List(n) { f ->
            IntArray(w * h) { k ->
                val x = k % w; val y = k / w
                val sx = 10 + f * 2; val sy = 30
                if (x in sx until sx + 24 && y in sy until sy + 24) 0xF0C030
                else ((x * 255 / w) shl 16) or ((y * 255 / h) shl 8) or 0x40
            }
        }, w, h, 24.0)
    }

    private fun pos(p: Pick) = p.a + (p.b - p.a) * p.t.toDouble()

    @Test fun easedTurns() {
        val src = glide(48)
        val plain = GifMaker(src, GifOptions(pingPong = true, size = GifSize.SMALL, fps = 24)).timeline(24, true).first
        val smooth = GifMaker(src, GifOptions(pingPong = true, smoothTurn = true, size = GifSize.SMALL, fps = 24)).timeline(24, true).first
        val one = smooth.size / 2 + 1
        val way = smooth.subList(0, one).map(::pos)
        val steps = way.zipWithNext { a, b -> b - a }
        println("[smooth] plain ${plain.size} frames, smooth ${smooth.size}; steps start ${steps.take(4).map { "%.2f".format(it) }} " +
            "middle ${"%.2f".format(steps[steps.size / 2])} end ${steps.takeLast(4).map { "%.2f".format(it) }}")
        assertEquals("starts at the first frame", 0.0, way.first(), 1e-6)
        assertEquals("turns at the last frame", 47.0, way.last(), 0.05)
        assertTrue("never goes backwards on the way out", steps.all { it >= -1e-9 })
        assertTrue("slow into the turn", steps.last() < 0.5 * steps[steps.size / 2])
        assertTrue("slow out of the start", steps.first() < 0.5 * steps[steps.size / 2])
        assertTrue("middle at full speed", steps[steps.size / 2] > 0.95)
        // the way back is the way out reversed
        val back = smooth.subList(one, smooth.size).map(::pos)
        assertEquals(way.subList(1, way.size - 1).reversed(), back)
        assertTrue("a little longer than plain ping-pong", smooth.size > plain.size)
    }

    @Test fun makesGif() {
        val r = GifMaker(glide(48), GifOptions(pingPong = true, smoothTurn = true, size = GifSize.SMALL, fps = 24)).make()
        File("build/shots").mkdirs(); r.file.copyTo(File("build/shots/smooth_pingpong.gif"), overwrite = true)
        println("[smooth] gif ${r.frames} frames, ${r.durationMs} ms, ${r.file.length() / 1024} KB, ${r.inBetweens} in-betweens")
        assertTrue(r.frames > 80)
    }
}
