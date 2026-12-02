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
import java.util.UUID
import java.util.concurrent.TimeUnit

class ApiException(message: String, val code: Int = 0) : Exception(message)

object Net {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
    val JSON = "application/json; charset=utf-8".toMediaType()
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
        for (m in history) {
            when {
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
            .url(normalizeUrl(url))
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
        return if (u.endsWith("/chat/completions") || u.endsWith("/completions")) u
        else if (u.endsWith("/v1")) "$u/chat/completions"
        else u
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
