package com.beykus.beygram.kmp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ui.AppearanceStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class ChatArchiveAppTest {
    @Test fun archiveNavigationUsesNativeListAndExplicitMoves() = runDesktopComposeUiTest(1520, 850) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            val fixtureTitles = linkedMapOf(
                42L to "Длинное название чата", 44L to "Рабочая группа", 45L to "Друзья и коллеги",
                46L to "Семейный чат", 47L to "Обсуждение проекта", 48L to "Новости команды",
                49L to "Личные сообщения", 50L to "Встреча в пятницу", 51L to "Планы на неделю",
                52L to "Сохранённые идеи",
            )
            chatIds += fixtureTitles.keys
            chatTitles.putAll(fixtureTitles)
            fixtureTitles.keys.forEachIndexed { index, id ->
                chatLastMessages[id] = JsonObject(tdMessageBase(id * 1_000L, id,
                    tdTextContent("Синтетическое сообщение ${index + 1}"), outgoing = index % 2 == 0) +
                    ("date" to JsonPrimitive((System.currentTimeMillis() / 1000L).toInt() - index * 60)))
                chatUnreadCounts[id] = (index + 1) * 13
            }
            archivedChatIds.value = listOf(43L)
            chatTitles[43L] = "Archived fixture"
            chatHistories[42L] = mutableListOf(tdMessageBase(7, 42, tdTextContent("Archived native history")))
            autoArchiveMoveOnRequest = true
        }
        val gateway = TdGateway("fixture-archive-ui", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = softwareArchiveAppearance()
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun enabled(tag: String) = onAllNodes(hasTestTag(tag) and isEnabled(), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()
        fun capture(node: SemanticsNodeInteraction, name: String) {
            val frame = node.captureToImage()
            val pixels = IntArray(frame.width * frame.height).also { frame.readPixels(it) }
            val image = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
            image.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
            val proof = File("build/reports/chat-media-frames/$name.png")
            proof.parentFile.mkdirs()
            check(ImageIO.write(image, "png", proof))
        }
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(conditionDescription = "native Main chat and archive navigation", timeoutMillis = 8_000) {
                exists("chatListRow-42") && enabled("archiveNav")
            }
            onNodeWithTag("chatListRow-43").assertDoesNotExist()
            val denseIds = (42L..52L).filterNot { it == 43L }
            waitUntil(conditionDescription = "dense native Main list", timeoutMillis = 8_000) {
                denseIds.all { id -> gateway.activeChats.value.any { it.id == id } } &&
                    denseIds.take(8).all { exists("chatListRow-$it") }
            }
            onNodeWithTag("chatListRow-42").performClick()
            waitUntil(conditionDescription = "selected chat and native preview", timeoutMillis = 8_000) {
                onAllNodesWithText("Archived native history").fetchSemanticsNodes().isNotEmpty()
            }
            val title = onNodeWithTag("wideListTitle-42", useUnmergedTree = true)
            val titleLayout = mutableListOf<TextLayoutResult>()
            title.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                check(it(titleLayout))
            }
            val titleBounds = title.fetchSemanticsNode().boundsInRoot
            val timeBounds = onNodeWithTag("wideListTime-42", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue(titleBounds.width >= 180f && titleBounds.right <= timeBounds.left,
                "Native long title has space for text and actual timestamp")
            assertTrue(titleLayout.isNotEmpty() && titleLayout.none { it.hasVisualOverflow })
            assertTrue(denseIds.all { !exists("archiveMove-$it") })
            capture(onRoot(useUnmergedTree = true), "wide-chat-list-native")
            val openedBeforeMenu = native.requestsOf("openChat").size
            onNodeWithTag("archiveNav").performClick()
            waitUntil(conditionDescription = "native archive-only chat loaded", timeoutMillis = 8_000) {
                exists("chatListRow-43")
            }
            onNodeWithTag("chatListRow-42").assertDoesNotExist()
            onNodeWithTag("archiveMove-43").assertDoesNotExist()
            onNodeWithTag("chatListRow-43").performMouseInput { rightClick() }
            waitUntil(conditionDescription = "secondary click opens native archive action", timeoutMillis = 8_000) {
                enabled("archiveMove-43")
            }
            assertEquals(openedBeforeMenu, native.requestsOf("openChat").size)
            assertTrue(native.requestsOf("addChatToList").isEmpty())
            onNodeWithTag("archiveMove-43", useUnmergedTree = true).assertIsEnabled().performClick()
            waitUntil(conditionDescription = "server removed chat from archive after unarchive", timeoutMillis = 8_000) {
                !exists("chatListRow-43")
            }
            onNodeWithTag("archiveNav").performClick()
            waitUntil(conditionDescription = "restored native Main chat visible", timeoutMillis = 8_000) {
                exists("chatListRow-43") && exists("chatListRow-42")
            }
            onNodeWithTag("archiveMove-42").assertDoesNotExist()
            onNodeWithTag("chatListRow-42").performSemanticsAction(SemanticsActions.OnLongClick) { it.invoke() }
            waitUntil(conditionDescription = "accessible Main row action", timeoutMillis = 8_000) { enabled("archiveMove-42") }
            assertEquals(1, native.requestsOf("addChatToList").size)
            capture(onNodeWithTag("wideListActions-42", useUnmergedTree = true).assertIsDisplayed(), "wide-chat-list-native-popup")
            onNodeWithTag("archiveMove-42", useUnmergedTree = true).assertIsEnabled().performClick()
            waitUntil(conditionDescription = "server removed explicitly archived chat from Main", timeoutMillis = 8_000) {
                !exists("chatListRow-42")
            }
            onNodeWithTag("archiveNav").performClick()
            waitUntil(conditionDescription = "newly archived chat visible in native archive", timeoutMillis = 8_000) {
                exists("chatListRow-42") && !exists("chatListRow-43")
            }
            onNodeWithTag("chatListRow-42", useUnmergedTree = true).performClick()
            waitUntil(conditionDescription = "archived chat opens genuine native history", timeoutMillis = 8_000) {
                onAllNodesWithText("Archived native history").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Archived native history").assertIsDisplayed()
            onNodeWithTag("archiveMove-42").assertDoesNotExist()
            assertTrue(native.requestsOf("openChat").any { it["chat_id"]?.jsonPrimitive?.long == 42L })
            val moves = native.requestsOf("addChatToList")
            assertEquals(listOf(43L, 42L), moves.map { it.getValue("chat_id").jsonPrimitive.long })
            assertEquals(listOf("chatListMain", "chatListArchive"), moves.map {
                it.getValue("chat_list").jsonObject.getValue("@type").jsonPrimitive.content
            })
            assertTrue(native.requestsOf("getChats").any {
                (it["chat_list"] as? JsonObject)?.get("@type")?.jsonPrimitive?.content == "chatListArchive"
            })
        } finally {
            try {
                val opened = native.requestsOf("openChat").size
                runOnIdle { mounted.value = false }
                if (opened > 0) waitUntil(conditionDescription = "native chat closed before fixture shutdown", timeoutMillis = 8_000) {
                    native.requestsOf("closeChat").size >= opened
                }
                waitForIdle()
            } finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

    @Test fun archiveOverlayPreservesFolderAndHidesRowsWhileIdentityIsHeld() = runDesktopComposeUiTest(1280, 800) {
        val native = EngineTdFixture(autoReadyOnStart = true).apply {
            chatIds += 42L
            chatTitles[42] = "Folder main fixture"
            archivedChatIds.value = listOf(43L)
            chatTitles[43] = "Held archive fixture"
            archiveFolderPositions[42] = mapOf(10 to 900L)
            autoArchiveMoveOnRequest = true
        }
        val gateway = TdGateway("fixture-archive-folder-ui", native, GhostModeController())
        val mounted = mutableStateOf(true)
        val appearance = softwareArchiveAppearance()
        fun exists(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        try {
            setContent { if (mounted.value) App(gateway, appearanceStore = appearance, enableNotifications = false) }
            waitUntil(conditionDescription = "initial identity and Main ready", timeoutMillis = 8_000) {
                onAllNodes(hasTestTag("archiveNav") and isEnabled(), useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty() && exists("chatListRow-42") &&
                    native.requestsOf("getMe").size >= 2 && native.requestsOf("getUserFullInfo").isNotEmpty()
            }
            native.emitArchiveFixtureFolder(10, "Archive test folder")
            waitUntil(conditionDescription = "actual folder rail available", timeoutMillis = 8_000) {
                onAllNodesWithText("Archive test folder").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Archive test folder").performClick()
            waitUntil(conditionDescription = "native folder selected", timeoutMillis = 8_000) {
                gateway.activeChatList.value == com.beykus.beygram.kmp.folders.ChatListFilterTarget.Folder(10) &&
                    exists("chatListRow-42")
            }
            onNodeWithTag("archiveNav").performClick()
            waitUntil(conditionDescription = "archive-only row on overlay", timeoutMillis = 8_000) {
                exists("chatListRow-43")
            }
            onNodeWithTag("archiveMove-43").assertDoesNotExist()
            onNodeWithTag("chatListRow-43").performMouseInput { rightClick() }
            waitUntil(conditionDescription = "actual Archive row popup", timeoutMillis = 8_000) { exists("archiveMove-43") }
            // The accessibility direct action shares the actual guarded menu
            // dispatch, but is safe to invoke after the Compose click node detaches.
            val retainedMove = onNodeWithTag("archiveMove-43", useUnmergedTree = true)
                .fetchSemanticsNode().config[SemanticsProperties.CustomActions]
                .single { it.label == "Вернуть" }.action
            assertEquals(com.beykus.beygram.kmp.folders.ChatListFilterTarget.Folder(10), gateway.activeChatList.value)
            val epoch = gateway.authEpoch.value
            native.deferNextGetMe = true
            native.emitAuth("authorizationStateReady")
            waitUntil(conditionDescription = "held account hides archive metadata", timeoutMillis = 8_000) {
                native.deferredGetMe != null && !gateway.archiveIdentityVerified.value &&
                    !exists("chatListRow-43") && !exists("archiveMove-43")
            }
            runOnIdle { assertFalse(retainedMove.invoke(), "Retained popup was revoked") }
            waitForIdle()
            assertTrue(native.requestsOf("addChatToList").isEmpty())
            native.answerDeferredGetMe()
            waitUntil(conditionDescription = "same account restores authorized archive view", timeoutMillis = 8_000) {
                gateway.archiveIdentityVerified.value && exists("chatListRow-43")
            }
            assertEquals(epoch, gateway.authEpoch.value)
            onNodeWithTag("archiveMove-43").assertDoesNotExist()
            runOnIdle { assertFalse(retainedMove.invoke(), "Retained popup was revoked") }
            waitForIdle()
            assertTrue(native.requestsOf("addChatToList").isEmpty(), "A pre-hold popup cannot move even after owner restoration")
            onNodeWithTag("archiveNav").performClick()
            waitUntil(conditionDescription = "exact underlying folder restored", timeoutMillis = 8_000) {
                gateway.activeChatList.value == com.beykus.beygram.kmp.folders.ChatListFilterTarget.Folder(10) &&
                    exists("chatListRow-42") && !exists("chatListRow-43")
            }
            assertTrue(native.requestsOf("addChatToList").isEmpty())
        } finally {
            try {
                runOnIdle { mounted.value = false }
                waitForIdle()
            } finally {
                try { runBlocking { withTimeout(5_000) { gateway.shutdown() } } }
                finally { native.finish() }
            }
        }
    }

}

/** Functional archive tests do not measure blur rendering. Hosted Linux software
 * Skiko has documented long native RenderNode stalls; use a real Material
 * appearance store there. Windows/default renderer and dedicated Glass tests
 * retain the real default appearance. No archive assertion is skipped. */
private fun softwareArchiveAppearance(): AppearanceStore? =
    if (System.getProperty("os.name", "").startsWith("Linux", ignoreCase = true) &&
        (System.getenv("SKIKO_RENDER_API") ?: "").equals("SOFTWARE", ignoreCase = true)
    ) object : AppearanceStore {
        private var record = "1:Dark:Material"
        override fun read(): String = record
        override fun write(record: String) { this.record = record }
    } else null
