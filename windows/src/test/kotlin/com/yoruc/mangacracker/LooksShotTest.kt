package com.yoruc.mangacracker

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yoruc.mangacracker.core.MangaRef
import com.yoruc.mangacracker.ui.FilterPill
import com.yoruc.mangacracker.ui.GenrePill
import com.yoruc.mangacracker.ui.MangaCard
import com.yoruc.mangacracker.ui.SectionHeader
import com.yoruc.mangacracker.ui.theme.Mc
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Test
import java.io.File

/** Every look (Settings > Display > Look) drawn on the same sample of the app's parts: build/shots/look_<id>.png. */
class LooksShotTest {
    @Test fun looks() {
        for (l in Mc.looks) {
            Mc.look = l
            val scene = ImageComposeScene(900, 520, Density(1f)) {
                MaterialTheme {
                    Row(Modifier.fillMaxSize().background(Mc.Bg)) {
                        // the side rail
                        Column(Modifier.width(84.dp).fillMaxSize().background(Mc.Card).background(Mc.Wash).padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                            listOf("Home", "Library", "Videos", "Updates", "More").forEachIndexed { i, t ->
                                Text(t, color = if (i == 0) Mc.Blue else Mc.Text3, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 20.dp))
                            }
                        }
                        Column(Modifier.fillMaxSize()) {
                            Text(l.name, color = Mc.Text, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(start = 16.dp, top = 14.dp))
                            SectionHeader("Continue reading", action = "See all", onAction = {})
                            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                listOf("The Flower That Blooms at Night", "Summer Idol Days", "Neon Akiba Stories", "Amethyst Witch", "Navy Blue Sky").forEachIndexed { i, t ->
                                    MangaCard(MangaRef("mangadex", "$i", t, "", subtitle = "Ch. ${12 + i}"), Modifier.width(128.dp), badge = if (i == 1) "NEW" else null, inLibrary = i % 2 == 0, progress = if (i == 0) 0.6f else null, readMark = false) {}
                                }
                            }
                            SectionHeader("Genres")
                            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterPill("All", true) {}; FilterPill("Reading", false) {}; FilterPill("Finished", false) {}
                                Spacer(Modifier.width(10.dp))
                                listOf("romance", "comedy", "fantasy", "slice of life").forEach { GenrePill(it) }
                            }
                            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = {}) { Text("Read") }
                                OutlinedButton(onClick = {}) { Text("Add to library") }
                                Switch(true, {}); Switch(false, {})
                                Column(Modifier.width(200.dp)) {
                                    Text("Small grey hint text", color = Mc.Text3, fontSize = 12.sp)
                                    Text("Second line of text", color = Mc.Text2, fontSize = 13.sp)
                                    LinearProgressIndicator(progress = { 0.4f }, color = Mc.Blue, trackColor = Mc.Line, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp).clip(RoundedCornerShape(3.dp)))
                                }
                                Box(Modifier.width(120.dp).height(40.dp).clip(RoundedCornerShape(50)).background(Mc.Glow))
                            }
                        }
                    }
                }
            }
            var t = 0L
            repeat(8) { scene.render(t); t += 50_000_000L; Thread.sleep(20) }
            File("build/shots").mkdirs()
            File("build/shots/look_${l.id}.png").writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
            scene.close()
            println("[shot] look_${l.id}")
        }
        Mc.look = Mc.looks[0]
    }
}
