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
import com.yoruc.mangacracker.core.urlEncode
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.util.concurrent.ConcurrentHashMap

/**
 * multporn.net (Drupal) through its HTML pages: the comics and the hentai manga sections; its videos, games, flash and
 * picture sections are left alone. Every title is one gallery whose picture list is the page's Juicebox XML. No age
 * button. The site's "Mini Girl" / "Mini Male" tags are hidden here as well as what Safety hides.
 * Spec: _dev_tools/specs/multporn.md
 */
object MultpornSource : Source {
    override val id = "multporn"
    override val name = "Multporn"
    override val baseUrl = "https://multporn.net"
    override val blurb = "multporn.net · porn comics & hentai manga"
    override val color = 0xFFD9480F
    override val nsfw = true
    override val hasChapters = false
    /** One tag page or a word search: nothing can be left out. */
    override val canExclude = false

    /** The site's own words for child-like characters (tag names in lower case, and their address slugs). */
    private val HIDDEN = setOf("mini girl", "mini male")
    private val HIDDEN_SLUGS = setOf("mini_girl", "mini_male")

    init {
        // covers and pages answer 403 to a foreign Referer (none at all is fine)
        Http.referers["multporn.net"] = "$baseUrl/"
        // pages only: a host-wide gap does not count for pictures
        Http.rateLimits["multporn.net"] = 700L
    }

    override val selects = listOf(
        SelectDef("kind", "Section", listOf("comics" to "Comics", "manga" to "Hentai manga")),
        SelectDef("sort", "Sort", listOf("" to "Newest", "views" to "Most viewed", "today" to "Views today", "updated" to "Recently updated")),
    )

    private val NONE = PageResult(emptyList(), false)

    private suspend fun raw(path: String): String? {
        val (code, html) = Http.getRaw(baseUrl + path)
        if (code == 404) return null
        if (code !in 200..299) throw SourceException("Multporn answered $code")
        return html
    }

    private suspend fun page(path: String): Document? = raw(path)?.let { Jsoup.parse(it, baseUrl + path) }

    // ---------- lists ----------

    private fun unsafe(name: String) = Safety.isMinorTag(name) || name.trim().lowercase().replace('_', ' ') in HIDDEN

    private fun item(a: Element): MangaRef? {
        val path = a.attr("href").substringBefore('?').trim('/')
        if (!path.startsWith("comics/") && !path.startsWith("hentai_manga/")) return null
        // lists are rows (new, best, search) or table cells (tag, section and author pages)
        val box = a.parents().firstOrNull { it.tagName() == "td" || it.hasClass("views-row") } ?: return null
        // sections share the /comics/ addresses and show up in the search; only real titles carry this preview field
        val img = box.selectFirst(".views-field-field-preview img") ?: return null
        val tags = box.select(".views-field-field-category .field-content").text().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tags.any { unsafe(it) }) return null
        return MangaRef(id, path, a.text().trim(), cover = img.attr("abs:src"), tags = tags,
            subtitle = box.selectFirst(".views-field-field-author .field-content")?.text()?.trim().orEmpty())
    }

    private fun parseList(doc: Document): PageResult {
        val scope = doc.selectFirst("div.region-content") ?: doc
        val items = scope.select(".views-field-title a[href], .views-field-item-label a[href]").mapNotNull { item(it) }.distinctBy { it.id }
        return Safety.filter(PageResult(items, scope.selectFirst("li.pager-next a") != null))
    }

    private suspend fun list(path: String): PageResult = page(path)?.let { parseList(it) } ?: NONE

    /** The "New" and "Best" pages: type 1 = comics, 3 = hentai manga on both; pages count from 0. */
    private fun feed(manga: Boolean, sort: String, page: Int): String {
        val type = if (manga) 3 else 1
        val base = when (sort) {
            "views" -> "/best?type=$type&sort_by=totalcount_1&sort_order=DESC"
            "today" -> "/best?type=$type&sort_by=daycount&sort_order=DESC"
            "updated" -> "/new?type=$type&sort_by=changed&sort_order=DESC"
            else -> "/new?type=$type&sort_by=created&sort_order=DESC"
        }
        return base + if (page > 1) "&page=${page - 1}" else ""
    }

    /** A tag, section, character or author page: its own sort names, and a two-part page number ("0,<n>"). */
    private fun termPage(path: String, sort: String, page: Int): String {
        val by = if (sort == "views" || sort == "today") "totalcount" else "created"
        return "$path?sort_by=$by&sort_order=DESC" + if (page > 1) "&page=0%2C${page - 1}" else ""
    }

    override suspend fun popular(page: Int) = list(feed(false, "views", page))
    override suspend fun latest(page: Int) = list(feed(false, "", page))

    private fun slugify(s: String) = s.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')

    /** name (lower case) -> the site's path for it ("/authors_comics/suirano", "/characters/…"), learnt from title pages. */
    private val paths = ConcurrentHashMap<String, String>()

    /** The author's own list: known from a title page, else tried on the site (an unknown name is a 404). */
    private suspend fun personPath(name: String, manga: Boolean): String? {
        val key = name.trim().lowercase()
        paths[key]?.takeIf { it.startsWith("/authors") }?.let { return it }
        val slug = slugify(name).ifEmpty { return null }
        val tries = listOf("/authors_comics/$slug", "/authors_hentai_comics/$slug").let { if (manga) it.reversed() else it }
        for (path in tries) {
            val found = runCatching { list(path).items.isNotEmpty() }.getOrDefault(false)
            if (found) { paths[key] = path; return path }
        }
        return null
    }

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        val manga = query.selects["kind"] == "manga"
        val sort = query.selects["sort"].orEmpty()
        val terms = query.include.map { resolve(it) }
        if (query.include.any { unsafe(it.label) || it.id.substringAfterLast('/') in HIDDEN_SLUGS } ||
            (query.text.split(' ') + query.text + query.artist).any { it.isNotBlank() && unsafe(it) }) return NONE
        val person = if (query.artist.isNotBlank()) personPath(query.artist, manga) else null
        // a name the site has no author page for, and a tag it has no page for, are searched as words
        val loose = query.include.filterIndexed { i, _ -> terms[i].isEmpty() }.map { it.label }
        val text = (listOf(query.text.trim(), if (person == null) query.artist.trim() else "") + loose).filter { it.isNotEmpty() }.joinToString(" ")
        if (text.isEmpty()) {
            val term = person ?: terms.firstOrNull { it.isNotEmpty() }
            return if (term != null) list(termPage(term, sort, page)) else list(feed(manga, sort, page))
        }
        // the word search knows no tags: tag names go in as more words. i_type 2 = titles only, node_type 2 = comics, 9 = hentai
        val q = (listOf(text) + query.include.filterIndexed { i, _ -> terms[i].isNotEmpty() }.map { it.label }).joinToString(" ")
        return list("/search?search=" + q.urlEncode() + "&i_type=2&node_type=" + (if (manga) 9 else 2) + if (page > 1) "&page=${page - 1}" else "")
    }

    // ---------- tags ----------

    private val TAGS: List<Tag> by lazy {
        fun table(text: String, prefix: String, group: String) = text.split(';').mapNotNull { e ->
            val p = e.trim().split('|')
            if (p.size < 2 || p[0] in HIDDEN_SLUGS) null else Tag("$prefix/${p[0]}", p[1], group)
        }
        Safety.cleanTags(table(COMIC_TAGS, "/category", "Comics") + table(MANGA_TAGS, "/category_hentai", "Hentai manga"))
    }

    override suspend fun tags(): List<Tag> = TAGS

    /** A tag from the picker (its id is the site path), or a name from a title page / typed: -> the path, or "" for words. */
    private fun resolve(t: Tag): String {
        if (t.id.startsWith("/")) return t.id
        paths[t.label.lowercase()]?.let { return it }
        return TAGS.firstOrNull { it.label.equals(t.label, true) }?.id.orEmpty()
    }

    override fun tagQuery(name: String): SearchQuery {
        val path = paths[name.lowercase()] ?: TAGS.firstOrNull { it.label.equals(name, true) }?.id
        return if (path != null) SearchQuery(include = listOf(Tag(path, name))) else SearchQuery(text = name)
    }

    // ---------- title ----------

    private class Comic(val doc: Document, val xml: String, val fields: Map<String, List<String>>)

    /** path -> (fetched at, page): details, pages and related share one download for five minutes. */
    private val cache = ConcurrentHashMap<String, Pair<Long, Comic>>()
    private val CONFIG = Regex(""""configUrl":"([^"]+)"""")
    private val NODE = Regex("""field--node--(\d+)--""")

    private suspend fun comic(path: String): Comic {
        val hit = cache[path]
        if (hit != null && System.currentTimeMillis() - hit.first < 300_000) return hit.second
        val html = raw("/$path") ?: throw SourceException("Title not found on Multporn")
        val doc = Jsoup.parse(html, "$baseUrl/$path")
        // the gallery's picture list: its address is in the page settings (the checksum in it is not needed)
        val xml = CONFIG.find(html)?.groupValues?.get(1)?.replace("\\/", "/")
            ?: NODE.find(html)?.groupValues?.get(1)?.let { "/juicebox/xml/field/node/$it/field_com_pages/full" }
            // a section page (a list of titles) has neither
            ?: throw SourceException("This page is not a comic")
        // "Author:", "Section:", "Characters:", "Tags:", "User tags:" rows, the same on comics and hentai manga
        val fields = LinkedHashMap<String, List<String>>()
        doc.select("div.field-type-taxonomy-term-reference").forEach { f ->
            val label = f.selectFirst(".field-label")?.text()?.trim()?.removeSuffix(":")?.trim()?.lowercase() ?: return@forEach
            fields[label] = f.select("a[href]").mapNotNull { a ->
                val n = a.text().trim().ifEmpty { return@mapNotNull null }
                // user tags are free words with pages of every kind of content: searched as words instead
                if (label != "user tags") paths[n.lowercase()] = a.attr("href").substringBefore('?')
                n
            }
        }
        return Comic(doc, xml, fields).also { if (cache.size > 60) cache.clear(); cache[path] = System.currentTimeMillis() to it }
    }

    private class Pic(val large: String, val original: String)
    private val lists = ConcurrentHashMap<String, List<Pic>>()

    private suspend fun pictures(path: String, c: Comic): List<Pic> {
        lists[path]?.let { return it }
        val xml = Jsoup.parse(Http.get(baseUrl + c.xml), baseUrl, Parser.xmlParser())
        // largeImageURL = at most 2048 px high, linkURL = the uploaded file (several MB a page on some titles)
        val list = xml.select("image").mapNotNull { i ->
            val link = i.attr("linkURL")
            val large = i.attr("largeImageURL").ifEmpty { i.attr("imageURL") }.ifEmpty { link }
            if (large.startsWith("http")) Pic(large, link) else null
        }
        if (list.isNotEmpty()) { if (lists.size > 60) lists.clear(); lists[path] = list }
        return list
    }

    private fun hidden(c: Comic) = c.fields.values.flatten().any { unsafe(it) }

    override suspend fun details(ref: MangaRef): MangaDetails {
        val c = comic(ref.id)
        if (hidden(c)) throw SourceException("This title is hidden")
        fun of(k: String) = c.fields[k].orEmpty()
        val count = runCatching { pictures(ref.id, c).size }.getOrDefault(0)
        val manga = ref.id.startsWith("hentai_manga/")
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, c.doc.selectFirst("h1#page-title")?.text()?.trim().orEmpty().ifEmpty { ref.title },
                cover = ref.cover.ifEmpty { c.doc.selectFirst("meta[property=og:image]")?.attr("content").orEmpty() },
                // user tags too: they are where words like "young" turn up
                tags = of("tags") + of("user tags") + of("characters"),
                subtitle = if (count > 0) "$count pages" else ref.subtitle),
            artists = of("author"),
            genres = of("tags"),
            tagGroups = listOf("section" to "Section", "characters" to "Characters", "user tags" to "User tags")
                .mapNotNull { (k, label) -> of(k).takeIf { it.isNotEmpty() }?.let { TagGroup(label, it) } },
            status = "Complete",
            type = if (manga) "Hentai manga" else "Comic",
            url = webUrl(ref),
            pageCount = count,
            rating = c.doc.selectFirst("div.field-name-field-vote span.average-rating span")?.text()?.trim()?.toFloatOrNull()
                ?.takeIf { it > 0 }?.let { "★ %.1f".format(it) }.orEmpty(),
            // "29357013 views"
            extra = listOfNotNull(c.doc.selectFirst("li.statistics_counter span")?.text()?.substringBefore(' ')?.toLongOrNull()
                ?.let { "Views" to "%,d".format(it) }),
        )
        if (Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    override suspend fun chapters(ref: MangaRef): List<Chapter> {
        val n = runCatching { pictures(ref.id, comic(ref.id)).size }.getOrDefault(0)
        return listOf(Chapter("g", "Gallery · $n pages", 1f, 0L, "", n))
    }

    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        val c = comic(ref.id)
        if (hidden(c) || c.fields.values.flatten().any { Safety.blocked(listOf(it), id) }) throw SourceException("This title is hidden")
        val list = pictures(ref.id, c)
        if (list.isEmpty()) throw SourceException("Multporn sent no pages for this title")
        return list.mapIndexed { i, p -> Page(i, p.large, original = if (p.original.startsWith("http") && p.original != p.large) p.original else "") }
    }

    /** More by the same author (else from the same section): the page's own "random" row is not related to the title. */
    override suspend fun related(ref: MangaRef, details: MangaDetails): List<MangaRef> {
        val c = runCatching { comic(ref.id) }.getOrNull() ?: return emptyList()
        val path = (c.fields["author"].orEmpty() + c.fields["section"].orEmpty()).firstNotNullOfOrNull { paths[it.lowercase()] } ?: return emptyList()
        return runCatching { list(termPage(path, "views", 1)).items }.getOrDefault(emptyList()).filter { it.id != ref.id }
    }

    override fun webUrl(ref: MangaRef) = "$baseUrl/${ref.id}"

    // slug|name of /category_comic (7 pages) and /manga_tags (3 pages), 2026-12
    private const val COMIC_TAGS = "adventure|Adventure;ai_generated|AI Generated;aliens|Aliens;anal|Anal;anal_beads|Anal Beads;" +
        "anal_creampie|Anal Creampie;anal_plug|Anal Plug;angels|Angels;anilingus|Anilingus;animals|Animals;animated|Animated;asian|Asian;" +
        "bdsm|BDSM;best|Best;big_ass|Big Ass;big_dick|Big Dick;big_tits|Big Tits;bikini|Bikini;blackmail|Blackmail;blowjob|Blowjob;" +
        "bondage|Bondage;bra|Bra;brother|Brother;comedy|Comedy;compulsion|Compulsion;condom|Condom;cosplay|Cosplay;creampie|Creampie;" +
        "cuckold|Cuckold;cum_on_ass|Cum On Ass;cum_shots|Cum Shots;cum_swallow|Cum Swallow;cunnilingus|Cunnilingus;daughter|Daughter;" +
        "deepthroat|Deepthroat;deformed|Deformed;demons|Demons;dildo|Dildo;domination|Domination;double_penetration|Double Penetration;" +
        "ebony|Ebony;elf|Elf;erotic|Erotic;fantasy|Fantasy;father|Father;femdom|Femdom;fingering|Fingering;fisting|Fisting;footjob|Footjob;" +
        "furry|Furry;futanari|Futanari;gangbang|Gangbang;gay|Gay;gender_bender|Gender bender;glasses|Glasses;gloves|Gloves;goblins|Goblins;" +
        "grandpa|Grandpa;group_sex|Group Sex;handjob|Handjob;hardcore|Hardcore;hypnotic|Hypnotic;improvised_dildo|Improvised Dildo;" +
        "lactation|Lactation;latex|Latex;lesbians|Lesbians;licking|Licking;lingerie|Lingerie;little_tits|Little Tits;masturbation|Masturbation;" +
        "milf|MILF;mind_control|Mind Control;monster|Monster;mother|Mother;nipple_piercing|Nipple Piercing;no_sex|No Sex;no_text|No text;" +
        "ntr|NTR;oral|Oral;orcs|Orcs;pants|Pants;pantyhose|Pantyhose;pet|Pet;pony|Pony;pregnant|Pregnant;prostitution|Prostitution;rape|Rape;" +
        "ravishment|Ravishment;robots|Robots;romance|Romance;rule_63|Rule 63;school_uniform|School Uniform;sci_fi|Sci-Fi;" +
        "sex_and_magic|Sex and Magic;sister|Sister;son|Son;squirt|Squirt;stockings|Stockings;straight|Straight;strapon|Strapon;" +
        "stretching|Stretching;submission|Submission;sucking|Sucking;superhero|Superhero;swimsuit|Swimsuit;teacher|Teacher;" +
        "tentacles|Tentacles;threesome|Threesome;titfuck|Titfuck;transformation|Transformation;tribbing|Tribbing;" +
        "triple_penetration|Triple Penetration;ugly_bastard|Ugly Bastard;uncle|Uncle;vaginal_sex|Vaginal Sex;" +
        "very_close_relatives|Very Close Relatives;vibrator|Vibrator;virgin|Virgin;x_ray|X-Ray"

    private const val MANGA_TAGS = "ahegao|Ahegao;aliens|Aliens;anal_sex|Anal sex;animated|Animated;bdsm|BDSM;bestiality|Bestiality;" +
        "big_tits|Big tits;bikini|Bikini;blowjob|Blowjob;bukkake|Bukkake;censored|Censored;choking|Choking;comedy|Comedy;cosplay|Cosplay;" +
        "creampie|Creampie;cum_swallow|Cum swallow;cunnilingus|Cunnilingus;deepthroat|Deepthroat;domination|Domination;" +
        "double_penetration|Double penetration;drunk|Drunk;ebony|Ebony;elf|Elf;erotic|Erotic;exhibitionism|Exhibitionism;fantasy|Fantasy;" +
        "femdom|Femdom;fingering|Fingering;footjob|Footjob;full_color|Full color;furry|Furry;futanari_dickgirl|Futanari - Dickgirl;" +
        "gangbang|Gangbang;gender_change|Gender Change;group_sex|Group Sex;hard|Hard;harem|Harem;incest|Incest;kuudere|Kuudere;" +
        "lactation|Lactation;latex|Latex;licking|Licking;lingerie|Lingerie;magic|Magic;mahou_shoujo|Mahou shoujo;masturbation|Masturbation;" +
        "megane|Megane;milf|MILF;mind_break|Mind Break;mind_control|Mind Control;monsters|Monsters;neko|Neko;netorare|Netorare;nymph|Nymph;" +
        "oral|Oral;oyakodon|Oyakodon;paizuri|Paizuri;pet|Pet;position_69|Position 69;pregnant|Pregnant;rape|Rape;robots|Robots;" +
        "romance|Romance;rule_63|Rule 63;school_girl|School girl;sci_fi|Sci-fi;sex_toys|Sex toys;shibari|Shibari;sleeping|Sleeping;" +
        "squirting|Squirting;straight|Straight;submission|Submission;succubus|Succubus;sucking|Sucking;swimsuit|Swimsuit;tentacles|Tentacles;" +
        "threesome|Threesome;transformation|Transformation;tsundere|Tsundere;uncensored|Uncensored;virgin|Virgin;voyeurism|Voyeurism;" +
        "x_ray|X-Ray;yaoi|Yaoi;yuri|Yuri"
}
