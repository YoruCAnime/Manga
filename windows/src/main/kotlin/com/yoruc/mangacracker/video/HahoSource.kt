package com.yoruc.mangacracker.video

import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.SourceException
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.core.WebCookieJar
import com.yoruc.mangacracker.core.urlEncode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * haho.moe (Hentai AHO): server-rendered HTML. Lists of series (/anime, 24 a page, with the site's own search
 * words: `genre:"x"`, `-genre:"x"`) and of episodes (/episode, 36 a page). An episode page frames /embed?v=<id>,
 * whose <video> names the files: the first is a plain signed MP4 (1080p on new releases), played as it is.
 * The lists carry pictures only in the site's "thumbnail view", which is the cookie loop-view=thumb.
 * Spec: _dev_tools/specs/haho.md.
 */
object HahoSource : VideoSource {
    override val id = "haho"
    override val name = "Hentai AHO"
    override val baseUrl = "https://haho.moe"
    override val blurb = "haho.moe · up to 1080p MP4 · English subs"
    override val color = 0xFFF43F5EL

    // the site answers slowly (2-10 s a page) and allows 60 requests a minute
    private val pace = Pace(1100)

    // ---------- minors filter ----------

    /** The site's genres for minors content, by name (search words, a series' genre tree) and by id (their pages). */
    private val HIDDEN = setOf("loli", "shota", "child abuse", "middle school")
    private val HIDDEN_IDS = setOf("dmexecfk", "jzzrecnc", "8jiwh3ev", "xzkksuff")
    /** Left out of every series list by the site itself. */
    private const val EXCLUDE = "-genre:loli -genre:shota -genre:\"child abuse\" -genre:\"middle school\""
    /** Every series of those genres (2026-12-19): the episode lists carry no genres, so they are checked by series. */
    private val SEED = (
        "g82vja3p fesqznfz ck3rujsp iavunzbd ouyclsvt tzvu9sy5 3fq41s17 twdy9d2a ovitlsjs wh90cxkz ihmxtxjw bgmz5xze hcha8fpn bw1vxqnk llicd9h5 " +
        "him7wyhs ozmmf7jf xy5jng6v doqygl6a mpx7cmxp ty3hz70n f3xpvbx5 3qug7ycy 67rgphnq vm7xdv3x nlwegn7c erj4olde czhgunjl mgyetgio r00ulbbd " +
        "womflgrj m3dehwra 4elkztyh vcrnokof tpt1pgzu cxpbl4ss dl8stafn dr4yj8qn xuawxsy0 gq7jy186 1njarm6o pixtzznq kfdsbn7w s9thqrt5 q8seut6a " +
        "co2crsej keyxwo53 jagikvx7 3t2aejus fyaxbjxp toc9q0bx wpbrtreo 7nl3gbbl i0njtuwo khvloe30 kzksu0ug ewsueva4 hdh8okis e6kfwdlk izx2bd45 " +
        "mlfhutm2 tlwwmwuv iib0mgrz 5aetuvyt 6bksbffy xuvcstek yazni0mi gtrai70k 8q3tmr29 qxv5dkqw e0ocaybx y0hqhtuq cu6am0b1 nkwltnga aquq0gco " +
        "9wybirgr sfvog13h jpgs97w6 rudbw446 2v0w4ygd dkyzf2l7 hxexrsl3 dmxeesyu 1jb6jaym 8fhbgoov veozrwli dze8tdmu 66qqli2w qzyl8zzq zco92ca9 " +
        "nhpjcsa7 8h9taeeo 2hbt2kq5 vlgcgctf jclsfjkx uikb0vxx jp4pwbnz 3uo5bdgf 7ct7twnq xap4stoe vpexjel9 wnigi22r sugenxm3 9fbhfepa wlw4rx2y " +
        "z33dtrua wgoyeip2 xyrzwr8q xpafxcoe yutcbp1j ct4s2ata m9ftko8v keg3qluf tjyztlql cnpn7erl wsuzypym kdi1mmio 40intpzd 3ab0smzg exrg9s3e " +
        "op6jejrv ons4ncdt roxm2i6e 3peuj8ct rvtp7j2u juzzzcwo mc6iw2qt llhame0y a49qpfck 7hph7tg0 zhnzapcf g26hbc7t z5etajge 0hkm20sq ethtren9 " +
        "ivbuubh0 dw0dqnty bmnnjicl avbvyp7w 6gbcldit mvmnhp0p skkzcbma peiv4fca z3ychmz3 jwabfpbc zmz6h7bz q3g7uui0 aawc4qad oli9bu4i fq4ygto6 " +
        "xuqev8or d61amigq mvst2uef isrdw4fz 3zimdykb nnn3pfxh 7jqqlfpk q9bqumvl bkbd0fug 1q9pnord 8n6g8poc 31xkigzw e2ngrghu n4unzs63 p2cewaju " +
        "gnkmccnd"
        ).split(' ')
    private val blocked = ConcurrentHashMap.newKeySet<String>().apply { addAll(SEED) }
    private val checkLock = Mutex()
    @Volatile private var checked = false

    /** Once per run: the newest series of the two big genres, for ones added after the list above was made. */
    private suspend fun safetyCheck() {
        if (checked) return
        checkLock.withLock {
            if (checked) return
            runCatching {
                for (g in listOf("dmexecfk", "jzzrecnc")) {
                    page("$baseUrl/genre/$g?s=add-d").select("ul.anime-loop li a[href*='/anime/']").forEach { blocked += slugOf(it.attr("href")) }
                }
                checked = true
            }
        }
    }

    // ---------- genres ----------

    // name|series (the genres with 30 series or more of the site's 673, 2026-12-19; the name is the search word)
    private val GENRES = (
        "action|106;ahegao|157;anal|587;BDSM|399;bestiality|31;blackmail|87;bondage|393;brainwashing|31;brother-sister incest|109;bukkake|77;" +
        "cervix penetration|32;chikan|35;comedy|167;cosplaying|39;creampie|597;cum play|137;cunnilingus|507;dark-skinned girl|72;deflowering|494;" +
        "demon|110;dildos - vibrators|377;doggy style|461;dominatrix|42;double fellatio|105;double penetration|318;double-sided dildo|40;" +
        "enema|96;enjoyable rape|209;erotic game|640;erotic torture|147;exhibitionism|64;facesitting|51;fantasy|148;fellatio|775;" +
        "female rapes female|58;female student|472;female teacher|160;femdom|71;FFM threesome|120;foot fetish|92;footjob|81;foursome|82;" +
        "French kiss|58;futa x female|63;futanari|85;game|551;gang bang|312;gang rape|130;gigantic breasts|96;girl rapes girl|37;gokkun|97;" +
        "golden shower|34;gore|51;half-length episodes|152;handjob|198;harem|128;hidden vibrator|63;high school|67;horror|50;housewives|126;" +
        "impregnation|84;incest|251;infidelity|41;internal shots|330;lactation|130;large breasts|543;lingerie|40;long episodes|30;" +
        "love polygon|39;magic|76;maid|99;male rape victim|70;mammary intercourse|433;manga|352;master-servant relationship|43;masturbation|479;" +
        "MMF threesome|45;murder|43;netorare|146;netori|39;novel|31;nurse|81;office lady|63;orgy|84;outdoor sex|239;oyakodon|30;pantyjob|40;" +
        "plot with porn|84;point of view|35;pregnant sex|41;prostitution|84;psychological sexual abuse|87;public sex|275;pussy sandwich|67;" +
        "rape|596;revenge|35;rimming|136;romance|161;safer sex|73;scat|54;school life|183;science fiction|57;scissoring|48;sex tape|111;" +
        "sex toys|127;sex while on the phone|36;shibari|84;sixty-nine|212;slapstick|44;slavery|34;small breasts|161;spanking|32;squirting|103;" +
        "stomach bulge|46;stomach stretch|63;strapon|99;submission|68;super power|36;swordplay|36;teacher x student|67;tentacle|157;" +
        "threesome|327;threesome with sisters|60;throat fucking|194;tragedy|46;triple penetration|68;uniform fetish|33;urination|374;" +
        "Vanilla Series|79;violence|205;visual novel|243;voyeurism|134;waitress|39;water sex|68;whip|71;whipping|37;window fuck|75;yuri|411"
        ).split(';').map { it.substringBefore('|') to (it.substringAfter('|').toIntOrNull() ?: 0) }

    override suspend fun genres(): List<Tag> = GENRES.map { (n, c) -> Tag(n, n.replaceFirstChar { it.uppercase() }, "Genre", c) }

    // ---------- pages + cards ----------

    private suspend fun page(url: String, headers: Map<String, String> = emptyMap()): Document {
        // the list pages show pictures only in "thumbnail view", which the site keeps in this cookie
        if (WebCookieJar.get(baseUrl, "loop-view") != "thumb") WebCookieJar.set(baseUrl, "loop-view", "thumb", "haho.moe")
        return pace.run { Http.getDoc(url, headers) }
    }

    /** "https://haho.moe/anime/1kixcpgb/2?v=x" -> "1kixcpgb". */
    private fun slugOf(href: String) = href.substringAfter("/anime/", "").substringBefore('?').substringBefore('/')
    private fun epOf(href: String) = href.substringAfter("/anime/", "").substringBefore('?').substringAfter('/', "").trim('/')

    private fun hasNext(doc: Document) = doc.selectFirst("ul.pagination a[rel=next]") != null

    private fun views(a: Element) = a.selectFirst(".views, .view")?.text()?.trim().orEmpty().uppercase()

    /** A series card (`ul.anime-loop li a`): opens the series' episode list. */
    private fun seriesCard(a: Element): VideoRef? {
        val slug = slugOf(a.attr("href")).ifEmpty { return null }
        if (slug in blocked) return null
        val title = a.attr("title").ifEmpty { a.selectFirst(".thumb-title, .label .text-primary")?.text().orEmpty() }.ifEmpty { return null }
        val r = VideoRef(
            source = id, id = slug, title = title, url = "$baseUrl/anime/$slug", series = title,
            cover = a.selectFirst("img.image")?.attr("abs:src").orEmpty(), views = views(a), show = true,
        )
        return r.takeUnless { VideoSafety.blocked(it) }
    }

    /**
     * An episode card (`ul.episode-loop li a`), of the episode index ("<series>" + "Ep. 2 - <name>") and of a series
     * page ("Episode 2" + "<name>"); the picture's alt is "<series> - Ep.2 - <name>" on both.
     */
    private fun episodeCard(a: Element, seriesName: String = "", tags: List<String> = emptyList()): VideoRef? {
        val href = a.attr("abs:href")
        val slug = slugOf(href).ifEmpty { return null }
        val part = epOf(href).ifEmpty { return null }
        if (slug in blocked) return null
        val img = a.selectFirst("img.image")
        val alt = img?.attr("alt").orEmpty()
        val series = seriesName.ifEmpty { a.selectFirst(".overlay .title")?.text().orEmpty() }.ifEmpty { alt.substringBefore(" - Ep.") }
        val ep = part.takeIf { it.toFloatOrNull() != null }
            ?: Regex("(?:Ep\\.?|Episode)\\s*(\\d+(?:\\.\\d+)?)").find(alt + " " + a.select(".episode-slug, .episode-title, .episode-number").text())?.groupValues?.get(1)
            ?: part
        val r = VideoRef(
            source = id, id = "$slug/$part", title = "$series Episode $ep", url = "$baseUrl/anime/$slug/$part", series = series, episode = ep,
            cover = img?.attr("abs:src").orEmpty(), views = views(a), tags = tags,
        )
        return r.takeUnless { VideoSafety.blocked(it) }
    }

    private suspend fun seriesList(q: String, page: Int): VideoPage {
        safetyCheck()
        val doc = page("$baseUrl/anime?q=${q.urlEncode()}&s=vtt-d" + (if (page > 1) "&page=$page" else ""))
        return VideoPage(doc.select("ul.anime-loop li a[href*='/anime/']").mapNotNull { seriesCard(it) }, hasNext(doc))
    }

    /** New episodes (the episode index takes no search words: the minors filter here is the series list). */
    override suspend fun latest(page: Int): VideoPage {
        safetyCheck()
        val doc = page("$baseUrl/episode?s=rel-d" + (if (page > 1) "&page=$page" else ""))
        return VideoPage(doc.select("ul.episode-loop li a[href*='/anime/']").mapNotNull { episodeCard(it) }, hasNext(doc))
    }

    /** Series by all-time views. */
    override suspend fun popular(page: Int) = seriesList(EXCLUDE, page)

    private fun word(prefix: String, name: String) = if (' ' in name) "$prefix\"$name\"" else "$prefix$name"

    /** Words, genres (all of them must match) and left-out genres go to the site in its own search language. */
    override suspend fun search(q: SearchQuery, page: Int): VideoPage {
        val text = listOf(q.text, q.artist).firstOrNull { it.isNotBlank() }?.trim().orEmpty().replace("\"", " ")
        val inc = q.include.map { it.id }.filter { it !in HIDDEN }
        val exc = q.exclude.map { it.id }.filter { it !in HIDDEN }
        val words = listOf(text) + inc.map { word("genre:", it) } + exc.map { word("-genre:", it) } + EXCLUDE
        return seriesList(words.filter { it.isNotEmpty() }.joinToString(" "), page)
    }

    // ---------- series ----------

    private class SeriesInfo(val slug: String, val name: String, val cover: String, val genres: List<String>, val description: String, val episodes: List<VideoRef>)

    private val seriesCache = ConcurrentHashMap<String, SeriesInfo>()

    /** A series page: name, cover, its genre tree and every episode in order. */
    private suspend fun seriesInfo(slug: String): SeriesInfo = seriesCache[slug] ?: run {
        if (slug in blocked) throw SourceException("This video is hidden")
        var doc = page("$baseUrl/anime/$slug")
        val name = doc.selectFirst("article.anime-entry h1, .entry-header h1")?.text().orEmpty().ifEmpty { slug }
        val links = doc.select("#entry-genretree a[href*='/genre/']")
        val genres = links.map { it.text().trim() }.filter { it.isNotEmpty() }.distinct()
        if (genres.any { it.lowercase() in HIDDEN } || links.any { it.attr("href").trimEnd('/').substringAfterLast('/') in HIDDEN_IDS }) {
            blocked += slug
            throw SourceException("This video is hidden")
        }
        val eps = mutableListOf<VideoRef>()
        // one page on every series tried; a "next" link that brings no new episode (the comments' pager) ends it too
        for (p in 2..6) {
            val before = eps.map { it.id }.toSet()
            eps += doc.select("ul.episode-loop li a[href*='/anime/$slug/']").mapNotNull { episodeCard(it, name, genres) }
            if (!hasNext(doc) || eps.all { it.id in before }) break
            doc = page("$baseUrl/anime/$slug?page=$p")
        }
        val info = SeriesInfo(
            slug, name, doc.selectFirst("img.cover-image")?.attr("abs:src").orEmpty(), genres,
            doc.selectFirst("meta[property=og:description]")?.attr("content").orEmpty(),
            eps.distinctBy { it.id }.sortedBy { episodeNumber(it.episode) },
        )
        if (seriesCache.size > 80) seriesCache.clear()
        info.also { seriesCache[slug] = it }
    }

    override suspend fun series(ref: VideoRef): List<VideoRef> {
        safetyCheck()
        val slug = ref.id.substringBefore('/')
        if (slug in blocked) return emptyList()
        return seriesInfo(slug).episodes
    }

    // ---------- details + stream ----------

    override suspend fun details(ref: VideoRef): VideoDetails {
        safetyCheck()
        val slug = ref.id.substringBefore('/')
        if (slug in blocked) throw SourceException("This video is hidden")
        // the genres are on the series page only: it is the full minors check, and the episode list
        val info = seriesInfo(slug)
        val part = ref.id.substringAfter('/', "")
        // a series card plays its first episode
        val listed = info.episodes.firstOrNull { it.id == ref.id } ?: if (part.isEmpty()) info.episodes.firstOrNull() ?: throw SourceException("No episodes yet") else null
        val epUrl = listed?.url ?: "$baseUrl/anime/$slug/$part"
        val doc = page(epUrl)

        // the "Videos" menu lists each release (subtitle language, censorship, source); the English one is wanted
        val mirrors = doc.select("ul.dropdown-menu a.dropdown-item[href*='v=']")
        val english = mirrors.firstOrNull { it.selectFirst("span[title='Subtitle: English']") != null }
        val shown = mirrors.firstOrNull { it.parent()?.hasClass("active") == true }
        val pick = english ?: shown ?: mirrors.firstOrNull()
        val embed = pick?.attr("href")?.substringAfter("v=", "")?.substringBefore('&')?.ifEmpty { null }?.let { "$baseUrl/embed?v=$it" }
            ?: doc.selectFirst(".mirror-video iframe[src]")?.attr("abs:src")?.ifEmpty { null }
            ?: throw SourceException("No video on this page")
        val subs = pick?.selectFirst("span[title^='Subtitle:']")?.attr("title").orEmpty()
        val lang = when {
            pick == null || "English" in subs -> "EN"
            "N/A" in subs -> "RAW"
            else -> ""
        }

        val me = (listed ?: ref).copy(
            series = info.name, url = epUrl, lang = lang, tags = info.genres,
            cover = listed?.cover?.ifEmpty { null } ?: ref.cover.ifEmpty { info.cover },
        ).let { if (it.title.isEmpty() || it.show) it.copy(title = doc.selectFirst(".entry-header h1")?.text().orEmpty().ifEmpty { info.name }, show = false) else it }
        val eps = info.episodes.map { if (it.id == me.id) me else it }.let { l -> if (l.none { it.id == me.id }) (l + me).sortedBy { episodeNumber(it.episode) } else l }
        val d = VideoDetails(ref = me, stream = stream(embed, epUrl), episodes = eps, tags = info.genres, description = info.description)
        VideoSafety.check(d)
        return d
    }

    /**
     * The embed page's `<video id="player">`: one <source> per size, best first. The first is the file itself on
     * s1.filegasm.com with a download_token (answers Range requests, with or without a Referer); the smaller sizes
     * point at filegasm.com/watch/<id>, which answered an error page to a plain request, so they are the last resort.
     */
    private suspend fun stream(embed: String, referer: String): VideoStream {
        val doc = page(embed, mapOf("Referer" to referer))
        val files = doc.select("video source[src]").map { it.attr("abs:src") }.filter { it.startsWith("http") }
        val file = files.firstOrNull { "download_token=" in it } ?: files.firstOrNull { "/watch/" !in it } ?: files.firstOrNull()
            ?: throw SourceException("Hentai AHO gave no video for this episode")
        // subtitles are part of the picture (no caption tracks in the player)
        return VideoStream(file, if (".m3u8" in file) "hls" else "mp4")
    }
}
