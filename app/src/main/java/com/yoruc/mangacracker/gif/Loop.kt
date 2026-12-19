package com.yoruc.mangacracker.gif

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Perfect loop: the GIF ends where the motion comes back to its start, so it wraps round without a jump. Looked for
 * only near the two ends of the frames kept (the user trims the part to about one round; this finds the exact seam),
 * the frame that matches the first one is left out (it would show the same picture twice: a stall) and becomes the
 * target the last in-betweens run to. When nothing comes back, the end fades into the start instead.
 */
object Loop {
    /**
     * Frames [start] until [end] are shown; frame [end] looks like [start] (the wrap's target, not shown).
     * [fade] > 0: no frame came back, so [fade] frames at the end blend into the ones before [start].
     */
    class Found(val start: Int, val end: Int, val fade: Int, val seamDiff: Float) {
        override fun toString() = if (fade > 0) "no repeat found: the last $fade frames fade into the start"
            else "frames ${start + 1}-$end, frame ${end + 1} matches frame ${start + 1} (difference ${"%.1f".format(seamDiff)})"
    }

    private const val TW = 48
    private const val TH = 27

    /** A small grey picture of a frame (boxes averaged): enough to tell whether two frames show the same moment. */
    fun thumb(px: IntArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(TW * TH); val cnt = IntArray(TW * TH)
        for (y in 0 until h) {
            val ty = y * TH / h
            for (x in 0 until w) {
                val c = px[y * w + x]
                val g = ((c shr 16 and 0xFF) * 3 + (c shr 8 and 0xFF) * 6 + (c and 0xFF)) / 10f
                val k = ty * TW + x * TW / w
                out[k] += g; cnt[k]++
            }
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

    /** The seam for [src] (null: too few frames to loop). [fps] = the frames' own rate. */
    fun find(src: FrameSource): Found? {
        val n = src.count
        if (n < 6) return null
        // the user trimmed the part to about one round: the seam lies near the ends (a fifth of the part, at most 1.5 s)
        val win = minOf(maxOf(2, n / 5), maxOf(2, (src.fps * 1.5).roundToInt()))
        val heads = (0..win).filter { it < n }
        val tails = (n - 1 - win until n).filter { it > heads.last() + 2 }
        val th = HashMap<Int, FloatArray>()
        fun t(i: Int) = th.getOrPut(i) { thumb(src.frame(i), src.width, src.height) }
        // how much the picture changes from frame to frame here: a seam this close is as good as the clip's own steps
        val steps = (heads.zipWithNext() + tails.zipWithNext()).map { (a, b) -> diff(t(a), t(b)) }.filter { it > 0.3f }.sorted()
        val step = if (steps.isEmpty()) 1f else steps[steps.size / 2]
        var best: Found? = null
        for (s in heads) for (e in tails) {
            if (e - s < maxOf(4, n / 2)) continue
            if (src.gapBefore(e)) continue
            val d = diff(t(s), t(e))
            val b = best
            // the closest match; an equally close one (anime holds a drawing for 2-3 frames) cuts at the earliest
            // frame of the end's hold, so the held drawing doesn't show twice as long at the seam
            if (b == null || d < b.seamDiff - 0.3f || (d <= b.seamDiff + 0.3f && (e < b.end || (e == b.end && s < b.start))))
                best = Found(s, e, 0, d)
        }
        val b = best ?: return null
        // as close as the clip's own steps from frame to frame (a little noise always allowed)
        if (b.seamDiff <= maxOf(4f, 1.3f * step)) return b
        // nothing comes back: the end fades into the start (a fifth of the part, at most half a second)
        val fade = minOf(maxOf(2, n / 5), maxOf(2, (src.fps * 0.5).roundToInt()))
        return if (n - fade < 4) null else Found(fade, n, fade, b.seamDiff)
    }
}

/**
 * [src] made to loop by [loop]: frames start..end-1, then the wrap target (the frame that matches the start) as the
 * last frame, which the GIF doesn't show but slow motion draws towards. With a fade, the last frames blend into the
 * ones before the start, and the target is the start itself.
 */
class LoopFrames(private val src: FrameSource, val loop: Loop.Found) : FrameSource {
    override val count = loop.end - loop.start + 1
    override val width get() = src.width
    override val height get() = src.height
    override val fps get() = src.fps

    override fun frame(i: Int): IntArray {
        if (loop.fade <= 0) return src.frame(loop.start + i)
        val n = src.count; val l = loop.fade
        val j = loop.start + i
        if (j >= n) return src.frame(loop.start)                 // the wrap target
        if (j < n - l) return src.frame(j)
        // the last [l] frames: more and more of the frames before the start
        val k = j - (n - l)
        val f = (k + 1).toFloat() / (l + 1)
        return mix(src.frame(j), src.frame(k), f)
    }

    override fun gapBefore(i: Int): Boolean {
        val j = loop.start + i
        return j in 1 until src.count && src.gapBefore(j)
    }

    private fun mix(a: IntArray, b: IntArray, f: Float): IntArray {
        val wb = (f * 256).roundToInt().coerceIn(0, 256); val wa = 256 - wb
        return IntArray(a.size) { i ->
            val x = a[i]; val y = b[i]
            ((((x shr 16 and 0xFF) * wa + (y shr 16 and 0xFF) * wb + 128) shr 8) shl 16) or
                ((((x shr 8 and 0xFF) * wa + (y shr 8 and 0xFF) * wb + 128) shr 8) shl 8) or
                (((x and 0xFF) * wa + (y and 0xFF) * wb + 128) shr 8)
        }
    }
}
