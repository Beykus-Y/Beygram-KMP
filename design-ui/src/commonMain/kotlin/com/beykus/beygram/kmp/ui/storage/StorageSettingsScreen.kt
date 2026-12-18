package com.beykus.beygram.kmp.ui.storage

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.workspaceBar
import com.beykus.beygram.kmp.ui.workspacePalette

@Composable
fun StorageSettingsScreen(
    state: UiStorageState,
    actions: UiStorageActions,
    modifier: Modifier = Modifier,
    labels: UiStorageLabels = UiStorageLabels.English,
) {
    val p = workspacePalette.current
    val canClear = !state.loading && !state.busy && state.error == null && state.usage?.canClearStickers == true
    var pending by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize().background(p.background)) {
        Row(
            Modifier.fillMaxWidth().workspaceBar().padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = actions.onBack) { Text(labels.backLabel, color = p.accentInk) }
            Text(labels.screenTitle, color = p.text, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            TextButton(onClick = actions.onRefresh, enabled = !state.loading && !state.busy) {
                Text(labels.refreshLabel, color = p.accentInk)
            }
        }
        if (state.loading || state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent)
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (state.busy) Text(state.status ?: labels.clearing, color = p.text)
            else state.status?.let { Text(it, color = p.muted) }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.loading && state.usage == null) Text(labels.loadingLabel, color = p.muted)
            state.usage?.let { usage ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = p.surface,
                    border = BorderStroke(1.dp, p.line),
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(labels.usageTitle, color = p.muted)
                        Text(usage.formattedTotal, color = p.text, style = MaterialTheme.typography.headlineSmall)
                        HorizontalDivider(color = p.line)
                        UiStorageCategory.entries.forEach { category ->
                            SizeRow(labels.categoryNames[category] ?: category.name, usage.formattedByCategory[category].orEmpty())
                        }
                        HorizontalDivider(color = p.line)
                        SizeRow(labels.databaseTitle, usage.formattedDatabase)
                    }
                }
                Button(
                    onClick = { pending = true },
                    enabled = canClear,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(labels.clearLabel) }
            }
            Text(labels.footnote, color = p.muted)
        }
    }

    if (pending) AlertDialog(
        onDismissRequest = { pending = false },
        title = { Text(labels.clearTitle) },
        text = { Text(labels.clearBody) },
        confirmButton = {
            Button(
                enabled = canClear,
                onClick = {
                    pending = false
                    actions.onConfirmClearStickers()
                },
            ) { Text(labels.clearConfirm) }
        },
        dismissButton = { TextButton(onClick = { pending = false }) { Text(labels.cancel) } },
    )
}

@Composable
private fun SizeRow(label: String, size: String) {
    val p = workspacePalette.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = p.text)
        Text(size, color = p.muted)
    }
}
