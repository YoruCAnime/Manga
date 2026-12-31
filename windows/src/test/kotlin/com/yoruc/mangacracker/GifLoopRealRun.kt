package com.yoruc.mangacracker

import com.yoruc.mangacracker.gif.GifMaker
import com.yoruc.mangacracker.gif.GifOptions
import com.yoruc.mangacracker.gif.GifSize
import com.yoruc.mangacracker.gif.Loop
import com.yoruc.mangacracker.platform.ClipRecorder
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Perfect loop on a real, re-compressed video (build/loop_test/clip.mp4: a lead-in, then the same move three times). */
class GifLoopRealRun {
    @Test fun realClip() {
        val clip = File("build/loop_test/clip.mp4")
        assumeTrue(clip.isFile)
        val f = kotlinx.coroutines.runBlocking { ClipRecorder.frames(listOf("-i", clip.absolutePath), 0.5, 5.5, 960, 540, 30.0, 480, "looptest") }
        try {
            val t0 = System.nanoTime()
            val lp = Loop.find(f)!!
            println("[loopreal] ${f.count} frames ${f.width}x${f.height}: $lp, found in ${(System.nanoTime() - t0) / 1_000_000} ms")
            val w = f.width; val h = f.height
            val row = BufferedImage(w * 4, h, BufferedImage.TYPE_INT_RGB)
            listOf(lp.end - 1, lp.start, lp.end, lp.start + 1).forEachIndexed { k, i -> row.setRGB(k * w, 0, w, h, f.frame(i), 0, w) }
            File("build/loop_test").mkdirs(); ImageIO.write(row, "png", File("build/loop_test/seam.png"))
            var worst = 0; var sum = 0L
            val a = f.frame(lp.start); val b = f.frame(lp.end)
            for (i in a.indices) { val d = kotlin.math.abs((a[i] shr 8 and 0xFF) - (b[i] shr 8 and 0xFF)); sum += d; if (d > worst) worst = d }
            println("[loopreal] start vs end frame: mean ${"%.2f".format(sum.toDouble() / a.size)}, worst $worst of 255")
            assertTrue("matched", lp.matched)
            val r = GifMaker(f, GifOptions(1f, false, GifSize.SMALL, 0, loop = true)).make()
            println("[loopreal] gif ${r.frames} frames, ${r.durationMs} ms, ${r.size / 1000} KB")
            r.file.copyTo(File("build/loop_test/loop.gif"), true); r.file.delete()
        } finally { f.close() }
    }

    /** Perfect loop + smooth on frames that come back only roughly: the jump at the wrap, plain against smooth. */
    @Test fun smoothJoin() {
        // the same 1.5 s twice, the second time a little bigger and off to the side: frames that come back, not exactly
        val clip = File("build/loop_test/near.mp4")
        assumeTrue(clip.isFile)
        val f = kotlinx.coroutines.runBlocking { ClipRecorder.frames(listOf("-i", clip.absolutePath), 0.0, 3.0, 960, 540, 30.0, 480, "loopsmooth") }
        try {
            val lp = Loop.find(f)!!
            val plain = com.yoruc.mangacracker.gif.LoopFrames(f, lp)
            val smooth = com.yoruc.mangacracker.gif.LoopFrames(f, lp, smooth = true)
            val len = lp.end - lp.start
            fun d(a: IntArray, b: IntArray): Double { var s = 0L; for (i in a.indices) s += kotlin.math.abs((a[i] shr 8 and 0xFF) - (b[i] shr 8 and 0xFF)); return s.toDouble() / a.size }
            val steps = (1 until len).map { d(plain.frame(it - 1), plain.frame(it)) }.sorted()
            println("[loopsmooth] ${f.count} frames: $lp, joined over ${smooth.joined} frames; a normal step ${"%.2f".format(steps[steps.size / 2])}, biggest ${"%.2f".format(steps.last())}")
            println("[loopsmooth] wrap jump plain ${"%.2f".format(d(plain.frame(len - 1), plain.frame(0)))}, smooth ${"%.2f".format(d(smooth.frame(len - 1), smooth.frame(0)))}")
            println("[loopsmooth] smooth steps after the wrap: " + (1..smooth.joined + 1).joinToString { "%.2f".format(d(smooth.frame(it - 1), smooth.frame(it))) })
            val w = f.width; val h = f.height
            val pic = BufferedImage(w * 5, h * 2, BufferedImage.TYPE_INT_RGB)
            listOf(len - 1, 0, 1, 2, 3).forEachIndexed { k, i -> pic.setRGB(k * w, 0, w, h, plain.frame(i), 0, w); pic.setRGB(k * w, h, w, h, smooth.frame(i), 0, w) }
            ImageIO.write(pic, "png", File("build/loop_test/join.png"))
            assertTrue("joined", smooth.joined > 0)
            for ((name, on) in listOf("plain" to false, "smooth" to true)) {
                val r = GifMaker(f, GifOptions(1f, false, GifSize.SMALL, 0, loop = true, smoothLoop = on)).make()
                println("[loopsmooth] $name gif ${r.frames} frames, ${r.durationMs} ms, ${r.size / 1000} KB")
                r.file.copyTo(File("build/loop_test/dance_$name.gif"), true); r.file.delete()
            }
        } finally { f.close() }
    }
}
