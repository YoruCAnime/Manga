package com.yoruc.mangacracker

import android.content.Context
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.cutout.Cutter
import com.yoruc.mangacracker.cutout.OrtNets
import com.yoruc.mangacracker.cutout.PageJoin
import com.yoruc.mangacracker.platform.Pixels
import com.yoruc.mangacracker.sources.Sources
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Live: a character cut by a page's end, cut out from that page alone and with the next page put back on.
 * -Psources=cutjoin -PcutoutData=DIR (app_models in it); env JOIN_SOURCE (a source id), JOIN_PAGES (how many pages of
 * the first chapter, default 14), JOIN_OUT (pictures: seam<k>_alone.png / _joined.png, the cutout over a checker board).
 */
class CutoutJoinRun {
    @Test fun run() = runBlocking {
        if (System.getProperty("sources") != "cutjoin") return@runBlocking
        val ctx = Context(File("build/livevid").apply { mkdirs() })
        Http.init(ctx); Repo.init(ctx)
        val out = File(System.getenv("JOIN_OUT") ?: "build/cutjoin").apply { mkdirs() }
        val s = Sources.all.first { it.id == (System.getenv("JOIN_SOURCE") ?: "manhwa18cc") }
        val ref = s.popular(1).items.drop((System.getenv("JOIN_TITLE") ?: "0").toInt()).first()
        val ch = s.chapters(ref).last()
        val pages = s.pages(ref, ch).take((System.getenv("JOIN_PAGES") ?: "14").toInt())
        println("[join] ${s.id}: ${ref.title.take(40)} / ${ch.name}: ${pages.size} pages")
        val pics = pages.map { p -> delay(400); Pixels.decode(Http.bytes(p.url.ifEmpty { s.imageUrl(p) })) }
        fun save(name: String, px: IntArray, w: Int, h: Int) {
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            for (i in 0 until w * h) {
                val a = (px[i] ushr 24) / 255f
                val bg = if (((i % w) / 16 + (i / w) / 16) % 2 == 0) 120 else 170
                fun c(sh: Int) = (((px[i] shr sh) and 255) * a + bg * (1 - a)).toInt()
                img.setRGB(i % w, i / w, (c(16) shl 16) or (c(8) shl 8) or c(0))
            }
            ImageIO.write(img, "png", File(out, "$name.png"))
        }
        OrtNets(File(System.getProperty("cutoutData"), "app_models"), threads = 1).use { nets ->
            var done = 0
            for (i in 0 until pics.size - 1) {
                val (px, w, h) = pics[i]; val (nx, nw, nh) = pics[i + 1]
                val open = PageJoin.artAt(px, w, h, h - 2)
                println("[join] page ${i + 1} ${w}x$h, drawing over its end: $open")
                if (!open || nw != w || done >= 4) continue
                // the press: on the figure, 40 rows above the page's end (where the figure finder is surest on that row)
                val ys = h - 40
                val probe = Cutter(nets).start(px, w, h, w / 2, ys)
                val seg = probe.debugSeg()
                val row = (ys - probe.box.y0).coerceIn(0, probe.h - 1)
                val bx = (0 until probe.w).maxByOrNull { seg[row * probe.w + it] } ?: continue
                if (seg[row * probe.w + bx] < 0.6f) { println("[join]   no figure at the end of page ${i + 1}"); continue }
                // the figure the page's end cuts through, pressed where a reader would: a third down her (head / chest)
                val pa = probe.alpha()
                val on = (0 until probe.h).filter { r -> (0 until probe.w).count { pa[r * probe.w + it] > 0.5f } > 8 }
                if (on.isEmpty() || probe.box.y1 < h - 2 || on.last() < probe.h - 4) { println("[join]   the figure at the end of page ${i + 1} is not cut by it"); continue }
                val pr = on[on.size / 3]
                val xs = (0 until probe.w).filter { pa[pr * probe.w + it] > 0.5f }
                val x = probe.box.x0 + xs[xs.size / 2]
                val y = probe.box.y0 + pr
                val alone = Cutter(nets).start(px, w, h, x, y)
                alone.render(alone.alpha())?.let { (c, cw, chh) -> save("seam${i + 1}_alone", c, cw, chh); println("[join]   pressed $x,$y; alone ${cw}x$chh") }
                // the rows the app loads round the press (CutoutScreen.loadAround)
                val band = 3 * w
                val y0 = if (h > 2 * band) (y - band).coerceIn(0, h - 2 * band) else 0
                val y1 = if (h > 2 * band) y0 + 2 * band else h
                val j = PageJoin.join(PageJoin.Slice(px.copyOfRange(y0 * w, y1 * w), w, y1 - y0, y0 == 0 && y1 == h), x, y - y0, y0 == 0, y1 == h, 3 * w, 9 * w) { dir, away, rows ->
                    pics.getOrNull(i + dir * away)?.let { (p, pw, ph) ->
                        val r = rows.coerceIn(1, ph)
                        PageJoin.Slice(if (dir < 0) p.copyOfRange((ph - r) * pw, ph * pw) else p.copyOfRange(0, r * pw), pw, r, r == ph)
                    }
                }
                println("[join]   joined: ${j.above} rows above, ${j.below} below -> ${j.w}x${j.h}")
                val both = Cutter(nets).start(j.px, j.w, j.h, j.x, j.y)
                both.render(both.alpha())?.let { (c, cw, chh) -> save("seam${i + 1}_joined", c, cw, chh); println("[join]   joined ${cw}x$chh") }
                done++
            }
        }
    }
}
