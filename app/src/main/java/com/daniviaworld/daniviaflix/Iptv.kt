package com.daniviaworld.daniviaflix

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** Una lista de canales añadida a mano: M3U (enlace) o Xtream Codes (servidor + usuario + contraseña). */
data class IptvSource(val id: String, val name: String, val kind: String, val url: String, val user: String, val pass: String)

object Iptv {
    private fun sp(c: Context) = c.getSharedPreferences("danivia", Context.MODE_PRIVATE)

    fun list(c: Context): List<IptvSource> {
        val raw = sp(c).getString("iptv", null) ?: return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                IptvSource(o.optString("id"), o.optString("name"), o.optString("kind"), o.optString("url"), o.optString("user"), o.optString("pass"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun save(c: Context, l: List<IptvSource>) {
        val a = JSONArray()
        l.forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("kind", it.kind).put("url", it.url).put("user", it.user).put("pass", it.pass))
        }
        sp(c).edit().putString("iptv", a.toString()).apply()
        invalidate()
    }

    @Volatile private var cache: List<Channel>? = null

    fun invalidate() {
        cache = null
    }

    /** Todos los elementos de todas las listas, guardados en memoria hasta que cambien las listas. */
    suspend fun cached(c: Context): List<Channel> {
        cache?.let { return it }
        val l = loadAll(c)
        cache = l
        return l
    }

    private fun fetch(url: String): String {
        val con = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        con.connectTimeout = 15000
        con.readTimeout = 60000
        con.instanceFollowRedirects = true
        con.setRequestProperty("User-Agent", "DaniviaFlix")
        return try {
            con.inputStream.bufferedReader().use { it.readText() }
        } finally {
            con.disconnect()
        }
    }

    private fun attr(line: String, key: String): String? =
        Regex(key + "=\"([^\"]*)\"").find(line)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }

    private fun http(s: String?): String? = s?.takeIf { it.startsWith("http") }

    private val serieRx = Regex("(?i)(series?|temporadas?|seasons?)")
    private val epRx = Regex("[Ss]\\d{1,2}\\s*[Ee]\\d{1,3}")
    private val vodExt = Regex("\\.(mp4|mkv|avi|mov|m4v|wmv|flv|mpg|mpeg|webm)(\\?|$)")

    /** Adivina si una entrada de una lista M3U es un canal, una película o un episodio. */
    internal fun kindOf(url: String, group: String, name: String): String {
        val u = url.lowercase()
        return when {
            "/series/" in u -> "series"
            "/movie/" in u -> "movie"
            vodExt.containsMatchIn(u) -> if (epRx.containsMatchIn(name) || serieRx.containsMatchIn(group)) "series" else "movie"
            else -> "live"
        }
    }

    internal fun parseM3u(src: IptvSource, txt: String): List<Channel> {
        val out = ArrayList<Channel>()
        var name = ""
        var logo: String? = null
        var num = ""
        var grp = ""
        for (raw in txt.lineSequence()) {
            val l = raw.trim()
            if (l.isEmpty()) continue
            if (l.startsWith("#EXTINF")) {
                name = l.substringAfterLast(",").trim()
                logo = attr(l, "tvg-logo")
                num = attr(l, "tvg-chno") ?: ""
                grp = attr(l, "group-title") ?: ""
            } else if (!l.startsWith("#")) {
                out.add(Channel("iptv:${src.id}:${out.size}", name.ifEmpty { l }, num, null, null, url = l, logoUrl = http(logo), group = grp.ifEmpty { src.name.ifEmpty { "Lista M3U" } },
                    kind = kindOf(l, grp, name.ifEmpty { l })))
                grp = ""
                name = ""
                logo = null
                num = ""
            }
        }
        return out
    }

    private fun xtCreds(src: IptvSource): List<String> {
        var base = src.url.trim().trimEnd('/')
        if (!base.startsWith("http")) base = "http://$base"
        val u = src.user.trim()
        val p = src.pass.trim()
        val q = "username=${URLEncoder.encode(u, "UTF-8")}&password=${URLEncoder.encode(p, "UTF-8")}"
        return listOf(base, u, p, q)
    }

    private fun xtCats(base: String, q: String, action: String): Map<String, String> {
        val cats = HashMap<String, String>()
        try {
            val ca = JSONArray(fetch("$base/player_api.php?$q&action=$action"))
            for (k in 0 until ca.length()) {
                val o = ca.getJSONObject(k)
                cats[o.optString("category_id")] = o.optString("category_name")
            }
        } catch (ex: Exception) {
            // sin categorías: todo irá a "Otros"
        }
        return cats
    }

    /** Descarga y convierte una lista en canales, películas y series. Lanza excepción si no se puede leer. */
    suspend fun load(src: IptvSource): List<Channel> = withContext(Dispatchers.IO) {
        if (src.kind == "m3u") {
            return@withContext parseM3u(src, fetch(src.url.trim()))
        }
        val (base, u, p, q) = xtCreds(src)
        val out = ArrayList<Channel>()
        val lc = xtCats(base, q, "get_live_categories")
        val arr = JSONArray(fetch("$base/player_api.php?$q&action=get_live_streams"))
        for (k in 0 until arr.length()) {
            val o = arr.getJSONObject(k)
            val sid = o.optString("stream_id")
            out.add(
                Channel(
                    "iptv:${src.id}:$sid", o.optString("name"), o.optString("num"), null, null,
                    url = "$base/live/$u/$p/$sid.m3u8", logoUrl = http(o.optString("stream_icon")),
                    alt = "$base/live/$u/$p/$sid.ts",
                    group = lc[o.optString("category_id")]?.takeIf { it.isNotBlank() } ?: "Otros",
                )
            )
        }
        try {
            val vc = xtCats(base, q, "get_vod_categories")
            val va = JSONArray(fetch("$base/player_api.php?$q&action=get_vod_streams"))
            for (k in 0 until va.length()) {
                val o = va.getJSONObject(k)
                val sid = o.optString("stream_id")
                val ext = o.optString("container_extension").ifBlank { "mp4" }
                out.add(
                    Channel(
                        "iptv:${src.id}:m$sid", o.optString("name"), "", null, null,
                        url = "$base/movie/$u/$p/$sid.$ext", logoUrl = http(o.optString("stream_icon")),
                        group = vc[o.optString("category_id")]?.takeIf { it.isNotBlank() } ?: "Otros", kind = "movie",
                    )
                )
            }
        } catch (ex: Exception) {
            // este servidor no tiene películas
        }
        try {
            val sc = xtCats(base, q, "get_series_categories")
            val sa = JSONArray(fetch("$base/player_api.php?$q&action=get_series"))
            for (k in 0 until sa.length()) {
                val o = sa.getJSONObject(k)
                val sid = o.optString("series_id")
                out.add(
                    Channel(
                        "iptv:${src.id}:s$sid", o.optString("name"), "", null, null,
                        logoUrl = http(o.optString("cover")),
                        group = sc[o.optString("category_id")]?.takeIf { it.isNotBlank() } ?: "Otros",
                        kind = "show", extra = sid, srcId = src.id,
                    )
                )
            }
        } catch (ex: Exception) {
            // este servidor no tiene series
        }
        out
    }

    /** Episodios de una serie de un servidor Xtream (se piden al abrirla). */
    suspend fun xtreamEpisodes(c: Context, show: Channel): List<Channel> = withContext(Dispatchers.IO) {
        val src = list(c).firstOrNull { it.id == show.srcId } ?: return@withContext emptyList()
        val (base, u, p, q) = xtCreds(src)
        val j = JSONObject(fetch("$base/player_api.php?$q&action=get_series_info&series_id=${show.extra}"))
        val eps = j.optJSONObject("episodes") ?: return@withContext emptyList()
        val seasons = ArrayList<String>()
        val keys = eps.keys()
        while (keys.hasNext()) seasons.add(keys.next())
        seasons.sortBy { it.toIntOrNull() ?: 0 }
        val out = ArrayList<Channel>()
        for (sn in seasons) {
            val arr = eps.optJSONArray(sn) ?: continue
            for (k in 0 until arr.length()) {
                val o = arr.getJSONObject(k)
                val id = o.optString("id")
                val ext = o.optString("container_extension").ifBlank { "mp4" }
                val n = o.optInt("episode_num", k + 1)
                val title = o.optString("title")
                out.add(
                    Channel(
                        "iptv:${src.id}:e$id", "T$sn·E$n  $title".trim(), "", null, null,
                        url = "$base/series/$u/$p/$id.$ext", logoUrl = http(o.optJSONObject("info")?.optString("movie_image")),
                        group = "Temporada $sn", kind = "episode",
                    )
                )
            }
        }
        out
    }

    /** Todos los elementos de todas las listas guardadas (una lista que falle se ignora). */
    suspend fun loadAll(c: Context): List<Channel> = coroutineScope {
        val jobs = list(c).map { src ->
            async {
                try {
                    load(src)
                } catch (e: Exception) {
                    emptyList<Channel>()
                }
            }
        }
        jobs.awaitAll().flatten()
    }
}

/** Diálogo para añadir o quitar listas de canales (M3U o Xtream Codes). */
@Composable
fun IptvDialog(onClose: () -> Unit, onChanged: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var sources by remember { mutableStateOf(Iptv.list(ctx)) }
    var kind by remember { mutableStateOf("m3u") }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var lan by remember { mutableStateOf<LanServer.Handle?>(null) }
    var lanFail by remember { mutableStateOf(false) }
    val handler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    DisposableEffect(Unit) { onDispose { lan?.stop() } }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Listas de canales") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sources.forEach { s ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${s.name.ifEmpty { "Lista" }} · ${if (s.kind == "m3u") "M3U" else "Xtream"}",
                            fontSize = 14.sp, modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            sources = sources.filter { it.id != s.id }
                            Iptv.save(ctx, sources)
                            onChanged()
                        }) { Text("Quitar") }
                    }
                }
                val l = lan
                if (l == null) {
                    OutlinedButton(onClick = {
                        val h = LanServer.start(ctx) {
                            handler.post {
                                sources = Iptv.list(ctx)
                                onChanged()
                            }
                        }
                        if (h == null) lanFail = true else lan = h
                    }) { Text("Añadir desde el móvil") }
                    if (lanFail) Text("No hay wifi disponible.", fontSize = 13.sp, color = TextMuted)
                } else {
                    Text("Desde el navegador del móvil (misma wifi) abre:", fontSize = 13.sp, color = TextMuted)
                    Text(l.url, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = Amber)
                    Text("Código: ${l.pin}", fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (kind == "m3u") Button(onClick = {}) { Text("M3U") } else OutlinedButton(onClick = { kind = "m3u" }) { Text("M3U") }
                    if (kind == "xtream") Button(onClick = {}) { Text("Xtream Codes") } else OutlinedButton(onClick = { kind = "xtream" }) { Text("Xtream Codes") }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Nombre (opcional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    url, { url = it },
                    label = { Text(if (kind == "m3u") "Enlace de la lista M3U" else "Servidor (http://host:puerto)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                if (kind == "xtream") {
                    OutlinedTextField(user, { user = it }, label = { Text("Usuario") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        pass, { pass = it }, label = { Text("Contraseña") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    )
                }
                msg?.let { Text(it, fontSize = 13.sp, color = TextMuted) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && url.isNotBlank() && (kind == "m3u" || (user.isNotBlank() && pass.isNotBlank())), onClick = {
                val s = IptvSource(System.currentTimeMillis().toString(), name.trim(), kind, url.trim(), user, pass)
                busy = true
                msg = "Comprobando la lista…"
                scope.launch {
                    try {
                        val n = Iptv.load(s).size
                        if (n == 0) {
                            msg = "La lista no tiene canales. Revisa los datos."
                        } else {
                            sources = sources + s
                            Iptv.save(ctx, sources)
                            onChanged()
                            msg = "Añadida: $n canales."
                            name = ""; url = ""; user = ""; pass = ""
                        }
                    } catch (e: Exception) {
                        msg = "No se pudo leer la lista. Revisa los datos."
                    }
                    busy = false
                }
            }) { Text("Añadir") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )
}
