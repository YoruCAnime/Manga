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
import com.yoruc.mangacracker.core.arr
import com.yoruc.mangacracker.core.bool
import com.yoruc.mangacracker.core.float
import com.yoruc.mangacracker.core.get
import com.yoruc.mangacracker.core.int
import com.yoruc.mangacracker.core.isoToMillis
import com.yoruc.mangacracker.core.long
import com.yoruc.mangacracker.core.str
import com.yoruc.mangacracker.core.text
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import java.util.concurrent.ConcurrentHashMap

/**
 * omegascans.org through the JSON API its own pages use (api.omegascans.org, HeanCMS): adult manhwa in English, comics
 * only (the site's few novels are left out). The newest chapters of a title are often paid for a few days: they are
 * listed, marked "(paid)", and opening one says so. Spec: _dev_tools/specs/omegascans.md
 */
object OmegaScansSource : Source {
    override val id = "omegascans"
    override val name = "Omega Scans"
    override val baseUrl = "https://omegascans.org"
    override val blurb = "omegascans.org · adult manhwa"
    override val color = 0xFF9B5DE5
    override val nsfw = true
    /** The API only takes tags to include. */
    override val canExclude = false
    private const val API = "https://api.omegascans.org"
    private const val PER_PAGE = 20
    private const val PAID = "This chapter is paid on Omega Scans"

    init {
        // pages of the API only: pictures are on media.omegascans.org and need no Referer
        Http.rateLimits["api.omegascans.org"] = 300L
    }

    override val selects = listOf(
        SelectDef("sort", "Sort", listOf(
            "total_views" to "Popular", "latest" to "Latest update", "created_at" to "New titles", "title" to "A-Z",
        )),
        SelectDef("status", "Status", listOf("" to "Any", "Ongoing" to "Ongoing", "Completed" to "Completed", "Hiatus" to "Hiatus", "Dropped" to "Dropped")),
    )

    // ---------- API ----------

    private suspend fun api(url: String): JsonElement {
        val (code, body) = Http.getRaw(url, mapOf("Accept" to "application/json"))
        if (code == 404) throw SourceException("Not found on Omega Scans")
        if (code == 429) throw SourceException("Omega Scans is busy (too many requests): try again in a moment")
        if (code !in 200..299) throw SourceException("HTTP $code from Omega Scans")
        return Http.json.parseToJsonElement(body)
    }

    /** Pictures come as full addresses; an upload kept on the API's own disk would be a bare path. */
    private fun abs(u: String) = when {
        u.isEmpty() || u.startsWith("http") -> u
        else -> "$API/${u.trimStart('/')}"
    }

    /** series slug -> its number (the chapter list is asked by number) */
    private val seriesIds = ConcurrentHashMap<String, Int>()

    private fun row(s: JsonElement): MangaRef? {
        val slug = s.str("series_slug").ifEmpty { return null }
        s.int("id").takeIf { it > 0 }?.let { seriesIds[slug] = it }
        // the newest chapter anyone can read; a title with nothing free yet shows its newest paid one
        val newest = (s["free_chapters"].arr.firstOrNull() ?: s["paid_chapters"].arr.firstOrNull()).str("chapter_name")
        return MangaRef(source = id, id = slug, title = s.str("title").trim(), cover = abs(s.str("thumbnail")), subtitle = newest)
    }

    // ---------- lists ----------

    private suspend fun list(page: Int, text: String = "", sort: String = "total_views", status: String = "", tags: List<Int> = emptyList()): PageResult {
        val b = "$API/query".toHttpUrl().newBuilder()
            .addQueryParameter("query_string", text)
            .addQueryParameter("orderBy", sort)
            .addQueryParameter("order", if (sort == "title") "asc" else "desc")
            // comics only: the reader shows pictures, not the site's novels
            .addQueryParameter("series_type", "Comic")
            .addQueryParameter("adult", "true")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("perPage", PER_PAGE.toString())
            .addQueryParameter("tags_ids", tags.joinToString(",", "[", "]"))
        if (status.isNotEmpty()) b.addQueryParameter("status", status)
        val r = api(b.build().toString())
        val meta = r["meta"]
        return PageResult(r["data"].arr.mapNotNull { row(it) }, meta.int("current_page") < meta.int("last_page"))
    }

    override suspend fun popular(page: Int) = list(page, sort = "total_views")
    override suspend fun latest(page: Int) = list(page, sort = "latest")

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        // no author field of its own: the word search also finds a title by its author line
        val text = listOf(query.text.trim(), query.artist.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        if (query.include.isNotEmpty() && tagCache == null) runCatching { tags() }
        val tags = query.include.mapNotNull { resolve(it) }
        // a tag the site does not know would be dropped and every title would come back: nothing is the honest answer
        if (tags.size < query.include.size) return PageResult(emptyList(), false)
        // several tags = titles that carry all of them
        return list(page, text, query.selects["sort"] ?: "total_views", query.selects["status"].orEmpty(), tags.distinct())
    }

    // ---------- tags ----------

    /** Tags seen on the site, 2026-12 (id, name); the API's own /tags lists only its filter's five. */
    private val KNOWN = listOf(
        1 to "Romance", 2 to "Drama", 3 to "Fantasy", 4 to "Hardcore", 8 to "Harem", 10 to "Novel Adaptation", 11 to "Netori",
        13 to "Isekai", 16 to "MILF", 19 to "Comedy",
    )

    @Volatile private var tagCache: List<Tag>? = null
    /** tag name (lower case) -> id, from the lists above and from every title opened */
    private val tagIds = ConcurrentHashMap<String, Int>().apply { KNOWN.forEach { put(it.second.lowercase(), it.first) } }

    override suspend fun tags(): List<Tag> {
        tagCache?.let { return it }
        val live = runCatching {
            api("$API/tags").arr.mapNotNull { t ->
                val label = t.str("name").trim().ifEmpty { return@mapNotNull null }
                (t.int("id").takeIf { it > 0 } ?: return@mapNotNull null) to label
            }
        }.getOrDefault(emptyList())
        live.forEach { tagIds[it.second.lowercase()] = it.first }
        val all = (live + KNOWN).distinctBy { it.first }.sortedBy { it.second.lowercase() }.map { Tag(it.first.toString(), it.second, "Genre") }
        return Safety.cleanTags(all).also { if (live.isNotEmpty()) tagCache = it }
    }

    override fun tagQuery(name: String): SearchQuery {
        val tagId = tagIds[name.lowercase()] ?: return SearchQuery(text = name)
        return SearchQuery(include = listOf(Tag(tagId.toString(), name)))
    }

    /** A tag from the picker or tagQuery (its number), or just a name: -> the number. */
    private fun resolve(t: Tag): Int? = t.id.toIntOrNull() ?: tagIds[t.label.lowercase()] ?: tagIds[t.id.lowercase()]

    // ---------- details ----------

    /** slug -> the API's entry (details and the chapter list share it) */
    private val titles = ConcurrentHashMap<String, JsonElement>()

    private suspend fun entry(slug: String, fresh: Boolean = false): JsonElement {
        if (!fresh) titles[slug]?.let { return it }
        val s = api("$API/series/$slug")
        if (s.str("series_slug").isEmpty()) throw SourceException("Title not found on Omega Scans")
        if (titles.size > 60) titles.clear()
        titles[slug] = s
        s.int("id").takeIf { it > 0 }?.let { seriesIds[slug] = it }
        return s
    }

    /** "ERO404 & Yoan, Someone" -> the names. */
    private fun names(s: String): List<String> = s.split(Regex("\\s*(?:&|,|/|;)\\s*")).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    override suspend fun details(ref: MangaRef): MangaDetails {
        val s = entry(ref.id, fresh = true)
        val type = s.str("series_type")
        if (type.isNotEmpty() && !type.equals("Comic", true)) throw SourceException("This title is a novel on Omega Scans, not a comic")
        val title = s.str("title").trim().ifEmpty { ref.title }
        val genres = s["tags"].arr.mapNotNull { t ->
            t.str("name").trim().ifEmpty { null }?.also { n -> t.int("id").takeIf { it > 0 }?.let { tagIds[n.lowercase()] = it } }
        }
        // the description is a piece of HTML (<p>, &nbsp;)
        val story = Jsoup.parse(s.str("description")).let { d -> d.select("p").map { it.text().trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(d.text().trim()) } }
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, title, cover = abs(s.str("thumbnail")).ifEmpty { ref.cover }, tags = genres, subtitle = ref.subtitle),
            altTitles = s.str("alternative_names").split('|').map { it.trim() }.filter { it.isNotEmpty() && !it.equals(title, true) },
            description = story.filter { it.isNotEmpty() }.joinToString("\n\n"),
            // one "author" line for writers and artists alike
            authors = names(s.str("author")),
            genres = genres,
            status = s.str("status"),
            type = "Manhwa",
            url = webUrl(ref),
            rating = s.float("rating").takeIf { it > 0 }?.let { "★ %.1f".format(it) }.orEmpty(),
            extra = listOfNotNull(
                s.str("studio").trim().takeIf { it.isNotEmpty() }?.let { "Publisher" to it },
                s.str("release_year").trim().takeIf { it.isNotEmpty() && it != "0" }?.let { "Year" to it },
                s.long("total_views").takeIf { it > 0 }?.let { "Views" to "%,d".format(it) },
            ),
        )
        if (Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    // ---------- chapters ----------

    private suspend fun seriesId(slug: String): Int =
        seriesIds[slug] ?: entry(slug).int("id").takeIf { it > 0 } ?: throw SourceException("Title not found on Omega Scans")

    private fun chapterRows(r: JsonElement): List<Chapter> = r["data"].arr.mapNotNull { c ->
        val slug = c.str("chapter_slug").ifEmpty { return@mapNotNull null }
        val name = listOf(c.str("chapter_name").trim(), c.str("chapter_title").trim()).filter { it.isNotEmpty() }.joinToString(" - ")
            .ifEmpty { slug.replace('-', ' ') }
        Chapter(
            id = slug,
            // a paid chapter is listed like on the site, with a word that says so (it turns free a few days later)
            name = if (c.int("price") > 0) "$name (paid)" else name,
            number = chapterNumber(name) ?: chapterNumber(slug.replace('-', '.')) ?: -1f,
            date = isoToMillis(c.str("created_at")),
        )
    }

    override suspend fun chapters(ref: MangaRef): List<Chapter> {
        val sid = seriesId(ref.id)
        val all = ArrayList<Chapter>()
        var page = 1
        // one call holds every chapter of today's titles (160 seen); the loop is for a longer one
        while (page <= 20) {
            val r = api("$API/chapter/query?page=$page&perPage=1000&series_id=$sid")
            all += chapterRows(r)
            if (r["meta"].int("current_page") >= r["meta"].int("last_page")) break
            page++
        }
        return all.distinctBy { it.id }
    }

    /** The 30 newest are plenty for the update check. */
    override suspend fun latestChapters(ref: MangaRef): List<Chapter> =
        chapterRows(api("$API/chapter/query?page=1&perPage=30&series_id=${seriesId(ref.id)}")).distinctBy { it.id }

    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        val r = api("$API/chapter/${ref.id}/${chapter.id}")
        // a paid chapter answers {"paywall": true, ...} with no pictures: it is the site's to sell, so that is all we say
        if (r.bool("paywall")) throw SourceException(PAID)
        val c = r["chapter"]
        val urls = c["chapter_data"]["images"].arr.map { abs(it.text.trim()) }.filter { it.isNotEmpty() }
        if (urls.isEmpty()) throw SourceException(if (c.int("price") > 0) PAID else "No pages in this chapter")
        return urls.mapIndexed { i, u -> Page(i, u) }
    }

    override fun webUrl(ref: MangaRef) = "$baseUrl/series/${ref.id}"

    /** "Chapter 122.5", "Chapter 12 - Finale" -> the number; from a slug "chapter.122.5". */
    private fun chapterNumber(name: String): Float? =
        (Regex("(?i)(?:chapter|chap|ch|ep|episode)\\.?\\s*(\\d+(?:\\.\\d+)?)").find(name) ?: Regex("(\\d+(?:\\.\\d+)?)").find(name))
            ?.groupValues?.get(1)?.toFloatOrNull()
}
