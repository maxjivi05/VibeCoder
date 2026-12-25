package com.coding.assistant.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.coding.assistant.MainApplication
import com.coding.assistant.R
import com.coding.assistant.skills.Skill
import com.coding.assistant.skills.SkillSet
import com.coding.assistant.ui.components.AppButton
import com.coding.assistant.ui.components.AppCard
import com.coding.assistant.ui.components.AppSheet
import com.coding.assistant.ui.components.AppSwitch
import com.coding.assistant.ui.components.ConfirmDialog
import com.coding.assistant.ui.components.IconTile
import com.coding.assistant.ui.components.MessageBanner
import com.coding.assistant.ui.components.ScreenHeader
import com.coding.assistant.ui.components.SectionLabel
import com.coding.assistant.ui.components.SkillSetCard
import com.coding.assistant.ui.components.TextPrompt
import com.coding.assistant.ui.theme.CodeStyle
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextSecondary
import com.coding.assistant.workspace.StoragePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SkillsScreen(app: MainApplication) {
    val store = app.skills
    val skills by store.skills.collectAsStateWithLifecycle()
    val sets by app.skillSets.entries.collectAsStateWithLifecycle()
    var removing by remember { mutableStateOf<SkillSet?>(null) }
    LaunchedEffect(Unit) { app.skillSets.refresh(force = true) }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Skill?>(null) }
    var linking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { app.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() } }.mapCatching { store.import(it, StoragePaths.nameOf(app, uri)).getOrThrow() }
            }
            result.fold({ editing = it }, { error = it.message.orEmpty() })
        }
    }

    @Composable
    fun Entry(label: Int, icon: ImageVector, action: () -> Unit) = DropdownMenuItem(
        text = { Text(stringResource(label)) }, leadingIcon = { Icon(icon, contentDescription = null) }, onClick = { menu = false; action() },
    )

    val listState = rememberLazyListState()
    val ownCount = skills.count { !it.builtIn }
    var shownCount by remember { mutableIntStateOf(ownCount) }
    LaunchedEffect(ownCount) {
        if (ownCount > shownCount) listState.scrollToItem(0)
        shownCount = ownCount
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.tab_skills)) {
            Box {
                IconTile(Icons.Default.Add, stringResource(R.string.skill_add), { menu = true })
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    Entry(R.string.skill_new, Icons.Default.Edit) { editing = Skill("", "", "", "") }
                    Entry(R.string.skill_from_link, Icons.Default.Link) { linking = true }
                    Entry(R.string.skill_from_file, Icons.Default.FileOpen) { file.launch(arrayOf("*/*")) }
                }
            }
        }
        LazyColumn(state = listState, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            error?.let { item { MessageBanner(stringResource(R.string.skill_import_failed, it), onDismiss = { error = null }) } }
            if (sets.isNotEmpty()) item { SectionLabel(stringResource(R.string.skill_sets)) }
            items(sets, key = { "set-${it.set.id}" }) { SkillSetCard(it, app.skillSets, Modifier.animateItem(), onDelete = { removing = it.set }) }
            val (shipped, own) = skills.partition { it.builtIn }
            if (own.isNotEmpty()) item { SectionLabel(stringResource(R.string.skills_own), Modifier.padding(top = 8.dp)) }
            items(own, key = { it.id }) { SkillRow(it, { on -> store.setEnabled(it.id, on) }, { editing = it }, Modifier.animateItem()) }
            if ((own.isNotEmpty() || sets.isNotEmpty()) && shipped.isNotEmpty()) item { SectionLabel(stringResource(R.string.skills_included), Modifier.padding(top = 8.dp)) }
            items(shipped, key = { it.id }) { SkillRow(it, { on -> store.setEnabled(it.id, on) }, { editing = it }, Modifier.animateItem()) }
        }
    }
    editing?.let { skill ->
        SkillEditor(
            skill, resettable = store.isChanged(skill),
            onSave = { name, about, body ->
                store.save(skill.id.ifEmpty { null }, name, about, body).onFailure { error = it.message.orEmpty() }
                editing = null
            },
            onDelete = { store.delete(skill.id); editing = null },
            onDismiss = { editing = null },
        )
    }
    removing?.let { set ->
        ConfirmDialog(
            stringResource(R.string.delete_named, set.name), stringResource(R.string.delete),
            onConfirm = { app.skillSets.delete(set.id); removing = null }, onDismiss = { removing = null },
        )
    }
    if (linking) {
        TextPrompt(
            title = stringResource(R.string.skill_from_link), initial = "", confirm = stringResource(R.string.add), label = stringResource(R.string.skill_link),
            onConfirm = { url -> scope.launch { withContext(Dispatchers.IO) { store.importFrom(url) }.fold({ editing = it }, { error = it.message.orEmpty() }) } },
            onDismiss = { linking = false },
        )
    }
}

@Composable
private fun SkillRow(skill: Skill, onToggle: (Boolean) -> Unit, onOpen: () -> Unit, modifier: Modifier) {
    AppCard(modifier, onClick = onOpen) {
        Row(Modifier.padding(start = 16.dp, end = 14.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(skill.name, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Text(skill.description, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 3)
            }
            AppSwitch(skill.enabled, onToggle)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkillEditor(
    skill: Skill, resettable: Boolean, onSave: (name: String, about: String, body: String) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(skill.name) }
    var about by remember { mutableStateOf(skill.description) }
    var body by remember { mutableStateOf(skill.body) }
    var deleting by remember { mutableStateOf(false) }
    val changed = name != skill.name || about != skill.description || body != skill.body
    AppSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    skill.name.ifEmpty { stringResource(R.string.skill_new) }, style = MaterialTheme.typography.titleLarge, color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (skill.id.isNotEmpty() && !skill.builtIn) {
                    IconTile(
                        if (resettable) Icons.Default.Restore else Icons.Default.Delete,
                        stringResource(if (resettable) R.string.skill_reset else R.string.delete), { deleting = true },
                    )
                }
            }
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.connector_name)) }, singleLine = true)
            OutlinedTextField(about, { about = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.skill_when)) }, maxLines = 3)
            OutlinedTextField(
                body, { body = it.take(Skill.MAX_BODY) }, Modifier.fillMaxWidth().heightIn(min = 180.dp),
                label = { Text(stringResource(R.string.skill_instructions)) }, textStyle = CodeStyle,
            )
            AppButton(
                stringResource(R.string.save), { onSave(name, about, body) }, Modifier.fillMaxWidth(),
                enabled = changed && name.isNotBlank() && about.isNotBlank() && body.isNotBlank(),
            )
        }
    }
    if (deleting) {
        ConfirmDialog(
            stringResource(if (resettable) R.string.skill_reset_confirm else R.string.delete_named, skill.name),
            stringResource(if (resettable) R.string.skill_reset else R.string.delete), onConfirm = onDelete, onDismiss = { deleting = false },
        )
    }
}
