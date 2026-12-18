package ru.greenmain.chat

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/** Ответ, который модель пишет прямо сейчас. */
data class Live(
    val chatId: String,
    val startedAt: Long,
    val thinking: String = "",
    val answer: String = "",
    val answerAt: Long = 0L,
    /** Что делает агент сейчас, например «Читает: notes.txt». */
    val status: String = "",
)

/** Действие, которое ждёт разрешения пользователя. */
data class Pending(
    val chatId: String,
    val title: String,
    val detail: String,
    val decision: CompletableDeferred<Boolean>,
)

/** Делит сырой ответ на (размышления, ответ). Понимает поле reasoning и теги <think>. */
fun splitThinking(raw: String, reasoning: String): Pair<String, String> {
    var think = reasoning
    var answer = raw
    val open = "<think>"
    val close = "</think>"
    val oi = answer.indexOf(open)
    if (oi >= 0) {
        val ci = answer.indexOf(close, oi)
        if (ci >= 0) {
            think += answer.substring(oi + open.length, ci)
            answer = answer.substring(0, oi) + answer.substring(ci + close.length)
        } else {
            think += answer.substring(oi + open.length)
            answer = answer.substring(0, oi)
        }
    } else {
        val ci = answer.indexOf(close)
        if (ci >= 0) {
            think += answer.substring(0, ci)
            answer = answer.substring(ci + close.length)
        }
    }
    return think.trim() to answer.trim()
}

private const val MAX_STEPS = 25

/**
 * Состояние всего приложения. Живёт, пока жив процесс, поэтому ответ продолжает
 * приходить, даже если экран закрыт или приложение свёрнуто.
 */
object Core {
    private lateinit var app: Application
    lateinit var prefs: Prefs
        private set
    private lateinit var store: LocalStore
    private lateinit var providerStore: ProviderStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var inited = false

    var chats by mutableStateOf<List<Chat>>(emptyList())
        private set
    var live by mutableStateOf<Live?>(null)
        private set
    var pending by mutableStateOf<Pending?>(null)
        private set
    var providers by mutableStateOf<List<Provider>>(emptyList())
        private set
    var activeId by mutableStateOf("")
        private set
    /** Идентификатор провайдера, у которого сейчас загружаются модели, или "editor". */
    var loadingModels by mutableStateOf<String?>(null)
        private set
    /** "new" — форма нового провайдера, иначе id редактируемого. */
    var editingProvider by mutableStateOf<String?>(null)
    val activeProvider: Provider?
        get() = providers.firstOrNull { it.id == activeId } ?: providers.firstOrNull()

    private var chatIdState by mutableStateOf<String?>(null)
    var currentChatId: String?
        get() = chatIdState
        set(v) {
            if (v != chatIdState) draft = emptyList()
            chatIdState = v
        }

    /** Вложения, прикреплённые к сообщению, которое ещё не отправлено. */
    var draft by mutableStateOf<List<Attachment>>(emptyList())
        private set
    /** Сколько файлов сейчас обрабатывается. */
    var attaching by mutableStateOf(0)
        private set

    class Pickers(val photo: () -> Unit, val files: () -> Unit, val camera: () -> Unit)
    /** Системные окна выбора фото, файлов и камеры; задаются из MainActivity. */
    var pickers: Pickers? = null

    fun addUris(uris: List<Uri>) {
        for (u in uris) {
            attaching++
            scope.launch {
                try {
                    draft = draft + Attach.process(app, u)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = e.message ?: "Не удалось прикрепить файл"
                } finally {
                    attaching--
                }
            }
        }
    }

    fun addCameraFile(file: File) {
        attaching++
        scope.launch {
            try {
                draft = draft + Attach.processFile(app, file, "photo_" + System.currentTimeMillis() + ".jpg", "image/jpeg")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Не удалось прикрепить снимок"
            } finally {
                attaching--
            }
        }
    }

    fun removeDraft(index: Int) {
        draft = draft.filterIndexed { i, _ -> i != index }
    }
    var showSettings by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)

    /** Найденное обновление (null — нет), прогресс загрузки 0..100 (-1 — не качаем), идёт ли проверка. */
    var update by mutableStateOf<UpdateInfo?>(null)
    var updateProgress by mutableIntStateOf(-1)
    var updateChecking by mutableStateOf(false)
    private var dismissedCode = 0L

    fun checkUpdate(manual: Boolean) {
        if (updateChecking || updateProgress >= 0) return
        updateChecking = true
        scope.launch {
            try {
                val info = withContext(Dispatchers.IO) { Updater.check(app, prefs.repo, prefs.githubToken) }
                if (info == null) {
                    if (manual) message = "Установлена последняя версия (${Updater.currentName(app)})"
                } else if (manual || info.code != dismissedCode) {
                    update = info
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (manual) message = "Не удалось проверить обновления: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                updateChecking = false
            }
        }
    }

    fun dismissUpdate() {
        dismissedCode = update?.code ?: 0L
        update = null
    }

    fun startUpdate() {
        val info = update ?: return
        if (updateProgress >= 0) return
        updateProgress = 0
        scope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    Updater.download(app, info, prefs.githubToken) { updateProgress = it }
                }
                if (Updater.install(app, apk)) update = null
                else message = "Разрешите установку из GreenMain и нажмите «Обновить» ещё раз"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Обновление не удалось: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                updateProgress = -1
            }
        }
    }

    /** Загружает провайдеров (ссылка и ключ) из файла в репозитории и добавляет их на телефон. */
    fun syncProviders() {
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { Updater.fetchConfig(prefs.repo, prefs.configPath, prefs.githubToken) }
                var added = 0
                val touched = mutableListOf<String>()
                var cur = providers
                for ((name, url, key) in list) {
                    val old = cur.firstOrNull { it.url == url }
                    if (old == null) {
                        val p = Provider(UUID.randomUUID().toString(), name.ifBlank { hostOf(url).ifEmpty { "Провайдер" } }, url, key, emptyList(), "")
                        cur = cur + p
                        touched += p.id
                        added++
                    } else {
                        cur = cur.map { if (it.id == old.id) it.copy(apiKey = key.ifBlank { it.apiKey }, name = name.ifBlank { it.name }) else it }
                        touched += old.id
                    }
                }
                commitProviders(cur)
                if (activeId.isEmpty()) cur.firstOrNull()?.let { activeId = it.id; prefs.activeProvider = it.id }
                touched.forEach { refreshModels(it) }
                message = "Из GitHub: провайдеров ${list.size}, новых $added"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Не удалось загрузить настройки: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    /** Открыт ли экран приложения прямо сейчас. */
    @Volatile
    var appVisible = false

    fun init(ctx: Context) {
        if (inited) return
        inited = true
        app = ctx.applicationContext as Application
        prefs = Prefs(app)
        ProxyCtl.init(app, prefs)
        Ext.init(app)
        store = LocalStore(app)
        chats = store.load()
        providerStore = ProviderStore(app)
        providers = providerStore.load()
        activeId = prefs.activeProvider
        if (providers.isEmpty() && prefs.modelUrl.isNotBlank()) {
            // Переносим подключение из прошлой версии в первого провайдера.
            val p = Provider(
                UUID.randomUUID().toString(),
                hostOf(prefs.modelUrl).ifEmpty { "Мой сервис" },
                prefs.modelUrl,
                prefs.apiKey,
                if (prefs.modelName.isNotBlank()) listOf(prefs.modelName) else emptyList(),
                prefs.modelName,
            )
            commitProviders(listOf(p))
            activeId = p.id
            prefs.activeProvider = p.id
            refreshModels(p.id)
        }
        // Каждые 4 минуты обновляем адрес из Gist (auto+gist:...), пока приложение открыто или идёт запрос.
        scope.launch {
            while (true) {
                if (appVisible || live != null) {
                    val autos = providers.map { it.url }.filter { UrlResolver.isAuto(it) }.distinct()
                    if (autos.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            autos.forEach { u ->
                                UrlResolver.invalidate(u)
                                runCatching { UrlResolver.resolve(u) }
                            }
                        }
                    }
                }
                delay(4 * 60_000L)
            }
        }
        checkUpdate(false)
        Scheduler.rescheduleAll(app)
        Scheduler.checkMissed()
    }

    private fun commitProviders(list: List<Provider>) {
        providers = list
        providerStore.save(list)
    }

    fun selectModel(providerId: String, model: String) {
        activeId = providerId
        prefs.activeProvider = providerId
        commitProviders(providers.map { if (it.id == providerId) it.copy(selected = model) else it })
    }

    fun deleteProvider(id: String) {
        val rest = providers.filter { it.id != id }
        commitProviders(rest)
        if (activeId == id) {
            activeId = rest.firstOrNull()?.id ?: ""
            prefs.activeProvider = activeId
        }
        editingProvider = null
    }

    private fun applyModels(id: String, models: List<String>) {
        commitProviders(
            providers.map {
                if (it.id != id) it
                else it.copy(
                    models = models,
                    selected = if (it.selected in models) it.selected else models.firstOrNull() ?: it.selected,
                )
            }
        )
    }

    /** Обновляет список моделей уже сохранённого провайдера. */
    fun refreshModels(id: String) {
        val p = providers.firstOrNull { it.id == id } ?: return
        if (loadingModels != null) return
        loadingModels = id
        scope.launch {
            try {
                applyModels(id, ModelClient.fetchModels(p.url, p.apiKey))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Не удалось загрузить модели: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                loadingModels = null
            }
        }
    }

    /** Сохраняет провайдера и сразу загружает его модели. */
    fun saveProvider(existingId: String?, name: String, url: String, key: String, manualModel: String) {
        if (loadingModels != null) return
        val id = existingId ?: UUID.randomUUID().toString()
        val old = providers.firstOrNull { it.id == id }
        val cleanUrl = url.trim()
        val cleanKey = key.trim()
        val title = name.trim().ifEmpty { hostOf(cleanUrl).ifEmpty { "Провайдер" } }
        loadingModels = "editor"
        scope.launch {
            var models = old?.models ?: emptyList()
            var err: String? = null
            try {
                models = ModelClient.fetchModels(cleanUrl, cleanKey)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                err = e.message ?: e.javaClass.simpleName
            }
            val manual = manualModel.trim()
            if (manual.isNotEmpty() && manual !in models) models = listOf(manual) + models
            val selected = when {
                manual.isNotEmpty() -> manual
                old != null && old.selected in models -> old.selected
                else -> models.firstOrNull() ?: ""
            }
            val p = Provider(id, title, cleanUrl, cleanKey, models, selected)
            commitProviders(if (old == null) providers + p else providers.map { if (it.id == id) p else it })
            if (old == null || activeId.isEmpty()) {
                activeId = id
                prefs.activeProvider = id
            }
            editingProvider = null
            loadingModels = null
            message = if (err != null) "Провайдер сохранён, но модели не загрузились: $err"
            else "Загружено моделей: ${models.size}"
        }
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

    private fun addMessage(id: String, m: Message) {
        update(id) { it.copy(messages = it.messages + m, updatedAt = m.ts) }
    }

    fun newChat() {
        val now = System.currentTimeMillis()
        val c = Chat(UUID.randomUUID().toString(), "Новый чат", emptyList(), now, now)
        commit(chats + c)
        currentChatId = c.id
    }

    fun deleteChat(id: String) {
        if (live?.chatId == id) stop()
        commit(chats.filter { it.id != id })
        if (currentChatId == id) currentChatId = null
    }

    fun send(text: String) {
        val id = currentChatId ?: return
        val t = text.trim()
        val atts = draft
        if ((t.isEmpty() && atts.isEmpty()) || live != null || attaching > 0) return
        val now = System.currentTimeMillis()
        val userMsg = Message(
            UUID.randomUUID().toString(), "user", t, now,
            attachments = attachmentsToJson(atts),
        )
        draft = emptyList()
        update(id) {
            it.copy(
                title = if (it.messages.isEmpty()) t.ifEmpty { atts.first().name }.take(40) else it.title,
                messages = it.messages + userMsg,
                updatedAt = now,
            )
        } ?: return
        requestReply(id)
    }

    /** Повторить запрос, если последним в чате осталось сообщение пользователя или результат инструмента. */
    fun retry() {
        val id = currentChatId ?: return
        if (live != null) return
        requestReply(id)
    }

    /** Остановить генерацию; уже полученная часть ответа сохранится. */
    fun stop() {
        job?.cancel()
    }

    fun answerPending(ok: Boolean) {
        pending?.decision?.complete(ok)
    }

    private fun requestReply(id: String) {
        if (chats.none { it.id == id } || live != null) return
        live = Live(id, System.currentTimeMillis())
        ChatService.start(app)
        job = scope.launch { runAgent(id) }
    }

    private fun promptFor(agent: Boolean): String {
        val user = prefs.systemPrompt
        if (!agent) return user
        val parts = mutableListOf<String>()
        if (user.isNotBlank()) parts += user
        parts += Tools.PROMPT
        if (prefs.mode == "plan") {
            parts += "РЕЖИМ PLAN: изменять файлы, запускать команды и работать с Git нельзя. Изучи задачу инструментами чтения и предложи подробный план."
        }
        Ext.promptAddon().takeIf { it.isNotEmpty() }?.let { parts += it }
        val notes = Tools.projectNotes(app)
        if (notes.isNotEmpty()) parts += "Инструкции проекта (CLAUDE.md):\n" + notes
        return parts.joinToString("\n\n")
    }

    /** Цикл агента: запрос к модели → вызовы инструментов → снова запрос, пока модель не ответит текстом. */
    private suspend fun runAgent(id: String) {
        var started = System.currentTimeMillis()
        var pc = ""
        var pr = ""
        var outstanding: List<ToolCall> = emptyList()
        var switched = false
        try {
            var step = 0
            var retries = 0
            while (true) {
                val prov = runOverride ?: activeProvider ?: throw ApiException("Добавьте провайдера в настройках")
                step++
                started = System.currentTimeMillis()
                pc = ""
                pr = ""
                live = Live(id, started)
                val agentOn = prefs.agent
                val sendTools = agentOn && prefs.toolMode != "text"
                val history = chats.first { it.id == id }.messages
                var lastUi = 0L
                val r = try {
                    ModelClient.stream(
                        prov.url, prov.apiKey, prov.selected, promptFor(agentOn), history,
                        if (sendTools) Tools.schema() else null,
                    ) { c, rs ->
                        pc = c
                        pr = rs
                        val n = System.currentTimeMillis()
                        if (n - lastUi >= 50) {
                            lastUi = n
                            updateLive(c, rs)
                        }
                    }
                } catch (e: java.io.IOException) {
                    // Обрыв связи (в том числе в фоне): пробуем ещё раз, не теряя чат.
                    currentCoroutineContext().ensureActive()
                    val auto = UrlResolver.isAuto(prov.url)
                    val maxRetries = if (auto) 8 else 2
                    if (retries < maxRetries) {
                        retries++
                        step--
                        live = Live(id, started, status = "Связь прервалась, повторяю ($retries из $maxRetries)…")
                        delay(if (auto) 10_000L else 2000L * retries)
                        continue
                    }
                    throw e
                } catch (e: ApiException) {
                    if (sendTools && (e.code == 400 || e.code == 422)) {
                        // Сервис не принял tools — переходим на вызов инструментов текстом.
                        prefs.toolMode = "text"
                        switched = true
                        continue
                    }
                    throw e
                }
                switched = false
                retries = 0

                val answerAt = live?.answerAt ?: 0L
                val (_, answer) = splitThinking(r.content, r.reasoning)
                var calls = r.toolCalls
                val native = calls.isNotEmpty()
                if (!native && agentOn) calls = TextTools.parse(answer)

                appendAssistant(
                    id, started, r.content, r.reasoning, r.promptTokens, r.completionTokens,
                    if (native) toolCallsJson(calls) else "", answerAt, stopped = false,
                    final = calls.isEmpty(),
                )
                pc = ""
                pr = ""

                if (calls.isEmpty()) {
                    endRun()
                    notifyIfHidden(id, answer.ifBlank { "Ответ готов" })
                    return
                }

                outstanding = if (native) calls else emptyList()
                if (step >= MAX_STEPS) {
                    fillOutstanding(id, outstanding, "Лимит шагов исчерпан")
                    message = "Агент остановлен: достигнут лимит в $MAX_STEPS шагов"
                    endRun()
                    return
                }
                for (c in calls) {
                    val (res, err) = runTool(id, c)
                    addMessage(
                        id,
                        Message(
                            id = UUID.randomUUID().toString(),
                            role = "tool",
                            content = res,
                            ts = System.currentTimeMillis(),
                            toolCallId = if (c.native) c.id else "",
                            toolName = c.name,
                            toolArgs = c.args,
                            isError = err,
                        ),
                    )
                    outstanding = outstanding.filter { it.id != c.id }
                }
            }
        } catch (e: CancellationException) {
            fillOutstanding(id, outstanding, "Отменено пользователем")
            if (pc.isNotBlank() || pr.isNotBlank()) {
                appendAssistant(id, started, pc, pr, 0, 0, "", live?.answerAt ?: 0L, stopped = true, final = true)
            }
            endRun()
            throw e
        } catch (e: Exception) {
            if (switched) prefs.toolMode = ""
            fillOutstanding(id, outstanding, "Ошибка: ${e.message ?: e.javaClass.simpleName}")
            fail(id, e)
        }
    }

    private suspend fun runTool(id: String, c: ToolCall): Pair<String, Boolean> {
        live = Live(id, System.currentTimeMillis(), status = Tools.describe(c))
        val mode = prefs.mode
        if (mode == "plan" && Tools.isWrite(c.name)) {
            return "Режим Plan: изменения запрещены. Опиши план, а пользователь переключит режим для выполнения." to true
        }
        if (Tools.needsApproval(c.name, mode)) {
            if (unattended) return "Действие требует разрешения, а запуск по расписанию идёт без вопросов: пропущено. Включите «Разрешить действия» в задаче." to true
            if (!askApproval(id, c)) return "Пользователь отклонил это действие." to true
            live = Live(id, System.currentTimeMillis(), status = Tools.describe(c))
        }
        return Tools.execute(app, c)
    }

    private suspend fun askApproval(id: String, c: ToolCall): Boolean {
        val d = CompletableDeferred<Boolean>()
        pending = Pending(id, Tools.describe(c), Tools.detail(c), d)
        if (!appVisible) Notify.done(app, id, "Нужно разрешение", Tools.describe(c))
        try {
            return d.await()
        } finally {
            pending = null
        }
    }

    /** Закрывает «висящие» вызовы инструментов, иначе следующий запрос к API будет отклонён. */
    private fun fillOutstanding(id: String, calls: List<ToolCall>, note: String) {
        for (c in calls) {
            addMessage(
                id,
                Message(
                    id = UUID.randomUUID().toString(),
                    role = "tool",
                    content = note,
                    ts = System.currentTimeMillis(),
                    toolCallId = c.id,
                    toolName = c.name,
                    toolArgs = c.args,
                    isError = true,
                ),
            )
        }
    }

    /** Провайдер и режим для запуска по расписанию; сбрасываются в конце запуска. */
    @Volatile private var runOverride: Provider? = null
    @Volatile private var unattended = false

    /** Запускает задачу по расписанию: создаёт чат, отправляет промпт выбранной модели и уведомляет о результате. */
    fun runScheduled(s: Schedule) {
        // Держим процессор бодрым, пока идёт запрос: иначе в режиме сна он остановится.
        try {
            if (wake?.isHeld != true) {
                val pm = app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                wake = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "greenmain:schedule").also { it.acquire(15 * 60_000L) }
            }
        } catch (e: Exception) {
        }
        ChatService.start(app)
        scope.launch {
            var waited = 0
            while (live != null && waited < 20) {
                delay(30_000)
                waited++
            }
            if (live != null) return@launch
            val now = System.currentTimeMillis()
            val c = Chat(UUID.randomUUID().toString(), "⏰ " + s.name, emptyList(), now, now)
            commit(chats + c)
            val um = Message(UUID.randomUUID().toString(), "user", s.prompt, now)
            update(c.id) { it.copy(messages = listOf(um), updatedAt = now) }
            unattended = !s.allowActions && prefs.mode != "auto"
            runOverride = providers.firstOrNull { it.id == s.providerId }?.let { p -> if (s.model.isNotBlank()) p.copy(selected = s.model) else p }
            requestReply(c.id)
        }
    }

    private var wake: android.os.PowerManager.WakeLock? = null

    private fun endRun() {
        try {
            wake?.takeIf { it.isHeld }?.release()
        } catch (e: Exception) {
        }
        wake = null
        runOverride = null
        unattended = false
        live = null
        pending = null
        ChatService.stop(app)
    }

    private fun updateLive(rawContent: String, rawReasoning: String) {
        val cur = live ?: return
        val (t, a) = splitThinking(rawContent, rawReasoning)
        val answerAt = if (cur.answerAt == 0L && a.isNotEmpty()) System.currentTimeMillis() else cur.answerAt
        live = cur.copy(thinking = t, answer = TextTools.strip(a), answerAt = answerAt)
    }

    private fun appendAssistant(
        id: String,
        started: Long,
        rawContent: String,
        rawReasoning: String,
        promptTokens: Int,
        completionTokens: Int,
        toolCalls: String,
        answerAt: Long,
        stopped: Boolean,
        final: Boolean,
    ) {
        val now = System.currentTimeMillis()
        val (think, answer) = splitThinking(rawContent, rawReasoning)
        if (stopped && answer.isBlank() && think.isBlank()) return

        val estimated = completionTokens <= 0
        val tokens = if (estimated) maxOf(1, (rawContent.length + rawReasoning.length) / 3) else completionTokens
        val thinkMs = if (think.isNotEmpty()) (if (answerAt > 0L) answerAt else now) - started else 0L
        val text = when {
            answer.isNotBlank() -> answer
            stopped -> "(остановлено)"
            final -> "(пустой ответ)"
            else -> ""
        }
        addMessage(
            id,
            Message(
                id = UUID.randomUUID().toString(),
                role = "assistant",
                content = text,
                ts = now,
                thinking = think,
                thinkMs = thinkMs,
                totalMs = now - started,
                completionTokens = tokens,
                promptTokens = promptTokens,
                approx = estimated,
                toolCalls = toolCalls,
            ),
        )
    }

    private fun fail(id: String, e: Exception) {
        endRun()
        val text = "Ошибка: ${e.message ?: e.javaClass.simpleName}"
        message = text
        if (!appVisible || currentChatId != id) {
            val title = chats.firstOrNull { it.id == id }?.title ?: "GreenMain"
            Notify.done(app, id, "Не удалось получить ответ", "$title — $text")
        }
    }

    private fun notifyIfHidden(id: String, text: String) {
        if (appVisible && currentChatId == id) return
        val title = chats.firstOrNull { it.id == id }?.title ?: "GreenMain"
        Notify.done(app, id, title, TextTools.strip(text).ifBlank { "Ответ готов" })
    }

    fun saveSettings(systemPrompt: String, agent: Boolean, mode: String, githubToken: String) {
        prefs.systemPrompt = systemPrompt
        prefs.agent = agent
        prefs.mode = mode
        prefs.githubToken = githubToken
        prefs.toolMode = ""
        showSettings = false
    }
}
