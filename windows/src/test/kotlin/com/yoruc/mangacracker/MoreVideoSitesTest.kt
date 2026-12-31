package com.yoruc.mangacracker

import android.content.Context
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.video.VideoRepo
import com.yoruc.mangacracker.video.VideoSources
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Live: HentaiWorld and HentaiStream (lists, search, a tag, the series, the stream answering). -Psources=morevideo */
class MoreVideoSitesTest {
    private fun status(url: String, range: Boolean = false): String = runCatching {
        (URL(url).openConnection() as HttpURLConnection).run {
            setRequestProperty("User-Agent", "Mozilla/5.0")
            if (range) setRequestProperty("Range", "bytes=0-200")
            connectTimeout = 15_000; readTimeout = 15_000
            "$responseCode $contentType".also { disconnect() }
        }
    }.getOrElse { "FAIL ${it.message}" }

    @Test fun sites() = runBlocking {
        if (System.getProperty("sources") != "morevideo") return@runBlocking
        val ctx = Context(File("build/morevideo").apply { mkdirs() })
        Http.init(ctx); Repo.init(ctx); VideoRepo.init(ctx)
        var bad = 0
        for ((id, word, tag) in listOf(Triple("hentaiworld", "elf", Tag("maid", "Maid")), Triple("hentaistream", "elf", Tag("Maid", "Maid")))) {
            val s = VideoSources.byId(id) ?: error("no source $id")
            println("[more] $id is in '${VideoSources.category(s)}'")
            fun line(what: String, r: Result<*>) = println("[more] $id $what: " + r.fold({ it.toString() }, { "FAIL ${it.javaClass.simpleName}: ${it.message?.take(160)}" }))
            val latest = runCatching { s.latest(1) }
            line("latest", latest.map { "${it.items.size} videos, next ${it.hasNext}, first '${it.items.firstOrNull()?.title?.take(50)}' series '${it.items.firstOrNull()?.series}' ep ${it.items.firstOrNull()?.episode} ${it.items.firstOrNull()?.duration} views ${it.items.firstOrNull()?.views} tags ${it.items.firstOrNull()?.tags?.take(4)}" })
            line("latest page 2", runCatching { s.latest(2) }.map { "${it.items.size} videos, same first as page 1: ${it.items.firstOrNull()?.id == latest.getOrNull()?.items?.firstOrNull()?.id}" })
            line("popular", runCatching { s.popular(1) }.map { "${it.items.size} videos, first '${it.items.firstOrNull()?.title?.take(40)}'" })
            line("genres", runCatching { s.genres() }.map { "${it.size} (${it.take(6).joinToString { g -> g.label }}), minors names in it: ${it.count { g -> Regex("(?i)loli|shota").containsMatchIn(g.label) }}" })
            val search = runCatching { s.search(SearchQuery(text = word), 1) }
            line("search '$word'", search.map { "${it.items.size} videos, next ${it.hasNext}, first '${it.items.firstOrNull()?.title?.take(40)}'" })
            val tagged = runCatching { s.search(SearchQuery(include = listOf(tag)), 1) }
            line("tag '${tag.label}'", tagged.map { "${it.items.size} items, shows: ${it.items.count { v -> v.show }}, first '${it.items.firstOrNull()?.title?.take(40)}'" })
            tagged.getOrNull()?.items?.firstOrNull { it.show }?.let { sh -> line("show '${sh.title}'", runCatching { s.series(sh) }.map { "${it.size} episodes" }) }
            val items = latest.getOrNull()?.items.orEmpty()
            println("[more] $id covers answering ${items.take(6).count { status(it.cover).startsWith("200") }} of ${minOf(6, items.size)}")
            for (v in items.take(2)) {
                val d = runCatching { s.details(v) }
                line("video ${v.url}", d.map { "stream ${it.stream.kind} ${it.stream.url.take(70)}..., length ${it.ref.duration}, tags ${it.tags.take(6)}, episodes ${it.episodes.size}, series '${it.ref.series}', text '${it.description.take(50).replace('\n', ' ')}'" })
                d.getOrNull()?.let { dd -> println("[more] $id stream answers ${status(dd.stream.url, range = true)}") }
                if (d.isFailure) bad++
                delay(800)
            }
            line("minors word", runCatching { s.search(SearchQuery(text = "loli"), 1) }.map { "${it.items.size} videos (0 wanted)" })
            line("minors genre", runCatching { s.search(SearchQuery(include = listOf(Tag("Loli", "Loli"))), 1) }.map { "${it.items.size} videos (0 wanted)" })
            if (latest.getOrNull()?.items.isNullOrEmpty() || search.getOrNull()?.items.isNullOrEmpty()) bad++
            delay(1500)
        }
        assertTrue("both sites list, search and play", bad == 0)
    }
}
