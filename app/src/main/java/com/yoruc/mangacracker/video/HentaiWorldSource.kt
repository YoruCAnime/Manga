package com.yoruc.mangacracker.video

import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.SourceException
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.core.arr
import com.yoruc.mangacracker.core.get
import com.yoruc.mangacracker.core.str
import com.yoruc.mangacracker.core.text
import com.yoruc.mangacracker.core.urlEncode
import kotlinx.serialization.json.JsonElement
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * hentaiworld.tv: hentai episodes, one direct MP4 each on the site's own file host. Lists are plain pages
 * (/new-releases, /most-viewed, /search?q=, /tags/<slug>, all with ?page=N); the video page names its file, tags,
 * series and length in its schema.org block. List cards carry no tags: those are read on the video page.
 */
object HentaiWorldSource : VideoSource {
    override val id = "hentaiworld"
    override val name = "HentaiWorld"
    override val baseUrl = "https://hentaiworld.tv"
    override val blurb = "hentaiworld.tv · hentai episodes · MP4"
    override val color = 0xFFFF4D8DL

    private val pace = Pace(1000)
    private val pages = ConcurrentHashMap<String, Document>()
    @Volatile private var genreCache: List<Tag>? = null

    init {
        // covers come from the site's own file host: space a grid of pictures a little
        Http.rateLimits["cdn.hentaiworld.tv"] = 50L
    }

    private suspend fun page(url: String): Document = pace.run { Http.getDoc(url) }

    private fun label(slug: String) = slug.replace('-', ' ').replaceFirstChar { it.uppercase() }

    override suspend fun genres(): List<Tag> {
        genreCache?.let { return it }
        val doc = page("$baseUrl/tags")
        // the page's own list names every tag; the links on the page only the most used
        val named = Regex("\"url\":\"https://hentaiworld\\.tv/tags/([a-z0-9-]+)\",\"name\":\"([^\"]+)\"").findAll(doc.html())
            .map { Tag(it.groupValues[1], it.groupValues[2], "Tag") }.toList()
        val linked = doc.select("a[href^=/tags/]").map { it.attr("href").removePrefix("/tags/").trim('/') }
            .filter { it.matches(Regex("[a-z0-9-]+")) }.map { Tag(it, label(it), "Tag") }
        val all = (named + linked).distinctBy { it.id }.filter { !VideoSafety.badTag(it.id) && !VideoSafety.badTag(it.label) }
        if (all.isNotEmpty()) genreCache = all
        return all
    }

    private fun card(el: Element): VideoRef? {
        val a = el.selectFirst("a[href^=/videos/]") ?: return null
        val vid = a.attr("href").removePrefix("/videos/").trim('/').ifEmpty { return null }
        val img = el.selectFirst("img")
        val title = el.selectFirst("h3")?.text()?.trim()?.ifEmpty { null } ?: img?.attr("alt")?.trim().orEmpty()
        if (title.isEmpty()) return null
        val series = Regex("^(.*?)\\s+[-–]\\s+Episode\\s+\\d", RegexOption.IGNORE_CASE).find(title)?.groupValues?.get(1)?.trim() ?: title
        val cover = img?.attr("abs:src").orEmpty()
        val r = VideoRef(
            source = id, id = vid, title = title, url = "$baseUrl/videos/$vid", series = series, episode = episodeOf(title),
            cover = cover, altCovers = listOf(cover.replace("cover-536", "cover-268")).filter { it.isNotEmpty() && it != cover },
            duration = el.selectFirst("span.tabular-nums")?.text()?.trim().orEmpty(),
            views = Regex("Views:\\s*([\\d.,]+[KkMm]?)").find(el.text())?.groupValues?.get(1).orEmpty(),
        )
        return r.takeUnless { VideoSafety.blocked(it) }
    }

    private fun parse(doc: Document): VideoPage = VideoPage(
        doc.select("article:has(a[href^=/videos/])").mapNotNull { card(it) }.distinctBy { it.id },
        doc.selectFirst("a[rel=next][href], a[aria-label='Next page'][href]") != null,
    )

    private fun paged(path: String, page: Int) = "$baseUrl$path" + (if (page > 1) (if ('?' in path) "&" else "?") + "page=$page" else "")

    override suspend fun latest(page: Int) = parse(page(paged("/new-releases", page)))
    override suspend fun popular(page: Int) = parse(page(paged("/most-viewed", page)))

    /** Words go to the site's search; with no words the first picked tag opens its page (the site has no "tag + words"). */
    override suspend fun search(q: SearchQuery, page: Int): VideoPage {
        if (VideoSafety.badText(q.text) || q.include.any { VideoSafety.badTag(it.id) }) return VideoPage(emptyList(), false)
        val words = listOf(q.text, q.artist).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val tag = q.include.firstOrNull()
        return when {
            words.isNotEmpty() -> parse(page(paged("/search?q=${words.urlEncode()}", page)))
            tag != null -> parse(page(paged("/tags/${tag.id}", page)))
            else -> latest(page)
        }
    }

    private suspend fun videoPage(ref: VideoRef): Document =
        pages[ref.id] ?: page(ref.url.ifEmpty { "$baseUrl/videos/${ref.id}" }).also { if (pages.size > 40) pages.clear(); pages[ref.id] = it }

    /** The page's schema.org VideoObject. */
    private fun info(doc: Document): JsonElement? = doc.select("script[type=application/ld+json]").firstNotNullOfOrNull { s ->
        runCatching { Http.json.parseToJsonElement(s.data()) }.getOrNull()?.takeIf { it.str("@type") == "VideoObject" }
    }

    /** "PT23M36S" -> "23:36". */
    private fun length(iso: String): String {
        val m = Regex("PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?").find(iso) ?: return ""
        val sec = (m.groupValues[1].toLongOrNull() ?: 0) * 3600 + (m.groupValues[2].toLongOrNull() ?: 0) * 60 + (m.groupValues[3].toLongOrNull() ?: 0)
        return if (sec > 0) clock(sec) else ""
    }

    override suspend fun details(ref: VideoRef): VideoDetails {
        val doc = videoPage(ref)
        val j = info(doc) ?: throw SourceException("No video on this page")
        val src = j.str("contentUrl").ifEmpty { throw SourceException("No video on this page") }
        val tags = j["genre"].arr.map { it.text.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { doc.select("a[href^=/tags/]").map { it.text().trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct() }
        val seriesName = j["partOfSeries"].str("name")
        val seriesUrl = j["partOfSeries"].str("url")
        val posters = j["thumbnailUrl"].arr.map { it.text }.filter { it.isNotEmpty() }
        val me = ref.copy(
            title = j.str("name").ifEmpty { ref.title }, url = ref.url.ifEmpty { "$baseUrl/videos/${ref.id}" },
            series = seriesName.ifEmpty { ref.series }, episode = j.str("episodeNumber").ifEmpty { ref.episode },
            cover = ref.cover.ifEmpty { posters.firstOrNull().orEmpty() },
            altCovers = (ref.altCovers + posters).distinct().filter { it.isNotEmpty() && it != ref.cover },
            duration = length(j.str("duration")).ifEmpty { ref.duration }, tags = tags,
        )
        // the series' other episodes
        val eps = seriesUrl.takeIf { it.startsWith(baseUrl) }?.let { u ->
            runCatching { parse(page(u)).items }.getOrDefault(emptyList())
        }.orEmpty().map { if (it.id == me.id) me else it.copy(series = me.series) }
        val d = VideoDetails(
            ref = me,
            stream = VideoStream(src, if (".m3u8" in src) "hls" else if (src.endsWith(".webm")) "webm" else "mp4"),
            episodes = (if (eps.any { it.id == me.id }) eps else listOf(me) + eps).sortedWith(seriesOrder),
            tags = tags,
            description = j.str("description"),
        )
        VideoSafety.check(d)
        return d
    }
}
