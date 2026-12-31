package com.yoruc.mangacracker.video

import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.SourceException
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.core.arr
import com.yoruc.mangacracker.core.get
import com.yoruc.mangacracker.core.obj
import com.yoruc.mangacracker.core.str
import kotlinx.serialization.json.JsonElement
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * gogoanime.by: WordPress, server-rendered HTML (the same theme as anitaku.io). Sub and dub are separate shows.
 * An episode post lists its servers as links to the site's own /player/ page:
 *  - "Hoshi" frames play.anihoshi.tv, whose source.json names plain signed MP4s and soft subtitles (played first);
 *  - "SD" (source=blogger) is a page with the Blogger file written in it (360p MP4 on googlevideo);
 *  - "Vidstream" (megaplay.buzz) and "Mega" (megavid.buzz) are not read here: an episode that has only those
 *    says so instead of playing.
 * Spec: _dev_tools/specs/gogoanime.md.
 */
object GogoanimeSource : VideoSource {
    override val id = "gogoanime"
    override val name = "Gogoanime"
    override val baseUrl = "https://gogoanime.by"
    override val blurb = "gogoanime.by · anime, sub and dub · MP4"
    override val color = 0xFFFFC119L

    private const val HOSHI = "anihoshi.tv"
    private val pace = Pace(700)
    /** series slug -> series page */
    private val shows = ConcurrentHashMap<String, Pair<Long, Document>>()
    /** episode post address -> its page */
    private val episodePages = ConcurrentHashMap<String, Pair<Long, Document>>()

    // the filter form's genres (adult and small-children ones left out)
    private val GENRES = listOf(
        "action", "action-adventure", "adult-cast", "adventure", "animation", "avant-garde", "award-winning", "boys-love",
        "comedy", "delinquents", "demons", "drama", "ecchi", "fantasy", "game", "girls-love", "gore", "gourmet", "harem",
        "historical", "horror", "isekai", "josei", "magic", "mahou-shoujo", "martial-arts", "mecha", "military", "music",
        "mystery", "police", "psychological", "reincarnation", "romance", "school", "sci-fi", "sci-fi-fantasy", "seinen",
        "shoujo", "shoujo-ai", "shounen", "shounen-ai", "slice-of-life", "space", "sports", "super-power", "supernatural",
        "survival", "suspense", "thriller", "time-travel", "urban-fantasy",
    )

    override suspend fun genres(): List<Tag> =
        GENRES.map { g -> Tag(g, g.split('-').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }, "Genre") }

    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
    private fun seriesSlug(href: String) = href.substringAfter("/series/", "").substringBefore('/').substringBefore('?')
    private fun postSlug(href: String) = href.substringAfter("://").substringAfter('/', "").trim('/').substringBefore('/').substringBefore('?')

    private suspend fun doc(url: String, headers: Map<String, String> = emptyMap()): Document = pace.run { Http.getDoc(url, headers) }

    private val EP_POST = Regex("^(.+)-episode-(\\d+(?:-\\d+)?)-english-(subbed|dubbed)$")

    private fun dubbed(slug: String, title: String) = "dubbed" in slug || Regex("\\bdub(bed)?\\b", RegexOption.IGNORE_CASE).containsMatchIn(title)

    /** The picture as the cards name it (a resizing relay), then the site's own file. */
    private fun covers(item: Element): Pair<String, List<String>> {
        val src = item.selectFirst("img")?.let { it.attr("abs:src").ifEmpty { it.attr("abs:data-src") } }.orEmpty()
        val own = Regex("^https://i\\d\\.wp\\.com/(.+?)(?:\\?.*)?$").find(src)?.groupValues?.get(1)?.let { "https://$it" }
        return src to listOfNotNull(own)
    }

    /** A list card: a show (href /series/<slug>/) or, in the feed, an episode post. */
    private fun card(item: Element): VideoRef? {
        val a = item.selectFirst("a[href]") ?: return null
        val href = a.attr("abs:href")
        val (cover, alts) = covers(item)
        val epx = item.selectFirst(".epx")?.text()?.trim().orEmpty()
        val r = if ("/series/" in href) {
            val slug = seriesSlug(href).ifEmpty { return null }
            val title = a.attr("title").ifEmpty { item.selectFirst("h2")?.text().orEmpty() }
            // "Ongoing" / "Completed" under the title
            VideoRef(id, slug, title, "$baseUrl/series/$slug/", series = title, cover = cover, altCovers = alts,
                lang = if (dubbed(slug, title)) "DUB" else "SUB", duration = epx, show = true)
        } else {
            // an episode post: "<name>-episode-<n>-english-subbed"; the series name is the text before the headline
            val post = postSlug(href).ifEmpty { return null }
            val m = EP_POST.find(post)
            val full = a.attr("title").ifEmpty { item.selectFirst("h2")?.text().orEmpty() }
            val ep = m?.groupValues?.get(2)?.replace('-', '.') ?: episodeOf(full).ifEmpty { epx.removePrefix("Ep").trim() }
            val series = item.selectFirst(".tt")?.ownText()?.trim().orEmpty().ifEmpty { full.substringBefore(" Episode ") }
            VideoRef(id, "${m?.groupValues?.get(1) ?: post}/$ep", "$series Episode $ep", href, series = series, episode = ep, cover = cover,
                altCovers = alts, lang = if (m?.groupValues?.get(3) == "dubbed" || dubbed(post, full)) "DUB" else "SUB")
        }
        return r.takeUnless { VideoSafety.blocked(it) }
    }

    private fun hasNext(d: Document) = d.selectFirst(".hpage a.r, .pagination a.next") != null

    /** The page's own list: the search page has a second, empty one that its script fills from another site. */
    private suspend fun list(url: String): VideoPage {
        val d = doc(url)
        val feed = d.selectFirst("div.listupd.normal") ?: d.selectFirst("div.listupd")
        return VideoPage(feed?.select("article.bs").orEmpty().mapNotNull { card(it) }.distinctBy { it.id }, hasNext(d))
    }

    /** The episode feed, 25 posts a page. */
    override suspend fun latest(page: Int) = list(if (page <= 1) "$baseUrl/" else "$baseUrl/page/$page/")

    override suspend fun popular(page: Int) = list("$baseUrl/series/?page=$page&status=&type=&order=popular")

    override suspend fun search(q: SearchQuery, page: Int): VideoPage {
        val text = q.text.trim()
        val genres = q.include.map { it.id }.filter { it in GENRES }
        return when {
            text.isNotEmpty() -> list("$baseUrl/page/$page/?s=${enc(text)}")
            genres.isNotEmpty() -> list("$baseUrl/series/?page=$page" + genres.joinToString("") { "&genre%5B%5D=${enc(it)}" } + "&status=&type=&order=popular")
            else -> popular(page)
        }
    }

    private suspend fun seriesPage(slug: String): Document {
        shows[slug]?.takeIf { System.currentTimeMillis() - it.first < 300_000 }?.let { return it.second }
        if (shows.size > 60) shows.clear()
        return doc("$baseUrl/series/$slug/").also { shows[slug] = System.currentTimeMillis() to it }
    }

    private suspend fun episodePage(url: String): Document {
        episodePages[url]?.takeIf { System.currentTimeMillis() - it.first < 300_000 }?.let { return it.second }
        if (episodePages.size > 60) episodePages.clear()
        return doc(url).also { episodePages[url] = System.currentTimeMillis() to it }
    }

    private class Show(val slug: String, val title: String, val cover: String, val tags: List<String>, val description: String, val eps: List<Element>)

    private suspend fun show(slug: String): Show {
        val d = seriesPage(slug)
        return Show(
            slug = slug,
            title = d.selectFirst("h1.entry-title")?.text().orEmpty(),
            cover = d.selectFirst("div.thumb img")?.let { it.attr("abs:src").ifEmpty { it.attr("abs:data-src") } }.orEmpty(),
            tags = d.select(".genxed a").map { it.text().trim() }.filter { it.isNotEmpty() },
            // the page has no synopsis of its own; the header's line is the site's standard sentence, so it is left out
            description = d.selectFirst(".entry-content[itemprop=description]")?.text().orEmpty(),
            eps = d.select("div.episodes-container div.episode-item a[href]"),
        )
    }

    /** The show of [ref]: by the slug in its id; a feed card's slug is read off its post name, so its post page's "All Episodes" link settles it. */
    private suspend fun showOf(ref: VideoRef): Show {
        val slug = ref.id.substringBefore('/')
        val post = ref.url.takeIf { it.startsWith(baseUrl) && "/series/" !in it }
        if (post == null || shows.containsKey(slug)) return show(slug)
        val real = runCatching { episodePage(post) }.getOrNull()
            ?.selectFirst(".nvsc a[href*=/series/], .nvs a[href*=/series/]")?.attr("abs:href")?.let { seriesSlug(it) }.orEmpty()
        return show(real.ifEmpty { slug })
    }

    /** Every episode the series page lists, oldest first: id "<series slug>/<number>", [VideoRef.url] = the episode's post. */
    private fun refs(s: Show): List<VideoRef> = s.eps.mapNotNull { a ->
        val href = a.attr("abs:href")
        val num = a.parent()?.attr("data-episode-number")?.trim().orEmpty().ifEmpty { episodeOf(a.text()) }
        if (href.isEmpty() || num.isEmpty()) return@mapNotNull null
        VideoRef(id, "${s.slug}/$num", "${s.title} Episode $num", href, series = s.title, episode = num, cover = s.cover,
            lang = if (dubbed(postSlug(href), s.title)) "DUB" else "SUB", tags = s.tags)
    }.distinctBy { it.id }.sortedWith(seriesOrder)

    override suspend fun series(ref: VideoRef): List<VideoRef> = refs(showOf(ref)).filter { !VideoSafety.blocked(it) }

    override suspend fun details(ref: VideoRef): VideoDetails {
        val s = showOf(ref)
        val all = refs(s)
        val num = ref.id.substringAfter('/', "")
        val me = all.firstOrNull { it.episode == num }
            // a feed card whose episode the series page does not list (long shows list only a part): its own post plays
            ?: ref.takeIf { num.isNotEmpty() && it.url.startsWith(baseUrl) && "/series/" !in it.url }?.copy(series = s.title.ifEmpty { ref.series }, tags = s.tags, cover = ref.cover.ifEmpty { s.cover })
            // a show card plays its first episode
            ?: all.firstOrNull()?.takeIf { ref.show || num.isEmpty() }
            ?: throw SourceException(if (all.isEmpty()) "Gogoanime lists no episodes for this show yet" else "Episode ${ref.episode} isn't on Gogoanime any more")
        val eps = if (all.any { it.id == me.id }) all else (all + me).sortedWith(seriesOrder)
        val out = VideoDetails(me, stream(me.url, me.lang == "DUB"), eps, s.tags, s.description)
        VideoSafety.check(out)
        return out
    }

    // ---------- servers ----------

    private class Server(val name: String, val type: String, val url: String)

    /**
     * The episode page's server list (`.player-type-link[data-src]`, grouped by sub / hsub / raw / dub), tried in
     * order: the wanted audio first, "Hoshi" before the Blogger page before the rest.
     */
    private suspend fun stream(postUrl: String, dub: Boolean): VideoStream {
        val d = episodePage(postUrl)
        val servers = d.select(".player-type-link[data-src]").map { li ->
            Server(li.text().trim(), li.parents().firstOrNull { it.hasAttr("data-type") }?.attr("data-type").orEmpty(), li.attr("abs:data-src"))
        }.filter { it.url.isNotEmpty() }
        if (servers.isEmpty()) throw SourceException("Gogoanime has no player for this episode")
        val ordered = servers.sortedWith(compareBy(
            { if ((it.type == "dub") == dub) 0 else 1 },
            { when { it.name.contains("hoshi", true) -> 0; "source=blogger" in it.url -> 1; else -> 2 } },
        ))
        val other = linkedSetOf<String>()
        // at most four player pages: the first of each kind is enough to know
        for (sv in ordered.take(4)) {
            val found = runCatching {
                val page = doc(sv.url, mapOf("Referer" to postUrl))
                if ("source=blogger" in sv.url) fromBloggerPage(page)
                else {
                    val embed = page.selectFirst("iframe.player-iframe[src], iframe[src]")?.attr("abs:src").orEmpty()
                    val host = embed.substringAfter("://", "").substringBefore('/')
                    if (host.endsWith(HOSHI)) fromHoshi(embed)
                    // "Vidstream": the player Anitaku's episodes use too
                    else if (host.endsWith("megaplay.buzz")) runCatching { AnitakuSource.fromMegaplay(embed, "$baseUrl/") }.getOrElse { other += host; null }
                    else { if (host.isNotEmpty()) other += host; null }
                }
            }.getOrNull()
            if (found != null) return found
        }
        throw SourceException(
            if (other.isNotEmpty()) "This episode sits on players this app does not open (${other.joinToString()}). Use Open site, or try another source"
            else "Gogoanime's players gave no video for this episode"
        )
    }

    /**
     * play.anihoshi.tv/embed/hv/<show>/<episode>/<audio>: its source.json lists, per audio, the servers that hold
     * the episode ("r2", "blogger", "drive"), each as one or more MP4 parts with signed addresses (they run out
     * after about 40 minutes), and the subtitles as WebVTT. No Referer is needed for the files.
     */
    private suspend fun fromHoshi(embed: String): VideoStream? {
        val audio = embed.substringBefore('?').trimEnd('/').substringAfterLast('/')
        val j = pace.run { Http.getJson(embed.substringBefore('?').trimEnd('/').substringBeforeLast('/') + "/source.json", mapOf("Referer" to embed)) }
        val audios = j["audios"].obj ?: return null
        val a: JsonElement = audios[audio] ?: audios.values.firstOrNull() ?: return null
        val providers = a["providers"].arr
        // a long episode is cut in parts on some servers: one that has it whole is wanted
        val p = providers.firstOrNull { it["parts"].arr.size == 1 } ?: providers.firstOrNull() ?: return null
        val part = p["parts"].arr.firstOrNull() ?: return null
        val file = part["q"].str("720p").ifEmpty { part.str("url") }.ifEmpty { return null }
        val subs = a["subtitles"].arr.sortedByDescending { it.str("default") == "true" }
            .map { VideoSub(it.str("url"), langCode(it.str("label")), it.str("label")) }.filter { it.url.startsWith("http") }
        return VideoStream(file, if (".m3u8" in file) "hls" else "mp4", subs)
    }

    /** /player/?source=blogger: `var sources = [{file, type, label}, …]`; the labelled one is a plain MP4 (360p). */
    private fun fromBloggerPage(page: Document): VideoStream? {
        val json = Regex("var\\s+sources\\s*=\\s*(\\[.*?\\])\\s*;", RegexOption.DOT_MATCHES_ALL).find(page.html())?.groupValues?.get(1) ?: return null
        val files = Http.json.parseToJsonElement(json).arr.filter { it.str("file").startsWith("http") }
        // the entry without a size is a stream only Blogger's own player reads
        val best = files.filter { it.str("label").isNotEmpty() || "itag=" in it.str("file") }
            .maxByOrNull { it.str("label").filter { c -> c.isDigit() }.toIntOrNull() ?: 0 } ?: return null
        val file = best.str("file")
        return VideoStream(file, if (".m3u8" in file || best.str("type") == "hls") "hls" else "mp4")
    }

    private fun langCode(label: String): String = when (label.lowercase().substringBefore(' ').substringBefore('(').substringBefore('-')) {
        "english" -> "en"; "spanish" -> "es"; "portuguese" -> "pt"; "french" -> "fr"; "german" -> "de"; "italian" -> "it"
        "russian" -> "ru"; "arabic" -> "ar"; "indonesian" -> "id"; "japanese" -> "ja"; "chinese" -> "zh"; "korean" -> "ko"
        else -> label.lowercase().take(2)
    }

    override fun webUrl(ref: VideoRef): String = ref.url.ifEmpty { "$baseUrl/series/${ref.id.substringBefore('/')}/" }
}
