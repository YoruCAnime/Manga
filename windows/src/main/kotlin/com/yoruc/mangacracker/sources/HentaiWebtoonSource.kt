package com.yoruc.mangacracker.sources

import com.yoruc.mangacracker.core.Chapter
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.MangaDetails
import com.yoruc.mangacracker.core.MangaRef
import com.yoruc.mangacracker.core.Page
import com.yoruc.mangacracker.core.PageResult
import com.yoruc.mangacracker.core.Safety
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.SelectDef
import com.yoruc.mangacracker.core.Source
import com.yoruc.mangacracker.core.SourceException
import com.yoruc.mangacracker.core.Tag
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * hentaiwebtoon.com: a small hand-made library (a dozen manhwa, 2026-12) of plain HTML pages. Every title is on one
 * page (/manga/) with no page numbers; the site's own search only hides cards in the browser (each card carries its
 * search words in `data-title-terms`), so searching, sorting and the genre filters are done here on that one page and
 * on the genre pages. No age button, no dates on chapters. Spec: _dev_tools/specs/hentaiwebtoon.md
 */
object HentaiWebtoonSource : Source {
    override val id = "hentaiwebtoon"
    override val name = "Hentai Webtoon"
    override val baseUrl = "https://hentaiwebtoon.com"
    override val blurb = "hentaiwebtoon.com · adult manhwa"
    override val color = 0xFFEB3349
    override val nsfw = true

    init {
        // pages only: covers and chapter pictures (same host, /assets/images/) need no Referer
        Http.rateLimits["hentaiwebtoon.com"] = 500L
    }

    override val selects = listOf(
        SelectDef("sort", "Sort", listOf("" to "Latest updates", "rating" to "Rating", "az" to "A-Z")),
    )

    private val NONE = PageResult(emptyList(), false)

    // ---------- lists ----------

    /** One card of a list: what the grid shows, the words the site searches in, and its rating. */
    private class Card(val ref: MangaRef, val terms: String, val rating: Float)

    /** path -> (fetched at, cards): the lists are whole pages, kept for five minutes. */
    private val lists = ConcurrentHashMap<String, Pair<Long, List<Card>>>()

    private suspend fun page(path: String): Document? {
        val (code, html) = Http.getRaw(baseUrl + path)
        if (code == 404) return null
        if (code !in 200..299) throw SourceException("Hentai Webtoon answered $code")
        return Jsoup.parse(html, baseUrl + path)
    }

    private fun slugOf(href: String) = href.substringBefore('?').trimEnd('/').substringAfterLast('/')

    private fun card(el: Element): Card? {
        val a = el.selectFirst("a.webtoon-cover-link[href*='/manga/']") ?: el.selectFirst("h2 a[href*='/manga/']") ?: return null
        val slug = slugOf(a.attr("href")).ifEmpty { return null }
        val title = el.selectFirst("h2 a")?.text()?.trim().orEmpty().ifEmpty { a.attr("aria-label").removePrefix("Open ").trim() }
        val rating = el.selectFirst("span.stars small")?.text()?.trim()?.toFloatOrNull() ?: 0f
        val ref = MangaRef(
            source = id, id = slug, title = title,
            cover = el.selectFirst("img.webtoon-cover")?.attr("abs:src").orEmpty(),
            // the newest chapter comes first in the card's short list
            subtitle = el.selectFirst("ul.recent-chapters li a")?.text()?.trim().orEmpty(),
        )
        // title, other names, authors and genres in lower case: what the site's own filter box looks through
        return Card(ref, el.attr("data-title-terms").lowercase() + " " + title.lowercase(), rating)
    }

    /** "/" = latest updates first, "/manga/" = every title, "/manga-genre/<slug>/" = one genre. A missing page is empty. */
    private suspend fun cards(path: String): List<Card> {
        val hit = lists[path]
        if (hit != null && System.currentTimeMillis() - hit.first < 300_000) return hit.second
        val doc = page(path) ?: return emptyList()
        learnGenres(doc)
        val list = doc.select("article.webtoon-card").mapNotNull { card(it) }.distinctBy { it.ref.id }
        if (list.isNotEmpty()) lists[path] = System.currentTimeMillis() to list
        return list
    }

    private fun result(list: List<Card>) = Safety.filter(PageResult(list.map { it.ref }, false))

    /** The site has no "most read" list: its best-rated titles stand in for it. */
    override suspend fun popular(page: Int): PageResult =
        if (page > 1) NONE else result(cards("/manga/").sortedByDescending { it.rating })

    override suspend fun latest(page: Int): PageResult = if (page > 1) NONE else result(cards("/"))

    // ---------- search ----------

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        if (page > 1) return NONE
        if ((query.include + query.exclude).any { Safety.isMinorTag(it.label) || Safety.isMinorTag(it.id) }) return NONE
        // "All Manga": every title, latest updates first
        var list = cards("/manga/")
        // like the site's filter box: every word must be somewhere in the card's words
        val words = (query.text + " " + query.artist).lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isNotEmpty()) list = list.filter { c -> words.all { it in c.terms } }
        // genres: the titles of each genre page
        for (t in query.include) {
            val slugs = cards("/manga-genre/${resolve(t)}/").map { it.ref.id }.toSet()
            list = list.filter { it.ref.id in slugs }
        }
        for (t in query.exclude) {
            val slugs = cards("/manga-genre/${resolve(t)}/").map { it.ref.id }.toSet()
            list = list.filterNot { it.ref.id in slugs }
        }
        list = when (query.selects["sort"].orEmpty()) {
            "rating" -> list.sortedByDescending { it.rating }
            "az" -> list.sortedBy { it.ref.title.lowercase() }
            else -> list
        }
        return result(list)
    }

    // ---------- tags ----------

    /** The genre pages seen on the site (slugs), 2026-12; more are learnt from every page read. */
    private val GENRES = ("action adult adventure drama ecchi fantasy harem manga manhwa martial-arts mature mystery raw romance sci-fi " +
        "seinen shounen smut sports").split(' ').associateWith { slug -> slug.split('-').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } }

    /** slug -> name of the genre links found in pages */
    private val genres = ConcurrentHashMap<String, String>(GENRES)

    private fun learnGenres(doc: Document) {
        doc.select("a[href*='/manga-genre/']").forEach { a ->
            val slug = slugOf(a.attr("href"))
            val label = a.text().trim()
            if (slug.isNotEmpty() && label.isNotEmpty()) genres[slug] = label
        }
    }

    override suspend fun tags(): List<Tag> {
        runCatching { cards("/manga/") }
        return Safety.cleanTags(genres.map { (slug, label) -> Tag(slug, label, "Genre") }.sortedBy { it.label.lowercase() })
    }

    private fun slugify(s: String) = s.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /** A genre from the picker (slug) or a name from a title page: -> the slug of its page. */
    private fun resolve(t: Tag): String {
        if (genres.containsKey(t.id)) return t.id
        genres.entries.firstOrNull { it.value.equals(t.label, true) }?.let { return it.key }
        return slugify(t.label.ifEmpty { t.id })
    }

    override fun tagQuery(name: String): SearchQuery {
        val slug = genres.entries.firstOrNull { it.value.equals(name, true) }?.key ?: slugify(name)
        return SearchQuery(include = listOf(Tag(slug, name, "Genre")))
    }

    // ---------- details ----------

    /** slug -> (fetched at, page): details and chapters share one download for a minute. */
    private val docs = ConcurrentHashMap<String, Pair<Long, Document>>()

    private suspend fun titlePage(slug: String, fresh: Boolean = false): Document {
        val hit = docs[slug]
        if (!fresh && hit != null && System.currentTimeMillis() - hit.first < 60_000) return hit.second
        val doc = page("/manga/$slug/")
        if (doc?.selectFirst("section.series-banner h1") == null) throw SourceException("Title not found on Hentai Webtoon")
        learnGenres(doc)
        if (docs.size > 40) docs.clear()
        docs[slug] = System.currentTimeMillis() to doc
        return doc
    }

    override suspend fun details(ref: MangaRef): MangaDetails {
        val doc = titlePage(ref.id, fresh = true)
        // <dl>: "Alternative", "Author(s)", "Artist(s)", "Genre(s)", "Type", "Status" rows (a title may lack any of them)
        val facts = doc.select("div.series-facts dl > div").associate { row ->
            row.selectFirst("dt")?.text().orEmpty().trim().lowercase() to row.selectFirst("dd")
        }
        fun fact(key: String) = facts[key]?.text()?.trim().orEmpty()
        fun names(key: String) = fact(key).split(',').map { it.trim() }.filter { it.isNotEmpty() }

        val title = doc.selectFirst("section.series-banner h1")?.text()?.trim().orEmpty().ifEmpty { ref.title }
        val genres = facts["genre(s)"]?.select("a")?.map { it.text().trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val count = doc.select("ol.chapter-rows li[data-episode]").size
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, title, cover = doc.selectFirst("img.series-poster-image")?.attr("abs:src").orEmpty().ifEmpty { ref.cover },
                tags = genres, subtitle = if (count > 0) "$count chapters" else ref.subtitle),
            // "동아리,Drama Queens,Theater Society" or "사신표월 ; Death God of the Drifting Moon"
            altTitles = fact("alternative").split(Regex("\\s*[;,]\\s*")).map { it.trim() }.filter { it.isNotEmpty() && !it.equals(title, true) },
            description = doc.select("section.series-synopsis p").map { it.text().trim() }.filter { it.isNotEmpty() }.joinToString("\n\n"),
            authors = names("author(s)"),
            artists = names("artist(s)"),
            genres = genres,
            status = fact("status"),
            type = fact("type"),
            url = webUrl(ref),
            rating = doc.selectFirst("div.series-score span.stars small")?.text()?.trim()?.toFloatOrNull()?.takeIf { it > 0 }
                ?.let { "★ %.1f".format(it) }.orEmpty(),
        )
        if (Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    // ---------- chapters ----------

    override suspend fun chapters(ref: MangaRef): List<Chapter> = parseChapters(titlePage(ref.id))
    override suspend fun latestChapters(ref: MangaRef): List<Chapter> = parseChapters(titlePage(ref.id, fresh = true))

    /** Every chapter is in the title page: <li data-episode data-sequence="195"><a href=".../chapter-195/">Chapter 195</a><small>4 pages</small>. */
    private fun parseChapters(doc: Document): List<Chapter> =
        doc.select("ol.chapter-rows li[data-episode]").mapNotNull { li ->
            val a = li.selectFirst("a[href]") ?: return@mapNotNull null
            val slug = slugOf(a.attr("href")).ifEmpty { return@mapNotNull null }
            val name = a.text().trim().ifEmpty { slug.replace('-', ' ') }
            Chapter(
                id = slug,
                name = name,
                number = li.attr("data-episode-number").toFloatOrNull() ?: li.attr("data-sequence").toFloatOrNull() ?: chapterNumber(name) ?: -1f,
                // the site shows no dates
                pages = li.selectFirst("small")?.text()?.trim()?.substringBefore(' ')?.toIntOrNull() ?: 0,
            ) to (li.attr("data-sequence").toFloatOrNull() ?: 0f)
        }.distinctBy { it.first.id }
            // newest first, as the page's own script orders them (the sort keeps the page's order for equal numbers)
            .sortedByDescending { it.second }.map { it.first }

    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        val doc = page("/manga/${ref.id}/${chapter.id}/") ?: throw SourceException("Chapter not found on Hentai Webtoon")
        // long strips: <img src="/assets/images/chapters/<slug>/<chapter>/0001.jpg" width="720" height="28630">
        val pages = doc.select("div.scroll-pages img").mapNotNull { i ->
            val url = i.attr("abs:src").ifEmpty { i.attr("abs:data-src") }
            if (url.startsWith("http")) Triple(url, i.attr("width").toIntOrNull() ?: 0, i.attr("height").toIntOrNull() ?: 0) else null
        }.distinctBy { it.first }
        if (pages.isEmpty()) throw SourceException("No pages in this chapter")
        return pages.mapIndexed { n, p -> Page(n, p.first, width = p.second, height = p.third) }
    }

    override fun webUrl(ref: MangaRef) = "$baseUrl/manga/${ref.id}/"

    /** "Chapter 90.5", "Chapter 01" -> the number. */
    private fun chapterNumber(name: String): Float? =
        (Regex("(?i)(?:chapter|chap|ch|ep|episode)\\.?\\s*(\\d+(?:\\.\\d+)?)").find(name) ?: Regex("(\\d+(?:\\.\\d+)?)").find(name))
            ?.groupValues?.get(1)?.toFloatOrNull()
}
