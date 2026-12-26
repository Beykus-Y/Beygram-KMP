package com.beykus.beygram.kmp

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface

/** Same surfaces as the rest of the workspace while keeping provider artwork and M2 text styles. */
@Composable
internal fun ProviderWorkspaceCard(
    modifier: Modifier = Modifier,
    color: Color = workspaceColors().surface,
    content: @Composable () -> Unit,
) {
    val geometry = workspaceGeometry()
    val shape = RoundedCornerShape(geometry.cardRadius)
    Surface(
        modifier = modifier.workspaceSurface(shape, color, outline = geometry.classic, elevated = false)
            .testTag("providerWorkspaceCard"),
        shape = shape,
        color = Color.Transparent,
        contentColor = MaterialTheme.colors.onSurface,
        elevation = 0.dp,
        content = content,
    )
}
