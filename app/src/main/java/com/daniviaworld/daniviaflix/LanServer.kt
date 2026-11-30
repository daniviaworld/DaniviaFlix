package com.daniviaworld.daniviaflix

import android.content.Context
import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * Mini servidor en tu red wifi: la tele enseña una dirección y un código, abres esa dirección en el
 * navegador del móvil, rellenas la lista (M3U o Xtream) y se guarda en la tele sin escribir con el mando.
 */
object LanServer {
    class Handle(val url: String, val pin: String, private val server: ServerSocket) {
        fun stop() {
            try {
                server.close()
            } catch (e: Exception) {
                // ya estaba cerrado
            }
        }
    }

    private fun localIp(): String? {
        try {
            val all = NetworkInterface.getNetworkInterfaces() ?: return null
            for (ni in java.util.Collections.list(all)) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in java.util.Collections.list(ni.inetAddresses)) {
                    if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) return a.hostAddress
                }
            }
        } catch (e: Exception) {
            // sin red
        }
        return null
    }

    /** Arranca el servidor. Devuelve null si no hay wifi o no se pudo abrir el puerto. */
    fun start(ctx: Context, onAdded: () -> Unit): Handle? {
        val ip = localIp() ?: return null
        val server = try {
            ServerSocket(8765)
        } catch (e: Exception) {
            try {
                ServerSocket(0)
            } catch (e2: Exception) {
                return null
            }
        }
        val pin = (1000 + java.util.Random().nextInt(9000)).toString()
        val app = ctx.applicationContext
        Thread {
            while (!server.isClosed) {
                try {
                    val s = server.accept()
                    try {
                        handle(app, s, pin, onAdded)
                    } finally {
                        try {
                            s.close()
                        } catch (e: Exception) {
                            // ya cerrado
                        }
                    }
                } catch (e: Exception) {
                    if (server.isClosed) break
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        return Handle("http://$ip:${server.localPort}", pin, server)
    }

    private fun handle(app: Context, s: Socket, pin: String, onAdded: () -> Unit) {
        s.soTimeout = 8000
        val input = BufferedInputStream(s.getInputStream())
        fun readLine(): String? {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) return if (sb.isEmpty()) null else sb.toString()
                if (c == 10) return sb.toString()
                if (c != 13) sb.append(c.toChar())
            }
        }
        val reqLine = readLine() ?: return
        var len = 0
        while (true) {
            val l = readLine() ?: break
            if (l.isEmpty()) break
            if (l.lowercase().startsWith("content-length:")) len = l.substring(15).trim().toIntOrNull() ?: 0
        }
        var body = ""
        if (len in 1..20000) {
            val b = ByteArray(len)
            var r = 0
            while (r < len) {
                val n = input.read(b, r, len - r)
                if (n < 0) break
                r += n
            }
            body = String(b, 0, r, Charsets.UTF_8)
        }
        val html = if (reqLine.startsWith("POST")) post(app, body, pin, onAdded) else page(app, null)
        val bytes = html.toByteArray(Charsets.UTF_8)
        val out = s.getOutputStream()
        out.write(
            ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + bytes.size + "\r\nConnection: close\r\n\r\n")
                .toByteArray(Charsets.UTF_8)
        )
        out.write(bytes)
        out.flush()
    }

    private fun post(app: Context, body: String, pin: String, onAdded: () -> Unit): String {
        val f = HashMap<String, String>()
        for (pair in body.split("&")) {
            val i = pair.indexOf('=')
            if (i < 0) continue
            f[URLDecoder.decode(pair.substring(0, i), "UTF-8")] = URLDecoder.decode(pair.substring(i + 1), "UTF-8")
        }
        if (f["pin"]?.trim() != pin) return page(app, "El código no coincide. Míralo en la tele.")
        val kind = if (f["kind"] == "xtream") "xtream" else "m3u"
        val url = f["url"]?.trim().orEmpty()
        if (url.isEmpty()) return page(app, "Falta el enlace o el servidor.")
        val src = IptvSource(
            System.currentTimeMillis().toString(), f["name"]?.trim().orEmpty(), kind, url,
            f["user"]?.trim().orEmpty(), f["pass"]?.trim().orEmpty(),
        )
        val n = try {
            kotlinx.coroutines.runBlocking { Iptv.load(src).size }
        } catch (e: Exception) {
            -1
        }
        if (n <= 0) return page(app, "No se pudo leer la lista. Revisa los datos.")
        Iptv.save(app, Iptv.list(app) + src)
        onAdded()
        return page(app, "✓ Lista añadida ($n elementos). Puedes añadir otra.")
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(app: Context, msg: String?): String {
        val lists = Iptv.list(app).joinToString("") { "<li>" + esc(it.name.ifEmpty { "Lista" }) + " · " + (if (it.kind == "m3u") "M3U" else "Xtream") + "</li>" }
        return "<!DOCTYPE html><html lang=\"es\"><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>DaniviaFlix</title>" +
            "<style>body{font-family:sans-serif;background:#0b0b14;color:#fff;margin:0;padding:20px;max-width:480px;margin:auto}" +
            "h1{font-size:22px}input,select{width:100%;box-sizing:border-box;padding:12px;margin:6px 0 14px;border-radius:10px;border:1px solid #444;background:#1a1a28;color:#fff;font-size:16px}" +
            "label{font-size:13px;color:#aab}button{width:100%;padding:14px;border:0;border-radius:12px;background:#ffb547;color:#1a1000;font-weight:bold;font-size:16px}" +
            ".m{background:#1f2a44;padding:10px;border-radius:10px;margin-bottom:14px}.x{display:none}</style></head><body>" +
            "<h1>DaniviaFlix · añadir lista</h1>" +
            (if (msg != null) "<div class=\"m\">" + esc(msg) + "</div>" else "") +
            "<form method=\"post\" action=\"/add\">" +
            "<label>Código que sale en la tele</label><input name=\"pin\" inputmode=\"numeric\" autocomplete=\"off\">" +
            "<label>Tipo de lista</label><select name=\"kind\" id=\"k\" onchange=\"t()\"><option value=\"m3u\">M3U (enlace)</option><option value=\"xtream\">Xtream Codes</option></select>" +
            "<label>Nombre (opcional)</label><input name=\"name\">" +
            "<label id=\"lu\">Enlace de la lista M3U</label><input name=\"url\" autocapitalize=\"off\" autocorrect=\"off\">" +
            "<div class=\"x\" id=\"xx\"><label>Usuario</label><input name=\"user\" autocapitalize=\"off\"><label>Contraseña</label><input name=\"pass\" autocapitalize=\"off\"></div>" +
            "<button type=\"submit\">Añadir lista</button></form>" +
            "<p style=\"margin-top:22px;color:#aab\">Listas guardadas:</p><ul>" + lists + "</ul>" +
            "<script>function t(){var x=document.getElementById('k').value=='xtream';" +
            "document.getElementById('xx').style.display=x?'block':'none';" +
            "document.getElementById('lu').textContent=x?'Servidor (http://host:puerto)':'Enlace de la lista M3U';}</script>" +
            "</body></html>"
    }
}
