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
import com.yoruc.mangacracker.core.arr
import com.yoruc.mangacracker.core.float
import com.yoruc.mangacracker.core.get
import com.yoruc.mangacracker.core.int
import com.yoruc.mangacracker.core.long
import com.yoruc.mangacracker.core.str
import com.yoruc.mangacracker.core.urlEncode
import kotlinx.serialization.json.JsonElement
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * doujins.com: English doujinshi and hentai manga, every title one gallery. Only the galleries the site gives to
 * visitors are listed; the ones it keeps for its premium members are left out. Newest and popular come from the
 * site's own JSON list of a time span (/folders), which carries every gallery's tags, so its "Loli18+" / "Shotacon"
 * galleries are dropped exactly. The word search has no tags in its results: it always carries "-loli -shotacon",
 * which the site applies to the tags. Picture addresses are signed and last one hour, so the reader asks for each
 * one when it needs it. No age button. Spec: _dev_tools/specs/doujins.md
 */
object DoujinsSource : Source {
    override val id = "doujins"
    override val name = "Doujins.com"
    override val baseUrl = "https://doujins.com"
    override val blurb = "doujins.com · English doujinshi & hentai manga"
    override val color = 0xFFC2185B
    override val nsfw = true
    override val hasChapters = false

    private const val STATIC = "https://static.doujins.com"

    /** The site's tags for child-like characters: Loli18+ 51558, Shotacon 44. */
    private val HIDDEN_IDS = setOf("51558", "44")
    /** The same by name ("Loli18+", "oppai loli", "Shotacon" ...), also for typed words and titles. */
    private val HIDDEN_WORD = Regex("""\b(?:loli|lolicon|lolis|shota|shotacon|shotas)(?:\b|\d)""", RegexOption.IGNORE_CASE)
    /** Added to every word search: the site takes "-word" off by tag. */
    private const val GUARD = "-loli -shotacon"

    init {
        // pictures answer 403 to a foreign Referer (none at all is fine)
        Http.referers["doujins.com"] = "$baseUrl/"
        // pages only: a host-wide gap does not count for pictures (static.doujins.com)
        Http.rateLimits["doujins.com"] = 700L
    }

    override val selects = listOf(
        SelectDef("sort", "Sort", listOf(
            "" to "Newest", "-cached_views" to "Popularity", "-cached_score" to "Rating", "name" to "Alphabetical", "created_at" to "Oldest",
        )),
    )

    private val NONE = PageResult(emptyList(), false)

    private fun unsafe(name: String) = Safety.isMinorTag(name) || HIDDEN_WORD.containsMatchIn(name)

    /** Gallery numbers seen with a hidden tag (lists and gallery pages), so the tag-less search lists drop them too. */
    private val hiddenIds: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()
    /** gallery number -> its tags, learnt from the JSON lists and gallery pages (search results carry none). */
    private val knownTags = ConcurrentHashMap<String, List<String>>()
    /** tag name (lower case) -> the site's spelling, learnt the same way, for the suggestions. */
    private val seenTags = ConcurrentHashMap<String, String>()

    private fun learn(gid: String, tags: List<String>) {
        if (knownTags.size > 4000) knownTags.clear()
        knownTags[gid] = tags
        if (seenTags.size < 3000) tags.forEach { seenTags.putIfAbsent(it.lowercase(), it) }
    }

    // ---------- newest / popular: the JSON list of a time span ----------

    private class Folder(val ref: MangaRef, val views: Long, val score: Float)
    private class Span(val at: Long, val items: List<Folder>, val more: Boolean)

    private val spans = ConcurrentHashMap<String, Span>()
    private const val DAY = 86_400L

    private fun folder(o: JsonElement): Folder? {
        val gid = o.int("id").takeIf { it > 0 }?.toString() ?: return null
        val tags = o["tags"].arr.map { it.int("id").toString() to it.str("tag").trim() }.filter { it.second.isNotEmpty() }
        val title = o.str("name").trim()
        if (tags.any { it.first in HIDDEN_IDS || unsafe(it.second) } || HIDDEN_WORD.containsMatchIn(title)) {
            hiddenIds += gid
            return null
        }
        learn(gid, tags.map { it.second })
        val pages = o.int("objects_count")
        val artist = o.str("artistList").trim()
        return Folder(
            MangaRef(
                source = id, id = gid, title = title,
                // "thumbnail" is the plain, lasting address (182x260); "thumbnail2" is signed for one hour
                cover = o.str("thumbnail").takeIf { it.startsWith("http") && '?' !in it } ?: cover(o["thumb_object"].str("token")),
                tags = tags.map { it.second },
                subtitle = listOf(artist, if (pages > 0) "$pages pages" else "").filter { it.isNotEmpty() }.joinToString(" · "),
            ),
            o.long("cached_views"), o.float("cached_score"),
        )
    }

    /** The visitors' galleries created in [start, end) (epoch seconds), newest first; "premium" in the answer is left out. */
    private suspend fun span(start: Long, end: Long): Span {
        val key = "$start-$end"
        spans[key]?.takeIf { System.currentTimeMillis() - it.at < 15 * 60_000L }?.let { return it }
        val root = Http.getJson("$baseUrl/folders?start=$start&end=$end")
        val items = root["folders"].arr.mapNotNull { folder(it) }
        val any = root["folders"].arr.isNotEmpty() || root["premium"].arr.isNotEmpty()
        return Span(System.currentTimeMillis(), items, any).also { if (spans.size > 24) spans.clear(); spans[key] = it }
    }

    /** Page n = the n-th span of [days] days back from the end of today (UTC), so an address stays the same all day. */
    private suspend fun feed(page: Int, days: Int, sort: String, exclude: List<Tag> = emptyList()): PageResult {
        val end = (System.currentTimeMillis() / 1000 / DAY + 1) * DAY - (page - 1).coerceAtLeast(0) * days * DAY
        val s = span(end - days * DAY, end)
        val out = exclude.map { Safety.norm(word(it)) }.filter { it.isNotEmpty() }
        val items = s.items.filter { f -> out.isEmpty() || f.ref.tags.none { Safety.norm(it) in out } }.let { l ->
            when (sort) {
                "-cached_views" -> l.sortedByDescending { it.views }
                "-cached_score" -> l.sortedByDescending { it.score }
                "name" -> l.sortedBy { it.ref.title.lowercase() }
                "created_at" -> l.reversed()
                else -> l
            }
        }
        // an empty span is the end of the site's history (or a week without uploads far back: the list stops there)
        return Safety.filter(PageResult(items.map { it.ref }, s.more && page < 600))
    }

    override suspend fun latest(page: Int) = feed(page, 7, "")

    /** The most viewed of the last 30 days, then of the 30 days before ... (the site's own top lists carry no tags). */
    override suspend fun popular(page: Int) = feed(page, 30, "-cached_views")

    // ---------- search: the HTML result pages ----------

    private val NUMBER = Regex("""-(\d+)$""")
    private val COVER = Regex("""/[a-z]2?-([a-z0-9]+)\.""")

    private fun cover(token: String) = if (token.isEmpty()) "" else "$STATIC/f-$token.jpg"

    private fun item(t: Element): MangaRef? {
        val box = t.parent() ?: return null
        // premium members' galleries: an own column class and a star on the picture
        if (box.hasClass("premium-folder") || t.selectFirst(".member-star") != null) return null
        val a = t.selectFirst("a[href]") ?: return null
        val path = a.attr("href").substringBefore('?').substringBefore('#').trim('/')
        // galleries are /<series>/<name>-<number>; tags, artists and series tiles have other shapes
        if (path.count { it == '/' } != 1 || path.startsWith("tags/") || path.startsWith("artists/")) return null
        val gid = NUMBER.find(path)?.groupValues?.get(1) ?: return null
        val title = t.selectFirst(".title .text")?.text()?.trim().orEmpty()
        if (gid in hiddenIds || title.isEmpty() || HIDDEN_WORD.containsMatchIn(title)) return null
        val lines = box.select(".single-line").map { it.text().trim() }.filter { it.isNotEmpty() }
        val artist = lines.firstOrNull { it.startsWith("Artist:", true) }?.substringAfter(':')?.trim()
        return MangaRef(
            source = id, id = gid, title = title,
            // the picture token without its signature: the small cover that does not run out
            cover = cover(COVER.find(t.selectFirst("img")?.attr("src").orEmpty())?.groupValues?.get(1).orEmpty()),
            tags = knownTags[gid].orEmpty(),
            subtitle = artist ?: lines.firstOrNull().orEmpty(),
        )
    }

    private suspend fun list(path: String): PageResult {
        val (code, html) = Http.getRaw(baseUrl + path)
        if (code == 404) return NONE
        if (code !in 200..299) throw SourceException("Doujins.com answered $code")
        val doc = Jsoup.parse(html, baseUrl + path)
        val items = doc.select("div.thumbnail-doujin").mapNotNull { item(it) }.distinctBy { it.id }
        return Safety.filter(PageResult(items, doc.selectFirst("ul.pagination a.page-link[rel=next]") != null))
    }

    /** What a tag adds to the word search: a picked tag's name, a typed tag's own words. */
    private fun word(t: Tag) = (if (t.id.isEmpty() || t.id.all { it.isDigit() }) t.label else t.id).trim()

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        val sort = query.selects["sort"].orEmpty()
        val typed = listOf(query.text, query.artist) + query.include.map { word(it) }
        if (typed.any { it.isNotBlank() && unsafe(it) } || query.include.any { it.id in HIDDEN_IDS }) return NONE
        // quoted phrases find nothing on the site: every word goes in plain
        val words = typed.flatMap { it.replace("\"", " ").trim().split(Regex("""\s+""")) }.filter { it.isNotEmpty() }
        // the site wants at least one word to look for; without one the time-span lists stand in (they know the tags)
        if (words.none { !it.startsWith("-") }) {
            return if (sort == "-cached_views" || sort == "-cached_score") feed(page, 30, sort, query.exclude) else feed(page, 7, sort, query.exclude)
        }
        // an exclusion of several words uses the site's hyphenated tag alias ("-big-breasts")
        val minus = query.exclude.map { "-" + word(it).lowercase().replace(Regex("""\s+"""), "-") }.filter { it.length > 1 }
        val q = (words + minus).joinToString(" ") + " " + GUARD
        return list("/searches?words=" + q.urlEncode() + (if (sort.isNotEmpty()) "&sort=$sort" else "") + (if (page > 1) "&page=$page" else ""))
    }

    // ---------- tags ----------

    /** The site's featured tags (/tags, 2026-12) without its two tags for child-like characters. */
    private val TAGS: List<Tag> by lazy {
        Safety.cleanTags(TAG_TABLE.split(';').mapNotNull { e ->
            val p = e.trim().split('|')
            if (p.size < 2 || p[0] in HIDDEN_IDS || unsafe(p[1])) null else Tag(p[0], p[1], "Tag")
        })
    }

    override suspend fun tags(): List<Tag> = TAGS

    override suspend fun suggestTags(query: String): List<Tag> {
        val q = query.trim()
        if (q.isEmpty() || unsafe(q)) return emptyList()
        // the featured tags, then the names seen on galleries so far; any other word is searched as typed
        val seen = seenTags.values.filter { n -> TAGS.none { it.label.equals(n, true) } && !unsafe(n) }.map { Tag(it, it, "Tag") }
        val local = (TAGS + seen).filter { it.label.contains(q, true) }.sortedBy { !it.label.startsWith(q, true) }.take(40)
        return Safety.cleanTags(local + Tag(q, "$q (any word)", "typed")).distinctBy { it.label.lowercase() }
    }

    // ---------- gallery ----------

    private class Cached(val at: Long, val doc: Document)
    private val galleries = ConcurrentHashMap<String, Cached>()

    /** Any name opens a gallery as long as the address ends with its number. Kept 40 minutes: its picture addresses last 60. */
    private suspend fun gallery(gid: String): Document {
        galleries[gid]?.takeIf { System.currentTimeMillis() - it.at < 40 * 60_000L }?.let { return it.doc }
        val url = webUrl(MangaRef(id, gid, ""))
        val (code, html) = Http.getRaw(url)
        if (code == 404) throw SourceException("Gallery not found")
        if (code !in 200..299) throw SourceException("Doujins.com answered $code")
        val doc = Jsoup.parse(html, url)
        // a series or section number opens a list of galleries instead
        if (doc.selectFirst("#gallery") == null) throw SourceException("Gallery not found")
        val tags = tags(doc)
        if (tags.any { it.first in HIDDEN_IDS || unsafe(it.second) }) hiddenIds += gid else learn(gid, tags.map { it.second })
        if (galleries.size > 40) galleries.clear()
        galleries[gid] = Cached(System.currentTimeMillis(), doc)
        return doc
    }

    /** (tag number, name) of the "Tag" box (it is in the page twice, for wide and narrow screens). */
    private fun tags(doc: Document): List<Pair<String, String>> =
        doc.select("li.tag-area a[href*=tag_id=]").map { it.attr("href").substringAfter("tag_id=").takeWhile { c -> c.isDigit() } to it.text().trim() }
            .filter { it.second.isNotEmpty() }.distinctBy { it.second.lowercase() }

    private fun hidden(gid: String, doc: Document) =
        gid in hiddenIds || tags(doc).any { it.first in HIDDEN_IDS || unsafe(it.second) } || HIDDEN_WORD.containsMatchIn(title(doc))

    /** "Series » Doujins » Title": the last link is the gallery, the first its series. */
    private fun crumbs(doc: Document) = doc.selectFirst("div.folder-title")?.select("a")?.map { it.text().trim() }?.filter { it.isNotEmpty() }.orEmpty()
    private fun title(doc: Document) = crumbs(doc).lastOrNull().orEmpty()

    /** The gallery's pictures in reading order: (token, signed address). */
    private fun pictures(doc: Document): List<Pair<String, String>> =
        doc.select("img.doujin[data-file]").mapNotNull { i ->
            val file = i.attr("data-file")
            val token = i.attr("data-link").removePrefix("#").ifEmpty { COVER.find(file)?.groupValues?.get(1).orEmpty() }
            if (file.startsWith("http") && token.isNotEmpty()) token to file else null
        }

    /** "June 10th, 2024 • 4 images" and "Translated by: ..." lines under the title. */
    private fun messages(doc: Document) = doc.select("div.folder-message").map { it.text().trim() }.filter { it.isNotEmpty() }.distinct()

    private val POSTED = Regex("""([A-Z][a-z]+) (\d{1,2})(?:st|nd|rd|th)?, (\d{4})""")
    private val MONTHS = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")

    private fun posted(doc: Document): Pair<String, Long> {
        val m = messages(doc).firstNotNullOfOrNull { POSTED.find(it) } ?: return "" to 0L
        val month = MONTHS.indexOf(m.groupValues[1].lowercase()) + 1
        val at = if (month == 0) 0L else runCatching {
            java.time.LocalDate.of(m.groupValues[3].toInt(), month, m.groupValues[2].toInt()).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        }.getOrDefault(0L)
        return m.value to at
    }

    override suspend fun details(ref: MangaRef): MangaDetails {
        val doc = gallery(ref.id)
        if (hidden(ref.id, doc)) throw SourceException("This title is hidden")
        val crumbs = crumbs(doc)
        val tags = tags(doc).map { it.second }
        val pics = pictures(doc)
        val count = pics.size.takeIf { it > 0 } ?: doc.selectFirst("#total_object")?.attr("value")?.toIntOrNull() ?: 0
        val artists = doc.selectFirst("div.gallery-artist")?.select("a")?.map { it.text().trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val series = crumbs.dropLast(1).firstOrNull().orEmpty()
        val percent = doc.selectFirst(".mark-percent")?.text()?.trim().orEmpty()
        val up = doc.selectFirst(".mark-up-count")?.text()?.trim().orEmpty()
        val down = doc.selectFirst(".mark-down-count")?.text()?.trim().orEmpty()
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, title(doc).ifEmpty { ref.title },
                cover = ref.cover.ifEmpty { cover(pics.firstOrNull()?.first.orEmpty()) },
                tags = tags + listOf(series).filter { it.isNotEmpty() },
                subtitle = if (count > 0) "$count pages" else ref.subtitle),
            artists = artists,
            genres = tags,
            tagGroups = listOfNotNull(series.takeIf { it.isNotEmpty() }?.let { TagGroup("Series", listOf(it)) }),
            status = "Complete",
            type = crumbs.drop(1).dropLast(1).firstOrNull().orEmpty(),
            url = webUrl(ref),
            pageCount = count,
            rating = percent,
            extra = listOfNotNull(
                posted(doc).first.ifEmpty { null }?.let { "Posted" to it },
                messages(doc).firstOrNull { it.startsWith("Translated by", true) }?.substringAfter(':')?.trim()?.ifEmpty { null }?.let { "Translated by" to it },
                if (up.isNotEmpty() && down.isNotEmpty()) "Votes" to "$up up · $down down" else null,
            ),
        )
        if (Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    override suspend fun chapters(ref: MangaRef): List<Chapter> {
        val doc = gallery(ref.id)
        val n = pictures(doc).size
        return listOf(Chapter("g", "Gallery · $n pages", 1f, posted(doc).second, "", n))
    }

    /** The signed addresses run out after an hour, so a page only names its picture; [imageUrl] hands out a fresh address. */
    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        val doc = gallery(ref.id)
        if (hidden(ref.id, doc) || Safety.blocked(tags(doc).map { it.second }, id)) throw SourceException("This title is hidden")
        val pics = pictures(doc)
        if (pics.isEmpty()) throw SourceException("Doujins.com shows no pages for this gallery (it may be for its premium members)")
        return pics.mapIndexed { i, p -> Page(i, "", pageUrl = "${ref.id}#${p.first}") }
    }

    override suspend fun imageUrl(page: Page): String {
        if (page.url.isNotEmpty()) return page.url
        val gid = page.pageUrl.substringBefore('#')
        val token = page.pageUrl.substringAfter('#', "")
        if (gid.isEmpty() || token.isEmpty()) throw SourceException("No picture address")
        return pictures(gallery(gid)).firstOrNull { it.first == token }?.second ?: throw SourceException("Doujins.com no longer lists this page")
    }

    /** More by the same artist, through the guarded word search (the site's "similar" list carries no tags). */
    override suspend fun related(ref: MangaRef, details: MangaDetails): List<MangaRef> {
        val artist = details.artists.firstOrNull()?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { search(SearchQuery(artist = artist), 1).items }.getOrDefault(emptyList()).filter { it.id != ref.id }
    }

    override fun webUrl(ref: MangaRef) = "$baseUrl/s/g-${ref.id}"

    // number|name of /tags, 2026-12
    private const val TAG_TABLE = "45943|Audio;14|Bakunyuu;1320|BBW;153|Bondage;26618|Brother x Sister;12|Cheating;27962|Dark Skin;" +
        "26762|Father x Daughter;196|Femdom;2341|Footjob;26728|Fucked Silly;715|Futanari;10|Gang-bang;26727|Gender Bender;135|Innocent;" +
        "429|Lactation;22|Masturbation;9847|MILF;26624|Mind Break;28131|Mind Control;28337|Monster Girl;9389|Mother x Son;9867|Netorare;" +
        "644|Pantyhose;4349|Pegging;128|Pregnant;30|Rape;60|Schoolgirl;958|Sleeping;8491|Slut;543|Succubus;419|Tentacles;28015|Trap Yaoi;34|Yuri"
}
