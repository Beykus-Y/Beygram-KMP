package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.ui.AppearanceHost
import com.beykus.beygram.kmp.ui.AppearanceStore
import com.beykus.beygram.kmp.ui.BeyGramStyle
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramThemeMode
import com.beykus.beygram.kmp.ui.ChatWorkspace
import com.beykus.beygram.kmp.ui.ChatWorkspaceActions
import com.beykus.beygram.kmp.ui.ChatWorkspaceHooks
import com.beykus.beygram.kmp.ui.ChatWorkspaceState
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.SlimMusicPlayerBar
import com.beykus.beygram.kmp.ui.SlimPlayerTags
import com.beykus.beygram.kmp.ui.UiChat
import com.beykus.beygram.kmp.ui.UiChatKind
import com.beykus.beygram.kmp.ui.UiMessage
import com.beykus.beygram.kmp.ui.UiMessageStatus
import com.beykus.beygram.kmp.ui.folders.FolderRail
import com.beykus.beygram.kmp.ui.folders.UiChatFolderTab
import com.beykus.beygram.kmp.ui.profile.ProfileScreen
import com.beykus.beygram.kmp.ui.profile.UiProfile
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaTab
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaTabState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * Style comparison + modal-width evidence at 1920x1080 and 1280x800.
 * Run with: :composeApp:desktopTest --tests "*TgStylesScreenshotHarness*"
 */
@OptIn(ExperimentalTestApi::class)
class TgStylesScreenshotHarness {
    @Test fun classic1920() = renderStyle(BeyGramStyle.MaterialClassic, 1920, 1080)
    @Test fun material31920() = renderStyle(BeyGramStyle.Material, 1920, 1080)
    @Test fun liquidGlass1920() = renderStyle(BeyGramStyle.LiquidGlass, 1920, 1080)
    @Test fun classic1280() = renderStyle(BeyGramStyle.MaterialClassic, 1280, 800)
    @Test fun material31280() = renderStyle(BeyGramStyle.Material, 1280, 800)
    @Test fun liquidGlass1280() = renderStyle(BeyGramStyle.LiquidGlass, 1280, 800)
    @Test fun appearanceModal1920() = renderAppearanceModal(1920, 1080)
    @Test fun appearanceModal1280() = renderAppearanceModal(1280, 800)
    @Test fun settingsModal1920() = renderSettingsModal(1920, 1080)
    @Test fun settingsModal1280() = renderSettingsModal(1280, 800)

    private fun renderStyle(style: BeyGramStyle, width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, style) {
                Box(Modifier.fillMaxSize()) { StyleWorkspace() }
            }
        }
        waitForIdle()
        onAllNodesWithText("Дизайн-коллектив")[0].assertIsDisplayed()
        onNodeWithText("Профиль").assertIsDisplayed()
        onNodeWithText("Фото и видео").assertIsDisplayed()
        onNodeWithTag("miniPlayPause").assertExists()
        val label = when (style) {
            BeyGramStyle.MaterialClassic -> "classic"
            BeyGramStyle.Material -> "material3"
            BeyGramStyle.LiquidGlass -> "liquid-glass"
        }
        capture("style-$label-${width}x$height", onRoot().captureToImage())
    }

    @Composable
    private fun StyleWorkspace() {
        val tabs = listOf(
            UiChatFolderTab(null, "Все", isMain = true),
            UiChatFolderTab(1, "Личные", unreadCount = 2),
            UiChatFolderTab(2, "Миканчик", unreadCount = 4),
            UiChatFolderTab(3, "Флудик", unreadCount = 127),
            UiChatFolderTab(4, "Группы", unreadCount = 8),
            UiChatFolderTab(5, "Архив"),
        )
        val state = ChatWorkspaceState(
            chats = sampleChats(),
            selectedChatId = 42,
            messages = sampleMessages(),
        )
        val hooks = ChatWorkspaceHooks(
            folderRailSlot = { FolderRail(tabs, null, {}) },
            folderRailTopSlot = { DesktopIconButton(DesktopGlyph.Menu, "Меню", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Меню") },
            folderRailBottomSlot = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    DesktopIconButton(DesktopGlyph.Music, "Музыка", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Музыка")
                    DesktopIconButton(DesktopGlyph.Appearance, "Оформление", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Оформление")
                    DesktopIconButton(DesktopGlyph.Settings, "Настройки", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Настройки")
                }
            },
            chatTopPlayerSlot = {
                SlimMusicPlayerBar(
                    title = "First Light",
                    artist = "Studio Session",
                    playing = true,
                    progress = 0.34f,
                    onToggle = {},
                    onPrevious = {},
                    onNext = {},
                    onExpand = {},
                    onClose = {},
                    tags = SlimPlayerTags(expand = "miniExpand"),
                )
            },
            rightInspectorSlot = {
                ProfileScreen(
                    profile = sampleProfile(),
                    selectedTab = UiSharedMediaTab.Media,
                    tabState = UiSharedMediaTabState(),
                    onBack = {},
                    onTabSelected = {},
                    onCall = {},
                    onSearch = {},
                    onToggleMute = {},
                    onNotifications = {},
                    modifier = Modifier.fillMaxSize(),
                )
            },
        )
        ChatWorkspace(
            state = state,
            actions = ChatWorkspaceActions(
                openChat = {},
                closeChat = {},
                sendMessage = { _, _ -> },
                attachDocument = {},
                searchInChat = {},
                callChat = {},
                startVoiceMessage = {},
            ),
            modifier = Modifier.fillMaxSize(),
            hooks = hooks,
        )
    }

    private fun renderAppearanceModal(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val store = object : AppearanceStore {
            override fun read(): String = "1:Dark:LiquidGlass"
            override fun write(record: String) {}
        }
        setContent {
            AppearanceHost(store) { openAppearance ->
                LaunchedEffect(Unit) { openAppearance() }
                Box(Modifier.fillMaxSize().background(Color(0xFF0E1015)))
            }
        }
        waitForIdle()
        onNodeWithText("Оформление").assertIsDisplayed()
        onNodeWithText("Готово").assertIsDisplayed()
        onNodeWithText("Как в системе").assertIsDisplayed()
        onNodeWithText("Liquid Glass").assertIsDisplayed()
        captureActiveRoot("appearance-modal-${width}x$height")
    }

    private fun renderSettingsModal(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val gateway = SettingsFixtureGateway()
        var prefs by mutableStateOf(NotificationPreferences())
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                Box(Modifier.fillMaxSize().background(Color(0xFF0E1015))) {
                    WorkspaceSettingsDialog(
                        gateway = gateway,
                        notificationPreferences = prefs,
                        onNotificationPreferencesChange = { prefs = it },
                        openAppearance = {},
                        onCheckUpdates = {},
                        showProxyOverride = true,
                        onDismiss = {},
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("Настройки").assertExists()
        onNodeWithText("Режим призрака").assertExists()
        onNodeWithText("Уведомления").assertExists()
        onNodeWithText("Прокси").assertExists()
        onNodeWithText("Проверить обновления").assertExists()
        captureActiveRoot("settings-modal-${width}x$height")
    }

    private fun sampleChats() = listOf(
        UiChat(42, "Дизайн-коллектив", "Mira: Собрали новый макет — посмотри ✨", 2, isPinned = true, kind = UiChatKind.Group, isOnline = true, lastMessageTime = "10:42", statusText = "online"),
        UiChat(43, "Миканчик", "Ты уже видел новый трек? 🎧", 4, kind = UiChatKind.Private, lastMessageTime = "10:18", statusText = "был(а) недавно"),
        UiChat(44, "Флудик", "Аня: Кофе в 16:00? ☕", 127, kind = UiChatKind.Group, lastMessageTime = "09:56"),
        UiChat(45, "BeyGram News", "Обновление 2.4: новые папки и плеер", 1, kind = UiChatKind.Channel, lastMessageTime = "09:15"),
        UiChat(46, "Сохранённые сообщения", "Заметки к релизу", 0, kind = UiChatKind.Saved, lastMessageTime = "Вчера", lastMessageOutgoing = true, lastMessageRead = true),
        UiChat(47, "Мама", "Позвони, как освободишься", 0, kind = UiChatKind.Private, lastMessageTime = "Вчера"),
        UiChat(48, "Studio Team", "Leo: Build is green ✅", 0, kind = UiChatKind.Group, lastMessageTime = "Пн"),
    )

    private fun sampleMessages() = listOf(
        UiMessage(101, "Привет! Скинула концепт нового desktop-интерфейса 👇", false, timeLabel = "10:42"),
        UiMessage(102, "Плотная сетка, левый rail папок и аккуратная лента сообщений.", false, timeLabel = "10:42"),
        UiMessage(103, "Выглядит гораздо ближе к Telegram Desktop.", false, timeLabel = "10:43"),
        UiMessage(104, "Да! Ещё поправила контраст в тёмной теме и focus-ring.", true, timeLabel = "10:44", read = true),
        UiMessage(105, "Мини-плеер теперь тонкая полоса под шапкой чата.", true, timeLabel = "10:45", read = true),
        UiMessage(106, "Можно проверить на 1280×800?", true, timeLabel = "10:45", read = false),
        UiMessage(107, "Конечно, запускаю рендер 🚀", false, timeLabel = "10:48"),
        UiMessage(109, "А профиль открывается справа, не перекрывая чат?", true, timeLabel = "10:50", read = true),
        UiMessage(110, "Да, инспектор 340dp с одним блоком медиа и копированием @username.", true, timeLabel = "10:50", read = true),
        UiMessage(111, "Тогда утверждаем. Осталось проверить пустые состояния и загрузку.", false, timeLabel = "10:52"),
        UiMessage(114, "В светлой теме фон ленты #E9ECF2, панели белые — без градиентов.", false, timeLabel = "10:54"),
        UiMessage(115, "Отлично, жду PNG.", false, timeLabel = "10:55"),
    )

    private fun sampleProfile() = UiProfile(
        chatId = 42,
        title = "Mira Volkova",
        subtitle = "в сети",
        username = "mira_design",
        phone = "+381 63 555 0142",
        bio = "Product designer. Building calm, dense interfaces for BeyGram desktop. Based in Belgrade · GMT+2.",
        verified = true,
        counts = mapOf(
            UiSharedMediaTab.Media to 128,
            UiSharedMediaTab.Files to 14,
            UiSharedMediaTab.Music to 9,
            UiSharedMediaTab.Links to 23,
        ),
    )

    private fun androidx.compose.ui.test.ComposeUiTest.captureActiveRoot(name: String) {
        val roots = onAllNodes(isRoot())
        val count = roots.fetchSemanticsNodes().size
        capture(name, roots[count - 1].captureToImage())
    }

    private fun capture(name: String, frame: ImageBitmap) {
        val dir = File(System.getenv("BEYGRAM_STYLE_FRAME_DIR") ?: "build/reports/tg-style-frames")
        dir.mkdirs()
        val pixels = IntArray(frame.width * frame.height)
        frame.readPixels(pixels)
        val rgb = java.awt.image.BufferedImage(frame.width, frame.height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
        val file = File(dir, "$name.png")
        check(ImageIO.write(rgb, "png", file)) { "No PNG writer for $name" }
        println("STYLE_FRAME: ${file.absolutePath}")
    }
}

private class SettingsFixtureGateway : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override val ghost: GhostModeController = GhostModeController()
    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("fixture")
    override suspend fun chats(): List<ChatRow> = emptyList()
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long): List<TextRow> = emptyList()
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) {}
    override suspend fun shutdown() {}
    override fun close() {}
}
