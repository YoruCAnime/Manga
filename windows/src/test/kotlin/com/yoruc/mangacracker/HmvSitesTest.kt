package com.yoruc.mangacracker

import android.content.Context
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.video.IwaraLogin
import com.yoruc.mangacracker.video.VideoRepo
import com.yoruc.mangacracker.video.VideoSources
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Live: HMV Mania and Iwara (lists, search, tags, a maker, the stream answering). -Psources=hmv */
class HmvSitesTest {
    private fun status(url: String, range: Boolean = false): String = runCatching {
        (URL(url).openConnection() as HttpURLConnection).run {
            setRequestProperty("User-Agent", "Mozilla/5.0")
            if (range) setRequestProperty("Range", "bytes=0-200")
            connectTimeout = 15_000; readTimeout = 15_000
            "$responseCode $contentType".also { disconnect() }
        }
    }.getOrElse { "FAIL ${it.message}" }

    @Test fun sites() = runBlocking {
        if (System.getProperty("sources") != "hmv") return@runBlocking
        val ctx = Context(File("build/hmv").apply { mkdirs() })
        Http.init(ctx); Repo.init(ctx); VideoRepo.init(ctx)
        var bad = 0
        for ((id, word, tag) in listOf(Triple("hmvmania", "elf", Tag("maid", "maid")), Triple("iwara", "overwatch", Tag("fap_hero", "fap hero")))) {
            val s = VideoSources.byId(id) ?: error("no source $id")
            println("[hmv] $id is in '${VideoSources.category(s)}'")
            fun line(what: String, r: Result<*>) = println("[hmv] $id $what: " + r.fold({ it.toString() }, { "FAIL ${it.javaClass.simpleName}: ${it.message?.take(160)}" }))
            val latest = runCatching { s.latest(1) }
            line("latest", latest.map { "${it.items.size} videos, next ${it.hasNext}, first '${it.items.firstOrNull()?.title?.take(40)}' by '${it.items.firstOrNull()?.series}' ${it.items.firstOrNull()?.duration} views ${it.items.firstOrNull()?.views}" })
            val l2 = runCatching { s.latest(2) }
            line("latest page 2", l2.map { "${it.items.size} videos, same first as page 1: ${it.items.firstOrNull()?.id == latest.getOrNull()?.items?.firstOrNull()?.id}" })
            val pop = runCatching { s.popular(1) }
            line("popular", pop.map { "${it.items.size} videos, first '${it.items.firstOrNull()?.title?.take(40)}'" })
            val genres = runCatching { s.genres() }
            line("genres", genres.map { "${it.size} (${it.take(6).joinToString { g -> g.label }})" })
            val search = runCatching { s.search(SearchQuery(text = word), 1) }
            line("search '$word'", search.map { "${it.items.size} videos, next ${it.hasNext}, first '${it.items.firstOrNull()?.title?.take(40)}'" })
            line("search page 2", runCatching { s.search(SearchQuery(text = word), 2) }.map { "${it.items.size} videos" })
            val tagged = runCatching { s.search(SearchQuery(include = listOf(tag)), 1) }
            line("tag '${tag.label}'", tagged.map { "${it.items.size} videos, of them carrying the tag: ${it.items.count { v -> tag.id in v.tags }}" })
            val two = listOf(tag, if (id == "iwara") Tag("hmv", "HMV") else Tag("elves", "elves"))
            line("two tags", runCatching { s.search(SearchQuery(include = two), 1) }.map { "${it.items.size} videos, with both: ${it.items.count { v -> two.all { t -> t.id in v.tags } }}" })
            line("tag left out", runCatching { s.search(SearchQuery(text = word, exclude = listOf(tag)), 1) }.map { "${it.items.size} videos, still carrying it: ${it.items.count { v -> tag.id in v.tags }}" })
            val items = latest.getOrNull()?.items.orEmpty()
            println("[hmv] $id covers answering ${items.take(8).count { status(it.cover).startsWith("200") }} of ${minOf(8, items.size)}")
            val maker = items.firstOrNull()?.series.orEmpty()
            line("maker '$maker'", runCatching { s.search(SearchQuery(artist = maker), 1) }.map { "${it.items.size} videos, by them: ${it.items.count { v -> v.series.equals(maker, true) }}" })
            for (v in items.take(2)) {
                val d = runCatching { s.details(v) }
                line("video ${v.url}", d.map { "stream ${it.stream.kind} ${it.stream.url.take(70)}..., length ${it.ref.duration}, tags ${it.tags.take(6)}, more ${it.episodes.size - 1}, by '${it.ref.series}', text '${it.description.take(50).replace('\n', ' ')}'" })
                d.getOrNull()?.let { dd -> println("[hmv] $id stream answers ${status(dd.stream.url, range = true)}") }
                if (d.isFailure) bad++
                delay(800)
            }
            line("minors word", runCatching { s.search(SearchQuery(text = "loli"), 1) }.map { "${it.items.size} videos (0 wanted)" })
            if (latest.getOrNull()?.items.isNullOrEmpty() || search.getOrNull()?.items.isNullOrEmpty()) bad++
            delay(1500)
        }
        // the sign-in's "no" path (a made-up account): a plain message, nothing saved
        println("[hmv] iwara sign-in with a made-up account: '${IwaraLogin.signIn("nobody-" + System.currentTimeMillis() + "@example.invalid", "not-a-real-password")}', signed in: ${IwaraLogin.signedIn}")
        assertTrue("both sites list, search and play", bad == 0)
    }
}
