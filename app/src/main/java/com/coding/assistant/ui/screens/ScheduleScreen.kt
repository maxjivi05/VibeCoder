package com.coding.assistant.ui.screens

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Today
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.schedule.Repeat
import com.coding.assistant.schedule.ScheduledTask
import com.coding.assistant.ui.components.AppButton
import com.coding.assistant.ui.components.AppCard
import com.coding.assistant.ui.components.AppSheet
import com.coding.assistant.ui.components.AppSwitch
import com.coding.assistant.ui.components.ConfirmDialog
import com.coding.assistant.ui.components.EffortControl
import com.coding.assistant.ui.components.IconTile
import com.coding.assistant.ui.components.ScreenHeader
import com.coding.assistant.ui.components.SectionLabel
import com.coding.assistant.ui.components.SegmentedControl
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.CardSurface
import com.coding.assistant.ui.theme.Danger
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.ui.theme.TextTertiary
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

@Composable
fun ScheduleScreen(app: MainApplication, onOpenChat: () -> Unit) {
    val tasks by app.scheduler.tasks.collectAsStateWithLifecycle()
    val running by app.scheduler.running.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<ScheduledTask?>(null) }
    val create = {
        val next = LocalDateTime.now().plusHours(1)
        editing = ScheduledTask(
            System.currentTimeMillis(), "", "", hour = next.hour, date = next.toLocalDate().toEpochDay(),
            days = setOf(next.dayOfWeek.value), project = app.workspaceManager.activeKey(),
        )
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.tab_schedule)) { IconTile(Icons.Default.Add, stringResource(R.string.schedule_new), create) }
        if (tasks.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            ) {
                Icon(Icons.Default.Schedule, contentDescription = null, tint = Accent, modifier = Modifier.size(48.dp))
                Text(stringResource(R.string.schedule_empty), style = MaterialTheme.typography.titleMedium, color = TextPrimary, textAlign = TextAlign.Center)
                AppButton(stringResource(R.string.schedule_new), create, icon = Icons.Default.Add)
            }
        }
        LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(tasks, key = { it.id }) { task ->
                TaskCard(
                    task, task.id in running,
                    onEdit = { editing = task },
                    onToggle = { on -> if (on && task.copy(enabled = true).nextRun() == null) editing = task else app.scheduler.setEnabled(task.id, on) },
                    onRun = { app.scheduler.run(task.id) },
                    onOpen = { app.taskGuard.run { app.agent.switchToSession(task.lastSession); onOpenChat() } },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
    editing?.let { task ->
        TaskEditor(
            task, isNew = tasks.none { it.id == task.id },
            onSave = { app.scheduler.save(it); editing = null },
            onDelete = { app.scheduler.delete(task.id); editing = null },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun TaskCard(
    task: ScheduledTask, running: Boolean, onEdit: () -> Unit, onToggle: (Boolean) -> Unit, onRun: () -> Unit, onOpen: () -> Unit, modifier: Modifier,
) {
    val context = LocalContext.current
    fun moment(time: Long) = DateUtils.formatDateTime(
        context, time, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL,
    )
    AppCard(modifier, onClick = onEdit) {
        Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(task.name, style = MaterialTheme.typography.titleMedium, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val project = android.net.Uri.decode(task.project).trimEnd('/').substringAfterLast('/').substringAfterLast(':')
                    Text(listOf(nameOf(task.repeat), timeOf(task), project).filter { it.isNotEmpty() }.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
                if (running) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                else IconButton(onClick = onRun) { Icon(Icons.Default.PlayArrow, stringResource(R.string.schedule_run_now), tint = TextSecondary) }
                AppSwitch(task.enabled, onToggle)
            }
            task.nextRun()?.let {
                Text(stringResource(R.string.schedule_next, moment(it)), style = MaterialTheme.typography.labelMedium, color = Accent)
            }
            if (task.lastRun > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        task.lastFailed ?: stringResource(R.string.schedule_last, moment(task.lastRun)), style = MaterialTheme.typography.labelMedium,
                        color = if (task.lastFailed != null) Danger else TextTertiary, modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                    )
                    if (task.lastSession.isNotEmpty()) TextButton(onClick = onOpen) { Text(stringResource(R.string.schedule_result)) }
                }
            }
        }
    }
}

@Composable
private fun nameOf(repeat: Repeat): String = stringResource(
    when (repeat) {
        Repeat.ONCE -> R.string.repeat_once
        Repeat.DAILY -> R.string.repeat_daily
        Repeat.WEEKLY -> R.string.repeat_weekly
        Repeat.MONTHLY -> R.string.repeat_monthly
    },
)

@Composable
private fun timeOf(task: ScheduledTask): String {
    val context = LocalContext.current
    val at = LocalTime.of(task.hour, task.minute).atDate(LocalDate.now()).atZone(ZoneId.systemDefault())
    return DateFormat.getTimeFormat(context).format(java.util.Date.from(at.toInstant()))
}

@Composable
private fun dateOf(task: ScheduledTask): String {
    val at = LocalDate.ofEpochDay(task.date).atTime(12, 0).atZone(ZoneId.systemDefault())
    return DateFormat.getMediumDateFormat(LocalContext.current).format(java.util.Date.from(at.toInstant()))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskEditor(start: ScheduledTask, isNew: Boolean, onSave: (ScheduledTask) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var task by remember { mutableStateOf(start) }
    var picking by remember { mutableStateOf<Repeat?>(null) }
    var pickingTime by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val possible = task.prompt.isNotBlank() && task.nextRun(ZonedDateTime.now()) != null
    AppSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (isNew) R.string.schedule_new else R.string.schedule_edit), style = MaterialTheme.typography.titleLarge,
                    color = TextPrimary, modifier = Modifier.weight(1f),
                )
                if (!isNew) IconTile(Icons.Default.Delete, stringResource(R.string.delete), { deleting = true })
            }
            OutlinedTextField(
                task.prompt, { task = task.copy(prompt = it) }, Modifier.fillMaxWidth().heightIn(min = 110.dp),
                label = { Text(stringResource(R.string.schedule_prompt)) }, maxLines = 8,
            )
            OutlinedTextField(
                task.name, { task = task.copy(name = it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.connector_name)) }, singleLine = true,
            )
            SectionLabel(stringResource(R.string.schedule_repeat))
            SegmentedControl(Repeat.entries, task.repeat, label = { nameOf(it) }, onSelect = { task = task.copy(repeat = it) })
            if (task.repeat == Repeat.WEEKLY) DayChips(task.days) { task = task.copy(days = it) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (task.repeat == Repeat.ONCE || task.repeat == Repeat.MONTHLY) {
                    val label = if (task.repeat == Repeat.ONCE) dateOf(task)
                    else stringResource(R.string.schedule_day, LocalDate.ofEpochDay(task.date).dayOfMonth)
                    AppButton(label, { picking = task.repeat }, Modifier.weight(1f), primary = false, icon = Icons.Default.Today)
                }
                AppButton(timeOf(task), { pickingTime = true }, Modifier.weight(1f), primary = false, icon = Icons.Default.Schedule)
            }
            SectionLabel(stringResource(R.string.effort))
            EffortControl(task.effort, { task = task.copy(effort = it) })
            AppButton(
                stringResource(R.string.save),
                {
                    val name = task.name.ifBlank { task.prompt.lineSequence().first { it.isNotBlank() }.take(48) }.trim()
                    onSave(task.copy(name = name, prompt = task.prompt.trim(), enabled = true))
                },
                Modifier.fillMaxWidth(), enabled = possible,
            )
        }
    }
    if (picking != null) {
        val state = rememberDatePickerState(initialSelectedDateMillis = task.date * DAY_MS)
        DatePickerDialog(
            onDismissRequest = { picking = null },
            confirmButton = {
                TextButton(onClick = { state.selectedDateMillis?.let { task = task.copy(date = it / DAY_MS) }; picking = null }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { picking = null }) { Text(stringResource(R.string.cancel)) } },
        ) { DatePicker(state) }
    }
    if (pickingTime) {
        val state = rememberTimePickerState(task.hour, task.minute, DateFormat.is24HourFormat(LocalContext.current))
        AlertDialog(
            onDismissRequest = { pickingTime = false }, containerColor = CardSurface,
            text = { TimePicker(state) },
            confirmButton = {
                TextButton(onClick = { task = task.copy(hour = state.hour, minute = state.minute); pickingTime = false }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { pickingTime = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (deleting) {
        ConfirmDialog(
            stringResource(R.string.delete_named, start.name), stringResource(R.string.delete), onConfirm = onDelete, onDismiss = { deleting = false },
        )
    }
}

@Composable
private fun DayChips(days: Set<Int>, onChange: (Set<Int>) -> Unit) {
    val first = WeekFields.of(Locale.getDefault()).firstDayOfWeek
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        DayOfWeek.entries.indices.map { first.plus(it.toLong()) }.forEach { day ->
            val on = day.value in days
            FilterChip(
                on, { onChange(if (on) days - day.value else days + day.value) },
                { Text(day.getDisplayName(TextStyle.NARROW_STANDALONE, Locale.getDefault()), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                Modifier.weight(1f),
            )
        }
    }
}

private const val DAY_MS = 86_400_000L
