package ru.greenmain.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Message(val id: String, val role: String, val content: String, val ts: Long)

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

fun JSONObject.toMessage(): Message =
    Message(getString("id"), getString("role"), getString("content"), optLong("ts"))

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
class Prefs(ctx: Context) {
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
