package com.beykus.beygram.kmp

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.WorkspaceAvatar
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface

/** Profile summary rendered in the side drawer header. */
data class DesktopDrawerProfile(
    val name: String,
    val username: String = "",
    val phone: String = "",
    val avatar: UiMediaRef? = null,
)

/** One-shot navigation requests raised from the side drawer into the chat workspace. */
class DesktopDrawerNavigation {
    var savedRequests by mutableIntStateOf(0)
        private set
    var contactsRequests by mutableIntStateOf(0)
        private set

    var callsRequests by mutableIntStateOf(0)
        private set

    var chatsRequests by mutableIntStateOf(0)
        private set

    fun requestChats() { chatsRequests++ }
    fun requestCalls() { callsRequests++ }
    fun requestSaved() { savedRequests++ }
    fun requestContacts() { contactsRequests++ }
}

/**
 * Compact Telegram Desktop style side drawer: 280dp panel over a dimmed scrim with the current
 * profile, Saved messages, Contacts, Music, Appearance, Settings and a quick night-theme switch.
 */
@Composable
fun DesktopSideDrawer(
    open: Boolean,
    profile: DesktopDrawerProfile,
    darkTheme: Boolean,
    onNightThemeChange: () -> Unit,
    onSaved: () -> Unit,
    onContacts: () -> Unit,
    onMusic: () -> Unit,
    onAppearance: (() -> Unit)?,
    onSettings: (() -> Unit)?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onCalls: (() -> Unit)? = null,
) {
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    val progress by animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "desktopDrawerProgress",
    )
    if (progress <= 0.001f) return
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = progress }
                .background(Color.Black.copy(alpha = 0.46f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(280.dp)
                .fillMaxHeight()
                .graphicsLayer {
                    translationX = -size.width * (1f - progress)
                    alpha = progress
                }
                .workspaceSurface(
                    RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp),
                    if (geometry.glass) p.panel.copy(alpha = 0.92f) else p.panel,
                    outline = true,
                )
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent()
                    }
                }
                .testTag("sideDrawer"),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val ownProfile = LocalOpenOwnProfile.current
                Row(
                    Modifier.weight(1f).then(if (ownProfile == null) Modifier else Modifier
                        .clickable(role=Role.Button,onClickLabel="Мой профиль") {
                            onDismiss()
                            ownProfile()
                        }.testTag("drawerOwnProfile")),
                    verticalAlignment=Alignment.CenterVertically,
                ) {
                WorkspaceAvatar(profile.name.ifBlank { "BeyGram" }, profile.avatar, 48.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).testTag("drawerProfile")) {
                    Text(
                        text = profile.name.ifBlank { "BeyGram" },
                        color = p.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val secondary = when {
                        profile.username.isNotBlank() -> "@${profile.username.removePrefix("@")}"
                        profile.phone.isNotBlank() -> profile.phone
                        else -> "Личный аккаунт"
                    }
                    Text(
                        text = secondary,
                        color = p.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                }
                DesktopIconButton(
                    glyph = DesktopGlyph.Close,
                    contentDescription = "Закрыть меню",
                    onClick = onDismiss,
                    size = 32.dp,
                    glyphSize = 15.dp,
                    tooltip = "Закрыть",
                )
            }
            if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
            Column(
                Modifier.fillMaxWidth().weight(1f).padding(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                DrawerMenuItem(DesktopGlyph.Saved, "Избранное", onSaved, Modifier.testTag("drawerItemSaved"))
                if (onCalls != null) DrawerMenuItem(DesktopGlyph.Phone, "Звонки", onCalls, Modifier.testTag("drawerItemCalls"))
                DrawerMenuItem(DesktopGlyph.Users, "Контакты", onContacts, Modifier.testTag("drawerItemContacts"))
                DrawerMenuItem(DesktopGlyph.Music, "Музыка", onMusic, Modifier.testTag("drawerItemMusic"))
                if (onAppearance != null) {
                    DrawerMenuItem(DesktopGlyph.Appearance, "Оформление", onAppearance, Modifier.testTag("drawerItemAppearance"))
                }
                if (onSettings != null) {
                    DrawerMenuItem(DesktopGlyph.Settings, "Настройки", onSettings, Modifier.testTag("drawerItemSettings"))
                }
            }
            if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Ночная тема", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (darkTheme) "Тёмное оформление" else "Светлое оформление",
                        color = p.muted,
                        fontSize = 11.sp,
                    )
                }
                Switch(
                    checked = darkTheme,
                    onCheckedChange = { onNightThemeChange() },
                    modifier = Modifier
                        .testTag("drawerNightTheme")
                        .semantics { contentDescription = "Ночная тема" },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = p.onAccent,
                        checkedTrackColor = p.accent,
                        checkedBorderColor = p.accent,
                        uncheckedThumbColor = p.muted,
                        uncheckedTrackColor = p.card,
                        uncheckedBorderColor = p.line,
                    ),
                )
            }
        }
    }
}

@Composable
private fun DrawerMenuItem(
    glyph: DesktopGlyph,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = workspaceColors()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .padding(horizontal = 2.dp)
            .clip(shape)
            .background(if (hovered) p.hover else Color.Transparent)
            .hoverable(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DesktopGlyphIcon(glyph, p.text, Modifier.size(18.dp), strokeScale = 1f)
        Text(label, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
