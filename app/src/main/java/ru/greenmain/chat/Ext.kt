package ru.greenmain.chat

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class Skill(val id: String, val name: String, val description: String, val body: String, val enabled: Boolean = true)

data class McpTool(val name: String, val description: String, val schema: String)

data class McpServer(
    val id: String,
    val name: String,
    val url: String,
    val headers: String = "",
    val enabled: Boolean = true,
    val tools: List<McpTool> = emptyList(),
)

/** Задача по расписанию. days — битовая маска: Пн=1, Вт=2, … Вс=64 (127 — каждый день). */
data class Schedule(
    val id: String,
    val name: String,
    val prompt: String,
    val hour: Int = 6,
    val minute: Int = 0,
    val days: Int = 127,
    val providerId: String = "",
    val model: String = "",
    val allowActions: Boolean = false,
    val enabled: Boolean = true,
    /** Когда задача создана или менялось время/дни/включение: более ранние запуски не догоняем. */
    val createdAt: Long = 0,
    /** Время последнего запланированного запуска, который уже выполнен. */
    val lastRun: Long = 0,
)

/** Навыки, MCP-серверы и задачи по расписанию: хранение и состояние для экрана настроек. */
object Ext {
    private lateinit var app: Application
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var skills by mutableStateOf<List<Skill>>(emptyList())
    var servers by mutableStateOf<List<McpServer>>(emptyList())
    var schedules by mutableStateOf<List<Schedule>>(emptyList())
    var status by mutableStateOf("")
    var busy by mutableStateOf(false)

    private fun f(name: String) = File(app.filesDir, name)

    fun init(a: Application) {
        app = a
        skills = readList("skills.json") { o -> Skill(o.getString("id"), o.optString("name"), o.optString("description"), o.optString("body"), o.optBoolean("enabled", true)) }
        servers = readList("mcp.json") { o ->
            val ts = o.optJSONArray("tools") ?: JSONArray()
            McpServer(
                o.getString("id"), o.optString("name"), o.optString("url"), o.optString("headers"), o.optBoolean("enabled", true),
                (0 until ts.length()).map { i ->
                    val t = ts.getJSONObject(i)
                    McpTool(t.getString("name"), t.optString("description"), t.optString("schema", "{}"))
                },
            )
        }
        schedules = readList("schedules.json") { o ->
            Schedule(
                o.getString("id"), o.optString("name"), o.optString("prompt"), o.optInt("hour", 6), o.optInt("minute", 0),
                o.optInt("days", 127), o.optString("providerId"), o.optString("model"), o.optBoolean("allowActions", false),
                o.optBoolean("enabled", true), o.optLong("createdAt", 0), o.optLong("lastRun", 0),
            )
        }
        Mcp.rebuild()
    }

    private fun <T> readList(name: String, parse: (JSONObject) -> T): List<T> = try {
        val arr = JSONArray(f(name).readText())
        (0 until arr.length()).mapNotNull { try { parse(arr.getJSONObject(it)) } catch (e: Exception) { null } }
    } catch (e: Exception) {
        emptyList()
    }

    private fun saveSkills() {
        val a = JSONArray()
        skills.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("description", it.description).put("body", it.body).put("enabled", it.enabled)) }
        f("skills.json").writeText(a.toString())
    }

    private fun saveServers() {
        val a = JSONArray()
        servers.forEach { s ->
            val ts = JSONArray()
            s.tools.forEach { ts.put(JSONObject().put("name", it.name).put("description", it.description).put("schema", it.schema)) }
            a.put(JSONObject().put("id", s.id).put("name", s.name).put("url", s.url).put("headers", s.headers).put("enabled", s.enabled).put("tools", ts))
        }
        f("mcp.json").writeText(a.toString())
        Mcp.rebuild()
    }

    private fun saveSchedules() {
        val a = JSONArray()
        schedules.forEach {
            a.put(
                JSONObject().put("id", it.id).put("name", it.name).put("prompt", it.prompt).put("hour", it.hour).put("minute", it.minute)
                    .put("days", it.days).put("providerId", it.providerId).put("model", it.model)
                    .put("allowActions", it.allowActions).put("enabled", it.enabled)
                    .put("createdAt", it.createdAt).put("lastRun", it.lastRun)
            )
        }
        f("schedules.json").writeText(a.toString())
        Scheduler.rescheduleAll(app)
    }

    /* ---- навыки ---- */

    fun saveSkill(s: Skill) {
        val item = if (s.id.isEmpty()) s.copy(id = UUID.randomUUID().toString()) else s
        skills = if (skills.any { it.id == item.id }) skills.map { if (it.id == item.id) item else it } else skills + item
        saveSkills()
    }

    fun deleteSkill(id: String) {
        skills = skills.filter { it.id != id }
        saveSkills()
    }

    fun skillBody(name: String): String {
        val s = skills.firstOrNull { it.enabled && it.name.equals(name.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("навык не найден: $name. Доступны: " + skills.filter { it.enabled }.joinToString { it.name })
        return s.body
    }

    /** Загружает SKILL.md по ссылке (в том числе страница GitHub) и добавляет как навык. */
    fun importSkill(url: String) {
        if (busy) return
        var u = url.trim()
        if (!u.startsWith("http")) { status = "Вставьте ссылку на файл SKILL.md"; return }
        u = u.replace("https://github.com/", "https://raw.githubusercontent.com/").replace("/blob/", "/")
        busy = true
        status = "Загружаю навык…"
        scope.launch {
            status = try {
                val text = withContext(Dispatchers.IO) {
                    Net.client.newCall(Request.Builder().url(u).header("User-Agent", "GreenMain").build()).execute().use { r ->
                        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                        r.body?.string().orEmpty()
                    }
                }
                val (name, desc, body) = parseSkill(text, u)
                saveSkill(Skill("", name, desc, body))
                "Навык добавлен: $name"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Не удалось загрузить: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    private fun parseSkill(text: String, url: String): Triple<String, String, String> {
        var name = ""
        var desc = ""
        var body = text
        if (text.trimStart().startsWith("---")) {
            val t = text.trimStart().removePrefix("---")
            val end = t.indexOf("\n---")
            if (end >= 0) {
                t.substring(0, end).lines().forEach {
                    if (it.startsWith("name:")) name = it.removePrefix("name:").trim().trim('"', '\'')
                    if (it.startsWith("description:")) desc = it.removePrefix("description:").trim().trim('"', '\'')
                }
                body = t.substring(end + 4).trim()
            }
        }
        if (name.isEmpty()) name = url.substringBeforeLast('/').substringAfterLast('/').ifEmpty { "навык" }
        if (desc.isEmpty()) desc = body.lines().firstOrNull { it.isNotBlank() }?.trim('#', ' ')?.take(120).orEmpty()
        return Triple(name, desc, body)
    }

    /** Текст для системной инструкции: список навыков и MCP-инструментов. */
    fun promptAddon(): String {
        val sb = StringBuilder()
        val sk = skills.filter { it.enabled }
        if (sk.isNotEmpty()) {
            sb.append("Навыки (инструкции под конкретные задачи). Если задача подходит, сначала вызови use_skill(name), прочитай инструкции и следуй им:\n")
            sk.forEach { sb.append("- ${it.name}: ${it.description}\n") }
        }
        val ents = Mcp.entries
        if (ents.isNotEmpty()) {
            sb.append("Подключённые MCP-инструменты (вызываются как обычные):\n")
            ents.take(60).forEach { sb.append("- ${it.exposed}: ${it.tool.description.take(120)}\n") }
        }
        return sb.toString().trim()
    }

    /* ---- MCP ---- */

    fun saveServer(s: McpServer, connect: Boolean = true) {
        val item = if (s.id.isEmpty()) s.copy(id = UUID.randomUUID().toString()) else s
        servers = if (servers.any { it.id == item.id }) servers.map { if (it.id == item.id) item else it } else servers + item
        saveServers()
        if (connect) refreshServer(item.id)
    }

    fun deleteServer(id: String) {
        servers = servers.filter { it.id != id }
        Mcp.forget(id)
        saveServers()
    }

    fun refreshServer(id: String) {
        val s = servers.firstOrNull { it.id == id } ?: return
        if (busy) return
        busy = true
        status = "Подключаюсь к ${s.name}…"
        scope.launch {
            status = try {
                val tools = withContext(Dispatchers.IO) { Mcp.listTools(s) }
                servers = servers.map { if (it.id == id) it.copy(tools = tools) else it }
                saveServers()
                "${s.name}: инструментов ${tools.size}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "${s.name}: ошибка (${e.message ?: e.javaClass.simpleName})"
            } finally {
                busy = false
            }
        }
    }

    /* ---- расписание ---- */

    fun saveSchedule(s: Schedule) {
        val old = schedules.firstOrNull { it.id == s.id }
        val now = System.currentTimeMillis()
        val changed = old == null || old.hour != s.hour || old.minute != s.minute || old.days != s.days || old.enabled != s.enabled
        val base = if (s.id.isEmpty()) s.copy(id = UUID.randomUUID().toString()) else s
        val item = if (changed) base.copy(createdAt = now) else base
        schedules = if (schedules.any { it.id == item.id }) schedules.map { if (it.id == item.id) item else it } else schedules + item
        saveSchedules()
    }

    /** Отмечает, что запланированный запуск в момент at выполнен (чтобы не запускать повторно). */
    fun markRan(id: String, at: Long) {
        schedules = schedules.map { if (it.id == id) it.copy(lastRun = at) else it }
        val a = JSONArray()
        schedules.forEach {
            a.put(
                JSONObject().put("id", it.id).put("name", it.name).put("prompt", it.prompt).put("hour", it.hour).put("minute", it.minute)
                    .put("days", it.days).put("providerId", it.providerId).put("model", it.model)
                    .put("allowActions", it.allowActions).put("enabled", it.enabled)
                    .put("createdAt", it.createdAt).put("lastRun", it.lastRun)
            )
        }
        f("schedules.json").writeText(a.toString())
    }

    fun deleteSchedule(id: String) {
        schedules = schedules.filter { it.id != id }
        saveSchedules()
    }
}

/** Клиент MCP по HTTP (Streamable HTTP). Серверы, запускаемые командой (stdio), на телефоне недоступны. */
object Mcp {
    class Entry(val exposed: String, val server: McpServer, val tool: McpTool)

    @Volatile
    var entries: List<Entry> = emptyList()
        private set

    private val sessions = ConcurrentHashMap<String, String>()
    private val inited = ConcurrentHashMap.newKeySet<String>()
    private var counter = 0

    private fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "srv" }

    fun rebuild() {
        val list = mutableListOf<Entry>()
        for (s in Ext.servers.filter { it.enabled }) {
            for (t in s.tools) {
                val n = ("mcp__" + slug(s.name) + "__" + t.name.replace(Regex("[^A-Za-z0-9_-]"), "_")).take(64)
                list += Entry(n, s, t)
            }
        }
        entries = list
    }

    fun forget(id: String) {
        sessions.remove(id)
        inited.remove(id)
    }

    /** Описания инструментов для запроса к модели. */
    fun schema(): List<JSONObject> = entries.map { e ->
        val params = try { JSONObject(e.tool.schema) } catch (ex: Exception) { JSONObject() }
        if (!params.has("type")) params.put("type", "object")
        if (!params.has("properties")) params.put("properties", JSONObject())
        JSONObject().put("type", "function").put(
            "function",
            JSONObject().put("name", e.exposed)
                .put("description", "[MCP ${e.server.name}] " + e.tool.description.take(900))
                .put("parameters", params),
        )
    }

    private fun headerLines(s: McpServer): List<Pair<String, String>> =
        s.headers.lines().mapNotNull {
            val i = it.indexOf(':')
            if (i <= 0) null else it.substring(0, i).trim() to it.substring(i + 1).trim()
        }

    private fun rpc(s: McpServer, method: String, params: JSONObject?, notify: Boolean = false): JSONObject? {
        val id = if (notify) null else synchronized(this) { ++counter }
        val body = JSONObject().put("jsonrpc", "2.0").put("method", method)
        if (id != null) body.put("id", id)
        if (params != null) body.put("params", params)
        val rb = Request.Builder().url(s.url)
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", "2025-03-26")
            .header("User-Agent", "GreenMain")
            .post(body.toString().toRequestBody(Net.JSON))
        headerLines(s).forEach { (k, v) -> rb.header(k, v) }
        sessions[s.id]?.let { rb.header("Mcp-Session-Id", it) }
        Net.client.newCall(rb.build()).execute().use { r ->
            r.header("Mcp-Session-Id")?.let { sessions[s.id] = it }
            if (notify) return null
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val ct = r.header("Content-Type").orEmpty()
            val src = r.body?.source() ?: throw IOException("пустой ответ")
            val msg: JSONObject = if (ct.contains("event-stream")) {
                var found: JSONObject? = null
                val data = StringBuilder()
                fun flush() {
                    if (data.isNotEmpty()) {
                        try {
                            val j = JSONObject(data.toString())
                            if (j.opt("id") == id) found = j
                        } catch (_: Exception) {
                        }
                        data.setLength(0)
                    }
                }
                while (found == null) {
                    val line = src.readUtf8Line() ?: break
                    if (line.isEmpty()) flush() else if (line.startsWith("data:")) data.append(line.removePrefix("data:").trim())
                }
                flush()
                found ?: throw IOException("нет ответа в потоке")
            } else {
                JSONObject(src.readUtf8())
            }
            msg.optJSONObject("error")?.let { throw IOException(it.optString("message", "ошибка MCP")) }
            return msg.optJSONObject("result") ?: JSONObject()
        }
    }

    private fun initialize(s: McpServer) {
        sessions.remove(s.id)
        rpc(
            s, "initialize",
            JSONObject().put("protocolVersion", "2025-03-26").put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "GreenMain").put("version", "6.5")),
        )
        rpc(s, "notifications/initialized", null, notify = true)
        inited += s.id
    }

    fun listTools(s: McpServer): List<McpTool> {
        initialize(s)
        val out = mutableListOf<McpTool>()
        var cursor: String? = null
        repeat(5) {
            val p = JSONObject().apply { if (cursor != null) put("cursor", cursor) }
            val r = rpc(s, "tools/list", p) ?: return out
            val arr = r.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                out += McpTool(t.getString("name"), t.optString("description"), (t.optJSONObject("inputSchema") ?: JSONObject()).toString())
            }
            cursor = r.optString("nextCursor").ifEmpty { null }
            if (cursor == null) return out
        }
        return out
    }

    fun call(exposed: String, args: JSONObject): String {
        val e = entries.firstOrNull { it.exposed == exposed } ?: throw IllegalArgumentException("MCP-инструмент не найден: $exposed")
        fun go(): String {
            if (e.server.id !in inited) initialize(e.server)
            val r = rpc(e.server, "tools/call", JSONObject().put("name", e.tool.name).put("arguments", args))
                ?: throw IOException("пустой ответ")
            val parts = r.optJSONArray("content") ?: JSONArray()
            val text = (0 until parts.length()).joinToString("\n") {
                val p = parts.getJSONObject(it)
                when (p.optString("type")) {
                    "text" -> p.optString("text")
                    "image" -> "[изображение]"
                    else -> p.toString().take(500)
                }
            }.ifBlank { r.optJSONObject("structuredContent")?.toString() ?: "(пустой результат)" }
            if (r.optBoolean("isError")) throw IllegalStateException(text)
            return text.take(12000)
        }
        return try {
            go()
        } catch (ex: IOException) {
            // Сессия могла устареть: подключаемся заново и повторяем один раз.
            inited.remove(e.server.id)
            go()
        }
    }
}

/** Планировщик: будильники через AlarmManager.setAlarmClock (работают в режиме сна и не требуют особого разрешения). */
object Scheduler {
    const val ACTION = "ru.greenmain.chat.SCHEDULE"

    fun next(s: Schedule, now: Calendar = Calendar.getInstance()): Long? {
        if (s.days and 127 == 0) return null
        for (add in 0..7) {
            val c = (now.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, add)
                set(Calendar.HOUR_OF_DAY, s.hour); set(Calendar.MINUTE, s.minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            val bit = 1 shl ((c.get(Calendar.DAY_OF_WEEK) + 5) % 7) // Пн=0 … Вс=6
            if (c.timeInMillis > now.timeInMillis + 1000 && s.days and bit != 0) return c.timeInMillis
        }
        return null
    }

    /** Последнее запланированное время запуска, которое уже наступило. */
    fun prev(s: Schedule, now: Calendar = Calendar.getInstance()): Long? {
        for (add in 0..7) {
            val c = (now.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, -add)
                set(Calendar.HOUR_OF_DAY, s.hour); set(Calendar.MINUTE, s.minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            val bit = 1 shl ((c.get(Calendar.DAY_OF_WEEK) + 5) % 7)
            if (c.timeInMillis <= now.timeInMillis && s.days and bit != 0) return c.timeInMillis
        }
        return null
    }

    /** Запускает задачи, время которых уже наступило, а запуска не было (будильник не сработал или телефон был выключен). */
    fun checkMissed() {
        val now = System.currentTimeMillis()
        for (s in Ext.schedules) {
            if (!s.enabled) continue
            val p = prev(s) ?: continue
            if (p > s.lastRun && p > s.createdAt && now - p < 12 * 3600_000L) {
                Ext.markRan(s.id, p)
                Core.runScheduled(s)
            }
        }
    }

    private fun pending(ctx: Context, s: Schedule, backup: Boolean = false): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, s.id.hashCode() + if (backup) 1 else 0,
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION).putExtra("id", s.id).putExtra("backup", backup),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun rescheduleAll(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (s in Ext.schedules) {
            val pi = pending(ctx, s)
            val bk = pending(ctx, s, backup = true)
            am.cancel(pi)
            am.cancel(bk)
            if (!s.enabled) continue
            val at = next(s) ?: continue
            val show = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            try {
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
            } catch (e: SecurityException) {
                // нет права на точные будильники — сработает запасной
            }
            try {
                // Запасной будильник через 2 минуты: сработает, даже если основной потерялся.
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at + 120_000L, bk)
            } catch (e: Exception) {
            }
        }
    }

    fun describe(s: Schedule): String {
        val names = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
        val d = if (s.days and 127 == 127) "каждый день" else names.filterIndexed { i, _ -> s.days and (1 shl i) != 0 }.joinToString(", ")
        return "%02d:%02d, %s".format(s.hour, s.minute, d)
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        Core.init(app)
        Prefs(app).lastAlarm = System.currentTimeMillis()
        Scheduler.checkMissed() // запускает то, что пора запустить, и не дублирует уже выполненное
        Scheduler.rescheduleAll(app) // следующий запуск
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        Core.init(app)
        Scheduler.rescheduleAll(app)
        Scheduler.checkMissed()
    }
}
