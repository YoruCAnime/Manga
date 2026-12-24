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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A GIF made the editor's way inside a JVM with only the app's heap (-Xmx200m): the clip is saved once (9.4 s of full-HD
 * anime, Exos's 236 frames on 2026-12-02), then each case runs in its own process. -Psources=gifheap
 * GIFHEAP_XMX=200m (or less, for the app's own share), GIFHEAP_CASES=BIG:0:0.5,BIG:50:1,SMALL:0:0.5 (size:fps:speed).
 */
class GifHeapRun {
    @Test fun cases() = runBlocking {
        if (System.getProperty("sources") != "gifheap") return@runBlocking
        val dir = File("build/gifheap").apply { mkdirs() }
        // GIFHEAP_CLIP=name|show|episode|from|to: another Anikoto clip (saved once as build/gifheap/<name>.mp4)
        val other = System.getenv("GIFHEAP_CLIP")?.split('|')
        val clip = File(dir, (other?.get(0) ?: "clip") + ".mp4")
        if (!clip.isFile) {
            val ctx = Context(dir)
            Http.init(ctx); Repo.init(ctx); VideoRepo.init(ctx)
            val src = VideoSources.byId("anikoto")!!
            val name = other?.get(1) ?: "Frieren"
            val show = src.search(SearchQuery(text = name), 1).items.first { it.title.contains(name, true) }
            val d = src.details(src.series(show).first { it.episode == (other?.get(2) ?: "1") && (other?.getOrNull(5) == null || it.lang == other[5]) })
            ClipRecorder.cut(StreamProxy.ffmpegInput(src.id, d.stream.url, d.stream.kind), other?.get(3)?.toDouble() ?: 455.0,
                other?.get(4)?.toDouble() ?: 464.44, clip) {}
        }
        val xmx = System.getenv("GIFHEAP_XMX") ?: "200m"
        val java = File(System.getProperty("java.home"), "bin/java").path
        var failed = 0
        for (c in (System.getenv("GIFHEAP_CASES") ?: "SMALL:0:1,BIG:0:1,BIG:50:1,BIG:0:0.5,SMALL:0:0.5").split(',')) {
            val p = ProcessBuilder(java, "-Xmx$xmx", "-XX:+UseSerialGC", "-cp", System.getProperty("java.class.path"),
                "com.yoruc.mangacracker.GifHeapChild", clip.absolutePath, c, dir.absolutePath).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText(); p.waitFor()
            val line = out.lines().lastOrNull { it.startsWith("[child]") } ?: ("[child] no answer: " + out.takeLast(300))
            out.lines().filter { it.startsWith("  at ") || it.startsWith("  info ") }.forEach { println("[gifheap]   $it") }
            println("[gifheap] -Xmx$xmx $c -> ${line.removePrefix("[child] ")}")
            if ("OK" !in line) failed++
        }
        assertTrue("every case makes its GIF in $xmx", failed == 0)
    }
}

/** One GIF in this process: args = clip, size:fps:speed, work dir. */
object GifHeapChild {
    @JvmStatic fun main(args: Array<String>) { run(args); kotlin.system.exitProcess(0) }

    private fun run(args: Array<String>) = runBlocking {
        val parts = args[1].split(':'); val (size, fps, speed) = parts; val loop = parts.getOrNull(3) == "loop"
        val ctx = Context(File(args[2], "child").apply { mkdirs() })
        Http.init(ctx); Repo.init(ctx)
        val sz = GifSize.valueOf(size); val sp = speed.toFloat(); val f = fps.toInt()
        val keep = if (sp < 1f || f > 30) 60.0 else 30.0
        val rt = Runtime.getRuntime()
        val r = runCatching {
            val frames = ClipRecorder.frames(listOf("-i", args[0]), 0.0, 9.44, 1920, 1080, 23.976, sz.longFor(1920, 1080).coerceAtLeast(480), "heap", keep)
            val out = File(args[2], File(args[0]).nameWithoutExtension.let { if (it == "clip") "" else "${it}_" } + "${args[1].replace(':', '_')}.gif").apply { delete() }
            try { ClipRecorder.gif(frames, GifOptions(sp, false, sz, f, loop), out) { _, _ -> } } finally { frames.close() }
        }
        r.exceptionOrNull()?.let { e -> e.stackTrace.take(14).forEach { println("  at $it") } }
        println("  info " + ClipRecorder.lastGifInfo)
        println("[child] " + r.fold({ "OK ${it.length() / 1024} KB" }, { "FAIL ${it.javaClass.simpleName}: ${it.message}" }) +
            " (heap ${rt.maxMemory() / 1_000_000} MB max)")
    }
}
