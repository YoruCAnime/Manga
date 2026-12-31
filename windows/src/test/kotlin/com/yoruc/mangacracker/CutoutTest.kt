package com.yoruc.mangacracker

import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.cutout.Cutter
import com.yoruc.mangacracker.cutout.Mask
import com.yoruc.mangacracker.cutout.OrtNets
import com.yoruc.mangacracker.cutout.Refine
import com.yoruc.mangacracker.cutout.TextBox
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Character cutout (round 2: text / bubbles from the comic detector, the whole figure, line-art snap).
 *  - rules(): the new mask tools on made-up pictures (offline).
 *  - models(): the whole pipeline with the real models on the study pages (parity/ + app_models/ in -PcutoutData):
 *    writes kotlin2/<case>_cutout.png and <case>.a8 (alpha) to compare with the Python study.
 */
class CutoutTest {
    private fun log(s: String) = println("[cutout] $s")

    @Test fun rules() {
        val w = 60; val h = 60
        // a ring: fillHoles fills its inside, parts sees one part
        val ring = BooleanArray(w * h) { val x = it % w - 30; val y = it / w - 30; val r = x * x + y * y; r in 100..196 }
        val filled = Refine.fillHoles(ring, w, h)
        assertTrue(filled[30 * w + 30]); assertTrue(!filled[2 * w + 2])
        assertEquals(2, Refine.parts(ring, w, h).second.size)
        // open removes a 1 px line, keeps a block
        val m = BooleanArray(w * h) { val x = it % w; val y = it / w; (y == 5 && x < 50) || (x in 20..40 && y in 20..40) }
        val o = Refine.open(m, w, h, 1f)
        assertTrue(!o[5 * w + 10]); assertTrue(o[30 * w + 30])
        // a bubble box over a white blob with dark text: the blob and its outline go
        val g = IntArray(w * h) { 60 }
        for (y in 10..50) for (x in 10..50) { val dx = x - 30; val dy = y - 30; if (dx * dx + dy * dy <= 400) g[y * w + x] = 250 }
        for (y in 26..34) for (x in 20..40 step 3) g[y * w + x] = 20
        val e = Refine.textMask(g, w, h, listOf(TextBox(0, 0.9f, 9f, 9f, 51f, 51f)), null)
        assertTrue(e[30 * w + 30]); assertTrue(e[30 * w + 11]); assertTrue(!e[2 * w + 2])
        // rays: an erased disc inside a big figure lies on her; one at the figure's edge mostly not
        val fig = BooleanArray(w * h) { val x = it % w; val y = it / w; x in 5..55 && y in 5..55 }
        val hole = BooleanArray(w * h) { val dx = it % w - 30; val dy = it / w - 30; dx * dx + dy * dy <= 49 }
        for (i in fig.indices) if (hole[i]) fig[i] = false
        val on = Refine.onHer(fig, hole, w, h)
        assertTrue(on[30 * w + 30])
        val fig2 = BooleanArray(w * h) { val x = it % w; x < 30 }
        val hole2 = BooleanArray(w * h) { val dx = it % w - 33; val dy = it / w - 30; dx * dx + dy * dy <= 64 }
        for (i in fig2.indices) if (hole2[i]) fig2[i] = false
        val on2 = Refine.onHer(fig2, hole2, w, h)
        assertTrue(!on2[30 * w + 38])
    }

    @Test fun models() {
        val dir = System.getProperty("cutoutData").orEmpty()
        assumeTrue("needs -PcutoutData", dir.isNotEmpty() && File(dir, "parity/cases.json").exists())
        val out = File(dir, "kotlin2").apply { mkdirs() }
        val cases = Http.json.parseToJsonElement(File(dir, "parity/cases.json").readText()).jsonArray
        OrtNets(File(dir, "app_models"), threads = 1).use { nets ->
            val cutter = Cutter(nets)
            for (c in cases) {
                val o = c.jsonObject
                val i = o["case"]!!.jsonPrimitive.int
                val name = "case%02d".format(i)
                val pw = o["w"]!!.jsonPrimitive.int; val ph = o["h"]!!.jsonPrimitive.int
                val raw = File(dir, "parity/$name.rgb").readBytes()
                val px = IntArray(pw * ph) { k ->
                    (0xFF shl 24) or ((raw[3 * k].toInt() and 255) shl 16) or ((raw[3 * k + 1].toInt() and 255) shl 8) or (raw[3 * k + 2].toInt() and 255)
                }
                val t0 = System.currentTimeMillis()
                val job = cutter.start(px, pw, ph, o["x"]!!.jsonPrimitive.int, o["y"]!!.jsonPrimitive.int)
                val t1 = System.currentTimeMillis()
                val a = job.alpha()
                val t2 = System.currentTimeMillis()
                job.alpha()
                val t3 = System.currentTimeMillis()
                log("$name anime-seg ${t1 - t0} ms, first cut ${t2 - t1} ms, again (text + snap only) ${t3 - t2} ms")
                val ms = t2 - t0
                File(out, "$name.a8").writeBytes(ByteArray(a.size) { (a[it].coerceIn(0f, 1f) * 255).toInt().toByte() })
                File(out, "$name.box").writeText("${job.box.x0} ${job.box.y0} ${job.box.x1} ${job.box.y1}")
                log("$name ${job.w}x${job.h} ${ms} ms (1 thread, PC), cut ${a.count { it > 0.5f } * 100 / a.size} % of the crop")
                job.render(a)?.let { (pix, w, h) ->
                    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
                    for (k in pix.indices) {
                        val al = (pix[k] ushr 24) / 255f
                        val bg = if (((k % w) / 16 + (k / w) / 16) % 2 == 0) 200 else 240
                        fun ch(sh: Int) = ((((pix[k] shr sh) and 255) * al) + bg * (1 - al)).toInt()
                        img.setRGB(k % w, k / w, (ch(16) shl 16) or (ch(8) shl 8) or ch(0))
                    }
                    ImageIO.write(img, "png", File(out, "${name}_cutout.png"))
                }
                assertTrue("$name cut something", a.count { it > 0.5f } > 0.01 * a.size)
            }
            // a page far bigger than the work cap (case01 blown up 2x = 9.2 MP): shrunk, same cutout, fits the heap
            run {
                val o = cases[0].jsonObject
                val pw = o["w"]!!.jsonPrimitive.int; val ph = o["h"]!!.jsonPrimitive.int
                val raw = File(dir, "parity/case01.rgb").readBytes()
                val bw = pw * 2; val bh = ph * 2
                val px = IntArray(bw * bh) { k ->
                    val s = (k / bw / 2) * pw + (k % bw) / 2
                    (0xFF shl 24) or ((raw[3 * s].toInt() and 255) shl 16) or ((raw[3 * s + 1].toInt() and 255) shl 8) or (raw[3 * s + 2].toInt() and 255)
                }
                val job = cutter.start(px, bw, bh, o["x"]!!.jsonPrimitive.int * 2, o["y"]!!.jsonPrimitive.int * 2)
                val a = job.alpha()
                val cut = a.count { it > 0.5f } * 100 / a.size
                log("big page ${bw}x$bh -> worked at ${job.w}x${job.h}, cut $cut % of the crop")
                assertTrue("big page shrunk", job.w.toLong() * job.h <= 2_400_000L)
                assertTrue("big page cut like case01 (38 %)", cut in 33..43)
            }
        }
        Mask.diag(1, 1)
    }
}
