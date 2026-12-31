package com.yoruc.mangacracker.video

import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.SourceException
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.core.arr
import com.yoruc.mangacracker.core.get
import com.yoruc.mangacracker.core.int
import com.yoruc.mangacracker.core.str
import com.yoruc.mangacracker.core.text
import com.yoruc.mangacracker.core.urlEncode
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * hentaiplay.net: a WordPress site (theme DeTube) with its JSON API open. One direct MP4 per episode, named in the
 * post's own HTML; the WordPress tags are the genres, release years and studios. The series is a custom taxonomy
 * the API does not list, so a series' episodes come from its HTML page (/episode-list/<slug>/), and so does the
 * "most viewed" order. Spec: _dev_tools/specs/hentaiplay.md.
 */
object HentaiPlaySource : VideoSource {
    override val id = "hentaiplay"
    override val name = "Hentai Play"
    override val baseUrl = "https://hentaiplay.net"
    override val blurb = "hentaiplay.net · subbed episodes · MP4"
    override val color = 0xFFEC4899L

    private val pace = Pace(900)
    /** Categories: every episode, and the trailers among them. */
    private const val ALL = 8
    private const val PREVIEW = 1127
    // the cover comes along as the embedded featured picture (one call for a whole page)
    private const val FIELDS = "_embed=wp:featuredmedia&_fields=id,slug,link,title,content,categories,tags,class_list,views," +
        "_links.wp:featuredmedia,_embedded.wp:featuredmedia"

    // ---------- minors filter ----------

    /** The site's two minors tags, by slug (HTML cards, class_list) and by id (left out of every API list). */
    private val HIDDEN = setOf("lolicon", "shoutacon", "loli", "shota", "shotacon")
    private val hiddenIds = ConcurrentHashMap.newKeySet<Int>().apply { add(1469); add(1501) }
    @Volatile private var checked = false

    /** Adds any other tag named like minors content (once per run, 2 small calls). */
    private suspend fun safetyCheck() {
        if (checked) return
        checked = true
        for (w in listOf("loli", "shota", "shouta")) runCatching {
            api("tags?search=$w&per_page=100&_fields=id").first.arr.forEach { t -> t.int("id").takeIf { it > 0 }?.let { hiddenIds += it } }
        }
    }

    private fun excl() = "&tags_exclude=" + hiddenIds.joinToString(",")

    // ---------- genres ----------

    private class G(val id: Int, val slug: String, val name: String, val count: Int)

    private fun table(s: String) = s.split(';').map { it.split('|') }.map { G(it[0].toInt(), it[1], it[2], it[3].toInt()) }

    // id|slug|name|posts (the complete tag list, 2026-12-19; years, the trailers tag and the minors tags left out)
    private val GENRES = table(
        "1892|3d|3D|2;1000|action|Action|58;1531|adventure|Adventure|29;1038|ahegao|Ahegao|556;1958|ai-generated|AI Generated|1;" +
        "935|anal|Anal|706;1549|beastiality|Beastiality|18;973|blackmail|Blackmail|227;1472|blowjob|Blowjob|293;1624|body-switch|Body Switch|2;" +
        "1628|body-swithing|Body Swithing|10;911|bondage|Bondage|396;1486|brainwashed|Brainwashed|60;912|bukakke|Bukakke|247;" +
        "1520|cat-girl|Cat Girl|46;1689|chinese-hentai|Chinese Hentai|3;942|comedy|Comedy|117;1352|cosplay|Cosplay|62;1476|creampie|Creampie|267;" +
        "1462|dark-skin|Dark Skin|181;1494|deepthroat|DeepThroat|318;989|demons|Demons|244;1485|double-penatration|Double Penatration|120;" +
        "1642|double-penetration|Double Penetration|49;1512|ecchi|Ecchi|101;975|elf|Elf|136;933|facesitting|Facesitting|84;" +
        "1475|facial|Facial|111;998|fantasy|Fantasy|457;1026|female-doctor|Female Doctor|64;971|female-teacher|Female Teacher|236;" +
        "923|femdom|Femdom|366;1522|footjob|Footjob|76;990|futanari|Futanari|227;970|gangbang|Gangbang|538;1629|gay-hentai|Gay Hentai|10;" +
        "1941|goblins|Goblins|1;1535|gore|Gore|15;1532|gyaru|Gyaru|59;918|harem|Harem|975;1533|historical|Historical|24;" +
        "924|horny-slut|Horny Slut|335;981|housewife|Housewife|107;1495|humiliation|Humiliation|43;1682|hypnosis|Hypnosis|21;1925|idols|Idols|4;" +
        "925|incest|Incest|332;976|inflation|Inflation|140;915|internal-cumshot|Internal Cumshot|250;977|lactation|Lactation|140;" +
        "892|large-breasts|Large Breasts|1126;1452|magical-girls|Magical Girls|62;966|maid|Maid|160;1561|martial-arts|Martial Arts|6;" +
        "1314|masturbation|Masturbation|58;919|megane|Megane|165;1544|mild-nudity|Mild Nudity|176;985|milf|MILF|345;" +
        "1458|mind-break|Mind Break|49;1526|molestation|Molestation|24;1911|monsters|Monsters|4;928|ntr|NTR|387;980|nuns|Nuns|36;" +
        "978|nurses|Nurses|95;1029|office-ladies|Office Ladies|124;1780|orgy|Orgy|4;987|pov|POV|41;995|pregnant|Pregnant|72;" +
        "1022|princess|Princess|89;1030|public-sex|Public Sex|493;936|rape|Rape|1030;1665|remastered|Remastered|1;1783|reverse-ntr|Reverse NTR|1;" +
        "1493|rim-job|Rim job|39;929|romance|Romance|315;1477|scat|Scat|18;913|school-girls|School Girls|1552;1516|sci-fi|Sci-Fi|28;" +
        "1906|sex-toy|Sex Toy|3;922|shimapan|Shimapan|108;1885|short-series|Short Series|23;1474|slaves|Slaves|41;1004|sports|Sports|15;" +
        "944|squirting|Squirting|52;1036|stocking|Stocking|115;996|succubus|Succubus|95;1451|super-power|Super Power|79;" +
        "930|supernatural|Supernatural|281;1356|swimsuit|Swimsuit|59;931|tentacles|Tentacles|297;1488|three-some|Three some|101;" +
        "920|tits-fuck|Tits Fuck|627;967|torture|Torture|74;1473|toys|Toys|165;1011|train-molestation|Train Molestation|78;1767|trap|Trap|2;" +
        "1471|tsundere|Tsundere|42;1909|ugly-bastard|Ugly Bastard|4;1482|uncensored-hentai|Uncensored|684;969|urination|Urination|89;" +
        "1542|vampire|Vampire|18;1110|vanilla|Vanilla|173;1703|violence|Violence|11;921|virgins|Virgins|640;1564|widow|Widow|1;" +
        "1483|x-ray|X-Ray|192;1660|yaoi|yaoi|16;943|yuri|Yuri|353",
    )
    private val STUDIOS = table(
        "1778|aibanwork|AibanWork|2;1735|angelfish|Angelfish|1;1584|animan|AniMan|4;1625|antechinus|Antechinus|6;" +
        "1621|bomb-cute-bomb|BOMB! CUTE! BOMB!|7;1590|bootleg|BOOTLEG|20;1576|bunnywalker|Bunnywalker|65;1600|chichinoya|ChiChinoya|2;" +
        "1578|collaboration-works|Collaboration Works|23;1652|comic-media|Comic Media|1;1619|digital-works|Digital Works|3;1595|edge|EDGE|11;" +
        "1599|gold-bear|Gold Bear|6;1648|innocent-grey|Innocent Grey|2;1711|king-bee|King Bee|2;1603|kitty-media|Kitty Media|1;" +
        "1615|lune-pictures|Lune Pictures|11;1597|majin|Majin|31;1583|mary-jane|Mary Jane|66;1684|mitsu|Mitsu|1;1640|mousou-senka|Mousou Senka|8;" +
        "1604|ms-pictures|MS Pictures|14;1609|nur|Nur|20;1601|pashmina|Pashmina|20;1574|pink-pineapple|Pink Pineapple|139;1611|pixy|Pixy|3;" +
        "1688|poly|POLY|1;1577|poro|PoRO|53;1581|queen-bee|Queen Bee|55;1598|selfish|Selfish|5;1623|shouten|Shouten|10;1754|showten|Showten|9;" +
        "1679|studio-9-maiami|Studio 9 Maiami|1;1592|studio-fantasia|Studio Fantasia|1;1596|suzuki-mirano|Suzuki Mirano|36;1585|t-rex|T-Rex|39;" +
        "1593|toho-company|Toho Company|1;1751|torudaya|Torudaya|2;1641|white-bear|White Bear|6;1637|ziz-entertainment|ZIZ Entertainment|5",
    )
    private val bySlug = (GENRES + STUDIOS).associateBy { it.slug }

    override suspend fun genres(): List<Tag> =
        GENRES.map { Tag(it.id.toString(), it.name, "Genre", it.count) } + STUDIOS.map { Tag(it.id.toString(), it.name, "Studio", it.count) }

    // ---------- API ----------

    private suspend fun api(path: String): Pair<JsonElement, Int> = pace.run {
        val r = Http.client.newCall(Http.request("$baseUrl/wp-json/wp/v2/$path", mapOf("Accept" to "application/json"))).execute()
        r.use {
            if (it.code == 400) return@run Http.json.parseToJsonElement("[]") to 0 // past the last page
            if (!it.isSuccessful) throw SourceException("Hentai Play answered ${it.code}")
            Http.json.parseToJsonElement(it.body!!.string()) to (it.header("X-WP-TotalPages")?.toIntOrNull() ?: 1)
        }
    }

    private suspend fun page(url: String): Document = pace.run { Http.getDoc(url) }

    private fun enc(u: String) = u.toHttpUrlOrNull()?.toString() ?: u

    private fun shortViews(n: Int) = when {
        n >= 1_000_000 -> "%.1fM".format(n / 1e6)
        n >= 1_000 -> "%.0fK".format(n / 1e3)
        n > 0 -> n.toString()
        else -> ""
    }

    /** "Kanojo no Tomodachi Episode 11 English" -> "Kanojo no Tomodachi". */
    private fun seriesName(title: String) = title.replace(Regex("\\s+Episode\\s+\\d+.*$", RegexOption.IGNORE_CASE), "").trim()

    private fun langOf(title: String, raw: Boolean, preview: Boolean, subbed: Boolean) = when {
        preview || title.endsWith("Preview", true) -> "PV"
        raw || title.endsWith("Raw", true) -> "RAW"
        subbed || title.endsWith("English", true) || title.endsWith("Subbed", true) -> "EN"
        else -> ""
    }

    /**
     * One card from the post's CSS classes, which both the API (class_list) and the HTML lists carry:
     * "tag-<slug>" = genre / studio (a year shows as "tag-<id>"), "series-<slug>", "category-<slug>".
     */
    private fun ref(postId: String, title: String, url: String, classes: List<String>, cover: String, alts: List<String>, views: String): VideoRef? {
        val slugs = classes.filter { it.startsWith("tag-") }.map { it.removePrefix("tag-") }.filter { it.toIntOrNull() == null }
        if (slugs.any { it in HIDDEN }) return null
        val cats = classes.filter { it.startsWith("category-") }.map { it.removePrefix("category-") }
        val series = classes.firstOrNull { it.startsWith("series-") }?.removePrefix("series-").orEmpty()
        val tags = slugs.filter { it != "hentai-previews" }.map { bySlug[it]?.name ?: it } +
            listOfNotNull("Uncensored".takeIf { "hentai-uncensored" in cats && "uncensored-hentai" !in slugs }) +
            listOfNotNull(series.ifEmpty { null }?.let { "series:$it" })
        val r = VideoRef(
            source = id, id = postId, title = title, url = url, series = seriesName(title), episode = episodeOf(title),
            cover = enc(cover), altCovers = alts.map { enc(it) }, views = views,
            lang = langOf(title, "hentai-raw" in cats, "hentai-preview" in cats, "hentai-english-subbed" in cats), tags = tags,
        )
        return r.takeUnless { VideoSafety.blocked(it) }
    }

    private fun toRef(p: JsonElement): VideoRef? {
        if (p["tags"].arr.any { t -> t.text.toIntOrNull()?.let { it in hiddenIds } == true }) return null
        val title = Jsoup.parse(p["title"].str("rendered")).text()
        val media = p["_embedded"]["wp:featuredmedia"].arr.firstOrNull()
        val sizes = media["media_details"]["sizes"]
        val full = media.str("source_url")
        // 640x360 for the grid; the upload itself and the 320x180 one when that is refused
        val cover = sizes["custom-large"].str("source_url").ifEmpty { full }
        val alts = listOf(full, sizes["custom-medium"].str("source_url")).filter { it.isNotEmpty() && it != cover }
        return ref(p.str("id"), title, p.str("link"), p["class_list"].arr.map { it.text }, cover, alts, shortViews(p.int("views")))
    }

    /** `div.item-post` of the HTML lists (most viewed, a series): the same classes, a 320x180 picture, views as text. */
    private fun card(e: Element): VideoRef? {
        val a = e.selectFirst("a.clip-link[href]") ?: return null
        val postId = e.id().removePrefix("post-").ifEmpty { a.attr("data-id") }.ifEmpty { return null }
        val small = a.selectFirst("img")?.attr("abs:src").orEmpty()
        val big = small.replace("-320x180.", "-640x360.")
        return ref(postId, a.attr("title").ifEmpty { e.selectFirst("h2.entry-title")?.text().orEmpty() }, a.attr("abs:href"),
            e.classNames().toList(), big, listOf(small).filter { it != big }, e.selectFirst("p.stats .views i.count")?.text().orEmpty().uppercase())
    }

    // only the main list: a post page's "related" box uses the same item markup
    private fun cards(doc: Document) = doc.select("#content .loop-content div.item-post").mapNotNull { card(it) }

    private fun hasNext(doc: Document) = doc.selectFirst(".wp-pagenavi a.nextpostslink") != null

    private suspend fun list(query: String, page: Int): VideoPage {
        safetyCheck()
        val (j, pages) = api("posts?per_page=30&page=$page&$FIELDS$query${excl()}")
        return VideoPage(j.arr.mapNotNull { toRef(it) }, page < pages)
    }

    /** Every episode by date, trailers left out. */
    override suspend fun latest(page: Int) = list("&categories=$ALL&categories_exclude=$PREVIEW", page)

    /**
     * Most viewed: only the HTML archive sorts by views (12 a page). The front page ignores the order and is very
     * large, so the "every episode" category's archive is read instead.
     */
    override suspend fun popular(page: Int): VideoPage {
        val doc = page("$baseUrl/hentai/episodes/" + (if (page > 1) "page/$page/" else "") + "?orderby=views")
        return VideoPage(cards(doc), hasNext(doc))
    }

    /** Words, genres / studios (all of them must match) and left-out ones go to the API together. */
    override suspend fun search(q: SearchQuery, page: Int): VideoPage {
        val text = listOf(q.text, q.artist).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val inc = q.include.mapNotNull { it.id.toIntOrNull() }.filter { it !in hiddenIds }
        val exc = q.exclude.mapNotNull { it.id.toIntOrNull() }
        if (text.isEmpty() && inc.isEmpty() && exc.isEmpty()) return latest(page)
        safetyCheck()
        val parts = StringBuilder()
        if (text.isNotEmpty()) parts.append("&search=").append(text.urlEncode())
        if (inc.isNotEmpty()) {
            parts.append("&tags%5Bterms%5D=").append(inc.joinToString(","))
            if (inc.size > 1) parts.append("&tags%5Boperator%5D=AND")
        }
        val (j, pages) = api("posts?per_page=30&page=$page&$FIELDS$parts&tags_exclude=" + (hiddenIds + exc).joinToString(","))
        return VideoPage(j.arr.mapNotNull { toRef(it) }, page < pages)
    }

    // ---------- series ----------

    private val seriesCache = ConcurrentHashMap<String, List<VideoRef>>()

    /** /episode-list/<slug>/: the series' cards, every language (12 a page). */
    private suspend fun seriesEpisodes(slug: String): List<VideoRef> = seriesCache[slug] ?: run {
        val out = mutableListOf<VideoRef>()
        for (p in 1..6) {
            val doc = page("$baseUrl/episode-list/$slug/" + (if (p > 1) "page/$p/" else ""))
            out += cards(doc)
            if (!hasNext(doc)) break
        }
        out.distinctBy { it.id }.sortedWith(seriesOrder).also { if (seriesCache.size > 60) seriesCache.clear(); seriesCache[slug] = it }
    }

    private fun seriesSlug(ref: VideoRef) = ref.tags.firstOrNull { it.startsWith("series:") }?.removePrefix("series:")?.ifEmpty { null }

    private suspend fun post(id: String): JsonElement = api("posts/$id?$FIELDS").first

    override suspend fun series(ref: VideoRef): List<VideoRef> {
        val slug = seriesSlug(ref) ?: toRef(post(ref.id))?.let { seriesSlug(it) } ?: return listOf(ref)
        return runCatching { seriesEpisodes(slug) }.getOrNull()?.ifEmpty { null } ?: listOf(ref)
    }

    // ---------- details + stream ----------

    override suspend fun details(ref: VideoRef): VideoDetails {
        safetyCheck()
        val p = post(ref.id)
        val me = toRef(p) ?: throw SourceException("This video is hidden")
        val html = Jsoup.parse(p["content"].str("rendered"))
        val stream = html.selectFirst("video source[src]")?.attr("src")?.trim()?.ifEmpty { null }?.let { VideoStream(enc(it), "mp4") }
            // "Source 2" is an outside player (empty on most posts)
            ?: html.select("iframe[src]").map { it.attr("src").trim() }.map { if (it.startsWith("//")) "https:$it" else it }
                .filter { it.startsWith("http") && it.trimEnd('/').substringAfterLast('/').length > 4 }
                .firstNotNullOfOrNull { LiveHosts.stream(it, "$baseUrl/") }
            ?: throw SourceException("No video on this post")
        // the box under the player names the series; the text after it is the synopsis
        val meta = html.selectFirst("div.seriesmeta")
        val name = meta?.selectFirst("a[class^=series-]")?.attr("title")?.ifEmpty { null } ?: me.series
        val out = me.copy(series = name, cover = me.cover.ifEmpty { ref.cover })
        val all = seriesSlug(out)?.let { s -> runCatching { seriesEpisodes(s) }.getOrNull() }.orEmpty()
        val eps = all.filter { it.lang == out.lang }.map { if (it.id == out.id) out else it }
            .let { l -> if (l.none { it.id == out.id }) (l + out).sortedWith(seriesOrder) else l }
        val d = VideoDetails(
            ref = out, stream = stream, episodes = eps,
            tags = out.tags.filter { !it.startsWith("series:") },
            description = meta?.select("p")?.joinToString("\n") { it.text() }.orEmpty(),
        )
        VideoSafety.check(d)
        return d
    }
}
