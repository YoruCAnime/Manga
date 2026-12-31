package com.yoruc.mangacracker.gif

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Perfect loop: the GIF runs from one frame to a later frame that shows the same picture, so it wraps round without a
 * jump. Every pair of frames in the part kept is compared (not only the ends), the motion round both frames has to go
 * the same way, and of the pairs that match the closest together wins (one round: the smallest GIF). The frame that matches the first one is left out (it would show the same picture twice: a
 * stall) and becomes the target the last in-betweens run to. Nothing is ever blended: when no frame comes back, the
 * two closest frames are used as they are.
 */
object Loop {
    /**
     * Frames [start] until [end] are shown; frame [end] looks like [start] (the wrap's target, not shown).
     * [matched] = false: no frame came back, these are only the two closest ones.
     */
    class Found(val start: Int, val end: Int, val matched: Boolean, val seamDiff: Float) {
        /** Close enough for the smooth join to redraw (a small shift or a pose a little off); further apart tears. */
        val joinable get() = matched || seamDiff <= 32f
        override fun toString() = "frames ${start + 1}-$end, frame ${end + 1} " +
            (if (matched) "matches" else "is the closest to (no frame comes back)") +
            " frame ${start + 1} (difference ${"%.1f".format(seamDiff)})"
    }

    private const val TW = 48
    private const val TH = 27

    /** A small grey picture of a frame (boxes averaged): enough to tell whether two frames show the same moment. */
    fun thumb(px: IntArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(TW * TH); val cnt = IntArray(TW * TH)
        // big frames: every 2nd / 3rd pixel is plenty for a 48 x 27 picture
        val sx = maxOf(1, w / (TW * 8)); val sy = maxOf(1, h / (TH * 8))
        var y = 0
        while (y < h) {
            val ty = y * TH / h
            var x = 0
            while (x < w) {
                val c = px[y * w + x]
                val g = ((c shr 16 and 0xFF) * 3 + (c shr 8 and 0xFF) * 6 + (c and 0xFF)) / 10f
                val k = ty * TW + x * TW / w
                out[k] += g; cnt[k]++
                x += sx
            }
            y += sy
        }
        for (k in out.indices) if (cnt[k] > 0) out[k] /= cnt[k]
        return out
    }

    /** How different two thumbs are where they differ most (the top tenth of the cells): a small moving thing on a
     * still background counts, not only changes over the whole picture. */
    private fun diff(a: FloatArray, b: FloatArray): Float {
        val d = FloatArray(a.size) { abs(a[it] - b[it]) }.apply { sort() }
        val top = maxOf(1, d.size / 10)
        var s = 0f; for (i in d.size - top until d.size) s += d[i]
        return s / top
    }

    /** A quick stand-in for [diff] (squares: big local changes weigh most), to pick the pairs worth a real look. */
    private fun rough(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) { val d = a[i] - b[i]; s += d * d }
        return s
    }

    /** The seam for [src] (null: too few frames to loop). */
    fun find(src: FrameSource): Found? {
        val n = src.count
        if (n < 6) return null
        val th = Array(n) { thumb(src.frame(it), src.width, src.height) }
        val memo = HashMap<Long, Float>()
        fun d(a: Int, b: Int) = memo.getOrPut(a.toLong() * n + b) { diff(th[a], th[b]) }
        // how much the picture changes from frame to frame: a seam this close is as good as the clip's own steps
        val steps = (1 until n).filter { !src.gapBefore(it) }.map { d(it - 1, it) }.filter { it > 0.3f }.sorted()
        val step = if (steps.isEmpty()) 1f else steps[steps.size / 2]
        // the shortest loop worth having: half a second, a fifth of the part for long ones, never over half of it
        val minLen = maxOf(4, minOf(n / 2, maxOf(n / 5, (src.fps * 0.5).roundToInt())))

        class Cand(val s: Int, val e: Int, val r: Float)
        val pairs = ArrayList<Cand>()
        for (s in 0 until n - minLen) for (e in s + minLen until n) {
            if (src.gapBefore(e)) continue
            pairs += Cand(s, e, rough(th[s], th[e]))
        }
        if (pairs.isEmpty()) return null
        // the same picture AND the same motion: the frames after both and before both have to match as well, or a
        // back-and-forth move would be cut where it passes the same spot going the other way, and a held drawing
        // (anime holds one for 2-3 frames) would be cut in the middle of its hold
        fun score(p: Cand): Float {
            val a = d(p.s, p.e)
            var worst = -1f
            if (p.e + 1 < n && !src.gapBefore(p.e + 1) && !src.gapBefore(p.s + 1)) worst = maxOf(worst, d(p.s + 1, p.e + 1))
            if (p.s > 0 && !src.gapBefore(p.s) && !src.gapBefore(p.e)) worst = maxOf(worst, d(p.s - 1, p.e - 1))
            return a + 0.5f * (if (worst >= 0f) worst else a)
        }
        // something has to move inside the loop: two frames of a pause match too, but that would be a still picture
        fun moves(p: Cand): Boolean {
            val need = maxOf(6f, 3f * step)
            var k = p.s + 1
            while (k < p.e) { if (d(p.s, k) >= need) return true; k++ }
            return false
        }
        fun pick(list: List<Cand>): Found {
            val scored = list.sortedBy { it.r }.take(1500).map { it to score(it) }
            val best = scored.minOf { it.second }
            // of the pairs that match about as well, the SHORTEST loop: one round of the motion, the smallest file
            val tol = maxOf(0.5f, 0.25f * step)
            val near = scored.filter { it.second <= best + tol }
                .sortedWith(compareBy({ it.first.e - it.first.s }, { it.second }, { it.first.s })).map { it.first }
            val p = near.firstOrNull { moves(it) } ?: near.first()
            return Found(p.s, p.e, true, d(p.s, p.e))
        }
        val b = pick(pairs)
        // as close as the clip's own steps from frame to frame (a little noise always allowed)
        if (b.seamDiff <= maxOf(4f, 1.3f * step)) return b
        // nothing comes back: the two closest frames at least half the part apart, cut hard (never blended)
        val long = pairs.filter { it.e - it.s >= n / 2 }.ifEmpty { pairs }
        val c = pick(long)
        return Found(c.start, c.end, false, c.seamDiff)
    }
}

/**
 * [src] made to loop by [loop]: frames start..end-1, then the wrap target (the frame that matches the start) as the
 * last frame, which the GIF doesn't show but slow motion draws towards.
 *
 * [smooth] (Perfect loop + smooth): the end frame never matches the start exactly, so the wrap keeps a small jump.
 * The clip goes on after the end frame, so the first frames of the loop are redrawn as in-betweens of "the clip going
 * on past the end" and "the loop's own start", sliding from the one to the other: the motion is moved (not faded),
 * and the jump is spread over a quarter second. With no frames after the end, the last frames are joined the same
 * way to the frames before the start. Not done when no frame came back (the two closest frames are too far apart).
 */
class LoopFrames(private val src: FrameSource, val loop: Loop.Found, smooth: Boolean = false) : FrameSource {
    override val count = loop.end - loop.start + 1
    private val len = loop.end - loop.start
    // only where the two frames are close: frames that merely are the closest of a bad lot can't be joined, the picture tears
    private val most = if (!smooth || !loop.joinable) 0 else minOf(len / 3, (src.fps * 0.3).roundToInt().coerceIn(3, 9))
    // frames after the end / before the start that can be used (none across a place where frames were deleted)
    private val after = (0 until most).takeWhile { loop.end + it < src.count && !src.gapBefore(loop.end + it) }.size
    private val before = (1..most).takeWhile { loop.start - it >= 0 && !src.gapBefore(loop.start - it + 1) }.size
    private val forward = after >= before
    /** How many frames are redrawn to join the end to the start (0: not asked for, or no frames to do it with). */
    val joined = maxOf(after, before)
    private val drawn = HashMap<Int, IntArray>()

    /** The in-between of [a] and [b] at [t], the motion moved; the nearer real frame when they don't line up. */
    private fun between(a: IntArray, b: IntArray, t: Float): IntArray {
        val pa = Motion.plane(a, width, height); val pb = Motion.plane(b, width, height)
        return Motion.inBetween(a, b, width, height, Motion.estimate(pa, pb), Motion.estimate(pb, pa), t) ?: if (t < 0.5f) a else b
    }
    override val width get() = src.width
    override val height get() = src.height
    override val fps get() = src.fps

    @Synchronized override fun frame(i: Int): IntArray {
        if (joined == 0 || i >= len) return src.frame(loop.start + i)
        if (forward && i < joined) return drawn.getOrPut(i) {
            between(src.frame(loop.end + i), src.frame(loop.start + i), (i + 1f) / (joined + 1))
        }
        if (!forward && i >= len - joined) return drawn.getOrPut(i) {
            between(src.frame(loop.start + i), src.frame(loop.start - (len - i)), (i - (len - joined) + 1f) / (joined + 1))
        }
        return src.frame(loop.start + i)
    }

    override fun gapBefore(i: Int): Boolean {
        val j = loop.start + i
        return j in 1 until src.count && src.gapBefore(j)
    }
}
