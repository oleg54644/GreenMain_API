package ru.greenmain.chat

import android.app.Application
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.TimeUnit

data class Node(val id: String, val name: String, val link: String, val sub: String = "")

data class Sub(val id: String, val name: String, val url: String)

/** Превращает ссылки vless://, vmess://, trojan://, ss://, hysteria2:// в конфиг Xray. */
object XrayCfg {
    private class Parsed(val name: String, val outbound: JSONObject)

    private fun dec(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }

    private fun query(s: String): Map<String, String> =
        s.split('&').filter { it.contains('=') }.associate { dec(it.substringBefore('=')) to dec(it.substringAfter('=')) }

    private fun b64(s: String): String {
        var t = s.trim().replace('-', '+').replace('_', '/')
        while (t.length % 4 != 0) t += "="
        return String(Base64.decode(t, Base64.DEFAULT), Charsets.UTF_8)
    }

    private fun hostPort(s: String): Pair<String, Int> {
        val hp = s.trimEnd('/')
        val host = if (hp.startsWith("[")) hp.substringAfter('[').substringBefore(']') else hp.substringBeforeLast(':')
        val port = hp.substringAfterLast(':').toIntOrNull() ?: throw IllegalArgumentException("нет порта")
        return host to port
    }

    private fun stream(q: Map<String, String>, host: String, defaultSec: String = "none"): JSONObject {
        var net = q["type"] ?: "tcp"
        if (net == "http" || net == "raw") net = "tcp"
        if (net == "splithttp") net = "xhttp"
        val sec = q["security"] ?: defaultSec
        val s = JSONObject().put("network", net)
        val sni = q["sni"]?.ifBlank { null } ?: q["host"]?.ifBlank { null } ?: host
        val fp = q["fp"]?.ifBlank { null } ?: "chrome"
        when (sec) {
            "tls" -> {
                s.put("security", "tls")
                val t = JSONObject().put("serverName", sni).put("fingerprint", fp)
                    .put("allowInsecure", q["allowInsecure"] == "1" || q["insecure"] == "1")
                q["alpn"]?.takeIf { it.isNotBlank() }?.let { t.put("alpn", JSONArray(it.split(','))) }
                s.put("tlsSettings", t)
            }
            "reality" -> {
                s.put("security", "reality")
                s.put(
                    "realitySettings",
                    JSONObject().put("serverName", sni).put("fingerprint", fp)
                        .put("publicKey", q["pbk"] ?: "").put("shortId", q["sid"] ?: "").put("spiderX", q["spx"] ?: ""),
                )
            }
        }
        val path = q["path"]?.ifBlank { null } ?: "/"
        val h = q["host"]?.ifBlank { null }
        when (net) {
            "ws" -> s.put(
                "wsSettings",
                JSONObject().put("path", path).apply { if (h != null) put("headers", JSONObject().put("Host", h)) },
            )
            "grpc" -> s.put(
                "grpcSettings",
                JSONObject().put("serviceName", q["serviceName"] ?: "").put("multiMode", q["mode"] == "multi"),
            )
            "httpupgrade" -> s.put("httpupgradeSettings", JSONObject().put("path", path).apply { if (h != null) put("host", h) })
            "xhttp" -> s.put(
                "xhttpSettings",
                JSONObject().put("path", path).apply { if (h != null) put("host", h) }.put("mode", q["mode"] ?: "auto"),
            )
        }
        return s
    }

    private fun parse(raw: String): Parsed {
        val link = raw.trim()
        val scheme = link.substringBefore("://").lowercase()
        val rest = link.substringAfter("://")
        val name = dec(rest.substringAfter('#', ""))
        val body = rest.substringBefore('#')
        when (scheme) {
            "vless", "trojan", "hysteria2", "hy2" -> {
                val main = body.substringBefore('?')
                val q = query(body.substringAfter('?', ""))
                val user = dec(main.substringBefore('@'))
                val (host, port) = hostPort(main.substringAfter('@'))
                val title = name.ifBlank { "$host:$port" }
                val o = JSONObject()
                when (scheme) {
                    "vless" -> {
                        val u = JSONObject().put("id", user).put("encryption", q["encryption"] ?: "none")
                        q["flow"]?.takeIf { it.isNotBlank() }?.let { u.put("flow", it) }
                        o.put("protocol", "vless").put(
                            "settings",
                            JSONObject().put(
                                "vnext",
                                JSONArray().put(JSONObject().put("address", host).put("port", port).put("users", JSONArray().put(u))),
                            ),
                        ).put("streamSettings", stream(q, host))
                    }
                    "trojan" -> o.put("protocol", "trojan").put(
                        "settings",
                        JSONObject().put(
                            "servers",
                            JSONArray().put(JSONObject().put("address", host).put("port", port).put("password", user)),
                        ),
                    ).put("streamSettings", stream(q, host, "tls"))
                    else -> {
                        // Hysteria 2 (экспериментально: зависит от версии ядра).
                        val qq = q.toMutableMap().apply { put("security", "tls"); putIfAbsent("alpn", "h3") }
                        val st = stream(qq, host).put("network", "hysteria")
                            .put("hysteriaSettings", JSONObject().put("version", 2).put("auth", user))
                        o.put("protocol", "hysteria")
                            .put("settings", JSONObject().put("version", 2).put("address", host).put("port", port))
                            .put("streamSettings", st)
                    }
                }
                return Parsed(title, o)
            }
            "vmess" -> {
                val j = JSONObject(b64(body))
                val host = j.getString("add")
                val port = j.optString("port").toInt()
                val net = j.optString("net", "tcp")
                val q = mutableMapOf(
                    "type" to net,
                    "security" to if (j.optString("tls") == "tls") "tls" else "none",
                    "sni" to j.optString("sni"),
                    "host" to j.optString("host"),
                    "path" to j.optString("path"),
                    "alpn" to j.optString("alpn"),
                    "fp" to j.optString("fp"),
                )
                if (net == "grpc") q["serviceName"] = j.optString("path")
                val u = JSONObject().put("id", j.getString("id")).put("alterId", j.optString("aid", "0").toIntOrNull() ?: 0)
                    .put("security", j.optString("scy").ifBlank { "auto" })
                val o = JSONObject().put("protocol", "vmess").put(
                    "settings",
                    JSONObject().put(
                        "vnext",
                        JSONArray().put(JSONObject().put("address", host).put("port", port).put("users", JSONArray().put(u))),
                    ),
                ).put("streamSettings", stream(q, host))
                return Parsed(j.optString("ps").ifBlank { "$host:$port" }, o)
            }
            "ss" -> {
                val main = body.substringBefore('?')
                val method: String
                val pass: String
                val hp: String
                if (main.contains('@')) {
                    val ui = main.substringBefore('@')
                    val cred = if (ui.contains(':')) dec(ui) else b64(ui)
                    method = cred.substringBefore(':')
                    pass = cred.substringAfter(':')
                    hp = main.substringAfter('@')
                } else {
                    val all = b64(main)
                    method = all.substringBefore(':')
                    pass = all.substringAfter(':').substringBeforeLast('@')
                    hp = all.substringAfterLast('@')
                }
                val (host, port) = hostPort(hp)
                val o = JSONObject().put("protocol", "shadowsocks").put(
                    "settings",
                    JSONObject().put(
                        "servers",
                        JSONArray().put(
                            JSONObject().put("address", host).put("port", port).put("method", method).put("password", pass),
                        ),
                    ),
                )
                return Parsed(name.ifBlank { "$host:$port" }, o)
            }
            else -> throw IllegalArgumentException("неподдерживаемый протокол: $scheme")
        }
    }

    fun title(link: String): String = parse(link).name

    /** Адрес сервера узла и признак UDP (Hysteria2 работает по QUIC, обычный TCP-пинг к ней неприменим). */
    fun endpoint(link: String): Triple<String, Int, Boolean> {
        val o = parse(link).outbound
        val s = o.getJSONObject("settings")
        val udp = o.getString("protocol") == "hysteria"
        val e = when {
            s.has("vnext") -> s.getJSONArray("vnext").getJSONObject(0)
            s.has("servers") -> s.getJSONArray("servers").getJSONObject(0)
            else -> s
        }
        return Triple(e.getString("address"), e.getInt("port"), udp)
    }

    fun config(link: String, port: Int): String {
        val ob = parse(link).outbound.put("tag", "proxy")
        return JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put(
                "inbounds",
                JSONArray().put(
                    JSONObject().put("listen", "127.0.0.1").put("port", port).put("protocol", "socks")
                        .put("settings", JSONObject().put("auth", "noauth").put("udp", false)),
                ),
            )
            .put("outbounds", JSONArray().put(ob))
            .toString()
    }

    /** Разбирает текст подписки (base64 или обычный список ссылок) в список ссылок. */
    fun links(text: String): List<String> {
        val t = text.trim()
        val plain = if (t.contains("://")) t else try { b64(t) } catch (e: Exception) { t }
        return plain.lines().map { it.trim() }.filter { Regex("^(vless|vmess|trojan|ss|hysteria2|hy2)://", RegexOption.IGNORE_CASE).containsMatchIn(it) }
    }
}

/** Ядро Xray как локальный SOCKS-прокси; весь сетевой трафик приложения идёт через него, если прокси включён. */
object ProxyCtl {
    const val PORT = 10808
    private lateinit var app: Application
    private lateinit var prefs: Prefs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Any()
    private var proc: Process? = null
    private val log = StringBuilder()

    var nodes by mutableStateOf<List<Node>>(emptyList())
    var selected by mutableStateOf("")
    var enabled by mutableStateOf(false)
    var status by mutableStateOf("")
    var busy by mutableStateOf(false)
    var coreInfo by mutableStateOf("")
    var coreMsg by mutableStateOf("")
    var coreBusy by mutableStateOf(false)

    /** Пинг узлов в мс: -1 — нет ответа, -2 — узел на UDP (Hysteria2), пинг недоступен. Нет записи — не измерялся. */
    var pings by mutableStateOf<Map<String, Int>>(emptyMap())
    var pinging by mutableStateOf(false)
    var subs by mutableStateOf<List<Sub>>(emptyList())
    private var coreVersion = ""

    private val file get() = File(app.filesDir, "nodes.json")
    private val subsFile get() = File(app.filesDir, "subs.json")
    private val customCore get() = File(app.filesDir, "core/xray")

    private fun bundledCore(): File = File(app.applicationInfo.nativeLibraryDir, "libxray.so")

    /** Скачанное ядро (если Android разрешил его запуск) или встроенное в APK. */
    fun coreFile(): File = if (prefs.customCore && customCore.exists()) customCore else bundledCore()

    fun init(a: Application, p: Prefs) {
        app = a
        prefs = p
        nodes = try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Node(o.getString("id"), o.optString("name"), o.getString("link"), o.optString("sub"))
            }
        } catch (e: Exception) {
            emptyList()
        }
        subs = try {
            val arr = JSONArray(subsFile.readText())
            (0 until arr.length()).map { Sub(arr.getJSONObject(it).getString("id"), arr.getJSONObject(it).optString("name"), arr.getJSONObject(it).getString("url")) }
        } catch (e: Exception) {
            emptyList()
        }
        selected = p.proxyNode.takeIf { id -> nodes.any { it.id == id } } ?: nodes.firstOrNull()?.id.orEmpty()
        enabled = p.proxyEnabled && coreFile().exists() && selected.isNotEmpty()
        Net.setProxy(if (enabled) PORT else 0)
        coreInfo = if (coreFile().exists()) "" else "Ядро Xray не найдено в этой сборке (нужен телефон arm64 и сборка через GitHub Actions)"
        scope.launch { readVersion() }
    }

    /** Запускает `xray version` и возвращает первую строку. Бросает исключение, если файл не запускается. */
    private fun runVersion(f: File): String {
        val pr = ProcessBuilder(f.path, "version").redirectErrorStream(true).start()
        pr.waitFor(5, TimeUnit.SECONDS)
        return pr.inputStream.bufferedReader().readLine().orEmpty()
    }

    private suspend fun readVersion() = withContext(Dispatchers.IO) {
        if (!coreFile().exists()) return@withContext
        try {
            val first = runVersion(coreFile())
            coreVersion = Regex("Xray\\s+([0-9.]+)").find(first)?.groupValues?.get(1).orEmpty()
            val src = if (coreFile() == customCore) "скачанное" else "встроенное"
            coreInfo = if (first.isNotBlank()) "Ядро ($src): $first" else "Ядро найдено"
        } catch (e: Exception) {
            coreInfo = "Ядро найдено, но не запускается: ${e.message}"
        }
    }

    private fun latestCore(): Pair<String, String> {
        val req = Request.Builder().url("https://api.github.com/repos/XTLS/Xray-core/releases/latest")
            .header("Accept", "application/vnd.github+json").header("User-Agent", "GreenMain").build()
        Net.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("GitHub ${r.code}")
            val j = JSONObject(r.body?.string().orEmpty())
            val assets = j.getJSONArray("assets")
            var url = ""
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name") == "Xray-android-arm64-v8a.zip") url = a.getString("browser_download_url")
            }
            return j.getString("tag_name").removePrefix("v") to url
        }
    }

    fun checkCore() {
        if (coreBusy) return
        coreBusy = true
        coreMsg = "Проверяю обновления ядра…"
        scope.launch {
            coreMsg = try {
                val (v, _) = withContext(Dispatchers.IO) { latestCore() }
                if (coreVersion.isNotEmpty() && v == coreVersion) "Установлена последняя версия ядра ($v)"
                else "Доступна версия ядра $v (у вас ${coreVersion.ifEmpty { "неизвестно" }}). Нажмите «Скачать ядро»"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Не удалось проверить: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                coreBusy = false
            }
        }
    }

    /** Скачивает свежее ядро. Android 10+ часто запрещает запуск скачанных файлов; тогда остаётся встроенное. */
    fun downloadCore() {
        if (coreBusy) return
        coreBusy = true
        coreMsg = "Скачиваю ядро…"
        scope.launch {
            coreMsg = try {
                val msg = withContext(Dispatchers.IO) {
                    val (v, url) = latestCore()
                    if (url.isEmpty()) throw IOException("в релизе нет сборки для Android arm64")
                    val dir = File(app.filesDir, "core").also { it.mkdirs() }
                    val tmp = File(dir, "xray.new")
                    Net.client.newCall(Request.Builder().url(url).header("User-Agent", "GreenMain").build()).execute().use { r ->
                        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                        java.util.zip.ZipInputStream(r.body!!.byteStream()).use { z ->
                            var found = false
                            while (true) {
                                val e = z.nextEntry ?: break
                                if (e.name == "xray") { tmp.outputStream().use { z.copyTo(it) }; found = true; break }
                            }
                            if (!found) throw IOException("в архиве нет файла xray")
                        }
                    }
                    tmp.setExecutable(true, true)
                    val first = try { runVersion(tmp) } catch (e: Exception) { "" }
                    if (!first.contains("Xray")) {
                        tmp.delete()
                        "Android не разрешает запускать скачанное ядро (версия $v). Оно обновится вместе с приложением: нажмите «Проверить обновления» выше. Встроенное ядро продолжает работать."
                    } else {
                        synchronized(lock) { stopProc() }
                        customCore.delete()
                        tmp.renameTo(customCore)
                        prefs.customCore = true
                        readVersion()
                        "Ядро $v скачано и используется"
                    }
                }
                msg
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Не удалось скачать ядро: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                coreBusy = false
            }
        }
    }

    fun useBundledCore() {
        synchronized(lock) { stopProc() }
        prefs.customCore = false
        customCore.delete()
        scope.launch { readVersion() }
        coreMsg = "Используется встроенное ядро"
    }

    private fun save() {
        val arr = JSONArray()
        nodes.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("link", it.link).put("sub", it.sub)) }
        file.writeText(arr.toString())
        val sa = JSONArray()
        subs.forEach { sa.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)) }
        subsFile.writeText(sa.toString())
        prefs.proxyNode = selected
    }

    private fun alive(): Boolean = proc?.isAlive == true

    private fun portOpen(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", PORT), 300); true }
    } catch (e: Exception) {
        false
    }

    /** Запускает ядро с выбранным узлом. Бросает IOException с понятным текстом. */
    private fun start() {
        val core = coreFile()
        if (!core.exists()) throw IOException("прокси: ядро Xray отсутствует в этой сборке")
        val node = nodes.firstOrNull { it.id == selected } ?: throw IOException("прокси: не выбран узел")
        stopProc()
        val cfg = File(app.filesDir, "xray.json")
        try {
            cfg.writeText(XrayCfg.config(node.link, PORT))
        } catch (e: Exception) {
            throw IOException("прокси: ссылка узла не разобрана (${e.message})")
        }
        log.setLength(0)
        val pb = ProcessBuilder(core.path, "run", "-c", cfg.path).redirectErrorStream(true)
        pb.environment()["XRAY_LOCATION_ASSET"] = app.filesDir.path
        val p = pb.start()
        proc = p
        Thread {
            try {
                p.inputStream.bufferedReader().forEachLine {
                    synchronized(log) { log.append(it).append('\n'); if (log.length > 4000) log.delete(0, log.length - 4000) }
                }
            } catch (_: Exception) {
            }
        }.also { it.isDaemon = true }.start()
        val until = System.currentTimeMillis() + 6000
        while (System.currentTimeMillis() < until) {
            if (!p.isAlive) break
            if (portOpen()) return
            Thread.sleep(150)
        }
        val tail = synchronized(log) { log.toString().trim().takeLast(400) }
        stopProc()
        throw IOException("прокси: ядро не запустилось. $tail")
    }

    private fun stopProc() {
        proc?.destroy()
        proc = null
    }

    /** Вызывается перед каждым сетевым запросом (из перехватчика OkHttp). */
    fun ensureRunning() {
        synchronized(lock) { if (!alive() || !portOpen()) start() }
    }

    fun toggle(on: Boolean) {
        if (on) {
            if (!coreFile().exists()) { status = "Ядро Xray отсутствует в этой сборке"; return }
            if (selected.isEmpty()) { status = "Сначала добавьте подписку или ссылку"; return }
        }
        enabled = on
        prefs.proxyEnabled = on
        Net.setProxy(if (on) PORT else 0)
        if (!on) {
            synchronized(lock) { stopProc() }
            status = "Прокси выключен"
            return
        }
        status = "Запускаю…"
        scope.launch {
            status = try {
                withContext(Dispatchers.IO) { ensureRunning() }
                "Прокси включён"
            } catch (e: Exception) {
                enabled = false
                prefs.proxyEnabled = false
                Net.setProxy(0)
                e.message ?: "Ошибка запуска"
            }
        }
    }

    fun select(id: String) {
        selected = id
        save()
        synchronized(lock) { stopProc() } // следующий запрос поднимет ядро с новым узлом
    }

    fun delete(id: String) {
        nodes = nodes.filter { it.id != id }
        if (selected == id) {
            selected = nodes.firstOrNull()?.id.orEmpty()
            synchronized(lock) { stopProc() }
            if (selected.isEmpty()) toggle(false)
        }
        save()
    }

    /** Добавляет узлы. Для подписки (sub не пусто) её прежние узлы заменяются. */
    private fun addLinks(links: List<String>, sub: String): Int {
        val ok = links.mapNotNull { l -> try { Node(UUID.randomUUID().toString(), XrayCfg.title(l), l, sub) } catch (e: Exception) { null } }
        val keep = if (sub.isEmpty()) nodes else nodes.filter { it.sub != sub }
        nodes = keep + ok.filter { n -> keep.none { it.link == n.link && it.sub == sub } }
        if (selected.isEmpty() || nodes.none { it.id == selected }) selected = nodes.firstOrNull()?.id.orEmpty()
        save()
        return ok.size
    }

    fun addText(text: String) {
        val links = XrayCfg.links(text)
        status = if (links.isEmpty()) "В тексте нет ссылок vless://, vmess://, trojan://, ss://, hysteria2://"
        else "Добавлено узлов: ${addLinks(links, "")} из ${links.size}"
    }

    private suspend fun loadSub(s: Sub): String {
        val text = withContext(Dispatchers.IO) {
            val req = Request.Builder().url(s.url).header("User-Agent", "v2rayN/6.0 GreenMain").build()
            Net.direct.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                r.body?.string().orEmpty()
            }
        }
        val links = XrayCfg.links(text)
        if (links.isEmpty()) throw IOException("нет поддерживаемых ссылок")
        return "${addLinks(links, s.id)} из ${links.size}"
    }

    /** Добавляет подписку (или обновляет, если такая ссылка уже есть) и загружает её узлы. */
    fun importSubscription(url: String, name: String = "") {
        if (busy) return
        val u = url.trim()
        if (!u.startsWith("http")) { status = "Вставьте ссылку подписки (http/https)"; return }
        val existing = subs.firstOrNull { it.url == u }
        val s = existing ?: Sub(UUID.randomUUID().toString(), name.trim().ifEmpty { hostOf(u).ifEmpty { "Подписка ${subs.size + 1}" } }, u)
        if (existing == null) { subs = subs + s; save() }
        refreshSubs(listOf(s))
    }

    fun refreshAll() = refreshSubs(subs)

    fun refreshOne(id: String) = refreshSubs(subs.filter { it.id == id })

    private fun refreshSubs(list: List<Sub>) {
        if (busy || list.isEmpty()) return
        busy = true
        status = "Загружаю подписки…"
        scope.launch {
            val res = mutableListOf<String>()
            for (s in list) {
                res += try {
                    "${s.name}: ${loadSub(s)}"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "${s.name}: ошибка (${e.message ?: e.javaClass.simpleName})"
                }
            }
            status = res.joinToString("\n")
            busy = false
        }
    }

    fun deleteSub(id: String) {
        subs = subs.filter { it.id != id }
        nodes = nodes.filter { it.sub != id }
        if (nodes.none { it.id == selected }) {
            selected = nodes.firstOrNull()?.id.orEmpty()
            synchronized(lock) { stopProc() }
            if (selected.isEmpty()) toggle(false)
        }
        save()
    }

    private fun tcpPing(host: String, port: Int): Int {
        var best = Int.MAX_VALUE
        repeat(2) {
            try {
                val t0 = System.nanoTime()
                Socket().use { it.connect(InetSocketAddress(host, port), 3000) }
                best = minOf(best, ((System.nanoTime() - t0) / 1_000_000).toInt())
            } catch (e: Exception) {
            }
        }
        return if (best == Int.MAX_VALUE) -1 else best
    }

    /** Измеряет время соединения с сервером каждого узла (напрямую, мимо прокси). */
    fun pingAll() {
        if (pinging || nodes.isEmpty()) return
        pinging = true
        status = "Пингую узлы…"
        val list = nodes
        scope.launch {
            val gate = Semaphore(8)
            val res = try {
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        list.map { n ->
                            async {
                                gate.withPermit {
                                    n.id to try {
                                        val (h, p, udp) = XrayCfg.endpoint(n.link)
                                        if (udp) -2 else tcpPing(h, p)
                                    } catch (e: Exception) {
                                        -1
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            pings = res.toMap()
            val ok = res.count { it.second >= 0 }
            status = "Пинг готов: отвечают $ok из ${res.size}"
            pinging = false
        }
    }

    /** Выбирает узел с наименьшим пингом. */
    fun selectFastest() {
        val best = nodes.filter { (pings[it.id] ?: -1) >= 0 }.minByOrNull { pings[it.id]!! }
        if (best == null) { status = "Сначала нажмите «Пинг» — нет узлов с ответом"; return }
        select(best.id)
        status = "Выбран самый быстрый: ${best.name} (${pings[best.id]} мс)"
    }

    fun test() {
        if (busy) return
        if (!enabled) { status = "Сначала включите прокси"; return }
        busy = true
        status = "Проверяю…"
        scope.launch {
            status = try {
                val ms = withContext(Dispatchers.IO) {
                    val t0 = System.currentTimeMillis()
                    val req = Request.Builder().url("https://www.gstatic.com/generate_204").build()
                    Net.client.newCall(req).execute().use { r -> if (r.code !in 200..299) throw IOException("HTTP ${r.code}") }
                    System.currentTimeMillis() - t0
                }
                "Работает: ответ за $ms мс"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Не работает: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }
}
