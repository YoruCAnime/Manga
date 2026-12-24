package com.yoruc.mangacracker.sources

import com.yoruc.mangacracker.core.Chapter
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.MangaDetails
import com.yoruc.mangacracker.core.MangaRef
import com.yoruc.mangacracker.core.Page
import com.yoruc.mangacracker.core.PageResult
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.core.Safety
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.SelectDef
import com.yoruc.mangacracker.core.Source
import com.yoruc.mangacracker.core.SourceException
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.core.TagGroup
import com.yoruc.mangacracker.core.str
import com.yoruc.mangacracker.core.urlEncode
import kotlinx.serialization.json.JsonObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.util.concurrent.ConcurrentHashMap

/**
 * HentaiEra through its HTML pages (the same family as IMHentai and HentaiFox). Every title is one gallery. List thumbs
 * carry numeric tag ids (data-tags), so minors galleries are dropped from every list. One tag / artist / group /
 * parody / character alone is read from its own list page; anything more goes through the word search, which knows no
 * exclusions. The site asks visitors to confirm they are adults with a button: the app asks the same once
 * ([ageNotice]) and reads nothing from the site before that.
 */
object HentaiEraSource : Source {
    override val id = "hentaiera"
    override val name = "HentaiEra"
    override val baseUrl = "https://hentaiera.com"
    override val blurb = "hentaiera.com · doujinshi, manga, western, CG sets"
    override val color = 0xFFE11D48
    override val nsfw = true
    override val hasChapters = false
    /** The word search has no "without this tag". */
    override val canExclude = false
    override val ageNotice = "HentaiEra is reserved for adults aged 18 and over, and asks you to confirm your age before you continue."

    /** lolicon 4, shotacon 38, oppai loli 299, low lolicon 138, low shotacon 475, toddlercon 17834, kodomo doushi 17782, kodomo only 17783, loli 1374, shota 2202, randoseru 702, kindergarten uniform 695, age regression 245 (read from the tag pages on 2026-12-24) */
    private val HIDDEN_IDS = setOf("4", "38", "299", "138", "475", "17834", "17782", "17783", "1374", "2202", "702", "695", "245")
    private val HIDDEN_SLUGS = setOf("lolicon", "shotacon", "oppai-loli", "low-lolicon", "low-shotacon", "toddlercon",
        "kodomo-doushi", "kodomo-only", "loli", "shota", "randoseru", "kindergarten-uniform", "age-regression")
    /** Tag ids the switches care about: AI, futanari, dickgirl on male / on dickgirl, furry, human on furry. */
    private val NAMED = mapOf("17758" to "ai generated", "68" to "futanari", "228" to "dickgirl on male",
        "102" to "dickgirl on dickgirl", "291" to "furry", "436" to "human on furry")

    /** Names that have a list page of their own: /<kind>/<slug>/ and /<kind>/<slug>/popular/. */
    private val KINDS = setOf("tag", "artist", "group", "parody", "character", "language", "category")
    private val LIST_KINDS = mapOf("Parodies" to "parody", "Characters" to "character", "Tags" to "tag", "Artists" to "artist",
        "Groups" to "group", "Languages" to "language", "Category" to "category")
    /** The search form's on / off switches: languages and categories (all on = any). */
    private val LANGS = listOf("en" to "English", "jp" to "Japanese", "es" to "Spanish", "fr" to "French", "kr" to "Korean",
        "de" to "German", "ru" to "Russian")
    private val CATS = listOf("mg" to "Manga", "dj" to "Doujinshi", "ws" to "Western", "is" to "Image Set", "ac" to "Artist CG", "gc" to "Game CG")

    /** What kind of name it is, for names seen on a title page. */
    private val kinds = ConcurrentHashMap<String, String>()

    init {
        Http.referers["hentaiera.com"] = "https://hentaiera.com/"
        // pages only: the image hosts (m1 … m11.hentaiera.com) stay unthrottled
        listOf("gallery", "search", "tag", "artist", "group", "parody", "character", "language", "category", "?page")
            .forEach { Http.rateLimits["hentaiera.com/$it"] = 800L }
    }

    override val selects = listOf(
        SelectDef("sort", "Sort", listOf("" to "Latest", "pp" to "Popular", "tr" to "Top rated", "dl" to "Most downloaded")),
        SelectDef("lang", "Language", listOf("" to "Any") + LANGS),
        SelectDef("type", "Type", listOf("" to "Any") + CATS),
    )

    private val NONE = PageResult(emptyList(), false)

    private suspend fun page(path: String): Document? {
        if (id !in Repo.settings.value.ageConfirmed) throw SourceException("Open HentaiEra in Browse and confirm your age first.")
        val (code, html) = Http.getRaw(baseUrl + path)
        if (code == 404) return null
        if (code !in 200..299) throw SourceException("HentaiEra answered $code")
        return Jsoup.parse(html, baseUrl + path)
    }

    // ---------- lists ----------

    private val GALLERY = Regex("""/gallery/(\d+)""")

    private fun item(t: Element): MangaRef? {
        val a = t.selectFirst(".gallery_title a[href*=/gallery/]") ?: return null
        val gid = GALLERY.find(a.attr("href"))?.groupValues?.get(1) ?: return null
        val ids = t.attr("data-tags").split(' ').filter { it.isNotEmpty() }
        if (ids.any { it in HIDDEN_IDS }) return null
        val img = t.selectFirst(".inner_thumb img")
        val cover = img?.attr("abs:data-src")?.ifEmpty { null } ?: img?.attr("abs:src").orEmpty()
        return MangaRef(
            source = id, id = gid, title = Parser.unescapeEntities(a.text(), false),
            cover = if (cover.startsWith("http")) cover else "",
            // lists only carry tag ids; the names let Safety's switches see them
            tags = ids.map { "he:$it" } + ids.mapNotNull { NAMED[it] },
            subtitle = t.selectFirst(".gallery_cat")?.text().orEmpty(),
        )
    }

    private suspend fun list(path: String): PageResult {
        val doc = page(path) ?: return NONE
        // the lists' own boxes only (a title page's "More like this" is not one)
        val items = doc.select("div.thumbs_container div.thumb, div.overview_pag div.thumb").mapNotNull { item(it) }.distinctBy { it.id }
        // the last pagination item is "Next ›", greyed out (class disabled) on the last page
        val last = doc.select("ul.pagination li").lastOrNull()
        return PageResult(items, last != null && last.text().contains("Next", true) && !last.hasClass("disabled"))
    }

    /** lt / pp / dl / tr = sort (one of them 1), mg dj ws is ac gc = categories, en jp es fr kr de ru = languages. */
    private fun flags(sort: String, lang: String, type: String): String =
        (listOf("lt", "pp", "dl", "tr").map { it to (it == sort.ifEmpty { "lt" }) } +
            CATS.map { it.first to (type.isEmpty() || it.first == type) } +
            LANGS.map { it.first to (lang.isEmpty() || it.first == lang) })
            .joinToString("&") { (k, on) -> "$k=${if (on) 1 else 0}" }

    private fun tail(page: Int, first: Char = '&') = if (page > 1) "${first}page=$page" else ""

    private fun wordPath(key: String, sort: String, lang: String, type: String, page: Int) =
        "/search/?key=" + key.urlEncode() + "&" + flags(sort, lang, type) + tail(page)

    private fun slug(s: String) = s.substringAfter(':').trim().lowercase().replace(Regex("""[^a-z0-9]+"""), "-").trim('-')

    private fun unsafe(name: String) = Safety.isMinorTag(name) || slug(name) in HIDDEN_SLUGS

    override suspend fun latest(page: Int) = list("/" + tail(page, '?'))

    // all-time popular: the word search with no word
    override suspend fun popular(page: Int) = list(wordPath("", "pp", "", "", page))

    override suspend fun search(query: SearchQuery, page: Int): PageResult {
        val text = query.text.trim()
        val all = query.include.map { it.id.ifEmpty { it.label } } + (if (query.artist.isNotBlank()) listOf("artist:" + query.artist.trim()) else emptyList())
        if (all.any { unsafe(it) } || unsafe(text) || text.split(' ', ',').any { unsafe(it) }) return NONE
        // a language or category tapped on a title page is one of the form's switches
        fun pick(kind: String, from: List<Pair<String, String>>) = all.firstNotNullOfOrNull { t ->
            if (t.startsWith("$kind:")) from.firstOrNull { it.second.equals(t.substringAfter(':'), true) }?.first else null
        }
        val lang = pick("language", LANGS) ?: query.selects["lang"].orEmpty()
        val type = pick("category", CATS) ?: query.selects["type"].orEmpty()
        val sort = query.selects["sort"].orEmpty()
        val include = all.filterNot { it.startsWith("language:") || it.startsWith("category:") }
        // one name alone, nothing else asked: its own list page (exact, where the word search matches loosely)
        if (text.isEmpty() && include.size == 1 && lang.isEmpty() && type.isEmpty() && sort in setOf("", "pp")) {
            val t = include[0]
            val kind = t.substringBefore(':', "").takeIf { it in KINDS } ?: "tag"
            val r = list("/$kind/${slug(t)}/" + (if (sort == "pp") "popular/" else "") + tail(page, '?'))
            if (r.items.isNotEmpty() || page > 1) return r
        }
        // the word search: "use a comma after each tag"
        val key = (listOf(text) + include.map { it.substringAfter(':').replace('-', ' ') }).filter { it.isNotEmpty() }.joinToString(",")
        return list(wordPath(key, sort, lang, type, page))
    }

    override fun tagQuery(name: String): SearchQuery {
        val ns = name.substringBefore(':', "").takeIf { it in KINDS }
        val plain = if (ns != null) name.substringAfter(':') else name
        val kind = ns ?: kinds[plain.lowercase()]
        return SearchQuery(include = listOf(Tag(if (kind != null && kind != "tag") "$kind:$plain" else plain, plain)))
    }

    override fun artistQuery(name: String) = SearchQuery(include = listOf(Tag("artist:$name", name)))
    override val authorsAreGroups get() = true
    override fun groupQuery(name: String) = SearchQuery(include = listOf(Tag("group:$name", name)))

    // ---------- tags ----------

    /** The site's 198 most-used tags (>= 8 200 galleries) with counts, from /tags/popular/ on 2026-12-24 (minors tags left out). */
    override suspend fun tags(): List<Tag> = TAGS

    private val TAGS: List<Tag> by lazy {
        TAG_TABLE.trim().lines().mapNotNull { line ->
            val p = line.trim().split('|', limit = 3)
            if (p.size < 3 || p[0] in HIDDEN_SLUGS) null else Tag(p[2], p[2], "Tag", p[1].toIntOrNull() ?: 0)
        }.let { Safety.cleanTags(it) }
    }

    override suspend fun suggestTags(query: String): List<Tag> {
        val q = query.trim()
        if (q.length < 2 || unsafe(q)) return emptyList()
        val local = TAGS.filter { it.label.contains(q, true) }
            .sortedWith(compareBy<Tag> { !it.label.startsWith(q, true) }.thenByDescending { it.count }).take(40)
        // the long lists (artists, groups, parodies, characters) are not offered by the site: the typed name as it is
        val typed = listOf("artist", "group", "parody", "character").map { Tag("$it:$q", "$it: $q", "typed") }
        return Safety.cleanTags(local + typed).filterNot { unsafe(it.id) }.distinctBy { it.id }
    }

    // ---------- gallery ----------

    private class Gallery(val doc: Document, val names: Map<String, List<String>>, val slugs: Set<String>)
    private val cache = ConcurrentHashMap<String, Gallery>()

    private suspend fun gallery(gid: String): Gallery {
        cache[gid]?.let { return it }
        val doc = page("/gallery/$gid/") ?: throw SourceException("Gallery not found")
        if (doc.selectFirst("div.right_details") == null || doc.selectFirst("input#load_id") == null) throw SourceException("Gallery not found")
        val names = LinkedHashMap<String, List<String>>()
        val slugs = HashSet<String>()
        doc.select("div.right_details ul.galleries_info li").forEach { li ->
            val kind = LIST_KINDS[li.selectFirst("span.tags_text")?.text()?.trim()?.removeSuffix(":")] ?: return@forEach
            names[kind] = li.select("a.tag").mapNotNull { a ->
                val n = (a.selectFirst(".item_name")?.text() ?: a.ownText()).trim().ifEmpty { return@mapNotNull null }
                if (kind == "tag") slugs += a.attr("href").trimEnd('/').substringAfterLast('/')
                kinds[n.lowercase()] = kind
                n
            }
        }
        return Gallery(doc, names, slugs).also { if (cache.size > 200) cache.clear(); cache[gid] = it }
    }

    private fun hidden(g: Gallery) = g.slugs.any { it in HIDDEN_SLUGS }

    /** "319 Pages" on the pages button, or the reader's own count. */
    private fun count(g: Gallery) = g.doc.selectFirst("input#load_pages")?.attr("value")?.toIntOrNull()
        ?: g.doc.selectFirst("#pages_btn")?.text()?.trim()?.substringBefore(' ')?.toIntOrNull() ?: 0

    override suspend fun details(ref: MangaRef): MangaDetails {
        val g = gallery(ref.id)
        if (hidden(g)) throw SourceException("This title is hidden")
        fun of(k: String) = g.names[k].orEmpty()
        val title = g.doc.selectFirst("div.gallery_first h1, h1")?.text().orEmpty().ifEmpty { ref.title }
        val pages = count(g)
        val cover = g.doc.selectFirst("div.left_cover img")
        val d = MangaDetails(
            ref = MangaRef(id, ref.id, title,
                cover = cover?.attr("abs:data-src")?.ifEmpty { null } ?: cover?.attr("abs:src")?.takeIf { it.startsWith("http") } ?: ref.cover,
                tags = g.names.flatMap { (k, v) -> v.map { "$k:$it" } },
                subtitle = if (pages > 0) "$pages pages" else ref.subtitle),
            // the line under the title is the original (Japanese) one
            altTitles = listOfNotNull(g.doc.selectFirst("div.right_details p.subtitle")?.text()?.trim()?.ifEmpty { null }).filter { it != title },
            authors = of("group"),
            artists = of("artist"),
            genres = of("tag"),
            tagGroups = listOf("parody" to "Parody", "character" to "Character", "language" to "Language", "category" to "Category")
                .mapNotNull { (k, label) -> of(k).takeIf { it.isNotEmpty() }?.let { TagGroup(label, it) } },
            status = "Complete",
            type = of("category").firstOrNull()?.replaceFirstChar { it.uppercase() }.orEmpty(),
            pageCount = pages,
            url = webUrl(ref),
        )
        if (Safety.blocked(d)) throw SourceException("This title is hidden")
        return d
    }

    override suspend fun chapters(ref: MangaRef): List<Chapter> {
        val g = gallery(ref.id)
        return listOf(Chapter("g", "Gallery · ${count(g)} pages", 1f, 0L, g.names["group"]?.firstOrNull().orEmpty(), count(g)))
    }

    private val G_TH = Regex("""g_th\s*=\s*\$\.parseJSON\('(.*?)'\)""", RegexOption.DOT_MATCHES_ALL)
    private val EXT = mapOf("j" to "jpg", "p" to "png", "b" to "bmp", "g" to "gif", "w" to "webp")

    /** Built like the site's reader: https://m<load_server>.hentaiera.com/<load_dir>/<load_id>/<n>.<ext>, ext and size from g_th. */
    override suspend fun pages(ref: MangaRef, chapter: Chapter): List<Page> {
        val g = gallery(ref.id)
        if (hidden(g) || g.names.values.flatten().any { Safety.blocked(listOf(it), id) }) throw SourceException("This title is hidden")
        fun v(name: String) = g.doc.selectFirst("input#$name")?.attr("value").orEmpty()
        if (v("load_server").isEmpty() || v("load_dir").isEmpty() || v("load_id").isEmpty()) throw SourceException("No pages found")
        val host = "https://m${v("load_server")}.hentaiera.com/${v("load_dir")}/${v("load_id")}"
        val th = g.doc.select("script").firstNotNullOfOrNull { s -> G_TH.find(s.data())?.groupValues?.get(1) }
            ?.let { runCatching { Http.json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        if (th == null || th.isEmpty()) {
            // GUESS fallback: page count + jpg
            val n = v("load_pages").toIntOrNull() ?: 0
            if (n == 0) throw SourceException("No pages found")
            return (1..n).map { Page(it - 1, "$host/$it.jpg") }
        }
        return th.keys.mapNotNull { it.toIntOrNull() }.sorted().mapIndexed { i, n ->
            val parts = th.str(n.toString()).split(',')
            val ext = EXT[parts.getOrNull(0)] ?: "jpg"
            Page(i, "$host/$n.$ext", parts.getOrNull(1)?.toIntOrNull() ?: 0, parts.getOrNull(2)?.toIntOrNull() ?: 0)
        }
    }

    override suspend fun related(ref: MangaRef, details: MangaDetails): List<MangaRef> =
        gallery(ref.id).doc.select("div.related_section div.thumb").mapNotNull { item(it) }.filter { it.id != ref.id }

    override fun webUrl(ref: MangaRef) = "$baseUrl/gallery/${ref.id}/"

    // slug|count|name, generated by the probe's he_tags.py
    private const val TAG_TABLE = """
big-breasts|467257|big breasts
sole-female|392097|sole female
sole-male|297639|sole male
nakadashi|232326|nakadashi
anal|227883|anal
blowjob|209661|blowjob
group|205295|group
stockings|190919|stockings
mosaic-censorship|160402|mosaic censorship
full-color|151366|full color
schoolgirl-uniform|134968|schoolgirl uniform
bondage|122745|bondage
dark-skin|122095|dark skin
glasses|118882|glasses
ahegao|114727|ahegao
yaoi|113508|yaoi
rape|111187|rape
variant-set|106564|variant set
big-penis|101203|big penis
paizuri|97670|paizuri
furry|97253|furry
x-ray|92458|x-ray
big-ass|90891|big ass
milf|89211|milf
incest|87979|incest
males-only|83818|males only
futanari|82987|futanari
comic|81944|comic
sex-toys|81785|sex toys
multi-work-series|78224|multi-work series
muscle|71854|muscle
double-penetration|69277|double penetration
swimsuit|67876|swimsuit
collar|67403|collar
yuri|65819|yuri
netorare|65208|netorare
impregnation|64727|impregnation
kemonomimi|63463|kemonomimi
twintails|62990|twintails
defloration|61908|defloration
huge-breasts|60765|huge breasts
ponytail|58818|ponytail
hairy|58699|hairy
tentacles|58122|tentacles
femdom|57859|femdom
pregnant|57221|pregnant
uncensored|55707|uncensored
ffm-threesome|54270|ffm threesome
bikini|52861|bikini
anal-intercourse|52463|anal intercourse
lactation|52103|lactation
masturbation|47092|masturbation
pantyhose|46965|pantyhose
western-imageset|46739|western imageset
dilf|43711|dilf
sweating|43486|sweating
bbm|43259|bbm
handjob|43177|handjob
kissing|42984|kissing
cheating|41126|cheating
gloves|40754|gloves
mind-control|39481|mind control
unusual-pupils|37456|unusual pupils
western-cg|36922|western cg
sister|36753|sister
urination|36067|urination
mind-break|36048|mind break
crossdressing|35792|crossdressing
mmf-threesome|35778|mmf threesome
tomgirl|35741|tomgirl
horns|35476|horns
tankoubon|34598|tankoubon
exhibitionism|34271|exhibitionism
very-long-hair|33217|very long hair
bukkake|31853|bukkake
piercing|31749|piercing
mother|31486|mother
big-areolae|31414|big areolae
catgirl|31370|catgirl
full-censorship|30899|full censorship
no-penetration|30524|no penetration
lingerie|30324|lingerie
maid|30117|maid
footjob|29955|footjob
bunny-girl|29503|bunny girl
stomach-deformation|29482|stomach deformation
gag|29210|gag
tail|29051|tail
females-only|29031|females only
elf|28582|elf
bbw|28133|bbw
cunnilingus|28065|cunnilingus
fingering|27766|fingering
demon-girl|27003|demon girl
shemale|26538|shemale
beauty-mark|26393|beauty mark
inflation|26125|inflation
small-breasts|25798|small breasts
harem|25778|harem
schoolboy-uniform|25636|schoolboy uniform
condom|25329|condom
bestiality|24347|bestiality
scat|23890|scat
teacher|23677|teacher
monster|23415|monster
blindfold|23177|blindfold
first-person-perspective|22247|first person perspective
monster-girl|22115|monster girl
garter-belt|21729|garter belt
rough-translation|20833|rough translation
rimjob|20830|rimjob
tanlines|20637|tanlines
vtuber|20371|vtuber
filming|19794|filming
story-arc|19454|story arc
sole-dickgirl|19386|sole dickgirl
prostitution|19090|prostitution
bald|18977|bald
deepthroat|18899|deepthroat
huge-penis|18731|huge penis
gyaru|17975|gyaru
big-balls|17893|big balls
transformation|17734|transformation
squirting|17708|squirting
drugs|17557|drugs
breast-expansion|17373|breast expansion
halo|17166|halo
anthology|16928|anthology
big-nipples|16761|big nipples
gender-bender|16224|gender bender
bodysuit|15926|bodysuit
eye-covering-bang|15692|eye-covering bang
wings|15364|wings
fox-girl|14886|fox girl
leotard|14766|leotard
kimono|14379|kimono
sleeping|14116|sleeping
animated|13973|animated
snuff|13915|snuff
guro|13884|guro
blackmail|13681|blackmail
thigh-high-boots|13538|thigh high boots
corruption|13489|corruption
latex|13471|latex
bloomers|13442|bloomers
vore|13394|vore
tall-girl|13191|tall girl
gender-change|12829|gender change
breast-feeding|12621|breast feeding
virginity|12612|virginity
nudity-only|12294|nudity only
nipple-stimulation|12234|nipple stimulation
humiliation|12134|humiliation
blowjob-face|11978|blowjob face
inverted-nipples|11900|inverted nipples
slave|11851|slave
strap-on|11617|strap-on
spanking|11582|spanking
crotch-tattoo|11406|crotch tattoo
hairy-armpits|11394|hairy armpits
tomboy|11379|tomboy
cumflation|11250|cumflation
shibari|11178|shibari
bdsm|10956|bdsm
smell|10934|smell
human-on-furry|10812|human on furry
school-swimsuit|10796|school swimsuit
body-writing|10632|body writing
daughter|10618|daughter
urethra-insertion|10559|urethra insertion
enema|10390|enema
bisexual|10389|bisexual
hair-buns|10147|hair buns
dickgirl-on-male|10043|dickgirl on male
dickgirl-on-dickgirl|9944|dickgirl on dickgirl
catboy|9903|catboy
gaping|9774|gaping
ryona|9752|ryona
business-suit|9599|business suit
ai-generated|9330|ai generated
birth|9291|birth
nurse|9266|nurse
torture|9257|torture
inseki|9205|inseki
dick-growth|9118|dick growth
cowgirl|9077|cowgirl
old-man|9023|old man
masked-face|8945|masked face
nun|8848|nun
magical-girl|8815|magical girl
nipple-fuck|8505|nipple fuck
gokkun|8503|gokkun
sample|8463|sample
apron|8461|apron
dickgirl-on-female|8404|dickgirl on female
cervix-penetration|8378|cervix penetration
leash|8335|leash
already-uploaded|8275|already uploaded
"""
}
