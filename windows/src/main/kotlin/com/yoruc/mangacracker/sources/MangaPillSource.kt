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
import java.util.concurrent.ConcurrentHashMap

/**
 * mangapill.com: plain HTML pages, every chapter on the title page, pages as plain pictures (they want the site as
 * Referer). The search wants a word, a genre, a type or a status; it has no "without this genre" and no sort.
 */
object MangaPillSource : Source {
    override val id = "mangapill"
    override val name = "MangaPill"
    override val baseUrl = "https://mangapill.com"
    override val blurb = "mangapill.com · manga, manhua, one-shots"
    override val color = 0xFF2563EB
    override val nsfw = false
    override val canExclude = false

    init {
        // covers and pages answer 403 without the site as Referer
        Http.referers["readdetectiveconan.com"] = "$baseUrl/"
        listOf("search", "manga/", "chapters").forEach { Http.rateLimits["mangapill.com/$it"] = 400L }
    }

    override val selects = listOf(
        SelectDef("type", "Type", listOf("" to "All", "manga" to "Manga", "manhua" to "Manhua", "one-shot" to "One-shot",
            "doujinshi" to "Doujinshi", "novel" to "Novel", "oel" to "OEL")),
        SelectDef("status", "Status", listOf("" to "All", "publishing" to "Publishing", "finished" to "Finished",
            "on hiatus" to "On hiatus", "discontinued" to "Discontinued", "not yet published" to "Not yet published")),
    )

    // ---------- lists ----------

    private val MANGA = Regex("""/manga/(\d+/[^/?#"]+)""")

    /** One card: the cover link, the title, the English title, small boxes (type, year, status) and the genres. */
    private fun card(el: Element): MangaRef? {
        val a = el.selectFirst("a[href^=/manga/]") ?: return null
        val mid = MANGA.find(a.attr("href"))?.groupValues?.get(1) ?: return null
        val title = el.selectFirst("div.font-black, div.font-bold")?.text()?.trim().orEmpty()
        if (title.isEmpty()) return null
        val genres = el.select("div.bg-card.rounded").map { it.text().trim() }.filter { it.isNotEmpty() }
        return MangaRef(
            source = id, id = mid, title = title,
            cover = el.selectFirst("img")?.let { it.attr("abs:data-src").ifEmpty { it.attr("abs:src") } }.orEmpty(),
            tags = genres,
            subtitle = el.selectFirst("a[href^=/chapters/] div.font-black")?.text()?.trim().orEmpty(),
        )
    }

    private fun cards(doc: Document, within: String = ""): List<MangaRef> =
        doc.select("$within div:has(> a[href^=/manga/]):has(img)".trim()).mapNotNull { card(it) }.distinctBy { it.id }

    private suspend fun list(path: String): PageResult {
        val doc = Http.getDoc(baseUrl + path)
        val next = doc.select("a.btn").any { it.text().trim().equals("Next", true) }
        return Safety.filter(PageResult(cards(doc), next))
    }

    /** "Trending Mangas" on the home page (one page: the site has no popular list). */
    override suspend fun popular(page: Int): PageResult {
        if (page > 1) return PageResult(emptyList(), false)
        val doc = Http.getDoc("$baseUrl/")
        val box = doc.select("h4").firstOrNull { it.text().contains("Trending", true) }?.parent()?.parent()
        val items = (box?.select("div:has(> a[href^=/manga/]):has(img)")?.mapNotNull { card(it) } ?: cards(doc)).distinctBy { it.id }
        return Safety.filter(PageResult(items, false))
    }

    /** The 120 most recent chapters, one entry a title (one page), then the newly added titles. */
    override suspend fun latest(page: Int): PageResult = when (page) {
        1 -> {
            val doc = Http.getDoc("$baseUrl/chapters")
            val items = doc.select("div:has(> a[href^=/chapters/]):has(img)").mapNotNull { el ->
                val a = el.selectFirst("a[href^=/manga/]") ?: return@mapNotNull null
                val mid = MANGA.find(a.attr("href"))?.groupValues?.get(1) ?: return@mapNotNull null
                MangaRef(
                    source = id, id = mid, title = a.selectFirst("div.font-bold")?.text()?.trim().orEmpty().ifEmpty { return@mapNotNull null },
                    cover = el.selectFirst("img")?.let { it.attr("abs:data-src").ifEmpty { it.attr("abs:src") } }.orEmpty(),
                    subtitle = el.selectFirst("a[href^=/chapters/] div.font-black")?.text()?.trim()?.replace("#", "Ch. ").orEmpty(),
                )
            }.distinctBy { it.id }
            Safety.filter(PageResult(items, true))
        }
        2 -> list("/mangas/new").copy(hasNext = false)
        else -> PageResult(emptyList(), false)
    }

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        val words = listOf(query.text.trim(), query.artist.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        val genres = query.include.mapNotNull { t -> GENRES.firstOrNull { it.equals(t.id, true) || it.equals(t.label, true) } }
        if (query.include.any { Safety.isMinorTag(it.id) || Safety.isMinorTag(it.label) }) return PageResult(emptyList(), false)
        val type = query.selects["type"].orEmpty()
        val status = query.selects["status"].orEmpty()
        // the search answers nothing when nothing is asked
        if (words.isEmpty() && genres.isEmpty() && type.isEmpty() && status.isEmpty()) return latest(page)
        val path = "/search?q=${words.urlEncode()}&type=${type.urlEncode()}&status=${status.urlEncode()}" +
            genres.joinToString("") { "&genre=" + it.urlEncode() } + (if (page > 1) "&page=$page" else "")
        return list(path)
    }

    // ---------- tags ----------

    /** The search form's genre boxes (2026-12-24). */
    private val GENRES = listOf("Action", "Adventure", "Cars", "Comedy", "Dementia", "Demons", "Doujinshi", "Drama", "Ecchi", "Fantasy",
        "Game", "Gender Bender", "Harem", "Historical", "Horror", "Isekai", "Josei", "Kids", "Magic", "Martial Arts", "Mecha", "Military",
        "Music", "Mystery", "Parody", "Police", "Psychological", "Romance", "Samurai", "School", "Sci-Fi", "Seinen", "Shoujo", "Shoujo Ai",
        "Shounen", "Shounen Ai", "Slice of Life", "Space", "Sports", "Super Power", "Supernatural", "Thriller", "Tragedy", "Vampire", "Yaoi", "Yuri")

    override suspend fun tags(): List<Tag> = Safety.cleanTags(GENRES.map { Tag(it, it, "Genre") })

    // ---------- details ----------

    private val docs = ConcurrentHashMap<String, Pair<Long, Document>>()

    private suspend fun titlePage(mid: String, fresh: Boolean = false): Document {
        val hit = docs[mid]
        if (!fresh && hit != null && System.currentTimeMillis() - hit.first < 60_000) return hit.second
        val doc = Http.getDoc("$baseUrl/manga/$mid")
        if (doc.selectFirst("h1") == null || doc.selectFirst("#chapters") == null) throw SourceException("Title not found on MangaPill")
        if (docs.size > 100) docs.clear()
        docs[mid] = System.currentTimeMillis() to doc
        return doc
    }

    override suspend fun details(ref: MangaRef): MangaDetails {
        val doc = titlePage(ref.id, fresh = true)
        val h1 = doc.selectFirst("h1")
        val title = h1?.text()?.trim().orEmpty().ifEmpty { ref.title }
        fun field(label: String) = doc.select("label").firstOrNull { it.text().trim().equals(label, true) }?.nextElementSibling()?.text()?.trim().orEmpty()
        val genres = doc.select("a[href^=/search?genre=]").map { it.text().trim() }.filter { it.isNotEmpty() }.distinct()
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, title,
                cover = doc.selectFirst("div.container img[data-src]")?.attr("abs:data-src")?.ifEmpty { null } ?: ref.cover,
                tags = genres, subtitle = ref.subtitle),
            // the line under the title is the English name
            altTitles = listOfNotNull(h1?.nextElementSibling()?.takeIf { it.tagName() == "div" }?.text()?.trim()?.ifEmpty { null }).filter { !it.equals(title, true) },
            description = doc.selectFirst("p.text--secondary, div.mb-3 > p")?.text()?.trim().orEmpty(),
            genres = genres,
            status = field("Status").replaceFirstChar { it.uppercase() },
            type = field("Type").replaceFirstChar { it.uppercase() },
            url = webUrl(ref),
            extra = listOfNotNull(field("Year").takeIf { it.isNotEmpty() }?.let { "Year" to it }),
        )
        if (Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    private val NUMBER = Regex("""(?i)chapter\s*(\d+(?:\.\d+)?)""")

    /** The title page lists every chapter, newest first, without dates. */
    override suspend fun chapters(ref: MangaRef): List<Chapter> =
        titlePage(ref.id).select("#chapters a[href^=/chapters/]").mapNotNull { a ->
            val cid = a.attr("href").substringAfter("/chapters/").substringBefore('?').trim('/')
            val name = a.text().trim()
            if (cid.isEmpty() || name.isEmpty()) null else Chapter(id = cid, name = name, number = NUMBER.find(name)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f)
        }.distinctBy { it.id }

    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        val doc = Http.getDoc("$baseUrl/chapters/${chapter.id}")
        val pages = doc.select("img.js-page").mapNotNull { img ->
            val u = img.attr("abs:data-src").ifEmpty { img.attr("abs:src") }.trim()
            if (u.startsWith("http")) Triple(u, img.attr("width").toIntOrNull() ?: 0, img.attr("height").toIntOrNull() ?: 0) else null
        }
        if (pages.isEmpty()) throw SourceException("No pages in this chapter")
        return pages.mapIndexed { i, (u, w, h) -> Page(i, u, w, h) }
    }

    override fun webUrl(ref: MangaRef) = "$baseUrl/manga/${ref.id}"
}
