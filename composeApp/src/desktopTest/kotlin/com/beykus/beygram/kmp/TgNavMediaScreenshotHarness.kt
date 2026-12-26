package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.contacts.*
import com.beykus.beygram.kmp.search.GlobalMessageSearchPage
import com.beykus.beygram.kmp.search.GlobalSearchChatItem
import com.beykus.beygram.kmp.search.GlobalSearchFilter
import com.beykus.beygram.kmp.search.GlobalSearchGateway
import com.beykus.beygram.kmp.search.GlobalSearchMessageHit
import com.beykus.beygram.kmp.search.GlobalSearchPage
import com.beykus.beygram.kmp.ui.BeyGramStyle
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramThemeMode
import com.beykus.beygram.kmp.ui.ChatWorkspace
import com.beykus.beygram.kmp.ui.ChatWorkspaceActions
import com.beykus.beygram.kmp.ui.ChatWorkspaceHooks
import com.beykus.beygram.kmp.ui.ChatWorkspaceState
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.LocalChatMediaLoader
import com.beykus.beygram.kmp.ui.LocalChatVoiceControls
import com.beykus.beygram.kmp.ui.SlimMusicPlayerBar
import com.beykus.beygram.kmp.ui.SlimPlayerTags
import com.beykus.beygram.kmp.ui.UiChat
import com.beykus.beygram.kmp.ui.UiChatKind
import com.beykus.beygram.kmp.ui.UiChatMedia
import com.beykus.beygram.kmp.ui.UiMediaKind
import com.beykus.beygram.kmp.ui.UiMediaLoader
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.UiMediaState
import com.beykus.beygram.kmp.ui.UiMessage
import com.beykus.beygram.kmp.ui.UiMessageStatus
import com.beykus.beygram.kmp.ui.UiVoiceControls
import com.beykus.beygram.kmp.ui.UiVoiceState
import com.beykus.beygram.kmp.ui.folders.FolderRail
import com.beykus.beygram.kmp.ui.folders.UiChatFolderTab
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderActions
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderState
import com.beykus.beygram.kmp.ui.voicerecorder.VoiceRecorderInlineDock
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import java.awt.Color as AwtColor
import java.awt.Font as AwtFont
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * PNG evidence for the nav drawer, contacts, Enter search and media/inline-recorder workspace at
 * 1920x1080 and 1280x800. Run with:
 * :composeApp:desktopTest --tests "*TgNavMediaScreenshotHarness*"
 */
@OptIn(ExperimentalTestApi::class)
class TgNavMediaScreenshotHarness {
    @Test fun drawer1920x1080() = renderDrawer(1920, 1080)
    @Test fun drawer1280x800() = renderDrawer(1280, 800)
    @Test fun contacts1920x1080() = renderContacts(1920, 1080)
    @Test fun contacts1280x800() = renderContacts(1280, 800)
    @Test fun mediaRecording1920x1080() = renderMediaRecording(1920, 1080)
    @Test fun mediaRecording1280x800() = renderMediaRecording(1280, 800)
    @Test fun searchResults1920x1080() = renderSearch(1920, 1080)
    @Test fun searchResults1280x800() = renderSearch(1280, 800)

    private fun renderDrawer(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val gateway = NavHarnessGateway()
        setContent { App(gateway) }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Дизайн-коллектив").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Дизайн-коллектив").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Привет! Вот превью нового макета").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("drawerTrigger").performClick()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("sideDrawer").assertIsDisplayed()
        onNodeWithText("Алексей Смирнов").assertIsDisplayed()
        onNodeWithText("@alex_smirnov").assertIsDisplayed()
        listOf("Избранное", "Контакты", "Музыка", "Оформление", "Настройки").forEach {
            onNodeWithText(it).assertIsDisplayed()
        }
        onNodeWithText("Ночная тема").assertIsDisplayed()
        capture("drawer-${width}x$height", onRoot().captureToImage())
    }

    private fun renderContacts(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val gateway = NavHarnessGateway()
        setContent { App(gateway) }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Дизайн-коллектив").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Дизайн-коллектив").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Привет! Вот превью нового макета").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("drawerTrigger").performClick()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("drawerItemContacts").performClick()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("contactsPane").assertIsDisplayed()
        onNodeWithText("Контакты").assertIsDisplayed()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("contactRow-47").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Мама").assertIsDisplayed()
        capture("contacts-${width}x$height", onRoot().captureToImage())
    }

    private fun renderSearch(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val gateway = NavHarnessGateway()
        setContent { App(gateway) }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Дизайн-коллектив").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription("Поиск").performClick()
        waitUntil(timeoutMillis = 3_000) { onAllNodesWithTag("globalSearchField").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("globalSearchField").performTextInput("дизайн")
        waitUntil(timeoutMillis = 6_000) {
            onAllNodesWithText("Дизайн-журнал").fetchSemanticsNodes().isNotEmpty() &&
                onAllNodesWithText("Собрали новый макет для desktop").fetchSemanticsNodes().isNotEmpty()
        }
        capture("search-results-${width}x$height", onRoot().captureToImage())

        // Enter opens the first result (the matching chat).
        onNodeWithTag("globalSearchField").performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Привет! Вот превью нового макета").fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
        check(onAllNodesWithTag("globalSearchField").fetchSemanticsNodes().isEmpty())
        capture("search-opened-${width}x$height", onRoot().captureToImage())
    }

    private fun renderMediaRecording(width: Int, height: Int) = runDesktopComposeUiTest(width, height) {
        val photo = samplePhotoBitmap()
        val thumbRef = UiMediaRef(42, 3, UiMediaKind.Thumbnail, 12_000, 480, 320, allowed = true)
        val fileRef = UiMediaRef(42, 2, UiMediaKind.Photo, 48_000, 480, 320, allowed = true)
        val voiceRef = UiMediaRef(42, 9, UiMediaKind.Voice, 24_000, 0, 0, allowed = true, message = 203)
        val loader = UiMediaLoader { flowOf(UiMediaState.Cached(photo)) }
        val chats = listOf(
            UiChat(42, "Дизайн-коллектив", "Mira: Собрали новый макет — посмотри ✨", 2, isPinned = true, kind = UiChatKind.Group, lastMessageTime = "10:42", statusText = "был(а) недавно"),
            UiChat(43, "Миканчик", "Ты уже видел новый трек? 🎧", 4, kind = UiChatKind.Private, lastMessageTime = "10:18", statusText = "был(а) недавно"),
            UiChat(44, "Флудик", "Аня: Кофе в 16:00? ☕", 127, kind = UiChatKind.Group, lastMessageTime = "09:56"),
            UiChat(45, "BeyGram News", "Обновление 2.4: новые папки и плеер", 1, kind = UiChatKind.Channel, lastMessageTime = "09:15"),
            UiChat(46, "Сохранённые сообщения", "Заметки к релизу", 0, kind = UiChatKind.Saved, lastMessageTime = "Вчера", lastMessageOutgoing = true, lastMessageRead = true),
            UiChat(47, "Мама", "Позвони, как освободишься", 0, kind = UiChatKind.Private, lastMessageTime = "Вчера", statusText = "был(а) недавно"),
        )
        val messages = listOf(
            UiMessage(201, "Привет! Вот превью нового макета 👇", false, timeLabel = "10:42"),
            UiMessage(
                202, "Референс главного экрана", false, timeLabel = "10:43",
                media = UiChatMedia(UiMediaKind.Photo, fileRef, thumbRef, null, null),
            ),
            UiMessage(
                203, "", false, timeLabel = "10:43",
                media = UiChatMedia(UiMediaKind.Voice, voiceRef, null, null, 42),
            ),
            UiMessage(204, "", false, timeLabel = "10:44"),
            UiMessage(205, "Отлично, записываю голосовое в ответ 🎙", true, timeLabel = "10:45", read = true, status = UiMessageStatus.Sent),
        )
        val tabs = listOf(
            UiChatFolderTab(null, "Все", isMain = true),
            UiChatFolderTab(1, "Личные", unreadCount = 2),
            UiChatFolderTab(2, "Миканчик", unreadCount = 4),
            UiChatFolderTab(3, "Флудик", unreadCount = 127),
            UiChatFolderTab(4, "Группы", unreadCount = 8),
            UiChatFolderTab(5, "Архив"),
        )
        setContent {
            BeyGramTheme(BeyGramThemeMode.Dark, BeyGramStyle.Material) {
                CompositionLocalProvider(
                    LocalChatMediaLoader provides loader,
                    LocalChatVoiceControls provides UiVoiceControls(
                        active = voiceRef,
                        state = UiVoiceState(playing = true, positionMs = 14_000, durationMs = 42_000),
                        toggle = {},
                    ),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        ChatWorkspace(
                            state = ChatWorkspaceState(chats = chats, selectedChatId = 42, messages = messages),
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
                            hooks = ChatWorkspaceHooks(
                                folderRailSlot = { FolderRail(tabs, null, {}) },
                                folderRailTopSlot = {
                                    DesktopIconButton(DesktopGlyph.Menu, "Меню", {}, size = 36.dp, glyphSize = 18.dp, tooltip = "Меню")
                                },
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
                                        tags = SlimPlayerTags(expand = "miniExpand", close = "miniClose"),
                                    )
                                },
                                composerVoiceActive = true,
                                voiceRecorderSlot = {
                                    VoiceRecorderInlineDock(
                                        state = UiVoiceRecorderState(
                                            active = true,
                                            locked = true,
                                            elapsedMs = 7_000L,
                                            liveAmplitudes = listOf(
                                                0.22f, 0.78f, 0.45f, 0.92f, 0.6f, 0.3f, 0.72f, 0.52f,
                                                0.9f, 0.42f, 0.66f, 0.82f, 0.38f, 0.58f, 0.95f, 0.47f,
                                                0.7f, 0.33f, 0.8f, 0.54f, 0.64f, 0.4f, 0.88f, 0.5f,
                                            ),
                                        ),
                                        actions = UiVoiceRecorderActions({}, {}, {}, {}, {}, {}),
                                        enabled = true,
                                    )
                                },
                            ),
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithContentDescription("Фото").assertIsDisplayed()
        onNodeWithText("Референс главного экрана").assertIsDisplayed()
        onNodeWithContentDescription("Пауза голосового сообщения").assertIsDisplayed()
        onNodeWithText("0:14 / 0:42").assertIsDisplayed()
        onNodeWithText("Вложение").assertIsDisplayed()
        onNodeWithTag("voiceRecorderInline").assertIsDisplayed()
        onNodeWithText("0:07").assertIsDisplayed()
        check(onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty())
        onNodeWithContentDescription("Voice message").assertDoesNotExist()
        capture("media-recording-${width}x$height", onRoot().captureToImage())
    }

    private fun samplePhotoBitmap(): ImageBitmap {
        val image = BufferedImage(480, 320, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = AwtColor(0x1B, 0x22, 0x3C)
        g.fillRect(0, 0, 480, 320)
        g.color = AwtColor(0x4D, 0x3F, 0xB8)
        g.fillOval(40, 30, 250, 250)
        g.color = AwtColor(0x2A, 0x8C, 0xC8)
        g.fillOval(220, 80, 230, 230)
        g.color = AwtColor(0xD9, 0x6B, 0xA8)
        g.fillOval(130, 150, 180, 180)
        g.color = AwtColor(0xF0, 0xF2, 0xFA)
        g.font = AwtFont("SansSerif", AwtFont.BOLD, 34)
        g.drawString("DESIGN", 38, 60)
        g.font = AwtFont("SansSerif", AwtFont.PLAIN, 18)
        g.drawString("desktop preview", 38, 90)
        g.dispose()
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray().decodeToImageBitmap()
    }

    private fun capture(name: String, frame: ImageBitmap) {
        val dir = File(System.getenv("BEYGRAM_NAV_FRAME_DIR") ?: "build/reports/tg-nav-frames")
        dir.mkdirs()
        val pixels = IntArray(frame.width * frame.height)
        frame.readPixels(pixels)
        val rgb = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
        rgb.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
        val file = File(dir, "$name.png")
        check(ImageIO.write(rgb, "png", file)) { "No PNG writer for $name" }
        println("NAV_FRAME: ${file.absolutePath}")
    }
}

private class NavHarnessGateway : Telegram, GlobalSearchGateway, ContactDirectoryGateway {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)

    override suspend fun start() = "1.8.71"
    override suspend fun configure(apiId: Int, apiHash: String) = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String) = error("Offline fixture")
    override suspend fun chats() = listOf(
        ChatRow(42, "Дизайн-коллектив"),
        ChatRow(43, "Миканчик"),
        ChatRow(44, "Флудик"),
        ChatRow(45, "BeyGram News"),
        ChatRow(33, "Сохранённые сообщения"),
        ChatRow(47, "Мама"),
    )
    override val contactIdentityVerified = MutableStateFlow(true)
    override val contactOwnerRevision = MutableStateFlow(1L)
    override suspend fun openAddressBook(): ContactAddressBook = object : ContactAddressBook {
        override fun isCurrent() = true
        override suspend fun load() = listOf(
            ContactEntry(47L, "Мама", "", "Мама", "", ""),
            ContactEntry(80L, "Анастасия", "fixture_contact", "Анастасия", "", ""),
        )
        override suspend fun search(query: String, limit: Int) = ContactSearchPage(load(), 2)
        override suspend fun add(firstName: String, lastName: String, phone: String) = error("Offline fixture")
        override suspend fun update(userId: Long, firstName: String, lastName: String, phone: String) = error("Offline fixture")
        override suspend fun remove(userId: Long) = error("Offline fixture")
        override suspend fun openPrivateChat(userId: Long) = ChatRow(userId, load().first { it.userId == userId }.title)
    }
    override suspend fun selfProfile() = SelfProfile("Алексей Смирнов", "alex_smirnov", "+7 900 123-45-67")
    override suspend fun open(chat: Long) {}
    override suspend fun history(chat: Long): List<TextRow> = when (chat) {
        33L -> listOf(
            TextRow(331, "Заметки и ссылки, сохранённые на потом", false, sentAtEpochSeconds = 1734500000),
            TextRow(332, "Не забыть проверить вёрстку на 1280×800", true, sentAtEpochSeconds = 1734500060),
        )
        47L -> listOf(TextRow(471, "Позвони, как освободишься", false, sentAtEpochSeconds = 1734500100))
        42L -> listOf(
            TextRow(421, "Привет! Вот превью нового макета", false, sentAtEpochSeconds = 1734500200),
            TextRow(422, "Плотная сетка и аккуратная лента сообщений", false, sentAtEpochSeconds = 1734500260),
            TextRow(423, "Выглядит гораздо ближе к Telegram Desktop.", true, sentAtEpochSeconds = 1734500320),
            TextRow(424, "Тогда утверждаем и проверяем на 2K.", true, sentAtEpochSeconds = 1734500380),
        )
        else -> listOf(TextRow(1, "История чата", false, sentAtEpochSeconds = 1734500400))
    }
    override suspend fun leave(chat: Long) {}
    override suspend fun send(chat: Long, text: String) = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}

    override suspend fun searchGlobalChats(
        query: String,
        limit: Int,
    ): Result<GlobalSearchPage<GlobalSearchChatItem>> = Result.success(
        GlobalSearchPage(
            items = listOf(
                GlobalSearchChatItem(42, "Дизайн-коллектив", isGroup = true, subtitle = "12 участников"),
                GlobalSearchChatItem(88, "Дизайн-журнал", isChannel = true, isPublic = true, subtitle = "@design_journal"),
            ),
            totalCount = 2,
        ),
    )

    override suspend fun searchGlobalMessages(
        query: String,
        offset: String,
        filter: GlobalSearchFilter,
        limit: Int,
    ): Result<GlobalMessageSearchPage> = Result.success(
        GlobalMessageSearchPage(
            messages = listOf(
                GlobalSearchMessageHit(
                    chatId = 42,
                    messageId = 421,
                    text = "Собрали новый макет для desktop",
                    senderName = "Mira",
                    dateSeconds = 1734500200,
                ),
            ),
            chats = mapOf(
                42L to GlobalSearchChatItem(42, "Дизайн-коллектив", isGroup = true, subtitle = "12 участников"),
            ),
            nextOffset = "",
        ),
    )

    override suspend fun searchGlobalPublicChats(query: String): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        Result.success(
            GlobalSearchPage(
                items = listOf(GlobalSearchChatItem(88, "Дизайн-журнал", isChannel = true, isPublic = true, subtitle = "@design_journal")),
                totalCount = 1,
            ),
        )
}
