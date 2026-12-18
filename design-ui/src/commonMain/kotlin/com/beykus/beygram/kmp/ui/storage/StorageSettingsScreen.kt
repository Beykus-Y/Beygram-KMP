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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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

    Column(modifier.fillMaxSize().background(p.background)) {
        Row(
            Modifier.fillMaxWidth().workspaceBar().padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = actions.onBack) { Text(labels.backLabel, color = p.accentInk) }
            Text(labels.screenTitle, color = p.text, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            TextButton(onClick = actions.onRefresh, enabled = !state.loading) {
                Text(labels.refreshLabel, color = p.accentInk)
            }
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent)
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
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
                        SizeRow(labels.mediaTitle, usage.formattedMedia)
                        SizeRow(labels.countTitle, usage.fileCount.toString())
                        SizeRow(labels.databaseTitle, usage.formattedDatabase)
                        SizeRow(labels.languageTitle, usage.formattedLanguagePacks)
                        SizeRow(labels.logTitle, usage.formattedLogs)
                    }
                }
            }
            Text(labels.footnote, color = p.muted)
        }
    }
}

@Composable
private fun SizeRow(label: String, size: String) {
    val p = workspacePalette.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = p.text)
        Text(size, color = p.muted)
    }
}
