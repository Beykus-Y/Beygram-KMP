package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.folders.FolderTabsBar
import com.beykus.beygram.kmp.ui.folders.UiChatFolderTab
import kotlin.test.*

@OptIn(ExperimentalTestApi::class)
class CompactChatListUiTest {
    @Test fun stableIdPaletteMatchesOriginalIncludingNegativeAndMinimumId() {
        val expected = listOf(0xFFC2593F, 0xFF5B4BC4, 0xFF2F8A7B, 0xFFA9731D, 0xFF3A78C2, 0xFFB0476E)
        expected.forEachIndexed { id, color ->
            assertEquals(Color(color), compactChatAvatarColor(id.toLong()))
            assertEquals(Color(color), compactChatAvatarColor(id + 6L))
        }
        assertEquals(Color(0xFFB0476E), compactChatAvatarColor(-1))
        assertEquals(Color(0xFF3A78C2), compactChatAvatarColor(Long.MIN_VALUE))
    }

    @Test fun compactListUsesRealRowsFolderMetadataAndAccessibleActionMenuAcrossStyles() = runDesktopComposeUiTest(390, 844) {
        var mode by mutableStateOf(BeyGramThemeMode.Light)
        var style by mutableStateOf(BeyGramStyle.LiquidGlass)
        var fontScale by mutableStateOf(1f)
        var selectedFolder by mutableStateOf<Int?>(null)
        var opened: Long? = null
        var action: Long? = null
        var archiveOpens = 0
        val rows = listOf(
            UiChat(1, "Анна Смирнова", "Увидимся завтра в десять?", 2, isPinned = true, lastMessageTime = "12:41"),
            UiChat(2, "Рабочая группа", "Иван: макеты готовы, смотрите", 128, kind = UiChatKind.Group,
                lastMessageTime = "12:30", lastMessageOutgoing = true, lastMessageRead = true),
            UiChat(3, "Максимилиан Александрович Константинопольский", "Длинный текст", lastMessageTime = "11:02"),
            UiChat(4, "Secret fixture", "never-render-secret-body", lastMessageTime = "10:15", isSecret = true),
            UiChat(5, "Dmitry", "👩‍💻", lastMessageTime = "Вт"),
        )
        val tabs = listOf(UiChatFolderTab(null, "Все"), UiChatFolderTab(10, "Работа", 3), UiChatFolderTab(20, "Новости", 120))
        setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                BeyGramTheme(mode, style) {
                    ChatWorkspace(
                        ChatWorkspaceState(rows, null, emptyList()),
                        ChatWorkspaceActions({ opened = it }, {}, { _, _ -> }),
                        hooks = ChatWorkspaceHooks(
                            folderTabsSlot = { FolderTabsBar(tabs, selectedFolder, { selectedFolder = it }) },
                            chatListLeadingSlot = { TextButton(onClick = { archiveOpens++ }, modifier = Modifier.testTag("listFixtureArchive")) { Text("Архив") } },
                            chatRowTrailingSlot = { row ->
                                DesktopIconButton(DesktopGlyph.Archive, "В архив", { action = row.id },
                                    modifier = Modifier.testTag("listFixtureMove-${row.id}"), size = 48.dp)
                            },
                        ),
                    )
                }
            }
        }
        for (requestedStyle in BeyGramStyle.entries) for (requestedMode in listOf(BeyGramThemeMode.Light, BeyGramThemeMode.Dark, BeyGramThemeMode.Amoled)) {
            runOnIdle { style = requestedStyle; mode = requestedMode; fontScale = 1f }
            onNodeWithTag("compactFolderTab-main").assertIsSelected().assertIsDisplayed()
            val tab = onNodeWithTag("compactFolderTab-main", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue(tab.height >= 48f, "Original folder hit area")
            onNodeWithTag("compactFolderTab-10").performClick().assertIsSelected()
            runOnIdle { assertEquals(10, selectedFolder) }
            onNodeWithTag("compactFolderTab-main").performClick().assertIsSelected()
            onNodeWithTag("compactFolderTabs").performScrollToIndex(2)
            onNodeWithTag("compactFolderUnread-20", useUnmergedTree = true).assertTextEquals("120")
            onNodeWithTag("compactFolderTabs").performScrollToIndex(0)
            onNodeWithText("Анна Смирнова").assertIsDisplayed()
            val row = onNodeWithTag("chatListRow-1").fetchSemanticsNode().boundsInRoot
            val title = onNodeWithTag("compactListTitle-1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val time = onNodeWithTag("compactListTime-1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val avatar = onNodeWithTag("compactListAvatar-1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue(row.width >= 380f)
            assertTrue(row.height >= 48f)
            assertTrue(title.right <= time.left && avatar.right < title.left)
            assertTrue(title.width >= 150f, "Archive management no longer takes the title's width")
            onNodeWithContentDescription("Непрочитанных: 128").assertIsDisplayed()
            onNodeWithContentDescription("Прочитано").assertIsDisplayed()
            onNodeWithText("never-render-secret-body").assertDoesNotExist()
            onNodeWithText("Секретный чат").assertIsDisplayed()
            onNodeWithTag("listFixtureMove-1").assertDoesNotExist()
        }
        // The accessibility long-click invokes exactly the existing supplied slot,
        // with no mutation until its labelled action is explicitly chosen.
        onNodeWithTag("chatListRow-1").performSemanticsAction(SemanticsActions.OnLongClick) { it.invoke() }
        onNodeWithText("В архив").assertIsDisplayed()
        runOnIdle { assertNull(action); assertNull(opened) }
        onNodeWithTag("listFixtureMove-1").assertIsEnabled().performClick()
        runOnIdle { assertEquals(1L, action); assertNull(opened) }
        onNodeWithTag("listFixtureMove-1").assertDoesNotExist()
        onNodeWithTag("chatListRow-3").performClick()
        runOnIdle { assertEquals(3L, opened) }
        onNodeWithTag("listFixtureArchive").performClick()
        runOnIdle { assertEquals(1, archiveOpens) }

        runOnIdle { fontScale = 2f }
        onNodeWithTag("compactFolderTab-main").assertIsDisplayed()
        onNodeWithTag("chatListRow-1").assertIsDisplayed()
        val title = onNodeWithTag("compactListTitle-1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val time = onNodeWithTag("compactListTime-1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(title.width > 0 && title.right <= time.left, "At 200% font, time must not overlap title")
        assertTrue(onNodeWithTag("chatListRow-1").fetchSemanticsNode().boundsInRoot.height >= 48f)
    }
}
