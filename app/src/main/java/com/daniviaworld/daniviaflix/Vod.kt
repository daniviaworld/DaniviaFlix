package com.daniviaworld.daniviaflix

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

/** Una película o una serie de tus listas. */
class VodShow(
    val name: String,
    val cover: String?,
    val group: String,
    val episodes: List<Channel>?, // series de M3U: ya traen sus episodios
    val ref: Channel?,            // película, o serie de Xtream (los episodios se piden al abrirla)
)

private val showRx = Regex("^(.*?)[\\s._-]*[Ss](\\d{1,2})\\s*[Ee](\\d{1,3})(.*)$")

private fun seasonOf(n: String) = showRx.find(n.trim())?.groupValues?.get(2)?.toIntOrNull() ?: 0

private fun episodeOf(n: String) = showRx.find(n.trim())?.groupValues?.get(3)?.toIntOrNull() ?: 0

/** Series de todas las listas: las de Xtream tal cual y las de M3U agrupando sus episodios por título. */
internal fun buildShows(l: List<Channel>): List<VodShow> {
    val out = ArrayList<VodShow>()
    for (c in l) {
        if (c.kind == "show") out.add(VodShow(c.name, c.logoUrl, c.group, null, c))
    }
    val m = LinkedHashMap<Pair<String, String>, ArrayList<Channel>>()
    for (c in l) {
        if (c.kind != "series") continue
        val show = showRx.find(c.name.trim())?.groupValues?.get(1)?.trim()?.ifEmpty { null } ?: c.name
        m.getOrPut(c.group to show) { ArrayList() }.add(c)
    }
    for ((k, v) in m) {
        val sorted = v.sortedWith(compareBy<Channel>({ seasonOf(it.name) }, { episodeOf(it.name) }))
        out.add(VodShow(k.second, v.firstNotNullOfOrNull { it.logoUrl }, k.first, sorted, null))
    }
    return out
}

internal fun buildMovies(l: List<Channel>): List<VodShow> =
    l.filter { it.kind == "movie" }.map { VodShow(it.name, it.logoUrl, it.group, null, it) }

@Composable
private fun KindCard(title: String, sub: String, c1: Color, c2: Color, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .clip(shape)
            .focusRing(focused, shape)
            .background(Brush.linearGradient(listOf(c1, c2))),
        contentAlignment = Alignment.BottomStart,
    ) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))))
        Column(Modifier.padding(18.dp)) {
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
            Text(sub, fontSize = 13.sp, color = Color(0xE6FFFFFF))
        }
    }
}

/** Al pulsar TV: eliges entre TV en directo, películas y series de tus listas. */
@Composable
fun TvHomeScreen(client: EmbyClient, onBack: () -> Unit, onLive: () -> Unit, onKind: (String) -> Unit) {
    val ctx = LocalContext.current
    val isTv = rememberIsTv()
    var all by remember { mutableStateOf<List<Channel>?>(null) }
    var embyLive by remember { mutableStateOf(0) }
    var reload by remember { mutableStateOf(0) }
    var showIptv by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }

    LaunchedEffect(reload) {
        val lib = try {
            client.libraryPreview(client.views().filter { isTvView(it) }, 1).first
        } catch (e: Exception) {
            0
        }
        val live = try {
            client.channelPreview().first
        } catch (e: Exception) {
            0
        }
        embyLive = lib + live
        all = Iptv.cached(ctx)
    }
    val l = all
    val movies = remember(l) { l?.count { it.kind == "movie" } ?: 0 }
    val shows = remember(l) { l?.let { buildShows(it).size } ?: 0 }
    val liveCount = embyLive + (l?.count { it.kind == "live" } ?: 0)
    LaunchedEffect(l) {
        if (l == null) return@LaunchedEffect
        delay(150)
        try {
            first.requestFocus()
        } catch (e: Exception) {
            // aún sin foco
        }
    }

    Column(Modifier.fillMaxSize().background(Bg)) {
        TopBar("Danivia TV", onBack)
        if (l == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Amber) }
        } else {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val cards = buildList {
                    add(Triple("TV en directo", if (liveCount > 0) "$liveCount canales" else "Canales", 0))
                    if (movies > 0) add(Triple("Películas", "$movies títulos", 1))
                    if (shows > 0) add(Triple("Series", "$shows series", 2))
                }
                val cols = listOf(
                    Color(0xFF0F766E) to Color(0xFF0E7490),
                    Color(0xFFB45309) to Color(0xFFBE123C),
                    Color(0xFF5B21B6) to Color(0xFF1D4ED8),
                )
                val act: (Int) -> Unit = { k ->
                    when (k) {
                        0 -> onLive()
                        1 -> onKind("movie")
                        else -> onKind("series")
                    }
                }
                if (isTv) {
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        cards.forEachIndexed { n, c ->
                            KindCard(
                                c.first, c.second, cols[c.third].first, cols[c.third].second,
                                Modifier.width(230.dp).height(170.dp).then(if (n == 0) Modifier.focusRequester(first) else Modifier),
                            ) { act(c.third) }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        cards.forEachIndexed { n, c ->
                            KindCard(
                                c.first, c.second, cols[c.third].first, cols[c.third].second,
                                Modifier.fillMaxWidth().height(110.dp).then(if (n == 0) Modifier.focusRequester(first) else Modifier),
                            ) { act(c.third) }
                        }
                    }
                }
                if (movies == 0 && shows == 0) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Añade una lista M3U o Xtream Codes para ver también películas y series.",
                        color = TextMuted, fontSize = 13.sp, textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(22.dp))
                OutlinedButton(onClick = { showIptv = true }) { Text("Añadir o quitar listas") }
            }
        }
    }
    if (showIptv) IptvDialog(onClose = { showIptv = false }, onChanged = { reload++ })
}

@Composable
private fun PosterTile(v: VodShow, compact: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .clip(shape)
            .focusRing(focused, shape)
            .background(if (focused) Color(0x33FFFFFF) else Color(0x14FFFFFF))
            .padding(6.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).background(Surface2),
            contentAlignment = Alignment.Center,
        ) {
            if (v.cover != null) {
                AsyncImage(model = v.cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(v.name.take(2).uppercase(), color = TextMuted, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(v.name, fontSize = if (compact) 10.sp else 12.sp, color = Color.White, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TitleRow(v: VodShow, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .clip(shape)
            .focusRing(focused, shape)
            .background(if (focused) Color(0x33FFFFFF) else Color(0x14FFFFFF))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(42.dp).height(60.dp).clip(RoundedCornerShape(6.dp)).background(Surface2), contentAlignment = Alignment.Center) {
            if (v.cover != null) {
                AsyncImage(model = v.cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(v.name, fontSize = 15.sp, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun EpisodeLine(name: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .clip(shape)
            .focusRing(focused, shape)
            .background(if (focused) Color(0x33FFFFFF) else Color(0x14FFFFFF))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, fontSize = 15.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Películas o series de tus listas: categorías → títulos → (episodios) → reproducir. */
@Composable
fun VodScreen(client: EmbyClient, kind: String, onBack: () -> Unit, onPlay: (Item) -> Unit) {
    val ctx = LocalContext.current
    val isTv = rememberIsTv()
    val isMovies = kind == "movie"
    var all by remember { mutableStateOf<List<Channel>?>(null) }
    var reload by remember { mutableStateOf(0) }
    var stage by remember { mutableStateOf(0) } // 0 categorías · 1 títulos · 2 episodios
    var group by remember { mutableStateOf("") }
    var show by remember { mutableStateOf<VodShow?>(null) }
    var eps by remember { mutableStateOf<List<Channel>?>(null) }
    var showIptv by remember { mutableStateOf(false) }

    LaunchedEffect(reload) { all = Iptv.cached(ctx) }
    val l = all
    val entries = remember(l) { if (l == null) emptyList() else if (isMovies) buildMovies(l) else buildShows(l) }
    val groups = remember(entries) { entries.groupBy { it.group }.map { it.key to it.value.size } }

    LaunchedEffect(show) {
        val s = show ?: return@LaunchedEffect
        val given = s.episodes
        if (given != null) {
            eps = given
        } else {
            eps = null
            val r = s.ref
            eps = if (r == null) emptyList() else try {
                Iptv.xtreamEpisodes(ctx, r)
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    BackHandler(enabled = stage > 0) { stage -= 1 }

    Box(Modifier.fillMaxSize().background(Bg)) {
        if (l == null) {
            CircularProgressIndicator(color = Amber, modifier = Modifier.align(Alignment.Center))
        } else if (entries.isEmpty()) {
            Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No hay ${if (isMovies) "películas" else "series"} en tus listas.", color = Color.White, textAlign = TextAlign.Center)
                Spacer(Modifier.height(14.dp))
                OutlinedButton(onClick = { showIptv = true }) { Text("Añadir o quitar listas") }
                OutlinedButton(onClick = onBack) { Text("Volver") }
            }
        } else if (stage == 0) {
            GroupsScreen(
                groups, entries.size, onAdd = { showIptv = true },
                title = if (isMovies) "Danivia TV · Películas" else "Danivia TV · Series",
                subtitle = "Elige una categoría",
                unit = if (isMovies) "películas" else "series",
            ) { g ->
                group = g
                stage = 1
            }
        } else if (stage == 1) {
            val visible = if (group.isEmpty()) entries else entries.filter { it.group == group }
            val mode = rememberViewMode()
            val pick: (VodShow) -> Unit = { v ->
                val r = v.ref
                if (r != null && r.kind == "movie") {
                    onPlay(r.asItem())
                } else {
                    show = v
                    eps = null
                    stage = 2
                }
            }
            Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            group.ifEmpty { "Todas" }, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = Color.White,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text("${visible.size} títulos · Atrás para volver a las categorías", color = TextMuted, fontSize = 14.sp)
                    }
                    ModeChips(mode)
                }
                Spacer(Modifier.height(14.dp))
                if (mode.value == "list") {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(visible.size) { i -> TitleRow(visible[i]) { pick(visible[i]) } }
                    }
                } else {
                    val compact = mode.value == "thumb"
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(if (compact) (if (isTv) 105.dp else 84.dp) else (if (isTv) 150.dp else 110.dp)),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        items(visible.size) { i -> PosterTile(visible[i], compact) { pick(visible[i]) } }
                    }
                }
            }
        } else {
            val s = show
            Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp)) {
                Text(s?.name ?: "", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Elige un episodio · Atrás para volver", color = TextMuted, fontSize = 14.sp)
                Spacer(Modifier.height(14.dp))
                val list = eps
                if (list == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Amber) }
                } else if (list.isEmpty()) {
                    Text("No se han encontrado episodios.", color = TextMuted)
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(list.size) { i ->
                            val c = list[i]
                            EpisodeLine(c.name) { onPlay(c.asItem()) }
                        }
                    }
                }
            }
        }
    }
    if (showIptv) IptvDialog(onClose = { showIptv = false }, onChanged = { reload++ })
}
