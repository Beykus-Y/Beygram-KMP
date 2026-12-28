package com.beykus.beygram.kmp.bots

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.beykus.beygram.kmp.TdGateway
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.workspaceColors
import kotlinx.coroutines.flow.first

@Composable
internal fun BotCommandMenuHost(
    gateway: TdGateway, chatId: Long, chatTitle: String, ownerProbe: Long,
    compact: Boolean, enabled: Boolean, routeCurrent: () -> Boolean,
    onInsert: (String) -> Unit,
) {
    val active = remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { active.value = false } }
    val latestRoute by rememberUpdatedState(routeCurrent)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestInsert by rememberUpdatedState(onInsert)
    var visible by remember(gateway, chatId, ownerProbe) { mutableStateOf<BotCommandMenuSession?>(null) }
    fun mountedRoute() = active.value && latestRoute()
    LaunchedEffect(gateway, chatId, ownerProbe) {
        // Each cycle follows initial mount or an exact changed native command
        // receipt; no timer, retry loop on arbitrary updates or background poll.
        // Old menu actions become invalid before the fresh result is read.
        var retained: BotCommandMenuSession? = null
        try {
            while (mountedRoute()) {
                snapshotFlow { latestEnabled && mountedRoute() }.first { it }
                val session = gateway.openBotCommandMenu(chatId, ownerProbe, refreshing = retained,
                    routeCurrent = ::mountedRoute) ?: break
                retained?.close()
                retained = session
                if (!mountedRoute()) break
                // A temporary privacy gate can hide this receipt without
                // ending it; render decisions below collect its live revision.
                visible = session
                session.retired.first { it }
                if (visible === session) visible = null
                if (!session.refreshRequested.value) break
                // The native successor copies the exact changed observation.
                // Keep the retired watch alive until that admission, but
                // never render/accept its menu. Disposal closes it too.
            }
        } finally {
            retained?.close()
            visible = null
        }
    }
    val menu = visible ?: return
    if (menu.commands.isEmpty()) return
    val retired by menu.retired.collectAsState()
    // Ordinary native metadata denials may arrive as replies, not only updates.
    val privacyRevision by gateway.timelineLinkPreviewChanges.collectAsState(initial = 0L)
    val canShow = remember(menu, retired, privacyRevision, enabled, routeCurrent) {
        mountedRoute() && menu.isCurrent() && !retired
    }
    var openToken by remember(menu, compact) { mutableStateOf<Any?>(null) }
    LaunchedEffect(canShow, enabled) { if (!canShow || !enabled) openToken = null }
    if (!canShow) return
    fun currentMenu() = mountedRoute() && latestEnabled && visible === menu && menu.isCurrent()
    DesktopIconButton(
        glyph = DesktopGlyph.Code,
        contentDescription = "Команды бота",
        onClick = { if (currentMenu() && openToken == null) openToken = Any() },
        enabled = enabled,
        size = if (compact) 48.dp else 36.dp,
        glyphSize = if (compact) 22.dp else 18.dp,
        tooltip = "Команды бота",
        shape = if (compact) CircleShape else null,
        modifier = Modifier.testTag("botCommandsOpen"),
    )
    val token = openToken ?: return
    if (!enabled) return
    val p = workspaceColors()
    var query by remember(token) { mutableStateOf("") }
    fun dismiss() { if (openToken === token) openToken = null }
    fun matches(command: AdvertisedBotCommand): Boolean = command.command.contains(query.trim(), ignoreCase = true) ||
        command.description.contains(query.trim(), ignoreCase = true)
    fun choose(command: AdvertisedBotCommand): Boolean {
        if (!currentMenu() || openToken !== token || command !in menu.commands || !matches(command)) return false
        // Explicit command insertion changes the managed ordinary draft only.
        // Send/Reply is still the separate composer action.
        openToken = null
        latestInsert("/${command.command} ")
        return true
    }
    Dialog(onDismissRequest = ::dismiss) {
        Surface(modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth().testTag("botCommandDialog"),
            shape = MaterialTheme.shapes.large, color = p.panel) {
            Column(Modifier.padding(16.dp)) {
                Text("Команды бота", color = p.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(chatTitle, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query, onValueChange = { if (currentMenu() && openToken === token) query = it.take(128) },
                    singleLine = true, modifier = Modifier.fillMaxWidth().testTag("botCommandSearch"),
                    placeholder = { Text("Поиск команды") },
                )
                val items = menu.commands.filter(::matches)
                if (items.isEmpty()) Text("Команды не найдены", Modifier.padding(vertical = 20.dp), color = p.muted)
                else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(top = 6.dp)) {
                    items(items, key = { it.command }) { command ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .testTag("botCommand-${command.command}")
                            .clickable(role = Role.Button, onClickLabel = "Вставить /${command.command}") { choose(command) }
                            .semantics {
                                customActions = listOf(CustomAccessibilityAction("Вставить /${command.command}") { choose(command) })
                            }.padding(vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("/${command.command}", Modifier.weight(1f, fill = false),
                                color = p.accent, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace,
                                fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (command.description.isNotBlank()) {
                                Spacer(Modifier.width(10.dp))
                                Text(command.description, Modifier.weight(1f), color = p.muted,
                                    fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        HorizontalDivider(color = p.line)
                    }
                }
                TextButton(onClick = ::dismiss, modifier = Modifier.align(Alignment.End).testTag("botCommandDismiss")) {
                    Text("Закрыть")
                }
            }
        }
    }
}
