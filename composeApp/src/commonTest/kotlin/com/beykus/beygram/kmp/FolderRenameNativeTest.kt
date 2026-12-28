package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.*
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

/** Non-default fields make a name-only roundtrip prove preservation rather than reconstruction. */
internal fun tdFolderRenameRecord(title: String, rich: Boolean = false, shareable: Boolean = false): JsonObject =
    buildJsonObject {
        put("@type", "chatFolder")
        put("name", buildJsonObject {
            put("@type", "chatFolderName")
            put("text", buildJsonObject {
                put("@type", "formattedText")
                put("text", title)
                if (rich) put("entities", buildJsonArray {
                    add(buildJsonObject {
                        put("offset", 0); put("length", 2)
                        put("type", buildJsonObject {
                            put("@type", "textEntityTypeCustomEmoji"); put("custom_emoji_id", "123")
                        })
                    })
                })
            })
            if (rich) put("animate_custom_emoji", true)
        })
        put("icon", buildJsonObject { put("@type", "chatFolderIcon"); put("name", "Work") })
        put("color_id", 4)
        put("pinned_chat_ids", buildJsonArray { add(JsonPrimitive(44L)); add(JsonPrimitive(42L)) })
        put("included_chat_ids", buildJsonArray { add(JsonPrimitive(47L)); add(JsonPrimitive(45L)) })
        if (shareable) put("is_shareable", true) else {
            put("excluded_chat_ids", buildJsonArray { add(JsonPrimitive(46L)) })
            put("include_groups", true)
            put("include_non_contacts", true)
            put("exclude_read", true)
            put("exclude_muted", true)
        }
    }

class FolderRenameNativeTest {
    private suspend fun awaitState(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(10)
    }

    private fun payloadWithoutName(folder: JsonObject): JsonObject = JsonObject(
        folder.filterKeys { it != "name" && it != "@type" }.mapValues { (key, value) ->
            // Concrete child object may omit its discriminator in generated DTO JSON.
            if (key == "icon") JsonObject(value.jsonObject.filterKeys { it != "@type" }) else value
        }
    )

    @Test fun explicitRenameKeepsAllNativeFieldsAndRequiresActualReadback() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val first = tdFolderRenameRecord("😀 Work", rich = true)
            val second = tdFolderRenameRecord("Shared", shareable = true)
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 44L)
                archiveFolderPositions[42L] = mapOf(10 to 900L)
                archiveFolderPositions[44L] = mapOf(10 to 800L)
                renameFolders.value = linkedMapOf(10 to first, 20 to second)
            }
            val gateway = TdGateway("fixture-folder-rename", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitState { gateway.folderRenameIdentityVerified.value }
                native.emitRenameFolders()
                awaitState { gateway.chatFolders.value.folders.size == 2 }
                val owner = gateway.folderRenameOwnerRevision.value
                assertNull(gateway.openFolderRenameSession(owner, 0), "Main is not a server folder")
                assertNull(gateway.openFolderRenameSession(owner, 404))
                gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow()
                val originalOrder = gateway.activeChats.value.map { it.id }
                val session = assertNotNull(gateway.openFolderRenameSession(owner, 10))
                val draft = assertNotNull(session.load { true })
                assertEquals("😀 Work", draft.title)
                assertEquals(FolderRenameResult.Unchanged, session.save(draft, "  😀 Work  ") { true })
                assertTrue(native.requestsOf("editChatFolder").isEmpty(), "Unchanged rich name is never replaced")
                assertTrue(validFolderRename("😀".repeat(12)))
                assertFalse(validFolderRename("😀".repeat(13)))
                assertFalse(validFolderRename("a\nb"))
                assertFalse(validFolderRename("\uD800"))
                assertEquals(FolderRenameResult.Invalid, session.save(draft, "x".repeat(13)) { true })
                assertEquals(FolderRenameResult.Accepted, session.save(draft, "  New 😀  ") { true })
                assertEquals(FolderRenameResult.Retired, session.save(draft, "Another") { true })
                val write = native.requestsOf("editChatFolder").single()
                assertEquals(10, write.getValue("chat_folder_id").jsonPrimitive.int)
                val sent = write.getValue("folder").jsonObject
                assertEquals(payloadWithoutName(first), payloadWithoutName(sent))
                val name = sent.getValue("name").jsonObject
                assertEquals("New 😀", name.getValue("text").jsonObject.getValue("text").jsonPrimitive.content)
                assertFalse(name["animate_custom_emoji"]?.jsonPrimitive?.boolean ?: false)
                assertTrue((name.getValue("text").jsonObject["entities"] as? JsonArray).orEmpty().isEmpty())
                assertEquals(listOf(10, 20), gateway.chatFolders.value.folders.map { it.id })
                assertEquals(listOf("New 😀", "Shared"), gateway.chatFolders.value.folders.map { it.title })
                assertEquals(ChatListFilterTarget.Folder(10), gateway.activeChatList.value)
                assertEquals(originalOrder, gateway.activeChats.value.map { it.id })

                val shared = assertNotNull(gateway.openFolderRenameSession(owner, 20))
                val sharedDraft = assertNotNull(shared.load { true })
                native.applyFolderRename = false
                assertEquals(FolderRenameResult.Unconfirmed, shared.save(sharedDraft, "Other") { true },
                    "Ack with unchanged native full folder is not success")
                assertEquals("Shared", gateway.chatFolders.value.folders.last().title)
                assertEquals(FolderRenameResult.Unconfirmed, shared.save(sharedDraft, "Other") { true })
                assertEquals(2, native.requestsOf("editChatFolder").size, "No automatic or blind resend")
                assertEquals(FolderRenameResult.Unchanged, shared.check(sharedDraft) { true }, "Read-only proof of unchanged")
                assertEquals(2, native.requestsOf("editChatFolder").size)
                native.applyFolderRename = true
                assertEquals(FolderRenameResult.Accepted, shared.save(sharedDraft, "Other") { true })
                val sharedSent = native.requestsOf("editChatFolder").last().getValue("folder").jsonObject
                assertEquals(payloadWithoutName(second), payloadWithoutName(sharedSent))
                assertTrue(sharedSent.getValue("is_shareable").jsonPrimitive.boolean)
                assertEquals("Other", gateway.chatFolders.value.folders.last().title)
                listOf("createChatFolder", "deleteChatFolder", "reorderChatFolders", "openChat", "viewMessages", "sendMessage")
                    .forEach { assertTrue(native.requestsOf(it).isEmpty(), it) }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun staleFolderOwnerRouteAndCompleteBaselineCannotOverwriteNativeRules() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val native = EngineTdFixture().apply {
                chatIds += 42L
                renameFolders.value = mapOf(10 to tdFolderRenameRecord("Work"))
            }
            val gateway = TdGateway("fixture-folder-rename-retirement", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitState { gateway.folderRenameIdentityVerified.value }
                gateway.loadMoreMainChats(50).getOrThrow()
                native.emitRenameFolders()
                awaitState { gateway.chatFolders.value.folders.any { it.id == 10 } }
                val owner = gateway.folderRenameOwnerRevision.value
                suspend fun open(): Pair<FolderRenameSession, FolderRenameDraft> {
                    val session = assertNotNull(gateway.openFolderRenameSession(owner, 10))
                    return session to assertNotNull(session.load { true })
                }
                val (changed, original) = open()
                // Another device changes a rule without changing visible title.
                native.renameFolders.update { folders ->
                    folders + (10 to JsonObject(folders.getValue(10) + ("include_channels" to JsonPrimitive(true))))
                }
                assertEquals(FolderRenameResult.ChangedExternally, changed.save(original, "No blind") { true })
                assertTrue(native.requestsOf("editChatFolder").isEmpty())

                val (receiptSession, receiptDraft) = open()
                native.deferNextGetFolder = true
                val staleRead = async { receiptSession.save(receiptDraft, "Old receipt") { true } }
                awaitState { native.deferredGetFolder != null }
                // A full folder update with equal summary still advances the native receipt.
                native.renameFolders.update { folders ->
                    folders + (10 to JsonObject(folders.getValue(10) + ("include_contacts" to JsonPrimitive(true))))
                }
                native.emitRenameFolders()
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateChatTitle"); put("chat_id", 42L); put("title", "Receipt barrier")
                })
                awaitState { gateway.activeChats.value.any { it.id == 42L && it.title == "Receipt barrier" } }
                native.answerDeferredGetFolder()
                assertEquals(FolderRenameResult.Unconfirmed, staleRead.await())
                assertEquals(FolderRenameResult.ChangedExternally, receiptSession.check(receiptDraft) { true })
                assertTrue(native.requestsOf("editChatFolder").isEmpty())

                val (route, routeDraft) = open()
                val active = kotlinx.coroutines.flow.MutableStateFlow(true)
                native.deferNextGetFolder = true
                val delayed = async { route.save(routeDraft, "Retired") { active.value } }
                awaitState { native.deferredGetFolder != null }
                active.value = false
                native.answerDeferredGetFolder()
                assertEquals(FolderRenameResult.Retired, delayed.await())
                assertTrue(native.requestsOf("editChatFolder").isEmpty())

                val (held, heldDraft) = open()
                native.deferNextGetFolder = true
                val retired = async { held.save(heldDraft, "Old owner") { true } }
                awaitState { native.deferredGetFolder != null }
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitState { native.deferredGetMe != null && !gateway.folderRenameIdentityVerified.value }
                native.answerDeferredGetFolder()
                assertEquals(FolderRenameResult.Retired, retired.await())
                native.answerDeferredGetMe()
                awaitState { gateway.folderRenameIdentityVerified.value }
                assertNull(gateway.openFolderRenameSession(owner, 10))
                assertEquals(FolderRenameResult.Retired, held.save(heldDraft, "Old proof") { true })
                assertTrue(native.requestsOf("editChatFolder").isEmpty())

                val next = assertNotNull(gateway.openFolderRenameSession(gateway.folderRenameOwnerRevision.value, 10))
                val nextDraft = assertNotNull(next.load { true })
                native.renameFolders.value = emptyMap()
                native.emitRenameFolders()
                awaitState { gateway.chatFolders.value.folders.isEmpty() }
                assertEquals(FolderRenameResult.Retired, next.save(nextDraft, "Removed") { true })
                assertTrue(native.requestsOf("editChatFolder").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
