package ru.greenmain.chat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class ApiException(message: String) : Exception(message)

object Net {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
    val JSON = "application/json; charset=utf-8".toMediaType()
}

/** Общение с моделью по ссылке из настроек (формат OpenAI-совместимого chat completions). */
object ModelClient {
    suspend fun ask(
        url: String,
        apiKey: String,
        modelName: String,
        systemPrompt: String,
        history: List<Message>,
    ): String = withContext(Dispatchers.IO) {
        if (url.isBlank()) throw ApiException("Укажите ссылку на модель в настройках")
        val msgs = JSONArray()
        if (systemPrompt.isNotBlank()) {
            msgs.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        history.forEach { msgs.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val body = JSONObject().put("messages", msgs).put("stream", false)
        if (modelName.isNotBlank()) body.put("model", modelName)

        val rb = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(Net.JSON))
        if (apiKey.isNotBlank()) {
            rb.header("Authorization", "Bearer $apiKey")
            rb.header("x-api-key", apiKey)
        }
        val req = rb.build()
        Net.client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw ApiException("Модель ответила ${resp.code}: ${text.take(300)}")
            }
            extractReply(text)
        }
    }

    /** Достаёт текст ответа из самых распространённых форматов. */
    fun extractReply(text: String): String {
        try {
            val o = JSONObject(text)
            val choice = o.optJSONArray("choices")?.optJSONObject(0)
            if (choice != null) {
                val c = choice.optJSONObject("message")?.optString("content").orEmpty()
                if (c.isNotBlank()) return c
                val t = choice.optString("text")
                if (t.isNotBlank()) return t
            }
            val anth = o.optJSONArray("content")?.optJSONObject(0)?.optString("text").orEmpty()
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
