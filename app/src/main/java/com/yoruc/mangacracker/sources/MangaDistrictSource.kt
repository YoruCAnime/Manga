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
import com.yoruc.mangacracker.core.isoToMillis
import com.yoruc.mangacracker.core.urlEncode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * mangadistrict.com: WordPress with the Madara theme and the site's own title page on top (classes "mtp-..."), adult
 * manhwa and manga in English. Lists and filters go through the theme's search page; every chapter is on the title
 * page. Title and chapter pages carry a "Are you over 18?" box (cookie `wpmanga-adult`): the app asks once
 * ([ageNotice]) and only then answers it. Spec: _dev_tools/specs/mangadistrict.md
 */
object MangaDistrictSource : Source {
    override val id = "mangadistrict"
    override val name = "Manga District"
    override val baseUrl = "https://mangadistrict.com"
    override val blurb = "mangadistrict.com · adult manhwa & manga"
    override val color = 0xFFC62828
    override val nsfw = true
    /** The search form only adds genres (all / any of them), it cannot leave one out. */
    override val canExclude = false
    override val ageNotice = "Manga District asks \"Are you over 18?\" before its adult titles. This source answers yes for you, " +
        "so it is for adults aged 18 and over."

    init {
        // pages only: pictures (cdn.mangadistrict.com) need no Referer and are not held back by this
        Http.rateLimits["mangadistrict.com"] = 500L
    }

    override val selects = listOf(
        SelectDef("sort", "Sort", listOf(
            "views" to "Most views", "latest" to "Latest update", "trending" to "Trending", "rating" to "Rating",
            "new-manga" to "New titles", "alphabet" to "A-Z", "" to "Best match",
        )),
        SelectDef("status", "Status", listOf(
            "" to "Any", "on-going" to "Ongoing", "end" to "Completed", "on-hold" to "On hold", "canceled" to "Cancelled", "upcoming" to "Upcoming",
        )),
        // several genres: all of them, or any of them (the form's "Genres condition")
        SelectDef("match", "Genres", listOf("all" to "All chosen", "any" to "Any chosen")),
        SelectDef("adult", "Adult content", listOf("" to "All", "1" to "Only 18+", "0" to "No 18+")),
        // the site's own "Hide BL" switch
        SelectDef("bl", "BL", listOf("" to "Show", "1" to "Hide")),
    )

    // ---------- lists ----------

    /** The "Yes, I am" answer of the theme's over-18 box (what its button stores). */
    private fun adult() {
        if (WebCookieJar.get(baseUrl, "wpmanga-adult") != "1") WebCookieJar.set(baseUrl, "wpmanga-adult", "1", "mangadistrict.com")
    }

    private suspend fun fetch(path: String): Document {
        adult()
        return Http.getDoc(baseUrl + path)
    }

    private fun slugOf(href: String) = href.substringBefore('?').trimEnd('/').substringAfterLast('/')

    /**
     * The picture's address: lazy covers keep it in data-default-src / data-src beside a blank `src` (and a twin in
     * <noscript>). Always the cover the site shows by default, not the "mature" one behind its own switch.
     */
    private fun img(e: Element?): String {
        if (e == null) return ""
        return listOf("abs:data-default-src", "abs:data-src", "abs:src").map { e.attr(it).trim() }.firstOrNull { it.startsWith("http") }.orEmpty()
    }

    private fun parseList(doc: Document): PageResult {
        val items = doc.select("div.page-item-detail").mapNotNull { el ->
            val a = el.selectFirst("div.item-thumb a[href*='/series/']") ?: return@mapNotNull null
            val slug = slugOf(a.attr("href")).ifEmpty { return@mapNotNull null }
            MangaRef(
                source = id, id = slug,
                title = a.attr("title").ifEmpty { el.selectFirst("div.post-title a")?.text().orEmpty() }.trim(),
                cover = a.select("img").map { img(it) }.firstOrNull { it.isNotEmpty() }.orEmpty(),
                subtitle = el.selectFirst("div.list-chapter div.chapter-item span.chapter a")?.text()?.trim().orEmpty(),
            )
        }.distinctBy { it.id }
        // the page bar has links after the current number while there is more
        return PageResult(items, doc.selectFirst("div.wp-pagenavi span.current ~ a") != null)
    }

    private fun paged(path: String, page: Int) = if (page > 1) "$path/page/$page/" else "$path/"

    /** The theme's search page lists everything when the text is empty; [params] = "&name=value..." */
    private fun searchPath(page: Int, text: String, params: String) =
        paged("", page) + "?s=${text.urlEncode()}&post_type=wp-manga$params"

    override suspend fun popular(page: Int) = parseList(fetch(searchPath(page, "", "&m_orderby=views")))
    override suspend fun latest(page: Int) = parseList(fetch(searchPath(page, "", "&m_orderby=latest")))

    // ---------- search ----------

    private fun slugify(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        var text = query.text.trim()
        val name = query.artist.trim()
        val sort = query.selects["sort"] ?: if (text.isEmpty()) "views" else ""
        val status = query.selects["status"].orEmpty()
        val adult = query.selects["adult"].orEmpty()
        val bl = query.selects["bl"].orEmpty()

        if (query.include.isNotEmpty() && tagCache == null) runCatching { tags() }
        val inc = query.include.map { resolve(it) }
        val genres = inc.filter { !it.startsWith("tag:") }
        val tail = StringBuilder()
        if (sort.isNotEmpty()) tail.append("&m_orderby=").append(sort)
        if (bl == "1") tail.append("&hide_bl=1")

        // a tag page (tags are free words, not part of the search form)
        val tag = inc.firstOrNull { it.startsWith("tag:") }
        if (tag != null && text.isEmpty() && name.isEmpty() && genres.isEmpty() && status.isEmpty() && adult.isEmpty()) {
            val q = tail.toString().removePrefix("&")
            return parseList(fetch(paged("/publication-tag/${tag.removePrefix("tag:")}", page) + if (q.isEmpty()) "" else "?$q"))
        }

        val p = StringBuilder()
        genres.forEach { p.append("&genre%5B%5D=").append(it.urlEncode()) }
        if (genres.size > 1 && (query.selects["match"] ?: "all") == "all") p.append("&op=1")
        if (status.isNotEmpty()) p.append("&status%5B%5D=").append(status)
        if (adult.isNotEmpty()) p.append("&adult=").append(adult)
        p.append(tail)

        if (name.isNotEmpty()) {
            // the form's author / artist fields find a name exactly (a name they do not know gives nothing); a name
            // tapped on a title page is known to be one or the other, a typed one is tried as both
            val known = people[name.lowercase()]
            for (field in if (known != null) listOf(known) else listOf("author", "artist")) {
                val r = parseList(fetch(searchPath(page, text, "&$field=${name.urlEncode()}$p")))
                if (r.items.isNotEmpty() || known != null) { people[name.lowercase()] = field; return r }
            }
            // nobody of that name: search it as words
            text = listOf(text, name).filter { it.isNotEmpty() }.joinToString(" ")
        }
        return parseList(fetch(searchPath(page, text, p.toString())))
    }

    // ---------- tags ----------

    /** The search form's genres (slugs), 2026-12, for when the form cannot be read; names follow from the slugs. */
    private val GENRES = ("3d 3d-anime action adapted-to-anime adventure aliens animal-characteristics animation based-on-another-work bl " +
        "bl-uncensored borderline-h cohabitation collection-of-stories comedy comics cooking coworkers crime crossdressing delinquents " +
        "demons detectives doujinshi drama ecchi explicit-sex fantasy fetish full-color gender-bender ghosts gl gyaru harem hentai-anime " +
        "historical horror incest isekai japanese-webtoons josei light-novels mafia magic magical-girl manhua manhwa martial-arts " +
        "mature-romance mecha medical military monster-girls monsters motion music mystery ninja nudity oel one-shot parody-anime " +
        "person-in-a-strange-world police psychological reincarnation reverse-harem romance salaryman samurai school-life sci-fi seinen " +
        "sexual-abuse sexual-content shoujo shoujo-ai shounen shounen-ai siblings slice-of-life smut sports summoned-into-another-world " +
        "superheroes supernatural survival thriller time-travel transfer-students uncensored uncensored-anime vampires violence " +
        "virtual-reality web-novels webtoons western work-life yaoi yuri zombies")
        .split(' ').map { slug -> Tag(slug, slug.split('-').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }, "Genre") }

    @Volatile private var tagCache: List<Tag>? = null
    /** tag name (lower case) -> slug of its /publication-tag/<slug>/ page, learnt from title pages */
    private val tagSlugs = ConcurrentHashMap<String, String>()

    override suspend fun tags(): List<Tag> {
        tagCache?.let { return it }
        val live = runCatching {
            // the advanced search form: <input name="genre[]" id="harem" value="harem"> <label for="harem">Harem</label>
            val doc = fetch(searchPath(1, "", "&m_orderby=views"))
            doc.select("input[name='genre[]']").mapNotNull { i ->
                val slug = i.attr("value").trim().ifEmpty { return@mapNotNull null }
                val label = i.parent()?.selectFirst("label")?.text()?.trim().orEmpty()
                Tag(slug, label.ifEmpty { slug.replace('-', ' ') }, "Genre")
            }.distinctBy { it.id }.sortedBy { it.label.lowercase() }
        }.getOrDefault(emptyList())
        return Safety.cleanTags(live.ifEmpty { GENRES }).also { if (live.isNotEmpty()) tagCache = it }
    }

    override fun tagQuery(name: String): SearchQuery {
        (tagCache ?: GENRES).firstOrNull { it.label.equals(name, true) }?.let { return SearchQuery(include = listOf(it)) }
        tagSlugs[name.lowercase()]?.let { return SearchQuery(include = listOf(Tag("tag:$it", name))) }
        return SearchQuery(text = name)
    }

    /** A genre from the picker (slug), a tag from tagQuery ("tag:<slug>"), or just a name: -> genre slug or "tag:<slug>". */
    private fun resolve(t: Tag): String {
        if (t.id.startsWith("tag:")) return t.id
        (tagCache ?: GENRES).firstOrNull { it.id == t.id || it.label.equals(t.label, true) }?.let { return it.id }
        return tagSlugs[t.label.lowercase()]?.let { "tag:$it" } ?: slugify(t.id)
    }

    // ---------- details ----------

    /** author / artist name (lower case) -> "author" or "artist" (the search field that finds it), learnt from title pages */
    private val people = ConcurrentHashMap<String, String>()
    /** slug -> (fetched at, page): details, chapters and related share one download for a minute. */
    private val docs = ConcurrentHashMap<String, Pair<Long, Document>>()

    private suspend fun titlePage(slug: String, fresh: Boolean = false): Document {
        val hit = docs[slug]
        if (!fresh && hit != null && System.currentTimeMillis() - hit.first < 60_000) return hit.second
        val doc = fetch("/series/$slug/")
        if (doc.selectFirst("h1.mtp-title") == null) throw SourceException("Title not found on Manga District")
        if (docs.size > 40) docs.clear()
        docs[slug] = System.currentTimeMillis() to doc
        return doc
    }

    override suspend fun details(ref: MangaRef): MangaDetails {
        val doc = titlePage(ref.id, fresh = true)
        // <dl class="mtp-credits">: "Authors" / "Artists" / "Publisher" rows of links
        val credits = doc.select("dl.mtp-credits div.mtp-credit").associate { row ->
            row.selectFirst("dt")?.text().orEmpty().trim().lowercase() to row.select("dd a").map { it.text().trim() }.filter { it.isNotEmpty() }
        }
        fun who(key: String, field: String): List<String> =
            (credits[key] ?: credits[key.removeSuffix("s")]).orEmpty().onEach { people.putIfAbsent(it.lowercase(), field) }

        val title = doc.selectFirst("h1.mtp-title")?.text()?.trim().orEmpty().ifEmpty { ref.title }
        val genres = doc.select("div.mtp-genres a.mtp-chip").map { it.text().trim() }.filter { it.isNotEmpty() }
        val tags = doc.select("div.mtp-tags a.mtp-tag").map { a ->
            a.text().trim().removePrefix("#").trim().also { tagSlugs[it.lowercase()] = slugOf(a.attr("href")) }
        }.filter { it.isNotEmpty() }
        // the story; the site often repeats the title as its first paragraph
        val story = doc.select("#mtp-summary div.mtp-clamp-body p").map { it.text().trim() }.filter { it.isNotEmpty() && !it.equals(title, true) }
        // plain pills are the kind of work ("Manhwa", "Webtoons"); the others are 18+, status and year
        val kinds = doc.select("div.mtp-pills span.mtp-pill").filter { it.classNames().size == 1 }.map { it.text().trim() }.filter { it.isNotEmpty() }
        // a name in both rows is searched as an author (the first row wins)
        val authors = who("authors", "author")
        val artists = who("artists", "artist")
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, title, cover = img(doc.selectFirst("div.mtp-cover img")).ifEmpty { ref.cover },
                tags = (genres + tags).distinct(), subtitle = ref.subtitle),
            altTitles = doc.selectFirst("div.mtp-alt .mtp-clamp-body")?.text().orEmpty().split(Regex("\\s*[·;]\\s*")).map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(title, true) },
            description = story.joinToString("\n\n").ifEmpty { doc.selectFirst("#mtp-summary div.mtp-clamp-body")?.text()?.trim().orEmpty() },
            authors = authors,
            artists = artists,
            genres = genres,
            tagGroups = if (tags.isNotEmpty()) listOf(TagGroup("Tags", tags)) else emptyList(),
            status = doc.selectFirst("span.mtp-status")?.text()?.trim().orEmpty().let { if (it.equals("OnGoing", true)) "Ongoing" else it },
            type = kinds.firstOrNull().orEmpty(),
            url = webUrl(ref),
            rating = doc.selectFirst("ul.mtp-stats [property=ratingValue]")?.text()?.trim()?.toFloatOrNull()?.takeIf { it > 0 }?.let { "★ %.1f".format(it) }.orEmpty(),
            extra = listOfNotNull(
                credits["publisher"]?.joinToString(", ")?.takeIf { it.isNotEmpty() }?.let { "Publisher" to it },
                doc.selectFirst("a.mtp-pill-year")?.text()?.trim()?.takeIf { it.isNotEmpty() }?.let { "Year" to it },
                doc.selectFirst("ul.mtp-stats .wp-manga-views")?.text()?.trim()?.takeIf { it.isNotEmpty() }?.let { "Views" to it },
            ),
        )
        if (Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    // ---------- chapters ----------

    override suspend fun chapters(ref: MangaRef): List<Chapter> = parseChapters(ref, titlePage(ref.id))
    override suspend fun latestChapters(ref: MangaRef): List<Chapter> = parseChapters(ref, titlePage(ref.id, fresh = true))

    /**
     * Every chapter is in the page (no AJAX), newest first. Some titles come in "volumes" that are really two copies of
     * the same chapters (V1 lighter pictures, V2 full size), each on its own tab: the tab's name goes into the chapter's
     * group, and its part of the address into the id ("v1-.../chapter-171_1").
     */
    private fun parseChapters(ref: MangaRef, doc: Document): List<Chapter> {
        val tabs = doc.select("button.mtp-vol-tab").associate { it.attr("data-vol") to it.selectFirst("span")?.text()?.trim().orEmpty() }
        return doc.select("li.mtp-ch").mapNotNull { li ->
            val a = li.selectFirst("a[href]") ?: return@mapNotNull null
            val path = a.attr("abs:href").substringBefore('?').substringAfter("/series/${ref.id}/", "").trim('/')
                .ifEmpty { return@mapNotNull null }
            val name = li.selectFirst(".mtp-ch-nm")?.text()?.trim().orEmpty()
            val extra = li.selectFirst(".mtp-ch-ex")?.text()?.trim().orEmpty()
            val last = path.substringAfterLast('/')
            Chapter(
                id = path,
                name = listOf(name, extra).filter { it.isNotEmpty() }.joinToString(" - ").ifEmpty { last.replace('-', ' ') },
                number = chapterNumber(name) ?: chapterNumber(last.replace('-', ' ')) ?: -1f,
                // <time datetime="2026-03-04">
                date = isoToMillis(li.selectFirst("time[datetime]")?.attr("datetime").orEmpty()),
                group = if (tabs.size > 1) tabs[li.parents().firstOrNull { it.hasClass("mtp-vol") }?.attr("data-vol").orEmpty()].orEmpty() else "",
            )
        }.distinctBy { it.id }
    }

    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        val doc = fetch("/series/${ref.id}/${chapter.id}/")
        val urls = doc.select("div.reading-content img")
            // image-99999 is the site's own banner in front of every chapter, not a page
            .filter { it.id() != "image-99999" }
            .map { img(it) }.filter { it.isNotEmpty() && "/assets/publication/media/" !in it }
            // lazy pages have a twin in <noscript>
            .distinct()
        // "Motion" / animation titles hold videos instead of pictures
        if (urls.isEmpty()) throw SourceException("No pages in this chapter (a video chapter only plays on the site)")
        return urls.mapIndexed { i, u -> Page(i, u) }
    }

    /** The page's "You may also like" row (its cards carry no genres). */
    override suspend fun related(ref: MangaRef, details: MangaDetails): List<MangaRef> {
        val doc = runCatching { titlePage(ref.id) }.getOrNull() ?: return emptyList()
        return doc.select("section.mtp-related a.mtp-rel[href*='/series/']").mapNotNull { a ->
            val slug = slugOf(a.attr("href")).ifEmpty { return@mapNotNull null }
            MangaRef(id, slug, a.selectFirst(".mtp-rel-tt")?.text()?.trim().orEmpty().ifEmpty { a.selectFirst("img")?.attr("title").orEmpty() },
                cover = a.select("img").map { img(it) }.firstOrNull { it.isNotEmpty() }.orEmpty(),
                subtitle = a.selectFirst(".mtp-rel-ch")?.text()?.trim().orEmpty())
        }.filter { it.id != ref.id && it.title.isNotEmpty() }.distinctBy { it.id }
    }

    override fun webUrl(ref: MangaRef) = "$baseUrl/series/${ref.id}/"

    /** "Chapter 90.5", "Chapter 20 - Episode 20" -> the number. */
    private fun chapterNumber(name: String): Float? =
        (Regex("(?i)(?:chapter|chap|ch|ep|episode)\\.?\\s*(\\d+(?:\\.\\d+)?)").find(name) ?: Regex("(\\d+(?:\\.\\d+)?)").find(name))
            ?.groupValues?.get(1)?.toFloatOrNull()
}
