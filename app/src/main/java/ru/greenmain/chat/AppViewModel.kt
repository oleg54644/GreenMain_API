package ru.greenmain.chat

import android.app.Application
import androidx.lifecycle.AndroidViewModel

/** Тонкая обёртка над [Core]: всё состояние живёт в нём и не зависит от экрана. */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    init {
        Core.init(app)
    }

    val prefs: Prefs get() = Core.prefs
    val chats: List<Chat> get() = Core.chats
    val visibleChats: List<Chat>
        get() = Core.chats.filter { !it.deleted }.sortedByDescending { it.updatedAt }
    val live: Live? get() = Core.live
    val sending: Boolean get() = Core.live != null
    val pending: Pending? get() = Core.pending

    var currentChatId: String?
        get() = Core.currentChatId
        set(v) {
            Core.currentChatId = v
        }
    var showSettings: Boolean
        get() = Core.showSettings
        set(v) {
            Core.showSettings = v
        }
    var message: String?
        get() = Core.message
        set(v) {
            Core.message = v
        }

    fun newChat() = Core.newChat()
    fun deleteChat(id: String) = Core.deleteChat(id)
    fun send(text: String) = Core.send(text)
    fun retry() = Core.retry()
    fun stop() = Core.stop()
    fun answerPending(ok: Boolean) = Core.answerPending(ok)
    fun saveSettings(
        modelUrl: String,
        apiKey: String,
        modelName: String,
        systemPrompt: String,
        agent: Boolean,
        autoApprove: Boolean,
    ) = Core.saveSettings(modelUrl, apiKey, modelName, systemPrompt, agent, autoApprove)
}
