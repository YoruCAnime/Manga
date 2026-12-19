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
import com.yoruc.mangacracker.core.isoToMillis
import com.yoruc.mangacracker.core.urlEncode
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * wnacg.com (紳士漫畫) through its HTML pages: doujinshi, tankoubon and magazine galleries, most of them in Chinese. A title
 * is one gallery, or a "合集" (collection) whose chapters are galleries of their own, so the source has chapters: a plain
 * gallery shows one. Picture addresses come from the gallery's script file and carry a signature that runs out, so they
 * are read fresh every time. No age button; the site's slider puzzle is for signing in only and is never touched.
 * Titles and tags with the Chinese / Japanese words for minors are dropped here ([MINOR]). Spec: _dev_tools/specs/wnacg.md
 */
object WnacgSource : Source {
    override val id = "wnacg"
    override val name = "紳士漫畫 (wnacg)"
    override val baseUrl = "https://www.wnacg.com"
    override val blurb = "wnacg.com · 同人誌 / 單行本 / 雜誌, Chinese & Japanese"
    override val color = 0xFF2F7DF6
    override val nsfw = true

    /**
     * Minors' words as this site writes them (Chinese, Japanese, Latin). ロリ / ろり not after the letters that make
     * ポロリ, ペロリ, カロリー … of them; "loli" / "shota" not inside another word (hololive).
     */
    private val MINOR = Regex(
        "蘿莉|萝莉|羅莉|罗莉|蘿利|萝利|(?<![ポペカコトホボ])ロリ|(?<![ぽぺとほこ])ろり|正太|ショタ|しょた|幼女|幼兒|幼儿|幼児|幼童|幼稚園|幼稚园|園児|" +
            "女児|男児|兒童|儿童|児童|女童|男童|小學生|小学生|小女孩|小男孩|小孩|熊孩子|雌小鬼|メスガキ|未成年|(?<![a-z])loli|(?<![a-z])shota",
        RegexOption.IGNORE_CASE,
    )
    /** The same, as full tag names for the search's own "leave these tags out" field (every search carries them). */
    private val GUARD = listOf("蘿莉", "萝莉", "正太", "ロリ", "ショタ", "幼女", "小孩開大車")

    private fun minor(s: String) = s.isNotBlank() && (MINOR.containsMatchIn(s) || Safety.isMinorTag(s))

    init {
        // pages only: pictures are on qy0.ru hosts, which take any Referer or none
        Http.rateLimits["wnacg.com"] = 800L
        // a phone browser gets another page layout (no gallery list in it): always ask as a desktop one
        Http.userAgents["wnacg.com"] = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    /** id, the path the title page shows ("分類：同人誌／漢化"), the menu label. */
    private val CATES = listOf(
        Triple("5", "同人誌", "同人誌 · Doujinshi"), Triple("1", "同人誌／漢化", "　└ 漢化 Chinese"), Triple("12", "同人誌／日語", "　└ 日語 Japanese"),
        Triple("16", "同人誌／English", "　└ English"), Triple("2", "同人誌／CG畫集", "　└ CG畫集 CG sets"),
        Triple("6", "單行本", "單行本 · Tankoubon"), Triple("9", "單行本／漢化", "　└ 漢化 Chinese"), Triple("13", "單行本／日語", "　└ 日語 Japanese"),
        Triple("17", "單行本／English", "　└ English"),
        Triple("7", "雜誌&短篇", "雜誌&短篇 · Magazines & shorts"), Triple("10", "雜誌&短篇／漢化", "　└ 漢化 Chinese"),
        Triple("14", "雜誌&短篇／日語", "　└ 日語 Japanese"), Triple("18", "雜誌&短篇／English", "　└ English"),
        Triple("22", "3D&漫畫", "3D&漫畫 · 3D comics"), Triple("23", "3D&漫畫／漢化", "　└ 漢化 Chinese"),
        Triple("3", "寫真&Cosplay", "寫真&Cosplay"), Triple("37", "AI圖集", "AI圖集 · AI sets"),
    )

    override val selects = listOf(
        SelectDef("cate", "分類 Category", listOf("" to "全部 All") + CATES.map { it.first to it.third }),
        // "newest" is the plain list; the others are the site's favourites ranking (browsing) or search heat (searching)
        SelectDef("sort", "排序 Sort", listOf("" to "最新 Newest", "day" to "今日 Today", "week" to "本週 This week", "month" to "本月 This month", "year" to "今年 This year")),
    )

    private val NONE = PageResult(emptyList(), false)

    private suspend fun page(path: String): Document? {
        val (code, html) = Http.getRaw(baseUrl + path)
        if (code == 404) return null
        if (code !in 200..299) throw SourceException("wnacg answered $code")
        return Jsoup.parse(html, baseUrl + path)
    }

    /** Picture addresses come as "//host/…" (title pages even as "////host/…"). */
    private fun pic(src: String) = when {
        src.startsWith("//") -> "https://" + src.trimStart('/')
        src.startsWith("http") -> src
        else -> ""
    }

    // ---------- lists ----------

    private val AID = Regex("""aid-(\d+)""")
    private val PICS = Regex("""(\d+)\s*張""")
    private val EPISODES = Regex("""(\d+)\s*話""")

    private fun item(li: Element): MangaRef? {
        val a = li.selectFirst("div.pic_box a[href*=photos-index-aid-]") ?: li.selectFirst("div.title a[href*=photos-index-aid-]") ?: return null
        val aid = AID.find(a.attr("href"))?.groupValues?.get(1) ?: return null
        val title = a.attr("title").ifEmpty { li.selectFirst("div.title a")?.text().orEmpty() }.trim()
        if (title.isEmpty() || minor(title)) return null
        val img = li.selectFirst("div.pic_box img")
        // "2026-12-20, 224張圖片" or "13話" for a collection
        val info = li.selectFirst("div.info_col")?.text().orEmpty()
        // search results say the category in the box's class; the AI sets are the one the app has a switch for
        val ai = li.selectFirst("div.pic_box")?.hasClass("cate-37") == true
        return MangaRef(
            source = id, id = aid, title = title,
            cover = pic(img?.attr("data-original")?.ifEmpty { null } ?: img?.attr("src").orEmpty()),
            tags = if (ai) listOf("ai generated") else emptyList(),
            subtitle = EPISODES.find(info)?.let { "${it.groupValues[1]} chapters" } ?: PICS.find(info)?.let { "${it.groupValues[1]} pages" }.orEmpty(),
        )
    }

    private suspend fun list(path: String, page: Int, ai: Boolean = false): PageResult {
        val doc = page(path) ?: return NONE
        val items = doc.select("li.gallary_item").mapNotNull { item(it) }.distinctBy { it.id }
            .map { if (ai && it.tags.isEmpty()) it.copy(tags = listOf("ai generated")) else it }
        // "後頁>" on the lists; the search pager only has numbers
        val pager = doc.selectFirst("div.paginator")
        val more = pager != null && (pager.selectFirst("span.next a") != null || pager.select("a").any { it.text().trim() == (page + 1).toString() })
        return Safety.filter(PageResult(items, more))
    }

    /** Browsing without words: the newest list, or the favourites ranking of a day / week / month / year. */
    private suspend fun browse(cate: String, sort: String, page: Int): PageResult {
        val path = when {
            sort.isEmpty() -> "/albums-index-page-$page" + (if (cate.isEmpty()) "" else "-cate-$cate") + ".html"
            page <= 1 -> "/albums-favorite_ranking-type-$sort-cate" + (if (cate.isEmpty()) "" else "-$cate") + ".html"
            else -> "/albums-favorite_ranking-page-$page-type-$sort" + (if (cate.isEmpty()) "" else "-cate-$cate") + ".html"
        }
        return list(path, page, ai = cate == "37")
    }

    override suspend fun popular(page: Int) = browse("", "month", page)
    override suspend fun latest(page: Int) = browse("", "", page)

    /** tag name -> the name as its own list's address wants it (the site rewrites some signs: "Mk-Co" is "Mk_%21_Co"). */
    private val tagSlugs = ConcurrentHashMap<String, String>()
    private val PLAIN = Regex("""[\p{L}\p{N}]+""")

    private fun tagSlug(name: String): String? = tagSlugs[name] ?: name.takeIf { PLAIN.matches(it) }?.urlEncode()

    private fun csv(names: List<String>) = names.joinToString(",").urlEncode()

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        val cate = query.selects["cate"].orEmpty()
        val sort = query.selects["sort"].orEmpty()
        val inc = query.include.map { it.id.ifEmpty { it.label }.trim() }.filter { it.isNotEmpty() }
        val exc = query.exclude.map { it.id.ifEmpty { it.label }.trim() }.filter { it.isNotEmpty() }
        val text = listOf(query.text.trim(), query.artist.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        if (minor(text) || text.split(' ').any { minor(it) } || inc.any { minor(it) }) return NONE
        if (text.isEmpty() && inc.isEmpty()) return browse(cate, sort, page)
        // one tag alone has its own list
        if (text.isEmpty() && inc.size == 1 && exc.isEmpty() && cate.isEmpty() && sort.isEmpty()) {
            tagSlug(inc[0])?.let { return list("/albums-index-page-$page-tag-$it.html", page) }
        }
        // the search wants words (an empty q finds nothing): with tags only, the first tag is the word.
        // tag = all of these, xtag = none of these (full tag names), cate = category ids
        val heat = if (sort.isEmpty()) "create_time_DESC" else "heat_${sort}_DESC"
        val url = "/search/index.php?q=" + text.ifEmpty { inc[0] }.urlEncode() + "&m=&syn=yes&f=_all&s=$heat" +
            (if (cate.isEmpty()) "" else "&cate=$cate") +
            (if (inc.isEmpty()) "" else "&tag=" + csv(inc)) +
            "&xtag=" + csv((GUARD + exc).distinct()) +
            (if (page > 1) "&p=$page" else "")
        return list(url, page, ai = cate == "37")
    }

    override fun tagQuery(name: String): SearchQuery {
        // a category path from a title page ("同人誌／漢化") is the Category select
        CATES.firstOrNull { it.second == name }?.let { return SearchQuery(selects = mapOf("cate" to it.first)) }
        return SearchQuery(include = listOf(Tag(name, name)))
    }

    // ---------- tags ----------

    /** Tags are free words on this site and it has no list of them: the ones seen on its title pages, 2026-12. */
    private val TAGS = listOf(
        "中出", "口交", "肛交", "巨乳", "人妻", "熟女", "NTR", "催眠", "精神控制", "阿黑顏", "潮吹", "女生制服", "連褲襪", "接吻", "自慰",
        "出軌", "偷窺", "后宫", "3P", "足交", "打手槍", "舔陰", "舔肛", "爆肛", "女性主導", "大屁股", "丰满", "多毛", "曬痕", "透視",
        "丸子頭", "友母", "母女丼", "指法", "隱蔽性交", "多口口交", "合集",
    ).map { Tag(it, it, "標籤") }

    override suspend fun tags(): List<Tag> = Safety.cleanTags(TAGS)

    override suspend fun suggestTags(query: String): List<Tag> {
        val q = query.trim()
        if (q.isEmpty() || minor(q)) return emptyList()
        // any word can be a tag (artists and circles are tags too): the typed one as it is
        return (TAGS.filter { it.label.contains(q, true) } + Tag(q, "$q (標籤 tag)", "typed")).distinctBy { it.id }
    }

    // ---------- title ----------

    private class Album(val doc: Document, val title: String, val labels: Map<String, String>, val tags: List<String>, val collection: Boolean)

    /** aid -> (fetched at, page): details, chapters, pages and related share one download for five minutes. */
    private val cache = ConcurrentHashMap<String, Pair<Long, Album>>()

    private suspend fun album(aid: String): Album {
        val hit = cache[aid]
        if (hit != null && System.currentTimeMillis() - hit.first < 300_000) return hit.second
        val doc = page("/photos-index-aid-$aid.html") ?: throw SourceException("Gallery not found on wnacg")
        val box = doc.selectFirst("div.userwrap") ?: throw SourceException("Gallery not found on wnacg")
        // "分類：同人誌／漢化", "頁數：224P" or "章節：13 話", "編號：wnacg415556"
        val labels = box.select("div.uwconn > label").mapNotNull { l ->
            val t = l.text().trim()
            if ('：' in t) t.substringBefore('：').trim() to t.substringAfter('：').trim() else null
        }.toMap()
        val tags = box.select("div.addtags a.tagshow").mapNotNull { a ->
            val n = a.text().trim().ifEmpty { return@mapNotNull null }
            a.attr("href").substringAfter("-tag-", "").removeSuffix(".html").ifEmpty { null }?.let { tagSlugs[n] = it }
            n
        }
        val a = Album(doc, box.selectFirst("h2")?.text()?.trim().orEmpty(), labels, tags, "章節" in labels || doc.selectFirst("#sr_pub") != null)
        if (cache.size > 100) cache.clear()
        cache[aid] = System.currentTimeMillis() to a
        return a
    }

    private fun hidden(a: Album) = minor(a.title) || a.tags.any { minor(it) }

    private fun cats(a: Album) = a.labels["分類"].orEmpty().split('／').map { it.trim() }.filter { it.isNotEmpty() && it != "合集" }

    private fun count(a: Album) = a.labels["頁數"]?.filter { it.isDigit() }?.toIntOrNull() ?: 0

    /** "(C99) [Circle (Artist)] Title [中国翻訳]": the first square bracket names who made it. */
    private val MAKER = Regex("""^\s*(?:\([^)]*\)\s*)?\[([^\]]+)]""")
    private val CIRCLE = Regex("""^(.*?)\s*[(（]([^)）]+)[)）]\s*$""")

    override suspend fun details(ref: MangaRef): MangaDetails {
        val a = album(ref.id)
        if (hidden(a)) throw SourceException("This title is hidden")
        val title = a.title.ifEmpty { ref.title }
        val maker = MAKER.find(title)?.groupValues?.get(1)?.trim().orEmpty()
        val split = CIRCLE.find(maker)
        val cats = cats(a)
        val pages = count(a)
        val episodes = a.labels["章節"]?.filter { it.isDigit() }?.toIntOrNull() ?: 0
        val about = a.doc.select("div.uwconn p").map { it.text().trim() }.firstOrNull { it.startsWith("簡介") }
            ?.substringAfter('：', "")?.trim().orEmpty()
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, title, cover = pic(a.doc.selectFirst("div.uwthumb img")?.attr("src").orEmpty()).ifEmpty { ref.cover },
                tags = a.tags + cats + (if ("AI圖集" in cats) listOf("ai generated") else emptyList()),
                subtitle = if (a.collection) "$episodes chapters" else if (pages > 0) "$pages pages" else ref.subtitle),
            description = about,
            authors = listOfNotNull(split?.groupValues?.get(1)?.trim()?.ifEmpty { null }),
            artists = listOfNotNull((split?.groupValues?.get(2)?.trim() ?: maker).ifEmpty { null }),
            genres = a.tags,
            tagGroups = if (cats.isEmpty()) emptyList() else listOf(TagGroup("分類 Category", listOf(cats.joinToString("／")))),
            status = if (a.collection) "" else "Complete",
            type = cats.firstOrNull().orEmpty(),
            url = webUrl(ref),
            pageCount = pages,
            extra = listOfNotNull(a.doc.selectFirst("div.uwuinfo a p")?.text()?.trim()?.ifEmpty { null }?.let { "投稿者 Uploader" to it }),
        )
        if (Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    /** Artists and circles are tags here when the uploader added them; the word search finds the rest by title. */
    override val authorsAreGroups get() = true

    private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")
    private val NUMBER = Regex("""第\s*(\d+(?:\.\d+)?)\s*話""")
    private val PAGES_P = Regex("""(\d+)P""")

    private fun episodes(doc: Document): List<Chapter> =
        // <a class="tagshow" data-chid="120779" title="第1話《…》 48P 2021-05-20">第1話 …</a>
        doc.select("div.sr_compact a[data-chid]").mapNotNull { e ->
            val aid = e.attr("data-chid").ifEmpty { return@mapNotNull null }
            val name = e.text().replace('\u00a0', ' ').trim()
            val tip = e.attr("title")
            Chapter(aid, name.ifEmpty { "第${aid}話" }, NUMBER.find(name)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f,
                DATE.findAll(tip).lastOrNull()?.value?.let { isoToMillis(it) } ?: 0L, "",
                PAGES_P.findAll(tip).lastOrNull()?.groupValues?.get(1)?.toIntOrNull() ?: 0)
        }

    override suspend fun chapters(ref: MangaRef): List<Chapter> {
        val a = album(ref.id)
        if (!a.collection) {
            val n = count(a)
            // every picture row says "上傳於2026-12-20"
            val at = a.doc.select("li.gallary_item div.info_col").firstNotNullOfOrNull { DATE.find(it.text())?.value }?.let { isoToMillis(it) } ?: 0L
            return listOf(Chapter(ref.id, "Gallery · $n pages", 1f, at, "", n))
        }
        // a collection lists its chapters oldest first, 12 to a page
        val box = a.doc.selectFirst("#sr_pub")
        val total = box?.attr("data-total")?.toIntOrNull() ?: 0
        val per = box?.attr("data-per")?.toIntOrNull()?.takeIf { it > 0 } ?: 12
        val list = ArrayList(episodes(a.doc))
        var n = 2
        while (list.size < total && n <= 40) {
            val more = page("/photos-index-aid-${ref.id}-page-$n.html")?.let { episodes(it) }.orEmpty()
            if (more.isEmpty()) break
            list += more
            n++
        }
        return list.distinctBy { it.id }.mapIndexed { i, c -> if (c.number < 0) c.copy(number = (i + 1).toFloat()) else c }.reversed()
    }

    /** { url: fast_img_host+\"//img5.qy0.ru/data/4155/56/001.webp?verify=…\", caption: … } in the gallery's script file. */
    private val IMAGE = Regex("""url:\s*fast_img_host\s*\+\s*\\?"([^"\\]+)""")

    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        val a = album(ref.id)
        if (hidden(a) || a.tags.any { Safety.blocked(listOf(it), id) }) throw SourceException("This title is hidden")
        // a collection's chapter is a gallery of its own (its id); a plain gallery reads itself
        val aid = chapter.id.takeIf { it.isNotEmpty() && it.all { c -> c.isDigit() } } ?: ref.id
        if (a.collection && aid == ref.id) throw SourceException("Pick a chapter of this collection")
        val js = Http.get("$baseUrl/photos-gallery-aid-$aid.html")
        // the last entry is the site's own "add us to your favourites" picture (/themes/…): left out
        val urls = IMAGE.findAll(js).map { pic(it.groupValues[1]) }.filter { it.isNotEmpty() }.toList()
        if (urls.isEmpty()) throw SourceException("wnacg sent no pages for this gallery")
        return urls.mapIndexed { i, u -> Page(i, u) }
    }

    /** The title page's "similar tags" row. */
    override suspend fun related(ref: MangaRef, details: MangaDetails): List<MangaRef> {
        val a = runCatching { album(ref.id) }.getOrNull() ?: return emptyList()
        return Safety.filter(a.doc.select("div.ar_wrap a.ar_item[href*=photos-index-aid-]").mapNotNull { e ->
            val aid = AID.find(e.attr("href"))?.groupValues?.get(1) ?: return@mapNotNull null
            val title = e.attr("title").ifEmpty { e.selectFirst(".ar_title")?.text().orEmpty() }.trim()
            if (aid == ref.id || title.isEmpty() || minor(title)) null else MangaRef(id, aid, title, cover = pic(e.selectFirst("img")?.attr("src").orEmpty()))
        }.distinctBy { it.id })
    }

    override fun webUrl(ref: MangaRef) = "$baseUrl/photos-index-aid-${ref.id}.html"
}
