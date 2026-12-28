package com.beykus.beygram.kmp.ui.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.ContentScale
import com.beykus.beygram.kmp.ui.CLIPBOARD_BUSY_MESSAGE
import com.beykus.beygram.kmp.ui.rememberSafeClipboardCopy
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.LocalChatMediaLoader
import com.beykus.beygram.kmp.ui.UiChatMedia
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.UiMediaState
import com.beykus.beygram.kmp.ui.WorkspaceAvatar
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspacePalette
import com.beykus.beygram.kmp.ui.workspaceSurface
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class UiProfileKind { Person, Bot, Group, Channel, Secret }

enum class UiSharedMediaTab(val label: String) {
    Media("Медиа"),
    Files("Файлы"),
    Music("Музыка"),
    Links("Ссылки"),
}

data class UiProfileMember(
    val id: Long,
    val name: String,
    val username: String = "",
    val role: String = "",
    val online: Boolean = false,
    val isBot: Boolean = false,
    val avatar: UiMediaRef? = null,
)

data class UiSharedMediaItem(
    val messageId: Long,
    val title: String,
    val subtitle: String = "",
    val text: String = "",
    val media: UiChatMedia? = null,
    val url: String? = null,
    val isAudio: Boolean = false,
    val dateSeconds: Int = 0,
    val previewVersion: Long = 0L,
)

data class UiSharedMediaTabState(
    val items: List<UiSharedMediaItem> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
)

data class UiProfile(
    val chatId: Long,
    val title: String,
    val kind: UiProfileKind = UiProfileKind.Person,
    val subtitle: String = "",
    val avatar: UiMediaRef? = null,
    val username: String = "",
    val bio: String = "",
    val memberCount: Int? = null,
    val administratorCount: Int? = null,
    val verified: Boolean = false,
    val canListMembers: Boolean = false,
    val members: List<UiProfileMember> = emptyList(),
    val counts: Map<UiSharedMediaTab, Int> = emptyMap(),
    val phone: String = "",
)

private fun mediaLabel(tab: UiSharedMediaTab): String = when (tab) {
    UiSharedMediaTab.Media -> "Фото и видео"
    UiSharedMediaTab.Files -> "Файлы"
    UiSharedMediaTab.Music -> "Музыка"
    UiSharedMediaTab.Links -> "Ссылки"
}

private fun mediaGlyph(tab: UiSharedMediaTab): DesktopGlyph = when (tab) {
    UiSharedMediaTab.Media -> DesktopGlyph.Image
    UiSharedMediaTab.Files -> DesktopGlyph.File
    UiSharedMediaTab.Music -> DesktopGlyph.Music
    UiSharedMediaTab.Links -> DesktopGlyph.Link
}

private val flatMediaTiles = listOf(
    Color(0xFF4A3E9E), Color(0xFF25655B), Color(0xFF8A4130),
    Color(0xFF2E548F), Color(0xFF793C69), Color(0xFF6D5218),
)

/**
 * Right-hand profile inspector (340dp in the desktop window). Single flat surface, compact action
 * row, unboxed metadata rows and exactly one shared-media block that switches between the compact
 * counters list and the selected media grid/list without duplicating tabs and counters.
 */
@Composable
fun ProfileScreen(
    profile: UiProfile,
    selectedTab: UiSharedMediaTab = UiSharedMediaTab.Media,
    tabState: UiSharedMediaTabState = UiSharedMediaTabState(),
    onBack: () -> Unit = {},
    onTabSelected: (UiSharedMediaTab) -> Unit = {},
    onLoadMore: () -> Unit = {},
    onMemberClick: (UiProfileMember) -> Unit = {},
    onItemClick: ((UiSharedMediaItem) -> Unit)? = null,
    muted: Boolean = false,
    onCall: (() -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
    onToggleMute: (() -> Unit)? = null,
    onNotifications: (() -> Unit)? = null,
    statusBanner: String? = null,
    modifier: Modifier = Modifier,
    isOwnProfile: Boolean = false,
    onEditName: (() -> Unit)? = null,
    mutePending: Boolean = false,
    onEditBio: (() -> Unit)? = null,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val safeCopy = rememberSafeClipboardCopy()
    val scope = rememberCoroutineScope()
    var copiedKey by remember(profile.chatId) { mutableStateOf<String?>(null) }
    var copyError by remember(profile.chatId) { mutableStateOf<String?>(null) }
    var mediaOpen by remember(profile.chatId) { mutableStateOf(false) }
    var activeTab by remember(profile.chatId) { mutableStateOf(selectedTab) }
    var fullPhotoRef by remember(profile.chatId) { mutableStateOf<UiMediaRef?>(null) }

    fun copyValue(key: String, value: String) {
        if (safeCopy(value)) {
            copiedKey = key
            copyError = null
            scope.launch {
                delay(1500)
                if (copiedKey == key) copiedKey = null
            }
        } else {
            copiedKey = null
            copyError = CLIPBOARD_BUSY_MESSAGE
            scope.launch {
                delay(2200)
                if (copyError == CLIPBOARD_BUSY_MESSAGE) copyError = null
            }
        }
    }

    Column(
        modifier.fillMaxSize().then(
            if (geometry.panelGap > 0.dp) Modifier.workspaceSurface(RoundedCornerShape(geometry.panelRadius), p.panel, elevated = true)
            else Modifier.background(p.panel),
        ),
    ) {
        // Inspector top bar with close X.
        Row(
            Modifier.fillMaxWidth().height(44.dp).padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (isOwnProfile) "Мой профиль" else "Профиль",
                modifier = Modifier.weight(1f),
                color = p.text,
                fontSize = 13.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            DesktopIconButton(
                glyph = DesktopGlyph.Close,
                contentDescription = "Закрыть профиль",
                onClick = onBack,
                size = 32.dp,
                glyphSize = 15.dp,
                tooltip = "Закрыть",
            )
        }
        copyError?.let { msg ->
            Text(
                msg,
                color = p.muted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            )
        }
        if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Hero: 72dp avatar, 16sp name, 12sp status.
            val avatarClick = if (profile.avatar?.allowed == true) {
                Modifier.clip(CircleShape).clickable(role = Role.Button) { fullPhotoRef = profile.avatar }
            } else Modifier
            Box(avatarClick) {
                WorkspaceAvatar(profile.title, profile.avatar, 72.dp)
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    profile.title,
                    color = p.text,
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (profile.verified) {
                    Spacer(Modifier.width(5.dp))
                    Box(
                        Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(p.accent)
                            .semantics { contentDescription = "Verified" },
                        contentAlignment = Alignment.Center,
                    ) {
                        DesktopGlyphIcon(DesktopGlyph.Check, p.onAccent, Modifier.size(10.dp), strokeScale = 1.3f)
                    }
                }
            }
            val online = profile.subtitle.equals("online", ignoreCase = true)
            val subtitle = if (online) "в сети" else profile.subtitle
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    subtitle,
                    color = if (online) p.online else p.muted,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(Modifier.height(12.dp))
            // The original own-profile primary action is accent-filled, not
            // an invented chat action. No unimplemented photo/username buttons.
            if (isOwnProfile) {
                if (onEditName != null) Button(
                    onClick = onEditName,
                    colors = ButtonDefaults.buttonColors(containerColor=p.accent, contentColor=p.onAccent),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("ownProfileEditName")
                        .semantics { onClick(label="Изменить имя") { onEditName(); true } },
                ) { Text("Изменить имя",fontWeight=FontWeight.SemiBold,fontSize=15.sp) }
                if (onEditBio != null) OutlinedButton(
                    onClick = onEditBio,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor=p.accent),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("ownProfileEditBio")
                        .semantics { onClick(label="Изменить описание") { onEditBio(); true } },
                ) { Text("Изменить описание",fontWeight=FontWeight.SemiBold,fontSize=15.sp) }
            } else Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (onCall != null) {
                    ProfileActionTile(DesktopGlyph.Phone, "Звонок", onCall, Modifier.weight(1f), tooltip = "Позвонить")
                }
                if (onSearch != null) {
                    ProfileActionTile(DesktopGlyph.Search, "Поиск", onSearch, Modifier.weight(1f), tooltip = "Поиск по чату")
                }
                if (onToggleMute != null) {
                    ProfileActionTile(
                        glyph = if (muted) DesktopGlyph.BellOff else DesktopGlyph.Bell,
                        label = "Звук",
                        onClick = onToggleMute,
                        modifier = Modifier.weight(1f),
                        selected = !muted,
                        tooltip = if (muted) "Включить звук" else "Выключить звук",
                        spokenAction = if (muted) "Включить звук" else "Выключить звук",
                        spokenState = if (muted) "Без уведомлений" else null,
                        tag = "profileMute",
                        enabled = !mutePending,
                    )
                }
                if (onNotifications != null) {
                    ProfileActionTile(DesktopGlyph.Settings, "Уведом.", onNotifications, Modifier.weight(1f), tooltip = "Настройки уведомлений")
                }
            }
            if (!statusBanner.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    statusBanner,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(p.card).padding(horizontal = 10.dp, vertical = 7.dp),
                    color = p.text,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                )
            }

            Spacer(Modifier.height(12.dp))
            // Unboxed metadata block: username with copy, phone with copy, about.
            Column(Modifier.fillMaxWidth()) {
                if (profile.username.isNotBlank()) {
                    val handle = "@" + profile.username.removePrefix("@")
                    MetadataRow(
                        glyph = DesktopGlyph.Chat,
                        label = "Имя пользователя",
                        value = handle,
                        accent = true,
                        copied = copiedKey == "username",
                        copyDescription = "Скопировать имя пользователя",
                        onCopy = { copyValue("username", handle) },
                    )
                }
                if (profile.phone.isNotBlank()) {
                    if (profile.username.isNotBlank()) MetadataDivider()
                    MetadataRow(
                        glyph = DesktopGlyph.Phone,
                        label = "Телефон",
                        value = profile.phone,
                        copied = copiedKey == "phone",
                        copyDescription = "Скопировать телефон",
                        onCopy = { copyValue("phone", profile.phone) },
                    )
                }
                if (profile.bio.isNotBlank()) {
                    if (profile.username.isNotBlank() || profile.phone.isNotBlank()) MetadataDivider()
                    MetadataRow(
                        glyph = DesktopGlyph.Info,
                        label = "О себе",
                        value = profile.bio,
                        multiline = true,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            // The self profile has no chat id/shared-media request. Do not fabricate counters.
            if (!isOwnProfile) {
            // ONE media block: counters list OR selected media content, never both.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "МЕДИА",
                    modifier = Modifier.weight(1f),
                    color = p.muted,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp,
                )
                if (mediaOpen) {
                    Text(
                        "${mediaLabel(activeTab)} · ${profile.counts[activeTab] ?: 0}",
                        color = p.muted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            Spacer(Modifier.height(5.dp))
            if (!mediaOpen) {
                MediaCountsBlock(
                    counts = profile.counts,
                    onOpen = { tab ->
                        activeTab = tab
                        onTabSelected(tab)
                        mediaOpen = true
                    },
                )
            } else {
                MediaContentView(
                    tab = activeTab,
                    state = tabState,
                    onBack = { mediaOpen = false },
                    onLoadMore = onLoadMore,
                    onItemClick = onItemClick,
                )
            }
            Spacer(Modifier.height(8.dp))
            }
        }
    }

    fullPhotoRef?.let { ref ->
        ProfilePhotoDialog(ref = ref, title = profile.title, onDismiss = { fullPhotoRef = null })
    }
}

@Composable
private fun ProfileActionTile(
    glyph: DesktopGlyph,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    tooltip: String? = label,
    spokenAction: String? = null,
    spokenState: String? = null,
    tag: String? = null,
    enabled: Boolean = true,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    var showTip by remember { mutableStateOf(false) }
    LaunchedEffect(hovered, tooltip) {
        if (hovered && !tooltip.isNullOrBlank()) {
            delay(360)
            showTip = true
        } else showTip = false
    }
    val shape = RoundedCornerShape(geometry.cardRadius)
    val fill = when {
        pressed -> p.line
        selected || hovered -> p.activeRow
        else -> p.card
    }
    Box(modifier) {
        Column(
            Modifier
                .fillMaxWidth()
                .height(54.dp)
                .workspaceSurface(shape, fill, outline = geometry.classic, elevated = geometry.glass)
                .hoverable(interaction)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClickLabel = spokenAction ?: label,
                    onClick = onClick,
                    enabled = enabled,
                )
                .pointerHoverIcon(PointerIcon.Hand)
                .then(if (tag == null) Modifier else Modifier.testTag(tag))
                .semantics {
                    contentDescription = spokenAction ?: label
                    if (spokenState != null) stateDescription = spokenState
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            DesktopGlyphIcon(glyph, if (selected) p.accent else p.text, Modifier.size(18.dp), strokeScale = 1f)
            Spacer(Modifier.height(4.dp))
            Text(
                label,
                color = if (selected) p.accent else p.text,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showTip) com.beykus.beygram.kmp.ui.DesktopTooltip(tooltip.orEmpty())
    }
}

@Composable
private fun MetadataRow(
    glyph: DesktopGlyph,
    label: String,
    value: String,
    accent: Boolean = false,
    multiline: Boolean = false,
    copied: Boolean = false,
    copyDescription: String? = null,
    onCopy: (() -> Unit)? = null,
) {
    val p = workspacePalette.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = if (multiline) Alignment.Top else Alignment.CenterVertically,
    ) {
        Box(Modifier.padding(top = if (multiline) 1.dp else 0.dp).size(26.dp), contentAlignment = Alignment.Center) {
            DesktopGlyphIcon(glyph, p.muted, Modifier.size(16.dp), strokeScale = 1f)
        }
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = p.muted, fontSize = 10.5.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(1.dp))
            Text(
                value,
                color = if (accent) p.accent else p.text,
                fontSize = 13.sp,
                lineHeight = if (multiline) 18.sp else 16.sp,
                fontWeight = if (accent) FontWeight.Medium else FontWeight.Normal,
                maxLines = if (multiline) 5 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onCopy != null && copyDescription != null) {
            DesktopIconButton(
                glyph = if (copied) DesktopGlyph.Check else DesktopGlyph.Copy,
                contentDescription = if (copied) "Скопировано" else copyDescription,
                onClick = onCopy,
                size = 28.dp,
                glyphSize = 14.dp,
                tint = if (copied) p.online else p.muted,
                tooltip = if (copied) "Скопировано" else copyDescription,
            )
        }
    }
}

@Composable
private fun MetadataDivider() {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    if (geometry.dividers) {
        Box(Modifier.fillMaxWidth().padding(start = 32.dp).height(1.dp).background(p.line.copy(alpha = 0.75f)))
    } else {
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun MediaCountsBlock(
    counts: Map<UiSharedMediaTab, Int>,
    onOpen: (UiSharedMediaTab) -> Unit,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val shape = RoundedCornerShape(geometry.cardRadius)
    Column(Modifier.fillMaxWidth().workspaceSurface(shape, p.playerBar, outline = geometry.classic, elevated = geometry.glass)) {
        UiSharedMediaTab.entries.forEachIndexed { index, tab ->
            if (index > 0 && geometry.dividers) Box(Modifier.fillMaxWidth().padding(start = 38.dp).height(1.dp).background(p.line.copy(alpha = 0.8f)))
            val interaction = remember(tab) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val pressed by interaction.collectIsPressedAsState()
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .background(if (pressed) p.line else if (hovered) p.hover else Color.Transparent)
                    .hoverable(interaction)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = mediaLabel(tab),
                    ) { onOpen(tab) }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .testTag("profileMediaTab-${tab.name}")
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopGlyphIcon(mediaGlyph(tab), p.muted, Modifier.size(16.dp), strokeScale = 1f)
                Spacer(Modifier.width(10.dp))
                Text(mediaLabel(tab), modifier = Modifier.weight(1f), color = p.text, fontSize = 13.sp, lineHeight = 16.sp)
                Text(counts[tab]?.toString() ?: "—", color = p.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(4.dp))
                DesktopGlyphIcon(DesktopGlyph.Next, p.muted, Modifier.size(12.dp), strokeScale = 1.1f)
            }
        }
    }
}

@Composable
private fun MediaContentView(
    tab: UiSharedMediaTab,
    state: UiSharedMediaTabState,
    onBack: () -> Unit,
    onLoadMore: () -> Unit,
    onItemClick: ((UiSharedMediaItem) -> Unit)?,
) {
    val p = workspacePalette.current
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            DesktopIconButton(
                glyph = DesktopGlyph.Back,
                contentDescription = "К списку медиа",
                onClick = onBack,
                size = 28.dp,
                glyphSize = 14.dp,
                tooltip = "К списку медиа",
            )
            Spacer(Modifier.width(2.dp))
            Text(mediaLabel(tab), color = p.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(4.dp))
        when {
            state.loading && state.items.isEmpty() -> Box(Modifier.fillMaxWidth().padding(18.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), color = p.accent, strokeWidth = 2.dp)
            }
            state.error != null && state.items.isEmpty() -> Column(Modifier.fillMaxWidth().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(state.error, color = androidx.compose.material3.MaterialTheme.colorScheme.error, fontSize = 12.sp)
                TextButton(onClick = onLoadMore) { Text("Повторить", color = p.accent, fontSize = 12.sp) }
            }
            state.items.isEmpty() -> Text("Пока ничего нет", modifier = Modifier.padding(vertical = 12.dp), color = p.muted, fontSize = 12.sp)
            tab == UiSharedMediaTab.Media -> MediaGrid(state.items, onItemClick)
            else -> MediaList(state.items, tab, onItemClick)
        }
        if (state.items.isNotEmpty() && onItemClick == null) {
            Text("Переход к сообщению пока недоступен", color = p.muted, fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 6.dp).testTag("profileMediaNavigationUnavailable"))
        }
        val showFooter = state.items.isNotEmpty() && (state.hasMore || state.loadingMore || state.error != null)
        if (showFooter) {
            Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                if (state.loadingMore) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = p.accent, strokeWidth = 2.dp)
                } else {
                    TextButton(onClick = onLoadMore) {
                        Text(if (state.error != null) "Повторить" else "Показать ещё", color = p.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaGrid(items: List<UiSharedMediaItem>, onItemClick: ((UiSharedMediaItem) -> Unit)?) {
    val p = workspacePalette.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / 92.dp).toInt().coerceIn(3, 5)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items.chunked(columns).forEach { rowItems ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    rowItems.forEach { item ->
                        Box(Modifier.weight(1f)) { MediaTile(item, onItemClick) }
                    }
                    repeat(columns - rowItems.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun MediaTile(item: UiSharedMediaItem, onItemClick: ((UiSharedMediaItem) -> Unit)?) {
    val p = workspacePalette.current
    val ref = item.media?.thumbnail ?: item.media?.file
    val loader = LocalChatMediaLoader.current
    val bitmap = key(ref, loader) {
        produceState<UiMediaState?>(null) {
            if (ref != null && ref.allowed && loader != null) loader.load(ref).collect { value = it }
        }.value
    }.let { (it as? UiMediaState.Cached)?.image }
    // Long arithmetic avoids Int overflow when the hash is near Int.MAX_VALUE (and handles Int.MIN_VALUE).
    val seed = (((item.messageId.hashCode().toLong() and 0x7fffffffL) + item.title.length.toLong()) % flatMediaTiles.size).toInt()
    val shape = RoundedCornerShape(8.dp)
    val interaction = remember(item.messageId) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(shape)
            .background(flatMediaTiles[seed])
            .hoverable(interaction, enabled = onItemClick != null)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = onItemClick != null,
                role = Role.Button,
                onClickLabel = item.title,
            ) { onItemClick?.invoke(item) }
            .pointerHoverIcon(if (onItemClick != null) PointerIcon.Hand else PointerIcon.Default)
            .semantics { contentDescription = item.title }
            .testTag("profileMediaTile-${item.messageId}"),
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            DesktopGlyphIcon(DesktopGlyph.Image, Color.White.copy(alpha = 0.86f), Modifier.align(Alignment.Center).size(22.dp), strokeScale = 1f)
        }
        if (hovered) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.16f)))
    }
}

@Composable
private fun MediaList(items: List<UiSharedMediaItem>, tab: UiSharedMediaTab, onItemClick: ((UiSharedMediaItem) -> Unit)?) {
    val p = workspacePalette.current
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(p.playerBar)) {
        items.forEachIndexed { index, item ->
            if (index > 0) Box(Modifier.fillMaxWidth().padding(start = 52.dp).height(1.dp).background(p.line.copy(alpha = 0.8f)))
            val interaction = remember(item.messageId) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val pressed by interaction.collectIsPressedAsState()
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (pressed) p.line else if (hovered) p.hover else Color.Transparent)
                    .hoverable(interaction, enabled = onItemClick != null)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = onItemClick != null,
                        role = Role.Button,
                        onClickLabel = item.title,
                    ) { onItemClick?.invoke(item) }
                    .pointerHoverIcon(if (onItemClick != null) PointerIcon.Hand else PointerIcon.Default)
                    .testTag("profileMediaRow-${item.messageId}")
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(p.card), contentAlignment = Alignment.Center) {
                    DesktopGlyphIcon(mediaGlyph(tab), p.accent, Modifier.size(16.dp), strokeScale = 1f)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.title, color = p.text, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (item.subtitle.isNotBlank()) {
                        Text(item.subtitle, color = p.muted, fontSize = 11.sp, lineHeight = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfilePhotoDialog(ref: UiMediaRef, title: String, onDismiss: () -> Unit) {
    val loader = LocalChatMediaLoader.current
    var attempts by remember(ref) { mutableStateOf(1) }
    val state = key(ref, loader, attempts) {
        produceState<UiMediaState?>(null) {
            if (ref.allowed && loader != null) loader.load(ref).collect { value = it }
        }.value
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color(0xFF0E1015)).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = onDismiss) { Text("Закрыть", color = Color.White) }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                val image = (state as? UiMediaState.Cached)?.image
                if (image != null) {
                    Image(image, contentDescription = title, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (state == UiMediaState.Failed) "Не удалось загрузить фото." else "Загрузка фото…", color = Color.White, fontSize = 13.sp)
                        if (state == UiMediaState.Failed) TextButton(onClick = { attempts++ }) { Text("Повторить", color = Color.White) }
                    }
                }
            }
        }
    }
}
