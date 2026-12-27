package com.beykus.beygram.kmp.notifications

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.TdGateway
import com.beykus.beygram.kmp.ui.workspaceColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Account-bound settings inside the existing Notifications section. */
@Composable
internal fun TriggerWordsSettings(gateway: TdGateway) {
    if (!triggerWordsSupported) return
    val session = gateway.triggerWords
    val state by session.state.collectAsState()
    val verifiedOwner by gateway.verifiedDocumentOwner.collectAsState()
    val epoch by gateway.authEpoch.collectAsState()
    val identity = state.identity?.takeIf { it.account == verifiedOwner && it.epoch == epoch && session.currentIdentity() == it }
    val p = workspaceColors()
    Text("Триггер-слова",color = p.text,fontWeight = FontWeight.SemiBold)
    if (identity == null || !state.storageReady) {
        Text(if (identity == null) "Ожидается подтверждение аккаунта." else "Настройки недоступны.",
            color = p.muted,fontSize = 12.sp)
        return
    }
    TriggerWordsEditor(session,state,identity)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TriggerWordsEditor(session: TriggerWordsSession,state: TriggerWordsState,identity: TriggerIdentity) {
    val p = workspaceColors()
    val scope = rememberCoroutineScope()
    var pattern by remember(identity) { mutableStateOf("") }
    var mode by remember(identity) { mutableStateOf(TriggerLiteralMode.WholeWord) }
    var ignoreCase by remember(identity) { mutableStateOf(true) }
    var saving by remember(identity) { mutableStateOf(false) }
    var error by remember(identity) { mutableStateOf(false) }
    fun save(rules: List<TriggerRule>, clearDraft: Boolean = false) {
        if (saving) return
        saving = true
        error = false
        val expected = state.revision
        scope.launch {
            val ok = withContext(Dispatchers.Default) { session.replaceRules(identity,expected,rules) }
            saving = false
            if (session.currentIdentity() == identity) {
                error = !ok
                if (ok && clearDraft) pattern = ""
            }
        }
    }

    Text("Оповещения о новых входящих сообщениях в заглушённых чатах. Текст сообщения не сохраняется.",color = p.muted,fontSize = 12.sp)
    OutlinedTextField(
        value = pattern, onValueChange = { pattern = it.take(TRIGGER_MAX_PATTERN) },
        label = { Text("Слово или фраза") }, singleLine = true,
        enabled = !saving, modifier = Modifier.fillMaxWidth().testTag("triggerPattern"),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = mode == TriggerLiteralMode.WholeWord, onClick = { mode = TriggerLiteralMode.WholeWord },
            label = { Text("Целое слово") },enabled = !saving)
        FilterChip(selected = mode == TriggerLiteralMode.Contains, onClick = { mode = TriggerLiteralMode.Contains },
            label = { Text("Содержит") },enabled = !saving)
        FilterChip(selected = ignoreCase,onClick = { ignoreCase = !ignoreCase },
            label = { Text("Без учёта регистра") },enabled = !saving)
    }
    val draft = TriggerRule(pattern,mode,ignoreCase)
    Button(
        onClick = { save(state.rules + draft,clearDraft = true) },
        enabled = !saving && state.rules.size < TRIGGER_MAX_RULES && triggerRuleValid(draft),
        modifier = Modifier.testTag("triggerAdd"),
    ) { Text("Добавить") }
    if (error) Text("Не удалось сохранить правило. Проверьте текущий аккаунт.",color = MaterialTheme.colorScheme.error,fontSize = 12.sp)

    state.rules.forEachIndexed { index,rule ->
        Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(rule.pattern,color = p.text,fontWeight = FontWeight.Medium)
                Text(if (rule.mode == TriggerLiteralMode.WholeWord) "Целое слово" else "Содержит",
                    color = p.muted,fontSize = 12.sp)
            }
            Switch(checked = rule.enabled,enabled = !saving,
                onCheckedChange = { checked -> save(state.rules.mapIndexed { i,r -> if (i==index) r.copy(enabled=checked) else r }) },
                modifier = Modifier.testTag("triggerEnabled-$index"))
            TextButton(onClick = { save(state.rules.filterIndexed { i,_ -> i != index }) },enabled = !saving,
                modifier = Modifier.testTag("triggerDelete-$index")) { Text("Удалить") }
        }
    }
    if (state.recent.isNotEmpty()) {
        Text("Последние совпадения",color = p.text,fontWeight = FontWeight.SemiBold)
        Text("Последних совпадений: ${state.recent.size}",color = p.muted,fontSize = 13.sp)
    }
}
