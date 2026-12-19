package com.yoruc.mangacracker

import android.content.Context
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.gif.GifOptions
import com.yoruc.mangacracker.gif.GifSize
import com.yoruc.mangacracker.platform.ClipRecorder
import com.yoruc.mangacracker.platform.StreamProxy
import com.yoruc.mangacracker.video.VideoRepo
import com.yoruc.mangacracker.video.VideoSources
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

/**
 * Live: the heap a GIF takes, made the editor's way (full-HD anime, 236 frames = Exos's 9.4 s on 2026-12-02), at each
 * size. The app runs with 200 MB of heap. -Psources=gifmem (GIFMEM_SIZES=SMALL,BIG; GIFMEM_FPS=0 / 50; GIFMEM_SPEED=1 / 0.5)
 */
class GifMemTest {
    @Test fun peak() = runBlocking {
        if (System.getProperty("sources") != "gifmem") return@runBlocking
        val ctx = Context(File("build/gifmem").apply { mkdirs() })
        Http.init(ctx); Repo.init(ctx); VideoRepo.init(ctx)
        val src = VideoSources.byId("anikoto")!!
        val show = src.search(SearchQuery(text = "Frieren"), 1).items.first { it.title.contains("Frieren", true) }
        val d = src.details(src.series(show).first { it.episode == "1" })
        val input = StreamProxy.ffmpegInput(src.id, d.stream.url, d.stream.kind)
        val rt = Runtime.getRuntime()
        for (name in (System.getenv("GIFMEM_SIZES") ?: "SMALL,BIG").split(',')) {
            val size = GifSize.valueOf(name)
            val fps = System.getenv("GIFMEM_FPS")?.toIntOrNull() ?: 0
            val speed = System.getenv("GIFMEM_SPEED")?.toFloatOrNull() ?: 1f
            val keep = if (speed < 1f || fps > 30) 60.0 else 30.0
            System.gc(); Thread.sleep(300)
            val base = rt.totalMemory() - rt.freeMemory()
            var peak = 0L
            val run = java.util.concurrent.atomic.AtomicBoolean(true)
            val watch = Thread { while (run.get()) { System.gc(); peak = maxOf(peak, rt.totalMemory() - rt.freeMemory() - base); Thread.sleep(40) } }.apply { isDaemon = true; start() }
            val t0 = System.currentTimeMillis()
            val f = ClipRecorder.frames(input, 455.0, 464.44, 1920, 1080, 23.976, size.maxWidth.coerceAtLeast(480), "gifmem", keep)
            val out = File("build/gifmem/$name.gif").apply { delete() }
            val r = runCatching { try { ClipRecorder.gif(f, GifOptions(speed, false, size, fps), out) { _, _ -> } } finally { f.close() } }
            run.set(false); watch.join()
            println("[gifmem] $name fps $fps speed $speed: frames ${f.count} at ${f.width}x${f.height}, " +
                r.fold({ "GIF ${it.length() / 1024} KB" }, { "FAIL ${it.javaClass.simpleName} ${it.message}" }) +
                ", heap used by the GIF at most ${peak / 1_000_000} MB, ${(System.currentTimeMillis() - t0) / 1000} s")
        }
    }
}
