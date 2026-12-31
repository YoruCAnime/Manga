package com.yoruc.mangacracker

import android.content.Context
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.platform.ClipRecorder
import com.yoruc.mangacracker.platform.Rife
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * The app's RIFE (Rife.prepare / get) between two real frames of the GifHeapRun clip at 854 x 480: the real frames and
 * every step saved as PNGs (build/rifesteps) for _dev_tools gifslow\rife_steps_look.py. -Psources=rifesteps, MC_RIFE_CPU=1.
 */
class RifeStepsRun {
    @Test fun steps() = runBlocking {
        if (System.getProperty("sources") != "rifesteps") return@runBlocking
        val dir = File("build/rifesteps").apply { deleteRecursively(); mkdirs() }
        val ctx = Context(File(dir, "ctx").apply { mkdirs() })
        Http.init(ctx); Repo.init(ctx)
        val w = (System.getenv("RIFESTEPS_W") ?: "854").toInt()
        val f = ClipRecorder.frames(listOf("-i", File("build/gifheap/clip.mp4").absolutePath), 2.30, 2.90, 1920, 1080, 25.0, w, "rs", 30.0)
        try {
            val h = f.height
            val ia = (System.getenv("RIFESTEPS_A") ?: "0").toInt(); val ib = (System.getenv("RIFESTEPS_B") ?: "3").toInt()
            val a = f.frame(ia); val b = f.frame(ib)
            val rife = Rife.open() ?: error("no RIFE")
            try {
                check(rife.prepare(intArrayOf(0, 1), { if (it == 0) a else b }, f.width, h, 8, {}, { false })) { "RIFE failed" }
                fun save(px: IntArray, name: String) =
                    ImageIO.write(BufferedImage(f.width, h, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, f.width, h, px, 0, f.width) }, "png", File(dir, "$name.png"))
                save(a, "s0")
                for (s in 1 until 8) save(rife.get(0, s), "s$s")
                save(b, "s8")
            } finally { rife.close() }
            println("[rifesteps] ${f.width}x$h saved")
        } finally { f.close() }
    }
}
