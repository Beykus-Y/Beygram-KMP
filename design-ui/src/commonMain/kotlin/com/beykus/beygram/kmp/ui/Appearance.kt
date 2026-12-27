package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Stores a short app appearance record locally. It must not be backed by an account or service. */
interface AppearanceStore {
    fun read(): String?
    fun write(record: String)
}

/** Lets the desktop side drawer toggle between dark and light theme without opening Appearance. */
val LocalAppearanceNightToggle = staticCompositionLocalOf<(() -> Unit)?> { null }

@Immutable
data class WorkspaceAppearance(
    val mode: BeyGramThemeMode = BeyGramThemeMode.Dark,
    val style: BeyGramStyle = BeyGramStyle.LiquidGlass,
) {
    internal fun encode(): String = "1:${mode.name}:${style.name}"

    companion object {
        internal fun decode(record: String?): WorkspaceAppearance {
            val parts = record?.takeIf { it.length <= 64 }?.split(':')
            if (parts?.size != 3 || parts[0] != "1") return WorkspaceAppearance()
            return WorkspaceAppearance(
                BeyGramThemeMode.entries.firstOrNull { it.name == parts[1] } ?: BeyGramThemeMode.Dark,
                BeyGramStyle.entries.firstOrNull { it.name == parts[2] } ?: BeyGramStyle.LiquidGlass,
            )
        }
    }
}

/** Hosts appearance without replacing or resetting chat, auth, or player state when a choice changes. */
@Composable
fun AppearanceHost(
    store: AppearanceStore? = null,
    onLightChrome: ((Boolean, Int) -> Unit)? = null,
    content: @Composable (openAppearance: () -> Unit) -> Unit,
) {
    var appearance by remember(store) {
        mutableStateOf(WorkspaceAppearance.decode(runCatching { store?.read() }.getOrNull()))
    }
    var open by remember { mutableStateOf(false) }
    var notSaved by remember { mutableStateOf(false) }
    fun applyAppearance(next: WorkspaceAppearance) {
        if (appearance != next || notSaved) {
            appearance = next
            notSaved = store?.let { disk -> runCatching { disk.write(next.encode()) }.isFailure } ?: false
        }
    }
    BeyGramTheme(appearance.mode, appearance.style) {
        val background = workspacePalette.current.background
        val dark = background.luminance() < 0.5f
        LaunchedEffect(background, onLightChrome) {
            // First argument is "light chrome" (true for light themes), matching Android/DWM APIs.
            onLightChrome?.invoke(!dark, background.toArgb())
        }
        CompositionLocalProvider(
            LocalAppearanceNightToggle provides {
                applyAppearance(appearance.copy(mode = if (dark) BeyGramThemeMode.Light else BeyGramThemeMode.Dark))
            },
        ) {
            content { open = true }
            if (open) AppearanceSettings(
                value = appearance,
                change = ::applyAppearance,
                dismiss = { open = false },
                notSaved = notSaved,
            )
        }
    }
}

@Composable
private fun AppearanceSettings(
    value: WorkspaceAppearance,
    change: (WorkspaceAppearance) -> Unit,
    dismiss: () -> Unit,
    notSaved: Boolean,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val shape = RoundedCornerShape(
        when {
            geometry.classic -> 8.dp
            geometry.tonal -> 28.dp
            else -> 24.dp
        },
    )
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val compact = maxWidth < 360.dp || maxHeight < 600.dp
            // Unlike the backdrop chrome, a blocking preferences sheet must
            // never expose the text or controls underneath it (including auth).
            Column(
                Modifier
                    .padding(if (compact) 12.dp else 24.dp)
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .heightIn(max = 720.dp)
                    .workspaceSurface(shape, p.panel.copy(alpha = 1f), outline = geometry.classic, elevated = geometry.glass)
                    .testTag("appearanceDialogSurface"),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = if (compact) 14.dp else 20.dp,
                    vertical = if (compact) 10.dp else 16.dp)) {
                    Text("Оформление", color = p.text, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(4.dp))
                    Text("Применяется только на этом устройстве.", color = p.muted, style = MaterialTheme.typography.bodyMedium)
                }
                if (geometry.dividers) HorizontalDivider(color = p.line)
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 4.dp else 10.dp),
                ) {
                    Text("Цветовая тема", Modifier.padding(horizontal = 8.dp, vertical = if (compact) 4.dp else 6.dp), color = p.text, style = MaterialTheme.typography.titleSmall)
                    Column(Modifier.selectableGroup()) {
                        Choice("Как в системе", value.mode == BeyGramThemeMode.System, "appearanceChoiceSystem") { change(value.copy(mode = BeyGramThemeMode.System)) }
                        Choice("Светлая", value.mode == BeyGramThemeMode.Light, "appearanceChoiceLight") { change(value.copy(mode = BeyGramThemeMode.Light)) }
                        Choice("Тёмная", value.mode == BeyGramThemeMode.Dark, "appearanceChoiceDark") { change(value.copy(mode = BeyGramThemeMode.Dark)) }
                        Choice("AMOLED", value.mode == BeyGramThemeMode.Amoled, "appearanceChoiceAmoled") { change(value.copy(mode = BeyGramThemeMode.Amoled)) }
                    }
                    Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                    if (!geometry.dividers) HorizontalDivider(color = p.line.copy(alpha = 0.55f), modifier = Modifier.padding(horizontal = 8.dp))
                    Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                    Text("Стиль", Modifier.padding(horizontal = 8.dp, vertical = if (compact) 4.dp else 6.dp), color = p.text, style = MaterialTheme.typography.titleSmall)
                    Column(Modifier.selectableGroup()) {
                        Choice("Classic", value.style == BeyGramStyle.MaterialClassic, "appearanceStyleClassic") { change(value.copy(style = BeyGramStyle.MaterialClassic)) }
                        Choice("Material 3", value.style == BeyGramStyle.Material, "appearanceStyleMaterial") { change(value.copy(style = BeyGramStyle.Material)) }
                        Choice("Liquid Glass", value.style == BeyGramStyle.LiquidGlass, "appearanceStyleLiquidGlass") { change(value.copy(style = BeyGramStyle.LiquidGlass)) }
                    }
                    if (notSaved) {
                        Text(
                            "Не удалось сохранить. Изменение действует до закрытия приложения.",
                            Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (geometry.dividers) HorizontalDivider(color = p.line)
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = if (compact) 4.dp else 8.dp), contentAlignment = Alignment.CenterEnd) {
                    TextButton(onClick = dismiss, modifier = Modifier.testTag("appearanceDone")) { Text("Готово", color = p.accent) }
                }
            }
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, tag: String, change: () -> Unit) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val shape = RoundedCornerShape(if (geometry.classic) 4.dp else geometry.rowRadius.coerceAtMost(16.dp))
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp)
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) p.selection else androidx.compose.ui.graphics.Color.Transparent, shape)
            .then(if (geometry.glass && selected) Modifier.border(1.dp, p.accent.copy(alpha = 0.45f), shape) else Modifier)
            .selectable(selected = selected, onClick = change, role = Role.RadioButton)
            .testTag(tag)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = p.accent, unselectedColor = p.muted),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            color = if (selected) p.accentInk else p.text,
            modifier = Modifier.padding(vertical = 8.dp),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}
