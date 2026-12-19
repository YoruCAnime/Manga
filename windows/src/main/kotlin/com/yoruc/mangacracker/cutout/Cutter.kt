package com.yoruc.mangacracker.cutout

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** the most pixels a cutout works on: ~90 MB of heap at its peak for 2.1 MP (the PC app has 320 MB in all) */
private const val MAX_WORK = 2_400_000L

/**
 * Cuts the character under a tap out of a page (rules tuned on a study of doujin, colour and manhwa pages; CLAUDE.md).
 *
 * 1. Only the panel under the tap ([Panels]).
 * 2. anime-seg gives every figure in the panel with clean outlines; the part under the tap (or the nearest) is "the
 *    figure".
 * 3. MobileSAM, asked about the tap (or the figure's middle when the tap missed), tells which figure: when two figures
 *    touch, anime-seg sees one blob and SAM's mask splits them. Outlines always come from anime-seg.
 * 4. Taps to add / remove parts go to SAM as more points; an added part anime-seg never saw (a prop) comes from SAM.
 */
class Cutter(private val nets: Nets) {
    class Point(val x: Float, val y: Float, val keep: Boolean)

    /** the start tap's figure (alpha) and SAM's idea of her (for the line-art snap) */
    private class Start(val a: FloatArray, val sam: BooleanArray)

    /** One page, one panel: everything that does not change while the user adds / removes parts. */
    inner class Job internal constructor(
        val px: IntArray, val pw: Int, val ph: Int,
        val box: Panels.Box,
        private val rgb: IntArray, val w: Int, val h: Int,
        private val alpha: FloatArray,
        private val labels: IntArray, private val sizes: IntArray,
        private val figure: Int,
        private val start0: Pair<Float, Float>,
        /** the long-press was beside the figure, not on it */
        private val missed: Boolean,
    ) {
        private val embedding by lazy { nets.embed(rgb, w, h) }
        private val diag = Mask.diag(w, h)

        private val tones by lazy { Bubbles.Tones(rgb, w * h) }

        /**
         * The cutout as alpha 0..1 over the panel crop (w x h), for the start tap plus [extra] taps (crop px), without
         * speech bubbles or text (the comic detector's boxes) except where a bubble lies ON her. A Remove tap on a bubble
         * takes the whole bubble; other taps go to SAM.
         */
        fun alpha(extra: List<Point> = emptyList()): FloatArray {
            val scratch = if (extra.any { !it.keep }) FloatArray(w * h) else FloatArray(0)
            val onBubble = extra.filter { !it.keep && Bubbles.removeAt(tones, w, h, scratch, it.x.toInt().coerceIn(0, w - 1), it.y.toInt().coerceIn(0, h - 1)) }
            // a Remove tap inside an area closed in by her lines (paper inside a hair strand, a steam puff) takes
            // exactly that area; bigger things still go to SAM
            val onArea = (extra - onBubble.toSet()).filter { !it.keep && areaAt(it) != 0 }
            // a Remove tap on what is already not kept changes nothing (it used to go to SAM and could take her away)
            val idle = extra.filter { !it.keep && it !in onBubble && it !in onArea && start.a[idx(it.x, it.y)] < 0.5f }
            val rest = extra - onBubble.toSet() - onArea.toSet() - idle.toSet()
            val n = w * h
            val st = start
            val out: FloatArray
            if (textBoxes.isEmpty()) {
                // no detector file (or nothing found): the old white-bubble rule
                out = if (rest.isEmpty()) st.a.copyOf() else figure(rest).also { f -> if (rest.all { it.keep }) for (i in 0 until n) f[i] = max(f[i], st.a[i]) }
                Bubbles.clean(tones, w, h, out, strays = extra.none { it.keep })
            } else {
                // read only below, so the start figure itself (no 8 MB copy)
                val a0 = if (rest.isEmpty()) st.a else figure(rest).also { f -> if (rest.all { it.keep }) for (i in 0 until n) f[i] = max(f[i], st.a[i]) }
                val sam = if (rest.isEmpty()) st.sam else BooleanArray(n) { st.sam[it] || a0[it] > 0.5f }
                val erase = Refine.textMask(tones.g, w, h, textBoxes, BooleanArray(n) { a0[it] > 0.5f })
                out = Refine.snap(tones.g, w, h, a0, erase, sam)
                // bubbles / text go, except the part ON her (Exos: a bubble over her may stay; no filling in)
                val on = Refine.wholeBubbles(erase, Refine.onHer(BooleanArray(n) { out[it] > 0.5f && !erase[it] }, erase, w, h), w, h)
                for (i in 0 until n) if (on[i]) out[i] = 1f else if (erase[i]) out[i] = 0f
                // the paper still kept (pockets, the white rim) goes, holes inside her are filled; then hard edges
                Refine.scanCleanup(tones.g, w, h, out, on, strong = false, guard = deepSam).apply(out).copyInto(out)
                if (extra.none { it.keep }) Bubbles.dropStrays(out, w, h)
                // a glasses chain / necklace hanging off her over the background comes back (after the stray drop: it may join her only by a hair)
                val back = Refine.chainBack(tones.g, w, h, BooleanArray(n) { out[it] > 0.5f }, erase)
                for (i in 0 until n) if (back[i]) out[i] = 1f
                chains = back
                // nothing outside her: title letters over her, grey chair / scenery scraps, their thin leftovers
                // (not after Restore taps: what the user brought back stays)
                if (extra.none { it.keep }) {
                    val gone = TitleClean.erase(rgb, w, h, alpha, textBoxes, out, back)
                    for (i in 0 until n) if (gone[i]) out[i] = 0f
                }
                Refine.tighten(out, w, h).copyInto(out)
            }
            onBubble.forEach { Bubbles.removeAt(tones, w, h, out, it.x.toInt().coerceIn(0, w - 1), it.y.toInt().coerceIn(0, h - 1)) }
            for (p in onArea) { val m = areaMask(p) ?: continue; for (i in 0 until n) if (m[i]) out[i] = 0f }
            return out
        }

        /**
         * Areas closed in by line art, for precise Remove taps. Lines = anything darker than paper (g < 200) or
         * clearly darker than its surroundings (thin light pencil lines too); the free space between them is shrunk
         * by 2 px before it is split into areas, so an area never leaks into her through a gap of a few pixels.
         */
        private val areas by lazy {
            val g = tones.g
            val bg = Refine.boxBlur(Refine.boxBlur(g, w, h, 4), w, h, 4)
            val free = BooleanArray(w * h) { g[it] >= 200 && bg[it] - g[it] <= 20 }
            free to Refine.parts(Refine.erode(free, w, h, 2f), w, h, eight = false)
        }

        /** the area under a tap (grown back to its lines) when it is a small part of her (<= 15 %), else null */
        private fun areaMask(p: Point): BooleanArray? {
            val (free, parts) = areas
            val (lab, sizes) = parts
            // the tap itself or the nearest area pixel within 5 px
            var l = 0; var best = Int.MAX_VALUE
            val px = p.x.toInt(); val py = p.y.toInt()
            for (dy in -5..5) for (dx in -5..5) {
                val x = px + dx; val y = py + dy
                if (x !in 0 until w || y !in 0 until h) continue
                val v = lab[y * w + x]; val d = dx * dx + dy * dy
                if (v != 0 && d < best) { best = d; l = v }
            }
            if (l == 0) return null
            var fig = 0
            for (v in start.a) if (v > 0.5f) fig++
            if (sizes[l] > 0.15f * fig) return null
            val grown = Refine.dilate(BooleanArray(w * h) { lab[it] == l }, w, h, 3f)
            return BooleanArray(w * h) { grown[it] && free[it] }
        }

        private fun areaAt(p: Point): Int = if (areaMask(p) != null) 1 else 0

        /**
         * "Draw around" (Exos: draw roughly, but the edge must still hug her): only what lies inside the loop [pts]
         * stays, and inside it only what SAM, asked about the loop's box (+ the start tap), calls one thing - so dark
         * background scraps inside a loose loop go too, and the edge comes from her lines, not from the loop. When SAM
         * disagrees with the cutout (covers under half of it) only the loop is used.
         */
        fun around(a: FloatArray, pts: FloatArray): FloatArray {
            val n = w * h
            val inside = FloatArray(n) { 1f }.also { Mask.keepInside(it, w, h, pts) }
            val out = FloatArray(n) { a[it] * inside[it] }
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -1f; var y1 = -1f
            for (i in 0 until pts.size / 2) { x0 = min(x0, pts[2 * i]); x1 = max(x1, pts[2 * i]); y0 = min(y0, pts[2 * i + 1]); y1 = max(y1, pts[2 * i + 1]) }
            x0 = x0.coerceIn(0f, w - 1f); x1 = x1.coerceIn(0f, w - 1f); y0 = y0.coerceIn(0f, h - 1f); y1 = y1.coerceIn(0f, h - 1f)
            if (x1 - x0 < 8f || y1 - y0 < 8f) return out
            val prompt = ArrayList<Triple<Float, Float, Int>>()
            if (inside[idx(start0.first, start0.second)] > 0.5f && !missed) prompt += Triple(start0.first, start0.second, 1)
            prompt += Triple(x0, y0, 2); prompt += Triple(x1, y1, 3)
            val sm = nets.masks(embedding, prompt, w, h)
            val sam = sm.bits(sm.scores.indices.maxBy { sm.scores[it] })
            var kept = 0; var both = 0
            for (i in 0 until n) if (out[i] > 0.5f) { kept++; if (sam[i]) both++ }
            if (kept == 0 || both < kept / 2) return out
            val near = Refine.dilate(sam, w, h, 4f)
            val ch = chains
            for (i in 0 until n) if (!near[i] && (ch == null || !ch[i])) out[i] = 0f
            Bubbles.dropStrays(out, w, h)
            return Refine.tighten(out, w, h)
        }

        /** "Auto" for Draw around: a box round what [a] keeps, 3 % bigger (SAM then picks her inside it) */
        fun autoLoop(a: FloatArray): FloatArray? {
            var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
            for (y in 0 until h) for (x in 0 until w) if (a[y * w + x] > 0.5f) { x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
            if (x1 < 0) return null
            val m = 0.03f * max(x1 - x0, y1 - y0)
            val l = max(0f, x0 - m); val r = min(w - 1f, x1 + m); val t = max(0f, y0 - m); val b = min(h - 1f, y1 + m)
            return floatArrayOf(l, t, r, t, r, b, l, b)
        }

        // for the PC debug run (CutoutPageRun): the start figure before text / snap, the boxes, the grey crop
        internal fun debugStart() = start.a
        internal fun debugSeg() = alpha
        internal fun debugSam() = start.sam
        internal fun debugAreas() = areas

        /** the Clean up button's scan of a cutout [a] (alpha over the crop): what it would take away / fill in */
        fun scanCleanup(a: FloatArray): Refine.Cleanup = Refine.scanCleanup(tones.g, w, h, a, chains, strong = true, guard = deepSam)

        /** the chain pixels the last cutout brought back: Clean up leaves them */
        private var chains: BooleanArray? = null

        /** more than 6 px inside SAM's idea of her: the paper flood of a clean-up never reaches there */
        private val deepSam by lazy { Refine.erode(start.sam, w, h, 6f) }
        internal fun debugBoxes() = textBoxes
        internal fun debugGrey() = tones.g

        /** the comic detector's bubbles / text in the crop */
        private val textBoxes by lazy { nets.textBoxes(rgb, w, h) }

        /**
         * The start tap's figure: the WHOLE anime-seg figure (hair, face, body, legs), cutting off only what is someone
         * else. SAM's mask of the tapped figure decides first (as before); every piece of the anime-seg part it left out
         * is then tapped with SAM alone and goes only when that tap selects something bigger that is not her (another
         * character touching her). Faint parts anime-seg is unsure of (white skin) join when a tap on them selects her;
         * parts a bubble cuts off join when SAM puts them on her.
         */
        private val start by lazy { startFigure() }

        private fun samWhole(x: Int, y: Int): BooleanArray {
            val sm = nets.masks(embedding, listOf(Triple(x.toFloat(), y.toFloat(), 1)), w, h)
            return sm.bits(sm.size - 1)
        }

        // startFigure in small steps, each its own function: a step's full-size scratch arrays are freed when it
        // returns (one long function kept them all alive and ran the PC app out of its 200 MB heap, 2026-12-13)
        private fun startFigure(): Start {
            val n = w * h
            val sm = nets.masks(embedding, listOf(Triple(start0.first, start0.second, 1)), w, h)
            if (figure == 0) {
                val k = sm.scores.indices.maxBy { sm.scores[it] }
                val a = sm.soft(k).also { m -> for (i in 0 until n) m[i] = ((m[i] + 2f) / 4f).coerceIn(0f, 1f) }
                return Start(a, BooleanArray(n) { a[it] > 0.5f })
            }
            val c = BooleanArray(n) { labels[it] == figure }
            val (k, mk) = pickStart(sm, c)
            var sel = if (k != null) narrowed(mk, c) else c
            val a = alpha.copyOf()
            if (k != null) {
                sel = keepPieces(c, sel, mk)
                faintParts(sel, mk, a)
            }
            if (textBoxes.isNotEmpty()) bubbleSplit(sel, mk)
            val samSel = if (k != null) mk else sel
            for (i in 0 until n) if (!sel[i]) a[i] = 0f
            return Start(a, BooleanArray(n) { samSel[it] || sel[it] })
        }

        /** SAM's pick for the start tap and the one mask kept of its 4 (its whole-object mask when it has no pick) */
        private fun pickStart(sm: SamMaps, c: BooleanArray): Pair<Int?, BooleanArray> {
            val masks = (0 until sm.size).map { sm.bits(it) }
            val k = if (missed) null else chooseSingle(sm.scores, masks, c)
            return k to masks[k ?: masks.lastIndex]
        }

        /** the anime-seg part narrowed to SAM's (grown) mask when they disagree */
        private fun narrowed(mk: BooleanArray, c: BooleanArray): BooleanArray {
            if (Mask.iou(mk, c) >= 0.85f) return c
            val grown = Refine.dilate(mk, w, h, max(3f, 0.015f * diag))
            return BooleanArray(w * h) { c[it] && grown[it] }
        }

        /** pieces SAM left out come back unless a SAM tap on them selects something bigger that is not her */
        private fun keepPieces(c: BooleanArray, sel: BooleanArray, sk: BooleanArray): BooleanArray {
            val n = w * h
            val selArea = sel.count { it }
            val (ql, qs) = Refine.parts(BooleanArray(n) { c[it] && !sel[it] }, w, h)
            val qb = Refine.boxes(ql, qs.size, w)
            val keepQ = BooleanArray(qs.size)
            for (q in 1 until qs.size) {
                if (qs[q] < 0.003f * n) { keepQ[q] = true; continue }
                val (qx, qy) = Refine.innerOf(ql, q, qb[q], w)
                val sq = samWhole(qx, qy)
                var all = 0; var her = 0; var beyond = 0
                for (i in 0 until n) if (sq[i]) { all++; if (sk[i]) her++; if (ql[i] != q) beyond++ }
                all = max(1, all)
                val other = her < 0.2f * all && (beyond >= 0.45f * all || qs[q] > 0.1f * selArea)
                keepQ[q] = !other
            }
            return BooleanArray(n) { sel[it] || keepQ[ql[it]] }
        }

        /** faint anime-seg parts (white skin) touching her join when a SAM tap on them selects her; in place */
        private fun faintParts(sel: BooleanArray, sk: BooleanArray, a: FloatArray) {
            val n = w * h
            val (wl, ws) = Refine.parts(Refine.open(BooleanArray(n) { alpha[it] > 0.12f && alpha[it] <= 0.5f }, w, h, 1f), w, h)
            val wb = Refine.boxes(wl, ws.size, w)
            val touching = BooleanArray(ws.size)
            Refine.dilate(sel, w, h, 2f).let { touch -> for (i in 0 until n) if (wl[i] != 0 && touch[i]) touching[wl[i]] = true }
            val addW = BooleanArray(ws.size)
            for (q in 1 until ws.size) {
                if (ws[q] < 0.002f * n || !touching[q]) continue
                val (qx, qy) = Refine.innerOf(wl, q, wb[q], w)
                val sq = samWhole(qx, qy)
                var all = 0; var her = 0; var onQ = 0
                for (i in 0 until n) if (sq[i]) { all++; if (sk[i]) her++; if (wl[i] == q) onQ++ }
                if (all > 0 && her >= 0.35f * all && onQ >= 0.3f * ws[q]) addW[q] = true
            }
            for (i in 0 until n) if (addW[wl[i]]) { sel[i] = true; a[i] = max(a[i], 0.75f + 0.25f * a[i]) }
        }

        /** parts a bubble / text cuts off join: they touch a bubble she touches and SAM puts most of them on her; in place */
        private fun bubbleSplit(sel: BooleanArray, sAll: BooleanArray) {
            val n = w * h
            val mine = HashSet<Int>()
            val (bl, _) = Refine.parts(Refine.textMask(tones.g, w, h, textBoxes, null), w, h)
            Refine.dilate(sel, w, h, 2f).let { ring -> for (i in 0 until n) if (ring[i] && bl[i] != 0) mine += bl[i] }
            if (mine.isEmpty()) return
            val touchMine = Refine.dilate(BooleanArray(n) { bl[it] in mine }, w, h, 2f)
            val hit = BooleanArray(sizes.size); val onS = IntArray(sizes.size); val tot = IntArray(sizes.size)
            for (i in 0 until n) {
                val l = labels[i]
                if (l == 0 || sel[i]) continue
                tot[l]++; if (sAll[i]) onS[l]++; if (touchMine[i]) hit[l] = true
            }
            for (i in 0 until n) { val l = labels[i]; if (l != 0 && !sel[i] && tot[l] >= minPart && hit[l] && onS[l] >= 0.6f * tot[l]) sel[i] = true }
        }

        private fun figure(extra: List<Point>): FloatArray {
            val pts = listOf(Triple(start0.first, start0.second, 1)) + extra.map { Triple(it.x, it.y, if (it.keep) 1 else 0) }
            val sm = nets.masks(embedding, pts, w, h)
            val scores = sm.scores
            val n = w * h
            if (figure == 0 && extra.none { it.keep }) {
                // nothing figure-like here (an object, a silhouette): SAM alone, soft edges from its logits
                val k = scores.indices.maxBy { scores[it] }
                return sm.soft(k).also { m -> for (i in 0 until n) m[i] = ((m[i] + 2f) / 4f).coerceIn(0f, 1f) }
            }
            val masks = (0 until sm.size).map { sm.bits(it) }
            // the figure(s): the tapped part plus any part an added tap lands on
            val parts = HashSet<Int>()
            if (figure != 0) parts += figure
            extra.filter { it.keep }.forEach { p -> labelAt(p.x, p.y).takeIf { it != 0 }?.let { parts += it } }
            val c = BooleanArray(n) { labels[it] in parts }
            val k = if (extra.isEmpty()) chooseSingle(scores, masks, c) else 0
            val s = k?.let { masks[it] }
            val agree = if (s != null) Mask.iou(s, c) else 0f
            val out = FloatArray(n)
            if (s == null || (extra.isEmpty() && (agree >= 0.85f || missed))) {
                for (i in 0 until n) if (c[i]) out[i] = alpha[i]
                return out
            }
            val r = max(3f, 0.015f * diag)
            val near = Mask.distanceTo(s, w, h)
            for (i in 0 until n) if (c[i] && near[i] <= r) out[i] = alpha[i]
            // added parts anime-seg doesn't see as a figure (held props, hair it missed): SAM's own pixels there
            if (extra.any { it.keep }) {
                val (sl, _) = Mask.components(FloatArray(n) { if (s[it] && alpha[it] < 0.5f) 1f else 0f }, w, h)
                val add = extra.filter { it.keep }.mapNotNull { p -> sl.getOrNull(idx(p.x, p.y))?.takeIf { it != 0 } }.toSet()
                if (add.isNotEmpty()) {
                    val soft = sm.soft(k ?: 0)
                    for (i in 0 until n) if (sl[i] in add) out[i] = max(out[i], ((soft[i] + 2f) / 4f).coerceIn(0f, 1f))
                }
            }
            return out
        }

        /**
         * SAM's "whole object" mask (the last one) when at least 70 % of it is on the figure; else, of its confident
         * masks, the biggest that stays on the figure (one person of two hugging, not a sleeve).
         */
        private fun chooseSingle(scores: FloatArray, masks: List<BooleanArray>, c: BooleanArray): Int? {
            fun onFigure(k: Int): Boolean {
                var on = 0; var all = 0
                for (i in c.indices) if (masks[k][i]) { all++; if (c[i]) on++ }
                return all > 0 && on >= 0.7f * all
            }
            if (onFigure(masks.lastIndex)) return masks.lastIndex
            val best = scores.max()
            return masks.indices.filter { k -> scores[k] >= best - 0.05f && onFigure(k) }.maxByOrNull { k -> masks[k].count { it } }
        }

        private fun idx(x: Float, y: Float) = y.toInt().coerceIn(0, h - 1) * w + x.toInt().coerceIn(0, w - 1)
        private fun labelAt(x: Float, y: Float) = labels[idx(x, y)].takeIf { it != 0 && sizes[it] >= minPart }  ?: 0
        private val minPart = (0.002f * w * h).toInt()

        /** The crop's pixels with [a] as alpha, trimmed to the cutout plus a small margin; null when it is empty. */
        fun render(a: FloatArray): Triple<IntArray, Int, Int>? {
            var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
            for (y in 0 until h) for (x in 0 until w) if (a[y * w + x] > 0.03f) {
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
            }
            if (x1 < 0) return null
            val m = 6
            x0 = max(0, x0 - m); y0 = max(0, y0 - m); x1 = min(w - 1, x1 + m); y1 = min(h - 1, y1 + m)
            val ow = x1 - x0 + 1; val oh = y1 - y0 + 1
            val out = IntArray(ow * oh)
            for (y in 0 until oh) for (x in 0 until ow) {
                val i = (y + y0) * w + x + x0
                val al = (a[i].coerceIn(0f, 1f) * 255f).roundToInt()
                val p = px[(y + y0 + box.y0) * pw + x + x0 + box.x0]
                out[y * ow + x] = (al shl 24) or (p and 0xFFFFFF)
            }
            return Triple(out, ow, oh)
        }
    }

    /**
     * Starts a cutout. [px] = page ARGB pixels (pw x ph), (x, y) = the tap in page pixels. Runs anime-seg; SAM's
     * embedding waits for the first [Job.alpha].
     */
    fun start(px: IntArray, pw: Int, ph: Int, x: Int, y: Int): Job {
        val gray = IntArray(pw * ph) { val p = px[it]; (((p shr 16) and 255) * 299 + ((p shr 8) and 255) * 587 + (p and 255) * 114) / 1000 }
        val box = Panels.find(gray, pw, ph, x.coerceIn(0, pw - 1), y.coerceIn(0, ph - 1))
        if (box.w.toLong() * box.h > MAX_WORK) {
            // a very big panel (a long strip without borders): cut out at a size the heap holds (~90 MB at 2.1 MP);
            // the panel alone, shrunk (an average of the pixels each new pixel covers), becomes the page
            val k = kotlin.math.sqrt(MAX_WORK.toDouble() / (box.w.toLong() * box.h))
            val nw = max(1, (box.w * k).toInt()); val nh = max(1, (box.h * k).toInt())
            val small = shrink(px, pw, box, nw, nh)
            val sx = ((x - box.x0) * nw.toFloat() / box.w).toInt().coerceIn(0, nw - 1)
            val sy = ((y - box.y0) * nh.toFloat() / box.h).toInt().coerceIn(0, nh - 1)
            return startIn(small, nw, nh, Panels.Box(0, 0, nw, nh), sx, sy)
        }
        return startIn(px, pw, ph, box, x, y)
    }

    private fun startIn(px: IntArray, pw: Int, ph: Int, box: Panels.Box, x: Int, y: Int): Job {
        val w = box.w; val h = box.h
        // packed 0xRRGGBB (4 bytes a pixel; interleaved floats were 12 and ran the PC app out of heap)
        val rgb = IntArray(w * h) { px[(it / w + box.y0) * pw + it % w + box.x0] and 0xFFFFFF }
        val alpha = nets.characterAlpha(rgb, w, h)
        val (labels, sizes) = Mask.components(alpha, w, h)
        val cx = (x - box.x0).toFloat().coerceIn(0f, w - 1f); val cy = (y - box.y0).toFloat().coerceIn(0f, h - 1f)
        val minPart = (0.002f * w * h).toInt()
        var figure = labels[cy.toInt() * w + cx.toInt()].takeIf { it != 0 && sizes[it] >= minPart } ?: 0
        if (figure == 0) figure = nearest(labels, sizes, w, h, cx, cy, 0.08f * Mask.diag(w, h), minPart)
        var start = cx to cy
        val missed = figure != 0 && labels[cy.toInt() * w + cx.toInt()] != figure
        if (missed) {
            // the tap missed the figure: the figure as anime-seg sees it; later taps ask SAM about its middle
            val (ix, iy) = Mask.innerPoint(BooleanArray(w * h) { labels[it] == figure }, w, h)
            start = ix.toFloat() to iy.toFloat()
        }
        return Job(px, pw, ph, box, rgb, w, h, alpha, labels, sizes, figure, start, missed)
    }

    /** the box of the page shrunk to nw x nh, each new pixel the average of the page pixels it covers */
    private fun shrink(px: IntArray, pw: Int, box: Panels.Box, nw: Int, nh: Int): IntArray {
        val out = IntArray(nw * nh)
        for (y in 0 until nh) {
            val ya = box.y0 + y * box.h / nh; val yb = max(ya + 1, box.y0 + (y + 1) * box.h / nh)
            for (x in 0 until nw) {
                val xa = box.x0 + x * box.w / nw; val xb = max(xa + 1, box.x0 + (x + 1) * box.w / nw)
                var r = 0; var g = 0; var b = 0
                for (yy in ya until yb) for (xx in xa until xb) { val p = px[yy * pw + xx]; r += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255 }
                val c = (yb - ya) * (xb - xa)
                out[y * nw + x] = (0xFF shl 24) or ((r / c) shl 16) or ((g / c) shl 8) or (b / c)
            }
        }
        return out
    }

    private fun nearest(labels: IntArray, sizes: IntArray, w: Int, h: Int, x: Float, y: Float, reach: Float, minPart: Int): Int {
        var best = 0; var bd = reach * reach
        for (yy in 0 until h step 2) for (xx in 0 until w step 2) {
            val l = labels[yy * w + xx]
            if (l == 0 || sizes[l] < minPart) continue
            val d = (xx - x) * (xx - x) + (yy - y) * (yy - y)
            if (d < bd) { bd = d; best = l }
        }
        return best
    }
}
