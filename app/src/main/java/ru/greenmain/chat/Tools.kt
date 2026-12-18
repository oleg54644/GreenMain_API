package ru.greenmain.chat

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Вызов инструмента, который запросила модель. [native] — пришёл через поле tool_calls, иначе из текста. */
data class ToolCall(val id: String, val name: String, val args: String, val native: Boolean)

fun toolCallsJson(calls: List<ToolCall>): String {
    val arr = JSONArray()
    calls.forEach {
        arr.put(
            JSONObject()
                .put("id", it.id)
                .put("type", "function")
                .put("function", JSONObject().put("name", it.name).put("arguments", it.args.ifBlank { "{}" }))
        )
    }
    return arr.toString()
}

/** Инструменты агента. Все файловые операции ограничены рабочей папкой приложения. */
object Tools {
    val EDIT_TOOLS = setOf("write_file", "edit_file", "git_clone")
    val EXEC_TOOLS = setOf("run_command", "git_commit", "git_pr")
    val WRITE_TOOLS = EDIT_TOOLS + EXEC_TOOLS

    fun isExec(name: String) = name in EXEC_TOOLS || name.startsWith("mcp__")
    fun isWrite(name: String) = name in WRITE_TOOLS || name.startsWith("mcp__")
    private const val MAX_OUT = 12000

    fun workspace(ctx: Context): File = File(ctx.filesDir, "workspace").also { it.mkdirs() }

    private fun p(type: String, desc: String) = JSONObject().put("type", type).put("description", desc)

    private fun tool(name: String, desc: String, props: JSONObject, required: List<String>) = JSONObject()
        .put("type", "function")
        .put(
            "function",
            JSONObject()
                .put("name", name)
                .put("description", desc)
                .put(
                    "parameters",
                    JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required))
                )
        )

    fun schema(): JSONArray = JSONArray().apply {
        if (Ext.skills.any { it.enabled }) {
            put(tool("use_skill", "Получить инструкции навыка по его имени.",
                JSONObject().put("name", p("string", "Имя навыка")), listOf("name")))
        }
        Mcp.schema().forEach { put(it) }
        put(tool("list_files", "Показать файлы и папки в рабочей папке.",
            JSONObject().put("path", p("string", "Путь относительно рабочей папки. По умолчанию «.»")), listOf()))
        put(tool("read_file", "Прочитать текстовый файл с номерами строк. Файлы Word, PowerPoint, Excel и OpenDocument читает как текст.",
            JSONObject()
                .put("path", p("string", "Путь к файлу"))
                .put("offset", p("integer", "С какой строки начать (с 1)"))
                .put("limit", p("integer", "Сколько строк прочитать")),
            listOf("path")))
        put(tool("write_file", "Создать файл или полностью перезаписать его.",
            JSONObject().put("path", p("string", "Путь к файлу")).put("content", p("string", "Содержимое файла")),
            listOf("path", "content")))
        put(tool("edit_file", "Заменить фрагмент текста в файле. old_string должен встречаться ровно один раз.",
            JSONObject()
                .put("path", p("string", "Путь к файлу"))
                .put("old_string", p("string", "Что заменить (точное совпадение)"))
                .put("new_string", p("string", "На что заменить"))
                .put("replace_all", p("boolean", "Заменить все вхождения")),
            listOf("path", "old_string", "new_string")))
        put(tool("search", "Найти текст по регулярному выражению во всех файлах папки.",
            JSONObject()
                .put("pattern", p("string", "Регулярное выражение"))
                .put("path", p("string", "Где искать. По умолчанию «.»")),
            listOf("pattern")))
        put(tool("fetch_url", "Скачать веб-страницу или API и вернуть текст.",
            JSONObject().put("url", p("string", "Адрес http или https")), listOf("url")))
        put(tool("run_command", "Выполнить команду оболочки Android (sh) в рабочей папке. Лимит 30 секунд.",
            JSONObject().put("command", p("string", "Команда")), listOf("command")))
        put(tool("git_clone", "Скачать репозиторий GitHub в папку repos/<имя>. Нужен токен GitHub в настройках.",
            JSONObject()
                .put("repo", p("string", "владелец/имя"))
                .put("branch", p("string", "Ветка. По умолчанию основная")),
            listOf("repo")))
        put(tool("git_status", "Показать, какие файлы в склонированном репозитории новые, изменены или удалены.",
            JSONObject().put("dir", p("string", "Папка репозитория, например repos/app")), listOf("dir")))
        put(tool("git_commit", "Отправить все изменения репозитория на GitHub одним коммитом. Можно создать новую ветку.",
            JSONObject()
                .put("dir", p("string", "Папка репозитория"))
                .put("message", p("string", "Сообщение коммита"))
                .put("branch", p("string", "Новая ветка (необязательно)")),
            listOf("dir", "message")))
        put(tool("git_pr", "Создать pull request из текущей ветки репозитория в основную.",
            JSONObject()
                .put("dir", p("string", "Папка репозитория"))
                .put("title", p("string", "Заголовок"))
                .put("body", p("string", "Описание")),
            listOf("dir", "title")))
    }

    val PROMPT = """
Ты работаешь как агент в приложении GreenMain на телефоне. У тебя есть рабочая папка, и ты можешь действовать сам, а не только советовать.
Инструменты:
- list_files(path) — список файлов
- read_file(path, offset, limit) — прочитать файл (docx, pptx, xlsx, odt читает как текст)
- write_file(path, content) — создать или перезаписать файл
- edit_file(path, old_string, new_string, replace_all) — точечная правка файла
- search(pattern, path) — поиск по файлам
- fetch_url(url) — открыть веб-страницу
- run_command(command) — команда оболочки Android (ограниченный набор: ls, cat, grep, mkdir, cp, mv, rm и другое; git, gradle и npm там нет)
- git_clone(repo, branch) — скачать репозиторий GitHub в repos/<имя>
- git_status(dir) — что изменено в репозитории
- git_commit(dir, message, branch) — отправить изменения коммитом (с новой веткой, если указан branch)
- git_pr(dir, title, body) — создать pull request
Работа с Git: клонируй, правь файлы, смотри git_status, коммить в новую ветку и создавай pull request. Не коммить в основную ветку без просьбы пользователя.
Если в рабочей папке есть файл CLAUDE.md, его содержимое — инструкции проекта, следуй им. Запросят «запомни правило для проекта» — запиши его в CLAUDE.md.
Для сложных задач сначала составь короткий список шагов и отмечай выполненные.
Файлы, которые прислал пользователь, лежат в папке uploads/ рабочей папки. Пути с пробелами и скобками в run_command обязательно бери в кавычки. Перед правкой файла прочитай его. Работай по шагам, после каждого результата решай, что делать дальше. Когда задача выполнена, коротко скажи, что сделано.
Если вызов инструментов через API недоступен, вызови инструмент блоком в ответе, по одному за раз, и дождись результата:
```tool
{"name": "read_file", "arguments": {"path": "notes.txt"}}
```
""".trim()

    /** Нужно ли спросить пользователя при данном режиме разрешений. */
    fun needsApproval(name: String, mode: String) = when (mode) {
        "auto" -> false
        "edits" -> isExec(name)
        else -> isWrite(name)
    }

    /** Загружает CLAUDE.md из рабочей папки (инструкции проекта). */
    fun projectNotes(ctx: Context): String {
        val f = File(workspace(ctx), "CLAUDE.md")
        return if (f.isFile) f.readText().take(8000).trim() else ""
    }

    private fun argsOf(raw: String): JSONObject = try {
        JSONObject(raw.ifBlank { "{}" })
    } catch (e: Exception) {
        JSONObject()
    }

    private fun mainArg(name: String, raw: String): String {
        val a = argsOf(raw)
        val v = when (name) {
            "run_command" -> a.optString("command")
            "use_skill" -> a.optString("name")
            "git_clone" -> a.optString("repo")
            "git_status", "git_commit", "git_pr" -> a.optString("dir")
            "fetch_url" -> a.optString("url")
            "search" -> a.optString("pattern")
            else -> if (name.startsWith("mcp__")) a.keys().asSequence().firstOrNull()?.let { a.optString(it) }.orEmpty() else a.optString("path")
        }
        return v.replace('\n', ' ').take(80)
    }

    /** Короткое описание для карточки результата: «read_file · notes.txt». */
    fun summary(name: String, raw: String): String {
        val v = mainArg(name, raw)
        return if (v.isEmpty()) name else "$name · $v"
    }

    /** Текст для строки статуса: «Читает: notes.txt». */
    fun describe(c: ToolCall): String {
        val verb = when (c.name) {
            "list_files" -> "Смотрит файлы"
            "read_file" -> "Читает"
            "write_file" -> "Пишет"
            "edit_file" -> "Правит"
            "search" -> "Ищет"
            "fetch_url" -> "Открывает"
            "run_command" -> "Выполняет"
            "use_skill" -> "Открывает навык"
            "git_clone" -> "Клонирует"
            "git_status" -> "Проверяет изменения"
            "git_commit" -> "Коммитит"
            "git_pr" -> "Создаёт pull request"
            else -> if (c.name.startsWith("mcp__")) "MCP " + c.name.removePrefix("mcp__").replace("__", " · ") else c.name
        }
        val v = mainArg(c.name, c.args)
        return if (v.isEmpty()) verb else "$verb: $v"
    }

    /** Подробности для окна подтверждения. */
    fun detail(c: ToolCall): String {
        val a = argsOf(c.args)
        return when (c.name) {
            "write_file" -> "Файл: ${a.optString("path")}\n\n" + a.optString("content").take(800)
            "edit_file" -> "Файл: ${a.optString("path")}\n\nБыло:\n${a.optString("old_string").take(400)}\n\nСтало:\n${a.optString("new_string").take(400)}"
            "run_command" -> a.optString("command")
            "git_commit" -> "Репозиторий: ${a.optString("dir")}\nВетка: ${a.optString("branch").ifBlank { "текущая" }}\nСообщение: ${a.optString("message")}"
            "git_pr" -> "Репозиторий: ${a.optString("dir")}\n${a.optString("title")}\n\n${a.optString("body").take(400)}"
            else -> c.args
        }
    }

    suspend fun execute(ctx: Context, c: ToolCall): Pair<String, Boolean> = withContext(Dispatchers.IO) {
        try {
            val a = JSONObject(c.args.ifBlank { "{}" })
            val out = when (c.name) {
                "list_files" -> listFiles(ctx, a.optString("path", "."))
                "read_file" -> readFile(ctx, a.getString("path"), a.optInt("offset", 1), a.optInt("limit", 2000))
                "write_file" -> writeFile(ctx, a.getString("path"), a.getString("content"))
                "edit_file" -> editFile(
                    ctx, a.getString("path"), a.getString("old_string"), a.getString("new_string"),
                    a.optBoolean("replace_all", false),
                )
                "search" -> search(ctx, a.getString("pattern"), a.optString("path", "."))
                "fetch_url" -> fetchUrl(a.getString("url"))
                "run_command" -> return@withContext runCommand(ctx, a.getString("command"))
                "use_skill" -> Ext.skillBody(a.getString("name"))
                "git_clone" -> GitHub.clone(ctx, workspace(ctx), a.getString("repo"), a.optString("branch"))
                "git_status" -> GitHub.status(workspace(ctx), a.getString("dir"))
                "git_commit" -> GitHub.commit(ctx, workspace(ctx), a.getString("dir"), a.getString("message"), a.optString("branch"))
                "git_pr" -> GitHub.pullRequest(ctx, workspace(ctx), a.getString("dir"), a.getString("title"), a.optString("body"))
                else -> {
                    if (c.name.startsWith("mcp__")) return@withContext cap(Mcp.call(c.name, a)) to false
                    return@withContext "Неизвестный инструмент: ${c.name}" to true
                }
            }
            out to false
        } catch (e: CancellationException) {
            throw e
        } catch (e: org.json.JSONException) {
            "Ошибка: некорректные аргументы инструмента (${e.message})" to true
        } catch (e: Exception) {
            "Ошибка: ${e.message ?: e.javaClass.simpleName}" to true
        }
    }

    private fun resolve(ctx: Context, rel: String): File {
        val ws = workspace(ctx).canonicalFile
        var r = rel.trim()
        if (r.startsWith(ws.path)) r = r.removePrefix(ws.path)
        r = r.trimStart('/')
        val f = File(ws, r.ifEmpty { "." }).canonicalFile
        if (f.path != ws.path && !f.path.startsWith(ws.path + File.separator)) {
            throw IllegalArgumentException("путь вне рабочей папки")
        }
        return f
    }

    private fun rel(ctx: Context, f: File): String {
        val ws = workspace(ctx).canonicalFile
        val r = f.relativeTo(ws).path
        return r.ifEmpty { "." }
    }

    private fun cap(s: String): String =
        if (s.length > MAX_OUT) s.take(MAX_OUT) + "\n…[обрезано, всего ${s.length} символов]" else s

    private fun listFiles(ctx: Context, path: String): String {
        val f = resolve(ctx, path)
        if (!f.exists()) throw IllegalArgumentException("не найдено: $path")
        if (f.isFile) return "${rel(ctx, f)}  (${f.length()} байт)"
        val items = f.walkTopDown().maxDepth(2).filter { it != f }.take(300).map {
            if (it.isDirectory) rel(ctx, it) + "/" else rel(ctx, it) + "  (${it.length()} байт)"
        }.toList()
        return if (items.isEmpty()) "(папка пуста)" else items.joinToString("\n")
    }

    private fun isBinary(f: File): Boolean = try {
        f.inputStream().use { s ->
            val buf = ByteArray(4096)
            val n = s.read(buf)
            n > 0 && buf.take(n).any { it == 0.toByte() }
        }
    } catch (e: Exception) {
        false
    }

    private fun readFile(ctx: Context, path: String, offset: Int, limit: Int): String {
        val f = resolve(ctx, path)
        if (!f.isFile) throw IllegalArgumentException("файл не найден: $path")
        if (f.length() > 50_000_000) throw IllegalArgumentException("файл слишком большой")
        val office = f.name.substringAfterLast('.', "").lowercase() in Docs.EXT
        if (office) {
            return cap(Docs.text(f) ?: throw IllegalArgumentException("не удалось прочитать текст из файла"))
        }
        if (isBinary(f)) {
            throw IllegalArgumentException(
                "это двоичный файл, текст из него прочитать нельзя. " +
                    "Word, PowerPoint, Excel и OpenDocument читаются этим инструментом как текст; " +
                    "PDF и картинки модель видит только во вложении сообщения"
            )
        }
        if (f.length() > 5_000_000) throw IllegalArgumentException("файл слишком большой")
        val lines = f.readLines()
        val from = (offset - 1).coerceAtLeast(0)
        val to = (from + limit.coerceAtLeast(1)).coerceAtMost(lines.size)
        if (from >= lines.size && lines.isNotEmpty()) return "(в файле всего ${lines.size} строк)"
        if (lines.isEmpty()) return "(файл пуст)"
        val sb = StringBuilder()
        for (i in from until to) sb.append(String.format("%5d\t%s\n", i + 1, lines[i]))
        if (to < lines.size) sb.append("…[показано ${to - from} из ${lines.size} строк]")
        return cap(sb.toString())
    }

    private fun writeFile(ctx: Context, path: String, content: String): String {
        val f = resolve(ctx, path)
        if (f.isDirectory) throw IllegalArgumentException("это папка: $path")
        f.parentFile?.mkdirs()
        f.writeText(content)
        return "Файл записан: ${rel(ctx, f)} (${content.toByteArray().size} байт)"
    }

    private fun editFile(ctx: Context, path: String, old: String, new: String, all: Boolean): String {
        val f = resolve(ctx, path)
        if (!f.isFile) throw IllegalArgumentException("файл не найден: $path")
        if (old.isEmpty()) throw IllegalArgumentException("old_string пустой")
        val text = f.readText()
        val count = Regex(Regex.escape(old)).findAll(text).count()
        if (count == 0) throw IllegalArgumentException("old_string не найден в файле")
        if (count > 1 && !all) throw IllegalArgumentException("old_string встречается $count раз, уточните фрагмент или задайте replace_all")
        f.writeText(if (all) text.replace(old, new) else text.replaceFirst(old, new))
        return "Файл изменён: ${rel(ctx, f)} (замен: ${if (all) count else 1})"
    }

    private fun search(ctx: Context, pattern: String, path: String): String {
        val re = Regex(pattern, RegexOption.IGNORE_CASE)
        val root = resolve(ctx, path)
        if (!root.exists()) throw IllegalArgumentException("не найдено: $path")
        val out = StringBuilder()
        var n = 0
        for (f in root.walkTopDown()) {
            if (!f.isFile || f.length() > 1_000_000 || isBinary(f)) continue
            val lines = try { f.readLines() } catch (e: Exception) { continue }
            for ((i, line) in lines.withIndex()) {
                if (re.containsMatchIn(line)) {
                    out.append(rel(ctx, f)).append(':').append(i + 1).append(": ").append(line.take(200)).append('\n')
                    if (++n >= 200) return cap(out.toString() + "…[достигнут лимит 200 совпадений]")
                }
            }
        }
        return if (n == 0) "Совпадений нет" else cap(out.toString())
    }

    private fun htmlToText(html: String): String = html
        .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?s)<!--.*?-->"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>|</h[1-6]>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n\\s*\\n+"), "\n\n")
        .trim()

    private fun fetchUrl(url: String): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw IllegalArgumentException("нужен адрес http или https")
        }
        val req = Request.Builder().url(url).header("User-Agent", "GreenMain/1.0").build()
        Net.client.newCall(req).execute().use { r ->
            val src = r.body?.source() ?: return "HTTP ${r.code}: пустой ответ"
            src.request(1_500_000L)
            val raw = src.buffer.snapshot().utf8()
            val ct = r.header("Content-Type").orEmpty()
            val text = if (ct.contains("html", true) || raw.trimStart().startsWith("<")) htmlToText(raw) else raw
            return cap("HTTP ${r.code}\n$text")
        }
    }

    private suspend fun runCommand(ctx: Context, cmd: String): Pair<String, Boolean> {
        val ws = workspace(ctx)
        val pb = ProcessBuilder("/system/bin/sh", "-c", cmd).directory(ws).redirectErrorStream(true)
        pb.environment()["HOME"] = ws.path
        val proc = pb.start()
        proc.outputStream.close()
        val sb = StringBuilder()
        val reader = thread(isDaemon = true) {
            try {
                proc.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(2048)
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        synchronized(sb) { if (sb.length < MAX_OUT * 2) sb.append(buf, 0, n) }
                    }
                }
            } catch (e: Exception) {
                // поток закрыт вместе с процессом
            }
        }
        val start = System.currentTimeMillis()
        var timedOut = false
        try {
            while (proc.isAlive) {
                if (System.currentTimeMillis() - start > 30_000) {
                    timedOut = true
                    break
                }
                delay(50)
            }
        } finally {
            if (proc.isAlive) proc.destroyForcibly()
        }
        reader.join(500)
        val code = if (timedOut) -1 else try {
            proc.waitFor(1, TimeUnit.SECONDS)
            proc.exitValue()
        } catch (e: Exception) {
            -1
        }
        val text = synchronized(sb) { sb.toString() }.trimEnd()
        val tail = if (timedOut) "\n[превышено время 30 с, процесс остановлен]" else "\n[код выхода: $code]"
        return cap(if (text.isEmpty()) "(нет вывода)$tail" else text + tail) to (timedOut || code != 0)
    }
}

/** Вызов инструментов текстом — на случай, если модель или сервис не поддерживают tools. */
object TextTools {
    private val fence = Regex("```tool\\s*\\n(.*?)```", RegexOption.DOT_MATCHES_ALL)
    private val tag = Regex("<tool_call>(.*?)</tool_call>", RegexOption.DOT_MATCHES_ALL)

    fun parse(text: String): List<ToolCall> {
        val out = mutableListOf<ToolCall>()
        val found = fence.findAll(text).toList() + tag.findAll(text).toList()
        for (m in found) {
            try {
                val o = JSONObject(m.groupValues[1].trim())
                val name = o.optString("name")
                if (name.isEmpty()) continue
                val args = o.opt("arguments") ?: o.opt("parameters")
                val s = when (args) {
                    is JSONObject -> args.toString()
                    is String -> args
                    else -> "{}"
                }
                out.add(ToolCall("text_" + UUID.randomUUID().toString().take(8), name, s, false))
            } catch (e: Exception) {
                // не похоже на вызов инструмента — пропускаем
            }
        }
        return out
    }

    fun strip(text: String): String = text.replace(fence, "").replace(tag, "").trim()
}
