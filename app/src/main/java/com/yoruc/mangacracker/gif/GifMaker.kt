package com.yoruc.mangacracker.gif

import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Size choice: the file is made to fit [maxBytes]; [maxWidth] (long side) / [fps] are where the fitting starts.
 * The "p" sizes keep [short] px on the short side (480p = 854 x 480 for a 16:9 video) and fit the file by frame
 * rate / colours only: the picture never gets smaller, the file may end up a little over [maxBytes].
 */
enum class GifSize(val label: String, val maxBytes: Long, val maxWidth: Int, val fps: Int, val short: Int = 0) {
    TINY("Tiny", 2_000_000, 360, 20),
    SMALL("Small", 5_000_000, 480, 25),
    BIG("Big", 10_000_000, 640, 30),
    P480("480p", 20_000_000, 854, 30, 480),
    P720("720p", 40_000_000, 1280, 30, 720);

    val keepsPicture get() = short > 0

    /** Long side of the GIF for a [w] x [h] picture (never bigger than it). */
    fun longFor(w: Int, h: Int): Int {
        val full = maxOf(w, h)
        if (short <= 0) return minOf(maxWidth, full)
        return minOf(full, ceil(short.toDouble() * full / minOf(w, h).coerceAtLeast(1) - 0.01).toInt())
    }
}

/** [fps] = frames per second the user picked (0 = the size's own, lowered if needed to fit). */
data class GifOptions(val speed: Float = 1f, val pingPong: Boolean = false, val size: GifSize = GifSize.P480, val fps: Int = 0,
    /** Perfect loop: ends where the motion comes back to the start (see [Loop]); not with ping-pong. */
    val loop: Boolean = false,
    /** With [loop]: the first frames redrawn so the end slides into the start (LoopFrames smooth). */
    val smoothLoop: Boolean = false)

/** Frame-rate choices, 0 = auto (GIF delays are in 1/100 s, so 50 is the most a GIF can really play). */
val GIF_FPS = listOf(0, 24, 30, 50)

/** The real frames of the chosen range, all [width] x [height] 0xRRGGBB, [fps] per second. */
interface FrameSource {
    val count: Int
    val width: Int
    val height: Int
    val fps: Double
    fun frame(i: Int): IntArray
    /** True when frames were cut out just before frame [i]: nothing is drawn in between across it (a cut). */
    fun gapBefore(i: Int): Boolean = false
}

class ListFrames(private val frames: List<IntArray>, override val width: Int, override val height: Int, override val fps: Double) : FrameSource {
    override val count get() = frames.size
    override fun frame(i: Int) = frames[i]
}

/** [src]'s frames [keep] only (in order), e.g. with frames deleted in the GIF panel; a gap is where frames were left out. */
class PickedFrames(private val src: FrameSource, private val keep: IntArray) : FrameSource {
    override val count get() = keep.size
    override val width get() = src.width
    override val height get() = src.height
    override val fps get() = src.fps
    override fun frame(i: Int) = src.frame(keep[i])
    override fun gapBefore(i: Int) = i > 0 && keep[i] != keep[i - 1] + 1
}

/** One output frame: real frame [a], or the in-between of real frames [a] and [b] at [t] (0..1). */
data class Pick(val a: Int, val b: Int = a, val t: Float = 0f)

/**
 * Settings of one encode: [long] = longest side in px, [threshold] = colour change (0..255 per channel) that still
 * counts as "unchanged", [dither] = largest colour step (per channel) smoothed by the fixed-pattern dither (0 = none).
 */
data class GifParams(
    val long: Int,
    val fpsCap: Int,
    val colours: Int = 256,
    val threshold: Int = 6,
    val dither: Float = 24f,
    val interpolate: Boolean = true,
)

/** A made GIF: [file] is a temp file the caller moves or deletes. */
class GifResult(
    val file: java.io.File, val width: Int, val height: Int, val frames: Int, val durationMs: Long, val fps: Double,
    val params: GifParams, val tries: Int, val inBetweens: Int, val fallbacks: Int,
) {
    val size: Long get() = file.length()
    /** The whole file in memory (tests, small GIFs). */
    val bytes: ByteArray get() = file.readBytes()

    /** Moves the GIF to [out] (replacing it). */
    fun moveTo(out: java.io.File) {
        java.nio.file.Files.move(file.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
}

class GifCancelled : RuntimeException("cancelled")

/**
 * Turns real frames into a small, sharp GIF: speed (fast = picks frames, slow = motion-compensated in-betweens),
 * ping-pong, one palette for the whole GIF with a position-fixed dither only in soft gradients (static areas never shimmer),
 * and frames cropped to what changed with unchanged pixels transparent. [make] lowers colours, width and fps until the
 * file fits the chosen size.
 */
class GifMaker(frames: FrameSource, private val opts: GifOptions) {
    /** The frames, made to loop when [GifOptions.loop] is on (the last one is then the wrap target, never shown). */
    private val src: FrameSource = if (opts.loop && !opts.pingPong) Loop.find(frames)?.let { LoopFrames(frames, it, opts.smoothLoop) } ?: frames else frames
    /** The seam the perfect loop uses (null: off, or too few frames). */
    val loopFound: Loop.Found? get() = (src as? LoopFrames)?.loop
    var progress: (String, Float) -> Unit = { _, _ -> }
    /** Where each try's GIF is written (the temp folder: the app's cache on the phone). */
    var workDir: java.io.File? = null
    var cancelled: () -> Boolean = { false }

    private val n = src.count
    // ---- analysis shared by every try: held frames, motion between key frames ----
    private val hold = BooleanArray(maxOf(0, n - 1))
    private var analysed = false
    private val planes = LinkedHashMap<Int, Plane>(16, 0.75f, true)
    private val flows = HashMap<Long, Triple<Flow, Flow, Boolean>>()

    private fun plane(i: Int): Plane = planes.getOrPut(i) { Motion.plane(src.frame(i), src.width, src.height) }.also {
        while (planes.size > 8) planes.remove(planes.keys.first())
    }

    /** Marks frames that repeat the one before (anime drawn "on twos / threes", pauses). */
    fun analyse() {
        if (analysed) return
        for (i in 0 until n - 1) {
            check()
            hold[i] = same(plane(i), plane(i + 1))
            if (i % 8 == 0) progress("Looking at the frames", i.toFloat() / n)
        }
        analysed = true
    }

    private fun same(a: Plane, b: Plane): Boolean {
        if (Motion.diff(a, b) > 1.2f) return false
        // no 8 x 8 block may change visibly (a small moving mouth is still motion)
        val bw = a.w / 8; val bh = a.h / 8
        for (by in 0 until bh) for (bx in 0 until bw) {
            var s = 0
            for (y in 0 until 8) for (x in 0 until 8) { val i = (by * 8 + y) * a.w + bx * 8 + x; s += kotlin.math.abs(a.p[i] - b.p[i]) }
            if (s > 8 * 64) return false
        }
        return true
    }

    /** Key frames for slow motion: the first frame of each drawing, and the last one of a long hold. */
    fun keys(): IntArray {
        keyList?.let { return it }
        analyse()
        // a pause only when a drawing stays ~1/3 s (anime drawn on threes / fours moves on: no stall then a jump)
        val maxHold = maxOf(4, (src.fps * 0.3).roundToInt())
        val out = ArrayList<Int>()
        var runStart = 0
        for (i in 0 until n) {
            val dupPrev = i > 0 && hold[i - 1]
            if (!dupPrev) { out += i; runStart = i; continue }
            val endOfRun = i == n - 1 || !hold[i]
            if (endOfRun && i - runStart >= maxHold) out += i
            else if (i == n - 1) out += i
        }
        return out.distinct().toIntArray().also { keyList = it }
    }
    private var keyList: IntArray? = null

    /**
     * Key frames [a] -> [b] that don't line up are a scene cut only when the change stands far above the changes of
     * the two key pairs before and after it (a cut is one jump in a calm stretch; fast action and a camera sliding
     * past something near change as much on every drawing), or when the colours change wholesale. Without this,
     * fast anime action got real frames instead of in-betweens: a stall, then a jump.
     */
    private fun shotChange(a: Int, b: Int, pa: Plane, pb: Plane): Boolean {
        if (Motion.histDiff(pa, pb) > 0.45f) return true
        val ks = keys()
        val i = ks.indexOf(a)
        if (i < 0 || i + 1 >= ks.size || ks[i + 1] != b) return true
        var around = 0f
        for (j in intArrayOf(i - 2, i - 1, i + 1, i + 2)) {
            if (j < 0 || j + 1 >= ks.size) continue
            around = maxOf(around, Motion.diff(plane(ks[j]), plane(ks[j + 1])))
        }
        return Motion.diff(pa, pb) > 1.8f * around
    }

    /** Motion a -> b, b -> a and whether a cut lies between them (cached for every try). */
    private fun flow(a: Int, b: Int): Triple<Flow, Flow, Boolean> = flows.getOrPut(a.toLong() * 1_000_000 + b) {
        val pa = plane(a); val pb = plane(b)
        val f = Motion.estimate(pa, pb)
        val cut = gap(a, b) || (Motion.isCut(pa, pb, f) && shotChange(a, b, pa, pb))
        Triple(f, if (cut) f else Motion.estimate(pb, pa), cut)
    }

    /** Frames were deleted somewhere between [a] and [b]. */
    private fun gap(a: Int, b: Int) = (a + 1..b).any { src.gapBefore(it) }

    /**
     * Output frames and their rate. Slow motion, or a picked frame rate above what the video has, makes in-betweens
     * (smooth); otherwise real frames are picked.
     */
    fun timeline(fpsCap: Int, interpolate: Boolean): Pair<List<Pick>, Double> {
        val speed = opts.speed.toDouble()
        val rate = src.fps * speed                      // source frames per output second
        val slow = interpolate && (speed < 0.999 || (opts.fps > 0 && rate < fpsCap * 0.95))
        val fps = if (slow) fpsCap.toDouble() else {
            // fast / normal: take every m-th frame when that keeps the rate near the cap (even steps, no judder)
            val m = ceil(rate / fpsCap - 1e-6).toInt().coerceAtLeast(1)
            val even = rate / m
            if (even >= 0.8 * fpsCap || m == 1) minOf(even, fpsCap.toDouble()) else fpsCap.toDouble()
        }
        // a perfect loop's last frame is where it wraps to (the start again): not shown, only drawn towards
        val shown = if (src is LoopFrames) n - 1 else n
        val duration = shown / rate
        val count = maxOf(1, (duration * fps).roundToInt())
        val keys = if (slow) keys() else IntArray(0)
        val picks = ArrayList<Pick>(count)
        var j = 0
        for (k in 0 until count) {
            val sp = k * rate / fps
            if (!slow) { picks += Pick(floor(sp + 1e-6).toInt().coerceIn(0, shown - 1)); continue }
            while (j + 1 < keys.size && keys[j + 1] <= sp + 1e-6) j++
            if (j + 1 >= keys.size) { picks += Pick(keys.last()); continue }
            val a = keys[j]; val b = keys[j + 1]
            val t = ((sp - a) / (b - a)).toFloat()
            picks += when {
                t < 0.03f -> Pick(a)
                t > 0.97f -> Pick(b)
                else -> Pick(a, b, t)
            }
        }
        return (if (opts.pingPong) pingPong(picks) else picks) to fps
    }

    /**
     * Make the GIF, trying smaller settings until it fits the chosen size: first a little more "unchanged" tolerance,
     * then a smaller picture (down to 3/4), then fewer frames per second (down to 15), then smaller again, then 10 fps.
     * A frame rate the user picked is kept until nothing else is left. Long GIFs start from a size guessed from a few
     * stretches of the timeline, so they don't need many slow tries.
     */
    fun make(): GifResult {
        val size = opts.size
        val fixed = opts.fps > 0
        val keep = size.keepsPicture
        var long = size.longFor(src.width, src.height)
        var fpsCap = if (fixed) opts.fps else size.fps
        var colours = 256
        var threshold = 6
        var minLong = if (keep) long else minOf(long, (size.maxWidth * 0.75).toInt())
        val target = size.maxBytes * 0.9
        guess(GifParams(long, fpsCap, colours, threshold))?.let { first ->
            var est = first
            if (est <= target) return@let
            if (est > target * 1.25) threshold = 10
            if (!fixed && est > target / 0.45) {
                // far too big: fewer frames first (down to 15 fps), the picture shrinks for the rest
                val f = maxOf(if (keep) 20 else 15, (fpsCap * sqrt(target / est / 0.45)).toInt())
                est *= f.toDouble() / fpsCap; fpsCap = f
            }
            if (keep) return@let
            // the file shrinks slower than the picture (detail packs closer), so guess again at the new size and
            // correct by the slope the two guesses show
            val l1 = (long * Math.pow(target / est, 1 / 1.6)).toInt().coerceIn(minOf(200, long), long)
            val est1 = guess(GifParams(l1, fpsCap, colours, threshold)) ?: est
            val k = if (l1 < long) (Math.log(est / est1) / Math.log(long.toDouble() / l1)).coerceIn(0.8, 2.4) else 1.6
            long = (l1 * Math.pow(target / est1, 1 / k)).toInt().coerceIn(minOf(200, long), long)
            minLong = minOf(minLong, long)
        }
        var last: GifResult? = null
        try {
        for (tryNo in 1..10) {
            last?.file?.delete(); last = null   // a try that was too big: only its size is needed now
            val r = encodeSafe(GifParams(long, fpsCap, colours, threshold), tryNo)
            last = r
            if (r.size <= size.maxBytes) return r
            val ratio = size.maxBytes.toDouble() / r.size
            when {
                (ratio > 0.8 || keep) && threshold < 10 -> threshold = 10
                (ratio > 0.9 || keep) && colours > 160 -> colours = 160
                long > minLong -> long = maxOf(minLong, (long * sqrt(ratio) * 0.97).toInt())
                // 480p / 720p: the picture and at least 20 fps stay (smooth), the file may end up over the target
                keep && !fixed && fpsCap > 20 -> fpsCap = maxOf(20, (fpsCap * ratio * 0.97).toInt())
                keep -> return r
                !fixed && fpsCap > 15 -> fpsCap = maxOf(15, (fpsCap * ratio * 0.97).toInt())
                long > 200 -> long = maxOf(200, (long * sqrt(ratio) * 0.95).toInt())
                !fixed && fpsCap > 10 -> fpsCap = 10
                colours > 64 -> colours = 64
                fpsCap > 10 -> fpsCap = maxOf(10, (fpsCap * ratio * 0.97).toInt())   // the size limit wins in the end
                else -> return r
            }
        }
        return last!!
        } catch (e: Throwable) { last?.file?.delete(); throw e }
    }

    /**
     * Rough file size for [p] from ten short stretches of the timeline (null for short GIFs, where trying is quick):
     * the first frame of a stretch costs a whole picture, the rest only what changes.
     */
    fun guess(p: GifParams): Double? {
        val (dw, dh) = dims(p.long)
        val (picks, _) = timeline(p.fpsCap, p.interpolate)
        val len = 6
        if (picks.size < 150) return null
        progress("Sizing it up", 0f)
        val frame = scaler(dw, dh)
        val pal = palette(frame, p.colours, dw, dh)
        var whole = 0.0; var change = 0.0
        val runs = 10
        for (r in 0 until runs) {
            val start = ((picks.size - len) * (r + 0.5) / runs).toInt()
            val one = FrameWriter(dw, dh, pal, p.threshold); val all = FrameWriter(dw, dh, pal, p.threshold)
            for (k in start until start + len) {
                check()
                val idx = quantize(picture(picks[k], frame, dw, dh).first, dw, dh, pal, p.dither)
                if (k == start) one.add(idx, 4)
                all.add(idx, 4)
            }
            val a = one.finish().toDouble(); val b = all.finish().toDouble()
            whole += a; change += (b - a) / (len - 1)
            progress("Sizing it up", (r + 1f) / runs)
        }
        return whole / runs + change / runs * (picks.size - 1)
    }

    /** GIF size for a long side of [long] px (never larger than the source). */
    fun dims(long: Int): Pair<Int, Int> {
        val scale = minOf(1.0, long.toDouble() / maxOf(src.width, src.height))
        if (scale >= 1.0) return src.width to src.height
        val dw = maxOf(2, (src.width * scale).roundToInt()); val dh = maxOf(2, (src.height * scale).roundToInt())
        return dw to dh
    }

    /** Frames of the last try, kept so a try that only changes the "unchanged" tolerance doesn't redo them. */
    private class Made(val key: List<Any>, val pal: Palette, val frames: List<ByteArray>, val inBetweens: Int, val fallbacks: Int)
    private var lastMade: Made? = null

    /**
     * Set after running out of memory: finished frames are no longer kept between tries (each try makes its frames
     * again, slower but within the heap).
     */
    var lowMemory = false; private set

    /** Bytes of finished frames that may be kept: a fifth of the heap (40 MB of the PC app's 200 MB). */
    private fun keepBudget() = Runtime.getRuntime().maxMemory() / 5

    /** [encode]; out of memory = drop what is kept, make this try again keeping nothing. */
    fun encodeSafe(p: GifParams, tryNo: Int = 1): GifResult = try { encode(p, tryNo) } catch (e: OutOfMemoryError) {
        if (lowMemory) throw e
        lowMemory = true; freeMemory()
        encode(p, tryNo)
    }

    /** Frees everything kept for later tries (the analysis that is cheap to redo, the last try's frames). */
    fun freeMemory() { lastMade = null; planes.clear(); flows.clear(); System.gc() }

    /** One encode with fixed settings. */
    fun encode(p: GifParams, tryNo: Int = 1): GifResult {
        val (dw, dh) = dims(p.long)
        val (picks, fps) = timeline(p.fpsCap, p.interpolate)
        val delays = delays(picks.size, fps)
        val label = if (tryNo == 1) "Making the GIF" else "Making it smaller (try $tryNo)"
        val key = listOf(dw, dh, p.fpsCap, p.colours, p.dither, p.interpolate)
        lastMade?.takeIf { it.key == key }?.let { m ->
            progress(label, 0.9f)
            val file = newFile()
            try {
                val out = FrameWriter(dw, dh, m.pal, p.threshold, file)
                for ((k, f) in m.frames.withIndex()) out.add(f, delays[k])
                out.finish()
                return GifResult(file, dw, dh, out.written, delays.sum() * 10L, fps, p, tryNo, m.inBetweens, m.fallbacks)
            } catch (e: Throwable) { file.delete(); throw e }
        }
        lastMade = null

        val frame = scaler(dw, dh)
        val pal = palette(frame, p.colours, dw, dh)

        // forward frames; ping-pong's way back reuses them. All of them are kept for the next try when they fit in ~100 MB.
        val forward = if (opts.pingPong) picks.size / 2 + 1 else picks.size
        val bytes = forward.toLong() * dw * dh
        val keepAll = !lowMemory && bytes <= minOf(100_000_000L, keepBudget())
        val made = HashMap<Pick, ByteArray>()
        val keepMade = !lowMemory && bytes <= minOf(150_000_000L, keepBudget())
        val all = if (keepAll) ArrayList<ByteArray>(picks.size) else null
        val file = newFile()
        try {
        val out = FrameWriter(dw, dh, pal, p.threshold, file)
        var inBetweens = 0; var fallbacks = 0
        for ((k, pk) in picks.withIndex()) {
            check()
            val have = made[pk]
            if (have != null) { out.add(have, delays[k]); all?.add(have); continue }
            val (rgb, mid) = picture(pk, frame, dw, dh)
            if (mid == true) inBetweens++ else if (mid == false) fallbacks++
            val idx = quantize(rgb, dw, dh, pal, p.dither)
            if (opts.pingPong && k < forward && keepMade) made[pk] = idx
            out.add(idx, delays[k]); all?.add(idx)
            progress(label, k.toFloat() / picks.size)
        }
        out.finish()
        if (all != null) lastMade = Made(key, pal, all, inBetweens, fallbacks)
        return GifResult(file, dw, dh, out.written, delays.sum() * 10L, fps, p, tryNo, inBetweens, fallbacks)
        } catch (e: Throwable) { file.delete(); throw e }
    }

    private fun newFile(): java.io.File = java.io.File.createTempFile("gif_try", ".gif", workDir?.apply { mkdirs() })

    /** Real frames at [dw] x [dh] (the last few kept). */
    private fun scaler(dw: Int, dh: Int): (Int) -> IntArray {
        val scaled = LinkedHashMap<Int, IntArray>(16, 0.75f, true)
        return { i ->
            scaled.getOrPut(i) { if (dw == src.width && dh == src.height) src.frame(i) else Resample.resize(src.frame(i), src.width, src.height, dw, dh) }
                .also { while (scaled.size > 6) scaled.remove(scaled.keys.first()) }
        }
    }

    /** One palette for the whole GIF, from up to 16 real frames spread over the range. */
    private fun palette(frame: (Int) -> IntArray, colours: Int, dw: Int, dh: Int): Palette {
        val sampleIdx = (0 until minOf(16, n)).map { (it * (n - 1).toDouble() / maxOf(1, minOf(16, n) - 1)).roundToInt() }.distinct()
        val step = maxOf(1, dw * dh * sampleIdx.size / 400_000)
        return Palette.build(sampleIdx.map { frame(it) }, colours, step)
    }

    /** The picture of one output frame; second = true for an in-between, false when it fell back to a real frame. */
    private fun picture(pk: Pick, frame: (Int) -> IntArray, dw: Int, dh: Int): Pair<IntArray, Boolean?> {
        if (pk.t == 0f || pk.a == pk.b) return frame(pk.a) to null
        val (f, b, cut) = flow(pk.a, pk.b)
        val mid = if (cut) null else Motion.inBetween(frame(pk.a), frame(pk.b), dw, dh, f, b, pk.t)
        return if (mid == null) frame(if (pk.t < 0.5f) pk.a else pk.b) to false else mid to true
    }

    private fun check() { if (cancelled()) throw GifCancelled() }

    companion object {
        /** Forward then back, without showing either end twice in a row. */
        fun pingPong(p: List<Pick>): List<Pick> = if (p.size < 3) p else p + p.subList(1, p.size - 1).reversed()

        /** Delays in 1/100 s that keep the total time right (e.g. 30 fps = 3, 4, 3, 3, 4, 3 ...). */
        fun delays(count: Int, fps: Double): IntArray {
            val step = 100.0 / fps
            return IntArray(count) { k -> maxOf(2, ((k + 1) * step).roundToInt() - (k * step).roundToInt()) }
        }

        // interleaved gradient noise: a fixed per-pixel threshold in 0..1, so a still pixel always gets the same colour
        private val NOISE = FloatArray(64 * 64) { i ->
            val x = i % 64; val y = i / 64
            val v = 52.9829189 * ((0.06711056 * x + 0.00583715 * y) % 1.0)
            (v % 1.0).toFloat()
        }

        /**
         * Palette indices for a frame. With [dither] > 0 a pixel that lies between two close palette colours (a soft
         * gradient: blush, glow, sky) takes the second one on a fixed pattern in proportion to how far it lies towards
         * it; a pixel that matches its colour (flat areas) or sits on an edge (colours further apart than [dither])
         * is never touched. So gradients don't band, flat areas don't get noisy, still areas never shimmer.
         */
        fun quantize(rgb: IntArray, w: Int, h: Int, pal: Palette, dither: Float): ByteArray {
            val out = ByteArray(w * h)
            val maxD = dither * dither * 3
            // bands of rows in parallel (the lookup table fills the same value from any thread)
            Par.rows(h) { y0, y1 -> for (y in y0 until y1) {
                val row = (y and 63) * 64
                for (x in 0 until w) {
                    val c = rgb[y * w + x]
                    val r = c shr 16 and 0xFF; val g = c shr 8 and 0xFF; val b = c and 0xFF
                    val c1 = pal.map(r, g, b)
                    var pick = c1
                    if (dither > 0f) {
                        val p1 = pal.rgb[c1]
                        val er = r - (p1 shr 16 and 0xFF); val eg = g - (p1 shr 8 and 0xFF); val eb = b - (p1 and 0xFF)
                        if (er != 0 || eg != 0 || eb != 0) {
                            val c2 = pal.map((r + er).coerceIn(0, 255), (g + eg).coerceIn(0, 255), (b + eb).coerceIn(0, 255))
                            if (c2 != c1) {
                                val p2 = pal.rgb[c2]
                                val dr = (p2 shr 16 and 0xFF) - (p1 shr 16 and 0xFF); val dg = (p2 shr 8 and 0xFF) - (p1 shr 8 and 0xFF); val db = (p2 and 0xFF) - (p1 and 0xFF)
                                val dd = dr * dr + dg * dg + db * db
                                if (dd <= maxD) {
                                    val t = (er * dr + eg * dg + eb * db).toFloat() / dd
                                    if (t > NOISE[row + (x and 63)]) pick = c2
                                }
                            }
                        }
                    }
                    out[y * w + x] = pick.toByte()
                }
            } }
            return out
        }
    }
}

/**
 * Writes frames as they come: each one cropped to the pixels that changed (a pixel whose new colour is within
 * [threshold] of what is already shown counts as unchanged and stays transparent); a frame that changes nothing just
 * lengthens the one before.
 */
class FrameWriter(private val w: Int, private val h: Int, private val pal: Palette, threshold: Int, file: java.io.File? = null) {
    /** Into [file]; without one only the size is counted (size guesses). */
    private val sink = Counted(file?.let { java.io.BufferedOutputStream(java.io.FileOutputStream(it), 1 shl 16) })
    private val gw = GifWriter(sink, w, h).apply { start(pal.rgb) }
    private val tr = pal.transparent
    private val nc = pal.rgb.size
    private val close = BooleanArray(nc * nc).also {
        for (i in 0 until nc) for (j in 0 until nc) {
            val a = pal.rgb[i]; val b = pal.rgb[j]
            it[i * nc + j] = kotlin.math.abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)) <= threshold &&
                kotlin.math.abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)) <= threshold && kotlin.math.abs((a and 0xFF) - (b and 0xFF)) <= threshold
        }
    }
    private val canvas = IntArray(w * h) { -1 }
    private val changed = BooleanArray(w * h)
    private var pend: IntArray? = null       // x, y, w, h of the frame waiting for its delay
    private var pendPx: ByteArray? = null
    private var pendDelay = 0
    var written = 0; private set

    fun add(f: ByteArray, delay: Int) {
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val c = canvas[i]; val v = f[i].toInt() and 0xFF
                val ch = c < 0 || (c != v && !close[c * nc + v])
                changed[i] = ch
                if (ch) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; y1 = y }
            }
        }
        if (x1 < 0) { pendDelay += delay; return }
        val rw = x1 - x0 + 1; val rh = y1 - y0 + 1
        val px = ByteArray(rw * rh)
        for (y in 0 until rh) for (x in 0 until rw) {
            val i = (y0 + y) * w + x0 + x
            if (changed[i]) { px[y * rw + x] = f[i]; canvas[i] = f[i].toInt() and 0xFF } else px[y * rw + x] = tr.toByte()
        }
        flush()
        pend = intArrayOf(x0, y0, rw, rh); pendPx = px; pendDelay = delay
    }

    private fun flush() { pend?.let { gw.frame(it[0], it[1], it[2], it[3], pendPx!!, pendDelay, tr); written++ } }

    /** Ends the GIF; its size in bytes. */
    fun finish(): Long { flush(); pend = null; gw.finish(); sink.close(); return sink.count }

    private class Counted(private val out: java.io.OutputStream?) : java.io.OutputStream() {
        var count = 0L; private set
        override fun write(b: Int) { out?.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out?.write(b, off, len); count += len }
        override fun flush() { out?.flush() }
        override fun close() { out?.close() }
    }
}
