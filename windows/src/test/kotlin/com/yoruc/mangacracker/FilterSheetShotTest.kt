package com.yoruc.mangacracker

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.sources.Sources
import com.yoruc.mangacracker.ui.FilterSheet
import com.yoruc.mangacracker.ui.TagSuggestions
import com.yoruc.mangacracker.ui.theme.MangaCrackerTheme
import com.yoruc.mangacracker.ui.theme.Mc
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Test
import java.io.File

/** Pictures (build/shots): the filter sheet with included and excluded tags, and the suggestions with "Exclude". */
class FilterSheetShotTest {
    @Test fun shots() {
        val ctx = android.content.Context(File("build/filtershot").apply { deleteRecursively(); mkdirs() })
        Repo.init(ctx)
        val src = Sources.byId("hitomi")!!
        val tags = listOf("stockings", "big breasts", "femdom", "glasses", "maid", "nakadashi", "sole female", "yuri", "netorare", "full color")
            .map { Tag("female:$it", "$it ♀", "female", 1000) }
        val start = SearchQuery(include = tags.take(2), exclude = tags.subList(6, 8))
        fun shot(name: String, w: Int, h: Int, content: @androidx.compose.runtime.Composable () -> Unit) {
            val scene = ImageComposeScene(w, h, Density(1f)) { MangaCrackerTheme { Column(Modifier.fillMaxSize().background(Mc.Card)) { content() } } }
            var t = 0L
            repeat(12) { scene.render(t); t += 50_000_000L; Thread.sleep(20) }
            scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Scroll, androidx.compose.ui.geometry.Offset(300f, 300f), scrollDelta = androidx.compose.ui.geometry.Offset(0f, 30f))
            repeat(12) { scene.render(t); t += 50_000_000L; Thread.sleep(20) }
            File("build/shots").mkdirs()
            File("build/shots/$name.png").writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            scene.close()
        }
        shot("filter_sheet", 760, 660) { FilterSheet(src, start, tags) {} }
        shot("filter_suggestions", 760, 200) { TagSuggestions(tags.take(4), onExclude = {}) {} }
    }
}
