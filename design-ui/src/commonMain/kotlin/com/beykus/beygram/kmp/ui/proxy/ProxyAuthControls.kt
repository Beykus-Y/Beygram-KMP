package com.beykus.beygram.kmp.ui.proxy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspacePalette
import com.beykus.beygram.kmp.ui.workspaceSurface

/** Compact shield button for the authorization screen. */
@Composable
fun ProxyAuthButton(
    onClick: () -> Unit,
    active: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val p = workspacePalette.current
    val g = workspaceGeometry()
    val shape = if (g.roundButtons) CircleShape else RoundedCornerShape(g.buttonRadius)
    Box(
        modifier
            .testTag("proxyAuthButton")
            .clip(shape)
            .background(if (active) p.selection else p.surface)
            .border(1.dp, if (active) p.accent.copy(alpha = 0.6f) else p.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Настройки прокси" }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (active) "🛡 Прокси · вкл" else "🛡 Прокси",
            color = if (active) p.accentInk else p.text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Proxy dialog shown on the authorization screen: configure TDLib proxy or mihomo before login. */
@Composable
fun ProxyAuthDialog(
    visible: Boolean,
    state: UiProxyState,
    actions: UiProxyActions,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val p = workspacePalette.current
    val g = workspaceGeometry()
    val shape = RoundedCornerShape(g.panelRadius)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .widthIn(max = 620.dp)
                .heightIn(max = 760.dp)
                .workspaceSurface(shape, p.surface, outline = true),
        ) {
            ProxySettingsScreen(
                state = state,
                actions = actions,
                onBack = onDismiss,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
