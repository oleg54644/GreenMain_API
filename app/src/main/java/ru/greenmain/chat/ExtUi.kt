package ru.greenmain.chat

import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape

@Composable
private fun Head(text: String) {
    Spacer(Modifier.height(4.dp))
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Picker(label: String, options: List<Pair<String, String>>, value: String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val shown = options.firstOrNull { it.first == value }?.second ?: value.ifEmpty { options.firstOrNull()?.second.orEmpty() }
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(shown, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (k, v) ->
                DropdownMenuItem(text = { Text(v) }, onClick = { onSelect(k); open = false })
            }
        }
    }
}

/* ---------- Навыки ---------- */

@Composable
fun SkillsSection() {
    var editing by remember { mutableStateOf<Skill?>(null) }
    var url by rememberSaveable { mutableStateOf("") }
    Head("Навыки")
    Hint("Навык — набор инструкций под задачу. Агент видит список и сам открывает нужный.")
    Ext.skills.forEach { s ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = s.enabled, onCheckedChange = { Ext.saveSkill(s.copy(enabled = it)) })
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground)
                Text(s.description, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { editing = s }) { Text("Изменить") }
        }
    }
    TextButton(onClick = { editing = Skill("", "", "", "") }) { Text("+ Добавить навык") }
    OutlinedTextField(
        value = url, onValueChange = { url = it }, singleLine = true,
        label = { Text("Или ссылка на SKILL.md (GitHub)") },
        shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth(),
    )
    TextButton(enabled = !Ext.busy, onClick = { Ext.importSkill(url); url = "" }) { Text("Загрузить навык по ссылке") }
    if (Ext.status.isNotBlank()) Hint(Ext.status)

    editing?.let { e ->
        var name by remember(e.id) { mutableStateOf(e.name) }
        var desc by remember(e.id) { mutableStateOf(e.description) }
        var body by remember(e.id) { mutableStateOf(e.body) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (e.id.isEmpty()) "Новый навык" else "Навык") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(desc, { desc = it }, label = { Text("Когда использовать (кратко)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(body, { body = it }, label = { Text("Инструкции") }, minLines = 5, modifier = Modifier.fillMaxWidth())
                    if (e.id.isNotEmpty()) TextButton(onClick = { Ext.deleteSkill(e.id); editing = null }) { Text("Удалить навык") }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && body.isNotBlank(), onClick = {
                    Ext.saveSkill(e.copy(name = name.trim(), description = desc.trim(), body = body.trim())); editing = null
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Отмена") } },
        )
    }
}

/* ---------- MCP ---------- */

private class McpPreset(val title: String, val about: String, val server: McpServer, val note: String)

/** Готовые подключения. Адреса и заголовки взяты из документации сервисов; значения ВАШ_… нужно заменить своими. */
private val MCP_PRESETS = listOf(
    McpPreset(
        "MP Manager",
        "Wildberries, Ozon, Яндекс Маркет. Бесплатно для пользователей MP Manager.",
        McpServer(
            "", "MP Manager", "https://mcp.mpmgr.ru",
            "Authorization: Bearer ВАШ_API_КЛЮЧ\nX-Organization-Id: ВАШ_ID_ОРГАНИЗАЦИИ",
        ),
        "Ключ создаётся в MP Manager: Доступы → API ключи, с правами ИИ «Чтение» и «Запись». ID организации тоже берётся в кабинете. По умолчанию доступны только инструменты чтения: чтобы разрешить запись, добавьте к адресу ?modes=write.",
    ),
    McpPreset(
        "Mobzio",
        "Заказы Wildberries, Ozon, Kaspi, Яндекс Маркет. Нужен тариф с диплинками.",
        McpServer("", "Mobzio", "https://app.mobz.io/mcp", "Authorization: Bearer mcp_ВАШ_КЛЮЧ"),
        "Ключ создаётся в кабинете Mobzio: Профиль → ИИ-агенты (MCP) → Создать ключ.",
    ),
    McpPreset(
        "TKBK: Wildberries",
        "Данные продавца Wildberries. Подписка TKBK MCP, 490 ₽ в месяц.",
        McpServer("", "TKBK Wildberries", "https://mcp.tkbk.online/mcp/wb", "Authorization: Bearer cr_ВАШ_КЛЮЧ_TKBK\nx-wb-token: ВАШ_ТОКЕН_WILDBERRIES"),
        "Ключ cr_… выдаёт TKBK, токен продавца берётся в кабинете Wildberries. Лимит 60 запросов в минуту.",
    ),
    McpPreset(
        "TKBK: Ozon",
        "Данные продавца Ozon. Подписка TKBK MCP, 490 ₽ в месяц.",
        McpServer(
            "", "TKBK Ozon", "https://mcp.tkbk.online/mcp/ozon",
            "Authorization: Bearer cr_ВАШ_КЛЮЧ_TKBK\nx-ozon-client-id: ВАШ_CLIENT_ID\nx-ozon-api-key: ВАШ_API_KEY_OZON",
        ),
        "Client-Id и Api-Key создаются в кабинете продавца Ozon.",
    ),
    McpPreset(
        "TKBK: Яндекс Маркет",
        "Данные продавца Яндекс Маркета. Подписка TKBK MCP, 490 ₽ в месяц.",
        McpServer(
            "", "TKBK Яндекс Маркет", "https://mcp.tkbk.online/mcp/ym",
            "Authorization: Bearer cr_ВАШ_КЛЮЧ_TKBK\nx-ym-api-key: ВАШ_API_KEY\nx-ym-business-id: ВАШ_BUSINESS_ID",
        ),
        "Api-Key создаётся в кабинете партнёра Яндекс Маркета.",
    ),
)

@Composable
fun McpSection() {
    var editing by remember { mutableStateOf<McpServer?>(null) }
    var catalog by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    Head("MCP-серверы")
    Hint("Подключаются по HTTP-адресу (Streamable HTTP). Инструменты сервера становятся доступны агенту. Серверы, которые запускаются командой на компьютере, на телефоне не работают.")
    Ext.servers.forEach { s ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = s.enabled, onCheckedChange = { Ext.saveServer(s.copy(enabled = it), connect = false) })
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground)
                Text("инструментов: ${s.tools.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
            }
            TextButton(enabled = !Ext.busy, onClick = { Ext.refreshServer(s.id) }) { Text("Обновить") }
            TextButton(onClick = { editing = s }) { Text("Изменить") }
        }
    }
    TextButton(onClick = { note = ""; editing = McpServer("", "", "") }) { Text("+ Добавить свой MCP-сервер") }
    TextButton(onClick = { catalog = true }) { Text("+ Выбрать из каталога (маркетплейсы России)") }

    if (catalog) {
        AlertDialog(
            onDismissRequest = { catalog = false },
            title = { Text("Каталог MCP-серверов") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    MCP_PRESETS.forEach { p ->
                        Column(
                            Modifier.fillMaxWidth().clickable { catalog = false; note = p.note; editing = p.server },
                        ) {
                            Text(p.title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                            Text(p.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(
                        "Это сторонние сервисы: проверьте условия и тариф у владельца. Свой сервер добавляется кнопкой «Добавить свой MCP-сервер».",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { catalog = false }) { Text("Закрыть") } },
        )
    }

    editing?.let { e ->
        var name by remember(e.id) { mutableStateOf(e.name) }
        var url by remember(e.id) { mutableStateOf(e.url) }
        var headers by remember(e.id) { mutableStateOf(e.headers) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (e.id.isEmpty()) "Новый MCP-сервер" else "MCP-сервер") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (note.isNotBlank()) Hint(note)
                    OutlinedTextField(name, { name = it }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(url, { url = it }, label = { Text("Адрес (https://…/mcp)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        headers, { headers = it }, minLines = 2, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Заголовки, по одному в строке (Authorization: Bearer …)") },
                    )
                    if (e.id.isNotEmpty()) TextButton(onClick = { Ext.deleteServer(e.id); editing = null }) { Text("Удалить сервер") }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && url.startsWith("http") && !headers.contains("ВАШ_"), onClick = {
                    Ext.saveServer(e.copy(name = name.trim(), url = url.trim(), headers = headers.trim())); editing = null
                }) { Text(if (headers.contains("ВАШ_")) "Замените ВАШ_… на свои данные" else "Сохранить и подключить") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Отмена") } },
        )
    }
}

/* ---------- Расписание ---------- */

@Composable
fun ScheduleSection() {
    val ctx = LocalContext.current
    var editing by remember { mutableStateOf<Schedule?>(null) }
    Head("Расписание")
    Hint("Промпт запускается сам в заданное время: приложение отправит его выбранной модели и пришлёт уведомление. Результат лежит в новом чате.")
    Ext.schedules.forEach { s ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = s.enabled, onCheckedChange = { Ext.saveSchedule(s.copy(enabled = it)) })
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground)
                Text(Scheduler.describe(s), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                val fmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale("ru"))
                val nx = if (s.enabled) Scheduler.next(s) else null
                Text(
                    (if (nx != null) "Следующий запуск: " + fmt.format(Date(nx)) else "Не запланировано") +
                        (if (s.lastRun > 0) "\nПоследний: " + fmt.format(Date(s.lastRun)) else ""),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline,
                )
            }
            TextButton(onClick = { Core.runScheduled(s); Core.message = "Запущено: ${s.name}" }) { Text("Сейчас") }
            TextButton(onClick = { editing = s }) { Text("Изменить") }
        }
    }
    TextButton(onClick = { editing = Schedule("", "", "") }) { Text("+ Добавить задачу") }
    val last = Prefs(ctx).lastAlarm
    Hint("Будильник расписания последний раз сработал: " + if (last > 0) SimpleDateFormat("d MMM, HH:mm:ss", Locale("ru")).format(Date(last)) else "ещё не срабатывал")
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    if (!pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
        Hint("Телефон может «усыплять» приложение, и задачи не сработают вовремя. Разрешите работу в фоне.")
        FilledTonalButton(onClick = {
            try {
                ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)))
            } catch (e: Exception) {
                ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }) { Text("Разрешить работу в фоне") }
    } else {
        Hint("Работа в фоне разрешена. Если телефон Xiaomi, Realme или Huawei, включите ещё «Автозапуск» для GreenMain в настройках приложения.")
    }

    editing?.let { e ->
        var name by remember(e.id) { mutableStateOf(e.name) }
        var prompt by remember(e.id) { mutableStateOf(e.prompt) }
        var hour by remember(e.id) { mutableStateOf(e.hour) }
        var minute by remember(e.id) { mutableStateOf(e.minute) }
        var days by remember(e.id) { mutableStateOf(e.days) }
        var prov by remember(e.id) { mutableStateOf(e.providerId) }
        var model by remember(e.id) { mutableStateOf(e.model) }
        var allow by remember(e.id) { mutableStateOf(e.allowActions) }
        val provOptions = listOf("" to "Активный провайдер") + Core.providers.map { it.id to it.name }
        val models = Core.providers.firstOrNull { it.id == prov }?.models.orEmpty()
        val modelOptions = listOf("" to "Выбранная в провайдере") + models.map { it to it }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (e.id.isEmpty()) "Новая задача" else "Задача") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Название (например, Новости)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        prompt, { prompt = it }, minLines = 3, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Промпт (например, собери главные новости дня)") },
                    )
                    FilledTonalButton(onClick = {
                        TimePickerDialog(ctx, { _, h, m -> hour = h; minute = m }, hour, minute, true).show()
                    }) { Text("Время: %02d:%02d".format(hour, minute)) }
                    val dayNames = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
                    Text("Дни недели", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        dayNames.forEachIndexed { i, n ->
                            val bit = 1 shl i
                            val on = days and bit != 0
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
                                    .border(1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                                    .clickable { days = days xor bit },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    n,
                                    maxLines = 1,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { days = 127 }) { Text("Каждый день") }
                        TextButton(onClick = { days = 31 }) { Text("Будни") }
                        TextButton(onClick = { days = 96 }) { Text("Выходные") }
                    }
                    Text(
                        if (days and 127 == 0) "Выберите хотя бы один день"
                        else "Выбрано: " + dayNames.filterIndexed { i, _ -> days and (1 shl i) != 0 }.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (days and 127 == 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Picker("Провайдер", provOptions, prov) { prov = it; model = "" }
                    Picker("Модель", modelOptions, model) { model = it }
                    Row(Modifier.fillMaxWidth().clickable { allow = !allow }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = allow, onCheckedChange = { allow = it })
                        Text("Разрешить действия без вопросов (файлы, команды, MCP)", style = MaterialTheme.typography.bodySmall)
                    }
                    if (e.id.isNotEmpty()) TextButton(onClick = { Ext.deleteSchedule(e.id); editing = null }) { Text("Удалить задачу") }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && prompt.isNotBlank() && days and 127 != 0, onClick = {
                    Ext.saveSchedule(e.copy(name = name.trim(), prompt = prompt.trim(), hour = hour, minute = minute, days = days, providerId = prov, model = model, allowActions = allow))
                    editing = null
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Отмена") } },
        )
    }
}
