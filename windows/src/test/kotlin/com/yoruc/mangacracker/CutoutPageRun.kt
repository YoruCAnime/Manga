package com.yoruc.mangacracker

import com.yoruc.mangacracker.cutout.Cutter
import com.yoruc.mangacracker.cutout.OrtNets
import com.yoruc.mangacracker.cutout.Refine
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * One page through the cutout, every step saved as a picture (debugging a user's page):
 * -Pcrop.page=DIR (DIR/page.rgb raw RGB) -Pcrop.size=W,H -Pcrop.taps=x,y;x,y -PcutoutData=... (app_models)
 * Writes DIR/tap<k>_start.png (figure before text / snap), _erase.png (red = taken out as text, boxes drawn),
 * _final.png (the cutout over a checker board).
 */
class CutoutPageRun {
    @Test fun run() {
        val dir = System.getProperty("crop.page").orEmpty()
        assumeTrue("needs -Pcrop.page", dir.isNotEmpty())
        val (pw, ph) = System.getProperty("crop.size")!!.split(",").map { it.trim().toInt() }
        val raw = File(dir, "page.rgb").readBytes()
        val px = IntArray(pw * ph) { k -> (0xFF shl 24) or ((raw[3 * k].toInt() and 255) shl 16) or ((raw[3 * k + 1].toInt() and 255) shl 8) or (raw[3 * k + 2].toInt() and 255) }
        OrtNets(File(System.getProperty("cutoutData"), "app_models"), threads = 1).use { nets ->
            System.getProperty("crop.taps")!!.split(";").forEachIndexed { t, tap ->
                val (x, y) = tap.split(",").map { it.trim().toInt() }
                val job = Cutter(nets).start(px, pw, ph, x, y)
                val w = job.w; val h = job.h
                fun save(name: String, f: (Int) -> Int) {
                    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                    for (i in 0 until w * h) img.setRGB(i % w, i / w, f(i))
                    ImageIO.write(img, "png", File(dir, "tap${t}_$name.png"))
                }
                val g = job.debugGrey()
                fun over(i: Int, a: Float): Int {
                    val bg = if (((i % w) / 16 + (i / w) / 16) % 2 == 0) 120 else 170
                    val v = (g[i] * a + bg * (1 - a)).toInt(); return (v shl 16) or (v shl 8) or v
                }
                val seg = job.debugSeg()
                save("seg") { val v = (seg[it].coerceIn(0f, 1f) * 255).toInt(); (v shl 16) or (v shl 8) or v }
                val st = job.debugStart()
                val sm = job.debugSam()
                save("sam") { i -> if (sm[i]) (g[i] shl 16) or (g[i] shl 8) or g[i] else 0x203050 }
                save("start") { over(it, st[it].coerceIn(0f, 1f)) }
                val boxes = job.debugBoxes()
                println("[page] tap $t ($x,$y) box ${job.box} crop ${w}x$h boxes: " + boxes.joinToString { "k${it.kind} %.2f [%.0f %.0f %.0f %.0f]".format(it.score, it.x0, it.y0, it.x1, it.y1) })
                val erase = Refine.textMask(g, w, h, boxes, BooleanArray(w * h) { st[it] > 0.5f })
                save("erase") { i ->
                    val x0 = i % w; val y0 = i / w
                    val edge = boxes.any { b -> (x0 == b.x0.toInt() || x0 == b.x1.toInt()) && y0 >= b.y0 && y0 <= b.y1 || (y0 == b.y0.toInt() || y0 == b.y1.toInt()) && x0 >= b.x0 && x0 <= b.x1 }
                    if (edge) 0x00FF00 else if (erase[i]) (0xFF shl 16) or ((g[i] / 2) shl 8) or (g[i] / 2) else (g[i] shl 16) or (g[i] shl 8) or g[i]
                }
                val a = job.alpha()
                save("final") { over(it, a[it].coerceIn(0f, 1f)) }
                // -Pcrop.remove=x,y;... (page px): Remove taps, then Clean up (strong) applied, saved like the app's Save
                val rem = System.getProperty("crop.remove").orEmpty().split(";").filter { it.isNotBlank() }.map { r ->
                    val (rx, ry) = r.split(",").map { it.trim().toFloat() }
                    Cutter.Point(rx - job.box.x0, ry - job.box.y0, false)
                }
                val (free, pr) = job.debugAreas(); val (alab, asz) = pr
                save("areas") { i -> if (alab[i] == 0) (if (free[i]) 0x808080 else 0) else (alab[i] * 2654435761L).toInt() and 0xFFFFFF }
                val figN = st.count { it > 0.5f }
                rem.forEach { r -> val l = alab[(r.y.toInt()) * w + r.x.toInt()]; println("[page] remove at ${r.x},${r.y}: area $l size ${if (l > 0) asz[l] else 0} fig $figN start ${st[(r.y.toInt()) * w + r.x.toInt()]}") }
                var b = if (rem.isEmpty()) a else job.alpha(rem)
                // -Pcrop.around=auto or x,y;x,y;... (crop px): Draw around
                System.getProperty("crop.around")?.takeIf { it.isNotBlank() }?.let { ar ->
                    val loop = if (ar == "auto") job.autoLoop(b)!! else ar.split(";").flatMap { it.split(",").map { v -> v.trim().toFloat() } }.toFloatArray()
                    println("[page] around ${loop.toList()}")
                    b = job.around(b, loop)
                    save("around") { over(it, b[it].coerceIn(0f, 1f)) }
                }
                val sc = job.scanCleanup(b)
                println("[page] tap $t clean up: paper ${sc.paperN} px, ${sc.holeCount} holes")
                save("scan") { i -> if (sc.paper[i]) 0xFF3B6B else if (sc.holes[i]) 0x3EDC6A else over(i, b[i].coerceIn(0f, 1f)) }
                b = sc.apply(b)
                save("done") { over(it, b[it].coerceIn(0f, 1f)) }
                save("alpha") { val v = (b[it].coerceIn(0f, 1f) * 255).toInt(); (v shl 16) or (v shl 8) or v }
                job.render(b)?.let { (pix, ow, oh) ->
                    val img = BufferedImage(ow, oh, BufferedImage.TYPE_INT_ARGB)
                    img.setRGB(0, 0, ow, oh, pix, 0, ow)
                    ImageIO.write(img, "png", File(dir, "tap${t}_cutout.png"))
                }
            }
        }
    }
}
