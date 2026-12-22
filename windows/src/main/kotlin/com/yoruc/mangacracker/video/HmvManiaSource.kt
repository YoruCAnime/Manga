package com.yoruc.mangacracker.video

import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.SourceException
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.core.urlEncode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * hmvmania.com: hentai music videos on WordPress (the site's JSON API is closed, so the HTML pages are read).
 * One direct MP4 per video (720p, some of them AV1). Genres are search words ("genre:elves"), makers have their own
 * page (/author/<name>/). List cards carry no length: it is read on the video page.
 */
object HmvManiaSource : VideoSource {
    override val id = "hmvmania"
    override val name = "HMV Mania"
    override val baseUrl = "https://hmvmania.com"
    override val blurb = "hmvmania.com · hentai music videos · MP4 720p"
    override val color = 0xFFE90101L
    override val titleFirst get() = true

    private val pace = Pace(1000)
    private val pages = ConcurrentHashMap<String, Document>()
    @Volatile private var genreCache: List<Tag>? = null

    init {
        // covers and videos come from the site itself: space a grid of pictures a little
        Http.rateLimits["hmvmania.com/wp-content/uploads"] = 50L
    }

    private suspend fun page(url: String): Document = pace.run { Http.getDoc(url) }

    private val CATS = listOf("hmv" to "HMV", "3d" to "3D", "amv" to "AMV", "challenge" to "Challenge")

    /** The site's genre list (2026-12-22), used when its page cannot be read. */
    private val FALLBACK = ("angel bdsm beatbar bunny_suit christmas dark_skin elves fap_hero fellatio footjob furry futa game_cg glasses gyaru " +
        "handjob idol instrumental mage maid meme milf mind_control monster_girl newgrounds ntr nurse paizuri petite pregnant retro sex_toy " +
        "story succubus swimsuit tentacles torn_clothes vanilla vertical vtuber wedding_dress yaoi yuri").split(' ')

    private fun label(g: String) = g.replace('_', ' ')

    override suspend fun genres(): List<Tag> {
        genreCache?.let { return it }
        val cats = CATS.map { (slug, l) -> Tag("cat:$slug", l, "Category") }
        val read = runCatching {
            page("$baseUrl/genre-list/").select("td a[href*='genre:'], td a[href*='genre%3A']").mapNotNull { a ->
                val g = a.text().trim().lowercase()
                Tag(g, label(g), "Genre").takeIf { g.matches(Regex("[a-z0-9_]+")) && !VideoSafety.badTag(g) }
            }.distinctBy { it.id }
        }.getOrNull().orEmpty()
        if (read.isNotEmpty()) genreCache = cats + read
        return cats + read.ifEmpty { FALLBACK.map { Tag(it, label(it), "Genre") } }
    }

    private fun shortViews(s: String): String {
        val n = s.filter { it.isDigit() }.toLongOrNull() ?: return ""
        return when {
            n >= 1_000_000 -> "%.1fM".format(n / 1e6)
            n >= 1_000 -> "%.0fK".format(n / 1e3)
            else -> n.toString()
        }
    }

    private val GENRE = Regex("genre:([a-z0-9_]+)")
    private fun slugOf(url: String) = url.trimEnd('/').substringAfterLast('/')

    /** One card of a list. Search results sit in a wider box that also names the genres. */
    private fun card(el: Element): VideoRef? {
        val a = el.selectFirst(".video-thumbnail a[href*='/video/']") ?: return null
        val href = a.attr("abs:href")
        val vid = slugOf(href).ifEmpty { return null }
        val img = a.selectFirst("img")
        val box = el.closest(".video-item-horizontal") ?: el
        val title = img?.attr("alt")?.trim()?.ifEmpty { null } ?: box.selectFirst("h4, h5")?.text()?.trim().orEmpty()
        if (title.isEmpty()) return null
        val text = box.text()
        val maker = box.selectFirst("a.author")?.text()?.trim()?.ifEmpty { null }
            ?: Regex("HMV Maker:\\s*(.+?)(?:\\s+Genres In Video|$)").find(text)?.groupValues?.get(1)?.trim()
            ?: Regex("^\\[([^\\]]+)]").find(title)?.groupValues?.get(1).orEmpty()
        val cover = img?.attr("abs:data-src")?.ifEmpty { null } ?: img?.attr("abs:src")?.takeIf { it.startsWith("http") && "preloader" !in it }.orEmpty()
        val r = VideoRef(
            source = id, id = vid, title = title, url = href, series = maker, cover = cover,
            views = shortViews(Regex("([\\d,.]+)\\s*Views").find(text)?.groupValues?.get(1).orEmpty()),
            tags = GENRE.findAll(text).map { it.groupValues[1] }.distinct().toList(),
        )
        // search cards also show the video's own text: the minors words count there too
        return r.takeUnless { VideoSafety.blocked(it) || VideoSafety.badText(text) }
    }

    private fun parse(doc: Document): VideoPage =
        VideoPage(doc.select("div.video-item-card").mapNotNull { card(it) }.distinctBy { it.id }, doc.selectFirst("a.next.page-numbers[href]") != null)

    private fun paged(base: String, page: Int) = if (page > 1) "${base}page/$page/" else base

    /** Every video, newest first. */
    override suspend fun latest(page: Int) = parse(page(paged("$baseUrl/video/", page)))

    /** The site's Top 50 (one page). */
    override suspend fun popular(page: Int): VideoPage =
        if (page > 1) VideoPage(emptyList(), false) else parse(page("$baseUrl/top-50/")).copy(hasNext = false)

    private fun makerSlug(name: String) = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /**
     * A maker = their page. Words and genres go into one search ("elf genre:maid"); a category alone opens its list.
     * Tags to leave out work on search results only (plain lists do not name the genres).
     */
    override suspend fun search(q: SearchQuery, page: Int): VideoPage {
        if (VideoSafety.badText(q.text) || q.include.any { VideoSafety.badTag(it.id) }) return VideoPage(emptyList(), false)
        val out = q.exclude.map { it.id }.toSet()
        val cat = q.include.firstOrNull { it.id.startsWith("cat:") }?.id?.removePrefix("cat:")
        val words = (listOf(q.text.trim()) + q.include.filter { !it.id.startsWith("cat:") }.map { "genre:${it.id}" }).filter { it.isNotEmpty() }.joinToString(" ")
        val found = when {
            q.artist.isNotBlank() -> parse(page(paged("$baseUrl/author/${makerSlug(q.artist)}/", page)))
            words.isEmpty() && cat != null -> parse(page(paged("$baseUrl/video-category/$cat/", page)))
            words.isEmpty() -> latest(page)
            else -> parse(page((if (page > 1) "$baseUrl/page/$page/" else "$baseUrl/") + "?s=${words.urlEncode()}&post_type=video"))
        }
        return if (out.isEmpty()) found else found.copy(items = found.items.filter { r -> r.tags.none { it in out } })
    }

    private suspend fun videoPage(ref: VideoRef): Document =
        pages[ref.id] ?: page(ref.url.ifEmpty { "$baseUrl/video/${ref.id}/" }).also { if (pages.size > 40) pages.clear(); pages[ref.id] = it }

    override suspend fun details(ref: VideoRef): VideoDetails {
        val doc = videoPage(ref)
        val src = doc.selectFirst("[data-video-source$='.mp4'], [data-video-source$='.webm']")?.attr("abs:data-video-source")?.ifEmpty { null }
            ?: doc.selectFirst("ul.video-meta a[download][href]")?.attr("abs:href")?.ifEmpty { null }
            ?: throw SourceException("No video on this page")
        val title = doc.selectFirst("h1.video-entry-title")?.text()?.trim()?.ifEmpty { null } ?: ref.title
        val body = doc.select(".entry-content > p").joinToString("\n") { it.text().trim() }.trim()
        val genres = GENRE.findAll(body).map { it.groupValues[1] }.distinct().toList()
        val maker = Regex("HMV Maker:\\s*(.+)").find(body.lineSequence().firstOrNull { "HMV Maker:" in it }.orEmpty())?.groupValues?.get(1)
            ?.substringBefore("Genres In Video")?.trim()?.ifEmpty { null }
            ?: Regex("^\\[([^\\]]+)]").find(title)?.groupValues?.get(1)?.trim()?.ifEmpty { null } ?: ref.series
        val length = doc.select("ul.video-meta li").firstOrNull { it.selectFirst("i.fa-photo-video") != null }?.text()?.trim().orEmpty()
        val poster = doc.selectFirst("[data-poster-source]")?.attr("abs:data-poster-source").orEmpty()
        val me = ref.copy(
            title = title, url = ref.url.ifEmpty { "$baseUrl/video/${ref.id}/" }, series = maker,
            cover = ref.cover.ifEmpty { poster }, altCovers = (ref.altCovers + poster).distinct().filter { it.isNotEmpty() && it != ref.cover },
            duration = length.ifEmpty { ref.duration }, tags = genres.ifEmpty { ref.tags },
        )
        // "more from" the same maker
        val more = makerSlug(maker).takeIf { it.isNotEmpty() }?.let { m ->
            runCatching { parse(page("$baseUrl/author/$m/")).items }.getOrDefault(emptyList())
        }.orEmpty().filter { it.id != me.id }
        val d = VideoDetails(
            ref = me,
            stream = VideoStream(src, if (src.endsWith(".webm")) "webm" else "mp4"),
            episodes = listOf(me) + more,
            tags = me.tags,
            description = body.lineSequence().filter { "genre:" !in it }.joinToString("\n").trim(),
        )
        VideoSafety.check(d)
        return d
    }

    /** One-off videos: "more like this" = the maker's other videos. */
    override suspend fun series(ref: VideoRef): List<VideoRef> = details(ref).episodes
}
