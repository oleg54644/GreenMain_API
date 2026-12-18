package ru.greenmain.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Message(
    val id: String,
    val role: String,
    val content: String,
    val ts: Long,
    val thinking: String = "",
    val thinkMs: Long = 0,
    val totalMs: Long = 0,
    val completionTokens: Int = 0,
    val promptTokens: Int = 0,
    val approx: Boolean = false,
    /** JSON-массив tool_calls в формате API (только для вызовов через API). */
    val toolCalls: String = "",
    val toolCallId: String = "",
    val toolName: String = "",
    val toolArgs: String = "",
    val isError: Boolean = false,
    /** JSON-массив вложений пользователя. */
    val attachments: String = "",
)

data class Chat(
    val id: String,
    val title: String,
    val messages: List<Message>,
    val createdAt: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
)

fun Message.toJson(): JSONObject =
    JSONObject().put("id", id).put("role", role).put("content", content).put("ts", ts)
        .put("thinking", thinking).put("thinkMs", thinkMs).put("totalMs", totalMs)
        .put("completionTokens", completionTokens).put("promptTokens", promptTokens)
        .put("approx", approx)
        .put("toolCalls", toolCalls).put("toolCallId", toolCallId)
        .put("toolName", toolName).put("toolArgs", toolArgs).put("isError", isError)
        .put("attachments", attachments)

fun JSONObject.toMessage(): Message =
    Message(
        getString("id"), getString("role"), getString("content"), optLong("ts"),
        optString("thinking", ""), optLong("thinkMs"), optLong("totalMs"),
        optInt("completionTokens"), optInt("promptTokens"), optBoolean("approx", false),
        optString("toolCalls", ""), optString("toolCallId", ""),
        optString("toolName", ""), optString("toolArgs", ""), optBoolean("isError", false),
        optString("attachments", ""),
    )

fun Chat.toJson(): JSONObject {
    val arr = JSONArray()
    messages.forEach { arr.put(it.toJson()) }
    return JSONObject()
        .put("id", id)
        .put("title", title)
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)
        .put("deleted", deleted)
        .put("messages", arr)
}

fun JSONObject.toChat(): Chat {
    val arr = optJSONArray("messages") ?: JSONArray()
    val list = (0 until arr.length()).map { arr.getJSONObject(it).toMessage() }
    return Chat(
        id = getString("id"),
        title = optString("title", "Новый чат"),
        messages = list,
        createdAt = optLong("createdAt"),
        updatedAt = optLong("updatedAt"),
        deleted = optBoolean("deleted", false),
    )
}

fun chatsToJson(list: List<Chat>): String {
    val arr = JSONArray()
    list.forEach { arr.put(it.toJson()) }
    return arr.toString()
}

fun parseChats(text: String): List<Chat> {
    val arr = JSONArray(text)
    return (0 until arr.length()).map { arr.getJSONObject(it).toChat() }
}

/** Настройки приложения (хранятся на телефоне). */
class Prefs(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("greenmain", Context.MODE_PRIVATE)

    /** Ссылка на ваш сервис с моделью. */
    var modelUrl: String
        get() = sp.getString("modelUrl", "") ?: ""
        set(v) = sp.edit().putString("modelUrl", v.trim()).apply()

    /** Ключ API — уходит в заголовках Authorization и x-api-key. */
    var apiKey: String
        get() = sp.getString("apiKey", "") ?: ""
        set(v) = sp.edit().putString("apiKey", v.trim()).apply()

    /** Необязательное имя модели — передаётся в поле "model". */
    var modelName: String
        get() = sp.getString("modelName", "") ?: ""
        set(v) = sp.edit().putString("modelName", v.trim()).apply()

    var systemPrompt: String
        get() = sp.getString("systemPrompt", "") ?: ""
        set(v) = sp.edit().putString("systemPrompt", v.trim()).apply()

    /** Режим агента: модель может читать и править файлы, искать, открывать ссылки и выполнять команды. */
    var agent: Boolean
        get() = sp.getBoolean("agent", true)
        set(v) = sp.edit().putBoolean("agent", v).apply()

    /** Устаревшее: «не спрашивать». Используется только для переноса в [mode]. */
    var autoApprove: Boolean
        get() = sp.getBoolean("autoApprove", false)
        set(v) = sp.edit().putBoolean("autoApprove", v).apply()

    /** Режим разрешений: manual — спрашивать всё, edits — правки файлов без вопросов, plan — только чтение, auto — без вопросов. */
    var mode: String
        get() = sp.getString("mode", null) ?: if (autoApprove) "auto" else "manual"
        set(v) = sp.edit().putString("mode", v).apply()

    /** Репозиторий и файл настроек задаются в res/values/config.xml и в приложении не меняются. */
    val repo: String get() = ctx.getString(R.string.github_repo)
    val configPath: String get() = ctx.getString(R.string.config_path)

    var proxyEnabled: Boolean
        get() = sp.getBoolean("proxyEnabled", false)
        set(v) = sp.edit().putBoolean("proxyEnabled", v).apply()

    /** Использовать скачанное ядро вместо встроенного. */
    var customCore: Boolean
        get() = sp.getBoolean("customCore", false)
        set(v) = sp.edit().putBoolean("customCore", v).apply()

    var proxyNode: String
        get() = sp.getString("proxyNode", "") ?: ""
        set(v) = sp.edit().putString("proxyNode", v).apply()

    /** Когда в последний раз сработал будильник расписания (для диагностики). */
    var lastAlarm: Long
        get() = sp.getLong("lastAlarm", 0L)
        set(v) = sp.edit().putLong("lastAlarm", v).apply()

    var subUrl: String
        get() = sp.getString("subUrl", "") ?: ""
        set(v) = sp.edit().putString("subUrl", v.trim()).apply()

    /** Токен GitHub для инструментов git_*. */
    var githubToken: String
        get() = sp.getString("githubToken", "") ?: ""
        set(v) = sp.edit().putString("githubToken", v.trim()).apply()

    /** Идентификатор выбранного провайдера. */
    var activeProvider: String
        get() = sp.getString("activeProvider", "") ?: ""
        set(v) = sp.edit().putString("activeProvider", v).apply()

    /** "" — пробуем tools через API, "text" — сервис их не принял, вызываем текстом. */
    var toolMode: String
        get() = sp.getString("toolMode", "") ?: ""
        set(v) = sp.edit().putString("toolMode", v).apply()
}

/** Провайдер модели: ссылка, ключ и список моделей, сохранённый на телефоне. */
data class Provider(
    val id: String,
    val name: String,
    val url: String,
    val apiKey: String,
    val models: List<String>,
    val selected: String,
)

fun hostOf(url: String): String =
    runCatching { java.net.URI(url.trim()).host }.getOrNull().orEmpty()

class ProviderStore(ctx: Context) {
    private val file = File(ctx.filesDir, "providers.json")

    @Synchronized
    fun load(): List<Provider> = try {
        if (!file.exists()) emptyList() else {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                val ms = o.optJSONArray("models") ?: JSONArray()
                Provider(
                    o.getString("id"), o.optString("name"), o.optString("url"), o.optString("apiKey"),
                    (0 until ms.length()).map { i -> ms.getString(i) }, o.optString("selected"),
                )
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun save(list: List<Provider>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)
                    .put("apiKey", it.apiKey).put("models", JSONArray(it.models)).put("selected", it.selected)
            )
        }
        val tmp = File(file.parentFile, "providers.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
    }
}

/** Хранилище чатов на телефоне. */
class LocalStore(ctx: Context) {
    private val file = File(ctx.filesDir, "chats.json")

    @Synchronized
    fun load(): List<Chat> = try {
        if (file.exists()) parseChats(file.readText()) else emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun save(list: List<Chat>) {
        val tmp = File(file.parentFile, "chats.json.tmp")
        tmp.writeText(chatsToJson(list))
        tmp.renameTo(file)
    }
}
