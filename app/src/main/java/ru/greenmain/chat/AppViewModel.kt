package ru.greenmain.chat

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import java.util.UUID

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    private val store = LocalStore(app)

    var chats by mutableStateOf<List<Chat>>(emptyList())
        private set
    var currentChatId by mutableStateOf<String?>(null)
    var showSettings by mutableStateOf(false)
    var sending by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    val visibleChats: List<Chat>
        get() = chats.filter { !it.deleted }.sortedByDescending { it.updatedAt }

    init {
        chats = store.load()
    }

    private fun commit(list: List<Chat>) {
        chats = list
        store.save(list)
    }

    private fun update(id: String, f: (Chat) -> Chat): Chat? {
        var result: Chat? = null
        val list = chats.map {
            if (it.id == id) f(it).also { c -> result = c } else it
        }
        if (result == null) return null
        commit(list)
        return result
    }

    fun newChat() {
        val now = System.currentTimeMillis()
        val c = Chat(UUID.randomUUID().toString(), "Новый чат", emptyList(), now, now)
        commit(chats + c)
        currentChatId = c.id
    }

    fun deleteChat(id: String) {
        commit(chats.filter { it.id != id })
        if (currentChatId == id) currentChatId = null
    }

    fun send(text: String) {
        val id = currentChatId ?: return
        val t = text.trim()
        if (t.isEmpty() || sending) return
        val now = System.currentTimeMillis()
        val userMsg = Message(UUID.randomUUID().toString(), "user", t, now)
        update(id) {
            it.copy(
                title = if (it.messages.isEmpty()) t.take(40) else it.title,
                messages = it.messages + userMsg,
                updatedAt = now,
            )
        } ?: return
        requestReply(id)
    }

    /** Повторить запрос, если последним в чате осталось сообщение пользователя. */
    fun retry() {
        val id = currentChatId ?: return
        if (sending) return
        requestReply(id)
    }

    private fun requestReply(id: String) {
        val chat = chats.firstOrNull { it.id == id } ?: return
        sending = true
        viewModelScope.launch {
            try {
                val reply = ModelClient.ask(prefs.modelUrl, prefs.apiKey, prefs.modelName, prefs.systemPrompt, chat.messages)
                val m = Message(
                    UUID.randomUUID().toString(),
                    "assistant",
                    reply.ifBlank { "(пустой ответ)" },
                    System.currentTimeMillis(),
                )
                update(id) { it.copy(messages = it.messages + m, updatedAt = m.ts) }
            } catch (e: Exception) {
                message = "Ошибка: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                sending = false
            }
        }
    }

    fun saveSettings(modelUrl: String, apiKey: String, modelName: String, systemPrompt: String) {
        prefs.modelUrl = modelUrl
        prefs.apiKey = apiKey
        prefs.modelName = modelName
        prefs.systemPrompt = systemPrompt
        showSettings = false
    }
}
