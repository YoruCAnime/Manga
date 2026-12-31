package com.yoruc.mangacracker.core

import com.yoruc.mangacracker.sources.Sources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Recommended for you": the genres you favourite and read most, searched on the sources you use,
 * plus "more like this" of what you read last. Titles you already have are left out.
 */
object Recommender {
    /** Image boards (single pictures) never show up in recommendations. */
    private val IMAGE_BOARDS = setOf("danbooru", "gelbooru")

    private val COMMON = listOf("romance", "comedy", "fantasy", "action", "drama", "harem", "slice of life", "isekai")

    private var cache: List<MangaRef> = emptyList()
    private var cachedAt = 0L
    /** Goes up with every Refresh: other genre pairs and a further page of each search, so Refresh brings new titles. */
    private var round = 0

    /** Filtered again on the way out: a filter switched on (hidden tags, AI) applies to a list made before it. */
    fun cached(): List<MangaRef> = cache.filterNot { Safety.blocked(it) }

    private class Taste(
        val owned: HashSet<String>,
        /** genre -> weight per source (favourites count double) */
        val bySource: HashMap<String, HashMap<String, Int>>,
        val used: List<Source>,
        val hist: List<HistoryEntry>,
    )

    private fun taste(): Taste {
        val lib = Repo.library.value.values
        val hist = Repo.history.value.values.sortedByDescending { it.time }
        val owned = (lib.map { it.ref.key } + hist.map { it.ref.key }).toHashSet()
        val taste = HashMap<String, HashMap<String, Int>>()
        fun add(src: String, tags: Collection<String>, w: Int) {
            val m = taste.getOrPut(src) { HashMap() }
            // never steer towards minor tags, nor AI tags while those are hidden
            tags.forEach { t -> if (!Safety.isMinorTag(t) && !Safety.optTag(t)) m[t.lowercase()] = (m[t.lowercase()] ?: 0) + w }
        }
        lib.forEach { add(it.ref.source, it.genres.ifEmpty { it.ref.tags }, 2) }
        hist.take(30).forEach { h -> add(h.ref.source, Repo.detailsCache[h.ref.key]?.genres ?: h.ref.tags, 1) }

        val enabled = Sources.enabled().filter { it.id !in IMAGE_BOARDS }
        val used = (lib.map { it.ref.source } + hist.map { it.ref.source })
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
            .mapNotNull { id -> enabled.firstOrNull { it.id == id } }
            .ifEmpty { enabled.filter { !it.nsfw }.ifEmpty { enabled } }
            .take(3)
        // genres pinned on Home count on every source you use, ahead of what the reading says
        val pinned = Repo.settings.value.favTags.filterNot { Safety.isMinorTag(it) || Safety.optTag(it) }
        used.forEach { s -> add(s.id, pinned, 50) }
        return Taste(owned, taste, used, hist)
    }

    /** The genres Home offers as chips: the pinned ones, then what you read most (all sources together). */
    fun genres(): List<String> {
        val t = taste()
        val all = HashMap<String, Int>()
        t.bySource.values.forEach { m -> m.forEach { (g, w) -> all[g] = (all[g] ?: 0) + w } }
        val pinned = Repo.settings.value.favTags.map { it.lowercase() }
        val mine = (pinned + all.entries.sortedByDescending { it.value }.map { it.key }).filter { it.length in 2..30 }.distinct().take(12)
        // little read yet (or sources whose lists carry no genres): common genres fill the row up
        return (mine + COMMON.filterNot { Safety.optTag(it) }).distinct().take(maxOf(mine.size, 8))
    }

    /** Titles of one genre from the sources you use (those that know it); [turn] = how often Refresh was pressed. */
    suspend fun forGenre(name: String, turn: Int): List<MangaRef> = withContext(Dispatchers.IO) {
        if (Safety.isMinorTag(name) || Safety.optTag(name)) return@withContext emptyList()
        val t = taste()
        val lists = coroutineScope {
            t.used.map { src ->
                async {
                    withTimeoutOrNull(20_000) {
                        runCatching {
                            val q = src.tagQuery(name)
                            val page = 1 + turn % 3
                            src.search(q, page).items.ifEmpty { if (page > 1) src.search(q, 1).items else emptyList() }
                        }.getOrNull()
                    }.orEmpty()
                }
            }.awaitAll()
        }
        mix(lists, t.owned, 40)
    }

    /** Takes one from each list in turn, so one source or genre does not fill the row. */
    private fun mix(lists: List<List<MangaRef>>, owned: Set<String>, max: Int): List<MangaRef> {
        val out = LinkedHashMap<String, MangaRef>()
        val its = lists.map { it.iterator() }
        var any = true
        while (any && out.size < max) {
            any = false
            for (i in its) if (i.hasNext()) {
                any = true
                val r = i.next()
                if (r.key !in owned && r.source !in IMAGE_BOARDS && !Safety.blocked(r)) out.putIfAbsent(r.key, r)
            }
        }
        return out.values.toList()
    }

    suspend fun load(force: Boolean = false): List<MangaRef> = withContext(Dispatchers.IO) {
        if (!force && cache.isNotEmpty() && System.currentTimeMillis() - cachedAt < 3 * 3600_000L) return@withContext cached()
        if (force && cache.isNotEmpty()) round++
        val t = taste()
        val hist = t.hist
        val page = 1 + round % 3

        val lists = coroutineScope {
            val jobs = mutableListOf<kotlinx.coroutines.Deferred<List<MangaRef>>>()
            suspend fun find(src: Source, q: SearchQuery): List<MangaRef> = withTimeoutOrNull(20_000) {
                runCatching { src.search(q, page).items.ifEmpty { if (page > 1) src.search(q, 1).items else emptyList() } }.getOrNull()
            }.orEmpty()
            for (src in t.used) {
                val top = t.bySource[src.id].orEmpty().entries.sortedByDescending { it.value }.map { it.key }
                val known = runCatching { src.tags() }.getOrDefault(emptyList())
                val pool = top.mapNotNull { g ->
                    known.firstOrNull { it.label.equals(g, true) || it.id.equals(g, true) } ?: if (known.isEmpty()) Tag(g, g) else null
                }.take(8)
                // each Refresh starts two genres further down your list (and comes round again)
                val off = if (pool.isEmpty()) 0 else (round * 2) % pool.size
                val picks = (pool.drop(off) + pool.take(off)).take(4)
                // two searches per source: the top 2 genres together, then the next ones
                listOf(picks.take(2), picks.drop(2).take(2)).filter { it.isNotEmpty() }.forEach { inc ->
                    jobs += async { find(src, SearchQuery(include = inc)) }
                }
                if (picks.isEmpty()) jobs += async { withTimeoutOrNull(20_000) { runCatching { src.popular(page).items }.getOrNull() }.orEmpty() }
            }
            // more like the last things read (three of the last nine, other ones each Refresh)
            // (an AI title read earlier would bring "more like it": skipped while AI is hidden)
            val recent = hist.filter { h ->
                h.ref.source !in IMAGE_BOARDS && !Safety.blocked(h.ref) && Repo.detailsCache[h.ref.key]?.let { Safety.switchReason(it) } == null
            }.take(9)
            val from = if (recent.size <= 3) 0 else (round * 3) % recent.size
            (recent.drop(from) + recent.take(from)).take(3).forEach { h ->
                val src = Sources.byId(h.ref.source) ?: return@forEach
                val d = Repo.detailsCache[h.ref.key]
                jobs += async {
                    withTimeoutOrNull(20_000) {
                        runCatching { src.related(h.ref, d ?: src.details(h.ref)) }.getOrNull()
                    }.orEmpty()
                }
            }
            jobs.awaitAll()
        }
        val fresh = mix(lists, t.owned, 40)
        // a Refresh that found nothing (sites down) keeps the row it had
        if (fresh.isNotEmpty() || cache.isEmpty()) { cache = fresh; cachedAt = System.currentTimeMillis() }
        cache
    }
}
