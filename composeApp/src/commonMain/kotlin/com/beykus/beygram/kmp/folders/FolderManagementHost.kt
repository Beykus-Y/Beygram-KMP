package com.beykus.beygram.kmp.folders

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private class RenameEditor(val id: Int, val session: FolderRenameSession, val baseline: FolderRenameDraft)

/** Long-press on the existing tab/rail opens the real folder list, like Android Stable.
 * Only Rename is available; no decorative create/delete/order/share actions. */
@Composable
internal fun FolderManagementHost(
    gateway: ChatFoldersGateway,
    snapshot: ChatFoldersSnapshot,
    content: @Composable (((Int?) -> Unit)?) -> Unit,
) {
    val rename = gateway as? ChatFolderRenameGateway
    if (rename == null) {
        content(null)
    } else {
        val verified by rename.folderRenameIdentityVerified.collectAsState()
        val probe by rename.folderRenameOwnerRevision.collectAsState()
        if (!verified || !snapshot.initialized || snapshot.folders.isEmpty()) {
            content(null)
        } else {
            key(rename, probe) {
                ActiveFolderManagementHost(gateway, snapshot, rename, probe, content)
            }
        }
    }
}

/** Keep the keyed composition's inline lambda free of editor control-flow returns;
 * Kotlin/Compose's temporary non-local-return marker is not a valid DEX method. */
@Composable
private fun ActiveFolderManagementHost(
    gateway: ChatFoldersGateway,
    snapshot: ChatFoldersSnapshot,
    rename: ChatFolderRenameGateway,
    probe: Long,
    content: @Composable (((Int?) -> Unit)?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var mounted by remember { mutableStateOf(true) }
    var manager by remember { mutableStateOf<Any?>(null) }
    var entryRevision by remember { mutableStateOf(0L) }
    var editor by remember { mutableStateOf<RenameEditor?>(null) }
    var busy by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf<Any?>(null) }
    var actionRevision by remember { mutableStateOf(0L) }
    var text by remember { mutableStateOf("") }
    var locked by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { mounted = false } }

    fun identityCurrent() = mounted && rename.folderRenameIdentityVerified.value &&
        rename.folderRenameOwnerRevision.value == probe
    fun managerCurrent(token: Any) = identityCurrent() && manager === token
    fun hasFolder(id: Int) = gateway.chatFolders.value.folders.any { it.id == id }
    fun editorCurrent(token: Any, value: RenameEditor) =
        managerCurrent(token) && editor === value && hasFolder(value.id) && value.session.isCurrent()
    fun clearEditor() {
        entryRevision++
        actionRevision++
        editor = null
        text = ""
        locked = false
        failure = null
    }
    fun closeManager(token: Any, revision: Long) {
        if (managerCurrent(token) && editor == null && !busy && entryRevision == revision) {
            clearEditor()
            manager = null
            entryRevision++
        }
    }
    val entry = entryRevision
    content { id ->
        if (identityCurrent() && entryRevision == entry && manager == null &&
            gateway.chatFolders.value === snapshot && (id == null || hasFolder(id))) {
            entryRevision++
            failure = null
            manager = Any()
        }
    }
    val token = manager
    if (token != null) {
        val currentEditor = editor
        LaunchedEffect(token, snapshot.folders.map { it.id }) {
            if (managerCurrent(token) && editor?.let { !hasFolder(it.id) } == true) {
                clearEditor()
                operation = null
                busy = false
                failure = "Папка больше недоступна"
            }
        }

        if (currentEditor == null) {
            val rowRevision = entryRevision
            AlertDialog(
                onDismissRequest = { closeManager(token, rowRevision) },
                title = { Text("Папки чатов") },
                text = {
                    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        snapshot.folders.forEach { folder ->
                            TextButton(
                                enabled = !busy,
                                onClick = {
                                    if (managerCurrent(token) && editor == null && !busy && entryRevision == rowRevision &&
                                        gateway.chatFolders.value === snapshot && hasFolder(folder.id)) {
                                        val op = Any()
                                        operation = op
                                        entryRevision++
                                        busy = true
                                        failure = null
                                        scope.launch {
                                            try {
                                                val session = rename.openFolderRenameSession(probe, folder.id)
                                                fun current() = managerCurrent(token) && editor == null && busy && operation === op &&
                                                    hasFolder(folder.id) && gateway.chatFolders.value === snapshot
                                                val loaded = session?.load(::current)
                                                if (current()) {
                                                    if (loaded != null && session != null && session.isCurrent()) {
                                                        text = loaded.title
                                                        editor = RenameEditor(folder.id, session, loaded)
                                                        actionRevision++
                                                        locked = false
                                                    } else failure = "Не удалось загрузить папку"
                                                } else if (managerCurrent(token) && editor == null && operation === op) {
                                                    failure = "Список папок изменился. Откройте папку снова."
                                                }
                                            } finally {
                                                if (managerCurrent(token) && operation === op) {
                                                    operation = null
                                                    busy = false
                                                }
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().testTag("folderRenameRow-${folder.id}"),
                            ) { Text(folder.title) }
                        }
                        if (busy) Text("Загрузка…")
                        failure?.let { Text(it, Modifier.testTag("folderRenameError")) }
                    }
                },
                confirmButton = { TextButton(enabled = !busy, onClick = { closeManager(token, rowRevision) },
                    modifier = Modifier.testTag("folderManagerClose")) { Text("Закрыть") } },
                modifier = Modifier.testTag("folderManagerDialog"),
            )
        } else {
            val value = currentEditor
            fun current() = editorCurrent(token, value)
            fun dismiss() {
                if (managerCurrent(token) && editor === value && !busy) clearEditor()
            }
            val capturedAction = actionRevision
            fun canSave() = current() && capturedAction == actionRevision && !busy && !locked && validFolderRename(text) &&
                text.trim() != value.baseline.title
            fun applyResult(result: FolderRenameResult, checking: Boolean) {
                if (current()) when (result) {
                    FolderRenameResult.Accepted -> clearEditor()
                    FolderRenameResult.Unchanged -> {
                        if (checking) {
                            locked = false
                            failure = "Папка не изменилась. Можно сохранить снова."
                        } else clearEditor()
                    }
                    FolderRenameResult.Invalid -> failure = "Название: от 1 до 12 символов"
                    FolderRenameResult.ChangedExternally -> {
                        locked = true
                        failure = "Папка изменена. Закройте редактор и откройте заново."
                    }
                    FolderRenameResult.Unconfirmed -> {
                        locked = true
                        failure = "Не удалось подтвердить изменение. Проверьте папку."
                    }
                    FolderRenameResult.Retired -> {
                        locked = true
                        failure = "Папка больше недоступна"
                    }
                }
            }
            fun save(): Boolean = if (!canSave()) false else {
                val desired = text
                val op = Any()
                operation = op
                actionRevision++
                busy = true
                failure = null
                scope.launch {
                    fun workCurrent() = current() && operation === op
                    try {
                        val result = value.session.save(value.baseline, desired, ::workCurrent)
                        if (workCurrent()) applyResult(result, false)
                    } finally {
                        if (managerCurrent(token) && operation === op) {
                            operation = null
                            busy = false
                        }
                    }
                }
                true
            }
            AlertDialog(
                onDismissRequest = ::dismiss,
                title = { Text("Название папки") },
                text = {
                    Column {
                        OutlinedTextField(
                            value = text,
                            onValueChange = { if (current() && !busy && !locked) { text = it; actionRevision++ } },
                            enabled = current() && !busy && !locked,
                            singleLine = true,
                            isError = !validFolderRename(text),
                            label = { Text("Название") },
                            supportingText = { Text("От 1 до 12 символов") },
                            modifier = Modifier.fillMaxWidth().testTag("folderRenameName"),
                        )
                        if (busy) Text("Сохранение…")
                        failure?.let { Text(it, Modifier.testTag("folderRenameError")) }
                    }
                },
                confirmButton = {
                    if (locked) TextButton(
                        enabled = current() && !busy,
                        onClick = {
                            if (current() && !busy && locked && capturedAction == actionRevision) {
                                val op = Any()
                                operation = op
                                actionRevision++
                                busy = true
                                failure = null
                                scope.launch {
                                    fun workCurrent() = current() && operation === op
                                    try {
                                        val result = value.session.check(value.baseline, ::workCurrent)
                                        if (workCurrent()) applyResult(result, true)
                                    } finally {
                                        if (managerCurrent(token) && operation === op) {
                                            operation = null
                                            busy = false
                                        }
                                    }
                                }
                            }
                        },
                        modifier = Modifier.testTag("folderRenameCheck"),
                    ) { Text("Проверить") }
                    else TextButton(
                        enabled = canSave(),
                        onClick = { save() },
                        modifier = Modifier.testTag("folderRenameSave").semantics {
                            if (canSave()) customActions =
                                listOf(CustomAccessibilityAction("Сохранить", ::save))
                        },
                    ) { Text("Сохранить") }
                },
                dismissButton = { TextButton(enabled = !busy, onClick = ::dismiss,
                    modifier = Modifier.testTag("folderRenameCancel")) { Text("Отмена") } },
                modifier = Modifier.testTag("folderRenameDialog"),
            )
        }
    }
}
