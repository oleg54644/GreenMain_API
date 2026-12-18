package ru.greenmain.chat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject
import android.util.Base64
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class ApiException(message: String, val code: Int = 0) : Exception(message)

object Net {
    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Клиент без прокси: для загрузки подписки. */
    val direct: OkHttpClient get() = base

    /** Основной клиент. Если включён прокси, трафик идёт через локальный SOCKS ядра Xray. */
    @Volatile
    var client: OkHttpClient = base

    val JSON = "application/json; charset=utf-8".toMediaType()

    fun setProxy(port: Int) {
        client = if (port <= 0) base else base.newBuilder()
            .proxy(java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", port)))
            .addInterceptor { chain ->
                ProxyCtl.ensureRunning()
                chain.proceed(chain.request())
            }
            .build()
    }
}

/**
 * Adresas "auto+gist:<GIST_ID>" nurodo į Gist su failu url.txt, kuriame draugo programa (tunelis.py)
 * laiko dabartinį tunelio adresą. Adresas paimamas užklausos metu ir perskaitomas iš naujo, kai tunelis nebeatsako.
 */
object UrlResolver {
    private const val PREFIX = "auto+gist:"
    private const val TTL_MS = 4 * 60_000L
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    fun isAuto(raw: String) = raw.trim().startsWith(PREFIX)

    private fun gistId(raw: String) = raw.trim().removePrefix(PREFIX).trim()

    fun resolve(raw: String): String {
        if (!isAuto(raw)) return raw
        val id = gistId(raw)
        if (!Regex("[0-9a-fA-F]{8,64}").matches(id)) throw ApiException("Neteisingas Gist ID: $id")
        val hit = cache[id]
        if (hit != null && System.currentTimeMillis() - hit.second < TTL_MS) return hit.first
        return try {
            val req = Request.Builder().url("https://api.github.com/gists/$id")
                .header("Accept", "application/vnd.github+json").header("User-Agent", "GreenMain").build()
            Net.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw java.io.IOException("Gist: HTTP ${r.code}")
                val content = JSONObject(r.body?.string().orEmpty())
                    .getJSONObject("files").getJSONObject("url.txt").getString("content").trim()
                if (!content.startsWith("https://")) throw java.io.IOException("Gist url.txt: reikia https adreso")
                cache[id] = content to System.currentTimeMillis()
                content
            }
        } catch (e: Exception) {
            // Jei GitHub nepasiekiamas, naudojame paskutinį žinomą adresą.
            hit?.first ?: throw java.io.IOException("Nepavyko gauti adreso iš Gist: ${e.message}")
        }
    }

    /** Kitą kartą adresas bus paimtas iš naujo. */
    fun invalidate(raw: String) {
        if (isAuto(raw)) cache.remove(gistId(raw))
    }

    /** HTTP kodai, kai tunelis nebeveikia (jo adresas pasikeitė). */
    val DEAD = setOf(404, 502, 503, 504, 530)
}

data class ModelResult(
    val content: String,
    val reasoning: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val toolCalls: List<ToolCall> = emptyList(),
)

private fun JSONObject.str(key: String): String = if (isNull(key)) "" else optString(key, "")

private class ToolAcc {
    var id = ""
    var name = ""
    val args = StringBuilder()
}

/** Общение с моделью (формат OpenAI-совместимого chat completions, ответ потоком). */
object ModelClient {

    /** Превращает историю чата в массив сообщений API, включая вызовы инструментов. */
    fun buildMessages(systemPrompt: String, history: List<Message>): JSONArray {
        val a = JSONArray()
        if (systemPrompt.isNotBlank()) {
            a.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        // Картинки прикладываем только к последним сообщениям, чтобы запрос не разрастался.
        val withImages = history.filter { it.role == "user" && it.attachments.isNotEmpty() }
            .takeLast(3).map { it.id }.toSet()
        for (m in history) {
            when {
                m.role == "user" && m.attachments.isNotEmpty() -> a.put(userWithAttachments(m, m.id in withImages))
                m.role == "tool" && m.toolCallId.isNotEmpty() -> a.put(
                    JSONObject().put("role", "tool").put("tool_call_id", m.toolCallId).put("content", m.content)
                )
                m.role == "tool" -> a.put(
                    JSONObject().put("role", "user")
                        .put("content", "Результат инструмента ${m.toolName}:\n${m.content}")
                )
                m.role == "assistant" && m.toolCalls.isNotEmpty() -> a.put(
                    JSONObject().put("role", "assistant").put("content", m.content)
                        .put("tool_calls", JSONArray(m.toolCalls))
                )
                else -> a.put(JSONObject().put("role", m.role).put("content", m.content))
            }
        }
        return a
    }

    private fun userWithAttachments(m: Message, images: Boolean): JSONObject {
        val sb = StringBuilder(m.content)
        val imgs = ArrayList<JSONObject>()
        for (at in parseAttachments(m.attachments)) {
            sb.append("\n\n[Вложение: ").append(at.name)
            if (at.note.isNotEmpty()) sb.append(" — ").append(at.note)
            if (at.ws.isNotEmpty()) sb.append("; в рабочей папке: ").append(at.ws)
            sb.append("]")
            if (at.textPath.isNotEmpty()) {
                val t = runCatching { File(at.textPath).readText() }.getOrDefault("")
                if (t.isNotEmpty()) {
                    sb.append("\n```\n").append(t.take(60000))
                    if (t.length > 60000) sb.append("\n…[обрезано]")
                    sb.append("\n```")
                }
            }
            if (at.paths.isNotEmpty()) {
                if (images) {
                    for (p in at.paths) {
                        val bytes = runCatching { File(p).readBytes() }.getOrNull() ?: continue
                        imgs.add(
                            JSONObject().put("type", "image_url").put(
                                "image_url",
                                JSONObject().put("url", "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)),
                            )
                        )
                    }
                } else {
                    sb.append(" (изображение из старого сообщения не прикладывается)")
                }
            }
        }
        if (imgs.isEmpty()) return JSONObject().put("role", "user").put("content", sb.toString())
        val parts = JSONArray().put(JSONObject().put("type", "text").put("text", sb.toString().ifBlank { " " }))
        imgs.forEach { parts.put(it) }
        return JSONObject().put("role", "user").put("content", parts)
    }

    /**
     * Отправляет историю и получает ответ потоком.
     * [onUpdate] вызывается по мере поступления текста: (ответ, размышления).
     */
    suspend fun stream(
        url: String,
        apiKey: String,
        modelName: String,
        systemPrompt: String,
        history: List<Message>,
        tools: JSONArray?,
        onUpdate: (String, String) -> Unit,
    ): ModelResult = withContext(Dispatchers.IO) {
        if (url.isBlank()) throw ApiException("Укажите ссылку на модель в настройках")
        try {
            request(url, apiKey, modelName, systemPrompt, history, tools, true, onUpdate)
        } catch (e: ApiException) {
            val bad = e.code == 400 || e.code == 422
            if (bad && (e.message ?: "").contains("stream_options")) {
                request(url, apiKey, modelName, systemPrompt, history, tools, false, onUpdate)
            } else {
                throw e
            }
        }
    }

    private suspend fun request(
        url: String,
        apiKey: String,
        modelName: String,
        systemPrompt: String,
        history: List<Message>,
        tools: JSONArray?,
        includeUsage: Boolean,
        onUpdate: (String, String) -> Unit,
    ): ModelResult {
        val body = JSONObject()
            .put("messages", buildMessages(systemPrompt, history))
            .put("stream", true)
        if (includeUsage) body.put("stream_options", JSONObject().put("include_usage", true))
        if (modelName.isNotBlank()) body.put("model", modelName)
        if (tools != null && tools.length() > 0) {
            body.put("tools", tools)
            body.put("tool_choice", "auto")
        }

        val rb = Request.Builder()
            .url(normalizeUrl(UrlResolver.resolve(url)))
            .post(body.toString().toRequestBody(Net.JSON))
            .header("Accept", "text/event-stream")
        if (apiKey.isNotBlank()) {
            rb.header("Authorization", "Bearer $apiKey")
            rb.header("x-api-key", apiKey)
        }

        val call = Net.client.newCall(rb.build())
        val job = currentCoroutineContext()[Job]
        val handle = job?.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
        try {
            return call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val t = resp.body?.string().orEmpty()
                    if (UrlResolver.isAuto(url) && resp.code in UrlResolver.DEAD) {
                        UrlResolver.invalidate(url)
                        throw java.io.IOException("Tunelis neatsako (HTTP ${resp.code})")
                    }
                    throw ApiException("Модель ответила ${resp.code}: ${t.take(300)}", resp.code)
                }
                val rbody = resp.body ?: throw ApiException("Пустой ответ сервера")
                val ct = resp.header("Content-Type").orEmpty()
                if (ct.contains("event-stream")) {
                    readStream(rbody.source(), onUpdate)
                } else {
                    readJson(rbody.string())
                }
            }
        } catch (e: java.io.IOException) {
            UrlResolver.invalidate(url)
            throw e
        } finally {
            handle?.dispose()
        }
    }

    private fun finishCalls(acc: Map<Int, ToolAcc>): List<ToolCall> =
        acc.toSortedMap().values.filter { it.name.isNotEmpty() }.map {
            ToolCall(
                id = it.id.ifEmpty { "call_" + UUID.randomUUID().toString().take(8) },
                name = it.name,
                args = it.args.toString().ifBlank { "{}" },
                native = true,
            )
        }

    private fun readStream(source: BufferedSource, onUpdate: (String, String) -> Unit): ModelResult {
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val acc = HashMap<Int, ToolAcc>()
        var pt = 0
        var ct = 0
        while (true) {
            val line = source.readUtf8Line() ?: break
            if (!line.startsWith("data:")) continue
            val payload = line.substring(5).trim()
            if (payload.isEmpty()) continue
            if (payload == "[DONE]") break
            val o = try {
                JSONObject(payload)
            } catch (e: Exception) {
                continue
            }
            val err = o.optJSONObject("error")
            if (err != null) throw ApiException(err.optString("message", payload).take(300))
            val usage = o.optJSONObject("usage")
            if (usage != null) {
                pt = usage.optInt("prompt_tokens", pt)
                ct = usage.optInt("completion_tokens", ct)
            }
            val delta = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue

            val tcs = delta.optJSONArray("tool_calls")
            if (tcs != null) {
                for (i in 0 until tcs.length()) {
                    val t = tcs.optJSONObject(i) ?: continue
                    val b = acc.getOrPut(t.optInt("index", i)) { ToolAcc() }
                    val tid = t.str("id")
                    if (tid.isNotEmpty()) b.id = tid
                    val f = t.optJSONObject("function")
                    if (f != null) {
                        val n = f.str("name")
                        if (n.isNotEmpty() && b.name.isEmpty()) b.name = n
                        b.args.append(f.str("arguments"))
                    }
                }
            }

            val c = delta.str("content")
            val r = delta.str("reasoning_content").ifEmpty { delta.str("reasoning") }
            if (c.isNotEmpty() || r.isNotEmpty()) {
                content.append(c)
                reasoning.append(r)
                onUpdate(content.toString(), reasoning.toString())
            }
        }
        return ModelResult(content.toString(), reasoning.toString(), pt, ct, finishCalls(acc))
    }

    /** Запасной вариант: сервис проигнорировал stream и вернул обычный JSON. */
    private fun readJson(text: String): ModelResult {
        var reasoning = ""
        var pt = 0
        var ct = 0
        val calls = mutableListOf<ToolCall>()
        try {
            val o = JSONObject(text)
            val usage = o.optJSONObject("usage")
            if (usage != null) {
                pt = usage.optInt("prompt_tokens", 0)
                ct = usage.optInt("completion_tokens", 0)
            }
            val message = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            if (message != null) {
                reasoning = message.str("reasoning_content").ifEmpty { message.str("reasoning") }
                val tcs = message.optJSONArray("tool_calls")
                if (tcs != null) {
                    for (i in 0 until tcs.length()) {
                        val t = tcs.optJSONObject(i) ?: continue
                        val f = t.optJSONObject("function") ?: continue
                        val name = f.str("name")
                        if (name.isEmpty()) continue
                        calls.add(
                            ToolCall(
                                t.str("id").ifEmpty { "call_" + UUID.randomUUID().toString().take(8) },
                                name,
                                f.str("arguments").ifBlank { "{}" },
                                true,
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            // оставляем значения по умолчанию
        }
        val reply = if (calls.isNotEmpty()) {
            try {
                JSONObject(text).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.str("content").orEmpty()
            } catch (e: Exception) {
                ""
            }
        } else {
            extractReply(text)
        }
        return ModelResult(reply, reasoning, pt, ct, calls)
    }

    /** Если указан только адрес (например .../v1), дописывает /chat/completions. */
    fun normalizeUrl(raw: String): String {
        val u = raw.trim().trimEnd('/')
        val path = runCatching { java.net.URI(u).path }.getOrNull().orEmpty()
        return when {
            u.endsWith("/chat/completions") || u.endsWith("/completions") -> u
            u.endsWith("/v1") -> "$u/chat/completions"
            path.isEmpty() -> "$u/v1/chat/completions"
            else -> u
        }
    }

    /** Загружает список моделей провайдера (GET .../models). */
    suspend fun fetchModels(url: String, apiKey: String): List<String> = withContext(Dispatchers.IO) {
        if (url.isBlank()) throw ApiException("Укажите ссылку")
        val base = UrlResolver.resolve(url).trim().trimEnd('/').removeSuffix("/chat/completions").removeSuffix("/completions").trimEnd('/')
        val candidates = if (base.endsWith("/v1")) listOf("$base/models") else listOf("$base/models", "$base/v1/models")
        var lastError = "список моделей не найден"
        for (u in candidates) {
            try {
                val rb = Request.Builder().url(u).get()
                if (apiKey.isNotBlank()) {
                    rb.header("Authorization", "Bearer $apiKey")
                    rb.header("x-api-key", apiKey)
                }
                Net.client.newCall(rb.build()).execute().use { r ->
                    val text = r.body?.string().orEmpty()
                    if (!r.isSuccessful) {
                        lastError = "${r.code}: ${text.take(150)}"
                        return@use
                    }
                    val list = parseModels(text)
                    if (list.isNotEmpty()) return@withContext list
                    lastError = "в ответе нет моделей"
                }
            } catch (e: java.io.IOException) {
                lastError = e.message ?: "нет соединения"
            }
        }
        throw ApiException(lastError)
    }

    private fun parseModels(text: String): List<String> {
        val ids = mutableListOf<String>()
        fun take(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val v = arr.opt(i)
                if (v is String) ids.add(v)
                else if (v is JSONObject) {
                    val s = v.str("id").ifEmpty { v.str("model") }.ifEmpty { v.str("name") }
                    if (s.isNotEmpty()) ids.add(s)
                }
            }
        }
        try {
            val t = text.trim()
            if (t.startsWith("[")) take(JSONArray(t))
            else {
                val o = JSONObject(t)
                take(o.optJSONArray("data"))
                if (ids.isEmpty()) take(o.optJSONArray("models"))
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return ids.distinct()
    }

    /** Достаёт текст ответа из самых распространённых форматов. */
    fun extractReply(text: String): String {
        try {
            val o = JSONObject(text)
            val choice = o.optJSONArray("choices")?.optJSONObject(0)
            if (choice != null) {
                val c = choice.optJSONObject("message")?.str("content").orEmpty()
                if (c.isNotBlank()) return c
                val t = choice.str("text")
                if (t.isNotBlank()) return t
            }
            val anth = o.optJSONArray("content")?.optJSONObject(0)?.str("text").orEmpty()
            if (anth.isNotBlank()) return anth
            for (k in listOf("response", "reply", "text", "output", "answer", "content", "message")) {
                val v = o.opt(k)
                if (v is String && v.isNotBlank()) return v
            }
            return text
        } catch (e: Exception) {
            return text
        }
    }
}
