package com.yoruc.mangacracker.ui

import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.onClick
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GifBox
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.yoruc.mangacracker.gif.GIF_FPS
import com.yoruc.mangacracker.gif.GifSize
import com.yoruc.mangacracker.ui.theme.Mc
import com.yoruc.mangacracker.gif.keptFrames
import com.yoruc.mangacracker.video.GifClip
import com.yoruc.mangacracker.video.GifDone
import com.yoruc.mangacracker.video.GifFrames
import com.yoruc.mangacracker.video.clock
import kotlinx.coroutines.Job
import kotlin.math.abs

/** The GIF maker's state while its panel is open: the captured span, the chosen range and settings, the job. */
class GifEdit(val spanStart: Long, val spanEnd: Long) {
    var a by mutableLongStateOf(maxOf(spanStart, spanEnd - GifClip.MAX_RANGE_MS))
    var b by mutableLongStateOf(spanEnd)
    var speed by mutableFloatStateOf(1f)
    var pingPong by mutableStateOf(false)
    /** Ends where the motion comes back to the start (gif/Loop.kt); not with ping-pong. */
    var perfectLoop by mutableStateOf(false)
    /** With perfect loop: the end slides into the start (the join redrawn, not faded). */
    var smoothLoop by mutableStateOf(false)
    /** The picked part plays round and round in the video behind the panel. */
    var previewing by mutableStateOf(false)
    /** The handle under the finger (0 start, 1 end, 2 the whole part, -1 none) and whether it moves in fine steps. */
    var dragging by mutableIntStateOf(-1)
    var fine by mutableStateOf(false)
    var size by mutableStateOf(GifSize.P480)
    /** Frames per second picked (0 = auto: the size's own, lowered when needed to fit). */
    var fps by mutableIntStateOf(0)
    /** One frame of the video in ms (from the player; 24 fps when it doesn't say), for the -1 / +1 frame buttons. */
    var frameMs by mutableLongStateOf(42L)
    var thumbA by mutableStateOf<ImageBitmap?>(null)
    var thumbB by mutableStateOf<ImageBitmap?>(null)
    /** What the maker is doing (null = not working) and how far it is (0..1). */
    var working by mutableStateOf<String?>(null)
    var fraction by mutableFloatStateOf(0f)
    var result by mutableStateOf<GifDone?>(null)
    var job: Job? = null

    /** Seconds the GIF will last (frames deleted in the strip left out). */
    val gifSeconds get() = (strip?.let { s -> keptCount / s.frames.fps } ?: ((b - a) / 1000.0)) / speed * (if (pingPong) 2 else 1)

    // ---- "✂ Frames": the range's frames one by one, delete what you don't want (before, after, in between) ----
    /** The frames read for the strip (null = not read yet). */
    var strip by mutableStateOf<GifFrames?>(null)
    var framesOpen by mutableStateOf(false)
    /** Reading the strip (null = not reading) and what it is doing. */
    var stripLoading by mutableStateOf<Float?>(null)
    var stripStage by mutableStateOf("Getting the clip")
    var stripJob: Job? = null
    /** Strip frames left out of the GIF, undo steps, picked frames, the frame tapped last. */
    var deleted by mutableStateOf<Set<Int>>(emptySet())
    var undo by mutableStateOf<List<Set<Int>>>(emptyList())
    var sel by mutableStateOf<Set<Int>>(emptySet())
    var head by mutableIntStateOf(0)
    /** A short word in the strip's header (e.g. "keep at least one frame"). */
    var note by mutableStateOf<String?>(null)

    /** Where strip frame [i] is in the video (ms). */
    fun stripMs(i: Int): Long = strip?.let { it.startMs + (i * 1000.0 / it.frames.fps).toLong() } ?: a
    /** Strip frames in the picked range that are still in. */
    val keptCount: Int get() = strip?.let { s -> (0 until s.frames.count).count { it !in deleted && stripMs(it) in a until b } } ?: 0
    /** Leaves [these] strip frames out (undo-able); never every frame. */
    fun deleteFrames(these: Set<Int>) {
        val n = strip?.frames?.count ?: return
        val d = these - deleted
        if (d.isEmpty()) return
        val now = deleted + d
        if ((0 until n).all { it in now }) { note = "Keep at least one frame"; return }
        note = null
        undo = undo + listOf(deleted); deleted = now; sel = sel - d
        if (head in now) head = (head + 1 until n).firstOrNull { it !in now } ?: (head downTo 0).firstOrNull { it !in now } ?: head
    }
    fun undoDelete() { val u = undo.lastOrNull() ?: return; deleted = u; undo = undo.dropLast(1); note = null }
    fun restoreAll() { if (deleted.isEmpty()) return; undo = undo + listOf(deleted); deleted = emptySet(); note = null }
    /** A newly read strip (another range): the frames deleted before stay deleted, matched by time. */
    fun useStrip(new: GifFrames) {
        val old = strip
        val n = new.frames.count
        deleted = if (old != null && deleted.isNotEmpty()) {
            val keep = keptFrames(n, new.frames.fps, new.startMs, old.startMs, old.frames.fps, deleted).toHashSet()
            (0 until n).filter { it !in keep }.toSet()
        } else emptySet()
        undo = emptyList(); sel = emptySet(); note = null
        head = (0 until n).firstOrNull { it !in deleted } ?: 0
        strip = new
        old?.frames?.close()
    }
    /** Closing the panel: the strip's frames go. */
    fun release() { stripJob?.cancel(); strip?.frames?.close() }

    /** Moves one end ([which] 0 = start, 1 = end), keeping the range between 0.3 s and [GifClip.MAX_RANGE_MS]. */
    fun move(which: Int, ms: Long) {
        val v = ms.coerceIn(spanStart, spanEnd)
        if (which == 0) {
            a = v.coerceAtMost(b - MIN_RANGE).coerceAtLeast(spanStart)
            if (b - a > GifClip.MAX_RANGE_MS) b = a + GifClip.MAX_RANGE_MS
        } else {
            b = v.coerceAtLeast(a + MIN_RANGE).coerceAtMost(spanEnd)
            if (b - a > GifClip.MAX_RANGE_MS) a = b - GifClip.MAX_RANGE_MS
        }
    }

    /** The whole part moved by [d] ms from where it was ([a0], [b0]), its length kept. */
    fun slide(a0: Long, b0: Long, d: Long) {
        val len = b0 - a0
        val na = (a0 + d).coerceIn(spanStart, maxOf(spanStart, spanEnd - len))
        a = na; b = na + len
    }
    /** The last [ms] of what was captured (0 = all of it, up to the longest a GIF can be). */
    fun last(ms: Long) {
        b = spanEnd
        a = maxOf(spanStart, spanEnd - (if (ms <= 0) GifClip.MAX_RANGE_MS else ms))
        if (b - a < MIN_RANGE) a = maxOf(spanStart, b - MIN_RANGE)
    }

    companion object { const val MIN_RANGE = 300L }
}

val GIF_SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f)

/** "1:02.4" */
fun tenths(ms: Long) = "${clock(ms / 1000)}.${(ms % 1000) / 100}"

/** "1:02.43": fine enough to see a one-frame step. */
fun hundredths(ms: Long) = "${clock(ms / 1000)}.${"%02d".format((ms % 1000) / 10)}"

private fun secs(s: Double) = if (s < 10) String.format("%.1f s", s) else "${s.toInt()} s"

/** Red dot + running time while the GIF button is capturing. */
@Composable
fun GifRecBadge(elapsedMs: Long, modifier: Modifier = Modifier) {
    Row(modifier.clip(RoundedCornerShape(50)).background(Color(0xCC000000)).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(Color(0xFFFF3B3B)))
        Spacer(Modifier.width(8.dp))
        Text("GIF  ${clock(elapsedMs / 1000)} / ${clock(GifClip.MAX_CAPTURE_MS / 1000)}", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text("   tap GIF to stop", color = Color(0xB3FFFFFF), fontSize = 12.sp)
    }
}

/**
 * The GIF panel inside the player (not a pop-up): pick the range over the captured span (the video behind shows the
 * frame under the handle being dragged; small pictures show both ends), speed, ping-pong and size, then Make GIF;
 * progress here; then the finished GIF playing with its size, Save and Share.
 */
@Composable
fun GifPanel(
    g: GifEdit, modifier: Modifier = Modifier,
    onPreview: (ms: Long, exact: Boolean, which: Int) -> Unit, onMake: () -> Unit, onCancelMake: () -> Unit,
    onSave: () -> Unit, onShare: () -> Unit, onClose: () -> Unit,
    onFrames: () -> Unit = {}, onCancelFrames: () -> Unit = {},
) {
    val panelScope = rememberCoroutineScope()
    // after a jump of both ends: the end's small picture first, then (a moment later) the start's
    fun settle(then: () -> Unit) { panelScope.launch { delay(700); if (g.dragging < 0 && !g.previewing) then() } }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(Mc.Card.copy(alpha = 0.95f))
        .padding(horizontal = 16.dp, vertical = 8.dp)) {
        // header
        val res0 = g.result
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.GifBox, null, tint = Mc.Blue, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(6.dp))
            Text("Make a GIF", color = Mc.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.width(14.dp))
            Text("${secs((g.b - g.a) / 1000.0)} picked  →  GIF ${secs(g.gifSeconds)}" + (if (g.speed != 1f) "  (${speedText(g.speed)})" else "") +
                (if (g.strip != null && g.deleted.isNotEmpty()) "  · ${g.deleted.size} frames deleted" else ""),
                color = Mc.Text2, fontSize = 13.sp, maxLines = 1)
            Text(if (g.fine) "   fine steps" else if (res0 == null && g.working == null && !g.framesOpen) "   drag an end or the middle · finger away from the bar = fine steps" else "",
                color = if (g.fine) Mc.Pink else Mc.Text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close GIF maker", tint = Mc.Text2) }
        }
        val res = g.result
        val work = g.working
        when {
            work != null -> Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$work…", color = Mc.Text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Spacer(Modifier.width(8.dp))
                    Text("${(g.fraction * 100).toInt()}%", color = Mc.Text3, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Chip("Cancel", false, onCancelMake)
                }
                LinearProgressIndicator(progress = { g.fraction.coerceIn(0f, 1f) }, color = Mc.Blue, trackColor = Mc.Line,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(6.dp).clip(RoundedCornerShape(3.dp)))
                Text("${speedText(g.speed)}${if (g.pingPong) " · ping-pong" else ""}${if (g.perfectLoop) (if (g.smoothLoop) " · perfect loop, smooth" else " · perfect loop") else ""} · ${fpsText(g.fps)} · ${g.size.label} (${if (g.size.keepsPicture) "about" else "up to"} ${g.size.maxBytes / 1_000_000} MB)",
                    color = Mc.Text3, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }
            res != null -> Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.height(150.dp).aspectRatio(res.width.toFloat() / res.height).clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
                    AsyncImage(model = res.file, contentDescription = "GIF preview", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
                Column(Modifier.padding(start = 16.dp).weight(1f)) {
                    Text(String.format("%.2f MB", res.bytes / 1_000_000.0), color = Mc.Text, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    Text("${res.width} × ${res.height} · ${secs(res.durationMs / 1000.0)} · ${res.fps.toInt()} fps · loops",
                        color = Mc.Text2, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp, bottom = 12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BigChip(Icons.Rounded.Download, "Save", Mc.Blue, onSave)
                        BigChip(Icons.Rounded.Share, "Share", Mc.Card2, onShare)
                        BigChip(Icons.Rounded.Edit, "Change", Mc.Card2) { g.result = null }
                    }
                }
            }
            g.framesOpen -> GifFramesView(g, onShow = { onPreview(it, true, 2) }, onMake = onMake, onCancel = onCancelFrames)
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    EndPick(g, 0, onPreview)
                    RangeBar(g, onPreview, Modifier.weight(1f).padding(horizontal = 10.dp))
                    EndPick(g, 1, onPreview)
                }
                Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Speed", color = Mc.Text3, fontSize = 12.sp, modifier = Modifier.width(44.dp))
                    GIF_SPEEDS.forEach { s -> Chip(speedText(s), g.speed == s) { g.speed = s } }
                    Spacer(Modifier.width(10.dp))
                    // the picked part round and round in the video behind: what the GIF will show
                    Chip(if (g.previewing) "■  Stop" else "▶  Play part", g.previewing) { g.previewing = !g.previewing }
                    Spacer(Modifier.width(10.dp))
                    Text("Keep the last", color = Mc.Text3, fontSize = 12.sp)
                    for (sec in listOf(2, 3, 5)) if (g.spanEnd - g.spanStart > sec * 1000L) Chip("$sec s", g.b == g.spanEnd && g.b - g.a == sec * 1000L) {
                        g.previewing = false; g.last(sec * 1000L); onPreview(g.b, true, 1); settle { onPreview(g.a, true, 0) }
                    }
                    Chip("All", g.a == g.spanStart && g.b == g.spanEnd) { g.previewing = false; g.last(0); g.a = maxOf(g.spanStart, g.b - GifClip.MAX_RANGE_MS); onPreview(g.b, true, 1); settle { onPreview(g.a, true, 0) } }
                }
                Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("FPS", color = Mc.Text3, fontSize = 12.sp, modifier = Modifier.width(44.dp))
                    GIF_FPS.forEach { f -> Chip(if (f == 0) "Auto" else "$f", g.fps == f) { g.fps = f } }
                    Spacer(Modifier.width(10.dp))
                    Chip("⇄  Ping-pong", g.pingPong) { g.pingPong = !g.pingPong; if (g.pingPong) { g.perfectLoop = false; g.smoothLoop = false } }
                    Chip("∞  Perfect loop", g.perfectLoop && !g.smoothLoop) { g.perfectLoop = !(g.perfectLoop && !g.smoothLoop); g.smoothLoop = false; if (g.perfectLoop) g.pingPong = false }
                    Chip("∞  Loop + smooth", g.perfectLoop && g.smoothLoop) { val on = !(g.perfectLoop && g.smoothLoop); g.perfectLoop = on; g.smoothLoop = on; if (on) g.pingPong = false }
                    Spacer(Modifier.width(10.dp))
                    Text(if (g.fps > 30) "extra frames made in between: smooth" else if (g.fps == 0) "fits the size" else "", color = Mc.Text3, fontSize = 12.sp)
                }
                Row(Modifier.padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Size", color = Mc.Text3, fontSize = 12.sp, modifier = Modifier.width(44.dp))
                    GifSize.entries.forEach { s -> Chip(sizeText(s), g.size == s) { g.size = s } }
                    Spacer(Modifier.weight(1f))
                    // every frame one by one: delete the ones before / after / in between
                    BigChip(Icons.Rounded.ContentCut, if (g.strip != null && g.deleted.isNotEmpty()) "Frames (${g.deleted.size} out)" else "Frames", Mc.Card2, onFrames)
                    Spacer(Modifier.width(10.dp))
                    BigChip(Icons.Rounded.GifBox, "Make GIF", Mc.Blue, onMake)
                }
            }
        }
    }
}

fun fpsText(f: Int) = if (f == 0) "auto fps" else "$f fps"

fun speedText(s: Float) = (if (s % 1f == 0f) s.toInt().toString() else s.toString().trimEnd('0')) + "×"

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(text, color = if (selected) Mc.Bg else Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (selected) Mc.Blue else Mc.Card2).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp))
}

@Composable
private fun BigChip(icon: ImageVector, text: String, bg: Color, onClick: () -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(50)).background(bg).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val fg = if (bg == Mc.Blue) Mc.Bg else Color.White
        Icon(icon, null, tint = fg, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, color = fg, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * One end of the range: its picture and time, and -1 / +1 frame buttons to land on the exact frame (the player shows it
 * and the picture follows).
 */
@Composable
private fun EndPick(g: GifEdit, which: Int, onPreview: (Long, Boolean, Int) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Thumb(if (which == 0) g.thumbA else g.thumbB, (if (which == 0) "Start " else "End ") + hundredths(if (which == 0) g.a else g.b))
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (d in listOf(-1, 1)) {
                HoldBtn(if (d < 0) "‹ −1" else "+1 ›", (if (which == 0) "Start" else "End") + (if (d < 0) " one frame back" else " one frame on"),
                    onStep = { g.previewing = false; g.move(which, (if (which == 0) g.a else g.b) + d * g.frameMs); onPreview(if (which == 0) g.a else g.b, false, which) },
                    onDone = { onPreview(if (which == 0) g.a else g.b, true, which) })
            }
        }
    }
}

@Composable
private fun Thumb(img: ImageBitmap?, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(6.dp)).background(Mc.Card2)) {
            if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Text(label, color = Mc.Text2, fontSize = 11.5.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

/** The captured span with the chosen range. A handle moves with the finger from where it is (it never jumps to the
 *  touch); dragging between the handles slides the whole part; with the finger pulled away from the bar the same
 *  drag moves a fifth as far, for the exact frame. A tap outside the part brings the nearer end there. */
@Composable
private fun RangeBar(g: GifEdit, onPreview: (Long, Boolean, Int) -> Unit, modifier: Modifier) {
    val preview by rememberUpdatedState(onPreview)
    val scope = rememberCoroutineScope()
    BoxWithConstraints(modifier.height(64.dp).semantics { contentDescription = "GIF range" }.pointerInput(g) {
        awaitEachGesture {
            val down = awaitFirstDown()
            g.previewing = false
            val span = (g.spanEnd - g.spanStart).coerceAtLeast(1)
            val pad = 16.dp.toPx(); val w = size.width - 2 * pad
            fun ms(x: Float) = g.spanStart + ((x - pad) / w * span).toLong()
            fun px(t: Long) = pad + (t - g.spanStart).toFloat() / span * w
            val x0 = down.position.x; val xa = px(g.a); val xb = px(g.b); val grab = 30.dp.toPx()
            val near = abs(x0 - xa) <= grab || abs(x0 - xb) <= grab
            // 0 = the start, 1 = the end, 2 = the whole part
            val which = when {
                near -> if (abs(x0 - xa) <= abs(x0 - xb)) 0 else 1
                x0 > xa && x0 < xb -> 2
                else -> if (x0 < xa) 0 else 1
            }
            down.consume()
            val a0 = g.a; val b0 = g.b
            var moved = 0f; var lastX = x0; var far = 0f
            g.dragging = which
            while (true) {
                val ev = awaitPointerEvent()
                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                if (!c.pressed) { c.consume(); break }
                val fine = abs(c.position.y - size.height / 2f) > 60.dp.toPx()
                g.fine = fine
                moved += (c.position.x - lastX) / w * span * (if (fine) 0.2f else 1f)
                far = maxOf(far, abs(c.position.x - x0))
                lastX = c.position.x
                if (far > viewConfiguration.touchSlop) {
                    when (which) { 0 -> g.move(0, a0 + moved.toLong()); 1 -> g.move(1, b0 + moved.toLong()); else -> g.slide(a0, b0, moved.toLong()) }
                    preview(if (which == 1) g.b else g.a, false, which)
                }
                c.consume()
            }
            g.dragging = -1; g.fine = false
            // a plain tap outside the part: the nearer end goes there
            if (far <= viewConfiguration.touchSlop && !near && which != 2) g.move(which, ms(x0))
            if (which == 2) {
                // both small pictures follow: the end first, then back to the start
                preview(g.b, true, 1)
                scope.launch { delay(700); if (g.dragging < 0 && !g.previewing) preview(g.a, true, 0) }
            } else preview(if (which == 0) g.a else g.b, true, which)
        }
    }) {
        Canvas(Modifier.fillMaxSize()) {
            val pad = 16.dp.toPx(); val w = size.width - 2 * pad
            val span = (g.spanEnd - g.spanStart).coerceAtLeast(1).toFloat()
            val xa = pad + (g.a - g.spanStart) / span * w; val xb = pad + (g.b - g.spanStart) / span * w
            val top = size.height * 0.2f; val h = size.height * 0.6f
            drawRoundRect(Color(0x26FFFFFF), Offset(pad, top), Size(w, h), CornerRadius(8.dp.toPx()))
            // one tick a second
            val secs = (span / 1000).toInt()
            if (secs in 1..60) for (s in 1..secs) {
                val x = pad + (s * 1000f) / span * w
                drawLine(Color(0x33FFFFFF), Offset(x, top + h * 0.3f), Offset(x, top + h * 0.7f), 1.dp.toPx())
            }
            drawRoundRect(Mc.Blue.copy(alpha = if (g.dragging == 2) 0.38f else 0.22f), Offset(xa, top), Size(xb - xa, h))
            drawRoundRect(Mc.Blue, Offset(xa, top), Size(xb - xa, h), style = Stroke(2.dp.toPx()))
            listOf(xa, xb).forEachIndexed { i, x ->
                // the handle held is wider and takes the look's second colour
                val held = g.dragging == i
                val hw = (if (held) 12 else 9).dp.toPx()
                drawRoundRect(if (held) Mc.Pink else Mc.Blue, Offset(x - hw, 0f), Size(hw * 2, size.height), CornerRadius(hw))
                drawLine(Mc.Bg, Offset(x - 2.5f.dp.toPx(), size.height * 0.35f), Offset(x - 2.5f.dp.toPx(), size.height * 0.65f), 2.dp.toPx())
                drawLine(Mc.Bg, Offset(x + 2.5f.dp.toPx(), size.height * 0.35f), Offset(x + 2.5f.dp.toPx(), size.height * 0.65f), 2.dp.toPx())
            }
        }
    }
}

/** A step button: one step a tap; held down it keeps stepping, faster after a moment. [onDone] when the finger lifts. */
@Composable
private fun HoldBtn(text: String, desc: String, onStep: () -> Unit, onDone: () -> Unit) {
    val step by rememberUpdatedState(onStep)
    val done by rememberUpdatedState(onDone)
    Text(text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(Mc.Card2)
            .semantics { contentDescription = desc; onClick { step(); done(); true } }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    step()
                    var wait = 380L
                    while (withTimeoutOrNull(wait) { waitForUpOrCancellation(); true } == null) { step(); wait = if (wait > 200) 110L else maxOf(45L, wait - 8) }
                    done()
                }
            }
            .padding(horizontal = 13.dp, vertical = 9.dp))
}

/** A size chip: "480p · ~20 MB" (the picture is kept, the file about that), "Small · 5 MB". */
private fun sizeText(s: GifSize) = "${s.label} · ${if (s.keepsPicture) "~" else ""}${s.maxBytes / 1_000_000} MB"
