package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.accounts.LEGACY_ACCOUNT_ID
import com.beykus.beygram.kmp.accounts.MAX_ACCOUNT_SLOTS
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramThemeMode
import kotlinx.coroutines.launch

private enum class AccountConfirmation { Logout, Remove }

/** Always available, including the phone/QR login screen for a newly created slot. */
@Composable
internal fun DesktopAccountWorkspace(
    manager: SerialAccountManager,
    lightChrome: Boolean,
    content: @Composable (TdGateway) -> Unit,
) {
    val state by manager.state.collectAsState()
    val scope = rememberCoroutineScope()
    val active = state as? SerialAccountState.Active
    var picker by remember(active?.gateway) { mutableStateOf(false) }
    var confirmation by remember(active?.gateway) { mutableStateOf<AccountConfirmation?>(null) }
    val registry = state.registry
    val login by (active?.gateway?.login?.collectAsState(LoginStep.Loading) ?: remember { mutableStateOf(LoginStep.Loading) })
    val owner by (active?.gateway?.verifiedDocumentOwner?.collectAsState() ?: remember { mutableStateOf<Long?>(null) })
    val verifiedReady = login == LoginStep.Ready && owner != null
    val removable = registry.active != LEGACY_ACCOUNT_ID && (verifiedReady || login == LoginStep.Phone)
    fun execute(block: suspend () -> Unit) {
        picker = false
        confirmation = null
        scope.launch { block() }
    }

    BeyGramTheme(mode = if (lightChrome) BeyGramThemeMode.Light else BeyGramThemeMode.Dark) {
        Column(Modifier.fillMaxSize()) {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { picker = true }, enabled = active != null,
                        modifier = Modifier.testTag("desktopAccounts")) { Text("Аккаунты · ${registry.label(registry.active)}") }
                    Spacer(Modifier.weight(1f))
                    if (state is SerialAccountState.Switching) Text("Переключение…", style = MaterialTheme.typography.labelMedium)
                }
            }
            active?.notice?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 10.dp)) }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (val current = state) {
                    is SerialAccountState.Active -> key(current.gateway) { content(current.gateway) }
                    is SerialAccountState.Switching, is SerialAccountState.Dormant -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    is SerialAccountState.Blocked -> Column(
                        Modifier.align(Alignment.Center).widthIn(max = 440.dp).padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(current.reason, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("desktopAccountsBlocked"))
                    }
                }
            }
        }
        if (picker && active != null) Dialog(onDismissRequest = { picker = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                Surface(
                    Modifier.widthIn(max = 420.dp).fillMaxWidth().heightIn(max = 620.dp),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Аккаунты Telegram", style = MaterialTheme.typography.titleLarge)
                        Text("Подключён только выбранный аккаунт. Остальные сессии сохранены, но не работают в фоне.",
                            style = MaterialTheme.typography.bodySmall)
                        registry.slots.forEachIndexed { index, id ->
                            val selected = id == registry.active
                            OutlinedButton(onClick = { execute { manager.switchTo(active.gateway, id) } },
                                enabled = !selected, modifier = Modifier.fillMaxWidth().testTag("desktopAccountSlot-$index")) {
                                Text(registry.label(id) + if (selected) " · выбран" else "")
                            }
                        }
                        Button(onClick = { execute { manager.add(active.gateway) } }, enabled = registry.slots.size < MAX_ACCOUNT_SLOTS,
                            modifier = Modifier.fillMaxWidth().testTag("desktopAccountAdd")) { Text("Добавить аккаунт") }
                        OutlinedButton(onClick = { confirmation = AccountConfirmation.Logout }, enabled = verifiedReady,
                            modifier = Modifier.fillMaxWidth().testTag("desktopAccountLogout")) { Text("Выйти из Telegram") }
                        OutlinedButton(onClick = { confirmation = AccountConfirmation.Remove }, enabled = removable,
                            modifier = Modifier.fillMaxWidth().testTag("desktopAccountRemove")) { Text("Убрать выбранный слот") }
                        Text("Оформление, внешние музыкальные провайдеры и общие параметры прокси остаются общими.",
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { picker = false }, modifier = Modifier.align(Alignment.End)) { Text("Закрыть") }
                    }
                }
            }
        }
        confirmation?.let { action ->
            AlertDialog(onDismissRequest = { confirmation = null },
                title = { Text(if (action == AccountConfirmation.Logout) "Выйти из Telegram?" else "Убрать слот?") },
                text = { Text(if (action == AccountConfirmation.Logout)
                    "Текущий аккаунт будет разлогинен через TDLib. Остальные сессии не затрагиваются. Несохранённые черновики этого аккаунта могут быть потеряны."
                    else "Если аккаунт подключён, сначала будет выполнен выход из Telegram. Запись слота будет удалена; локальные файлы не удаляются. Несохранённые черновики этого аккаунта могут быть потеряны.") },
                confirmButton = { TextButton(onClick = {
                    val expected = active?.gateway ?: return@TextButton
                    execute { if (action == AccountConfirmation.Logout) manager.logout(expected) else manager.remove(expected) }
                }, modifier = Modifier.testTag("desktopAccountConfirm")) { Text("Подтвердить") } },
                dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Отмена") } },
            )
        }
    }
}
