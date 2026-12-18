package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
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
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * Reusable 1280x800 desktop frames for the Telegram-density flat chrome:
 * (a) Dark Chats + Timeline + Slim Top Player, (b) Dark Chats + Right Profile Inspector,
 * (c) Light Chats + Timeline. Run with:
 * :composeApp:desktopTest --tests "*TgDesktopScreenshotHarness*"
 */
@OptIn(ExperimentalTestApi::class)
class TgDesktopScreenshotHarness {
    @Test
    fun darkChatsTimelineAndSlimTopPlayer() = runDesktopComposeUiTest(1280, 800) {
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                Scene(player = true, inspector = false)
            }
        }
        waitForIdle()
        onAllNodesWithText("Дизайн-коллектив")[0].assertIsDisplayed()
        onNodeWithText("Поиск").assertIsDisplayed()
        onNodeWithText("Сообщение...").assertIsDisplayed()
        capture("a-dark-chats-timeline-player-1280x800", onRoot().captureToImage())
    }

    @Test
    fun darkChatsWithRightProfileInspector() = runDesktopComposeUiTest(1280, 800) {
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                Scene(player = false, inspector = true)
            }
        }
        waitForIdle()
        onNodeWithText("Профиль").assertIsDisplayed()
        onNodeWithText("Фото и видео").assertIsDisplayed()
        onNodeWithText("+381 63 555 0142").assertIsDisplayed()
        capture("b-dark-chats-profile-inspector-1280x800", onRoot().captureToImage())
    }

    @Test
    fun lightChatsAndTimeline() = runDesktopComposeUiTest(1280, 800) {
        setContent {
            BeyGramTheme(BeyGramThemeMode.Light, BeyGramStyle.Material) {
                Scene(player = false, inspector = false)
            }
        }
        waitForIdle()
        onAllNodesWithText("Дизайн-коллектив")[0].assertIsDisplayed()
        onNodeWithText("Поиск").assertIsDisplayed()
        capture("c-light-chats-timeline-1280x800", onRoot().captureToImage())
    }

    @Composable
    private fun Scene(player: Boolean, inspector: Boolean) {
        val tabs = listOf(
            UiChatFolderTab(null, "All", isMain = true),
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
            folderRailSlot = {
                FolderRail(tabs = tabs, selectedFolderId = null, onSelectFolder = {})
            },
            folderRailTopSlot = {
                DesktopIconButton(DesktopGlyph.Menu, "Menu", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Меню")
            },
            folderRailBottomSlot = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    DesktopIconButton(DesktopGlyph.Music, "Music", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Музыка")
                    DesktopIconButton(DesktopGlyph.Appearance, "Appearance", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Оформление")
                    DesktopIconButton(DesktopGlyph.Settings, "Settings", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Настройки")
                }
            },
            chatTopPlayerSlot = if (player) {
                {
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
                }
            } else null,
            rightInspectorSlot = if (inspector) {
                {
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
                }
            } else null,
        )
        Box(Modifier.fillMaxSize()) {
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
    }

    private fun sampleChats() = listOf(
        UiChat(42, "Дизайн-коллектив", "Mira: Собрали новый макет — посмотри ✨", 2, isPinned = true, kind = UiChatKind.Group, isOnline = true, lastMessageTime = "10:42", statusText = "online"),
        UiChat(43, "Миканчик", "Ты уже видел новый трек? 🎧", 4, kind = UiChatKind.Private, lastMessageTime = "10:18", statusText = "был(а) недавно"),
        UiChat(44, "Флудик", "Аня: Кофе в 16:00? ☕", 127, kind = UiChatKind.Group, lastMessageTime = "09:56"),
        UiChat(45, "BeyGram News", "Обновление 2.4: новые папки и плеер", 1, kind = UiChatKind.Channel, lastMessageTime = "09:15"),
        UiChat(46, "Сохранённые сообщения", "Заметки к релизу", 0, kind = UiChatKind.Saved, lastMessageTime = "Вчера", lastMessageOutgoing = true, lastMessageRead = true),
        UiChat(47, "Мама", "Позвони, как освободишься", 0, kind = UiChatKind.Private, lastMessageTime = "Вчера", statusText = "был(а) недавно"),
        UiChat(48, "Studio Team", "Leo: Build is green ✅", 0, kind = UiChatKind.Group, lastMessageTime = "Пн"),
    )

    private fun sampleMessages() = listOf(
        UiMessage(101, "Привет! Скинула концепт нового desktop-интерфейса 👇", false, timeLabel = "10:42"),
        UiMessage(102, "Плотная сетка, левый rail папок и аккуратная лента сообщений.", false, timeLabel = "10:42"),
        UiMessage(103, "Выглядит гораздо ближе к Telegram Desktop.", false, timeLabel = "10:43"),
        UiMessage(104, "Да! Ещё поправила контраст в тёмной теме и focus-ring.", true, timeLabel = "10:44", read = true),
        UiMessage(105, "Мини-плеер теперь тонкая полоса под шапкой чата.", true, timeLabel = "10:45", read = true),
        UiMessage(106, "Можно проверить на 1280×800?", true, timeLabel = "10:45", read = false, status = UiMessageStatus.Sent),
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
        subtitle = "online",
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

    private fun capture(name: String, frame: ImageBitmap) {
        val dir = File(System.getenv("BEYGRAM_DESKTOP_FRAME_DIR") ?: "build/reports/tg-desktop-frames")
        dir.mkdirs()
        val pixels = IntArray(frame.width * frame.height)
        frame.readPixels(pixels)
        val rgb = java.awt.image.BufferedImage(frame.width, frame.height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
        val file = File(dir, "$name.png")
        check(ImageIO.write(rgb, "png", file)) { "No PNG writer for $name" }
        println("TG_DESKTOP_FRAME: ${file.absolutePath}")
    }
}
