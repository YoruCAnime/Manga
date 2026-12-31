package com.yoruc.mangacracker.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.yoruc.mangacracker.core.Repo
import com.yoruc.mangacracker.core.SearchQuery
import com.yoruc.mangacracker.core.Tag
import com.yoruc.mangacracker.ui.theme.Mc
import com.yoruc.mangacracker.video.VideoPage
import com.yoruc.mangacracker.video.VideoRecommender
import com.yoruc.mangacracker.video.VideoRef
import com.yoruc.mangacracker.video.VideoRepo
import com.yoruc.mangacracker.video.VideoSafety
import com.yoruc.mangacracker.video.VideoSource
import com.yoruc.mangacracker.video.VideoSources
import com.yoruc.mangacracker.video.cardMaker
import com.yoruc.mangacracker.video.cardName
import com.yoruc.mangacracker.video.WatchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Endless video list; drops repeats and anything the minors filter blocks. */
class VideoPaged(private val scope: CoroutineScope, private val load: suspend (page: Int) -> VideoPage) {
    val items = mutableStateListOf<VideoRef>()
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<Throwable?>(null); private set
    var hasNext by mutableStateOf(true); private set
    private var page = 1
    private val seen = HashSet<String>()
    private var job: Job? = null

    fun reset() {
        job?.cancel()
        items.clear(); seen.clear(); page = 1; hasNext = true; error = null; loading = false
        more()
    }

    fun more() {
        if (loading || !hasNext) return
        loading = true; error = null
        job = scope.launch {
            try {
                var tries = 0
                while (true) {
                    val r = withContext(Dispatchers.IO) { load(page) }
                    page++
                    val fresh = r.items.filter { !VideoSafety.blocked(it) && seen.add(it.key) }
                    items.addAll(fresh)
                    hasNext = r.hasNext && r.items.isNotEmpty()
                    if (fresh.isNotEmpty() || !hasNext || ++tries >= 3) break
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e
            } finally {
                loading = false
            }
        }
    }
}

/** The Videos tab's list lives as long as the app: coming back (from a video, from another tab) finds it as it was left. */
object VideosKeep { val vm by lazy { VideosVM() } }

class VideosVM {
    private val viewModelScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate)
    /** Where the grid was (first row showing and its offset), for coming back. */
    var scrollIndex = 0
    var scrollOffset = 0
    var source by mutableStateOf(VideoSources.byId(Repo.settings.value.lastVideoSource) ?: VideoSources.all.first()); private set
    /** 0 = latest, 1 = popular, 2 = search */
    var mode by mutableStateOf(0); private set
    var query by mutableStateOf(SearchQuery()); private set
    var genres by mutableStateOf<List<Tag>>(emptyList()); private set

    val paged = VideoPaged(viewModelScope) { page ->
        when (mode) {
            0 -> source.latest(page)
            1 -> source.popular(page)
            else -> source.search(query, page)
        }
    }

    /** Recommended for you (every site, from what you watch and favourite); [recsLoading] while it searches. */
    var recs by mutableStateOf(VideoRecommender.cached()); private set
    var recsLoading by mutableStateOf(false); private set

    init { paged.reset(); loadGenres(); loadRecs() }

    fun loadRecs(force: Boolean = false) {
        if (recsLoading) return
        recsLoading = true
        viewModelScope.launch {
            recs = runCatching { VideoRecommender.load(force) }.getOrDefault(recs)
            recsLoading = false
        }
    }

    private fun loadGenres() {
        val s = source
        viewModelScope.launch { genres = runCatching { s.genres() }.getOrDefault(emptyList()).filter { !VideoSafety.badTag(it.label) } }
    }

    fun pick(s: VideoSource) {
        if (s.id == source.id) return
        source = s
        Repo.updateSettings { it.copy(lastVideoSource = s.id) }
        query = SearchQuery(); mode = 0
        loadGenres(); paged.reset()
    }

    fun switchMode(m: Int) { if (m != mode) { mode = m; paged.reset() } }

    fun search(q: SearchQuery) {
        query = q
        mode = if (q.isEmpty) 0 else 2
        paged.reset()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VideosScreen(nav: Nav) {
    val vm = VideosKeep.vm
    val watch by VideoRepo.watch.collectAsState()
    val all = remember(watch) { VideoRepo.continueList() }
    // the open site's own shows get a row of their own ("Continue on Anikoto"); the mixed row has the other sites'
    val (here, cont) = remember(all, vm.source.id) { all.partition { it.ref.source == vm.source.id } }
    val favsNow by VideoRepo.favs.collectAsState()
    val savedNow = Repo.settings.collectAsState().value.saved
    // what you watched / favourited since leaves the row at once
    val recs = remember(watch, favsNow, vm.recs) { VideoRecommender.fresh(vm.recs) }
    var text by remember { mutableStateOf(vm.query.text) }
    // the box's focus, kept a moment after it goes: a click on a suggestion takes the focus first, and the list
    // must still be there when the click lands (it used to vanish under the mouse and nothing was picked)
    var focusNow by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focusNow) { if (focusNow) focused = true else { kotlinx.coroutines.delay(350); focused = false } }
    var showGenres by remember { mutableStateOf(false) }
    val grid = remember { androidx.compose.foundation.lazy.grid.LazyGridState(vm.scrollIndex, vm.scrollOffset) }
    LaunchedEffect(grid) { snapshotFlow { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }.collect { (i, o) -> vm.scrollIndex = i; vm.scrollOffset = o } }

    val word = text.substringAfterLast(' ')
    val suggestions = remember(word, vm.genres, focused, vm.query) {
        if (!focused || word.trim().length < 2) emptyList()
        else rankTags(word, vm.genres.filter { g -> g.label.contains(word.trim(), true) && vm.query.include.none { it.id == g.id } }).take(6)
    }

    LaunchedEffect(grid) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collectLatest { last ->
            if (last >= vm.paged.items.size - 6) vm.paged.more()
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(start = 16.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Videos", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = Mc.Text, modifier = Modifier.weight(1f))
            IconButton(onClick = { nav.web(vm.source.baseUrl) }) { Icon(Icons.Rounded.PlayArrow, "Open site", tint = Mc.Text3) }
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                placeholder = { Text("Search ${vm.source.name}") },
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Mc.Text3) },
                trailingIcon = { if (text.isNotEmpty()) IconButton(onClick = { text = ""; vm.search(vm.query.copy(text = "")) }) { Icon(Icons.Rounded.Close, "Clear", tint = Mc.Text3) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.search(vm.query.copy(text = text.trim())) }),
                modifier = Modifier.weight(1f).heightIn(min = 50.dp).onFocusChanged { focusNow = it.isFocused },
                shape = RoundedCornerShape(10.dp),
                colors = TextFieldDefaults.colors(focusedContainerColor = Mc.Card, unfocusedContainerColor = Mc.Card, focusedIndicatorColor = Mc.Bg, unfocusedIndicatorColor = Mc.Bg),
            )
            val active = vm.query.include.size + vm.query.exclude.size
            Box {
                IconButton(onClick = { showGenres = true }) { Icon(Icons.Rounded.Tune, "Genres", tint = if (active > 0) Mc.Blue else Mc.Text2) }
                if (active > 0) Text(active.toString(), color = Mc.Bg, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).clip(CircleShape).background(Mc.Blue).padding(horizontal = 5.dp))
            }
        }
        if (suggestions.isNotEmpty()) TagSuggestions(suggestions) { t ->
            val rest = text.dropLast(word.length).trimEnd()
            text = rest
            vm.search(vm.query.copy(text = rest, include = (vm.query.include + t).distinctBy { it.id }))
        }
        // sources (the row keeps the picked one in view: there are more sites than fit)
        val pills = rememberLazyListState()
        LaunchedEffect(vm.source.id) {
            val i = VideoSources.all.filter { VideoSources.category(it) == VideoSources.category(vm.source) }.indexOfFirst { it.id == vm.source.id }
            if (i >= 0) pills.animateScrollToItem((i - 1).coerceAtLeast(0))
        }
        // the kinds of site, then the sites of the kind picked
        var kind by remember { mutableStateOf(VideoSources.category(vm.source)) }
        LaunchedEffect(vm.source.id) { kind = VideoSources.category(vm.source) }
        // sideways scroll: five groups are wider than a phone (a squeezed label wrapped letter by letter and left a tall gap)
        val kinds = androidx.compose.foundation.rememberScrollState()
        // the picked group stays in view (the later ones sit past the right edge on a phone)
        LaunchedEffect(kind) { val i = VideoSources.categories.indexOf(kind); kinds.animateScrollTo(if (i >= 3) kinds.maxValue else if (i <= 1) 0 else kinds.maxValue / 2) }
        Row(Modifier.horizontalScroll(kinds).padding(start = 12.dp, end = 12.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VideoSources.categories.forEach { c ->
                val on = c == kind
                Text(c, color = if (on) Mc.Text else Mc.Text3, fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1, softWrap = false,
                    modifier = Modifier.clip(RoundedCornerShape(7.dp)).background(if (on) Mc.Card2 else Color.Transparent).clickable { kind = c }.padding(horizontal = 11.dp, vertical = 6.dp))
            }
        }
        val ofKind = remember(kind) { VideoSources.all.filter { VideoSources.category(it) == kind } }
        LazyRow(state = pills, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ofKind, key = { it.id }) { s ->
                val on = s.id == vm.source.id
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(if (on) Color(s.color).copy(alpha = 0.22f) else Mc.Card)
                        .clickable { vm.pick(s); text = "" }.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Color(s.color)))
                    Spacer(Modifier.width(8.dp))
                    Text(s.name, color = if (on) Mc.Text else Mc.Text2, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FilterPill("Latest", vm.mode == 0) { vm.switchMode(0) } }
            item { FilterPill("Popular", vm.mode == 1) { vm.switchMode(1) } }
            if (vm.mode == 2) item { FilterPill("Results", true) {} }
            // keep this studio / search for later (Library › Saved)
            if (!vm.query.isEmpty) item {
                val entry = com.yoruc.mangacracker.core.Saved.of(vm.source.id, true, vm.query)
                val on = savedNow.any { it.key == entry.key }
                FilterPill(if (on) "★ Saved" else "☆ Save", on) { Notes.show(if (Repo.toggleSaved(entry)) "Saved: find it in Library › Saved" else "Removed from Saved") }
            }
            items(vm.query.include, key = { "i" + it.id }) { t -> FilterPill("✓ ${t.label}", true) { vm.search(vm.query.copy(include = vm.query.include - t)) } }
            items(vm.query.exclude, key = { "e" + it.id }) { t -> FilterPill("✕ ${t.label}", false) { vm.search(vm.query.copy(exclude = vm.query.exclude - t)) } }
        }
        LazyVerticalGrid(
            state = grid,
            columns = GridCells.Adaptive(170.dp),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (here.isNotEmpty() && vm.mode != 2) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Text("Continue on ${vm.source.name}", color = Mc.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(here, key = { it.ref.key }) { w -> ContinueCard(w, onSeries = { nav.videoSeries(w.ref) }) { nav.player(w.ref) } }
                        }
                    }
                }
            }
            if (cont.isNotEmpty() && vm.mode != 2) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Text(if (here.isEmpty()) "Continue watching" else "Continue watching on other sites", color = Mc.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(cont, key = { it.ref.key }) { w -> ContinueCard(w, onSeries = { nav.videoSeries(w.ref) }) { nav.player(w.ref) } }
                        }
                    }
                }
            }
            // from what you watch and favourite, on every site (VideoRecommender)
            if (recs.isNotEmpty() && vm.mode != 2) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)) {
                            Text("Recommended for you", color = Mc.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                            Text(if (vm.recsLoading) "Finding…" else "Refresh", color = Mc.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = !vm.recsLoading) { vm.loadRecs(true) }.padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(recs, key = { it.key }) { v -> RecCard(v, onSeries = { nav.videoSeries(v) }) { nav.player(v) } }
                        }
                    }
                }
            }
            if ((here.isNotEmpty() || cont.isNotEmpty() || recs.isNotEmpty()) && vm.mode != 2) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(if (vm.mode == 1) "Popular on ${vm.source.name}" else "New on ${vm.source.name}", color = Mc.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
                }
            }
            items(vm.paged.items, key = { it.key }) { v -> VideoCard(v, watch[v.key], onSeries = { nav.videoSeries(v) }) { nav.player(v) } }
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    vm.paged.error != null -> ErrorBox(vm.paged.error!!, onRetry = { vm.paged.more() }, onOpenWeb = { nav.web(it) })
                    vm.paged.loading -> Loading(Modifier.height(120.dp))
                    vm.paged.items.isEmpty() -> EmptyBox("Nothing found", "Try other words or fewer genres.")
                    !vm.paged.hasNext -> Text("· end ·", color = Mc.Text3, modifier = Modifier.fillMaxWidth().padding(16.dp), textAlign = TextAlign.Center)
                }
            }
        }
    }

    if (showGenres) {
        ModalBottomSheet(onDismissRequest = { showGenres = false }, containerColor = Mc.Card) {
            val inc = remember { mutableStateListOf<Tag>().apply { addAll(vm.query.include) } }
            val exc = remember { mutableStateListOf<Tag>().apply { addAll(vm.query.exclude) } }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 620.dp).navigationBarsPadding(), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp)) {
                item {
                    Text("Genres", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Mc.Text)
                    Text("Tap once to include, twice to exclude", color = Mc.Text3, fontSize = 12.5.sp)
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        vm.genres.forEach { g ->
                            val st = when { inc.any { it.id == g.id } -> 1; exc.any { it.id == g.id } -> -1; else -> 0 }
                            TagChip(g.label, st) {
                                when (st) {
                                    1 -> { inc.removeAll { it.id == g.id }; exc.add(g) }
                                    -1 -> exc.removeAll { it.id == g.id }
                                    else -> inc.add(g)
                                }
                            }
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { showGenres = false; vm.search(vm.query.copy(include = emptyList(), exclude = emptyList())) }, modifier = Modifier.weight(1f)) { Text("Clear") }
                        Button(onClick = { showGenres = false; vm.search(vm.query.copy(include = inc.toList(), exclude = exc.toList())) },
                            modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Mc.Blue)) { Text("Apply") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Badge(text: String, modifier: Modifier, bg: Color = Color(0xCC000000)) {
    Text(text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
        modifier = modifier.padding(6.dp).clip(RoundedCornerShape(5.dp)).background(bg).padding(horizontal = 6.dp, vertical = 2.dp))
}

/** "Episodes" on a picture: a button of its own, so the whole list is one easy click (the picture itself plays). */
@Composable
fun AllPill(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.padding(6.dp).clip(RoundedCornerShape(7.dp)).background(Mc.Bg.copy(alpha = 0.90f)).clickable(onClick = onClick).padding(start = 7.dp, end = 9.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, null, tint = Mc.Blue, modifier = Modifier.size(15.dp))
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** A video in a grid. Long-press adds it to / removes it from the favourites (Library → Favourite videos). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun VideoCard(v: VideoRef, w: WatchState?, onSeries: (() -> Unit)? = null, heading: String? = null, onClick: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val favs by VideoRepo.favs.collectAsState()
    val fav = v.key in favs
    val hold = {
        val on = VideoRepo.toggleFav(v)
        android.widget.Toast.makeText(ctx, if (on) "Added to favourite videos" else "Removed from favourite videos", android.widget.Toast.LENGTH_SHORT).show()
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).tabClick { added(com.yoruc.mangacracker.core.Tabs.addVideo(v)) }.combinedClickable(onClick = onClick, onLongClick = hold)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Mc.Card)) {
            VideoCover(v, Modifier.fillMaxSize())
            if (v.lang.isNotEmpty()) Badge(v.lang, Modifier.align(Alignment.TopStart), when { v.lang == "EN" || v.lang.startsWith("SUB") -> Mc.Blue.copy(alpha = 0.9f); v.lang == "DUB" -> Mc.Pink.copy(alpha = 0.9f); else -> Color(0xCC000000) })
            if (fav) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).clip(CircleShape).background(Mc.Pink), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Favorite, "Favourite", tint = Color.White, modifier = Modifier.size(14.dp))
            }
            if (v.duration.isNotEmpty()) Badge(v.duration, Modifier.align(Alignment.BottomEnd))
            if (onSeries != null && !v.show) AllPill("Episodes", Modifier.align(Alignment.BottomStart), onSeries)
            if (w != null && w.percent > 0) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x55000000))) {
                    Box(Modifier.fillMaxWidth(w.percent / 100f).fillMaxHeight().background(Mc.Pink))
                }
            }
        }
        // everything under the picture opens the series page (every episode and language); the › stays visible on long names
        Column(Modifier.fillMaxWidth().then(if (onSeries != null) Modifier.clip(RoundedCornerShape(6.dp)).combinedClickable(onClick = onSeries, onLongClick = hold) else Modifier).padding(bottom = 4.dp)) {
            Row(Modifier.padding(start = 2.dp, top = 6.dp, end = 2.dp), verticalAlignment = Alignment.Top) {
                Text(heading ?: v.cardName, color = Mc.Text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (onSeries != null) Text(" ›", color = Mc.Blue, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            val sub = listOfNotNull(v.cardMaker.ifEmpty { null }?.takeIf { heading == null }, v.episode.ifEmpty { null }?.takeIf { heading == null }?.let { "Episode $it" }, v.views.ifEmpty { null }?.let { "$it views" }).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, color = Mc.Text3, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 2.dp))
        }
    }
}

/** A recommended video or show: the picture plays it (a show opens its episodes), the name opens the show. */
@Composable
private fun RecCard(v: VideoRef, onSeries: () -> Unit, onClick: () -> Unit) {
    Column(Modifier.width(220.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Mc.Card).tabClick { added(com.yoruc.mangacracker.core.Tabs.addVideo(v)) }.clickable(onClick = onClick)) {
            VideoCover(v, Modifier.fillMaxSize())
            if (v.lang.isNotEmpty()) Badge(v.lang, Modifier.align(Alignment.TopStart), when { v.lang == "EN" || v.lang.startsWith("SUB") -> Mc.Blue.copy(alpha = 0.9f); v.lang == "DUB" -> Mc.Pink.copy(alpha = 0.9f); else -> Color(0xCC000000) })
            if (v.duration.isNotEmpty()) Badge(v.duration, Modifier.align(Alignment.BottomEnd))
            if (!v.show) AllPill("Episodes", Modifier.align(Alignment.BottomStart), onSeries)
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(onClick = onSeries).padding(bottom = 4.dp)) {
            Text(v.cardName, color = Mc.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 2.dp, top = 6.dp))
            Text(listOfNotNull(VideoSources.byId(v.source)?.name, v.episode.ifEmpty { null }?.takeIf { !v.show }?.let { "Episode $it" }).joinToString(" · "),
                color = Mc.Text3, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(start = 2.dp))
        }
    }
}

@Composable
private fun ContinueCard(w: WatchState, onSeries: () -> Unit, onClick: () -> Unit) {
    // the picture plays the episode; the name below opens every episode of the show
    Column(Modifier.width(220.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Mc.Card).tabClick { added(com.yoruc.mangacracker.core.Tabs.addVideo(w.ref)) }.clickable(onClick = onClick)) {
            VideoCover(w.ref, Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.Center).size(42.dp).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, null, tint = Color.White)
            }
            Badge(com.yoruc.mangacracker.video.clock((w.durationMs - w.positionMs) / 1000) + " left", Modifier.align(Alignment.BottomEnd))
            AllPill("Episodes", Modifier.align(Alignment.BottomStart).padding(bottom = 2.dp), onSeries)
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x55000000))) {
                Box(Modifier.fillMaxWidth(w.percent / 100f).fillMaxHeight().background(Mc.Pink))
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(onClick = onSeries).padding(bottom = 4.dp)) {
            Text(w.ref.cardName, color = Mc.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 2.dp, top = 6.dp))
            Text(listOfNotNull(w.ref.episode.ifEmpty { null }?.let { "Episode $it" }, VideoSources.byId(w.ref.source)?.name).joinToString(" · "),
                color = Mc.Text3, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(start = 2.dp))
        }
    }
}
