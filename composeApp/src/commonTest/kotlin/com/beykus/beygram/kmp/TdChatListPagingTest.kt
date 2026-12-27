package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.ChatListFilterTarget
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.*

class TdChatListPagingTest {
    @Test fun mainAndFolderWindowsStopAtCapButAnUnchangedUncappedPageIsRetriable(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val native = EngineTdFixture().apply {
                chatIds += 42L
                archiveFolderPositions[42L] = mapOf(10 to 900L)
            }
            val gateway = TdGateway("fixture-list-window-cap", native, GhostModeController())
            fun requests(kind: String, list: String, folderId: Int? = null) =
                native.requestsOf(kind).filter {
                    val target = it["chat_list"]?.jsonObject
                    target?.get("@type")?.jsonPrimitive?.content == list &&
                        (folderId == null || target?.get("chat_folder_id")?.jsonPrimitive?.int == folderId)
                }
            fun window(list: String, folderId: Int? = null) =
                requests("getChats", list, folderId).last().getValue("limit").jsonPrimitive.int
            try {
                loginEngineGatewayToReady(gateway)
                while (!gateway.archiveIdentityVerified.value) delay(10)

                gateway.loadMoreMainChats(50).getOrThrow()
                assertTrue(gateway.mainLoadState.value.loadedOnce)
                assertTrue(gateway.mainLoadState.value.hasMore)
                val before = window("chatListMain")
                val beforeRequests = requests("loadChats", "chatListMain").size
                // The native fixture returns OK and the exact same row. This is
                // not TDLib's terminal 404: explicit continuation stays possible.
                gateway.loadMoreMainChats(50).getOrThrow()
                assertEquals(beforeRequests + 1, requests("loadChats", "chatListMain").size)
                assertEquals(before + 50, window("chatListMain"))
                assertEquals(listOf(42L), gateway.activeChats.value.map { it.id })
                assertTrue(gateway.mainLoadState.value.hasMore)

                gateway.loadMoreMainChats(2_000).getOrThrow()
                assertEquals(2_000, window("chatListMain"))
                assertFalse(gateway.mainLoadState.value.hasMore, "capped Main must not re-arm automatic paging")
                val cappedMain = requests("loadChats", "chatListMain").size
                val cappedMainReads = requests("getChats", "chatListMain").size
                repeat(3) { gateway.loadMoreMainChats(50).getOrThrow() }
                assertEquals(cappedMain, requests("loadChats", "chatListMain").size)
                assertEquals(cappedMainReads, requests("getChats", "chatListMain").size)

                native.emitArchiveFixtureFolder(10)
                while (gateway.chatFolders.value.folders.none { it.id == 10 } ||
                    gateway.folderLoadStates.value[10]?.let { it.loadedOnce && !it.loading } != true) delay(10)
                gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow()
                assertTrue(gateway.folderLoadStates.value.getValue(10).hasMore)
                val folderBefore = window("chatListFolder", 10)
                gateway.loadMoreFolderChats(10, 50).getOrThrow()
                assertEquals(folderBefore + 50, window("chatListFolder", 10))
                assertTrue(gateway.folderLoadStates.value.getValue(10).hasMore)
                gateway.loadMoreFolderChats(10, 2_000).getOrThrow()
                assertEquals(2_000, window("chatListFolder", 10))
                assertFalse(gateway.folderLoadStates.value.getValue(10).hasMore, "capped folder must not re-arm paging")
                val cappedFolder = requests("loadChats", "chatListFolder", 10).size
                repeat(3) { gateway.loadMoreFolderChats(10, 50).getOrThrow() }
                assertEquals(cappedFolder, requests("loadChats", "chatListFolder", 10).size)
                assertEquals(listOf(42L), gateway.activeChats.value.map { it.id }, "native position preserved")
                assertFalse(gateway.mainLoadState.value.hasMore, "separate list windows")
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun terminalNative404DoesNotLeaveMainRetryableOrDispatchAgain(): Unit = runTest {
        withContext(Dispatchers.Default) { withTimeout(12_000) {
            val native = EngineTdFixture() // empty native Main produces 404
            val gateway = TdGateway("fixture-list-window-empty", native, GhostModeController())
            fun loads() = native.requestsOf("loadChats").count {
                it["chat_list"]?.jsonObject?.get("@type")?.jsonPrimitive?.content == "chatListMain"
            }
            try {
                loginEngineGatewayToReady(gateway)
                while (!gateway.archiveIdentityVerified.value) delay(10)
                gateway.loadMoreMainChats(50).getOrThrow()
                val state = gateway.mainLoadState.value
                assertTrue(state.loadedOnce)
                assertFalse(state.hasMore)
                assertFalse(state.error)
                assertTrue(gateway.activeChats.value.isEmpty())
                val done = loads()
                assertTrue(done > 0)
                gateway.loadMoreMainChats(50).getOrThrow()
                assertEquals(done, loads())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
