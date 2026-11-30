package com.daniviaworld.daniviaflix

import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val hm = SimpleDateFormat("HH:mm", Locale.getDefault())

private fun hhmm(ms: Long): String = hm.format(Date(ms))

private fun progressOf(p: Program, now: Long): Float {
    val d = p.endMs - p.startMs
    return if (d <= 0) 0f else ((now - p.startMs).toFloat() / d).coerceIn(0f, 1f)
}

private fun digitOf(k: Key): String? = when (k) {
    Key.Zero, Key.NumPad0 -> "0"
    Key.One, Key.NumPad1 -> "1"
    Key.Two, Key.NumPad2 -> "2"
    Key.Three, Key.NumPad3 -> "3"
    Key.Four, Key.NumPad4 -> "4"
    Key.Five, Key.NumPad5 -> "5"
    Key.Six, Key.NumPad6 -> "6"
    Key.Seven, Key.NumPad7 -> "7"
    Key.Eight, Key.NumPad8 -> "8"
    Key.Nine, Key.NumPad9 -> "9"
    else -> null
}

/** Reproduce un canal en directo a pantalla completa, sin controles de vídeo. */
@Composable
private fun LivePlayer(client: EmbyClient, ch: Channel, modifier: Modifier) {
    val ctx = LocalContext.current
    var plan by remember { mutableStateOf<PlayPlan?>(null) }
    var force by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var buffering by remember { mutableStateOf(true) }
    val direct = ch.url != null
    var useAlt by remember { mutableStateOf(false) }

    LaunchedEffect(force, useAlt) {
        plan = null
        error = null
        try {
            plan = if (direct) {
                PlayPlan(if (useAlt) (ch.alt ?: ch.url!!) else ch.url!!, "DirectPlay", "", "", 0L, emptyList())
            } else {
                client.planPlayback(ch.asItem(), 0L, force, Prefs.quality(ctx), live = !ch.vod)
            }
        } catch (e: Exception) {
            error = friendlyError(e)
        }
    }

    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val p = plan
        if (p != null) {
            val exo = remember(p) {
                val http = DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setDefaultRequestProperties(if (direct) emptyMap() else mapOf("X-Emby-Token" to (client.session?.token ?: "")))
                ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setEnableDecoderFallback(true))
                    .setMediaSourceFactory(DefaultMediaSourceFactory(http))
                    .build()
                    .apply {
                        setMediaItem(MediaItem.fromUri(p.url))
                        playWhenReady = true
                        prepare()
                    }
            }
            DisposableEffect(exo) {
                val listener = object : Player.Listener {
                    override fun onPlayerError(e: PlaybackException) {
                        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                            exo.seekToDefaultPosition()
                            exo.prepare()
                        } else if (direct) {
                            if (!useAlt && ch.alt != null) useAlt = true else error = "Este canal no está disponible ahora mismo."
                        } else if (!force) {
                            force = true // reintenta dejando que el servidor adapte el canal
                        } else {
                            error = "Este canal no está disponible ahora mismo."
                        }
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        buffering = state == Player.STATE_BUFFERING
                    }
                }
                exo.addListener(listener)
                if (!direct) CoroutineScope(Dispatchers.IO).launch { client.report("start", p, ch.id, 0L, false) }
                onDispose {
                    exo.removeListener(listener)
                    exo.release()
                    if (!direct) CoroutineScope(Dispatchers.IO).launch { client.report("stop", p, ch.id, 0L, false) }
                }
            }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    PlayerView(c).apply {
                        player = exo
                        useController = false
                        keepScreenOn = true
                    }
                },
            )
        }
        val err = error
        if (err != null) {
            Text(err, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp))
        } else if (p == null || buffering) {
            CircularProgressIndicator(color = Amber)
        }
    }
}

@Composable
private fun ChannelRow(
    client: EmbyClient,
    ch: Channel,
    current: Boolean,
    now: Long,
    modifier: Modifier,
    onFocus: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .clickable(onClick = onClick)
            .clip(shape)
            .focusRing(focused, shape)
            .background(if (focused) Color(0x33FFFFFF) else if (current) Color(0x26FFB547) else Color(0x0FFFFFFF))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(ch.number, color = if (current) Amber else TextMuted, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(38.dp))
        Box(Modifier.size(width = 58.dp, height = 40.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xF2FFFFFF))) {
            val logo = client.logo(ch, 120)
            if (logo != null) {
                AsyncImage(model = logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(4.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(ch.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val np = ch.now
            if (np != null && np.endMs > now) {
                Text(np.name, fontSize = 12.sp, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(
                    progress = { progressOf(np, now) },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp),
                    color = Amber, trackColor = Color(0x33FFFFFF),
                )
            }
        }
    }
}

/** Modo TV: canal en directo a pantalla completa, zapping con el mando, lista de canales y programación. */
@Composable
fun TvScreen(client: EmbyClient, onExit: () -> Unit) {
    val ctx = LocalContext.current
    var channels by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var idx by remember { mutableStateOf(0) }
    var overlay by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf(false) }
    var digits by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    var mode by remember { mutableStateOf(0) } // 0 grupos · 1 canales del grupo · 2 reproduciendo
    var group by remember { mutableStateOf("") }
    var diag by remember { mutableStateOf<String?>(null) }
    var showIptv by remember { mutableStateOf(false) }
    var browseId by remember { mutableStateOf<String?>(null) }
    var progs by remember { mutableStateOf<Pair<String, List<Program>>?>(null) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(20_000)
            value = System.currentTimeMillis()
        }
    }
    val rootFocus = remember { FocusRequester() }
    val rowFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()

    // Pantalla completa horizontal.
    DisposableEffect(Unit) {
        val act = ctx.findActivity()
        act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val ctrl = act?.let { WindowCompat.getInsetsController(it.window, it.window.decorView) }
        ctrl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctrl?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            ctrl?.show(WindowInsetsCompat.Type.systemBars())
            act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(reload) {
        loaded = false
        error = null
        val emby = try {
            client.channels()
        } catch (e: Exception) {
            error = friendlyError(e)
            emptyList()
        }
        val lib = try {
            client.libraryChannels(client.views().filter { isTvView(it) })
        } catch (e: Exception) {
            emptyList()
        }
        val extra = Iptv.cached(ctx).filter { it.kind == "live" }
        channels = (emby + lib + extra).mapIndexed { i, c ->
            c.copy(number = c.number.ifBlank { (i + 1).toString() }, group = c.group.ifBlank { "Otros" })
        }
        idx = 0
        if (channels.isEmpty()) diag = try { client.liveDiag() } catch (e: Exception) { null }
        loaded = true
    }

    val list = if (group.isEmpty()) channels else channels.filter { it.group == group }
    val groups = remember(channels) { channels.groupBy { it.group }.map { it.key to it.value.size } }
    val cur = list.getOrNull(idx)
    val shownId = if (overlay) (browseId ?: cur?.id) else cur?.id

    // Al cambiar de canal: se recuerda, se enseña el cartel un momento y se oculta.
    LaunchedEffect(cur?.id, mode) {
        val c = cur ?: return@LaunchedEffect
        if (mode != 2) return@LaunchedEffect
        Prefs.setLastChannel(ctx, c.id)
        banner = true
        delay(5000)
        banner = false
    }
    // Programación del canal que se está viendo (o del que estás explorando en la lista).
    LaunchedEffect(shownId) {
        val id = shownId ?: return@LaunchedEffect
        if (channels.firstOrNull { it.id == id }?.hasEpg == false) {
            progs = id to emptyList()
            return@LaunchedEffect
        }
        delay(250)
        val l = try {
            client.programs(id)
        } catch (e: Exception) {
            emptyList()
        }
        progs = id to l
    }
    // Número tecleado con el mando: salta al canal con ese número.
    LaunchedEffect(digits) {
        if (digits.isEmpty()) return@LaunchedEffect
        delay(1500)
        val n = digits
        digits = ""
        val i = list.indexOfFirst { it.number == n }
        if (i >= 0) idx = i
    }
    // El foco va a la lista al abrirla y vuelve al vídeo al cerrarla.
    LaunchedEffect(overlay, loaded, mode) {
        if (!loaded || list.isEmpty() || mode != 2) return@LaunchedEffect
        if (overlay) {
            listState.scrollToItem((idx - 3).coerceAtLeast(0))
            delay(80)
            try {
                rowFocus.requestFocus()
            } catch (e: Exception) {
                // la fila aún no existe
            }
        } else {
            try {
                rootFocus.requestFocus()
            } catch (e: Exception) {
                // sin foco todavía
            }
        }
    }

    BackHandler(enabled = mode == 1) { mode = 0 }
    BackHandler(enabled = mode == 2 && !overlay) { mode = 1 }
    BackHandler(enabled = overlay) { overlay = false }

    fun zap(delta: Int) {
        if (list.isEmpty()) return
        idx = (idx + delta + list.size) % list.size
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown || overlay || mode != 2 || channels.isEmpty()) return@onKeyEvent false
                val d = digitOf(e.key)
                when {
                    d != null -> {
                        if (digits.length < 4) digits += d
                        true
                    }
                    e.key == Key.DirectionUp || e.key == Key.ChannelUp -> {
                        zap(+1)
                        true
                    }
                    e.key == Key.DirectionDown || e.key == Key.ChannelDown -> {
                        zap(-1)
                        true
                    }
                    e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter ||
                        e.key == Key.DirectionLeft || e.key == Key.DirectionRight -> {
                        overlay = true
                        true
                    }
                    else -> false
                }
            }
            .then(if (mode == 2) Modifier.focusRequester(rootFocus).focusable() else Modifier)
            .pointerInput(mode) { detectTapGestures { if (mode == 2) overlay = !overlay } }
    ) {
        if (showIptv) IptvDialog(onClose = { showIptv = false }, onChanged = { reload++ })
        val wide = maxWidth > 700.dp
        val panelW = if (maxWidth > 1000.dp) 460.dp else if (wide) 360.dp else 300.dp

        if (loaded && channels.isNotEmpty() && mode == 0) {
            GroupsScreen(groups, channels.size, onAdd = { showIptv = true }) { g ->
                group = g
                idx = 0
                mode = 1
            }
        } else if (loaded && channels.isNotEmpty() && mode == 1) {
            ChannelsGrid(client, group.ifEmpty { "Todos los canales" }, list, idx, now) { i ->
                idx = i
                overlay = false
                mode = 2
            }
        } else if (cur != null) {
            androidx.compose.runtime.key(cur.id) { LivePlayer(client, cur, Modifier.fillMaxSize()) }
        } else if (!loaded) {
            CircularProgressIndicator(color = Amber, modifier = Modifier.align(Alignment.Center))
        } else {
            Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Aún no tienes canales.\nAñade una lista M3U o Xtream Codes.",
                    color = Color.White, textAlign = TextAlign.Center,
                )
                diag?.let { Text("\nDiagnóstico Emby:\n$it", color = TextMuted, fontSize = 12.sp, textAlign = TextAlign.Center) }
                Spacer(Modifier.height(16.dp))
                androidx.compose.material3.Button(onClick = { showIptv = true }) { Text("Añadir canales") }
                androidx.compose.material3.OutlinedButton(onClick = onExit) { Text("Volver") }
            }
        }

        // Cartel del canal (al cambiar).
        if (cur != null && mode == 2 && banner && !overlay) {
            val list = progs?.takeIf { it.first == cur.id }?.second.orEmpty()
            val nowP = list.firstOrNull { now in it.startMs until it.endMs } ?: cur.now
            val nextP = list.firstOrNull { nowP != null && it.startMs >= nowP.endMs }
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(width = 84.dp, height = 58.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xF2FFFFFF))) {
                    val logo = client.logo(cur, 160)
                    if (logo != null) {
                        AsyncImage(model = logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(6.dp))
                    }
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text("${cur.number}  ${cur.name}", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                    if (nowP != null) {
                        Text("${hhmm(nowP.startMs)}  ${nowP.name}", fontSize = 15.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        LinearProgressIndicator(
                            progress = { progressOf(nowP, now) },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).height(3.dp),
                            color = Amber, trackColor = Color(0x44FFFFFF),
                        )
                    }
                    if (nextP != null) {
                        Text("A continuación · ${hhmm(nextP.startMs)}  ${nextP.name}", fontSize = 13.sp, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        // Número que se está tecleando.
        if (digits.isNotEmpty()) {
            Text(
                digits, fontSize = 64.sp, fontWeight = FontWeight.ExtraBold, color = Color.White,
                modifier = Modifier.align(Alignment.TopEnd).padding(32.dp),
            )
        }

        // Lista de canales + programación.
        if (overlay && mode == 2 && list.isNotEmpty()) {
            Row(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xF20B0B14), Color(0xCC0B0B14), Color(0x330B0B14))))) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.width(panelW).fillMaxHeight(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item {
                        androidx.compose.material3.OutlinedButton(
                            onClick = { overlay = false; mode = 1 }, modifier = Modifier.fillMaxWidth(),
                        ) { Text("Volver a los canales") }
                    }
                    items(list.size, key = { list[it].id }) { i ->
                        val ch = list[i]
                        ChannelRow(
                            client, ch, i == idx, now,
                            if (i == idx) Modifier.focusRequester(rowFocus) else Modifier,
                            onFocus = { browseId = ch.id },
                        ) {
                            idx = i
                            overlay = false
                        }
                    }
                }
                if (wide) {
                    val shown = list.firstOrNull { it.id == shownId } ?: cur
                    val list = progs?.takeIf { it.first == shown?.id }?.second.orEmpty()
                    Column(Modifier.weight(1f).fillMaxHeight().padding(32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (shown != null) {
                            Text("${shown.number}  ${shown.name}", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            if (list.isEmpty()) {
                                Text("Sin información de programación.", color = TextMuted, fontSize = 14.sp)
                            }
                            list.take(7).forEach { p ->
                                val isNow = now in p.startMs until p.endMs
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(hhmm(p.startMs), color = if (isNow) Amber else TextMuted, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(58.dp))
                                    Text(p.name, color = if (isNow) Color.White else Color(0xFFC9C9D8), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (isNow) {
                                    LinearProgressIndicator(
                                        progress = { progressOf(p, now) },
                                        modifier = Modifier.fillMaxWidth().height(3.dp),
                                        color = Amber, trackColor = Color(0x33FFFFFF),
                                    )
                                    if (p.overview.isNotBlank()) {
                                        Text(p.overview, color = Color(0xFFE6E6F0), fontSize = 13.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val groupColors = listOf(
    Color(0xFF5B21B6) to Color(0xFF1D4ED8), Color(0xFFB45309) to Color(0xFFBE123C),
    Color(0xFF0F766E) to Color(0xFF0E7490), Color(0xFFBE123C) to Color(0xFF6D28D9),
    Color(0xFF15803D) to Color(0xFF0E7490), Color(0xFFC2410C) to Color(0xFFA16207),
)

@Composable
internal fun rememberViewMode(): androidx.compose.runtime.MutableState<String> {
    val ctx = LocalContext.current
    return remember { mutableStateOf(Prefs.viewMode(ctx)) }
}

/** Selector de cómo se ve la lista: póster, miniatura o lista. */
@Composable
internal fun ModeChips(mode: androidx.compose.runtime.MutableState<String>) {
    val ctx = LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf("poster" to "Póster", "thumb" to "Miniatura", "list" to "Lista").forEach { (k, label) ->
            androidx.compose.material3.FilterChip(
                selected = mode.value == k,
                onClick = {
                    mode.value = k
                    Prefs.setViewMode(ctx, k)
                },
                label = { Text(label) },
            )
        }
    }
}

@Composable
private fun GroupCard(
    name: String, count: Int, unit: String, colors: Pair<Color, Color>, h: androidx.compose.ui.unit.Dp,
    modifier: Modifier, onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier
            .fillMaxWidth()
            .height(h)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .clip(shape)
            .focusRing(focused, shape)
            .background(Brush.linearGradient(listOf(colors.first, colors.second))),
        contentAlignment = Alignment.BottomStart,
    ) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))))
        Column(Modifier.padding(14.dp)) {
            Text(name, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("$count $unit", fontSize = 12.sp, color = Color(0xE6FFFFFF))
        }
    }
}

@Composable
private fun GroupRow(name: String, count: Int, unit: String, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .clip(shape)
            .focusRing(focused, shape)
            .background(if (focused) Color(0x33FFFFFF) else Color(0x14FFFFFF))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text("$count $unit", fontSize = 13.sp, color = TextMuted)
    }
}

/** Primera pantalla de TV: los grupos de canales (carpetas de Emby, categorías Xtream, group-title de M3U). */
@Composable
internal fun GroupsScreen(
    groups: List<Pair<String, Int>>, total: Int, onAdd: () -> Unit,
    title: String = "Danivia TV", subtitle: String = "TV en directo · elige un grupo de canales", unit: String = "canales",
    onPick: (String) -> Unit,
) {
    val first = remember { FocusRequester() }
    val mode = rememberViewMode()
    LaunchedEffect(Unit) {
        delay(120)
        try {
            first.requestFocus()
        } catch (e: Exception) {
            // aún sin foco
        }
    }
    val all = listOf("" to total) + groups
    Column(Modifier.fillMaxSize().background(Bg).padding(horizontal = 48.dp, vertical = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                Text(subtitle, color = TextMuted, fontSize = 15.sp)
            }
            ModeChips(mode)
            Spacer(Modifier.width(12.dp))
            androidx.compose.material3.OutlinedButton(onClick = onAdd) { Text("Añadir o quitar listas") }
        }
        Spacer(Modifier.height(18.dp))
        if (mode.value == "list") {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(all.size) { i ->
                    val (g, n) = all[i]
                    GroupRow(if (g.isEmpty()) "Todos" else g, n, unit, if (i == 0) Modifier.focusRequester(first) else Modifier) { onPick(g) }
                }
            }
        } else {
            val thumb = mode.value == "thumb"
            LazyVerticalGrid(
                columns = GridCells.Adaptive(if (thumb) 150.dp else 230.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(all.size) { i ->
                    val (g, n) = all[i]
                    GroupCard(
                        if (g.isEmpty()) "Todos" else g, n, unit, groupColors[i % groupColors.size], if (thumb) 78.dp else 124.dp,
                        if (i == 0) Modifier.focusRequester(first) else Modifier,
                    ) { onPick(g) }
                }
            }
        }
    }
}

@Composable
private fun ChannelTile(client: EmbyClient, ch: Channel, now: Long, compact: Boolean, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .clip(shape)
            .focusRing(focused, shape)
            .background(if (focused) Color(0x33FFFFFF) else Color(0x14FFFFFF))
            .padding(if (compact) 6.dp else 10.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().height(if (compact) 44.dp else 70.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xF2FFFFFF)),
            contentAlignment = Alignment.Center,
        ) {
            val logo = client.logo(ch, 200)
            if (logo != null) {
                AsyncImage(model = logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(6.dp))
            } else {
                Text(ch.name.take(2).uppercase(), color = Color(0xFF333344), fontWeight = FontWeight.Bold, fontSize = 22.sp)
            }
        }
        Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
        Text(ch.name, fontSize = if (compact) 11.sp else 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val np = ch.now
        if (!compact && np != null && np.endMs > now) {
            Text(np.name, fontSize = 12.sp, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Canales del grupo elegido: tú eliges cuál abrir y cómo verlos. */
@Composable
private fun ChannelsGrid(client: EmbyClient, title: String, list: List<Channel>, current: Int, now: Long, onPick: (Int) -> Unit) {
    val gstate = rememberLazyGridState()
    val lstate = rememberLazyListState()
    val req = remember { FocusRequester() }
    val mode = rememberViewMode()
    LaunchedEffect(Unit) {
        val at = current.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        if (mode.value == "list") lstate.scrollToItem(at) else gstate.scrollToItem(at)
        delay(120)
        try {
            req.requestFocus()
        } catch (e: Exception) {
            // aún sin foco
        }
    }
    Column(Modifier.fillMaxSize().background(Bg).padding(horizontal = 48.dp, vertical = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${list.size} canales · Atrás para volver a los grupos", color = TextMuted, fontSize = 14.sp)
            }
            ModeChips(mode)
        }
        Spacer(Modifier.height(14.dp))
        if (mode.value == "list") {
            LazyColumn(state = lstate, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(list.size, key = { list[it].id }) { i ->
                    ChannelRow(
                        client, list[i], i == current, now,
                        if (i == current) Modifier.focusRequester(req) else Modifier,
                        onFocus = {},
                    ) { onPick(i) }
                }
            }
        } else {
            val compact = mode.value == "thumb"
            LazyVerticalGrid(
                columns = GridCells.Adaptive(if (compact) 120.dp else 180.dp),
                state = gstate,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(list.size, key = { list[it].id }) { i ->
                    ChannelTile(client, list[i], now, compact, if (i == current) Modifier.focusRequester(req) else Modifier) { onPick(i) }
                }
            }
        }
    }
}
