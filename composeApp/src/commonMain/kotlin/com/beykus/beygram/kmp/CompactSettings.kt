package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ghost.GhostPreset
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry

/** Settings-only roles from Android 0.0.9.0 ui/theme/Color.kt.
 * Do not change global appearance or other workspaces; explicit AMOLED stays black. */
internal data class CompactSettingsColors(
    val canvas: Color,
    val panel: Color,
    val raised: Color,
    val divider: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
)

@Composable
internal fun compactSettingsColors(): CompactSettingsColors {
    val p = workspaceColors()
    if (p.feed == Color.Black) return CompactSettingsColors(
        p.feed, p.panel.copy(alpha = 1f), p.card.copy(alpha = 1f), p.line,
        p.text, p.muted, p.accent, p.selection.copy(alpha = 1f), p.onAccent,
    )
    return if (p.feed.luminance() < 0.5f) CompactSettingsColors(
        Color(0xFF161417), Color(0xFF1F1C21), Color(0xFF2A262C), Color(0xFF2E2A30),
        Color(0xFFF3EFEA), Color(0xFFA39C95), Color(0xFFA894FF), Color(0xFF2D2750), Color(0xFF16131F),
    ) else CompactSettingsColors(
        Color(0xFFFAF8F5), Color.White, Color(0xFFF3EFEA), Color(0xFFECE7E0),
        Color(0xFF1E1B18), Color(0xFF67625B), Color(0xFF6A4FDC), Color(0xFFEEE9FE), Color.White,
    )
}

private data class CompactDestination(
    val tag: String,
    val icon: DesktopGlyph,
    val title: String,
    val detail: String,
    val open: () -> Unit,
)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun CompactSettingsRoot(
    hasGhost: Boolean,
    hasTriggerWords: Boolean,
    hasStorageAndSessions: Boolean,
    hasProxy: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenGhost: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenStorage: () -> Unit,
    onOpenSessions: () -> Unit,
    onOpenProxy: () -> Unit,
    onOpenAppearance: () -> Unit,
    onCheckUpdates: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val groups = buildList<Pair<String, List<CompactDestination>>> {
        val frequent = buildList<CompactDestination> {
            add(CompactDestination("settingsNotifications", DesktopGlyph.Bell, "Уведомления",
                if (hasTriggerWords) "Превью, фоновые оповещения, триггер-слова" else "Превью, фоновые оповещения", onOpenNotifications))
            if (hasGhost) add(CompactDestination("settingsGhost", DesktopGlyph.BellOff, "Режим призрака",
                "Чтение, присутствие и память чатов", onOpenGhost))
            add(CompactDestination("settingsAppearance", DesktopGlyph.Appearance, "Оформление",
                "Тема и стиль", onOpenAppearance))
            if (hasStorageAndSessions) add(CompactDestination("settingsStorage", DesktopGlyph.File, "Хранилище и кэш",
                "Использование памяти", onOpenStorage))
        }
        add("Часто используемые" to frequent)
        val network = buildList<CompactDestination> {
            if (hasStorageAndSessions) add(CompactDestination("settingsSessions", DesktopGlyph.Users, "Активные сеансы",
                "Подключённые устройства", onOpenSessions))
            if (hasProxy) add(CompactDestination("settingsProxy", DesktopGlyph.Link, "Прокси",
                "Подключение", onOpenProxy))
        }
        if (network.isNotEmpty()) add("Данные и безопасность" to network)
        if (onCheckUpdates != null) add("Приложение" to listOf(
            CompactDestination("settingsUpdates", DesktopGlyph.Repeat, "Проверить обновления", "", onCheckUpdates),
        ))
    }
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    // Search only the destinations actually visible to this gateway; never
    // suggest settings/actions we haven't implemented.
    val visible = groups.map { (title, items) ->
        title to items.filter { item -> words.all { word -> (item.title + " " + item.detail).contains(word, ignoreCase = true) } }
    }.filter { (_, items) -> items.isNotEmpty() }

    CompactSettingsPage("Настройки", "settingsCompactRoot", onDismiss, root = true) { colors ->
        CompactSettingsSearch(query, onQueryChange, colors)
        if (visible.isEmpty()) {
            Text("Ничего не найдено", modifier = Modifier.padding(horizontal = 22.dp, vertical = 24.dp),
                color = colors.muted, fontSize = 14.sp)
        }
        visible.forEach { (title, items) ->
            CompactSettingsGroup(title, colors) {
                items.forEachIndexed { index, item ->
                    if (index > 0) CompactSettingsDivider(colors)
                    CompactSettingsLink(item.copy(open = {
                        focus.clearFocus(force = true)
                        keyboard?.hide()
                        item.open()
                    }), colors)
                }
            }
        }
    }
}

@Composable
internal fun CompactNotificationSettings(
    preferences: NotificationPreferences,
    onChange: (NotificationPreferences) -> Unit,
    onBack: () -> Unit,
    // Existing optional native settings (e.g. Trigger Words) may be hosted
    // here by SettingsHost only when their gateway implementation exists.
    extraContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    CompactSettingsPage("Уведомления", "settingsCompactNotifications", onBack) { colors ->
        CompactSettingsGroup("Основное", colors) {
            CompactSettingsToggle("settingsNotificationsEnabled", DesktopGlyph.Bell, "Включить уведомления",
                preferences.enabled, colors) { onChange(preferences.copy(enabled = it)) }
            CompactSettingsDivider(colors)
            CompactSettingsToggle("settingsNotificationsPreviews", DesktopGlyph.Chat, "Превью сообщений",
                preferences.previews, colors) { onChange(preferences.copy(previews = it)) }
            CompactSettingsDivider(colors)
            CompactSettingsToggle("settingsNotificationsBackground", DesktopGlyph.Bell, "Фоновые оповещения",
                preferences.background, colors) { onChange(preferences.copy(background = it)) }
        }
        if (extraContent != null) {
            // Host the already owner-scoped #59 editor without changing its
            // rules, gating or storage. Keep it inside the same scroll page.
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(if (workspaceGeometry().classic) 4.dp else 20.dp))
                .background(colors.panel).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                content = extraContent)
        }
    }
}

@Composable
internal fun CompactGhostSettings(ghost: GhostModeController, onBack: () -> Unit,
    onOpenExceptions: (() -> Unit)? = null, exceptionOwner: Long? = null) {
    val config by ghost.state.collectAsState()
    val activePreset = config.preset
    CompactSettingsPage("Режим призрака", "settingsCompactGhost", onBack) { colors ->
        Text(
            "Подавлять исходящие сигналы прочтения, набора и присутствия; сохранять удалённые и изменённые сообщения в памяти.",
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp), color = colors.muted,
            fontSize = 14.sp, lineHeight = 19.sp,
        )
        CompactSettingsGroup("Пресет", colors) {
            listOf(
                GhostPreset.Normal to "Обычный",
                GhostPreset.HiddenReading to "Скрытое чтение",
                GhostPreset.Maximum to "Максимум",
            ).forEachIndexed { index, (preset, label) ->
                if (index > 0) CompactSettingsDivider(colors, inset = 16.dp)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected = activePreset == preset, role = Role.RadioButton, onClick = { ghost.setPreset(preset) })
                        .testTag("settingsGhostPreset-${preset.name}").padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = activePreset == preset, onClick = null,
                        colors = RadioButtonDefaults.colors(selectedColor = colors.accent, unselectedColor = colors.muted),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(label, color = colors.text, fontSize = 16.sp, lineHeight = 21.sp)
                }
            }
            if (config == GhostModeConfig.Normal) CompactSettingsNote("Пресет: Обычный (стандартное поведение TDLib)", colors)
            else if (activePreset == GhostPreset.Custom) CompactSettingsNote("Пресет: Пользовательский", colors)
        }
        CompactSettingsGroup("Скрытие активности", colors) {
            CompactSettingsToggle("settingsGhostRead", DesktopGlyph.CheckDouble, "Скрывать прочтение", config.hideReadReceipts, colors) { ghost.setHideReadReceipts(it) }
            CompactSettingsDivider(colors)
            CompactSettingsToggle("settingsGhostTyping", DesktopGlyph.Chat, "Скрывать набор текста", config.hideTyping, colors) { ghost.setHideTyping(it) }
            CompactSettingsDivider(colors)
            CompactSettingsToggle("settingsGhostOnline", DesktopGlyph.Users, "Скрывать статус «в сети»", config.hideOnline, colors) { ghost.setHideOnline(it) }
            CompactSettingsDivider(colors)
            CompactSettingsToggle("settingsGhostContent", DesktopGlyph.Image, "Скрывать открытие контента", config.hideOpenContent, colors) { ghost.setHideOpenContent(it) }
        }
        if (onOpenExceptions != null) CompactSettingsGroup("Исключения", colors) {
            CompactSettingsLink(CompactDestination(
                "settingsGhostExceptions", DesktopGlyph.Chat, "Исключения для чатов",
                "Исключений: ${exceptionOwner?.let { config.chatExceptionsFor(it).size } ?: 0}",
                open = onOpenExceptions,
            ), colors)
        }
        CompactSettingsGroup("Память чатов", colors) {
            CompactSettingsToggle("settingsGhostDeleted", DesktopGlyph.File, "Сохранять удалённые сообщения", config.preserveDeletedMessages, colors) { ghost.setPreserveDeletedMessages(it) }
            CompactSettingsDivider(colors)
            CompactSettingsToggle("settingsGhostEdited", DesktopGlyph.File, "Сохранять изменённые сообщения", config.preserveEditedMessages, colors) { ghost.setPreserveEditedMessages(it) }
        }
    }
}

@Composable
private fun CompactSettingsPage(
    title: String,
    tag: String,
    onBack: () -> Unit,
    root: Boolean = false,
    content: @Composable ColumnScope.(CompactSettingsColors) -> Unit,
) {
    val colors = compactSettingsColors()
    val g = workspaceGeometry()
    Column(Modifier.fillMaxSize().background(colors.canvas).testTag(tag)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).background(if (g.classic || g.glass) colors.panel else colors.canvas)
                .padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp).testTag("settingsCompactBack")
                .semantics { contentDescription = "Назад" }) {
                DesktopGlyphIcon(DesktopGlyph.Back, colors.text, Modifier.size(22.dp))
            }
            Text(title, modifier = Modifier.weight(1f).semantics { heading() }, color = colors.text,
                fontSize = if (root && !g.classic) 26.sp else 20.sp,
                lineHeight = if (root && !g.classic) 32.sp else 26.sp,
                fontWeight = FontWeight.SemiBold)
        }
        if (g.classic || g.glass) HorizontalDivider(color = colors.divider)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 12.dp)
                .testTag("settingsCompactScroll"),
        ) { content(colors) }
    }
}

@Composable
private fun CompactSettingsSearch(query: String, onChange: (String) -> Unit, colors: CompactSettingsColors) {
    val g = workspaceGeometry()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(if (g.classic) 6.dp else 24.dp)).background(colors.raised)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopGlyphIcon(DesktopGlyph.Search, colors.muted, Modifier.size(20.dp))
        BasicTextField(
            value = query, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(color = colors.text, fontSize = 15.sp, lineHeight = 20.sp),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 10.dp)
                .testTag("settingsCompactQuery").semantics { contentDescription = "Поиск настроек" },
            decorationBox = { field ->
                Box(Modifier.fillMaxWidth()) {
                    if (query.isEmpty()) Text("Поиск настроек", color = colors.muted, fontSize = 15.sp)
                    field()
                }
            },
        )
        if (query.isNotEmpty()) IconButton(
            onClick = { onChange("") }, modifier = Modifier.size(48.dp).semantics { contentDescription = "Очистить поиск" },
        ) { DesktopGlyphIcon(DesktopGlyph.Close, colors.muted, Modifier.size(20.dp)) }
    }
}

@Composable
private fun CompactSettingsGroup(title: String, colors: CompactSettingsColors, content: @Composable ColumnScope.() -> Unit) {
    val g = workspaceGeometry()
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        Text(if (g.classic) title.uppercase() else title, color = colors.accent, fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 8.dp)
                .semantics { heading() })
        // Original Material2 has tight 4dp groups; Liquid Glass has soft
        // rounded panels; Material3 uses its canvas/tonal group. No desktop glow.
        val shape = RoundedCornerShape(if (g.classic) 4.dp else 20.dp)
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(shape)
                .background(if (g.tonal) colors.canvas else colors.panel).padding(vertical = 4.dp),
            content = content,
        )
    }
}

@Composable
private fun CompactSettingsDivider(colors: CompactSettingsColors, inset: androidx.compose.ui.unit.Dp = 56.dp) {
    if (workspaceGeometry().classic) HorizontalDivider(Modifier.padding(start = inset), color = colors.divider)
}

@Composable
private fun CompactSettingsLink(item: CompactDestination, colors: CompactSettingsColors) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = item.title, onClick = item.open)
            .testTag(item.tag).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopGlyphIcon(item.icon, colors.accent, Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
            Text(item.title, color = colors.text, fontSize = 16.sp, lineHeight = 21.sp)
            if (item.detail.isNotBlank()) Text(item.detail, color = colors.muted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        Text("›", color = colors.muted, fontSize = 24.sp, lineHeight = 28.sp)
    }
}

@Composable
private fun CompactSettingsToggle(
    tag: String,
    icon: DesktopGlyph,
    label: String,
    checked: Boolean,
    colors: CompactSettingsColors,
    onChange: (Boolean) -> Unit,
) {
    val g = workspaceGeometry()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .testTag(tag).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopGlyphIcon(icon, colors.accent, Modifier.size(22.dp))
        Text(label, modifier = Modifier.weight(1f).padding(start = 14.dp, end = 8.dp),
            color = colors.text, fontSize = 16.sp, lineHeight = 21.sp)
        // The entire row owns one toggle semantics; the switch is visual only.
        if (g.classic) androidx.compose.material.Switch(
            checked = checked, onCheckedChange = null,
            colors = androidx.compose.material.SwitchDefaults.colors(
                checkedThumbColor = colors.accent, checkedTrackColor = colors.accent,
                uncheckedThumbColor = colors.muted, uncheckedTrackColor = colors.muted,
            ),
        ) else Switch(
            checked = checked, onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent, checkedTrackColor = colors.accent,
                uncheckedThumbColor = colors.muted, uncheckedTrackColor = colors.raised,
                uncheckedBorderColor = colors.muted,
            ),
        )
    }
}

@Composable
private fun CompactSettingsNote(label: String, colors: CompactSettingsColors) {
    Text(label, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        color = colors.muted, fontSize = 12.sp, lineHeight = 17.sp)
}
