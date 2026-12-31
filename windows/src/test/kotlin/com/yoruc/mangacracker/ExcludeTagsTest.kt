package com.yoruc.mangacracker

import android.content.Context
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.sources.Sources
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

/**
 * Live (-Psources=exclude): a search with one tag, then the same with a second tag excluded, on E-Hentai and
 * hitomi.la. The titles of the second search are opened and must not carry the excluded tag. Counts only.
 */
class ExcludeTagsTest {
    @Test fun excluded() = runBlocking {
        if (System.getProperty("sources") != "exclude") return@runBlocking
        val ctx = Context(File("build/excludetags").apply { deleteRecursively(); mkdirs() })
        Http.init(ctx); Repo.init(ctx)
        val cases = listOf(
            Triple("ehentai", Tag("female:stockings", "stockings"), Tag("female:big breasts", "big breasts")),
            Triple("hitomi", Tag("female:stockings", "stockings ♀", "female"), Tag("female:big breasts", "big breasts ♀", "female")),
        )
        for ((id, inc, exc) in cases) {
            val s = Sources.byId(id) ?: continue
            suspend fun has(q: SearchQuery, word: String): Pair<Int, Int> {
                val items = s.search(q, 1).items.take(8)
                var n = 0
                for (r in items) {
                    val d = runCatching { s.details(r) }.getOrNull() ?: continue
                    val all = (d.genres + d.tagGroups.flatMap { it.tags }).map { it.lowercase() }
                    if (all.any { it.replace(" ♀", "").trim() == word }) n++
                }
                return n to items.size
            }
            val a = runCatching { has(SearchQuery(include = listOf(inc)), "big breasts") }.getOrElse { println("[exclude] $id plain: FAIL ${it.message?.take(120)}"); null }
            val b = runCatching { has(SearchQuery(include = listOf(inc), exclude = listOf(exc)), "big breasts") }.getOrElse { println("[exclude] $id excluded: FAIL ${it.message?.take(120)}"); null }
            println("[exclude] $id with the tag only: ${a?.first} of ${a?.second} carry the other tag | with it excluded: ${b?.first} of ${b?.second}")
        }
    }
}
