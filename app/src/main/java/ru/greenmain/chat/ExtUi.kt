package ru.greenmain.chat

import android.app.TimePickerDialog
import androidx.compose.foundation.clickable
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

@Composable
fun McpSection() {
    var editing by remember { mutableStateOf<McpServer?>(null) }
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
    TextButton(onClick = { editing = McpServer("", "", "") }) { Text("+ Добавить MCP-сервер") }

    editing?.let { e ->
        var name by remember(e.id) { mutableStateOf(e.name) }
        var url by remember(e.id) { mutableStateOf(e.url) }
        var headers by remember(e.id) { mutableStateOf(e.headers) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (e.id.isEmpty()) "Новый MCP-сервер" else "MCP-сервер") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                TextButton(enabled = name.isNotBlank() && url.startsWith("http"), onClick = {
                    Ext.saveServer(e.copy(name = name.trim(), url = url.trim(), headers = headers.trim())); editing = null
                }) { Text("Сохранить и подключить") }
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
            }
            TextButton(onClick = { Core.runScheduled(s); Core.message = "Запущено: ${s.name}" }) { Text("Сейчас") }
            TextButton(onClick = { editing = s }) { Text("Изменить") }
        }
    }
    TextButton(onClick = { editing = Schedule("", "", "") }) { Text("+ Добавить задачу") }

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
                    listOf(0..3, 4..6).forEach { range ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (i in range) {
                                val bit = 1 shl i
                                FilterChip(
                                    selected = days and bit != 0,
                                    onClick = { days = days xor bit },
                                    label = { Text(dayNames[i], maxLines = 1) },
                                )
                            }
                        }
                    }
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
