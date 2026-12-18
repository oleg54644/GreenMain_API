package ru.greenmain.chat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import java.io.File
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pickPhotos =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
            if (uris.isNotEmpty()) Core.addUris(uris)
        }

    private val pickFiles =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) Core.addUris(uris)
        }

    private var cameraFile: File? = null

    private val takePicture =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            val f = cameraFile
            cameraFile = null
            if (f != null) {
                if (ok && f.length() > 0) Core.addCameraFile(f) else f.delete()
            }
        }

    private fun launchCamera() {
        val dir = File(cacheDir, "camera").apply { mkdirs() }
        val f = File(dir, "IMG_" + System.currentTimeMillis() + ".jpg")
        cameraFile = f
        takePicture.launch(FileProvider.getUriForFile(this, "$packageName.files", f))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Core.init(this)
        Core.pickers = Core.Pickers(
            photo = { pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            files = { pickFiles.launch(arrayOf("*/*")) },
            camera = { launchCamera() },
        )
        enableEdgeToEdge()
        Notify.ensureChannels(this)
        handleIntent(intent)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            GreenMainTheme {
                GreenMainApp(vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        val id = i?.getStringExtra("chatId") ?: return
        if (Core.chats.any { it.id == id }) {
            Core.showSettings = false
            Core.currentChatId = id
        }
        i.removeExtra("chatId")
    }

    override fun onStart() {
        super.onStart()
        Core.appVisible = true
        Scheduler.checkMissed()
    }

    override fun onStop() {
        Core.appVisible = false
        super.onStop()
    }
}

@Composable
fun GreenMainApp(vm: AppViewModel) {
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(vm.message) {
        val m = vm.message
        if (m != null) {
            snackbar.showSnackbar(m)
            vm.message = null
        }
    }

    BackHandler(enabled = vm.showSettings || vm.currentChatId != null) {
        when {
            Core.editingProvider != null -> Core.editingProvider = null
            vm.showSettings -> vm.showSettings = false
            else -> vm.currentChatId = null
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            vm.showSettings && Core.editingProvider != null -> ProviderEditor()
            vm.showSettings -> SettingsScreen(vm)
            vm.currentChatId != null -> ChatScreen(vm)
            else -> ChatListScreen(vm)
        }
        vm.pending?.let { p ->
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Разрешить действие?") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(p.title, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            p.detail,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 16,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                confirmButton = { TextButton(onClick = { vm.answerPending(true) }) { Text("Разрешить") } },
                dismissButton = { TextButton(onClick = { vm.answerPending(false) }) { Text("Отклонить") } },
            )
        }
        Core.update?.let { u ->
            val busy = Core.updateProgress >= 0
            AlertDialog(
                onDismissRequest = { if (!busy) Core.dismissUpdate() },
                title = { Text("Доступна версия ${u.name}") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("Скачать и установить обновление?")
                        if (busy) {
                            Spacer(Modifier.height(12.dp))
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { Core.updateProgress / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text("Загрузка: ${Core.updateProgress}%", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = { TextButton(enabled = !busy, onClick = { Core.startUpdate() }) { Text("Обновить") } },
                dismissButton = { TextButton(enabled = !busy, onClick = { Core.dismissUpdate() }) { Text("Позже") } },
            )
        }
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = 84.dp),
        )
    }
}

private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
private val dateFmt = SimpleDateFormat("d MMM", Locale.getDefault())

private fun formatTime(ts: Long): String {
    val recent = System.currentTimeMillis() - ts < 24L * 3600L * 1000L
    return (if (recent) timeFmt else dateFmt).format(Date(ts))
}

/* ---------- Список чатов ---------- */

@Composable
fun ChatListScreen(vm: AppViewModel) {
    var toDelete by remember { mutableStateOf<Chat?>(null) }
    val chats = vm.visibleChats
    val prov = Core.activeProvider
    val connected = prov != null
    val host = prov?.let { it.name + if (it.selected.isNotBlank()) " · " + it.selected else "" }.orEmpty()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 20.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "GreenMain",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(8.dp).background(
                                if (connected) Sprout else MaterialTheme.colorScheme.outline,
                                CircleShape,
                            ),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (connected) host.ifBlank { "Модель подключена" } else "Модель не подключена",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = { vm.showSettings = true }) {
                    Icon(
                        Icons.Default.Settings,
                        contentDescription = "Настройки",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }

            if (chats.isEmpty()) {
                EmptyState(modelReady = connected, onSettings = { vm.showSettings = true })
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 120.dp),
                ) {
                    items(chats, key = { it.id }) { chat ->
                        ChatRow(
                            chat = chat,
                            onOpen = { vm.currentChatId = chat.id },
                            onDelete = { toDelete = chat },
                        )
                    }
                }
            }
        }

        ExtendedFloatingActionButton(
            onClick = { vm.newChat() },
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(20.dp),
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = RoundedCornerShape(20.dp),
            icon = { Icon(Icons.Default.Add, contentDescription = null) },
            text = { Text("Новый чат") },
        )
    }

    toDelete?.let { c ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Удалить чат?") },
            text = { Text("Чат «${c.title}» будет удалён с телефона без возможности восстановления.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteChat(c.id)
                    toDelete = null
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun ChatRow(chat: Chat, onOpen: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(start = 24.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                chat.title.trim().take(1).uppercase().ifEmpty { "•" },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    chat.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    formatTime(chat.updatedAt),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            val snippet = chat.messages.lastOrNull()?.content.orEmpty()
            if (snippet.isNotBlank()) {
                Text(
                    snippet,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Default.Delete,
                contentDescription = "Удалить чат",
                tint = MaterialTheme.colorScheme.outline,
            )
        }
    }
}

@Composable
private fun EmptyState(modelReady: Boolean, onSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 40.dp).padding(bottom = 96.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SproutArt(
            Modifier.size(150.dp),
            leaf = MaterialTheme.colorScheme.primary,
            leafLight = Sprout,
            stem = MaterialTheme.colorScheme.onPrimaryContainer,
            ground = MaterialTheme.colorScheme.primaryContainer,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            if (modelReady) "Начните первый чат" else "Сначала подключите модель",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (modelReady) "Нажмите «Новый чат» и напишите своей модели."
            else "Откройте настройки и добавьте провайдера: ссылку и ключ API.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (!modelReady) {
            Spacer(Modifier.height(20.dp))
            FilledTonalButton(onClick = onSettings) { Text("Открыть настройки") }
        }
    }
}

/** Росток, нарисованный кодом, — фирменный знак GreenMain. */
@Composable
private fun SproutArt(modifier: Modifier, leaf: Color, leafLight: Color, stem: Color, ground: Color) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height

        drawOval(
            color = ground,
            topLeft = Offset(0.15f * w, 0.86f * h),
            size = Size(0.7f * w, 0.1f * h),
        )

        val stemPath = Path().apply {
            moveTo(0.5f * w, 0.9f * h)
            cubicTo(0.5f * w, 0.75f * h, 0.5f * w, 0.6f * h, 0.5f * w, 0.42f * h)
        }
        drawPath(stemPath, color = stem, style = Stroke(width = 0.035f * w, cap = StrokeCap.Round))

        val left = Path().apply {
            moveTo(0.5f * w, 0.66f * h)
            cubicTo(0.2f * w, 0.66f * h, 0.08f * w, 0.48f * h, 0.1f * w, 0.3f * h)
            cubicTo(0.4f * w, 0.32f * h, 0.5f * w, 0.48f * h, 0.5f * w, 0.66f * h)
            close()
        }
        drawPath(left, color = leaf)

        val right = Path().apply {
            moveTo(0.5f * w, 0.52f * h)
            cubicTo(0.5f * w, 0.28f * h, 0.66f * w, 0.1f * h, 0.92f * w, 0.06f * h)
            cubicTo(0.94f * w, 0.32f * h, 0.76f * w, 0.52f * h, 0.5f * w, 0.52f * h)
            close()
        }
        drawPath(right, color = leafLight)
    }
}

/* ---------- Чат ---------- */

@Composable
fun ChatScreen(vm: AppViewModel) {
    val chat = vm.chats.firstOrNull { it.id == vm.currentChatId && !it.deleted }
    if (chat == null) {
        LaunchedEffect(Unit) { vm.currentChatId = null }
        return
    }

    var input by rememberSaveable { mutableStateOf("") }
    var showSheet by remember { mutableStateOf(false) }
    var showAttach by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val last = chat.messages.lastOrNull()
    val live = vm.live?.takeIf { it.chatId == chat.id }
    val showRetry = vm.live == null && last != null && (last.role == "user" || last.role == "tool")
    val itemCount = chat.messages.size + (if (live != null) 1 else 0) + (if (showRetry) 1 else 0)

    LaunchedEffect(itemCount) {
        if (itemCount > 0) listState.animateScrollToItem(itemCount - 1)
    }
    // Пока ответ пишется, держим конец списка в поле зрения.
    val liveSize = (live?.answer?.length ?: 0) + (live?.thinking?.length ?: 0)
    LaunchedEffect(liveSize / 40) {
        if (live != null && itemCount > 0) listState.scrollBy(100000f)
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { vm.currentChatId = null }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Назад",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Text(
                chat.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(16.dp))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (chat.messages.isEmpty() && live == null) {
                Column(
                    Modifier.fillMaxSize().padding(40.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    SproutArt(
                        Modifier.size(96.dp),
                        leaf = MaterialTheme.colorScheme.primary,
                        leafLight = Sprout,
                        stem = MaterialTheme.colorScheme.onPrimaryContainer,
                        ground = MaterialTheme.colorScheme.primaryContainer,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Напишите первое сообщение",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    items(chat.messages, key = { it.id }) { m ->
                        when (m.role) {
                            "user" -> UserBubble(m)
                            "tool" -> ToolCard(m)
                            else -> AssistantBlock(m)
                        }
                    }
                    if (live != null) {
                        item(key = "live") { LiveBlock(live) }
                    }
                    if (showRetry) {
                        item(key = "retry") {
                            TextButton(onClick = { vm.retry() }) { Text("Повторить запрос") }
                        }
                    }
                }
            }
        }

        Composer(
            value = input,
            onChange = { input = it },
            sending = vm.sending,
            modelLabel = Core.activeProvider?.let {
                (it.selected.ifBlank { "Модель не выбрана" }) + "  ·  " + it.name
            } ?: "Выбрать модель",
            onModel = { showSheet = true },
            draft = Core.draft,
            attaching = Core.attaching > 0,
            onAttach = { showAttach = true },
            onRemove = { Core.removeDraft(it) },
            onStop = { vm.stop() },
            onSend = {
                vm.send(input)
                input = ""
            },
        )
        ChatSheetHost(showSheet) { showSheet = false }
        if (showAttach) AttachSheet { showAttach = false }
    }
}

@Composable
private fun ChatSheetHost(show: Boolean, onDismiss: () -> Unit) {
    if (show) ModelSheet(onDismiss)
}

@Composable
private fun UserBubble(m: Message) {
    val atts = remember(m.attachments) { parseAttachments(m.attachments) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomEnd = 4.dp,
                bottomStart = 20.dp,
            ),
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                if (atts.isNotEmpty()) AttachmentStrip(atts, null)
                if (atts.isNotEmpty() && m.content.isNotBlank()) Spacer(Modifier.height(8.dp))
                if (m.content.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            m.content,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        }
    }
}

/** Ряд вложений: фото и страницы PDF — миниатюрами, остальные файлы — плашками с именем. */
@Composable
private fun AttachmentStrip(
    items: List<Attachment>,
    onRemove: ((Int) -> Unit)?,
    busy: Boolean = false,
) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { i, a ->
            Box {
                if (a.paths.isNotEmpty()) {
                    Box {
                        Thumb(a.paths.first(), 64.dp)
                        if (a.kind == "pdf") {
                            Text(
                                "PDF",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(4.dp)
                                    .background(Color(0x99000000), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 4.dp),
                            )
                        }
                    }
                } else {
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (a.kind == "zip") "🗜" else "📄", fontSize = 16.sp)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                a.name,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp),
                            )
                        }
                    }
                }
                if (onRemove != null) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(2.dp)
                            .size(22.dp)
                            .background(Color(0xB3000000), CircleShape)
                            .clickable { onRemove(i) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("✕", color = Color.White, fontSize = 11.sp)
                    }
                }
            }
        }
        if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun Thumb(path: String, size: Dp) {
    val bmp = remember(path) { decodeThumb(path) }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(RoundedCornerShape(12.dp)),
        )
    } else {
        Box(Modifier.size(size).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp)))
    }
}

private fun decodeThumb(path: String): Bitmap? = try {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, o)
    var s = 1
    while (maxOf(o.outWidth, o.outHeight) / s > 512) s *= 2
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })
} catch (e: Exception) {
    null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachSheet(onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(
                "Добавить к сообщению",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AttachTile("Камера", "📷", Modifier.weight(1f)) {
                    onDismiss()
                    Core.pickers?.camera?.invoke()
                }
                AttachTile("Фото", "🖼", Modifier.weight(1f)) {
                    onDismiss()
                    Core.pickers?.photo?.invoke()
                }
                AttachTile("Файлы", "📎", Modifier.weight(1f)) {
                    onDismiss()
                    Core.pickers?.files?.invoke()
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "Фото и страницы PDF модель видит как картинки, текстовые файлы и Word читает как текст, ZIP распаковывается. Любой файл сохраняется в рабочей папке агента (uploads), и модель может работать с ним инструментами.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AttachTile(label: String, icon: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(icon, fontSize = 30.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ReplyText(text: String) {
    val line = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRoundRect(
                    color = line,
                    topLeft = Offset.Zero,
                    size = Size(2.dp.toPx(), size.height),
                    cornerRadius = CornerRadius(1.dp.toPx()),
                )
            }
            .padding(start = 16.dp),
    ) {
        SelectionContainer {
            Text(text, style = ReplyStyle, color = MaterialTheme.colorScheme.onBackground)
        }
    }
}

private fun fmtSec(ms: Long): String {
    val s = ms / 1000.0
    return if (s < 60) String.format(Locale.US, "%.1f", s).replace('.', ',') + " с"
    else "${(ms / 60000)} мин ${(ms / 1000) % 60} с"
}

private fun estTokens(chars: Int): Int = maxOf(0, (chars + 2) / 3)

@Composable
private fun StatsLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.outline,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** Блок «размышления»: сворачивается по нажатию. */
@Composable
private fun ThinkingPanel(title: String, text: String, expanded: Boolean, onToggle: () -> Unit, active: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (active) {
                PulseDot()
                Spacer(Modifier.width(8.dp))
            }
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (expanded) "▾" else "▸",
                color = MaterialTheme.colorScheme.primary,
            )
        }
        AnimatedVisibility(visible = expanded) {
            SelectionContainer {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun PulseDot() {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "pulseA",
    )
    Box(Modifier.size(8.dp).alpha(a).background(Sprout, CircleShape))
}

/** Готовый ответ модели: размышления, текст и строка со статистикой. */
@Composable
private fun AssistantBlock(m: Message) {
    var open by remember(m.id) { mutableStateOf(false) }
    val text = TextTools.strip(m.content)
    if (text.isBlank() && m.thinking.isBlank()) return
    Column(Modifier.fillMaxWidth()) {
        if (m.thinking.isNotBlank()) {
            val title = if (m.thinkMs > 0) "Размышления · ${fmtSec(m.thinkMs)}" else "Размышления"
            ThinkingPanel(title, m.thinking, open, { open = !open }, active = false)
            Spacer(Modifier.height(12.dp))
        }
        if (text.isNotBlank()) ReplyText(text)
        val clipboard = LocalClipboardManager.current
        var copied by remember(m.id) { mutableStateOf(false) }
        LaunchedEffect(copied) {
            if (copied) {
                kotlinx.coroutines.delay(1800)
                copied = false
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (m.totalMs > 0) {
                    val tok = if (m.completionTokens > 0) m.completionTokens else 0
                    val mark = if (m.approx) "≈" else ""
                    val rate = if (tok > 0 && m.totalMs > 0) tok * 1000.0 / m.totalMs else 0.0
                    val parts = buildList {
                        if (tok > 0) add("$mark$tok токенов")
                        add(fmtSec(m.totalMs))
                        if (rate > 0) add(String.format(Locale.US, "%s%.0f ток/с", mark, rate))
                    }
                    StatsLine(parts.joinToString("  ·  "))
                }
            }
            if (text.isNotBlank()) {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(text))
                    copied = true
                }) { Text(if (copied) "Скопировано" else "Копировать") }
            }
        }
    }
}

/** Ответ, который пишется прямо сейчас: размышления и текст появляются по мере поступления. */
@Composable
private fun LiveBlock(live: Live) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(live.startedAt) {
        while (true) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(100)
        }
    }
    var open by remember(live.startedAt) { mutableStateOf(true) }
    val elapsed = now - live.startedAt
    val thinkingNow = live.answer.isEmpty()
    val tok = estTokens(live.thinking.length + live.answer.length)

    Column(Modifier.fillMaxWidth()) {
        if (live.thinking.isNotBlank()) {
            val end = if (live.answerAt > 0) live.answerAt else now
            val title = if (thinkingNow) "Думает… ${fmtSec(end - live.startedAt)}"
            else "Размышления · ${fmtSec(end - live.startedAt)}"
            ThinkingPanel(title, live.thinking, open, { open = !open }, active = thinkingNow)
            Spacer(Modifier.height(12.dp))
        }
        if (live.status.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                PulseDot()
                Spacer(Modifier.width(8.dp))
                Text(
                    live.status,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            return@Column
        }
        if (live.answer.isNotEmpty()) {
            ReplyText(live.answer)
        } else if (live.thinking.isBlank()) {
            TypingDots()
        }
        StatsLine(
            buildList {
                if (tok > 0) add("≈$tok токенов")
                add(fmtSec(elapsed))
                if (tok > 0 && elapsed > 1000) add(String.format(Locale.US, "≈%.0f ток/с", tok * 1000.0 / elapsed))
            }.joinToString("  ·  ")
        )
    }
}

/** Карточка результата инструмента: заголовок виден всегда, вывод раскрывается по нажатию. */
@Composable
private fun ToolCard(m: Message) {
    var open by remember(m.id) { mutableStateOf(false) }
    val mark = if (m.isError) "✕" else "✓"
    val tint = if (m.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
            .clickable { open = !open }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(mark, color = tint, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Text(
                Tools.summary(m.toolName, m.toolArgs),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(if (open) "▾" else "▸", color = tint)
        }
        AnimatedVisibility(visible = open) {
            SelectionContainer {
                Text(
                    m.content.take(4000),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun TypingDots() {
    val transition = rememberInfiniteTransition(label = "dots")
    Row(
        Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(3) { i ->
            val a by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 600, delayMillis = i * 150),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "dot$i",
            )
            Box(
                Modifier
                    .size(8.dp)
                    .alpha(a)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
    }
}

@Composable
private fun Composer(
    value: String,
    onChange: (String) -> Unit,
    sending: Boolean,
    modelLabel: String,
    onModel: () -> Unit,
    draft: List<Attachment>,
    attaching: Boolean,
    onAttach: () -> Unit,
    onRemove: (Int) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp),
    ) {
        if (draft.isNotEmpty() || attaching) {
            AttachmentStrip(draft, onRemove, busy = attaching)
            Spacer(Modifier.height(8.dp))
        }
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.clickable(onClick = onModel),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    modelLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 260.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("▾", color = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Box(
                Modifier
                    .size(52.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                    .clickable(onClick = onAttach),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = "Прикрепить",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.weight(1f),
            ) {
                TextField(
                    value = value,
                    onValueChange = onChange,
                    placeholder = { Text("Напишите сообщение") },
                    maxLines = 6,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.width(8.dp))
            if (sending) {
                FilledIconButton(
                    onClick = onStop,
                    modifier = Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Box(Modifier.size(16.dp).background(MaterialTheme.colorScheme.onPrimary, RoundedCornerShape(3.dp)))
                }
            } else {
                FilledIconButton(
                    onClick = onSend,
                    enabled = (value.isNotBlank() || draft.isNotEmpty()) && !attaching,
                    modifier = Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        disabledContentColor = MaterialTheme.colorScheme.outline,
                    ),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Отправить")
                }
            }
        }
    }
}

/* ---------- Выбор модели ---------- */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelSheet(onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        val providers = Core.providers
        val active = Core.activeProvider
        LazyColumn(
            modifier = Modifier.navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item(key = "title") {
                Text(
                    "Модель",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
                )
            }
            if (providers.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "Провайдеров пока нет. Добавьте ссылку и ключ API, и список моделей загрузится сам.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    )
                }
            }
            for (p in providers) {
                item(key = "h" + p.id) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                p.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                hostOf(p.url),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (Core.loadingModels == p.id) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                        } else {
                            TextButton(onClick = { Core.refreshModels(p.id) }) { Text("Обновить") }
                        }
                    }
                }
                if (p.models.isEmpty()) {
                    item(key = "e" + p.id) {
                        Text(
                            "Список моделей пуст. Нажмите «Обновить» или впишите модель вручную в настройках провайдера.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        )
                    }
                }
                items(p.models, key = { p.id + "|" + it }) { model ->
                    val chosen = active?.id == p.id && p.selected == model
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                Core.selectModel(p.id, model)
                                onDismiss()
                            }
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            model,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                            fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (chosen) Text("✓", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    }
                }
            }
            item(key = "add") {
                TextButton(
                    onClick = {
                        onDismiss()
                        Core.showSettings = true
                        Core.editingProvider = "new"
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                ) { Text("+ Добавить провайдера") }
            }
        }
    }
}

/* ---------- Настройки ---------- */

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val p = vm.prefs
    var systemPrompt by rememberSaveable { mutableStateOf(p.systemPrompt) }
    var agent by rememberSaveable { mutableStateOf(p.agent) }
    var mode by rememberSaveable { mutableStateOf(p.mode) }
    var ghToken by rememberSaveable { mutableStateOf(p.githubToken) }
    var subUrl by rememberSaveable { mutableStateOf(p.subUrl) }
    var linksText by rememberSaveable { mutableStateOf("") }
    val fieldShape = RoundedCornerShape(14.dp)

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { vm.showSettings = false }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Назад",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Text(
                "Настройки",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                "Провайдеры",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (Core.providers.isEmpty()) {
                Text(
                    "Пока нет ни одного. Добавьте ссылку и ключ API, и модели загрузятся сами.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            for (pr in Core.providers) {
                val isActive = Core.activeProvider?.id == pr.id
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
                        .clickable { Core.editingProvider = pr.id }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            pr.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            hostOf(pr.url) + "  ·  моделей: " + pr.models.size,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.outline,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (isActive) {
                        Text("используется", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            TextButton(onClick = { Core.editingProvider = "new" }) { Text("+ Добавить провайдера") }

            Spacer(Modifier.height(4.dp))
            Text(
                "Обновления и синхронизация (GitHub)",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                "Версия ${Updater.currentName(LocalContext.current)}. Приложение само проверяет релизы репозитория при запуске.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = p.repo,
                onValueChange = {},
                readOnly = true,
                label = { Text("Репозиторий (меняется в файле config.xml)") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = p.configPath,
                onValueChange = {},
                readOnly = true,
                label = { Text("Файл настроек провайдеров (меняется в config.xml)") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    enabled = !Core.updateChecking,
                    onClick = { Core.checkUpdate(true) },
                ) { Text(if (Core.updateChecking) "Проверяю…" else "Проверить обновления") }
                FilledTonalButton(onClick = { Core.syncProviders() }) { Text("Загрузить провайдеров") }
            }

            Spacer(Modifier.height(4.dp))
            Text(
                "Прокси (Xray)",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                ProxyCtl.coreInfo.ifBlank { "Ядро Xray встроено в приложение. Весь трафик к провайдерам, GitHub и сайтам идёт через выбранный узел." },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(enabled = !ProxyCtl.coreBusy, onClick = { ProxyCtl.downloadCore() }) { Text("Скачать ядро") }
                FilledTonalButton(enabled = !ProxyCtl.coreBusy, onClick = { ProxyCtl.checkCore() }) { Text("Обновления ядра") }
            }
            if (p.customCore) {
                TextButton(onClick = { ProxyCtl.useBundledCore() }) { Text("Вернуть встроенное ядро") }
            }
            if (ProxyCtl.coreMsg.isNotBlank()) {
                Text(
                    ProxyCtl.coreMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = ProxyCtl.enabled, onCheckedChange = { ProxyCtl.toggle(it) })
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Использовать прокси", color = MaterialTheme.colorScheme.onBackground)
                    if (ProxyCtl.status.isNotBlank()) {
                        Text(
                            ProxyCtl.status,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            FilledTonalButton(onClick = { ProxyCtl.toggle(!ProxyCtl.enabled) }) {
                Text(if (ProxyCtl.enabled) "Остановить" else "Запустить")
            }
            OutlinedTextField(
                value = subUrl,
                onValueChange = { subUrl = it },
                label = { Text("Ссылка новой подписки") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    enabled = !ProxyCtl.busy,
                    onClick = { ProxyCtl.importSubscription(subUrl); subUrl = "" },
                ) { Text("Добавить подписку") }
                FilledTonalButton(enabled = !ProxyCtl.busy, onClick = { ProxyCtl.test() }) { Text("Проверить") }
            }
            ProxyCtl.subs.forEach { s ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground)
                        Text(
                            "узлов: " + ProxyCtl.nodes.count { it.sub == s.id },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                    TextButton(enabled = !ProxyCtl.busy, onClick = { ProxyCtl.refreshOne(s.id) }) { Text("Обновить") }
                    TextButton(onClick = { ProxyCtl.deleteSub(s.id) }) { Text("Удалить") }
                }
            }
            if (ProxyCtl.subs.size > 1) {
                TextButton(enabled = !ProxyCtl.busy, onClick = { ProxyCtl.refreshAll() }) { Text("Обновить все подписки") }
            }
            OutlinedTextField(
                value = linksText,
                onValueChange = { linksText = it },
                label = { Text("Или вставьте ссылки vless:// vmess:// trojan:// ss:// hysteria2://") },
                minLines = 2,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = { ProxyCtl.addText(linksText); linksText = "" }) { Text("+ Добавить ссылки") }
            if (ProxyCtl.nodes.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(enabled = !ProxyCtl.pinging, onClick = { ProxyCtl.pingAll() }) {
                        Text(if (ProxyCtl.pinging) "Пингую…" else "Пинг всех")
                    }
                    FilledTonalButton(onClick = { ProxyCtl.selectFastest() }) { Text("Самый быстрый") }
                }
            }
            ProxyCtl.nodes.forEach { n ->
                Row(
                    Modifier.fillMaxWidth().clickable { ProxyCtl.select(n.id) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = ProxyCtl.selected == n.id, onClick = { ProxyCtl.select(n.id) })
                    Column(Modifier.weight(1f)) {
                        Text(n.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground)
                        Text(
                            n.link.substringBefore("://") + (ProxyCtl.subs.firstOrNull { it.id == n.sub }?.let { " · " + it.name } ?: " · вручную"),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                    ProxyCtl.pings[n.id]?.let { ms ->
                        Text(
                            when {
                                ms >= 0 -> "$ms мс"
                                ms == -2 -> "UDP"
                                else -> "нет"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = when {
                                ms in 0..150 -> MaterialTheme.colorScheme.primary
                                ms < 0 -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    TextButton(onClick = { ProxyCtl.delete(n.id) }) { Text("Удалить") }
                }
            }

            SkillsSection()
            McpSection()
            ScheduleSection()

            Spacer(Modifier.height(4.dp))
            Text(
                "Ответы модели",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            OutlinedTextField(
                value = systemPrompt,
                onValueChange = { systemPrompt = it },
                label = { Text("Системная инструкция (необязательно)") },
                minLines = 3,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(4.dp))
            Text(
                "Агент",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = agent, onCheckedChange = { agent = it })
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Режим агента", color = MaterialTheme.colorScheme.onBackground)
                    Text(
                        "Модель сама читает и правит файлы в рабочей папке приложения, ищет по ним, открывает ссылки и выполняет команды.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text("Режим разрешений", color = MaterialTheme.colorScheme.onBackground)
            listOf(
                Triple("manual", "Спрашивать", "Окно подтверждения перед правкой файлов, командами и Git."),
                Triple("edits", "Принимать правки", "Файлы правятся сами, команды и Git спрашивают."),
                Triple("plan", "План", "Только чтение: модель изучает задачу и предлагает план."),
                Triple("auto", "Без вопросов", "Всё выполняется сразу."),
            ).forEach { (key, title, hint) ->
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = agent) { mode = key },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = mode == key, onClick = { mode = key }, enabled = agent)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(title, color = MaterialTheme.colorScheme.onBackground)
                        Text(
                            hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            OutlinedTextField(
                value = ghToken,
                onValueChange = { ghToken = it },
                label = { Text("Токен GitHub (для git_clone, git_commit, git_pr)") },
                singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
                enabled = agent,
            )
        }

        Button(
            onClick = { p.subUrl = subUrl; vm.saveSettings(systemPrompt, agent, mode, ghToken) },
            shape = RoundedCornerShape(26.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 12.dp)
                .height(52.dp),
        ) { Text("Сохранить") }
    }
}

/* ---------- Форма провайдера ---------- */

@Composable
fun ProviderEditor() {
    val id = Core.editingProvider ?: return
    val existing = Core.providers.firstOrNull { it.id == id }
    var name by rememberSaveable(id) { mutableStateOf(existing?.name ?: "") }
    var url by rememberSaveable(id) { mutableStateOf(existing?.url ?: "") }
    var key by rememberSaveable(id) { mutableStateOf(existing?.apiKey ?: "") }
    var manual by rememberSaveable(id) { mutableStateOf("") }
    var showSecrets by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val busy = Core.loadingModels != null
    val fieldShape = RoundedCornerShape(14.dp)
    val mask = if (showSecrets) VisualTransformation.None else PasswordVisualTransformation()

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { Core.editingProvider = null }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Назад",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Text(
                if (existing == null) "Новый провайдер" else "Провайдер",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Название (необязательно)") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("Ссылка на сервис") },
                singleLine = true,
                shape = fieldShape,
                visualTransformation = mask,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                label = { Text("Ключ API") },
                singleLine = true,
                shape = fieldShape,
                visualTransformation = mask,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = showSecrets, onCheckedChange = { showSecrets = it })
                Spacer(Modifier.width(12.dp))
                Text("Показать ссылку и ключ", color = MaterialTheme.colorScheme.onBackground)
            }
            OutlinedTextField(
                value = manual,
                onValueChange = { manual = it },
                label = { Text("Модель вручную (необязательно)") },
                supportingText = { Text("Пригодится, если сервис не отдаёт список моделей") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                if (existing == null) "При сохранении список моделей загрузится и сохранится на телефоне."
                else "Сохранено моделей: ${existing.models.size}. При сохранении список обновится.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (existing != null) {
                TextButton(onClick = { confirmDelete = true }) {
                    Text("Удалить провайдера", color = MaterialTheme.colorScheme.error)
                }
            }
        }

        Button(
            onClick = { Core.saveProvider(existing?.id, name, url, key, manual) },
            enabled = url.isNotBlank() && !busy,
            shape = RoundedCornerShape(26.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 12.dp)
                .height(52.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(12.dp))
                Text("Загружаю модели…")
            } else {
                Text("Сохранить и загрузить модели")
            }
        }
    }

    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Удалить провайдера?") },
            text = { Text("«${existing.name}» и его список моделей будут удалены с телефона. Чаты останутся.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    Core.deleteProvider(existing.id)
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Отмена") } },
        )
    }
}
