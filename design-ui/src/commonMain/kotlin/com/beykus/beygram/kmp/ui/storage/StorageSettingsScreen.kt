package com.beykus.beygram.kmp.ui.storage

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.workspaceBar
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface
import com.beykus.beygram.kmp.ui.workspacePalette

private enum class ClearScope { Selected, All }

/**
 * Isolated Storage & Cache settings screen ready to drop into BeyGram KMP settings navigation.
 */
@Composable
fun StorageSettingsScreen(
    state: UiStorageState,
    actions: UiStorageActions,
    modifier: Modifier = Modifier,
    labels: UiStorageLabels = UiStorageLabels.Russian,
) {
    val p = workspacePalette.current
    var pendingClear by remember { mutableStateOf<ClearScope?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(p.background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .workspaceBar(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = actions.onBack) {
                    Text(labels.backLabel, color = p.accentInk)
                }
                Text(
                    text = labels.screenTitle,
                    color = p.text,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                TextButton(onClick = actions.onRefresh, enabled = !state.busy && !state.loading) {
                    Text(labels.retryLabel, color = p.accentInk)
                }
            }
            Box(Modifier.fillMaxWidth().height(3.dp)) {
                if (state.applying) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = p.accent)
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StorageUsageCard(
                usage = state.usage,
                loading = state.loading,
                stale = state.usageStale,
                selected = state.selected,
                busy = state.busy,
                labels = labels,
                onToggle = actions.onToggleCategory,
                onRetry = actions.onRefresh,
            )

            StorageClearCard(
                usage = state.usage,
                busy = state.busy || state.loading || state.usageStale,
                cleaningProgress = state.cleaningProgress,
                error = state.error,
                labels = labels,
                onClearSelected = { pendingClear = ClearScope.Selected },
                onClearAll = { pendingClear = ClearScope.All },
            )

            StorageCard {
                Text(labels.limitTitle, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(labels.limitDetail, color = p.muted, fontSize = 13.sp)
                UiStorageSizeLimit.entries.forEach { limit ->
                    StorageChoiceRow(
                        title = labels.sizeLimitLabel(limit),
                        selected = state.sizeLimit == limit,
                        enabled = state.policyControlsEnabled,
                        onSelect = {
                            if (state.sizeLimit != limit) actions.onSelectSizeLimit(limit)
                        },
                    )
                }
            }

            StorageCard {
                Text(labels.retentionTitle, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(labels.retentionDetail, color = p.muted, fontSize = 13.sp)
                UiStorageRetention.entries.forEach { retention ->
                    StorageChoiceRow(
                        title = labels.retentionLabel(retention),
                        selected = state.retention == retention,
                        enabled = state.policyControlsEnabled,
                        onSelect = {
                            if (state.retention != retention) actions.onSelectRetention(retention)
                        },
                    )
                }
            }

            Text(
                text = labels.footnote,
                color = p.muted,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
    }

    pendingClear?.let { scope ->
        val actionEnabled = !state.busy && !state.loading && !state.usageStale
        AlertDialog(
            onDismissRequest = { pendingClear = null },
            title = {
                Text(if (scope == ClearScope.All) labels.clearAllTitle else labels.clearSelectedTitle)
            },
            text = { Text(labels.clearConfirmText) },
            confirmButton = {
                Button(
                    enabled = actionEnabled,
                    onClick = {
                        pendingClear = null
                        if (scope == ClearScope.All) actions.onClearAll() else actions.onClearSelected()
                    },
                ) {
                    Text(labels.clearConfirmButton)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingClear = null }) {
                    Text(labels.cancelButton)
                }
            },
        )
    }
}

@Composable
private fun StorageUsageCard(
    usage: UiStorageUsage?,
    loading: Boolean,
    stale: Boolean,
    selected: Set<UiStorageCategory>,
    busy: Boolean,
    labels: UiStorageLabels,
    onToggle: (UiStorageCategory) -> Unit,
    onRetry: () -> Unit,
) {
    val p = workspacePalette.current
    StorageCard {
        Text(labels.usageTitle, color = p.muted, fontSize = 13.sp)
        if (usage == null) {
            if (loading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = p.accent, strokeWidth = 2.dp)
                    Text(labels.loadingLabel, color = p.muted, fontSize = 14.sp)
                }
            } else {
                OutlinedButton(onClick = onRetry, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(labels.retryLabel)
                }
            }
        } else {
            if (loading || stale) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), color = p.accent, strokeWidth = 2.dp)
                    Text(if (loading) labels.loadingLabel else labels.staleLabel, color = p.muted, fontSize = 13.sp)
                }
                if (!loading) {
                    OutlinedButton(onClick = onRetry, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(labels.retryLabel)
                    }
                }
            }

            Text(usage.formattedTotal, color = p.text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            StorageUsageBar(usage)

            UiStorageCategory.entries.forEach { category ->
                val bytes = usage.bytes(category)
                StorageCategoryRow(
                    title = labels.categoryNames[category] ?: category.name,
                    sizeText = usage.formattedByCategory[category] ?: "0 B",
                    color = category.swatchColor(),
                    hasFiles = bytes > 0L,
                    checked = category in selected,
                    enabled = !busy && !loading && !stale,
                    onToggle = { onToggle(category) },
                )
            }

            StorageInfoRow(p.accent, labels.uploadsTitle, labels.uploadsDetail, usage.formattedUploads)
            StorageInfoRow(p.muted, labels.databaseTitle, labels.databaseDetail, usage.formattedDatabase)
        }
    }
}

@Composable
private fun StorageUsageBar(usage: UiStorageUsage) {
    val p = workspacePalette.current
    val segments = UiStorageCategory.entries.map { it.swatchColor() to usage.bytes(it) } +
        (p.accent to usage.uploadBytes) +
        (p.muted to usage.databaseBytes)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(p.soft),
    ) {
        segments.filter { it.second > 0L }.forEach { (color, bytes) ->
            Box(Modifier.weight(bytes.toFloat()).fillMaxHeight().background(color))
        }
    }
}

@Composable
private fun StorageCategoryRow(
    title: String,
    sizeText: String,
    color: Color,
    hasFiles: Boolean,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    val p = workspacePalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled && hasFiles, role = Role.Checkbox) { onToggle() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Text(
            text = title,
            color = if (hasFiles) p.text else p.muted,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f).padding(start = 12.dp),
        )
        Text(sizeText, color = p.muted, fontSize = 14.sp)
        if (hasFiles) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

@Composable
private fun StorageInfoRow(color: Color, title: String, detail: String, sizeText: String) {
    val p = workspacePalette.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, color = p.text, fontSize = 15.sp)
            Text(detail, color = p.muted, fontSize = 12.sp)
        }
        Text(sizeText, color = p.muted, fontSize = 14.sp)
    }
}

@Composable
private fun StorageClearCard(
    usage: UiStorageUsage?,
    busy: Boolean,
    cleaningProgress: Float?,
    error: String?,
    labels: UiStorageLabels,
    onClearSelected: () -> Unit,
    onClearAll: () -> Unit,
) {
    val p = workspacePalette.current
    val selectedText = usage?.formattedSelected ?: "0 B"
    // Compare real byte counts, never the localized "0 B"/"0 Б" string.
    val selectedHasData = (usage?.bytesByCategory?.values?.sum() ?: 0L) > 0L
    val filesBytes = usage?.filesBytes ?: 0L

    StorageCard {
        Text(
            text = "${labels.selectedSizePrefix} $selectedText",
            color = p.text,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onClearSelected,
                enabled = !busy && selectedHasData,
                modifier = Modifier.weight(1f),
            ) {
                Text(labels.clearSelectedLabel)
            }
            OutlinedButton(
                onClick = onClearAll,
                enabled = !busy && filesBytes > 0L,
                modifier = Modifier.weight(1f),
            ) {
                Text(labels.clearAllLabel)
            }
        }
        cleaningProgress?.let { progress ->
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = p.accent)
            Text("${labels.freeingPrefix} ${(progress * 100).toInt()}%", color = p.muted, fontSize = 13.sp)
        }
        usage?.formattedFreed?.let { freed ->
            Text("${labels.freedPrefix} $freed", color = p.accentInk, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        error?.takeIf { it.isNotBlank() }?.let { msg ->
            Text(msg, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
        }
    }
}

@Composable
private fun StorageChoiceRow(title: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val p = workspacePalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(title, color = p.text, fontSize = 15.sp, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun StorageCard(content: @Composable () -> Unit) {
    val p = workspacePalette.current
    Box(
        modifier = Modifier.fillMaxWidth().workspaceSurface(
            RoundedCornerShape(workspaceGeometry().cardRadius), p.surface,
            outline = workspaceGeometry().classic, elevated = false,
        ).testTag("storageWorkspaceCard"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            content()
        }
    }
}

private fun UiStorageCategory.swatchColor(): Color = when (this) {
    UiStorageCategory.Photos -> Color(0xFF42A5F5)
    UiStorageCategory.Videos -> Color(0xFFEF5350)
    UiStorageCategory.Files -> Color(0xFFFFA726)
    UiStorageCategory.VoiceAndVideoNotes -> Color(0xFF26A69A)
    UiStorageCategory.Music -> Color(0xFFAB47BC)
    UiStorageCategory.Stickers -> Color(0xFFEC407A)
    UiStorageCategory.Other -> Color(0xFF78909C)
}
