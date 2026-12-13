package com.yoruc.mangacracker.cutout

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The cutout's second pass (study round 2, CLAUDE.md "cutout 2"): speech bubbles and text from the comic detector,
 * the line-art snap, and which bubble pixels lie ON the character (those stay: Exos would rather keep a bubble over
 * her than have it filled in). Plain arrays, no Android, so the rules can be tested on the PC.
 */
object Refine {
    // ---------- small mask tools ----------
    fun dilate(m: BooleanArray, w: Int, h: Int, r: Float): BooleanArray {
        val d = Mask.distanceTo(m, w, h)
        return BooleanArray(m.size) { d[it] <= r }
    }

    fun erode(m: BooleanArray, w: Int, h: Int, r: Float): BooleanArray {
        val d = Mask.distanceTo(BooleanArray(m.size) { !m[it] }, w, h)
        return BooleanArray(m.size) { d[it] > r }
    }

    fun open(m: BooleanArray, w: Int, h: Int, r: Float) = dilate(erode(m, w, h, r), w, h, r)
    fun close(m: BooleanArray, w: Int, h: Int, r: Float) = erode(dilate(m, w, h, r), w, h, r)

    /** connected parts of [m]: label per pixel (0 = none) and pixel count per label */
    fun parts(m: BooleanArray, w: Int, h: Int, eight: Boolean = true): Pair<IntArray, IntArray> {
        val lab = IntArray(w * h)
        val sizes = ArrayList<Int>().apply { add(0) }
        var stack = IntArray(4096)
        var next = 1
        for (s in 0 until w * h) {
            if (!m[s] || lab[s] != 0) continue
            var sp = 0; stack[sp++] = s; lab[s] = next
            var n = 0
            while (sp > 0) {
                val p = stack[--sp]; n++
                val px = p % w; val py = p / w
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    if (!eight && dx != 0 && dy != 0) continue
                    val qx = px + dx; val qy = py + dy
                    if (qx < 0 || qy < 0 || qx >= w || qy >= h) continue
                    val q = qy * w + qx
                    if (m[q] && lab[q] == 0) {
                        lab[q] = next
                        if (sp == stack.size) stack = stack.copyOf(stack.size * 2)
                        stack[sp++] = q
                    }
                }
            }
            sizes += n; next++
        }
        return lab to sizes.toIntArray()
    }

    /** [m] with every hole the outside can't reach filled */
    fun fillHoles(m: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(m.size)
        val stack = IntArray(m.size); var sp = 0
        fun push(k: Int) { if (!m[k] && !out[k]) { out[k] = true; stack[sp++] = k } }
        for (x in 0 until w) { push(x); push((h - 1) * w + x) }
        for (y in 0 until h) { push(y * w); push(y * w + w - 1) }
        while (sp > 0) {
            val k = stack[--sp]; val x = k % w; val y = k / w
            if (x > 0) push(k - 1); if (x < w - 1) push(k + 1); if (y > 0) push(k - w); if (y < h - 1) push(k + w)
        }
        return BooleanArray(m.size) { !out[it] }
    }

    /**
     * mean of a w x h int map over a (2r+1) square, edges clamped: sums of rows then of columns (the same numbers as
     * an integral image, which as a LongArray was 17 MB for a big panel)
     */
    fun boxBlur(g: IntArray, w: Int, h: Int, r: Int): IntArray {
        val rows = IntArray(w * h)
        for (y in 0 until h) {
            val o = y * w
            var s = 0
            for (x in 0 until min(w, r + 1)) s += g[o + x]
            for (x in 0 until w) {
                rows[o + x] = s
                if (x + r + 1 < w) s += g[o + x + r + 1]
                if (x - r >= 0) s -= g[o + x - r]
            }
        }
        val out = IntArray(w * h)
        for (x in 0 until w) {
            val cnt = min(w, x + r + 1) - max(0, x - r)
            var s = 0
            for (y in 0 until min(h, r + 1)) s += rows[y * w + x]
            for (y in 0 until h) {
                out[y * w + x] = s / (cnt * (min(h, y + r + 1) - max(0, y - r)))
                if (y + r + 1 < h) s += rows[(y + r + 1) * w + x]
                if (y - r >= 0) s -= rows[(y - r) * w + x]
            }
        }
        return out
    }

    // ---------- 1. text and bubbles ----------
    /**
     * Pixels to take out for the detector's boxes: a bubble = its light blob inside the box (holes filled) or else
     * the ellipse the box holds, with a 4 px rim for the outline; text in a bubble = its box; free text = its box when
     * the box is mostly off the figure, else only its strokes (so a sound effect over her doesn't cut a square out).
     */
    fun textMask(g: IntArray, w: Int, h: Int, boxes: List<TextBox>, fig: BooleanArray?): BooleanArray {
        val erase = BooleanArray(w * h)
        for (b in boxes) {
            val x0 = max(0, b.x0.toInt() - 2); val y0 = max(0, b.y0.toInt() - 2)
            val x1 = min(w, b.x1.toInt() + 3); val y1 = min(h, b.y1.toInt() + 3)
            if (x1 - x0 < 4 || y1 - y0 < 4) continue
            val bw = x1 - x0; val bh = y1 - y0
            when (b.kind) {
                0 -> {
                    val ell = ellipse(bw, bh)
                    val ellN = ell.count { it }
                    val light = BooleanArray(bw * bh) { g[(it / bw + y0) * w + it % bw + x0] >= 185 }
                    val (lab, sizes) = parts(light, bw, bh, eight = false)
                    val inside = IntArray(sizes.size)
                    for (i in lab.indices) if (lab[i] != 0 && ell[i]) inside[lab[i]]++
                    val take = BooleanArray(sizes.size) { l -> l > 0 && (inside[l] >= 0.25f * ellN || (inside[l] >= 0.08f * ellN && inside[l] >= 0.8f * sizes[l])) }
                    var m = BooleanArray(bw * bh) { take[lab[it]] }
                    if (m.count { it } < 0.3f * ellN) m = ell
                    else {
                        val near = dilate(ell, bw, bh, 4f)
                        val f = fillHoles(m, bw, bh)
                        m = BooleanArray(bw * bh) { f[it] && near[it] }
                    }
                    // the outline: 4 px round the blob (also past the box)
                    val pad = 5
                    val ew = bw + 2 * pad; val eh = bh + 2 * pad
                    val big = BooleanArray(ew * eh)
                    for (y in 0 until bh) for (x in 0 until bw) if (m[y * bw + x]) big[(y + pad) * ew + x + pad] = true
                    val grown = dilate(big, ew, eh, 4f)
                    for (y in 0 until eh) for (x in 0 until ew) {
                        val gx = x + x0 - pad; val gy = y + y0 - pad
                        if (grown[y * ew + x] && gx in 0 until w && gy in 0 until h) erase[gy * w + gx] = true
                    }
                }
                1 -> for (y in y0 until y1) for (x in x0 until x1) erase[y * w + x] = true
                else -> {
                    var on = 0
                    if (fig != null) for (y in y0 until y1) for (x in x0 until x1) if (fig[y * w + x]) on++
                    if (fig != null && on > 0.35f * bw * bh) {
                        val sub = IntArray(bw * bh) { g[(it / bw + y0) * w + it % bw + x0] }
                        val med = boxBlur(sub, bw, bh, 10)
                        val st = BooleanArray(bw * bh) { kotlin.math.abs(sub[it] - med[it]) > 45 }
                        val grown = dilate(st, bw, bh, 2f)
                        // never into her: a title over a character keeps its letters ON her (her hair / glasses /
                        // stripes look like strokes too and were cut out, Exos 2026-12-13)
                        for (i in grown.indices) { val gi = (i / bw + y0) * w + i % bw + x0; if (grown[i] && !fig[gi]) erase[gi] = true }
                    } else for (y in y0 until y1) for (x in x0 until x1) erase[y * w + x] = true
                }
            }
        }
        return erase
    }

    private fun ellipse(bw: Int, bh: Int): BooleanArray {
        val cx = bw / 2f; val cy = bh / 2f
        val rx = max(1f, bw / 2f - 1); val ry = max(1f, bh / 2f - 1)
        return BooleanArray(bw * bh) { val dx = (it % bw + 0.5f - cx) / rx; val dy = (it / bw + 0.5f - cy) / ry; dx * dx + dy * dy <= 1f }
    }

    // ---------- 3. line-art snap ----------
    /**
     * The panel split into areas enclosed by ink: an area nearly all hers already (>= 80 %, SAM agreeing) is added
     * whole, one nearly all outside (<= 20 %) dropped; the outline ink next to her areas comes along. An area that
     * leaks into the background through a gap in the lines has far lower cover and stays as it was.
     */
    fun snap(g: IntArray, w: Int, h: Int, a: FloatArray, erase: BooleanArray, sam: BooleanArray): FloatArray {
        // in steps (own functions), so each step's full-size scratch arrays are freed before the next (PC heap)
        val ink = inkOf(g, w, h)
        val out = a.copyOf()
        snapRegions(ink, w, h, a, erase, sam, out)
        snapInk(ink, w, h, a, erase, out)
        return out
    }

    /** line art: dark, or clearly darker than its surroundings; grown by 1 px */
    fun inkOf(g: IntArray, w: Int, h: Int): BooleanArray {
        val bg = boxBlur(boxBlur(g, w, h, 5), w, h, 5)
        return dilate(BooleanArray(w * h) { g[it] < 90 || bg[it] - g[it] > 45 }, w, h, 1f)
    }

    /** areas the ink encloses: nearly all hers -> added whole, nearly all outside -> dropped; into [out] */
    private fun snapRegions(ink: BooleanArray, w: Int, h: Int, a: FloatArray, erase: BooleanArray, sam: BooleanArray, out: FloatArray) {
        val n = w * h
        val (lab, sizes) = parts(BooleanArray(n) { !ink[it] && !erase[it] }, w, h, eight = false)
        var figArea = 0
        for (i in 0 until n) if (a[i] > 0.5f) figArea++
        figArea = max(1, figArea)
        val cov = IntArray(sizes.size); val scov = IntArray(sizes.size)
        for (i in 0 until n) { val l = lab[i]; if (l != 0) { if (a[i] > 0.5f) cov[l]++; if (sam[i]) scov[l]++ } }
        val minR = max(30, (0.0004f * n).toInt())
        val add = BooleanArray(sizes.size) { l -> l > 0 && sizes[l] >= minR && cov[l] >= 0.8f * sizes[l] && scov[l] >= 0.5f * sizes[l] && sizes[l] <= 0.3f * figArea }
        // a region leaking into the background through a gap in her outline holds a big piece of her: never dropped
        val drop = BooleanArray(sizes.size) { l -> l > 0 && sizes[l] >= minR && cov[l] <= 0.2f * sizes[l] && scov[l] < 0.3f * sizes[l] && cov[l] <= 0.01f * figArea }
        for (i in 0 until n) if (!ink[i]) { if (add[lab[i]]) out[i] = 1f else if (drop[lab[i]]) out[i] = 0f }
    }

    /** the outline ink next to her kept areas comes along; ink away from her goes unless she had it */
    private fun snapInk(ink: BooleanArray, w: Int, h: Int, a: FloatArray, erase: BooleanArray, out: FloatArray) {
        val d = Mask.distanceTo(BooleanArray(w * h) { out[it] > 0.5f && !ink[it] }, w, h)
        for (i in 0 until w * h) if (ink[i]) {
            if (d[i] <= 4f && !erase[i]) out[i] = max(out[i], 1f)
            else if (d[i] > 4f && a[i] < 0.5f) out[i] = 0f
        }
    }

    // ---------- clean-up: holes and white paper rim ----------
    /**
     * What a clean-up would change in [a] (alpha over the crop): [paper] = paper-white background still kept (a pocket
     * between her hair and her, the white rim at her edge), [holes] = holes inside her that are drawing, not paper.
     * Paper = g >= [white]; it is reached from the plain background through paper passages wider than [gap] px, so
     * white skin or a shirt behind a closed outline is safe. [protect] = never touched (a bubble kept on her).
     */
    class Cleanup(val paper: BooleanArray, val holes: BooleanArray, val holeCount: Int, val keptN: Int) {
        val paperN = paper.count { it }; val holeN = holes.count { it }
        val empty get() = paperN == 0 && holeN == 0
        fun apply(a: FloatArray): FloatArray {
            val out = a.copyOf()
            for (i in out.indices) if (paper[i]) out[i] = 0f else if (holes[i]) out[i] = 1f
            return out
        }
    }

    fun scanCleanup(g: IntArray, w: Int, h: Int, a: FloatArray, protect: BooleanArray?, strong: Boolean, guard: BooleanArray? = null): Cleanup {
        val n = w * h
        val white = if (strong) 215 else 232
        val gap = if (strong) 1f else 2f
        val paper = BooleanArray(n) { g[it] >= white }
        // [guard] = deep inside her by SAM: the flood never goes there (white skin behind a gap in her lines)
        val pass = erode(paper, w, h, gap).also { p -> if (guard != null) for (i in p.indices) if (guard[i]) p[i] = false }
        // flood from the background (not kept) through wide paper passages
        val flood = BooleanArray(n)
        var stack = IntArray(4096); var sp = 0
        for (i in 0 until n) if (pass[i] && a[i] < 0.5f && !flood[i]) {
            flood[i] = true; stack[sp++] = i
            while (sp > 0) {
                val k = stack[--sp]; val x = k % w; val y = k / w
                for (q in intArrayOf(if (x > 0) k - 1 else -1, if (x < w - 1) k + 1 else -1, if (y > 0) k - w else -1, if (y < h - 1) k + w else -1)) {
                    if (q < 0 || flood[q] || !pass[q]) continue
                    flood[q] = true
                    if (sp == stack.size) stack = stack.copyOf(sp * 2)
                    stack[sp++] = q
                }
            }
        }
        // back out to the paper next to the lines (the rim the erosion skipped)
        val near = dilate(flood, w, h, gap + 2f)
        // white amid dense line work (a bead chain, lace) is drawing, not the paper margin
        val dens = boxBlur(IntArray(n) { if (g[it] < 230) 1000 else 0 }, w, h, 3)
        val rim = BooleanArray(n) { near[it] && paper[it] && a[it] > 0.03f && dens[it] < 400 && (protect == null || !protect[it]) && (guard == null || !guard[it]) }
        // holes: not-kept areas closed in by her, mostly drawing (an arm-to-body gap is paper and stays a gap)
        val kept = BooleanArray(n) { (a[it] > 0.5f || rim[it]) && !(rim[it]) }
        val (lab, sizes) = parts(BooleanArray(n) { !kept[it] }, w, h, eight = false)
        val edge = BooleanArray(sizes.size)
        for (x in 0 until w) { edge[lab[x]] = true; edge[lab[(h - 1) * w + x]] = true }
        for (y in 0 until h) { edge[lab[y * w]] = true; edge[lab[y * w + w - 1]] = true }
        var figN = 0
        for (i in 0 until n) if (kept[i]) figN++
        val paperIn = IntArray(sizes.size)
        for (i in 0 until n) if (paper[i] || rim[i]) paperIn[lab[i]]++
        val maxHole = (if (strong) 0.05f else 0.02f) * figN
        val fill = BooleanArray(sizes.size) { l -> l > 0 && !edge[l] && sizes[l] <= maxHole && paperIn[l] < (if (strong) 0.8f else 0.5f) * sizes[l] }
        val holes = BooleanArray(n) { val l = lab[it]; l != 0 && fill[l] && !rim[it] }
        return Cleanup(rim, holes, fill.count { it }, figN)
    }

    /**
     * A bead chain (glasses chain, necklace) that hangs off her over the background: a narrow band (3.5-8.5 px
     * from its middle to its side) full of light ink (>= 40 % of a 7 x 7 window darker than 230), joined to what is
     * kept, reaching at least 6 px away from her and within 40 px. Single thin lines (steam puffs, bubble rims)
     * are too sparse, other people's hair too wide. [noGo] = text / bubbles. Returns the pixels to add.
     */
    /** distance to [m] in thirds of a pixel (3 / 4 chamfer), capped at 127: a byte per pixel instead of a float */
    private fun near3(m: BooleanArray, w: Int, h: Int): ByteArray {
        val d = ByteArray(w * h) { if (m[it]) 0 else 127 }
        fun upd(i: Int, j: Int, c: Int) { val v = d[j] + c; if (v < d[i]) d[i] = v.toByte() }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (x > 0) upd(i, i - 1, 3)
            if (y > 0) { upd(i, i - w, 3); if (x > 0) upd(i, i - w - 1, 4); if (x < w - 1) upd(i, i - w + 1, 4) }
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val i = y * w + x
            if (x < w - 1) upd(i, i + 1, 3)
            if (y < h - 1) { upd(i, i + w, 3); if (x < w - 1) upd(i, i + w + 1, 4); if (x > 0) upd(i, i + w - 1, 4) }
        }
        return d
    }

    fun chainBack(g: IntArray, w: Int, h: Int, kept: BooleanArray, noGo: BooleanArray): BooleanArray {
        val n = w * h
        // one distance map for "near her" / "touches her" / "reaches away from her" (memory: the app has 320 MB)
        val dk = near3(kept, w, h)
        val band = run {
            val dens = boxBlur(IntArray(n) { if (g[it] < 230) 1000 else 0 }, w, h, 3)
            BooleanArray(n) { dens[it] >= 400 && !kept[it] && dk[it] <= 120 && !noGo[it] }
        }
        val (lab, sizes) = parts(band, w, h)
        val m = sizes.size
        if (m <= 1) return BooleanArray(n)
        val hasCore = BooleanArray(m); val isWide = BooleanArray(m); val touches = BooleanArray(m); val away = BooleanArray(m)
        run {
            val db = near3(BooleanArray(n) { !band[it] }, w, h)
            for (i in 0 until n) {
                val l = lab[i]; if (l == 0) continue
                if (db[i] > 10) hasCore[l] = true
                if (db[i] > 25) isWide[l] = true
                if (dk[i] <= 6) touches[l] = true
                if (dk[i] > 17) away[l] = true
            }
        }
        val ok = BooleanArray(m) { it > 0 && hasCore[it] && !isWide[it] && touches[it] && away[it] && sizes[it] >= 40 }
        if (ok.none { it }) return BooleanArray(n)
        // closed by 1 px, then grown 3 px over real lines so it joins her (the band stops a little short of her edge)
        val grown = dilate(close(BooleanArray(n) { ok[lab[it]] }, w, h, 1f), w, h, 3f)
        val add = BooleanArray(n) { grown[it] && (ok[lab[it]] || g[it] < 200) && !kept[it] && !noGo[it] }
        System.getProperty("cutout.debug")?.let { println("[chainBack] ${(1 until m).count { ok[it] }} chains, ${add.count { a -> a }} px") }
        return add
    }

    /** hard edges: kept or not, with a 1 px soft border (3 x 3 mean) so the outline isn't jagged */
    fun tighten(a: FloatArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0; var c = 0
            for (dy in -1..1) for (dx in -1..1) {
                val qx = x + dx; val qy = y + dy
                if (qx in 0 until w && qy in 0 until h) { c++; if (a[qy * w + qx] > 0.5f) s++ }
            }
            out[y * w + x] = if (a[y * w + x] > 0.5f && s == c) 1f else s.toFloat() / c
        }
        return out
    }

    // ---------- 4. bubble pixels on her ----------
    /**
     * Erased pixels that lie ON her: from there at least 6 of 8 rays meet her before the background or the panel
     * edge. Smoothed, and only patches with most of their rim on her and small next to her.
     */
    fun onHer(fig: BooleanArray, erase: BooleanArray, w: Int, h: Int): BooleanArray {
        val (lab, sizes) = parts(erase, w, h)
        val out = BooleanArray(w * h)
        val dirs = arrayOf(intArrayOf(0, 1), intArrayOf(0, -1), intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1))
        val bx0 = IntArray(sizes.size) { w }; val by0 = IntArray(sizes.size) { h }; val bx1 = IntArray(sizes.size) { -1 }; val by1 = IntArray(sizes.size) { -1 }
        for (i in lab.indices) { val l = lab[i]; if (l != 0) { val x = i % w; val y = i / w; bx0[l] = min(bx0[l], x); by0[l] = min(by0[l], y); bx1[l] = max(bx1[l], x); by1[l] = max(by1[l], y) } }
        for (l in 1 until sizes.size) {
            // only blobs that touch her
            var touches = false
            loop@ for (y in max(0, by0[l] - 1)..min(h - 1, by1[l] + 1)) for (x in max(0, bx0[l] - 1)..min(w - 1, bx1[l] + 1)) {
                val i = y * w + x
                if (fig[i]) for (dy in -1..1) for (dx in -1..1) { val qx = x + dx; val qy = y + dy; if (qx in 0 until w && qy in 0 until h && lab[qy * w + qx] == l) { touches = true; break@loop } }
            }
            if (!touches) continue
            val x0 = bx0[l]; val y0 = by0[l]; val bw = bx1[l] - x0 + 1; val bh = by1[l] - y0 + 1
            val votes = IntArray(bw * bh)
            val v = ByteArray(bw * bh)
            for (d in dirs) {
                val dy = d[0]; val dx = d[1]
                // a pixel takes the value of its neighbour at +d, so walk from the +d side
                val ys = if (dy > 0) (bh - 1 downTo 0) else (0 until bh)
                val xs = if (dx > 0) (bw - 1 downTo 0) else (0 until bw)
                for (y in ys) for (x in xs) {
                    val gi = (y + y0) * w + x + x0
                    if (lab[gi] != l) continue
                    val nx = x + dx; val ny = y + dy
                    val gx = nx + x0; val gy = ny + y0
                    val value: Byte = when {
                        gx !in 0 until w || gy !in 0 until h -> 0  // the panel edge is not her (bubbles at the edge go)
                        nx in 0 until bw && ny in 0 until bh && lab[gy * w + gx] == l -> v[ny * bw + nx]
                        else -> if (fig[gy * w + gx]) 1 else 0
                    }
                    v[y * bw + x] = value
                    if (value.toInt() == 1) votes[y * bw + x]++
                }
            }
            for (y in 0 until bh) for (x in 0 until bw) { val gi = (y + y0) * w + x + x0; if (lab[gi] == l && votes[y * bw + x] >= 6) out[gi] = true }
        }
        var hole = open(close(out, w, h, 4f), w, h, 4f)
        hole = BooleanArray(hole.size) { hole[it] && erase[it] }
        // a patch must sit in her: most of its rim on her, and small next to her
        val figArea = fig.count { it }
        val (pl, ps) = parts(hole, w, h)
        val rimOn = IntArray(ps.size); val rimAll = IntArray(ps.size)
        val near = Mask.distanceTo(hole, w, h)
        // rim pixel -> the patch it borders (nearest within 2.5 px)
        for (i in 0 until w * h) {
            if (hole[i] || erase[i] || near[i] > 2.5f) continue
            val x = i % w; val y = i / w
            var l = 0
            for (dy in -2..2) { for (dx in -2..2) { val qx = x + dx; val qy = y + dy; if (qx in 0 until w && qy in 0 until h && pl[qy * w + qx] != 0) { l = pl[qy * w + qx]; break } }; if (l != 0) break }
            if (l != 0) { rimAll[l]++; if (fig[i]) rimOn[l]++ }
        }
        return BooleanArray(hole.size) { val l = pl[it]; l != 0 && ps[l] <= 0.2f * figArea && rimAll[l] > 0 && rimOn[l] >= 0.6f * rimAll[l] }
    }

    /**
     * Whole bubbles only: an erased blob (bubble with its text) that lies at least a quarter ON her stays whole, any
     * other goes whole, so no bubble is left cut in half with broken words.
     */
    fun wholeBubbles(erase: BooleanArray, on: BooleanArray, w: Int, h: Int): BooleanArray {
        val (lab, sizes) = parts(erase, w, h)
        val hit = IntArray(sizes.size)
        for (i in lab.indices) if (lab[i] != 0 && on[i]) hit[lab[i]]++
        return BooleanArray(lab.size) { val l = lab[it]; l != 0 && hit[l] >= 0.25f * sizes[l] }
    }

    fun diag(w: Int, h: Int) = sqrt(w.toFloat() * w + h.toFloat() * h)

    /** bounding box (x0, y0, x1, y1 inclusive) of every label */
    fun boxes(lab: IntArray, count: Int, w: Int): Array<IntArray> {
        val b = Array(count) { intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1) }
        for (i in lab.indices) { val l = lab[i]; if (l != 0) { val x = i % w; val y = i / w; val r = b[l]; if (x < r[0]) r[0] = x; if (y < r[1]) r[1] = y; if (x > r[2]) r[2] = x; if (y > r[3]) r[3] = y } }
        return b
    }

    /** the point deepest inside label [l] (after a 2 px erode when that leaves anything), in crop pixels */
    fun innerOf(lab: IntArray, l: Int, box: IntArray, w: Int): Pair<Int, Int> {
        val x0 = max(0, box[0] - 1); val y0 = max(0, box[1] - 1)
        val bw = box[2] - x0 + 2; val bh = box[3] - y0 + 2
        val m = BooleanArray(bw * bh) { val x = it % bw + x0; val y = it / bw + y0; x <= box[2] && y <= box[3] && lab[y * w + x] == l }
        val core = erode(m, bw, bh, 2f).takeIf { c -> c.any { it } } ?: m
        val (ix, iy) = Mask.innerPoint(core, bw, bh)
        return (ix + x0) to (iy + y0)
    }
}
