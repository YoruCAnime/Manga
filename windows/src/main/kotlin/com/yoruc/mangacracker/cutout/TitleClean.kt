package com.yoruc.mangacracker.cutout

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The last pass over a cutout: nothing outside her may stay (Exos 2026-12-13, the Good Teachers 4 cover).
 *
 * 1. Title letters that both models count as part of her (they overlap her hand): inside a title box (detector
 *    kind 2) flat paint in the title's own colours goes when it joins the outside of her through other such paint.
 *    Shaded artwork (skin, collar, jacket stripes) is never flat enough, and nothing closed in by her goes.
 * 2. Grey / black pieces SAM kept that the character model calls background (chair leather, dark scenery).
 *    Her hair, skin and clothes carry colour; on a grey page only solid blobs go, never thin strands.
 * 3. Thin leftovers of letter outlines beside what (1) took, then bits cut off from her.
 * A badge painted ON her (ADULT ONLY 18+) stays: taking it would cut a hole in her.
 */
object TitleClean {
    private fun r(c: Int) = (c shr 16) and 255
    private fun g(c: Int) = (c shr 8) and 255
    private fun b(c: Int) = c and 255

    /** pixels to take out of [a] (alpha 0..1, w x h); [seg] = the character model's alpha; [keep] never taken */
    fun erase(rgb: IntArray, w: Int, h: Int, seg: FloatArray, boxes: List<TextBox>, a: FloatArray, keep: BooleanArray?): BooleanArray {
        val n = w * h
        val erase = BooleanArray(n)
        val titles = boxes.filter { it.kind == 2 }
        val inTitle = BooleanArray(n)
        for (bx in titles) {
            val x0 = max(0, bx.x0.toInt()); val y0 = max(0, bx.y0.toInt())
            val x1 = min(w, bx.x1.toInt()); val y1 = min(h, bx.y1.toInt())
            if (x1 - x0 < 8 || y1 - y0 < 8) continue
            for (y in y0 until y1) for (x in x0 until x1) inTitle[y * w + x] = true
            titleBox(rgb, w, x0, y0, x1, y1, a, erase)
        }
        greyScraps(rgb, w, h, seg, a, erase)
        if (titles.isNotEmpty() && erase.any { it }) thinLeft(w, h, a, erase, inTitle)
        strays(w, h, a, erase)
        if (keep != null) for (i in 0 until n) if (keep[i]) erase[i] = false
        return erase
    }

    /** colour step to the right / below over 40 (sum of |dR|+|dG|+|dB|) */
    private fun edgeAt(rgb: IntArray, w: Int, h: Int, x: Int, y: Int): Boolean {
        val c = rgb[y * w + x]
        fun d(o: Int) = kotlin.math.abs(r(c) - r(o)) + kotlin.math.abs(g(c) - g(o)) + kotlin.math.abs(b(c) - b(o))
        val dx = if (x < w - 1) d(rgb[y * w + x + 1]) else 0
        val dy = if (y < h - 1) d(rgb[(y + 1) * w + x]) else 0
        return max(dx, dy) > 40
    }

    private fun key(rr: Float, gg: Float, bb: Float): Int {
        fun q(v: Float) = (v.coerceIn(0f, 255f) / 22f).toInt().coerceAtMost(11)
        return q(rr) * 144 + q(gg) * 12 + q(bb)
    }

    private fun titleBox(rgb: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int, a: FloatArray, erase: BooleanArray) {
        val h = a.size / w
        val bw = x1 - x0; val bh = y1 - y0; val m = bw * bh
        fun gi(i: Int) = (i / bw + y0) * w + i % bw + x0
        val fig = BooleanArray(m) { a[gi(it)] > 0.5f }
        if (fig.none { it }) return
        val edge = BooleanArray(m) { edgeAt(rgb, w, h, it % bw + x0, it / bw + y0) }
        // the title's own paint: colours of the flat parts of the box that are not her
        val hist = IntArray(12 * 12 * 12); var bgN = 0
        for (i in 0 until m) if (!fig[i] && !edge[i]) { val c = rgb[gi(i)]; hist[key(r(c).toFloat(), g(c).toFloat(), b(c).toFloat())]++; bgN++ }
        if (bgN == 0) return    // the whole box lies on her (a badge): stays
        val palMin = max(30f, 0.003f * bgN)
        val (lab, sizes) = Refine.parts(BooleanArray(m) { fig[it] && !edge[it] }, bw, bh, eight = false)
        val k = sizes.size
        val sr = DoubleArray(k); val sg = DoubleArray(k); val sb = DoubleArray(k)
        val qr = DoubleArray(k); val qg = DoubleArray(k); val qb = DoubleArray(k)
        val border = BooleanArray(k)
        for (i in 0 until m) {
            val l = lab[i]; if (l == 0) continue
            val c = rgb[gi(i)]; val rr = r(c).toDouble(); val gg = g(c).toDouble(); val bb = b(c).toDouble()
            sr[l] += rr; sg[l] += gg; sb[l] += bb; qr[l] += rr * rr; qg[l] += gg * gg; qb[l] += bb * bb
            // the same paint going on past the box (her hair / arm running out of it); a tight box round the
            // letters is fine: just outside it is other paint
            val x = i % bw; val y = i / bw
            if (x < 2 || y < 2 || x >= bw - 2 || y >= bh - 2) {
                val ox = when { x < 2 -> x0 - 3; x >= bw - 2 -> x1 + 2; else -> x + x0 }
                val oy = when { y < 2 -> y0 - 3; y >= bh - 2 -> y1 + 2; else -> y + y0 }
                if (ox !in 0 until w || oy !in 0 until h) continue
                val o = rgb[oy * w + ox]
                if (a[oy * w + ox] > 0.5f && kotlin.math.abs(r(c) - r(o)) + kotlin.math.abs(g(c) - g(o)) + kotlin.math.abs(b(c) - b(o)) <= 40) border[l] = true
            }
        }
        val flat = BooleanArray(k)
        for (l in 1 until k) {
            val s = sizes[l].toDouble()
            if (s < 25 || s > 0.15 * m || border[l]) continue
            val mr = sr[l] / s; val mg = sg[l] / s; val mb = sb[l] / s
            val sd = sqrt(maxOf(qr[l] / s - mr * mr, qg[l] / s - mg * mg, qb[l] / s - mb * mb).coerceAtLeast(0.0))
            if (sd < 7 && hist[key(mr.toFloat(), mg.toFloat(), mb.toFloat())] >= palMin) flat[l] = true
        }
        val e0 = BooleanArray(m) { flat[lab[it]] }
        if (e0.none { it }) return
        // only paint that joins the outside of her, through other such paint (10 px gaps: letter outlines)
        val take = BooleanArray(k)
        val nearOut = Refine.dilate(BooleanArray(m) { !fig[it] }, bw, bh, 3f)
        for (i in 0 until m) if (e0[i] && nearOut[i]) take[lab[i]] = true
        while (true) {
            val near = Refine.dilate(BooleanArray(m) { e0[it] && take[lab[it]] }, bw, bh, 10f)
            var grew = false
            for (i in 0 until m) if (e0[i] && near[i] && !take[lab[i]]) { take[lab[i]] = true; grew = true }
            if (!grew) break
        }
        val e = BooleanArray(m) { e0[it] && take[lab[it]] }
        if (e.none { it }) return
        // the letters' outlines next to what goes
        val grown = Refine.dilate(e, bw, bh, 5f)
        for (i in 0 until m) if (grown[i] && edge[i] && fig[i]) e[i] = true
        // small pieces closed in by what goes and the outside (outline rings, anti-aliasing)
        val rest = BooleanArray(m) { fig[it] && !e[it] }
        val (rl, rs) = Refine.parts(rest, bw, bh, eight = false)
        val bAll = IntArray(rs.size); val bGone = IntArray(rs.size)
        for (i in 0 until m) {
            if (rest[i]) continue
            val x = i % bw; val y = i / bw
            val gone = e[i] || !fig[i]
            var seen = 0
            for ((dx, dy) in arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                val xx = x + dx; val yy = y + dy
                if (xx !in 0 until bw || yy !in 0 until bh) continue
                val l = rl[yy * bw + xx]
                if (l != 0 && l != seen) { bAll[l]++; if (gone) bGone[l]++; seen = l }
            }
        }
        for (i in 0 until m) { val l = rl[i]; if (l != 0 && rs[l] < 1500 && bGone[l] >= 0.7f * max(1, bAll[l])) e[i] = true }
        for (i in 0 until m) if (e[i]) erase[gi(i)] = true
    }

    private fun greyScraps(rgb: IntArray, w: Int, h: Int, seg: FloatArray, a: FloatArray, erase: BooleanArray) {
        val n = w * h
        var satSum = 0L
        val low = BooleanArray(n)
        for (i in 0 until n) {
            val c = rgb[i]; val rr = r(c); val gg = g(c); val bb = b(c)
            satSum += maxOf(rr, gg, bb) - minOf(rr, gg, bb)
            low[i] = a[i] > 0.1f && !erase[i] && seg[i] < 0.62f && (rr + gg + bb) < 420
        }
        val greyPage = satSum.toDouble() / n < 5
        val (lab, sizes) = Refine.parts(low, w, h, eight = false)
        if (sizes.size <= 1) return
        val sat = DoubleArray(sizes.size)
        val thick = FloatArray(sizes.size)
        val inner = if (greyPage) Mask.distanceTo(BooleanArray(n) { !low[it] }, w, h) else null
        for (i in 0 until n) {
            val l = lab[i]; if (l == 0) continue
            val c = rgb[i]; sat[l] += (maxOf(r(c), g(c), b(c)) - minOf(r(c), g(c), b(c))).toDouble()
            if (inner != null) thick[l] = max(thick[l], inner[i])
        }
        val minSize = 0.0004f * n
        val drop = BooleanArray(sizes.size) { l ->
            l > 0 && sizes[l] >= minSize && (if (greyPage) thick[l] >= 8f else sat[l] / sizes[l] < 10)
        }
        for (i in 0 until n) if (drop[lab[i]]) erase[i] = true
    }

    private fun thinLeft(w: Int, h: Int, a: FloatArray, erase: BooleanArray, inTitle: BooleanArray) {
        val n = w * h
        val soft = BooleanArray(n) { a[it] > 0.1f && !erase[it] }
        val opened = Refine.open(soft, w, h, 2f)
        val near = Refine.dilate(BooleanArray(n) { erase[it] && inTitle[it] }, w, h, 10f)
        for (i in 0 until n) if (soft[i] && !opened[i] && inTitle[i] && near[i]) erase[i] = true
    }

    private fun strays(w: Int, h: Int, a: FloatArray, erase: BooleanArray) {
        val n = w * h
        val kept = BooleanArray(n) { a[it] > 0.1f && !erase[it] }
        val (lab, sizes) = Refine.parts(kept, w, h, eight = false)
        if (sizes.size <= 2) return
        val big = sizes.max()
        for (i in 0 until n) { val l = lab[i]; if (l != 0 && sizes[l] < 0.02f * big) erase[i] = true }
    }
}
