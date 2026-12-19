package com.yoruc.mangacracker

import android.content.Context
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.video.AnikotoSource
import com.yoruc.mangacracker.video.VideoRef
import com.yoruc.mangacracker.video.VideoRepo
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Test
import java.io.File

/** Live: a few Anikoto episodes (latest list + popular shows) from page to the playlist the player loads. -Psources=anikotoplay */
class AnikotoPlayTest {
    private fun fetch(url: String): String = runCatching {
        AnikotoSource.playerClient.newCall(Request.Builder().url(url).build()).execute().use { r -> "${r.code} '${r.body?.string()?.take(30)?.replace("\n", " ")}'" }
    }.getOrElse { "FAIL ${it.message}" }

    @Test fun play() = runBlocking {
        if (System.getProperty("sources") != "anikotoplay") return@runBlocking
        val ctx = Context(File("build/anikotoplay").apply { mkdirs() })
        Http.init(ctx); Repo.init(ctx); VideoRepo.init(ctx)
        val picks = if (System.getenv("AK_FIRST") == "1") AnikotoSource.latest(1).items.take(1) else (AnikotoSource.latest(1).items.drop(1).take(3) + AnikotoSource.popular(1).items.take(3))
        var ok = 0
        for (v in picks) {
            val t0 = System.currentTimeMillis()
            val d = runCatching { AnikotoSource.details(v) }
            println("[akplay] ${v.title.take(40)} (${v.id}): " + d.fold({ "stream ${it.stream.url.take(60)} subs ${it.stream.subs.size} in ${System.currentTimeMillis() - t0} ms -> ${fetch(it.stream.url)}" }, { "FAIL ${it.message}" }))
            if (d.isSuccess) ok++
            // the first variant's playlist and its first piece, through the player's own client
            d.getOrNull()?.let { dd ->
                runCatching {
                    val master = AnikotoSource.playerClient.newCall(Request.Builder().url(dd.stream.url).build()).execute().use { it.body!!.string() }
                    val v = master.lines().first { it.isNotBlank() && !it.startsWith("#") }.trim()
                    val vu = okhttp3.HttpUrl.Companion.run { dd.stream.url.toHttpUrl() }.resolve(v).toString()
                    val media = AnikotoSource.playerClient.newCall(Request.Builder().url(vu).build()).execute().use { it.body!!.string() }
                    val seg = media.lines().first { it.isNotBlank() && !it.startsWith("#") }.trim()
                    val su = okhttp3.HttpUrl.Companion.run { vu.toHttpUrl() }.resolve(seg).toString()
                    val bytes = AnikotoSource.playerClient.newCall(Request.Builder().url(su).build()).execute().use { "${it.code} ${it.body?.bytes()?.size} bytes" }
                    println("[akplay]    first piece (${okhttp3.HttpUrl.Companion.run { su.toHttpUrl() }.host}): $bytes")
                }.onFailure { println("[akplay]    pieces FAIL ${it.message}") }
            }
        }
        println("[akplay] $ok of ${picks.size} play")
    }
}
