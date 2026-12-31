package com.yoruc.mangacracker

import android.content.Context
import com.yoruc.mangacracker.core.Chapter
import com.yoruc.mangacracker.core.Http
import com.yoruc.mangacracker.core.MangaDetails
import com.yoruc.mangacracker.core.MangaRef
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.core.Safety
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.video.HentaiHavenSource
import com.yoruc.mangacracker.video.VideoRef
import com.yoruc.mangacracker.video.VideoSafety
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Teen / school-age tags and titles are always hidden on 18+ sources and titles (no switch); ordinary sites keep theirs. */
class TeenFilterTest {
    @Before fun init() { val c = Context(File("build/teenfilter").apply { deleteRecursively(); mkdirs() }); Http.init(c); Repo.init(c) }
    @After fun reset() { Repo.incognito.value = false }

    @Test fun words() {
        listOf("teen", "Teen Hentai", "teen-hentai", "female:teen", "teenager", "Teenagers", "teenage", "teens", "Schoolgirl", "high_school_student")
            .forEach { assertTrue("hidden tag $it", Safety.isTeenTag(it)) }
        listOf("eighteen", "canteen", "nineteen", "steen", "teeny", "milf", "Teens' Love", "teens love", "office lady")
            .forEach { assertFalse("kept tag $it", Safety.isTeenTag(it)) }
        assertTrue(Safety.cleanTags(listOf(Tag("teen", "Teen"), Tag("schoolgirl", "Schoolgirl"))).isEmpty())
    }

    @Test fun manga() {
        fun ref(src: String, title: String, vararg tags: String) = MangaRef(src, "1", title, tags = tags.toList())
        assertTrue(Safety.blocked(ref("nhentai", "Ok", "teen")))
        assertTrue(Safety.blocked(ref("nhentai", "Ok", "schoolgirl")))
        assertTrue(Safety.blocked(ref("nhentai", "My Teen Days", "romance")))
        assertFalse(Safety.blocked(ref("nhentai", "Eighteen Summers", "romance")))
        assertTrue(Safety.blocked(ref("nhentai", "Ok", "lolicon")))
        assertTrue(Safety.blocked(MangaDetails(ref("nhentai", "Ok"), altTitles = listOf("Teen Days"))))
        // ordinary sites: an ordinary title stays, an 18+ one goes
        listOf("mangadex", "atsu", "weebcentral", "mangapill").forEach {
            assertFalse(it, Safety.blocked(ref(it, "Teenage Mercenary", "action")))
            assertTrue(it, Safety.blocked(ref(it, "Teenage Something", "Adult")))
        }
    }

    @Test fun videos() = runBlocking {
        assertTrue(VideoSafety.blocked(VideoRef("hentaihaven", "1", "Clip", tags = listOf("teen-hentai"))))
        assertTrue(VideoSafety.blocked(VideoRef("xvideos", "1", "Teen clip")))
        assertFalse(VideoSafety.blocked(VideoRef("anikoto", "1", "Teen Titans", tags = listOf("Action", "School"))))
        val g = HentaiHavenSource.genres().map { it.id }
        assertFalse("teen-hentai" in g); assertFalse("schoolgirl" in g); assertTrue("milf" in g)
    }

    @Test fun incognito() {
        val ref = MangaRef("nhentai", "incog", "Quiet"); val ch = Chapter("c1", "Chapter 1", 1f)
        Repo.incognito.value = true
        Repo.saveRead(ref, ch, 3, 10, 0)
        assertNull(Repo.state(ref.key, "c1")); assertNull(Repo.lastRead(ref.key))
        Repo.incognito.value = false
        Repo.saveRead(ref, ch, 3, 10, 0)
        assertEquals(3, Repo.state(ref.key, "c1")?.page)
    }
}
