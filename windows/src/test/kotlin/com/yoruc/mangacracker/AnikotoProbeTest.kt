package com.yoruc.mangacracker

import android.content.Context
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.Repo
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.jsoup.Jsoup
import org.junit.Test
import java.io.File

/** Live, layout only: Anikoto's watch page -> episode list -> server list, as the site answers now. -Psources=anikotoprobe */
class AnikotoProbeTest {
    @Test fun probe() = runBlocking {
        if (System.getProperty("sources") != "anikotoprobe") return@runBlocking
        val ctx = Context(File("build/anikotoprobe").apply { mkdirs() })
        Http.init(ctx); Repo.init(ctx)
        val base = System.getenv("AK_BASE") ?: "https://anikototv.bz"
        val xhr = mapOf("X-Requested-With" to "XMLHttpRequest", "Referer" to "$base/")
        val latest = Jsoup.parse(Http.get("$base/latest-updated"), base)
        val watch = latest.select("a[href*=/watch/]").first()!!.attr("abs:href")
        println("[ak] first: $watch")
        val page = Jsoup.parse(Http.get(watch), watch)
        val animeId = page.selectFirst("#watch-main[data-id]")?.attr("data-id")
        println("[ak] anime id $animeId; watch-main attrs ${page.selectFirst("#watch-main")?.attributes()}")
        val eps = Http.get("$base/ajax/episode/list/$animeId?vrf=", xhr)
        println("[ak] episode list: ${eps.take(300)}")
        val epHtml = (Http.json.parseToJsonElement(eps).jsonObject["result"] as? JsonPrimitive)?.content.orEmpty()
        val a = Jsoup.parse(epHtml).select("a[data-ids]").firstOrNull()
        println("[ak] first episode attrs: ${a?.attributes()}")
        val ids = a?.attr("data-ids").orEmpty()
        val list = Http.get("$base/ajax/server/list?servers=" + java.net.URLEncoder.encode(ids, Charsets.UTF_8), xhr)
        File("build/anikotoprobe/server_list.txt").writeText(list)
        println("[ak] server list: " + list.lines().joinToString(" ") { it.trim() }.take(1800))
    }
}
