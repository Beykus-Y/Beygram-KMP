package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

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
                BeyGramThemeMode.entries.firstOrNull { it.name == parts[1] } ?: BeyGramThemeMode.System,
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
            onLightChrome?.invoke(dark, background.toArgb())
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
    Dialog(onDismissRequest = dismiss) {
        val shape = MaterialTheme.shapes.large
        Surface(Modifier.widthIn(max = 460.dp).fillMaxWidth(), shape = shape, color = p.surface) {
            Column {
                Column(Modifier.fillMaxWidth().workspaceChrome(WorkspaceChrome.Panel).padding(16.dp)) {
                    Text("Appearance", color = p.text, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(4.dp))
                    Text("Applies to this device only.", color = p.text, style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider(color = p.line)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(12.dp)) {
                    Text("Color mode", Modifier.padding(4.dp), color = p.text, style = MaterialTheme.typography.titleMedium)
                    Column(Modifier.selectableGroup()) {
                        Choice("Follow system", value.mode == BeyGramThemeMode.System) { change(value.copy(mode = BeyGramThemeMode.System)) }
                        Choice("Light", value.mode == BeyGramThemeMode.Light) { change(value.copy(mode = BeyGramThemeMode.Light)) }
                        Choice("Dark", value.mode == BeyGramThemeMode.Dark) { change(value.copy(mode = BeyGramThemeMode.Dark)) }
                        Choice("AMOLED black", value.mode == BeyGramThemeMode.Amoled) { change(value.copy(mode = BeyGramThemeMode.Amoled)) }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Style", Modifier.padding(4.dp), color = p.text, style = MaterialTheme.typography.titleMedium)
                    Column(Modifier.selectableGroup()) {
                        Choice("Classic (M2-inspired)", value.style == BeyGramStyle.MaterialClassic) { change(value.copy(style = BeyGramStyle.MaterialClassic)) }
                        Choice("Material 3", value.style == BeyGramStyle.Material) { change(value.copy(style = BeyGramStyle.Material)) }
                        Choice("Liquid Glass", value.style == BeyGramStyle.LiquidGlass) { change(value.copy(style = BeyGramStyle.LiquidGlass)) }
                    }
                    if (notSaved) Text("Couldn’t save. This change only lasts until the app closes.",
                        Modifier.padding(4.dp), color = MaterialTheme.colorScheme.error)
                }
                HorizontalDivider(color = p.line)
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp), contentAlignment = Alignment.CenterEnd) {
                    TextButton(onClick = dismiss) { Text("Done", color = p.accentInk) }
                }
            }
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, change: () -> Unit) {
    val p = workspacePalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium)
        .selectable(selected = selected, onClick = change, role = Role.RadioButton).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = p.accentInk, unselectedColor = p.text))
        Spacer(Modifier.width(10.dp))
        Text(label, color = p.text, modifier = Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyLarge)
    }
}
