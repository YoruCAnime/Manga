package com.yoruc.mangacracker.video

import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.SourceException
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.core.urlEncode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * tube.hentaistream.com: a large, old hentai archive (about 1,500 series) on WordPress, read from its HTML pages.
 * An episode page holds one small player page per file host ("Source 32", "Source 28" ...); each of those names a
 * direct MP4. Search results, the most viewed list and series pages name each series' genres, so the minors filter
 * works on lists too; the front page's cards do not, so "latest" is the search for the word every title has
 * ("episode", newest first) and a card whose genres are unknown is left out. Genres open a list of series (shows).
 */
object HentaiStreamSource : VideoSource {
    override val id = "hentaistream"
    override val name = "HentaiStream"
    override val baseUrl = "https://tube.hentaistream.com"
    override val blurb = "tube.hentaistream.com · hentai archive, old and new · MP4"
    override val color = 0xFFD7263DL

    private val pace = Pace(1000)
    private val pages = ConcurrentHashMap<String, Document>()
    @Volatile private var genreCache: List<Tag>? = null

    init {
        // a phone's browser gets another, cut-down page: the full one is the one read here
        Http.userAgents["tube.hentaistream.com"] = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    /** Lists are read fresh; [keep] = episode and series pages, kept for the session. */
    private suspend fun page(url: String, keep: Boolean = false): Document {
        if (keep) pages[url]?.let { return it }
        return pace.run { Http.getDoc(url) }.also { if (keep) { if (pages.size > 40) pages.clear(); pages[url] = it } }
    }

    /** The site's own names for minors, on top of the app's list. */
    private val OWN = setOf("loli", "lolicon", "shota", "shotacon", "middle school", "elementary school", "kindergarten")
    private fun bad(r: VideoRef) = VideoSafety.blocked(r) || r.tags.any { it.trim().lowercase() in OWN }
    private fun badName(s: String) = VideoSafety.badTag(s) || s.replace('_', ' ').trim().lowercase() in OWN

    override suspend fun genres(): List<Tag> {
        genreCache?.let { return it }
        val read = runCatching {
            page("$baseUrl/genres").select("a[href*='genres?genre=']").mapNotNull { a ->
                val g = a.attr("href").substringAfter("genre=").trim()
                val l = a.text().trim()
                Tag(g, l, "Genre").takeIf { g.isNotEmpty() && l.isNotEmpty() && !badName(l) }
            }.distinctBy { it.id }
        }.getOrNull().orEmpty()
        if (read.isNotEmpty()) genreCache = read
        return read
    }

    private fun slugOf(url: String) = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
    private fun genresOf(box: Element?): List<String> =
        box?.selectFirst("p.tags")?.ownText()?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    /** One episode card. Its hidden box names the series, the series' poster and genres. */
    private fun card(doc: Document, el: Element, series: String = "", tags: List<String> = emptyList()): VideoRef? {
        val a = el.selectFirst(".postimg a[href]") ?: return null
        val href = a.attr("abs:href")
        // the lists also hold advert cards
        if (!el.id().matches(Regex("post-\\d+")) || "/adulgames/" in href || "/stripmodels/" in href) return null
        val vid = slugOf(href).ifEmpty { return null }
        val title = el.selectFirst("p.posttitle a")?.text()?.trim()?.ifEmpty { null }
            ?: a.selectFirst("img")?.attr("title")?.removePrefix("Watch ")?.trim().orEmpty()
        if (title.isEmpty()) return null
        val box = a.attr("rev").takeIf { it.isNotEmpty() }?.let { doc.getElementById(it) }
        val kinds = el.select("p.posttags a[rel=tag]").map { it.text().trim() }
        val cover = a.selectFirst("img")?.attr("abs:src").orEmpty()
        val poster = box?.selectFirst("img")?.attr("abs:src").orEmpty()
        val r = VideoRef(
            source = id, id = vid, title = title, url = href,
            series = box?.selectFirst("h3.title a")?.text()?.trim()?.ifEmpty { null } ?: series.ifEmpty { title.replace(Regex("\\s+Episode\\s+\\d+.*$", RegexOption.IGNORE_CASE), "") },
            episode = episodeOf(title), cover = cover, altCovers = listOf(poster).filter { it.isNotEmpty() && it != cover },
            views = el.selectFirst("p.view")?.text()?.removeSuffix("views")?.trim().orEmpty(),
            lang = when { kinds.any { "subbed" in it.lowercase() } -> "EN"; kinds.any { "raw" in it.lowercase() } -> "RAW"; else -> "" },
            tags = genresOf(box).ifEmpty { tags },
        )
        // genres unknown = the minors filter cannot judge the card: left out
        return r.takeUnless { it.tags.isEmpty() || bad(it) }
    }

    private fun hasNext(doc: Document): Boolean =
        Regex("Page (\\d+) of (\\d+)").find(doc.selectFirst("#wp_page_numbers li.page_info")?.text().orEmpty())
            ?.let { it.groupValues[1].toInt() < it.groupValues[2].toInt() } ?: false

    private fun parse(doc: Document): VideoPage =
        VideoPage(doc.select("div.post[id^=post-]").mapNotNull { card(doc, it) }.distinctBy { it.id }, hasNext(doc))

    private suspend fun found(words: String, page: Int) = parse(page((if (page > 1) "$baseUrl/page/$page" else "$baseUrl/") + "?s=${words.urlEncode()}"))

    /** Every episode, newest first. */
    override suspend fun latest(page: Int) = found("episode", page)

    /** The site's most viewed episodes (one page). */
    override suspend fun popular(page: Int): VideoPage {
        if (page > 1) return VideoPage(emptyList(), false)
        val doc = page("$baseUrl/hentai-most-viewed-episodes-all")
        return VideoPage(doc.select("div.post[id^=post-]").mapNotNull { card(doc, it) }.distinctBy { it.id }, false)
    }

    /** A genre's series, each one a show that opens its episode list (one page). */
    private suspend fun shows(genre: String): VideoPage {
        val doc = page("$baseUrl/genres?genre=${genre.urlEncode()}")
        val items = doc.select("div.listupdate a.cat_title[href*='/hentaidvd/']").mapNotNull { a ->
            val box = a.attr("rev").takeIf { it.isNotEmpty() }?.let { doc.getElementById(it) }
            val title = a.text().trim().ifEmpty { return@mapNotNull null }
            val eps = Regex("Episodes:\\s*(\\d+)").find(box?.text().orEmpty())?.groupValues?.get(1)
            VideoRef(
                source = id, id = "dvd:" + slugOf(a.attr("abs:href")), title = title, url = a.attr("abs:href"), series = title,
                cover = box?.selectFirst("img")?.attr("abs:src").orEmpty(), duration = eps?.let { "$it eps" }.orEmpty(),
                tags = genresOf(box), show = true,
            ).takeUnless { bad(it) }
        }.distinctBy { it.id }
        return VideoPage(items, false)
    }

    /** Words = the site's search; else a genre = its series. */
    override suspend fun search(q: SearchQuery, page: Int): VideoPage {
        if (VideoSafety.badText(q.text) || q.include.any { badName(it.id) || badName(it.label) }) return VideoPage(emptyList(), false)
        val words = listOf(q.text, q.artist).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val genre = q.include.firstOrNull()
        val found = when {
            words.isNotEmpty() -> found(words, page)
            genre != null -> if (page > 1) VideoPage(emptyList(), false) else shows(genre.id)
            else -> latest(page)
        }
        val out = q.exclude.map { it.label.lowercase() }.toSet()
        return if (out.isEmpty()) found else found.copy(items = found.items.filter { r -> r.tags.none { it.lowercase() in out } })
    }

    private class Show(val name: String, val genres: List<String>, val about: String, val poster: String, val episodes: List<VideoRef>)

    /** A series page: its genres, text, poster and every episode. Throws when the series is hidden. */
    private suspend fun show(url: String): Show {
        val doc = page(url, keep = true)
        val name = doc.selectFirst("div.additions h2")?.text()?.replace("¤", "")?.trim().orEmpty()
        val genres = doc.select("#cat_genres a").map { it.attr("title").ifEmpty { it.text() }.trim() }.filter { it.isNotEmpty() }
        if (bad(VideoRef(source = id, id = "", title = name, series = name, tags = genres))) throw SourceException("This video is hidden")
        val eps = doc.select("div.post[id^=post-]").mapNotNull { card(doc, it, name, genres) }.distinctBy { it.id }
            .map { it.copy(series = name.ifEmpty { it.series }, tags = genres) }.sortedWith(seriesOrder)
        return Show(name, genres, doc.selectFirst("#description p")?.text()?.trim().orEmpty(), doc.selectFirst("#description img")?.attr("abs:src").orEmpty(), eps)
    }

    /** The first file host of the page that answers with a file. */
    private suspend fun file(doc: Document): String {
        val frames = doc.select("iframe[src*='/frames/']").map { it.attr("abs:src") }.distinct()
        for (f in frames.take(4)) {
            val src = runCatching { pace.run { Http.getDoc(f) }.selectFirst("video source[src], video[src]")?.attr("abs:src") }.getOrNull()
            if (!src.isNullOrEmpty() && (".mp4" in src || ".webm" in src || ".m3u8" in src)) return src
        }
        throw SourceException("No playable video on this page (its file hosts are down)")
    }

    override suspend fun details(ref: VideoRef): VideoDetails {
        // a show from a genre list: its first episode
        if (ref.show || ref.id.startsWith("dvd:")) {
            val first = show(ref.url.ifEmpty { "$baseUrl/hentaidvd/${ref.id.removePrefix("dvd:")}" }).episodes.firstOrNull() ?: throw SourceException("No episodes in this series")
            return details(first)
        }
        val url = ref.url.ifEmpty { "$baseUrl/${ref.id}" }
        val doc = page(url, keep = true)
        val title = doc.selectFirst("div.videotitle")?.text()?.replace("¤", "")?.trim()?.ifEmpty { null } ?: ref.title
        val showUrl = doc.selectFirst("div.leftblock a[href*='/hentaidvd/'], a[href*='/hentaidvd/']")?.attr("abs:href")
        // the series page names the genres: without it only the card's own genres are known
        val s = showUrl?.let { u -> runCatching { show(u) }.getOrElse { if (it is SourceException) throw it else null } }
        val tags = s?.genres?.ifEmpty { null } ?: ref.tags
        // genres unknown = the minors filter cannot judge the video
        if (tags.isEmpty()) throw SourceException("This video's genres could not be read: try again")
        val me = ref.copy(
            title = title, url = url, series = s?.name?.ifEmpty { null } ?: ref.series, episode = ref.episode.ifEmpty { episodeOf(title) },
            altCovers = (ref.altCovers + listOfNotNull(s?.poster)).distinct().filter { it.isNotEmpty() && it != ref.cover }, tags = tags,
        )
        val src = file(doc)
        val eps = s?.episodes.orEmpty().map { if (it.id == me.id) me else it }
        val d = VideoDetails(
            ref = me,
            stream = VideoStream(src, if (".m3u8" in src) "hls" else if (src.endsWith(".webm")) "webm" else "mp4"),
            episodes = if (eps.any { it.id == me.id }) eps else listOf(me) + eps,
            tags = tags,
            description = s?.about.orEmpty(),
        )
        if (bad(me)) throw SourceException("This video is hidden")
        VideoSafety.check(d)
        return d
    }

    override suspend fun series(ref: VideoRef): List<VideoRef> =
        if (ref.show || ref.id.startsWith("dvd:")) show(ref.url.ifEmpty { "$baseUrl/hentaidvd/${ref.id.removePrefix("dvd:")}" }).episodes
        else details(ref).episodes
}
