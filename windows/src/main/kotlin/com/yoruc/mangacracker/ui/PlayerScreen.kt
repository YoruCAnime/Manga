package com.yoruc.mangacracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ClosedCaptionDisabled
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOn
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sun.jna.Native
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.core.SourceException
import com.yoruc.mangacracker.platform.Desktop
import com.yoruc.mangacracker.platform.Mpv
import com.yoruc.mangacracker.platform.StreamProxy
import com.yoruc.mangacracker.ui.theme.Mc
import com.yoruc.mangacracker.video.VideoDetails
import com.yoruc.mangacracker.video.VideoDownloads
import com.yoruc.mangacracker.video.VideoRef
import com.yoruc.mangacracker.video.VideoRepo
import com.yoruc.mangacracker.video.VideoSafety
import com.yoruc.mangacracker.video.VideoSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Same as the phone: the episode, its details and stream, the episode list (downloaded videos play from the disk). */
class PlayerVM(startKey: String) : ViewModel() {
    var ref by mutableStateOf(VideoRepo.refs[startKey]); private set
    val src = ref?.let { VideoSources.byId(it.source) }
    var details by mutableStateOf<VideoDetails?>(null); private set
    var error by mutableStateOf<Throwable?>(null); private set

    init { ref?.let { open(it) } }

    fun open(r: VideoRef) {
        ref = r; error = null; details = null
        VideoRepo.remember(r)
        val s = src ?: return
        viewModelScope.launch {
            try {
                VideoDownloads.offline(r.key)?.let { o ->
                    if (VideoSafety.blocked(o.saved.ref)) throw SourceException("This video is hidden")
                    val online = VideoRepo.details[r.key]
                    if (ref?.key == r.key) details = VideoDetails(online?.ref ?: o.saved.ref, VideoDownloads.stream(o), online?.episodes ?: listOf(o.saved.ref), online?.tags.orEmpty())
                    if (online == null) launch {
                        val d = runCatching { withContext(Dispatchers.IO) { s.details(r) } }.getOrNull() ?: return@launch
                        VideoRepo.details[r.key] = d
                        if (ref?.key == r.key) details = details?.copy(episodes = d.episodes, tags = d.tags)
                    }
                    return@launch
                }
                val d = VideoRepo.details[r.key] ?: withContext(Dispatchers.IO) { s.details(r) }
                VideoRepo.details[r.key] = d
                withContext(Dispatchers.IO) { s.beforePlay() }
                if (ref?.key == r.key) details = d
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                error = e
            }
        }
    }

    fun neighbour(step: Int): VideoRef? {
        val d = details ?: return null
        val i = d.episodes.indexOfFirst { it.id == d.ref.id }
        return if (i < 0) null else d.episodes.getOrNull(i + step)
    }
}

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

/** The seek bar's hover picture: the frame reader of the video on show and the small window. */
private class HoverState {
    var key = ""
    var preview: com.yoruc.mangacracker.platform.SeekPreview? = null
    var win: com.yoruc.mangacracker.platform.HoverWindow? = null
    @Volatile var bucket = -1
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/**
 * The video player (Windows): mpv draws the video in a panel; the controls sit under it (a native video panel can't
 * have app controls on top). Keys: Space / K play-pause, ← → 1 s (keeps playing), [ ] one frame back / forward
 * (pauses), J / L 10 s, ↑ ↓ volume, M mute, F / F11 full screen, N / P next / previous episode, R record, G GIF
 * editor. Streams go through [StreamProxy], downloads play from the disk.
 */
@Composable
fun PlayerScreen(nav: Nav, key: String) {
    val vm: PlayerVM = viewModel(key = "player-$key") { PlayerVM(key) }
    // the next episode plays on the same screen: an open tab goes with it
    androidx.compose.runtime.LaunchedEffect(vm.details?.ref?.key) { vm.details?.ref?.let { com.yoruc.mangacracker.core.Tabs.noteVideo(it) } }
    val settings by Repo.settings.collectAsState()
    var player by remember { mutableStateOf<Mpv.Player?>(null) }
    var pos by remember { mutableDoubleStateOf(0.0) }
    var dur by remember { mutableDoubleStateOf(0.0) }
    var cached by remember { mutableDoubleStateOf(0.0) }
    var paused by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var volume by remember { mutableFloatStateOf(Repo.settings.value.videoVolume) }
    var muted by remember { mutableStateOf(Repo.settings.value.videoMuted) }
    var speed by remember { mutableFloatStateOf(1f) }
    // no Auto (it took whatever stream the site listed first): Best = the highest there is, or a size picked
    var quality by remember { mutableStateOf(Repo.settings.value.videoQuality.let { if (it == 0) -1 else it }) }
    var subsOn by remember { mutableStateOf(Repo.settings.value.videoSubtitles) }
    /** Loop: the video starts again at its end (no next episode); stays on for the next videos until switched off */
    var looping by remember { mutableStateOf(false) }
    var loadedKey by remember { mutableStateOf<String?>(null) }
    var scrubbing by remember { mutableStateOf(false) }
    /**
     * A site that refuses or drops the connection a jump needs makes mpv say "the end" (it lands on the last second,
     * paused). [0] = where the viewer really is (the clock while it plays, a jump's target), [1] = false ends in a
     * row, [2] = when the last one was (ms), [3] = 1 if the viewer had paused, [4] = ticks without a file open, [5] = ticks the clock
     * has been somewhere else (a loop's new round: taken over after 2 s).
     */
    val jump = remember { DoubleArray(6) }
    var fav by remember(vm.ref?.key) { mutableStateOf(vm.ref?.let { VideoRepo.isFav(it.key) } ?: false) }
    /** the stream's own sizes (HLS variants), tallest first; empty = one size (MP4) */
    var heights by remember { mutableStateOf<List<Int>>(emptyList()) }
    /** Record: where the clip starts (null = not recording); the clip being saved (0..1) */
    var recStart by remember { mutableStateOf<Double?>(null) }
    var saving by remember { mutableStateOf<Float?>(null) }
    /** GIF: same two presses; the size it must fit; what the GIF maker is doing */
    /** the GIF editor is open at this spot (it takes the video's place) */
    var gifAt by remember { mutableStateOf<Double?>(null) }
    var gifSrc by remember { mutableStateOf<GifSource?>(null) }
    /** picture: saturation / contrast, -100..100, remembered */
    var saturation by remember { mutableStateOf(Repo.settings.value.videoSaturation) }
    var contrast by remember { mutableStateOf(Repo.settings.value.videoContrast) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val keys = remember { FocusRequester() }
    val canvas = remember {
        java.awt.Canvas().apply {
            background = java.awt.Color.BLACK
            isFocusable = false
            addMouseListener(object : java.awt.event.MouseAdapter() {
                override fun mousePressed(e: java.awt.event.MouseEvent) { runCatching { keys.requestFocus() } }
            })
        }
    }
    var subsJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // the seek bar's place in the window (px) and its hover picture (made on the first hover, one per video)
    var barBox by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    val hover = remember { HoverState() }
    val density = androidx.compose.ui.platform.LocalDensity.current.density

    if (!Mpv.available) {
        Column(Modifier.fillMaxSize().background(Mc.Bg).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("The video player needs mpv (libmpv-2.dll), which wasn't found next to the app.", color = Mc.Text)
            Text("Back", color = Mc.Blue, modifier = Modifier.clickable { nav.back() })
        }
        return
    }

    // the player is made once the panel has a native window
    LaunchedEffect(Unit) {
        while (!canvas.isDisplayable) delay(50)
        runCatching { Mpv.Player(Native.getComponentID(canvas)) }
            .onSuccess { player = it; if (com.yoruc.mangacracker.music.Music.ready) com.yoruc.mangacracker.music.Music.player.pause() }
            .onFailure { Desktop.toast("The video player couldn't start: ${it.message}"); nav.back() }
    }
    DisposableEffect(Unit) {
        onDispose {
            val p = player
            vm.details?.let { d -> if (dur > 0 && loadedKey == d.ref.key) VideoRepo.save(d.ref, (pos * 1000).toLong(), (dur * 1000).toLong()) }
            Repo.updateSettings { it.copy(videoVolume = volume, videoMuted = muted, videoQuality = quality, videoSubtitles = subsOn) }
            Desktop.scope.launch(Dispatchers.IO) { p?.destroy() }
            hover.preview?.close(); hover.win?.dispose()
            com.yoruc.mangacracker.platform.MemoryKeeper.release()
        }
    }

    // load the episode when its stream is ready (or the quality changes)
    fun load(at: Double? = null) {
        val p = player ?: return
        val d = vm.details ?: return
        val s = d.stream
        StreamProxy.maxHeight = if (quality > 0) quality else 0
        val local = s.url.startsWith("file:")
        val url = if (local) File(java.net.URI(s.url)).path else StreamProxy.url(d.ref.source, s.url, single = s.kind != "hls" && !s.url.substringBefore('?').endsWith(".m3u8"))
        val start = at ?: VideoRepo.state(d.ref.key)?.let { w -> if (w.durationMs > 0 && w.positionMs < w.durationMs - 15_000) w.positionMs / 1000.0 else 0.0 } ?: 0.0
        p.set("hls-bitrate", "max")
        p.set("volume", (volume * 100).toInt().toString())
        p.set("mute", if (muted) "yes" else "no")
        p.set("speed", speed.toString())
        p.set("saturation", saturation.toString())
        p.set("contrast", contrast.toString())
        // a downloaded episode's separate sound; always set, so the last episode's never plays on the next one
        p.set("audio-files", VideoDownloads.offline(d.ref.key)?.let { o -> VideoDownloads.audioFile(o)?.path }.orEmpty())
        val sid = if (at != null) p.getString("sid") else null      // same episode again (quality): same subtitles
        if (at == null) recStart = null
        p.load(url, start)
        // the new file's clock starts from nothing (the old one's position / length must not be saved for it)
        pos = start; dur = 0.0; cached = 0.0
        jump[0] = start; jump[4] = 0.0
        if (at == null) { jump[1] = 0.0; jump[3] = 0.0 }
        loadedKey = d.ref.key
        buffering = true
        // subtitles once the file is open (every load: a reload drops them)
        subsJob?.cancel()
        if (d.stream.subs.isNotEmpty()) subsJob = scope.launch {
            delay(400)   // loadfile is queued: the old file can still answer for a moment
            var waited = 0
            while (p.getDouble("duration") == null && waited < 60_000) { delay(250); waited += 250 }
            d.stream.subs.forEach { sub ->
                val u = if (sub.url.startsWith("file:")) File(java.net.URI(sub.url)).path else StreamProxy.url(d.ref.source, sub.url)
                p.cmd("sub-add", u, "auto", sub.label, sub.lang)
            }
            if (sid != null && sid != "no") p.set("sid", sid)
            p.set("sub-visibility", if (subsOn) "yes" else "no")
        }
    }
    // the sizes this video comes in (for the quality menu)
    LaunchedEffect(vm.details?.ref?.key) {
        heights = emptyList()
        val d = vm.details ?: return@LaunchedEffect
        if (d.stream.kind != "hls" || d.stream.url.startsWith("file:")) return@LaunchedEffect
        val src = VideoSources.byId(d.ref.source) ?: return@LaunchedEffect
        heights = withContext(Dispatchers.IO) {
            runCatching {
                val text = src.playerClient.newCall(com.yoruc.mangacracker.core.Http.request(d.stream.url)).execute().use { it.body?.string().orEmpty() }
                VideoDownloads.variants(text, d.stream.url).map { it.height }.filter { it > 0 }.distinct().sortedDescending()
            }.getOrDefault(emptyList())
        }
    }
    LaunchedEffect(player, vm.details) {
        if (player != null && vm.details != null && loadedKey != vm.details?.ref?.key) load()
    }
    // clock: position, length, pause, buffering; saves the watch spot; next episode at the end
    LaunchedEffect(player) {
        var n = 0
        while (true) {
            delay(250)
            val p = player ?: continue
            if (!scrubbing) pos = p.getDouble("time-pos") ?: pos
            dur = p.getDouble("duration") ?: dur
            cached = p.getDouble("demuxer-cache-time") ?: cached
            paused = p.getString("pause") == "yes"
            buffering = p.getString("paused-for-cache") == "yes" || p.getString("idle-active") == "yes"
            val open = vm.details?.takeIf { it.ref.key == loadedKey }
            val ended = p.getString("eof-reached") == "yes"
            val idle = p.getString("idle-active") == "yes"
            val online = open != null && !open.stream.url.startsWith("file:")
            if (!ended && !idle && dur > 0) {
                // where the viewer is: the clock while it moves on by itself (a jump sets it in seekTo / seekBy)
                val near = kotlin.math.abs(pos - jump[0]) < 3.0
                jump[5] = if (near || scrubbing || buffering) 0.0 else jump[5] + 1
                if (!scrubbing && (near || jump[5] > 8)) {
                    jump[0] = pos
                    if (jump[1] > 0 && !buffering && !paused && System.currentTimeMillis() - jump[2] > 10_000) jump[1] = 0.0
                }
                jump[3] = if (paused) 1.0 else 0.0
            }
            jump[4] = if (idle && open != null) jump[4] + 1 else 0.0
            // not the real end: the site refused / dropped the connection the jump needed (or the file never opened)
            val falseEnd = online && ((ended && dur > 0 && jump[0] < dur - 8) || jump[4] > 24)
            if (falseEnd) {
                val now = System.currentTimeMillis()
                if (now - jump[2] > 2500) {
                    jump[2] = now.toDouble()
                    if (jump[1] < 3) {
                        if (jump[1] == 0.0) Desktop.toast("The site dropped the video at the jump - picking it up again…")
                        jump[1] += 1.0
                        p.set("pause", if (jump[3] == 1.0) "yes" else "no")
                        load(jump[0].coerceAtLeast(0.0))
                    } else if (jump[1] == 3.0) {
                        jump[1] = 4.0
                        Desktop.toast("The site isn't sending this video right now. Jump again, or reopen it in a moment.")
                    }
                }
                continue
            }
            if (++n % 20 == 0 && !paused && dur > 0) open?.let { VideoRepo.save(it.ref, (pos * 1000).toLong(), (dur * 1000).toLong()) }
            if (ended && dur > 0 && open != null) {
                VideoRepo.save(open.ref, (dur * 1000).toLong(), (dur * 1000).toLong())
                val next = vm.neighbour(1)
                if (next != null && loadedKey == vm.details?.ref?.key) { loadedKey = null; vm.open(next) }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { keys.requestFocus() } }

    fun seekBy(s: Double) {
        jump[0] = (jump[0] + s).coerceIn(0.0, if (dur > 0) dur else Double.MAX_VALUE); if (jump[1] > 3) jump[1] = 0.0
        player?.cmd("seek", s.toString(), "relative+exact")
    }
    /** Loop on / off (mpv's loop-file); switched on at the very end, it plays again from the start at once. */
    fun toggleLoop() {
        looping = !looping
        val p = player ?: return
        p.set("loop-file", if (looping) "inf" else "no")
        if (looping && p.getString("eof-reached") == "yes") { jump[0] = 0.0; p.cmd("seek", "0", "absolute"); p.set("pause", "no") }
        Desktop.toast(if (looping) "Loop on: this video plays again from the start when it ends" else "Loop off")
    }
    fun togglePause() { player?.cmd("cycle", "pause") }
    val pauseKey = remember { HeldKey() }
    /** The app's own volume / mute, kept for every video and the next start of the app. */
    fun keepVolume() = Repo.updateSettings { it.copy(videoVolume = volume, videoMuted = muted) }
    fun setVol(v: Float, save: Boolean = true) {
        volume = v.coerceIn(0f, 1f); player?.set("volume", (volume * 100).toInt().toString())
        if (muted && v > 0) { muted = false; player?.set("mute", "no") }
        if (save) keepVolume()
    }
    fun toggleMute() { muted = !muted; player?.set("mute", if (muted) "yes" else "no"); keepVolume() }
    fun snapshot() {
        val d = vm.details ?: return
        val dir = Desktop.snapshots
        val f = Desktop.freeFile(dir, Desktop.clean("${d.ref.title} ${clock((pos * 1000).toLong()).replace(':', '.')}"), "png")
        if (player?.cmd("screenshot-to-file", f.path, "video") == true) Desktop.toast("Snapshot saved to ${dir.path}")
        else Desktop.toast("Couldn't take the snapshot")
    }
    /** ffmpeg's input for this video: the downloaded file, or the site's stream with its cookies / keys. */
    fun ffInput(): List<String>? {
        val d = vm.details ?: return null
        val s = d.stream
        return if (s.url.startsWith("file:")) listOf("-i", File(java.net.URI(s.url)).path) else StreamProxy.ffmpegInput(d.ref.source, s.url, s.kind)
    }
    /** The mouse over the seek bar: the picture at that spot above it (null = gone). */
    fun hoverAt(frac: Float?, xPx: Float) {
        val box = barBox
        val d = vm.details
        val owner = javax.swing.SwingUtilities.getWindowAncestor(canvas)
        if (frac == null || box == null || d == null || owner == null || dur <= 0 || gifAt != null) { hover.win?.hide(); hover.bucket = -1; return }
        val id = d.ref.key + "|" + d.stream.url
        if (hover.key != id) {
            hover.preview?.close()
            hover.preview = d.stream.let { s -> com.yoruc.mangacracker.platform.SeekPreview({ com.yoruc.mangacracker.platform.SeekPreview.smallest(d.ref.source, s.url, s.kind) }, dur, com.yoruc.mangacracker.platform.HoverWindow.GRAB_WIDTH) }
            hover.key = id
        }
        val sp = hover.preview ?: return
        val win = hover.win ?: com.yoruc.mangacracker.platform.HoverWindow(owner).also { hover.win = it }
        val root = (owner as? javax.swing.RootPaneContainer)?.contentPane ?: owner
        val o = runCatching { root.locationOnScreen }.getOrNull() ?: return
        val sec = frac * dur
        val b = sp.bucket(sec)
        val c = sp.cached(b)
        hover.bucket = b
        sp.onFrame = { n, img -> if (n == hover.bucket) win.update(img, true) }
        win.show(o.x + ((box.left + xPx) / density).toInt(), o.y + (box.top / density).toInt(), o.x + (box.left / density).toInt(),
            o.x + (box.right / density).toInt(), c?.first, c?.second == true, clock((sec * 1000).toLong()))
        if (c?.second != true) sp.want(b)
    }
    /** GIF: pauses the video and opens the GIF editor around the current spot. */
    fun gif() {
        val d = vm.details ?: return
        val p = player ?: return
        val input = ffInput() ?: return
        val w = (p.getDouble("width") ?: 0.0).toInt(); val h = (p.getDouble("height") ?: 0.0).toInt()
        if (w <= 0 || h <= 0) { Desktop.toast("Wait until the video plays"); return }
        p.set("pause", "yes")
        gifSrc = GifSource(input, w, h, p.getDouble("container-fps") ?: 24.0, dur, d.ref.title)
        gifAt = pos
    }
    /** Record: first press marks the start, the second cuts start..now into an MP4 (Videos\MangaCracker). */
    fun record() {
        val d = vm.details ?: return
        val from = recStart
        if (saving != null) return
        if (from == null) { recStart = pos; Desktop.toast("Recording… press Record again to stop"); return }
        recStart = null
        val to = pos
        if (to - from < 0.5) { Desktop.toast("Too short to save"); return }
        val input = ffInput() ?: return
        val out = Desktop.freeFile(Desktop.clips, Desktop.clean("${d.ref.title} ${clock((from * 1000).toLong())}-${clock((to * 1000).toLong())}".replace(':', '.')), "mp4")
        saving = 0f
        scope.launch {
            // a downloaded episode with its sound in a file of its own: both go into the clip
            val audio = if (d.stream.url.startsWith("file:")) VideoDownloads.offline(d.ref.key)?.let { VideoDownloads.audioFile(it) } else null
            runCatching { com.yoruc.mangacracker.platform.ClipRecorder.cut(input, from, to, out, audio) { f -> saving = f } }
                .onSuccess { f -> Desktop.toast("Clip saved to ${f.parentFile.path}") }
                .onFailure { if (it !is kotlinx.coroutines.CancellationException) Desktop.toast("Couldn't save the clip: ${it.message}") }
            saving = null
        }
    }

    // test runs: MC_DEMO_GIF=1 opens the GIF editor once the video plays
    if (System.getenv("MC_DEMO_GIF") == "1") LaunchedEffect(player) {
        while (dur <= 0 || pos < 8) delay(500)
        gif()
    }
    // test runs: MC_DEMO_LOOP=1 turns Loop on, jumps to 3 s before the end and notes whether the same video starts again
    // (cache\loop_test.txt)
    if (System.getenv("MC_DEMO_LOOP") == "1") LaunchedEffect(player) {
        while (dur <= 0 || pos < 4) delay(500)
        val key = vm.details?.ref?.key
        toggleLoop()
        jump[0] = dur - 3
        player?.cmd("seek", (dur - 3).toString(), "absolute")
        delay(1500)
        val before = pos
        var lowest = pos
        repeat(40) { delay(250); if (pos < lowest) lowest = pos }
        File(Desktop.ctx.cacheDir, "loop_test.txt").writeText("duration $dur; at ${"%.1f".format(before)} before the end; lowest after ${"%.1f".format(lowest)}; " +
            "now ${"%.1f".format(pos)}; same video ${vm.details?.ref?.key == key}; loop-file ${player?.getString("loop-file")}")
    }
    // test runs: MC_DEMO_HOVER=<0..1> points at that spot of the seek bar once the video plays; what the hover window
    // shows and where it stands go to cache\hover_test.png / .txt
    System.getenv("MC_DEMO_HOVER")?.toFloatOrNull()?.let { f ->
        LaunchedEffect(player) {
            while (dur <= 0 || pos < 4 || barBox == null) delay(500)
            val t0 = System.currentTimeMillis()
            hoverAt(f, barBox!!.width * f)
            var waited = 0
            while (hover.preview?.cached(hover.bucket)?.second != true && waited++ < 100) delay(100)
            delay(300)
            val w = hover.win ?: return@LaunchedEffect
            val dir = Desktop.ctx.cacheDir
            javax.imageio.ImageIO.write(w.snapshot(), "png", File(dir, "hover_test.png"))
            File(dir, "hover_test.txt").writeText("picture after ${System.currentTimeMillis() - t0} ms; window ${w.bounds()}; bar ${barBox}; " +
                "app content at ${runCatching { (javax.swing.SwingUtilities.getWindowAncestor(canvas) as javax.swing.RootPaneContainer).contentPane.locationOnScreen }.getOrNull()}; density $density")
            delay(1500)
            hoverAt(null, 0f)
        }
    }
    Column(
        Modifier.fillMaxSize().background(Color.Black).focusRequester(keys).focusable()
            .onPreviewKeyEvent { e ->
                // play / pause: once a press, however long the key stays down, and its release clicks no button
                if (gifAt == null && (e.key == Key.Spacebar || e.key == Key.K)) { if (pauseKey.press(e)) togglePause(); return@onPreviewKeyEvent true }
                if (e.type != KeyEventType.KeyDown || gifAt != null) return@onPreviewKeyEvent false
                when (e.key) {
                    // 1 s back / forward without pausing; [ ] one frame back / forward (that pauses)
                    Key.DirectionLeft -> seekBy(-1.0)
                    Key.DirectionRight -> seekBy(1.0)
                    Key.LeftBracket -> player?.cmd("frame-back-step")
                    Key.RightBracket -> player?.cmd("frame-step")
                    Key.J -> seekBy(-10.0)
                    Key.L -> seekBy(10.0)
                    Key.R -> record()
                    Key.G -> gif()
                    Key.DirectionUp -> setVol(volume + 0.05f)
                    Key.DirectionDown -> setVol(volume - 0.05f)
                    Key.M -> toggleMute()
                    Key.F -> Desktop.toggleFullscreen()
                    Key.N -> vm.neighbour(1)?.let { loadedKey = null; vm.open(it) }
                    Key.P -> vm.neighbour(-1)?.let { loadedKey = null; vm.open(it) }
                    else -> return@onPreviewKeyEvent false
                }
                true
            }
    ) {
        // top: back, title, favourite
        Row(Modifier.fillMaxWidth().background(Mc.Bg).padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Mc.Text2) }
            // the title opens every episode of the show
            Column(Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).clickable { (vm.details?.ref ?: vm.ref)?.let { nav.videoSeries(it) } }.padding(horizontal = 4.dp, vertical = 2.dp)) {
                Text(vm.details?.ref?.title ?: vm.ref?.title.orEmpty(), color = Mc.Text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                vm.details?.ref?.let { r ->
                    val line = listOfNotNull(r.episode.ifBlank { null }?.let { "Episode $it" }, com.yoruc.mangacracker.video.langName(r.lang).ifEmpty { null },
                        com.yoruc.mangacracker.video.VideoSources.byId(r.source)?.name).joinToString(" · ")
                    if (line.isNotEmpty()) Text(line, color = Mc.Text3, fontSize = 12.sp)
                }
            }
            IconButton(onClick = { vm.ref?.let { fav = VideoRepo.toggleFav(it) } }) {
                Icon(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Favourite", tint = if (fav) Mc.Pink else Mc.Text2)
            }
        }
        // the video
        val editing = gifAt
        val gs = gifSrc
        LaunchedEffect(editing) { canvas.isVisible = editing == null }
        if (editing != null && gs != null) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                GifEditor(gs, editing) { gifAt = null; runCatching { keys.requestFocus() } }
            }
        }
        Box(if (editing != null) Modifier.height(1.dp).fillMaxWidth() else Modifier.weight(1f).fillMaxWidth()) {
            SwingPanel(background = Color.Black, factory = { canvas }, modifier = Modifier.fillMaxSize())
            when {
                vm.error != null -> Text(vm.error?.message ?: "This video can't be played", color = Mc.Orange,
                    modifier = Modifier.align(Alignment.Center).background(Mc.Bg.copy(alpha = 0.80f)).padding(16.dp))
                vm.details == null -> CircularProgressIndicator(color = Mc.Blue, modifier = Modifier.align(Alignment.Center))
            }
        }
        // controls
        if (editing == null) Column(Modifier.fillMaxWidth().background(Mc.Bg).padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(clock((pos * 1000).toLong()), color = Mc.Text2, fontSize = 12.sp, modifier = Modifier.width(56.dp))
                SeekBar(
                    (pos * 1000).toLong(), (dur * 1000).toLong(), ((pos + cached) * 1000).toLong(),
                    Modifier.weight(1f).onGloballyPositioned { barBox = it.boundsInWindow() },
                    onDrag = { scrubbing = it }, onScrub = { pos = it / 1000.0 }, onHover = { f, x -> hoverAt(f, x) },
                    onSeek = { ms -> jump[0] = ms / 1000.0; if (jump[1] > 3) jump[1] = 0.0; player?.cmd("seek", (ms / 1000.0).toString(), "absolute+exact"); pos = ms / 1000.0 },
                )
                Text(clock((dur * 1000).toLong()), color = Mc.Text2, fontSize = 12.sp, modifier = Modifier.width(56.dp).padding(start = 8.dp))
            }
            // left: volume · middle: previous, −1s, play, +1s, next · right: speed, quality, subtitles, snapshot, record,
            // full screen (equal weights on both sides keep the middle group in the middle)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { toggleMute() }) {
                        Icon(if (muted || volume == 0f) Icons.AutoMirrored.Rounded.VolumeOff else if (volume < 0.5f) Icons.AutoMirrored.Rounded.VolumeDown else Icons.AutoMirrored.Rounded.VolumeUp,
                            "Mute", tint = Mc.Text2)
                    }
                    VolumeBar(if (muted) 0f else volume, Modifier.width(110.dp), onChange = { setVol(it, save = false) }, onDone = { keepVolume() })
                    Text("${(volume * 100).toInt()}%", color = Mc.Text3, fontSize = 12.sp, modifier = Modifier.padding(start = 6.dp))
                }
                IconButton(enabled = vm.neighbour(-1) != null, onClick = { vm.neighbour(-1)?.let { loadedKey = null; vm.open(it) } }) {
                    Icon(Icons.Rounded.SkipPrevious, "Previous episode", tint = if (vm.neighbour(-1) != null) Mc.Text else Mc.Text3)
                }
                TextBtn("−1s") { seekBy(-1.0) }
                Box(Modifier.padding(horizontal = 6.dp).size(54.dp).clip(RoundedCornerShape(50)).background(Mc.Blue).clickable { togglePause() }, contentAlignment = Alignment.Center) {
                    if (buffering && !paused && vm.details != null) CircularProgressIndicator(color = Mc.Bg, strokeWidth = 2.dp, modifier = Modifier.size(26.dp))
                    else Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (paused) "Play" else "Pause", tint = Mc.Bg, modifier = Modifier.size(32.dp))
                }
                TextBtn("+1s") { seekBy(1.0) }
                IconButton(enabled = vm.neighbour(1) != null, onClick = { vm.neighbour(1)?.let { loadedKey = null; vm.open(it) } }) {
                    Icon(Icons.Rounded.SkipNext, "Next episode", tint = if (vm.neighbour(1) != null) Mc.Text else Mc.Text3)
                }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    Menu("${if (speed == 1f) "1" else speed.toString().trimEnd('0').trimEnd('.')}×", SPEEDS.map { "${it}×" to { speed = it; player?.set("speed", it.toString()); Unit } })
                    val qs = listOf(-1 to (heights.maxOrNull()?.let { "Best (${it}p)" } ?: "Best")) + heights.map { it to "${it}p" }
                    val label = if (vm.details?.stream?.kind != "hls" && heights.isEmpty()) "Original"
                        else qs.firstOrNull { it.first == quality }?.second ?: "${quality}p"
                    Menu(label, if (heights.isEmpty() && vm.details?.stream?.kind != "hls") listOf("Original" to {})
                        else qs.map { (q, l) -> l to { if (quality != q) { quality = q; load(pos) }; Unit } })
                    PictureMenu(saturation, contrast) { sat, con ->
                        saturation = sat; contrast = con
                        player?.set("saturation", sat.toString()); player?.set("contrast", con.toString())
                        Repo.updateSettings { it.copy(videoSaturation = sat, videoContrast = con) }
                    }
                    IconButton(onClick = { snapshot() }) { Icon(Icons.Rounded.PhotoCamera, "Snapshot", tint = Mc.Text2) }
                    // Record: red while recording (with its length), the saving progress after
                    val rec = recStart
                    Box(Modifier.padding(horizontal = 2.dp).clip(RoundedCornerShape(50)).background(if (rec != null) Color(0xFFE53950) else Mc.Card2)
                        .clickable { record() }.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text(
                            when {
                                saving != null -> "Saving ${((saving ?: 0f) * 100).toInt()}%"
                                rec != null -> "● ${clock(((pos - rec).coerceAtLeast(0.0) * 1000).toLong())}"
                                else -> "● Record"
                            },
                            color = if (rec != null) Color.White else Mc.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Box(Modifier.padding(horizontal = 2.dp).clip(RoundedCornerShape(50)).background(Mc.Card2).clickable { gif() }.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text("GIF", color = Mc.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    IconButton(onClick = { toggleLoop() }) {
                        Icon(if (looping) Icons.Rounded.RepeatOn else Icons.Rounded.Repeat, if (looping) "Loop on" else "Loop", tint = if (looping) Mc.Blue else Mc.Text2)
                    }
                    IconButton(onClick = { subsOn = !subsOn; player?.set("sub-visibility", if (subsOn) "yes" else "no") }) {
                        Icon(if (subsOn) Icons.Rounded.ClosedCaption else Icons.Rounded.ClosedCaptionDisabled, "Subtitles", tint = Mc.Text2)
                    }
                    IconButton(onClick = { Desktop.toggleFullscreen() }) { Icon(Icons.Rounded.Fullscreen, "Full screen", tint = Mc.Text2) }
                }
            }
        }
    }
}

/** Saturation and contrast sliders (mpv's -100..100), with a reset. */
@Composable
private fun PictureMenu(sat: Int, con: Int, onChange: (Int, Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.Tune, "Picture", tint = if (sat != 0 || con != 0) Mc.Blue else Mc.Text2) }
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = Mc.Card) {
            Column(Modifier.width(260.dp).padding(horizontal = 14.dp, vertical = 6.dp)) {
                Text("Saturation  ${if (sat > 0) "+" else ""}$sat", color = Mc.Text, fontSize = 13.sp)
                androidx.compose.material3.Slider(sat.toFloat(), { onChange(it.toInt(), con) }, valueRange = -100f..100f,
                    colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = Mc.Blue, activeTrackColor = Mc.Blue, inactiveTrackColor = Mc.Card2))
                Text("Contrast  ${if (con > 0) "+" else ""}$con", color = Mc.Text, fontSize = 13.sp)
                androidx.compose.material3.Slider(con.toFloat(), { onChange(sat, it.toInt()) }, valueRange = -100f..100f,
                    colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = Mc.Blue, activeTrackColor = Mc.Blue, inactiveTrackColor = Mc.Card2))
                Text("Reset", color = Mc.Blue, fontSize = 13.sp, modifier = Modifier.clickable { onChange(0, 0) }.padding(vertical = 6.dp))
            }
        }
    }
}

@Composable
private fun TextBtn(label: String, onClick: () -> Unit) {
    Box(Modifier.padding(horizontal = 4.dp).clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Text(label, color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Menu(label: String, items: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        Box(Modifier.padding(horizontal = 4.dp).clip(RoundedCornerShape(8.dp)).background(Mc.Card2).clickable { open = true }.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(label, color = Mc.Text, fontSize = 13.sp)
        }
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = Mc.Card) {
            items.forEach { (l, go) -> DropdownMenuItem(text = { Text(l, color = Mc.Text) }, onClick = { open = false; go() }) }
        }
    }
}

