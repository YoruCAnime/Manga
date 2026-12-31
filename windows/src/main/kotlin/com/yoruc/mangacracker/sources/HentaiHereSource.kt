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
import com.yoruc.mangacracker.core.TagGroup
import com.yoruc.mangacracker.core.WebCookieJar
import com.yoruc.mangacracker.core.arr
import com.yoruc.mangacracker.core.get
import com.yoruc.mangacracker.core.int
import com.yoruc.mangacracker.core.isoToMillis
import com.yoruc.mangacracker.core.str
import com.yoruc.mangacracker.core.strings
import com.yoruc.mangacracker.core.text
import com.yoruc.mangacracker.core.urlEncode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * hentaihere.com (rebuilt in 2026; a sister of Hentai2Read with the same search, but plain HTML pages): hentai manga
 * and doujinshi in English, series with chapters. Every list is the search page, whose cards carry their tags, so the
 * minors guard is in every query (without=17,44) and again on every card and title. The site opens with an "Adults
 * only" box (cookie `adult`): the app asks once ([ageNotice]) and only then answers it. Its videos are left alone.
 * Spec: _dev_tools/specs/hentaihere.md
 */
object HentaiHereSource : Source {
    override val id = "hentaihere"
    override val name = "HentaiHere"
    override val baseUrl = "https://hentaihere.com"
    override val blurb = "hentaihere.com · hentai manga, doujinshi"
    override val color = 0xFFE11D48
    override val nsfw = true
    override val ageNotice = "HentaiHere opens with an \"Adults only\" box: enter only if you are at least 18 years old. " +
        "This source answers it for you, so it is for adults aged 18 and over."

    /** Lolicon (17) and Shotacon (44): excluded in every list query, dropped from every list and refused in details. */
    private val HIDDEN_IDS = setOf("17", "44")
    private const val GUARD = "17,44"
    /** The tags the Settings switches hide, by site id (GET /search/tags, 2026-12): Futanari, Futa on Female / Male; Furry. */
    private const val FUTA_IDS = "14,13478,2309,1850"
    private const val FURRY_IDS = "2315"

    /** [GUARD] plus the tags Settings hides, for every list query's "without". */
    private fun without(): String =
        listOfNotNull(GUARD, if (Safety.hideFuta) FUTA_IDS else null, if (Safety.hideFurry) FURRY_IDS else null).joinToString(",")

    init {
        // covers and pages answer 403 to a foreign Referer (the site's own, or none at all, is fine)
        Http.referers["hermes.hentai.direct"] = "$baseUrl/"
        // pages only: a host-wide gap does not count for pictures
        Http.rateLimits["hentaihere.com"] = 700L
    }

    override val selects = listOf(
        SelectDef("sort", "Sort", listOf("" to "Newest", "latest" to "Recently updated", "most-viewed" to "Most read",
            "top-rated" to "Highest rated", "alphabetical" to "A to Z", "most-chapters" to "Most chapters",
            "most-pages" to "Most pages", "fewest-pages" to "Fewest pages", "oldest" to "Oldest")),
        SelectDef("type", "Type", listOf("" to "Any", "original" to "Original", "doujinshi" to "Doujinshi", "imageset" to "Image sets")),
        SelectDef("status", "Status", listOf("" to "Any", "ongoing" to "Ongoing", "completed" to "Completed")),
        SelectDef("match", "Included tags", listOf("" to "All of them", "any" to "Any of them")),
    )

    private val NONE = PageResult(emptyList(), false)

    // ---------- pages ----------

    /** The "I am 18 or older, enter" answer of the site's box (what its link stores). */
    private fun adult() {
        if (WebCookieJar.get(baseUrl, "adult") != "1") WebCookieJar.set(baseUrl, "adult", "1", "hentaihere.com")
    }

    /** A page of the site; null on 404 (unknown id). */
    private suspend fun page(path: String): Document? {
        adult()
        val (code, html) = Http.getRaw(baseUrl + path)
        if (code == 404) return null
        if (code !in 200..299) throw SourceException("HentaiHere answered $code")
        return Jsoup.parse(html, baseUrl + path)
    }

    // ---------- lists ----------

    /** lower-case tag / parody / character name -> site id, learnt from the tag list, the cards and the title pages */
    private val names = ConcurrentHashMap<String, String>()

    /** "/content/1591-big-ass", "/artist/7816-kumano-kotaro-meringue" -> "1591", "7816" */
    private fun idOf(href: String) = href.substringBefore('?').trimEnd('/').substringAfterLast('/').substringBefore('-')

    private fun unsafe(name: String) = Safety.isMinorTag(name)

    /** <article class="card" data-card data-book="28127" data-tags="20,32,34,..."> with the tags as chips in its pop-up. */
    private fun item(el: Element): MangaRef? {
        val bid = el.attr("data-book").trim()
        val a = el.selectFirst("a.card-cover[href]") ?: return null
        val kind = a.attr("href").substringBefore('?').trim('/').substringAfterLast("hentaihere.com/").substringBefore('/')
        // videos share the lists; sponsored cards have no book id
        if (bid.isEmpty() || !bid.all { it.isDigit() } || kind !in KINDS) return null
        if (el.attr("data-tags").split(',').any { it.trim() in HIDDEN_IDS }) return null
        val tags = el.select("div.card-pop a.chip[href]").mapNotNull { c ->
            val n = c.text().trim().ifEmpty { return@mapNotNull null }
            idOf(c.attr("href")).takeIf { it.isNotEmpty() && it.all { ch -> ch.isDigit() } }?.let { names.putIfAbsent(n.lowercase(), it) }
            n
        }
        if (tags.any { unsafe(it) }) return null
        val img = a.selectFirst("img")
        val title = a.selectFirst("h3")?.text()?.trim().orEmpty().ifEmpty { img?.attr("alt").orEmpty().trim() }
        // "Ch. 2" on series, "49 pages" on single books
        val badge = a.select("span.card-badge").map { it.text().trim() }.firstOrNull { it.startsWith("Ch.", true) }
        val pages = el.selectFirst("div.card-pop span[title=Pages]")?.text()?.trim().orEmpty()
        val artist = el.selectFirst("div.card-pop a[href*='/artist/']")?.text()?.trim().orEmpty()
        val sub = listOfNotNull(artist.takeIf { it.isNotEmpty() && it != "Unknown" }, badge, pages.takeIf { it.isNotEmpty() && badge == null })
        return MangaRef(id, bid, title, cover = img?.attr("abs:src").orEmpty(), tags = tags, subtitle = sub.joinToString(" · "))
    }

    private val KINDS = setOf("original", "doujinshi", "imageset")

    private fun cards(scope: Element): List<MangaRef> =
        scope.select("article[data-card][data-book]").mapNotNull { item(it) }.distinctBy { it.id }

    private suspend fun list(path: String): PageResult {
        val doc = page(path) ?: return NONE
        val scope = doc.selectFirst("[data-search-results]") ?: doc.selectFirst("main") ?: doc
        // a page of videos only still has a next page
        return Safety.filter(PageResult(cards(scope), scope.selectFirst("a[rel=next]") != null))
    }

    override suspend fun popular(page: Int) = list("/search?without=${without()}&sort=most-viewed&page=$page")
    override suspend fun latest(page: Int) = list("/search?without=${without()}&sort=latest&page=$page")

    // ---------- search ----------

    /** A name for the search box's own `tag:"..."` / `artist:"..."` words. */
    private fun quoted(s: String) = "\"" + s.replace("\"", " ").trim() + "\""

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        if ((query.include + query.exclude).any { unsafe(it.label) || it.id in HIDDEN_IDS } ||
            (query.text.split(' ') + query.text + query.artist).any { it.isNotBlank() && unsafe(it) }) return NONE
        val inc = mutableListOf<String>()
        val exc = mutableListOf(without())
        val words = mutableListOf<String>()
        if (query.text.isNotBlank()) words += query.text.trim()
        // a tag the site's id is known for goes into with / without, any other by its name in the search words
        query.include.forEach { t -> resolve(t)?.let { inc += it } ?: run { words += "tag:" + quoted(t.label.ifEmpty { t.id }) } }
        query.exclude.forEach { t -> resolve(t)?.let { exc += it } ?: run { words += "-tag:" + quoted(t.label.ifEmpty { t.id }) } }
        if (query.artist.isNotBlank()) words += "artist:" + quoted(query.artist)
        val params = buildList {
            if (words.isNotEmpty()) add("q=" + words.joinToString(" ").urlEncode())
            if (inc.isNotEmpty()) add("with=" + inc.distinct().joinToString(","))
            add("without=" + exc.distinct().joinToString(","))
            if (inc.size > 1 && query.selects["match"] == "any") add("match=any")
            listOf("type", "status", "sort").forEach { k -> query.selects[k]?.takeIf { it.isNotEmpty() && it != "video" }?.let { add("$k=$it") } }
            add("page=$page")
        }
        return list("/search?" + params.joinToString("&"))
    }

    // ---------- tags ----------

    @Volatile private var allTags: List<Tag>? = null

    /** Categories and content tags with their counts: GET /search/tags -> [{"id":1702,"name":"Ahegao","count":13677}, ...]. */
    override suspend fun tags(): List<Tag> {
        allTags?.let { return it }
        adult()
        val j = Http.getJson("$baseUrl/search/tags")
        val list = j.arr.map { Tag(it.str("id"), it.str("name"), "Tag", it.int("count")) }
            .filter { it.id.isNotEmpty() && it.label.isNotEmpty() && it.id !in HIDDEN_IDS }
            .let { Safety.cleanTags(it) }
            // a few names are there twice (an old and a new id): the one in use comes first and is the one kept
            .sortedByDescending { it.count }
            .distinctBy { it.label.lowercase() }
        list.forEach { names[it.label.lowercase()] = it.id }
        if (list.isNotEmpty()) allTags = list
        return list
    }

    /** The site's id for a tag from the picker (its id), or for a name seen on a card or a title page; null = not known. */
    private suspend fun resolve(t: Tag): String? {
        if (t.id.isNotEmpty() && t.id.all { it.isDigit() }) return t.id
        val key = t.label.ifEmpty { t.id }.trim().lowercase()
        if (key.isEmpty()) return null
        names[key]?.let { return it }
        if (allTags == null) runCatching { tags() }
        return names[key]
    }

    override fun tagQuery(name: String): SearchQuery = SearchQuery(include = listOf(Tag(names[name.lowercase()] ?: name, name)))

    // ---------- details ----------

    /** book id -> (fetched at, page): details, chapters and related share one download for a minute. */
    private val docs = ConcurrentHashMap<String, Pair<Long, Document>>()

    private suspend fun titlePage(bid: String, fresh: Boolean = false): Document {
        val hit = docs[bid]
        if (!fresh && hit != null && System.currentTimeMillis() - hit.first < 60_000) return hit.second
        // any type word works: the site 301s /original/<id> to the right /<type>/<id>-<slug>
        val doc = page("/original/$bid")
        if (doc?.selectFirst("h1#book-title") == null) throw SourceException("Title not found on HentaiHere")
        if (docs.size > 40) docs.clear()
        docs[bid] = System.currentTimeMillis() to doc
        return doc
    }

    /** The page's schema.org "Book" (description, other names, dates, page count). */
    private fun bookJson(doc: Document): JsonElement? =
        doc.select("script[type=application/ld+json]").firstNotNullOfOrNull { s ->
            val j = runCatching { Http.json.parseToJsonElement(s.data()) }.getOrNull()
            ((j as? JsonArray)?.firstOrNull() ?: j)?.takeIf { it.str("@type") == "Book" }
        }

    /** The tag chips of a title page with their ids: <a href=".../content/1591-big-ass" title="Content">Big Ass</a>. */
    private fun chips(doc: Document): List<Pair<String, String>> =
        doc.select("ul[aria-label=Tags] a[href]").mapNotNull { a ->
            val n = a.text().trim().ifEmpty { return@mapNotNull null }
            idOf(a.attr("href")) to n
        }

    private fun hidden(doc: Document) = chips(doc).any { it.first in HIDDEN_IDS || unsafe(it.second) }

    override suspend fun details(ref: MangaRef): MangaDetails {
        val doc = titlePage(ref.id, fresh = true)
        if (hidden(doc)) throw SourceException("This title is hidden")
        val ld = bookJson(doc)
        val genres = chips(doc).map { (tid, n) -> n.also { if (tid.isNotEmpty() && tid.all { c -> c.isDigit() }) names[n.lowercase()] = tid } }
        // <dl aria-label="Details">: "Artist", "Parody", "Character" rows of links, then "Type", "Status", "Released"
        val rows = LinkedHashMap<String, List<String>>()
        doc.select("dl[aria-label=Details] > div").forEach { row ->
            val label = row.selectFirst("dt")?.text()?.trim().orEmpty().ifEmpty { return@forEach }
            val links = row.select("dd a[href]")
            rows[label] = if (links.isEmpty()) listOf(row.selectFirst("dd")?.text()?.trim().orEmpty()).filter { it.isNotEmpty() } else links.mapNotNull { a ->
                val n = a.text().trim().ifEmpty { return@mapNotNull null }
                // parodies and characters are searched by id like tags (artists by name)
                if ("/browse/" !in a.attr("href") && "/artist/" !in a.attr("href")) {
                    idOf(a.attr("href")).takeIf { it.isNotEmpty() && it.all { c -> c.isDigit() } }?.let { names.putIfAbsent(n.lowercase(), it) }
                }
                n
            }
        }
        fun row(label: String) = rows.entries.firstOrNull { it.key.equals(label, true) || it.key.equals(label + "s", true) }?.value.orEmpty()
        val known = setOf("artist", "artists", "type", "status", "released")
        val groups = rows.filter { it.key.lowercase() !in known && it.value.isNotEmpty() }.map { TagGroup(it.key, it.value) }

        val title = doc.selectFirst("h1#book-title")?.text()?.trim().orEmpty().ifEmpty { ref.title }
        val count = chapterRows(doc).size
        val pages = ld.int("numberOfPages")
        // the story keeps its line breaks as <br>
        val about = doc.selectFirst("[data-book-about]")?.let { el ->
            Jsoup.parse(el.html().replace(Regex("(?i)<br\\s*/?>"), "%%NL%%")).text().replace("%%NL%%", "\n")
                .lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
        }.orEmpty()
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, title,
                cover = doc.selectFirst("[data-book-cover] img")?.attr("abs:src").orEmpty().ifEmpty { ld.str("image") }.ifEmpty { ref.cover },
                tags = genres + groups.flatMap { it.tags },
                subtitle = if (count > 1) "$count chapters" else if (pages > 0) "$pages pages" else ref.subtitle),
            // one string of names, or a list of them
            altTitles = (ld["alternateName"].strings().ifEmpty { listOf(ld["alternateName"].text) }).map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(title, true) },
            description = about.ifEmpty { ld.str("description") },
            artists = row("Artist").filter { it != "Unknown" },
            genres = genres,
            tagGroups = groups,
            status = row("Status").firstOrNull().orEmpty(),
            type = row("Type").firstOrNull().orEmpty(),
            url = doc.selectFirst("link[rel=canonical]")?.attr("abs:href").orEmpty().ifEmpty { webUrl(ref) },
            pageCount = if (count <= 1) pages else 0,
            rating = doc.selectFirst("[data-book-rating] b")?.text()?.trim()?.toFloatOrNull()?.takeIf { it > 0 }?.let { "★ %.1f".format(it) }.orEmpty(),
            extra = listOfNotNull(
                row("Released").firstOrNull()?.takeIf { it.isNotEmpty() && it != "Unknown" }?.let { "Released" to it },
                // <span><span>Views</span> <b>15,449</b></span>
                doc.select("[data-book-numbers] > span").firstOrNull { it.text().trim().startsWith("Views") }
                    ?.selectFirst("b")?.text()?.trim()?.takeIf { it.isNotEmpty() }?.let { "Views" to it },
            ),
        )
        if (Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    // ---------- chapters ----------

    private fun chapterRows(doc: Document) = doc.select("ol.ch-list li[id^=chapter-]")

    override suspend fun chapters(ref: MangaRef): List<Chapter> = parseChapters(titlePage(ref.id))
    override suspend fun latestChapters(ref: MangaRef): List<Chapter> = parseChapters(titlePage(ref.id, fresh = true))

    /**
     * Every chapter is in the title page, newest first:
     * <li id="chapter-69118"><span class="ch-no">2</span><a class="ch-title">Name<span class="ch-sub">22 pages - Aug 28</span></a>
     * <span class="ch-date">Aug 28, 2021</span>. A book of one chapter has no such list, only the preview's chapter picker.
     */
    private fun parseChapters(doc: Document): List<Chapter> {
        if (hidden(doc)) throw SourceException("This title is hidden")
        val book = doc.selectFirst("h1#book-title")?.text()?.trim().orEmpty()
        fun named(no: String, title: String) =
            listOf(if (no.isNotEmpty()) "Ch. $no" else "", if (title.equals(book, true)) "" else title).filter { it.isNotEmpty() }.joinToString(" · ")
        val rows = chapterRows(doc).mapNotNull { li ->
            val cid = li.id().removePrefix("chapter-").ifEmpty { return@mapNotNull null }
            val no = li.selectFirst("span.ch-no")?.text()?.trim().orEmpty()
            val title = li.selectFirst("a.ch-title")?.ownText()?.trim().orEmpty()
            Chapter(
                id = cid,
                name = named(no, title).ifEmpty { "Chapter" },
                number = no.toFloatOrNull() ?: -1f,
                date = date(li.selectFirst("span.ch-date")?.text().orEmpty()),
                // "22 pages - Aug 28"
                pages = li.selectFirst("span.ch-sub")?.text()?.trim()?.substringBefore(' ')?.toIntOrNull() ?: 0,
            )
        }.distinctBy { it.id }
        if (rows.isNotEmpty()) return rows
        val ld = bookJson(doc)
        // <option value="120384" data-read="/reader/.../120384/page-1">Chapter 1 - Name (latest)</option>
        return doc.select("select[data-preview-select] option[value]").mapNotNull { o ->
            val cid = o.attr("value").trim().ifEmpty { return@mapNotNull null }
            val text = o.text().trim().removeSuffix("(latest)").trim()
            val no = Regex("^Chapter\\s+(\\d+(?:\\.\\d+)?)").find(text)?.groupValues?.get(1).orEmpty()
            Chapter(cid, named(no, text.substringAfter(" - ", "")).ifEmpty { "Chapter" }, no.toFloatOrNull() ?: -1f,
                isoToMillis(ld.str("dateModified")), pages = ld.int("numberOfPages"))
        }.distinctBy { it.id }
    }

    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        // the reader's address takes the bare book id as well (301 to the one with the title in it)
        val doc = page("/reader/${ref.id}/${chapter.id}/page-1") ?: throw SourceException("Chapter not found on HentaiHere")
        // <script type="application/json" data-reader-data>{"images":[...],"avif":[...],"sizes":[[989,1412],...],...}
        val raw = doc.selectFirst("script[data-reader-data]")?.data().orEmpty()
        val j = runCatching { Http.json.parseToJsonElement(raw) }.getOrNull() ?: throw SourceException("HentaiHere sent a chapter we can't read")
        val sizes = j["sizes"].arr
        val avif = j["avif"].arr
        val list = j["images"].arr.mapIndexedNotNull { i, el ->
            val url = el.text.ifEmpty { avif.getOrNull(i)?.text.orEmpty() }
            if (!url.startsWith("http")) return@mapIndexedNotNull null
            val wh = sizes.getOrNull(i).arr
            Page(i, url, wh.getOrNull(0)?.text?.toIntOrNull() ?: 0, wh.getOrNull(1)?.text?.toIntOrNull() ?: 0)
        }.mapIndexed { i, pg -> pg.copy(index = i) }
        if (list.isEmpty()) throw SourceException("No pages in this chapter")
        return list
    }

    /** The page's "You may also like" row: cards like the lists', with their tags. */
    override suspend fun related(ref: MangaRef, details: MangaDetails): List<MangaRef> {
        val doc = runCatching { titlePage(ref.id) }.getOrNull() ?: return emptyList()
        val scope = doc.selectFirst("[data-related-bottom]") ?: return emptyList()
        return Safety.filter(cards(scope)).filter { it.id != ref.id }
    }

    override fun webUrl(ref: MangaRef) = "$baseUrl/original/${ref.id}"

    // ---------- dates: "Aug 28, 2021" ----------

    private fun date(s: String): Long {
        val t = s.trim()
        if (t.isEmpty()) return 0L
        return runCatching {
            SimpleDateFormat("MMM d, yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(t)!!.time
        }.getOrDefault(0L)
    }
}
