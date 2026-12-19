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
import com.yoruc.mangacracker.core.get
import com.yoruc.mangacracker.core.isoToMillis
import com.yoruc.mangacracker.core.long
import com.yoruc.mangacracker.core.str
import com.yoruc.mangacracker.core.urlEncode
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * comics.8muses.com through its HTML pages: western adult comics in nested albums (publisher > series > issue, sometimes
 * an author level too). Every album is a title here, whatever its depth, because the site's own lists (Top 100, tags,
 * search) mix all levels: an album that holds pictures has one chapter, an album that holds albums has one chapter per
 * album. No age button, no login for the public albums. Spec: _dev_tools/specs/eightmuses.md
 */
object EightMusesSource : Source {
    override val id = "eightmuses"
    override val name = "8muses"
    override val baseUrl = "https://comics.8muses.com"
    override val blurb = "comics.8muses.com · western adult comics"
    override val color = 0xFFB5383C
    override val nsfw = true
    /** Tiles are 360x313 crops of the first page. */
    override val coverRatio = 1.15f
    /** One tag page or a word search: nothing can be left out. */
    override val canExclude = false

    init {
        // pictures answer 403 to a foreign Referer (none at all is fine)
        Http.referers["comics.8muses.com"] = "$baseUrl/"
        // pages only: a host-wide gap does not count for pictures
        Http.rateLimits["comics.8muses.com"] = 700L
    }

    override val selects = listOf(
        SelectDef("sort", "Sort", listOf("" to "Site order", "view" to "Views", "like" to "Likes", "date" to "Date", "az" to "A-Z")),
    )

    private val NONE = PageResult(emptyList(), false)

    private suspend fun page(path: String): Document? {
        val (code, html) = Http.getRaw(baseUrl + path)
        if (code == 404) return null
        if (code !in 200..299) throw SourceException("8muses answered $code")
        return Jsoup.parse(html, baseUrl + path)
    }

    // ---------- lists ----------

    /** "Issue 2", "Chapter 3", "Text": names that say nothing without the series in front. */
    private val GENERIC = Regex("""(?i)(?:issue|chapter|part|episode|book|vol(?:ume)?|ch|ep)?\.?\s*#?\d+(?:\.\d+)?|text|textless|english|colou?r(?:ed)?|pages?""")

    private fun title(path: String, name: String): String {
        val parent = path.substringBeforeLast('/', "").substringAfterLast('/').replace('-', ' ').trim()
        val own = name.ifEmpty { path.substringAfterLast('/').replace('-', ' ') }
        return if (parent.isNotEmpty() && GENERIC.matches(own)) "$parent - $own" else own
    }

    private fun albumPath(a: Element) = a.attr("href").substringAfter("/porn/album/", "").substringBefore('?').trim('/')

    private fun tile(a: Element): MangaRef? {
        // "For members only" tiles link to the login page: left out
        val path = albumPath(a).ifEmpty { return null }
        val name = a.attr("title").ifEmpty { a.selectFirst(".title-text")?.text().orEmpty() }.trim()
        return MangaRef(id, path, title(path, name), cover = a.selectFirst("img")?.attr("abs:src").orEmpty())
    }

    /** The pager lists page numbers as links; a higher one than ours means there is more. */
    private fun hasNext(doc: Document, page: Int) =
        doc.select("nav.pagination span.page a").any { (it.text().trim().toIntOrNull() ?: 0) > page }

    private suspend fun list(path: String, page: Int): PageResult {
        val doc = page(path) ?: return NONE
        val items = doc.select("div.gallery a.c-tile[href]").mapNotNull { tile(it) }.distinctBy { it.id }
        return Safety.filter(PageResult(items, hasNext(doc, page)))
    }

    private fun sortTail(sort: String, first: Char = '?') = if (sort.isEmpty()) "" else "${first}sort=$sort"

    // the site's own "Top 100 Comics": one page, albums of every level
    override suspend fun popular(page: Int) = if (page > 1) NONE else list("/porn/top", 1)

    // the home page by date: the publishers' albums, the one with the newest upload first
    override suspend fun latest(page: Int) = list("/porn" + (if (page > 1) "/$page" else "") + "?sort=date", page)

    private fun slug(name: String) = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        val sort = query.selects["sort"].orEmpty()
        val tags = query.include.map { it.id.ifEmpty { slug(it.label) } }
        val words = listOf(query.text.trim(), query.artist.trim()).filter { it.isNotEmpty() }
        if ((words.flatMap { it.split(' ') } + words + tags + query.include.map { it.label }).any { Safety.isMinorTag(it) }) return NONE
        if (words.isEmpty()) {
            // one tag has its own page; with none it is the home page (publishers)
            val base = if (tags.isNotEmpty()) "/porn/tag/${tags[0]}" else "/porn"
            return list(base + (if (page > 1) "/$page" else "") + sortTail(sort), page)
        }
        // the word search knows no tags: a tag chosen with words goes in as one more word
        val q = (words + query.include.map { it.label }).joinToString(" ")
        if (q.length < 3) throw SourceException("8muses searches need at least 3 letters")
        return list("/search?q=" + q.urlEncode() + (if (page > 1) "&page=$page" else "") + sortTail(sort, '&'), page)
    }

    override fun tagQuery(name: String) = SearchQuery(include = listOf(Tag(slug(name), name)))

    // ---------- tags ----------

    /** The home page's "Browse by category" list (slug, name, albums), 2026-12. */
    private val TAGS = listOf(
        Tag("incest", "incest", "Tag", 322), Tag("mother", "mother", "Tag", 272), Tag("son", "son", "Tag", 224),
        Tag("blowjob", "blowjob", "Tag", 177), Tag("3d", "3D", "Tag", 146), Tag("anal", "anal", "Tag", 72),
        Tag("milf", "milf", "Tag", 70), Tag("big-breasts", "big breasts", "Tag", 68), Tag("stockings", "stockings", "Tag", 67),
        Tag("daughter", "daughter", "Tag", 56), Tag("lesbian", "lesbian", "Tag", 55), Tag("dad", "dad", "Tag", 50),
        Tag("huge-breasts", "huge breasts", "Tag", 49), Tag("giantess", "giantess", "Tag", 43), Tag("interracial", "interracial", "Tag", 43),
        Tag("parody", "parody", "Tag", 41), Tag("big-ass", "big ass", "Tag", 37), Tag("masturbation", "masturbation", "Tag", 37),
        Tag("sister", "sister", "Tag", 37), Tag("group-sex", "group sex", "Tag", 36), Tag("bikini", "bikini", "Tag", 34),
        Tag("futanari", "futanari", "Tag", 32), Tag("mmf-threesome", "mmf threesome", "Tag", 27), Tag("cheating", "cheating", "Tag", 25),
        Tag("sleeping", "sleeping", "Tag", 25), Tag("muscle", "muscle", "Tag", 24), Tag("ffm-threesome", "ffm threesome", "Tag", 23),
        Tag("shower", "shower", "Tag", 22), Tag("double-penetration", "double penetration", "Tag", 21), Tag("monster", "monster", "Tag", 19),
    )

    @Volatile private var tagCache: List<Tag>? = null

    override suspend fun tags(): List<Tag> {
        tagCache?.let { return it }
        val live = runCatching {
            // "<a href=/porn/tag/big-breasts>big breasts <span>68</span></a>": the name is the link's own text
            page("/porn")?.select("div.page-categories a[href*=/porn/tag/]")?.map { a ->
                Tag(a.attr("href").substringAfterLast('/'), a.ownText().trim(), "Tag", a.selectFirst("span")?.text()?.trim()?.toIntOrNull() ?: 0)
            }?.filter { it.id.isNotEmpty() && it.label.isNotEmpty() }.orEmpty()
        }.getOrDefault(emptyList())
        return Safety.cleanTags(live.ifEmpty { TAGS }).also { tagCache = it }
    }

    override suspend fun suggestTags(query: String): List<Tag> {
        val q = query.trim()
        if (q.length < 2 || Safety.isMinorTag(q)) return emptyList()
        // the site has many more tags than its home page lists: the typed words as a tag too (an unknown one is an empty list)
        return (tags().filter { it.label.contains(q, true) } + Tag(slug(q), "$q (tag)", "typed")).distinctBy { it.id }
    }

    // ---------- albums ----------

    private class Sub(val path: String, val name: String, val cover: String)

    private class Album(
        val path: String, val title: String, val crumbs: List<String>, val subs: List<Sub>, val pictures: List<String>,
        val tags: List<String>, val views: Long, val likes: Long, val updated: Long, val complete: Boolean,
    )

    /** path -> (fetched at, album): details, chapters, pages and related share the downloads for five minutes. */
    private val cache = ConcurrentHashMap<String, Pair<Long, Album>>()

    /** The page keeps its data in a text block turned by ROT47 (only used for the view / like counts and the date). */
    private fun rot47(s: String) = buildString(s.length) { for (c in s) append(if (c in '!'..'~') '!' + (c - '!' + 47) % 94 else c) }

    private fun collect(doc: Document, subs: MutableList<Sub>, pictures: MutableList<String>) {
        doc.select("div.gallery a.c-tile[href]").forEach { a ->
            val href = a.attr("href")
            val img = a.selectFirst("img")
            when {
                "/porn/picture/" in href -> {
                    // thumbs are /image/th/<key>.jpg; the same key under /image/fl/ is the full picture (fm = medium)
                    val key = img?.attr("src").orEmpty().substringAfter("/image/th/", "")
                    if (key.isNotEmpty()) pictures += "$baseUrl/image/fl/$key"
                }
                "/porn/album/" in href -> albumPath(a).takeIf { it.isNotEmpty() }?.let { p ->
                    subs += Sub(p, a.attr("title").ifEmpty { a.selectFirst(".title-text")?.text().orEmpty() }.trim(), img?.attr("abs:src").orEmpty())
                }
            }
        }
    }

    /** [all] = every page of a long album (72 tiles a page); details only need the first. */
    private suspend fun album(path: String, all: Boolean = false): Album? {
        val hit = cache[path]
        if (hit != null && System.currentTimeMillis() - hit.first < 300_000 && (hit.second.complete || !all)) return hit.second
        val first = page("/porn/album/$path") ?: return null
        val subs = ArrayList<Sub>()
        val pictures = ArrayList<String>()
        var doc: Document = first
        var n = 1
        var more = false
        while (true) {
            collect(doc, subs, pictures)
            more = hasNext(doc, n)
            if (!all || !more || n >= 40) break
            n++
            val next = page("/porn/album/$path/$n")
            if (next == null) { more = false; break }
            doc = next
        }
        val info = runCatching {
            val raw = first.selectFirst("script#ractive-public")?.data().orEmpty().trim()
                .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
            Http.json.parseToJsonElement(rot47(raw.removePrefix("!")))["album"]
        }.getOrNull()
        val a = Album(
            path = path,
            title = first.selectFirst("h1.page-title")?.text()?.trim().orEmpty(),
            crumbs = first.select("div.top-menu-breadcrumb li a[href*=/porn/album/]").map { it.text().trim() }.filter { it.isNotEmpty() },
            subs = subs.distinctBy { it.path }, pictures = pictures.distinct(),
            tags = first.select("p.page-tags a").map { it.text().trim() }.filter { it.isNotEmpty() },
            views = info.long("numberViews"), likes = info.long("numberLikes"), updated = isoToMillis(info.str("updatedAt")),
            complete = !more,
        )
        if (cache.size > 60) cache.clear()
        cache[path] = System.currentTimeMillis() to a
        return a
    }

    private fun hidden(tags: List<String>) = tags.isNotEmpty() && Safety.blocked(tags, id)

    override suspend fun details(ref: MangaRef): MangaDetails {
        val a = album(ref.id) ?: throw SourceException("Album not found on 8muses")
        // crumbs: publisher > (author >) series > this album
        val above = a.crumbs.dropLast(1)
        val various = above.firstOrNull()?.startsWith("Various", true) == true
        val title = a.title.ifEmpty { ref.title }
        val holds = when {
            a.subs.isNotEmpty() && a.pictures.isNotEmpty() -> "${a.subs.size}${if (a.complete) "" else "+"} albums and ${a.pictures.size} pictures"
            a.subs.isNotEmpty() -> "${a.subs.size}${if (a.complete) "" else "+"} albums"
            else -> "${a.pictures.size} pictures"
        }
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, title, cover = ref.cover.ifEmpty { a.subs.firstOrNull()?.cover.orEmpty() }, tags = a.tags,
                subtitle = if (a.subs.isEmpty()) "${a.pictures.size} pages" else ref.subtitle),
            description = (if (above.isEmpty()) "" else above.joinToString(" › ") + "\n") + holds,
            // the top album is the publisher (a studio or a site); under "Various Authors" the next one is the artist
            authors = if (various) emptyList() else above.take(1),
            artists = if (various) above.drop(1).take(1) else emptyList(),
            genres = a.tags,
            tagGroups = if (above.size > 1) listOf(TagGroup("Series", above.drop(1))) else emptyList(),
            type = "Comic",
            url = webUrl(ref),
            pageCount = if (a.subs.isEmpty()) a.pictures.size else 0,
            extra = listOfNotNull(
                a.views.takeIf { it > 0 }?.let { "Views" to "%,d".format(it) },
                a.likes.takeIf { it > 0 }?.let { "Likes" to "%,d".format(it) },
            ),
        )
        if (hidden(a.tags) || Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    /** A series name in the details' "Series" group, an author or a publisher: all searched as words. */
    override fun artistQuery(name: String) = SearchQuery(text = name)

    override suspend fun chapters(ref: MangaRef): List<Chapter> {
        val a = album(ref.id, all = true) ?: throw SourceException("Album not found on 8muses")
        // the site's own order is A-Z with numbers in order ("Issue 2" before "Issue 10"): oldest first, so turned round
        val subs = a.subs.mapIndexed { i, s -> Chapter(s.path, s.name.ifEmpty { s.path.substringAfterLast('/').replace('-', ' ') }, (i + 1).toFloat(), 0L) }
        val own = if (a.pictures.isEmpty()) emptyList() else listOf(Chapter(ref.id,
            if (subs.isEmpty()) "Gallery · ${a.pictures.size} pages" else "Pages", (subs.size + 1).toFloat(), a.updated, "", a.pictures.size))
        return (subs + own).reversed()
    }

    /**
     * The pictures of [path]; an album that holds albums again (a publisher's series, opened as one chapter) is read
     * through in the site's order, at most [left] albums deep and wide so one tap cannot turn into hundreds of requests.
     */
    private suspend fun walk(path: String, depth: Int, left: IntArray, out: MutableList<String>) {
        val a = album(path, all = true) ?: return
        if (hidden(a.tags)) throw SourceException("This title is hidden")
        out += a.pictures
        if (depth >= 3) return
        for (s in a.subs) {
            if (left[0] <= 0) return
            left[0]--
            walk(s.path, depth + 1, left, out)
        }
    }

    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        val top = album(ref.id) ?: throw SourceException("Album not found on 8muses")
        if (hidden(top.tags)) throw SourceException("This title is hidden")
        val urls = ArrayList<String>()
        if (chapter.id == ref.id) {
            // the album's own pictures (a gallery, or the "Pages" chapter of an album that also holds albums)
            val a = album(ref.id, all = true) ?: top
            urls += a.pictures
        } else walk(chapter.id, 1, intArrayOf(24), urls)
        if (urls.isEmpty()) throw SourceException("No pictures in this album")
        return urls.distinct().mapIndexed { i, u -> Page(i, u) }
    }

    /** The albums beside this one (the same series or publisher). */
    override suspend fun related(ref: MangaRef, details: MangaDetails): List<MangaRef> {
        val parent = ref.id.substringBeforeLast('/', "").ifEmpty { return emptyList() }
        val a = runCatching { album(parent) }.getOrNull() ?: return emptyList()
        return Safety.filter(a.subs.filter { it.path != ref.id }.take(24).map { MangaRef(id, it.path, title(it.path, it.name), cover = it.cover) })
    }

    override fun webUrl(ref: MangaRef) = "$baseUrl/porn/album/${ref.id}"
}
