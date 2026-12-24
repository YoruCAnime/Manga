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
import com.yoruc.mangacracker.core.urlEncode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * weebcentral.com through the page pieces its own pages load: /search/data (lists, 32 a page), the title page,
 * /series/<id>/full-chapter-list and /chapters/<id>/images. Every list asks the site to leave its two minors tags out,
 * and the cards carry their tags, so [Safety] sees them too.
 */
object WeebCentralSource : Source {
    override val id = "weebcentral"
    override val name = "Weeb Central"
    override val baseUrl = "https://weebcentral.com"
    override val blurb = "weebcentral.com · manga, manhwa, manhua"
    override val color = 0xFF0EA5E9
    override val nsfw = false

    private const val LIMIT = 32
    /** The site's own names of its minors tags: asked out of every list, never offered. */
    private val HIDDEN = listOf("Lolicon", "Shotacon")

    init {
        Http.referers["weebcentral.com"] = "$baseUrl/"
        listOf("search", "series", "chapters").forEach { Http.rateLimits["weebcentral.com/$it"] = 400L }
    }

    override val selects = listOf(
        SelectDef("sort", "Sort", listOf("" to "Best match / popular", "Latest Updates" to "Latest updates", "Recently Added" to "Recently added",
            "Subscribers" to "Subscribers", "Alphabet" to "A-Z")),
        SelectDef("status", "Status", listOf("" to "Any", "Ongoing" to "Ongoing", "Complete" to "Complete", "Hiatus" to "Hiatus", "Canceled" to "Canceled")),
        SelectDef("type", "Type", listOf("" to "Any", "Manga" to "Manga", "Manhwa" to "Manhwa", "Manhua" to "Manhua", "OEL" to "OEL")),
    )

    // ---------- lists ----------

    private val SERIES = Regex("""/series/([A-Z0-9]+)""")

    private fun card(el: Element): MangaRef? {
        val a = el.selectFirst("a[href*=/series/]") ?: return null
        val sid = SERIES.find(a.attr("href"))?.groupValues?.get(1) ?: return null
        val title = el.selectFirst("a.link-hover[href*=/series/]")?.text()?.trim().orEmpty()
            .ifEmpty { el.selectFirst("img")?.attr("alt")?.removeSuffix(" cover")?.trim().orEmpty() }
        if (title.isEmpty()) return null
        fun field(label: String): Element? = el.select("strong").firstOrNull { it.text().trim().startsWith(label, true) }?.parent()
        val tags = field("Tag")?.select("span")?.map { it.text().trim().trimEnd(',') }?.filter { it.isNotEmpty() }.orEmpty()
        return MangaRef(
            source = id, id = sid, title = title,
            cover = "https://temp.compsci88.com/cover/fallback/$sid.jpg",
            tags = tags,
            subtitle = listOfNotNull(field("Type")?.selectFirst("span")?.text(), field("Status")?.selectFirst("span")?.text())
                .map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · "),
        )
    }

    private suspend fun list(params: List<Pair<String, String>>, page: Int): PageResult {
        val all = listOf("limit" to LIMIT.toString(), "offset" to ((page - 1) * LIMIT).toString(), "display_mode" to "Full Display") +
            params + HIDDEN.map { "excluded_tag" to it }
        val doc = Http.getDoc("$baseUrl/search/data?" + all.joinToString("&") { (k, v) -> "$k=${v.urlEncode()}" })
        // the top-level cards (each holds smaller <article> boxes for the cover)
        val items = doc.select("article:has(section)").mapNotNull { card(it) }.distinctBy { it.id }
        // "View More Results": a button that loads the next piece
        val next = doc.select("button[hx-get*=/search/data]").isNotEmpty()
        return Safety.filter(PageResult(items, next))
    }

    private fun base(sort: String, text: String = "") = listOf("text" to text, "sort" to sort, "order" to (if (sort == "Alphabet") "Ascending" else "Descending"),
        "official" to "Any", "anime" to "Any", "adult" to "Any")

    override suspend fun popular(page: Int) = list(base("Popularity"), page)
    override suspend fun latest(page: Int) = list(base("Latest Updates"), page)

    private fun unsafe(name: String) = Safety.isMinorTag(name) || HIDDEN.any { it.equals(name.trim(), true) }

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        val text = query.text.trim()
        if (query.include.any { unsafe(it.id) || unsafe(it.label) }) return PageResult(emptyList(), false)
        val sort = query.selects["sort"].orEmpty().ifEmpty { if (text.isNotEmpty()) "Best Match" else "Popularity" }
        val p = base(sort, text).toMutableList()
        if (query.artist.isNotBlank()) p += "author" to query.artist.trim()
        query.selects["status"]?.takeIf { it.isNotEmpty() }?.let { p += "included_status" to it }
        query.selects["type"]?.takeIf { it.isNotEmpty() }?.let { p += "included_type" to it }
        query.include.mapNotNull { tagName(it) }.forEach { p += "included_tag" to it }
        query.exclude.mapNotNull { tagName(it) }.filterNot { it in HIDDEN }.forEach { p += "excluded_tag" to it }
        return list(p, page)
    }

    // ---------- tags ----------

    /** The search form's tags (2026-12-24), without the minors ones. */
    private val TAG_NAMES = listOf("Action", "Adult", "Adventure", "Comedy", "Doujinshi", "Drama", "Ecchi", "Fantasy", "Gender Bender", "Harem",
        "Hentai", "Historical", "Horror", "Isekai", "Josei", "Martial Arts", "Mature", "Mecha", "Mystery", "Psychological", "Romance",
        "School Life", "Sci-fi", "Seinen", "Shoujo", "Shoujo Ai", "Shounen", "Shounen Ai", "Slice of Life", "Smut", "Sports", "Supernatural",
        "Tragedy", "Yaoi", "Yuri", "Other")

    private fun tagName(t: Tag): String? = TAG_NAMES.firstOrNull { it.equals(t.id, true) || it.equals(t.label, true) }

    override suspend fun tags(): List<Tag> = Safety.cleanTags(TAG_NAMES.map { Tag(it, it, "Tag") })

    // ---------- details ----------

    private val docs = ConcurrentHashMap<String, Pair<Long, Document>>()

    private suspend fun titlePage(sid: String): Document {
        val hit = docs[sid]
        if (hit != null && System.currentTimeMillis() - hit.first < 60_000) return hit.second
        val doc = Http.getDoc("$baseUrl/series/$sid")
        if (doc.selectFirst("h1") == null) throw SourceException("Title not found on Weeb Central")
        if (docs.size > 100) docs.clear()
        docs[sid] = System.currentTimeMillis() to doc
        return doc
    }

    override suspend fun details(ref: MangaRef): MangaDetails {
        val doc = titlePage(ref.id)
        val title = doc.selectFirst("h1")?.text()?.trim().orEmpty().ifEmpty { ref.title }
        /** The list item whose bold label starts with [label]. */
        fun item(label: String): Element? = doc.select("li > strong").firstOrNull { it.text().trim().startsWith(label, true) }?.parent()
        fun links(label: String) = item(label)?.select("a")?.map { it.text().trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val tags = links("Tag")
        // the site's own "Adult Content: Yes" counts as an 18+ mark for the content guard
        val adult = links("Adult Content").any { it.equals("Yes", true) }
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, title,
                cover = doc.selectFirst("meta[property='og:image']")?.attr("content")?.ifEmpty { null } ?: ref.cover,
                tags = tags + (if (adult) listOf("Adult") else emptyList()), subtitle = ref.subtitle),
            altTitles = item("Associated Name")?.select("ul li")?.map { it.text().trim() }?.filter { it.isNotEmpty() && !it.equals(title, true) }.orEmpty(),
            description = item("Description")?.selectFirst("p")?.wholeText()?.trim().orEmpty(),
            authors = links("Author"),
            genres = tags,
            status = links("Status").firstOrNull().orEmpty(),
            type = links("Type").firstOrNull().orEmpty(),
            url = webUrl(ref),
            extra = listOfNotNull(
                item("Released")?.selectFirst("span")?.text()?.trim()?.takeIf { it.isNotEmpty() }?.let { "Released" to it },
                links("Official Translation").firstOrNull()?.let { "Official translation" to it },
            ),
        )
        if (Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    private val CHAPTER = Regex("""/chapters/([A-Z0-9]+)""")
    private val NUMBER = Regex("""(\d+(?:\.\d+)?)\s*$""")

    /** The whole list, newest first, with the upload times. */
    override suspend fun chapters(ref: MangaRef): List<Chapter> =
        Http.getDoc("$baseUrl/series/${ref.id}/full-chapter-list").select("a[href*=/chapters/]").mapNotNull { a ->
            val cid = CHAPTER.find(a.attr("href"))?.groupValues?.get(1) ?: return@mapNotNull null
            val name = a.selectFirst("span.grow > span")?.text()?.trim().orEmpty().ifEmpty { return@mapNotNull null }
            Chapter(
                id = cid, name = name, number = NUMBER.find(name)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f,
                date = a.selectFirst("time[datetime]")?.attr("datetime")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L,
            )
        }.distinctBy { it.id }

    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        val doc = Http.getDoc("$baseUrl/chapters/${chapter.id}/images?is_prev=False&current_page=1&reading_style=long_strip")
        val pages = doc.select("img[src]").mapNotNull { img ->
            val u = img.attr("abs:src").trim()
            if (u.startsWith("http") && !u.contains("/static/")) Triple(u, img.attr("width").toIntOrNull() ?: 0, img.attr("height").toIntOrNull() ?: 0) else null
        }
        if (pages.isEmpty()) throw SourceException("No pages in this chapter")
        return pages.mapIndexed { i, (u, w, h) -> Page(i, u, w, h) }
    }

    override fun webUrl(ref: MangaRef) = "$baseUrl/series/${ref.id}"
}
